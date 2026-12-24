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
 * Hybrid mode with three zones:
 *  - in the dark (below the "dark" threshold) it holds a fixed minimum brightness (manual mode),
 *  - in normal light (between "auto" and "bright") the system's adaptive brightness is in control,
 *  - in very bright light (above the "bright" threshold, optional) it holds a fixed maximum brightness.
 * Between the thresholds hysteresis applies (the current mode is kept).
 */
class BrightnessService : Service(), SensorEventListener {

    private enum class Mode { UNKNOWN, DARK, AUTO, BRIGHT }

    private lateinit var sensorManager: SensorManager
    private lateinit var prefs: SharedPreferences
    private var lightSensor: Sensor? = null
    private var listening = false
    private var lastRegisterMs = 0L

    private var rawLux = 0f
    private var smoothX = 0f      // averaged light on a logarithmic scale, ln(1 + lx)
    private var smoothLux = 0f    // the same value in lx
    private var haveLux = false

    private var mode = Mode.UNKNOWN
    private var lastSwitchMs = 0L

    private val handler = Handler(Looper.getMainLooper())

    // Smoothing is driven by a timer (the sensor only reports changes, not steady state).
    private val smoothRunnable = object : Runnable {
        override fun run() {
            if (haveLux) {
                smoothStep(0.2f)
            } else if (listening &&
                SystemClock.elapsedRealtime() - lastRegisterMs > RETRY_MS
            ) {
                // The sensor never delivered a value: register it again.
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
                haveLux = false   // smoothing is re-initialised from the first new sensor value
                startListening(restart = true)
            } else {
                stopListening()
            }
        }
    }

    // Keep as a field: SharedPreferences only holds the listener weakly.
    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when (key) {
            MainActivity.KEY_MIN -> if (mode == Mode.DARK) applyMode()
            MainActivity.KEY_MAX -> if (mode == Mode.BRIGHT) applyMode()
            MainActivity.KEY_DARK10, MainActivity.KEY_AUTO,
            MainActivity.KEY_BRIGHT, MainActivity.KEY_MAX_ENABLED,
            MainActivity.KEY_MIN_ENABLED -> if (haveLux) evaluate(force = false)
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

    // ---------- logic ----------

    private fun smoothStep(dt: Float) {
        // Switching speed = averaging time constant (fast 1 s, medium 2 s, slow 4 s)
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
        val darkLx = prefs.getInt(MainActivity.KEY_DARK10, 80) / 10f
        val autoLx = prefs.getInt(MainActivity.KEY_AUTO, 15).toFloat().coerceAtLeast(darkLx + 1f)

        // Minimum brightness is optional; when disabled the "dark" zone can never be reached.
        // A threshold of 0 means "total darkness only": the smoothed sensor value never reaches
        // exactly 0, so 0.1 lx is used as the effective limit in that case.
        val darkActive = if (prefs.getBoolean(MainActivity.KEY_MIN_ENABLED, true)) darkLx.coerceAtLeast(0.1f) else -1f

        // Maximum brightness is optional; when disabled the "bright" zone can never be reached.
        val brightLx = if (prefs.getBoolean(MainActivity.KEY_MAX_ENABLED, false)) {
            prefs.getInt(MainActivity.KEY_BRIGHT, 2000).toFloat().coerceAtLeast(autoLx + 1f)
        } else {
            Float.MAX_VALUE
        }
        // Leave the bright zone only after light drops clearly below the threshold (hysteresis).
        val brightExitLx = brightLx * BRIGHT_EXIT_FACTOR

        val wanted = when {
            mode == Mode.UNKNOWN -> when {
                smoothLux < darkActive -> Mode.DARK
                smoothLux > brightLx -> Mode.BRIGHT
                else -> Mode.AUTO
            }
            smoothLux < darkActive -> Mode.DARK
            smoothLux > brightLx -> Mode.BRIGHT
            mode == Mode.DARK -> if (darkActive < 0f || smoothLux > autoLx) Mode.AUTO else Mode.DARK
            mode == Mode.BRIGHT -> if (smoothLux < brightExitLx) Mode.AUTO else Mode.BRIGHT
            else -> mode
        }

        val now = SystemClock.elapsedRealtime()
        if (wanted != mode) {
            // Guard against rapid flip-flopping between modes.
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
            Mode.DARK -> setManualBrightness(prefs.getInt(MainActivity.KEY_MIN, 8))
            Mode.BRIGHT -> setManualBrightness(prefs.getInt(MainActivity.KEY_MAX, 255))
            Mode.AUTO -> Settings.System.putInt(
                contentResolver,
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
            )
            Mode.UNKNOWN -> {}
        }
        updateNotification()
    }

    private fun setManualBrightness(level: Int) {
        Settings.System.putInt(
            contentResolver,
            Settings.System.SCREEN_BRIGHTNESS_MODE,
            Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
        )
        Settings.System.putInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, level.coerceIn(0, 255))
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

    // ---------- sensor ----------

    /** restart = true: re-registers the sensor so it delivers the current value immediately. */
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

    // ---------- notification ----------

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
        val min = prefs.getInt(MainActivity.KEY_MIN, 8).coerceIn(0, 255)
        val darkLx10 = prefs.getInt(MainActivity.KEY_DARK10, 80)
        val darkText = if (darkLx10 % 10 == 0) "${darkLx10 / 10}" else "${darkLx10 / 10}.${darkLx10 % 10}"
        val autoLx = prefs.getInt(MainActivity.KEY_AUTO, 15).coerceAtLeast(darkLx10 / 10 + 1)
        val max = prefs.getInt(MainActivity.KEY_MAX, 255).coerceIn(1, 255)
        val minOn = prefs.getBoolean(MainActivity.KEY_MIN_ENABLED, true)
        val maxOn = prefs.getBoolean(MainActivity.KEY_MAX_ENABLED, false)
        val brightLx = prefs.getInt(MainActivity.KEY_BRIGHT, 2000).coerceAtLeast(autoLx + 1)

        val modeText = when (mode) {
            Mode.DARK -> "Dark: fixed minimum brightness $min/255 (${min * 100 / 255}%)"
            Mode.BRIGHT -> "Bright: fixed maximum brightness $max/255 (${max * 100 / 255}%)"
            Mode.AUTO -> "System adaptive brightness"
            Mode.UNKNOWN -> "Waiting for sensor reading"
        }
        val short: String
        val big: String
        if (haveLux) {
            val modeShort = when (mode) {
                Mode.DARK -> "dark, brightness $min/255"
                Mode.BRIGHT -> "bright, brightness $max/255"
                else -> "auto"
            }
            short = "${fmtLux(rawLux)} lx · $modeShort"
            big = "Sensor: ${fmtLux(rawLux)} lx (average ${fmtLux(smoothLux)} lx)\n" +
                "$modeText\n" +
                listOfNotNull(
                    if (minOn) (if (darkLx10 == 0) "Dark in total darkness, auto above $autoLx lx" else "Dark below $darkText lx, auto above $autoLx lx") else null,
                    if (maxOn) "Max brightness above $brightLx lx" else null,
                    if (!minOn && !maxOn) "Only system adaptive brightness is used" else null
                ).joinToString("\n")
        } else {
            short = "Waiting for light sensor reading…"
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

    // ---------- lifecycle ----------

    override fun onDestroy() {
        handler.removeCallbacks(smoothRunnable)
        handler.removeCallbacks(notifRunnable)
        prefs.unregisterOnSharedPreferenceChangeListener(prefsListener)
        stopListening()
        unregisterReceiver(screenReceiver)
        // Restores the system's adaptive brightness.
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
        private const val BRIGHT_EXIT_FACTOR = 0.7f
    }
}
