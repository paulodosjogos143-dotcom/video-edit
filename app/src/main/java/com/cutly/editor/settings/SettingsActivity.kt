package com.cutly.editor.settings

import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.cutly.core.perf.PerformanceSelector
import com.cutly.core.perf.PerformanceProfile
import com.cutly.editor.R
import com.cutly.editor.ServiceLocator
import com.cutly.editor.databinding.ActivitySettingsBinding

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnBack.setOnClickListener { finish() }
        buildContent()
    }

    private fun buildContent() {
        val settings = ServiceLocator.settings
        val content = binding.settingsContent
        content.removeAllViews()

        // ---- Performance profile ----
        sectionTitle(getString(R.string.settings_performance))
        val profileNames = listOf("AUTO") + PerformanceProfile.entries.map { it.name }
        val profileLabels = listOf("Automático") + PerformanceProfile.entries.map {
            "${it.displayName} · ${it.maxExportHeight}p · ${it.maxVideoLayers} pip"
        }
        val profileSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@SettingsActivity,
                android.R.layout.simple_spinner_dropdown_item,
                profileLabels,
            )
            val current = settings.performanceProfile ?: "AUTO"
            setSelection(profileNames.indexOf(current).coerceAtLeast(0))
        }
        addView(profileSpinner)
        profileSpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                parent: android.widget.AdapterView<*>?,
                view: android.view.View?,
                position: Int,
                id: Long,
            ) {
                settings.performanceProfile = profileNames[position]
                ServiceLocator.performance.refresh()
                ServiceLocator.thumbnails.onProfileChanged()
            }

            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
        }
        note(getString(R.string.settings_performance_hint))

        // ---- Export defaults ----
        sectionTitle(getString(R.string.export_resolution))
        val heights = listOf("H_720", "H_1080", "H_2160")
        val heightSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@SettingsActivity,
                android.R.layout.simple_spinner_dropdown_item,
                listOf("720p", "1080p", "4K"),
            )
            setSelection(heights.indexOf(settings.lastExportHeight).coerceAtLeast(0))
        }
        addView(heightSpinner)
        heightSpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                parent: android.widget.AdapterView<*>?,
                view: android.view.View?,
                position: Int,
                id: Long,
            ) {
                settings.lastExportHeight = heights[position]
            }

            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
        }

        sectionTitle(getString(R.string.export_fps))
        val fpsList = listOf("FPS_24", "FPS_30", "FPS_60")
        val fpsSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@SettingsActivity,
                android.R.layout.simple_spinner_dropdown_item,
                listOf("24 fps", "30 fps", "60 fps"),
            )
            setSelection(fpsList.indexOf(settings.lastExportFps).coerceAtLeast(0))
        }
        addView(fpsSpinner)
        fpsSpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                parent: android.widget.AdapterView<*>?,
                view: android.view.View?,
                position: Int,
                id: Long,
            ) {
                settings.lastExportFps = fpsList[position]
            }

            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
        }

        // ---- Online transcription ----
        sectionTitle(getString(R.string.captions_title))
        val urlInput = EditText(this).apply {
            hint = "https://api.openai.com/v1/audio/transcriptions"
            setText(settings.transcriptionUrl)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        addView(urlInput)
        val keyInput = EditText(this).apply {
            hint = "API key (opcional)"
            setText(settings.transcriptionKey)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        addView(keyInput)
        val modelInput = EditText(this).apply {
            hint = "whisper-1"
            setText(settings.transcriptionModel)
            inputType = InputType.TYPE_CLASS_TEXT
        }
        addView(modelInput)

        val save = Button(this).apply {
            text = getString(R.string.create)
            setOnClickListener {
                settings.transcriptionUrl = urlInput.text.toString().trim()
                settings.transcriptionKey = keyInput.text.toString().trim()
                settings.transcriptionModel = modelInput.text.toString().trim()
                    .ifBlank { "whisper-1" }
                finish()
            }
        }
        addView(save)

        note(getString(R.string.captions_need_config))
        note("Perfil ativo: ${ServiceLocator.performance.profile.displayName}")
    }

    private var index = 0

    private fun sectionTitle(text: String) {
        val tv = TextView(this).apply {
            this.text = text
            textSize = 14f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(getColor(R.color.cutly_text_primary))
            setPadding(0, dp(18), 0, dp(6))
        }
        binding.settingsContent.addView(tv)
    }

    private fun addView(v: android.view.View) {
        binding.settingsContent.addView(v)
    }

    private fun note(text: String) {
        val tv = TextView(this).apply {
            this.text = text
            textSize = 12f
            setTextColor(getColor(R.color.cutly_text_muted))
            setPadding(0, dp(6), 0, dp(4))
        }
        binding.settingsContent.addView(tv)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
