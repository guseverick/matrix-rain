// SPDX-License-Identifier: GPL-3.0-or-later
package org.blacktriangle.matrixrain

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.Toast
import kotlin.math.roundToInt

private const val SPEED_MIN = 0.1f
private const val SPEED_MAX = 2.0f
private const val CELL_MIN = 10f
private const val CELL_MAX = 48f

/** Wheel + brightness slider + hex field + swatch, kept in sync with each
 * other. Used twice (rain's custom color, text's custom color) — see
 * SettingsActivity.onCreate. */
private class ColorGroup(
    val wheel: ColorWheelView,
    val brightness: SeekBar,
    val hexEdit: EditText,
    val swatch: View,
) {
    private var updatingFromCode = false

    private fun applyColor(color: Int) {
        updatingFromCode = true
        wheel.setColor(color)
        brightness.progress = (wheel.value * brightness.max).roundToInt()
        hexEdit.setText(String.format("#%06X", 0xFFFFFF and color))
        swatch.setBackgroundColor(color)
        updatingFromCode = false
    }

    fun bind(initialColor: Int) {
        applyColor(initialColor)
        wheel.onColorPicked = { color ->
            if (!updatingFromCode) {
                updatingFromCode = true
                hexEdit.setText(String.format("#%06X", 0xFFFFFF and color))
                swatch.setBackgroundColor(color)
                updatingFromCode = false
            }
        }
        brightness.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                wheel.value = progress.toFloat() / brightness.max
                wheel.invalidate()
                applyColor(wheel.currentColor())
            }
            override fun onStartTrackingTouch(seekBar: SeekBar) {}
            override fun onStopTrackingTouch(seekBar: SeekBar) {}
        })
        hexEdit.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                if (updatingFromCode) return
                try {
                    val color = Color.parseColor(s.toString())
                    swatch.setBackgroundColor(color)
                    updatingFromCode = true
                    wheel.setColor(color)
                    brightness.progress = (wheel.value * brightness.max).roundToInt()
                    updatingFromCode = false
                } catch (e: IllegalArgumentException) {
                    // incomplete/invalid hex while typing — keep last valid swatch/wheel state
                }
            }
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        })
    }

    fun currentColorOrFallback(fallback: Int, onInvalid: () -> Unit = {}): Int =
        try {
            Color.parseColor(hexEdit.text.toString())
        } catch (e: IllegalArgumentException) {
            onInvalid()
            fallback
        }

    fun setEnabled(enabled: Boolean, group: ViewGroup) {
        group.alpha = if (enabled) 1.0f else 0.4f
        for (i in 0 until group.childCount) group.getChildAt(i).isEnabled = enabled
        wheel.isEnabled = enabled
        brightness.isEnabled = enabled
        hexEdit.isEnabled = enabled
    }
}

class SettingsActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        val current = MatrixSettings.load(this)

        val directionNames = listOf("Вертикально (классика)", "Горизонтально (meanwhile)")
        val spinnerDirection = findViewById<Spinner>(R.id.spinnerDirection)
        spinnerDirection.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, directionNames)
        spinnerDirection.setSelection(if (current.horizontal) 1 else 0)

        val spinnerPalette = findViewById<Spinner>(R.id.spinnerPalette)
        spinnerPalette.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, PALETTE_NAMES)
        val paletteIndex = PALETTE_NAMES.indexOf(current.paletteName).let { if (it < 0) 0 else it }
        spinnerPalette.setSelection(paletteIndex)

        val seekSpeed = findViewById<SeekBar>(R.id.seekSpeed)
        seekSpeed.progress = (((current.animationSpeed - SPEED_MIN) / (SPEED_MAX - SPEED_MIN)) * seekSpeed.max)
            .roundToInt().coerceIn(0, seekSpeed.max)

        val seekCellSize = findViewById<SeekBar>(R.id.seekCellSize)
        seekCellSize.progress = (current.cellSize - CELL_MIN).roundToInt().coerceIn(0, seekCellSize.max)

        val seekBloom = findViewById<SeekBar>(R.id.seekBloom)
        seekBloom.progress = (current.bloomStrength * seekBloom.max).roundToInt().coerceIn(0, seekBloom.max)

        val editQuotes = findViewById<EditText>(R.id.editQuotes)
        editQuotes.setText(current.quotes.joinToString("\n"))

        val editRssFeeds = findViewById<EditText>(R.id.editRssFeeds)
        editRssFeeds.setText(current.rssFeeds.joinToString("\n"))
        val checkHeadlinesAutoUpdate = findViewById<CheckBox>(R.id.checkHeadlinesAutoUpdate)
        checkHeadlinesAutoUpdate.isChecked = current.headlinesAutoUpdate
        val editRelayUrl = findViewById<EditText>(R.id.editRelayUrl)
        editRelayUrl.setText(current.relayServerUrl)
        val editRelayPassphrase = findViewById<EditText>(R.id.editRelayPassphrase)
        editRelayPassphrase.setText(current.relayServerPassphrase)
        val editRelayChannels = findViewById<EditText>(R.id.editRelayChannels)
        editRelayChannels.setText(current.relayChannels.joinToString("\n"))

        // --- rain color: 4 named presets, or "custom" via wheel ---
        val groupRainColorManual = findViewById<ViewGroup>(R.id.groupRainColorManual)
        val rainColorGroup = ColorGroup(
            findViewById(R.id.colorWheelRain), findViewById(R.id.seekBrightnessRain),
            findViewById(R.id.editRainColor), findViewById(R.id.swatchRainColor))
        rainColorGroup.bind(current.rainCustomColor)
        rainColorGroup.setEnabled(current.paletteName == "custom", groupRainColorManual)

        spinnerPalette.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>, view: View?, position: Int, id: Long) {
                rainColorGroup.setEnabled(PALETTE_NAMES[position] == "custom", groupRainColorManual)
            }
            override fun onNothingSelected(parent: AdapterView<*>) {}
        }

        // --- text color: "auto" (matches the rain), a specific preset, or "custom" via wheel ---
        val spinnerTextColorMode = findViewById<Spinner>(R.id.spinnerTextColorMode)
        spinnerTextColorMode.adapter =
            ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, TEXT_COLOR_MODE_LABELS)
        val textModeIndex = TEXT_COLOR_MODES.indexOf(current.textColorMode).let { if (it < 0) 0 else it }
        spinnerTextColorMode.setSelection(textModeIndex)

        val groupTextColorManual = findViewById<ViewGroup>(R.id.groupTextColorManual)
        val textColorGroup = ColorGroup(
            findViewById(R.id.colorWheel), findViewById(R.id.seekBrightness),
            findViewById(R.id.editTextColor), findViewById(R.id.swatchTextColor))
        textColorGroup.bind(current.textColor)
        textColorGroup.setEnabled(current.textColorMode == TEXT_COLOR_MODE_CUSTOM, groupTextColorManual)

        spinnerTextColorMode.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>, view: View?, position: Int, id: Long) {
                textColorGroup.setEnabled(TEXT_COLOR_MODES[position] == TEXT_COLOR_MODE_CUSTOM, groupTextColorManual)
            }
            override fun onNothingSelected(parent: AdapterView<*>) {}
        }

        findViewById<Button>(R.id.buttonSave).setOnClickListener {
            val speed = SPEED_MIN + (seekSpeed.progress.toFloat() / seekSpeed.max) * (SPEED_MAX - SPEED_MIN)
            val cellSize = CELL_MIN + seekCellSize.progress
            val bloom = seekBloom.progress.toFloat() / seekBloom.max
            val quotes = editQuotes.text.toString().lines().map { it.trim() }.filter { it.isNotEmpty() }
            var hadInvalidColor = false
            val textColor = textColorGroup.currentColorOrFallback(current.textColor) { hadInvalidColor = true }
            val rainCustomColor = rainColorGroup.currentColorOrFallback(current.rainCustomColor) { hadInvalidColor = true }
            if (hadInvalidColor) {
                Toast.makeText(this, "Неверный цвет, оставлен прежний", Toast.LENGTH_SHORT).show()
            }
            val rssFeeds = editRssFeeds.text.toString().lines().map { it.trim() }.filter { it.isNotEmpty() }
            val headlinesAutoUpdate = checkHeadlinesAutoUpdate.isChecked
            val relayUrl = editRelayUrl.text.toString().trim()
            val relayPassphrase = editRelayPassphrase.text.toString().trim()
            val relayChannels = editRelayChannels.text.toString().lines().map { it.trim() }.filter { it.isNotEmpty() }
            MatrixSettings(
                horizontal = spinnerDirection.selectedItemPosition == 1,
                animationSpeed = speed,
                cellSize = cellSize,
                paletteName = PALETTE_NAMES[spinnerPalette.selectedItemPosition],
                bloomStrength = bloom,
                // Saved as-is, even empty — TextLayer's CREDIT_PHRASES keep spawning
                // regardless (see its own comment), and forcing DEFAULT_QUOTES back in
                // here would make it impossible to ever actually clear the field.
                quotes = quotes,
                textColor = textColor,
                textColorMode = TEXT_COLOR_MODES[spinnerTextColorMode.selectedItemPosition],
                rainCustomColor = rainCustomColor,
                rssFeeds = rssFeeds,
                headlinesAutoUpdate = headlinesAutoUpdate,
                relayServerUrl = relayUrl,
                relayServerPassphrase = relayPassphrase,
                relayChannels = relayChannels,
            ).save(this)
            HeadlineWorker.scheduleOrCancel(this, headlinesAutoUpdate)
            // Only push a non-empty list — an empty field just means "didn't
            // type any channels in on this device", not "clear the server's
            // list". Without this guard, opening Settings on a second device
            // and hitting Save once silently wipes channels configured
            // elsewhere (nothing else re-syncs them back).
            if (relayUrl.isNotBlank() && relayPassphrase.isNotBlank() && relayChannels.isNotEmpty()) {
                Thread {
                    try {
                        HeadlineFetcher.pushChannels(relayUrl, relayPassphrase, relayChannels)
                    } catch (e: Exception) {
                        // Best-effort — next manual save can retry; not worth
                        // blocking Settings on a flaky connection.
                    }
                }.start()
            }
            HeadlineWorker.runOnceNow(this)
            finish()
        }

        findViewById<Button>(R.id.buttonInstallScreensaver).setOnClickListener {
            // Android doesn't let an app flip this switch on its own — same
            // OS-owned boundary as the macOS/Windows screensaver settings in
            // this project. Best we can do is jump straight to the picker
            // instead of making the user hunt for it in Settings.
            try {
                startActivity(Intent(Settings.ACTION_DREAM_SETTINGS))
            } catch (e: Exception) {
                Toast.makeText(this, "Открой Настройки → Экран → Заставка вручную", Toast.LENGTH_LONG).show()
            }
        }
    }
}
