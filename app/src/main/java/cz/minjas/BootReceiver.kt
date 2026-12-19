package cz.minjas

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Settings

/** Po restartu telefonu (nebo aktualizaci aplikace) znovu spustí službu, pokud byla zapnutá. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val prefs = context.getSharedPreferences(MainActivity.PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(MainActivity.KEY_ENABLED, false) && Settings.System.canWrite(context)) {
            context.startForegroundService(Intent(context, BrightnessService::class.java))
        }
    }
}
