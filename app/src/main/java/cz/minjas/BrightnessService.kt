package cz.minjas

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import kotlin.math.exp
import kotlin.math.expm1
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * Hybridní režim:
 *  - ve tmě (pod prahem "tma") drží pevný minimální jas (ruční režim),
 *  - nad prahem "automatika" nechá jas na systémovém automatickém režimu.
 * Mezi prahy platí hystereze (zůstane se v dosavadním režimu).
 */
class BrightnessService : Service(), SensorEventListener {

    private enum class Mode { UNKNOWN, DARK, AUTO }

    private lateinit var sensorManager: SensorManager
    private lateinit var prefs: SharedPreferences
    private var lightSensor: Sensor? = null
    private var listening = false
    private var lastRegisterMs = 0L

    private var rawLux = 0f
    private var smoothX = 0f      // průměrované světlo v logaritmické škále ln(1 + lx)
    private var smoothLux = 0f    // totéž v lx
    private var haveLux = false

    private var mode = Mode.UNKNOWN
    private var lastSwitchMs = 0L

    private val handler = Handler(Looper.getMainLooper())

    // Vyhlazování běží podle času (senzor hlásí jen změny, ne ustálený stav).
    private val smoothRunnable = object : Runnable {
        override fun run() {
            if (haveLux) {
                smoothStep(0.2f)
            } else if (listening &&
                SystemClock.elapsedRealtime() - lastRegisterMs > RETRY_MS
            ) {
                // Senzor nepřišel s žádnou hodnotou: zaregistrovat znovu.
                startListening(restart = true)
            }
            handler.postDelayed(this, 200)
        }
    }

    private val notifRunnable = object : Runnable {
        override fun run() {
            updateNotification()
            handler.postDelayed(this, 1500)
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_ON) {
                haveLux = false   // vyhlazování se znovu inicializuje z první hodnoty senzoru
                startListening(restart = true)
            } else {
                stopListening()
            }
        }
    }

    // Držet jako pole: SharedPreferences si listener ukládá jen slabě.
    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when (key) {
            MainActivity.KEY_MIN -> if (mode == Mode.DARK) applyMode()
            MainActivity.KEY_DARK, MainActivity.KEY_AUTO -> if (haveLux) evaluate(force = false)
        }
    }

    override fun onCreate() {
        super.onCreate()
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        lightSensor = sensorManager.getDefaultSensor(Sensor.TYPE_LIGHT)
        prefs = getSharedPreferences(MainActivity.PREFS, Context.MODE_PRIVATE)
        prefs.registerOnSharedPreferenceChangeListener(prefsListener)

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        registerReceiver(screenReceiver, filter)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundCompat()
        mode = Mode.UNKNOWN
        haveLux = false
        val pm = getSystemService(PowerManager::class.java)
        if (Settings.System.canWrite(this) && pm.isInteractive) startListening(restart = true)
        return START_STICKY
    }

    // ---------- logika ----------

    private fun smoothStep(dt: Float) {
        // Rychlost přepnutí: časová konstanta průměrování (rychlá 1 s, střední 2 s, pomalá 4 s)
        val tau = when (prefs.getInt(MainActivity.KEY_SMOOTH, 1)) {
            0 -> 1f
            2 -> 4f
            else -> 2f
        }
        smoothX += (ln(1f + rawLux) - smoothX) * (1f - exp(-dt / tau))
        smoothLux = expm1(smoothX.toDouble()).toFloat()
        evaluate(force = false)
    }

    private fun evaluate(force: Boolean) {
        val darkLx = prefs.getInt(MainActivity.KEY_DARK, 8).toFloat()
        val autoLx = prefs.getInt(MainActivity.KEY_AUTO, 15).toFloat().coerceAtLeast(darkLx + 1f)

        val wanted = when {
            mode == Mode.UNKNOWN -> if (smoothLux < darkLx) Mode.DARK else Mode.AUTO
            smoothLux < darkLx -> Mode.DARK
            smoothLux > autoLx -> Mode.AUTO
            else -> mode
        }

        val now = SystemClock.elapsedRealtime()
        if (wanted != mode) {
            // Ochrana proti rychlému přepínání tam a zpět.
            if (mode != Mode.UNKNOWN && now - lastSwitchMs < MIN_DWELL_MS) return
            mode = wanted
            lastSwitchMs = now
            applyMode()
        } else if (force) {
            applyMode()
        }
    }

    private fun applyMode() {
        if (!Settings.System.canWrite(this)) return
        when (mode) {
            Mode.DARK -> {
                Settings.System.putInt(
                    contentResolver,
                    Settings.System.SCREEN_BRIGHTNESS_MODE,
                    Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
                )
                val min = prefs.getInt(MainActivity.KEY_MIN, 8).coerceIn(1, 255)
                Settings.System.putInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, min)
            }
            Mode.AUTO -> Settings.System.putInt(
                contentResolver,
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
            )
            Mode.UNKNOWN -> {}
        }
        updateNotification()
    }

    override fun onSensorChanged(event: SensorEvent) {
        rawLux = event.values[0].coerceAtLeast(0f)
        if (!haveLux) {
            smoothX = ln(1f + rawLux)
            smoothLux = rawLux
            haveLux = true
            evaluate(force = false)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    // ---------- senzor ----------

    /** restart = true: znovu zaregistruje senzor, aby poslal aktuální hodnotu hned. */
    private fun startListening(restart: Boolean = false) {
        if (listening && !restart) return
        val sensor = lightSensor ?: return
        if (listening) sensorManager.unregisterListener(this)
        sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_NORMAL)
        lastRegisterMs = SystemClock.elapsedRealtime()
        if (!listening) {
            listening = true
            handler.post(smoothRunnable)
            handler.post(notifRunnable)
        }
    }

    private fun stopListening() {
        if (!listening) return
        sensorManager.unregisterListener(this)
        listening = false
        handler.removeCallbacks(smoothRunnable)
        handler.removeCallbacks(notifRunnable)
    }

    // ---------- notifikace ----------

    private fun startForegroundCompat() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "BrightnessMinMax", NotificationManager.IMPORTANCE_MIN)
        )
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(): Notification {
        val min = prefs.getInt(MainActivity.KEY_MIN, 8).coerceIn(1, 255)
        val darkLx = prefs.getInt(MainActivity.KEY_DARK, 8)
        val autoLx = prefs.getInt(MainActivity.KEY_AUTO, 15).coerceAtLeast(darkLx + 1)

        val modeText = when (mode) {
            Mode.DARK -> "Tma: pevný minimální jas $min/255 (${min * 100 / 255} %)"
            Mode.AUTO -> "Automatický jas systému"
            Mode.UNKNOWN -> "Čekám na údaj ze senzoru"
        }
        val short: String
        val big: String
        if (haveLux) {
            val modeShort = if (mode == Mode.DARK) "tma, jas $min/255" else "automatika"
            short = "${fmtLux(rawLux)} lx · $modeShort"
            big = "Senzor: ${fmtLux(rawLux)} lx (průměr ${fmtLux(smoothLux)} lx)\n" +
                "$modeText\n" +
                "Tma pod $darkLx lx, automatika nad $autoLx lx"
        } else {
            short = "Čekám na údaj ze senzoru světla…"
            big = short
        }

        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("BrightnessMinMax")
            .setContentText(short)
            .setStyle(Notification.BigTextStyle().bigText(big))
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentIntent(openApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .build()
    }

    private fun updateNotification() {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification())
    }

    private fun fmtLux(v: Float): String =
        if (v < 10f) String.format(java.util.Locale.getDefault(), "%.1f", v) else v.roundToInt().toString()

    // ---------- životní cyklus ----------

    override fun onDestroy() {
        handler.removeCallbacks(smoothRunnable)
        handler.removeCallbacks(notifRunnable)
        prefs.unregisterOnSharedPreferenceChangeListener(prefsListener)
        stopListening()
        unregisterReceiver(screenReceiver)
        // Vrátí systémový automatický jas.
        if (Settings.System.canWrite(this)) {
            Settings.System.putInt(
                contentResolver,
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
            )
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL_ID = "minjas"
        private const val NOTIFICATION_ID = 1
        private const val MIN_DWELL_MS = 3000L
        private const val RETRY_MS = 3000L
    }
}
