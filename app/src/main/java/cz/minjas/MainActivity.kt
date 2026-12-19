package cz.minjas

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView

class MainActivity : Activity() {

    private lateinit var prefs: SharedPreferences
    private lateinit var sw: Switch
    private lateinit var minBar: SeekBar
    private lateinit var maxBar: SeekBar
    private lateinit var minText: TextView
    private lateinit var maxText: TextView
    private var updating = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(48), dp(24), dp(24))
        }

        root.addView(TextView(this).apply {
            text = "BrightnessMinMax"
            textSize = 28f
        })
        root.addView(TextView(this).apply {
            text = "Automatický jas, který nejde pod nastavené minimum."
            setPadding(0, dp(8), 0, dp(24))
        })

        sw = Switch(this).apply {
            text = "Zapnout"
            textSize = 18f
        }
        root.addView(sw)

        minText = TextView(this).apply { setPadding(0, dp(32), 0, 0) }
        minBar = SeekBar(this).apply { max = MAX_VALUE - 1 }
        maxText = TextView(this).apply { setPadding(0, dp(24), 0, 0) }
        maxBar = SeekBar(this).apply { max = MAX_VALUE - 1 }

        root.addView(minText)
        root.addView(row(minBar))
        root.addView(maxText)
        root.addView(row(maxBar))

        root.addView(choice("Citlivost na změnu světla", KEY_SENS, listOf("Nízká", "Střední", "Vysoká")))
        root.addView(choice("Plynulost přechodů", KEY_SMOOTH, listOf("Rychlá", "Střední", "Pomalá")))

        root.addView(TextView(this).apply {
            text = "Hodnoty jsou na stupnici 1–255 (jemné ovládání tlačítky − a +).\n" +
                "Klidnější displej: nízká citlivost a pomalá plynulost."
            textSize = 12f
            setPadding(0, dp(24), 0, 0)
        })

        setContentView(root)

        updating = true
        minBar.progress = prefs.getInt(KEY_MIN, 50).coerceIn(1, MAX_VALUE) - 1
        maxBar.progress = prefs.getInt(KEY_MAX, MAX_VALUE).coerceIn(1, MAX_VALUE) - 1
        sw.isChecked = prefs.getBoolean(KEY_ENABLED, false)
        updating = false
        refreshLabels()

        val listener = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (updating) return
                updating = true
                // Maximum nesmí být pod minimem.
                if (bar === minBar && minBar.progress > maxBar.progress) maxBar.progress = minBar.progress
                if (bar === maxBar && maxBar.progress < minBar.progress) minBar.progress = maxBar.progress
                updating = false
                prefs.edit()
                    .putInt(KEY_MIN, minBar.progress + 1)
                    .putInt(KEY_MAX, maxBar.progress + 1)
                    .apply()
                refreshLabels()
            }

            override fun onStartTrackingTouch(bar: SeekBar) {}
            override fun onStopTrackingTouch(bar: SeekBar) {}
        }
        minBar.setOnSeekBarChangeListener(listener)
        maxBar.setOnSeekBarChangeListener(listener)

        sw.setOnCheckedChangeListener { _, checked ->
            if (updating) return@setOnCheckedChangeListener
            if (checked) enable() else disable()
        }
    }

    /** Volba ze tří možností (0 = první, 1 = střední, 2 = třetí), výchozí je střední. */
    private fun choice(title: String, key: String, labels: List<String>): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(24), 0, 0)
        }
        box.addView(TextView(this).apply { text = title })
        val group = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        val saved = prefs.getInt(key, 1).coerceIn(0, 2)
        labels.forEachIndexed { i, label ->
            val rb = RadioButton(this).apply {
                id = View.generateViewId()
                text = label
                setPadding(0, 0, dp(16), 0)
            }
            group.addView(rb)
            if (i == saved) rb.isChecked = true
        }
        group.setOnCheckedChangeListener { g, checkedId ->
            val idx = g.indexOfChild(g.findViewById<View>(checkedId))
            if (idx >= 0) prefs.edit().putInt(key, idx).apply()
        }
        box.addView(group)
        return box
    }

    /** Posuvník s tlačítky − a + pro krok o 1. */
    private fun row(bar: SeekBar): LinearLayout {
        val minus = Button(this).apply {
            text = "−"
            minWidth = dp(56)
            setOnClickListener { bar.progress = (bar.progress - 1).coerceAtLeast(0) }
        }
        val plus = Button(this).apply {
            text = "+"
            minWidth = dp(56)
            setOnClickListener { bar.progress = (bar.progress + 1).coerceAtMost(bar.max) }
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(minus)
            addView(bar, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(plus)
        }
    }

    override fun onResume() {
        super.onResume()
        // Po otevření aplikace se služba obnoví, pokud byla zapnutá.
        if (prefs.getBoolean(KEY_ENABLED, false)) {
            if (Settings.System.canWrite(this)) startBrightnessService() else setSwitch(false)
        }
    }

    private fun enable() {
        if (!Settings.System.canWrite(this)) {
            setSwitch(false)
            startActivity(
                Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName"))
            )
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        prefs.edit().putBoolean(KEY_ENABLED, true).apply()
        startBrightnessService()
    }

    private fun disable() {
        prefs.edit().putBoolean(KEY_ENABLED, false).apply()
        stopService(Intent(this, BrightnessService::class.java))
    }

    private fun startBrightnessService() {
        startForegroundService(Intent(this, BrightnessService::class.java))
        setSwitch(true)
    }

    private fun setSwitch(value: Boolean) {
        updating = true
        sw.isChecked = value
        updating = false
        if (!value) prefs.edit().putBoolean(KEY_ENABLED, false).apply()
    }

    private fun refreshLabels() {
        val mn = minBar.progress + 1
        val mx = maxBar.progress + 1
        minText.text = "Minimální jas: $mn / 255 (${mn * 100 / 255} %)"
        maxText.text = "Maximální jas: $mx / 255 (${mx * 100 / 255} %)"
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        const val PREFS = "minjas"
        const val KEY_MIN = "min_raw"
        const val KEY_MAX = "max_raw"
        const val KEY_ENABLED = "enabled"
        const val KEY_SENS = "sens"
        const val KEY_SMOOTH = "smooth"
        const val MAX_VALUE = 255
    }
}
