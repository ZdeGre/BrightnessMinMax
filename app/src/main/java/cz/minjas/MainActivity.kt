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
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView

class MainActivity : Activity() {

    /** Slider with a label and a range lo..hi (moving in increments of `step`). */
    private inner class Slider(
        val key: String,
        val lo: Int,
        val hi: Int,
        val def: Int,
        val step: Int = 1,
        // Optional non-linear mapping between the bar position and the stored value.
        val toValue: ((Int) -> Int)? = null,
        val toPos: ((Int) -> Int)? = null,
        val title: (Int) -> String
    ) {
        val text = TextView(this@MainActivity)
        val bar = SeekBar(this@MainActivity).apply {
            max = if (toPos != null) toPos.invoke(hi) else (hi - lo) / step
        }
        var value: Int
            get() = toValue?.invoke(bar.progress) ?: (bar.progress * step + lo)
            set(v) {
                val c = v.coerceIn(lo, hi)
                bar.progress = toPos?.invoke(c) ?: ((c - lo) / step)
            }

        fun refresh() { text.text = title(value) }
    }

    private lateinit var prefs: SharedPreferences
    private lateinit var sw: Switch
    private lateinit var minSw: Switch
    private lateinit var minS: Slider
    private lateinit var darkS: Slider
    private lateinit var autoS: Slider
    private lateinit var brightS: Slider
    private lateinit var maxS: Slider
    private lateinit var maxSw: Switch
    private var updating = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        minS = Slider(KEY_MIN, 0, 255, 8) { "Brightness in the dark: $it / 255 (${it * 100 / 255}%)" }
        // Stored in tenths of a lux (0..500). Fine steps of 0.1 lx up to 1 lx, then whole lux up to 50.
        darkS = Slider(
            KEY_DARK10, 0, 500, 80,
            toValue = { pos -> if (pos <= 10) pos else (pos - 9) * 10 },
            toPos = { v -> if (v <= 10) v else v / 10 + 9 }
        ) { if (it == 0) "Dark below: 0 lx (total darkness only)" else "Dark below: ${fmtTenths(it)} lx" }
        autoS = Slider(KEY_AUTO, 2, 100, 15) { "Adaptive brightness above: $it lx" }
        brightS = Slider(KEY_BRIGHT, 200, 20000, 2000, step = 100) { "Maximum brightness above: $it lx" }
        maxS = Slider(KEY_MAX, 1, 255, 255) { "Brightness in bright light: $it / 255 (${it * 100 / 255}%)" }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(48), dp(24), dp(24))
        }

        root.addView(TextView(this).apply {
            text = "BrightnessMinMax"
            textSize = 28f
        })
        root.addView(TextView(this).apply {
            text = "Fixed minimum brightness in the dark, system adaptive brightness when it is brighter."
            setPadding(0, dp(8), 0, dp(24))
        })

        sw = Switch(this).apply {
            text = "Enable"
            textSize = 18f
        }
        root.addView(sw)

        minSw = Switch(this).apply {
            text = "Use minimum brightness in the dark"
            textSize = 16f
            setPadding(0, dp(32), 0, 0)
        }
        root.addView(minSw)

        for ((i, s) in listOf(minS, darkS, autoS).withIndex()) {
            s.text.setPadding(0, dp(24), 0, 0)
            root.addView(s.text)
            root.addView(row(s.bar))
        }

        maxSw = Switch(this).apply {
            text = "Also use maximum brightness in bright light"
            textSize = 16f
            setPadding(0, dp(32), 0, 0)
        }
        root.addView(maxSw)

        for (s in listOf(brightS, maxS)) {
            s.text.setPadding(0, dp(24), 0, 0)
            root.addView(s.text)
            root.addView(row(s.bar))
        }

        root.addView(choice("Switching speed", KEY_SMOOTH, listOf("Fast", "Medium", "Slow")))

        root.addView(TextView(this).apply {
            text = "If enabled, below the dark threshold a fixed minimum brightness is set. Above the auto threshold the system controls brightness. " +
                "If enabled, above the maximum threshold a fixed maximum brightness is set. " +
                "Between the thresholds the current mode is kept."
            textSize = 12f
            setPadding(0, dp(24), 0, 0)
        })

        // The content is taller than many screens, so it must be scrollable.
        setContentView(ScrollView(this).apply {
            isFillViewport = true
            addView(root)
        })

        // Migrate the old whole-lux setting to the new tenths-of-a-lux setting.
        if (!prefs.contains(KEY_DARK10) && prefs.contains(KEY_DARK)) {
            prefs.edit().putInt(KEY_DARK10, prefs.getInt(KEY_DARK, 8) * 10).apply()
        }

        updating = true
        for (s in allSliders()) s.value = prefs.getInt(s.key, s.def)
        sw.isChecked = prefs.getBoolean(KEY_ENABLED, false)
        minSw.isChecked = prefs.getBoolean(KEY_MIN_ENABLED, true)
        maxSw.isChecked = prefs.getBoolean(KEY_MAX_ENABLED, false)
        updating = false
        refreshLabels()

        val listener = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (updating) return
                updating = true
                // The auto threshold must stay above the dark threshold.
                if (bar === darkS.bar && darkS.value >= autoS.value * 10) autoS.value = darkS.value / 10 + 1
                if (bar === autoS.bar && autoS.value * 10 <= darkS.value) darkS.value = (autoS.value - 1) * 10
                // The maximum brightness must not be lower than the minimum brightness.
                if (bar === minS.bar && minS.value > maxS.value) maxS.value = minS.value
                if (bar === maxS.bar && maxS.value < minS.value) minS.value = maxS.value
                updating = false
                prefs.edit()
                    .putInt(KEY_MIN, minS.value)
                    .putInt(KEY_DARK10, darkS.value)
                    .putInt(KEY_AUTO, autoS.value)
                    .putInt(KEY_BRIGHT, brightS.value)
                    .putInt(KEY_MAX, maxS.value)
                    .apply()
                refreshLabels()
            }

            override fun onStartTrackingTouch(bar: SeekBar) {}
            override fun onStopTrackingTouch(bar: SeekBar) {}
        }
        for (s in allSliders()) s.bar.setOnSeekBarChangeListener(listener)

        minSw.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(KEY_MIN_ENABLED, checked).apply()
        }
        maxSw.setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(KEY_MAX_ENABLED, checked).apply()
        }

        sw.setOnCheckedChangeListener { _, checked ->
            if (updating) return@setOnCheckedChangeListener
            if (checked) enable() else disable()
        }
    }

    /** Choice of three options (0 = first, 1 = middle, 2 = third); the default is the middle one. */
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

    /** Slider with − and + buttons for single steps. */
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
        // When the app is opened, the service is restored if it was enabled.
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

    /** 25 -> "2.5", 80 -> "8" */
    private fun fmtTenths(t: Int) = if (t % 10 == 0) "${t / 10}" else "${t / 10}.${t % 10}"

    private fun allSliders() = listOf(minS, darkS, autoS, brightS, maxS)

    private fun refreshLabels() {
        for (s in allSliders()) s.refresh()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        const val PREFS = "minjas"
        const val KEY_MIN = "min_raw"
        const val KEY_DARK = "dark_lx" // legacy, whole lux
        const val KEY_DARK10 = "dark_lx10" // tenths of a lux
        const val KEY_AUTO = "auto_lx"
        const val KEY_MIN_ENABLED = "min_enabled"
        const val KEY_MAX = "max_raw"
        const val KEY_BRIGHT = "bright_lx"
        const val KEY_MAX_ENABLED = "max_enabled"
        const val KEY_SMOOTH = "smooth"
        const val KEY_ENABLED = "enabled"
    }
}
