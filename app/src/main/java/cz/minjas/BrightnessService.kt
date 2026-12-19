package cz.minjas

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * Čte světelný senzor a nastavuje jas v rozsahu <min, max> zadaném v aplikaci.
 * Jas nikdy nejde pod minimum.
 */
class BrightnessService : Service(), SensorEventListener {

    private lateinit var sensorManager: SensorManager
    private var lightSensor: Sensor? = null
    private var listening = false
    private var current = -1f

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_ON) startListening() else stopListening()
        }
    }

    override fun onCreate() {
        super.onCreate()
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        lightSensor = sensorManager.getDefaultSensor(Sensor.TYPE_LIGHT)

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
        val channelId = "minjas"
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(channelId, "BrightnessMinMax", NotificationManager.IMPORTANCE_MIN)
        )
        val notification = Notification.Builder(this, channelId)
            .setContentTitle("BrightnessMinMax běží")
            .setContentText("Jas se řídí podle okolního světla")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(1, notification)
        }
    }

    private fun startListening() {
        if (listening) return
        val sensor = lightSensor ?: return
        sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_NORMAL)
        listening = true
    }

    private fun stopListening() {
        if (!listening) return
        sensorManager.unregisterListener(this)
        listening = false
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (!Settings.System.canWrite(this)) return

        val prefs = getSharedPreferences(MainActivity.PREFS, Context.MODE_PRIVATE)
        val minPct = prefs.getInt(MainActivity.KEY_MIN, 20)
        val maxPct = prefs.getInt(MainActivity.KEY_MAX, 100).coerceAtLeast(minPct)
        val minVal = pctToValue(minPct)
        val maxVal = pctToValue(maxPct)

        // lux -> 0..1 (logaritmicky, plný jas kolem 5000 lx)
        val lux = event.values[0].coerceAtLeast(0f)
        val fraction = (ln(1f + lux) / ln(1f + FULL_LUX)).coerceIn(0f, 1f)
        val target = minVal + (maxVal - minVal) * fraction

        // Plynulý přechod
        current = if (current < 0f) target else current + (target - current) * 0.3f

        val value = current.roundToInt().coerceIn(minVal, maxVal)
        val now = Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, -1)
        if (value != now) {
            Settings.System.putInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, value)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onDestroy() {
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

    private fun pctToValue(pct: Int): Int = (pct * 255 / 100).coerceIn(1, 255)

    companion object {
        private const val FULL_LUX = 5000f
    }
}
