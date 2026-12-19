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
import android.provider.Settings
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * Čte světelný senzor a nastavuje jas v rozsahu <min, max> zadaném v aplikaci.
 * Jas nikdy nejde pod minimum. Změna nastavení se projeví okamžitě.
 */
class BrightnessService : Service(), SensorEventListener {

    private lateinit var sensorManager: SensorManager
    private lateinit var prefs: SharedPreferences
    private var lightSensor: Sensor? = null
    private var listening = false

    private var lastLux = 0f      // hodnota světla, podle které se počítá jas
    private var smoothLux = 0f    // průměrované světlo ze senzoru
    private var rawLux = 0f       // poslední surová hodnota senzoru
    private var lastEventMs = 0L
    private var haveLux = false
    private var current = -1f
    private var targetValue = -1

    private val handler = Handler(Looper.getMainLooper())

    // Plynule dotáhne jas na cílovou hodnotu (nezávisle na frekvenci senzoru).
    private val stepper = object : Runnable {
        override fun run() {
            if (!Settings.System.canWrite(this@BrightnessService) || targetValue < 0) return
            if (current < 0f) current = readSystemBrightness().toFloat()

            val diff = targetValue - current
            if (abs(diff) <= 1f) {
                current = targetValue.toFloat()
            } else {
                var step = diff * 0.1f
                if (abs(step) < 1f) step = if (diff > 0) 1f else -1f
                if (abs(step) > 3f) step = if (diff > 0) 3f else -3f
                current += step
            }
            applyBrightness(current.roundToInt())

            if (current.roundToInt() != targetValue) handler.postDelayed(this, 40)
        }
    }

    // Pravidelně obnovuje notifikaci (světlo ze senzoru a aktuální jas).
    private val notifRunnable = object : Runnable {
        override fun run() {
            updateNotification()
            handler.postDelayed(this, 1500)
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_ON) {
                current = -1f
                startListening()
                if (haveLux) updateTarget(force = true)
            } else {
                stopListening()
                handler.removeCallbacks(stepper)
            }
        }
    }

    // Držet jako pole: SharedPreferences si listener ukládá jen slabě.
    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == MainActivity.KEY_MIN || key == MainActivity.KEY_MAX) {
            if (haveLux) updateTarget(force = true)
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
        if (Settings.System.canWrite(this)) {
            // Vypne systémový automatický jas, jas řídí tato aplikace.
            Settings.System.putInt(
                contentResolver,
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
            )
            startListening()
        }
        return START_STICKY
    }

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
        val brightness = readSystemBrightness()
        val pct = brightness * 100 / 255
        val minV = prefs.getInt(MainActivity.KEY_MIN, 50)
        val maxV = prefs.getInt(MainActivity.KEY_MAX, 255)

        val short: String
        val big: String
        if (haveLux) {
            short = "${fmtLux(rawLux)} lx · jas $brightness/255 ($pct %)"
            val target = if (targetValue >= 0) targetValue.toString() else "–"
            big = "Senzor: ${fmtLux(rawLux)} lx (průměr ${fmtLux(smoothLux)} lx)\n" +
                "Jas: $brightness/255 ($pct %), cíl $target\n" +
                "Rozsah: $minV–$maxV"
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

    private fun startListening() {
        if (listening) return
        val sensor = lightSensor ?: return
        sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_NORMAL)
        listening = true
        handler.post(notifRunnable)
    }

    private fun stopListening() {
        if (!listening) return
        sensorManager.unregisterListener(this)
        listening = false
        handler.removeCallbacks(notifRunnable)
    }

    override fun onSensorChanged(event: SensorEvent) {
        val raw = event.values[0].coerceAtLeast(0f)
        rawLux = raw
        val now = System.currentTimeMillis()

        if (!haveLux) {
            smoothLux = raw
            lastLux = raw
            haveLux = true
            lastEventMs = now
            updateTarget(force = true)
            return
        }

        // Plynulost: časová konstanta průměrování (rychlá 1 s, střední 3 s, pomalá 6 s)
        val tau = when (prefs.getInt(MainActivity.KEY_SMOOTH, 1)) {
            0 -> 1f
            2 -> 6f
            else -> 3f
        }
        // Citlivost: nízká = jas se mění až při velké změně světla
        val threshold = when (prefs.getInt(MainActivity.KEY_SENS, 1)) {
            0 -> 0.5f
            2 -> 0.15f
            else -> 0.3f
        }

        val dt = (now - lastEventMs).coerceIn(1L, 10_000L) / 1000f
        lastEventMs = now
        val alpha = 1f - exp(-dt / tau)
        smoothLux += (raw - smoothLux) * alpha

        // Jas přepočítáme až při dostatečné změně světla (hystereze).
        if (abs(ln((smoothLux + 1f) / (lastLux + 1f))) > threshold) {
            lastLux = smoothLux
            updateTarget(force = false)
        }
    }

    /** Spočítá cílový jas z posledního luxu a nastavení a spustí plynulý přechod. */
    private fun updateTarget(force: Boolean) {
        val minVal = prefs.getInt(MainActivity.KEY_MIN, 50).coerceIn(1, 255)
        val maxVal = prefs.getInt(MainActivity.KEY_MAX, 255).coerceIn(1, 255).coerceAtLeast(minVal)

        // Pevný tvar křivky (0..1), natažený přesně mezi nastavené minimum a maximum.
        val fraction = ((curve(lastLux) - CURVE_Y.first()) / (CURVE_Y.last() - CURVE_Y.first()))
            .coerceIn(0f, 1f)
        val newTarget = (minVal + (maxVal - minVal) * fraction).roundToInt().coerceIn(minVal, maxVal)

        // Drobné kolísání senzoru ignorujeme (kromě změny nastavení).
        if (!force && targetValue >= 0 && abs(newTarget - targetValue) < 2 &&
            newTarget != minVal && newTarget != maxVal
        ) return

        targetValue = newTarget
        handler.removeCallbacks(stepper)
        handler.post(stepper)
    }

    /** Lineární interpolace mezi body křivky v logaritmické ose světla. */
    private fun curve(lux: Float): Float {
        val x = ln(1f + lux)
        if (x <= CURVE_X[0]) return CURVE_Y[0]
        for (i in 1 until CURVE_X.size) {
            if (x <= CURVE_X[i]) {
                val t = (x - CURVE_X[i - 1]) / (CURVE_X[i] - CURVE_X[i - 1])
                return CURVE_Y[i - 1] + (CURVE_Y[i] - CURVE_Y[i - 1]) * t
            }
        }
        return CURVE_Y.last()
    }

    private fun readSystemBrightness(): Int =
        Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128)

    private fun applyBrightness(value: Int) {
        if (value != readSystemBrightness()) {
            Settings.System.putInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, value)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onDestroy() {
        handler.removeCallbacks(stepper)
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
        // Body křivky: světlo (lx) -> jas (1-255)
        private val CURVE_LUX = floatArrayOf(0f, 5f, 20f, 50f, 100f, 300f, 1000f, 3000f, 10000f)
        private val CURVE_Y = floatArrayOf(8f, 30f, 55f, 80f, 100f, 140f, 190f, 235f, 255f)
        private val CURVE_X = FloatArray(CURVE_LUX.size) { ln(1f + CURVE_LUX[it]) }
    }
}
