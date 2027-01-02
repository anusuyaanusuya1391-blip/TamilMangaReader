package com.shanmugam.tamilmangareader

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import android.view.Gravity
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.google.mlkit.nl.translate.TranslateLanguage

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    private lateinit var prefs: android.content.SharedPreferences
    private var tts: TextToSpeech? = null
    private var availableVoices: List<Voice> = emptyList()

    private lateinit var sourceSpinner: Spinner
    private lateinit var targetSpinner: Spinner
    private lateinit var voiceSpinner: Spinner
    private lateinit var speedSeekBar: SeekBar
    private lateinit var pitchSeekBar: SeekBar
    private lateinit var speedLabel: TextView
    private lateinit var pitchLabel: TextView

    // All ML Kit Supported Languages (50+ Global Languages)
    private val languages = listOf(
        "English" to TranslateLanguage.ENGLISH,
        "Tamil (தமிழ்)" to TranslateLanguage.TAMIL,
        "Japanese (日本語)" to TranslateLanguage.JAPANESE,
        "Korean (한국어)" to TranslateLanguage.KOREAN,
        "Chinese (中文)" to TranslateLanguage.CHINESE,
        "Hindi (हिन्दी)" to TranslateLanguage.HINDI,
        "Telugu (తెలుగు)" to TranslateLanguage.TELUGU,
        "Kannada (ಕನ್ನಡ)" to TranslateLanguage.KANNADA,
        "Bengali (বাংলা)" to TranslateLanguage.BENGALI,
        "Marathi (मराठी)" to TranslateLanguage.MARATHI,
        "Gujarati (ગુજરાતી)" to TranslateLanguage.GUJARATI,
        "Urdu (اردو)" to TranslateLanguage.URDU,
        "Arabic (العربية)" to TranslateLanguage.ARABIC,
        "French (Français)" to TranslateLanguage.FRENCH,
        "German (Deutsch)" to TranslateLanguage.GERMAN,
        "Spanish (Español)" to TranslateLanguage.SPANISH,
        "Portuguese (Português)" to TranslateLanguage.PORTUGUESE,
        "Russian (Русский)" to TranslateLanguage.RUSSIAN,
        "Italian (Italiano)" to TranslateLanguage.ITALIAN,
        "Indonesian (Bahasa)" to TranslateLanguage.INDONESIAN,
        "Malay (Bahasa Melayu)" to TranslateLanguage.MALAY,
        "Thai (ไทย)" to TranslateLanguage.THAI,
        "Vietnamese (Tiếng Việt)" to TranslateLanguage.VIETNAMESE,
        "Turkish (Türkçe)" to TranslateLanguage.TURKISH,
        "Dutch (Nederlands)" to TranslateLanguage.DUTCH,
        "Polish (Polski)" to TranslateLanguage.POLISH,
        "Ukrainian (Українська)" to TranslateLanguage.UKRAINIAN,
        "Greek (Ελληνικά)" to TranslateLanguage.GREEK,
        "Hebrew (עברית)" to TranslateLanguage.HEBREW,
        "Persian (فارسی)" to TranslateLanguage.PERSIAN,
        "Swedish (Svenska)" to TranslateLanguage.SWEDISH,
        "Norwegian (Norsk)" to TranslateLanguage.NORWEGIAN,
        "Danish (Dansk)" to TranslateLanguage.DANISH,
        "Finnish (Suomi)" to TranslateLanguage.FINNISH,
        "Czech (Čeština)" to TranslateLanguage.CZECH,
        "Romanian (Română)" to TranslateLanguage.ROMANIAN,
        "Hungarian (Magyar)" to TranslateLanguage.HUNGARIAN,
        "Slovak (Slovenčina)" to TranslateLanguage.SLOVAK,
        "Bulgarian (Български)" to TranslateLanguage.BULGARIAN,
        "Croatian (Hrvatski)" to TranslateLanguage.CROATIAN,
        "Tagalog (Filipino)" to TranslateLanguage.TAGALOG,
        "Swahili" to TranslateLanguage.SWAHILI,
        "Afrikaans" to TranslateLanguage.AFRIKAANS,
        "Albanian" to TranslateLanguage.ALBANIAN,
        "Belarusian" to TranslateLanguage.BELARUSIAN,
        "Catalan" to TranslateLanguage.CATALAN,
        "Esperanto" to TranslateLanguage.ESPERANTO,
        "Estonian" to TranslateLanguage.ESTONIAN,
        "Galician" to TranslateLanguage.GALICIAN,
        "Georgian" to TranslateLanguage.GEORGIAN,
        "Haitian Creole" to TranslateLanguage.HAITIAN_CREOLE,
        "Icelandic" to TranslateLanguage.ICELANDIC,
        "Irish" to TranslateLanguage.IRISH,
        "Latvian" to TranslateLanguage.LATVIAN,
        "Lithuanian" to TranslateLanguage.LITHUANIAN,
        "Macedonian" to TranslateLanguage.MACEDONIAN,
        "Maltese" to TranslateLanguage.MALTESE,
        "Slovenian" to TranslateLanguage.SLOVENIAN,
        "Welsh" to TranslateLanguage.WELSH
    )

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            savePreferences()
            val serviceIntent = Intent(this, FloatingBubbleService::class.java).apply {
                putExtra("RESULT_CODE", result.resultCode)
                putExtra("RESULT_DATA", result.data)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(serviceIntent)
            } else {
                startService(serviceIntent)
            }
            Toast.makeText(this, "Floating Menu Started!", Toast.LENGTH_SHORT).show()
            moveTaskToBack(true)
        } else {
            Toast.makeText(this, "Screen capture permission denied", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("MangaReaderPrefs", Context.MODE_PRIVATE)
        tts = TextToSpeech(this, this)

        val scrollView = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#121212"))
        }

        val rootLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 60, 48, 60)
        }

        // Title
        val title = TextView(this).apply {
            text = "Tamil Manga Reader & Translator"
            textSize = 22f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, 8)
        }
        val subtitle = TextView(this).apply {
            text = "50+ Languages • Radial Floating Menu • Auto-Scroll TTS"
            textSize = 13f
            setTextColor(Color.parseColor("#E91E63"))
            setPadding(0, 0, 0, 40)
        }
        rootLayout.addView(title)
        rootLayout.addView(subtitle)

        // Language Card
        val langCard = createCard()
        langCard.addView(createSectionHeader("Translation Language"))

        langCard.addView(createLabel("Source Language (From)"))
        sourceSpinner = createSpinner(languages.map { it.first })
        val savedSource = prefs.getString("source_lang", TranslateLanguage.ENGLISH)
        sourceSpinner.setSelection(languages.indexOfFirst { it.second == savedSource }.coerceAtLeast(0))
        langCard.addView(sourceSpinner)

        langCard.addView(createLabel("Target Language (To)"))
        targetSpinner = createSpinner(languages.map { it.first })
        val savedTarget = prefs.getString("target_lang", TranslateLanguage.TAMIL)
        targetSpinner.setSelection(languages.indexOfFirst { it.second == savedTarget }.coerceAtLeast(1))
        langCard.addView(targetSpinner)

        rootLayout.addView(langCard)

        // Voice & TTS Card
        val voiceCard = createCard()
        voiceCard.addView(createSectionHeader("Voice & TTS Settings"))

        voiceCard.addView(createLabel("Select TTS Voice Character"))
        voiceSpinner = createSpinner(listOf("Loading voices..."))
        voiceCard.addView(voiceSpinner)

        val savedSpeed = prefs.getFloat("tts_speed", 1.1f)
        speedLabel = createLabel("Speech Speed: ${"%.1f".format(savedSpeed)}x")
        voiceCard.addView(speedLabel)
        speedSeekBar = SeekBar(this).apply {
            max = 15 // 0.5x to 2.0x
            progress = ((savedSpeed - 0.5f) * 10).toInt().coerceIn(0, 15)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    val value = 0.5f + (progress / 10f)
                    speedLabel.text = "Speech Speed: ${"%.1f".format(value)}x"
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        voiceCard.addView(speedSeekBar)

        val savedPitch = prefs.getFloat("tts_pitch", 1.0f)
        pitchLabel = createLabel("Speech Pitch: ${"%.1f".format(savedPitch)}x")
        voiceCard.addView(pitchLabel)
        pitchSeekBar = SeekBar(this).apply {
            max = 15
            progress = ((savedPitch - 0.5f) * 10).toInt().coerceIn(0, 15)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    val value = 0.5f + (progress / 10f)
                    pitchLabel.text = "Speech Pitch: ${"%.1f".format(value)}x"
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        }
        voiceCard.addView(pitchSeekBar)

        val testVoiceBtn = createButton("TEST VOICE", "#333333").apply {
            setOnClickListener { testSelectedVoice() }
        }
        voiceCard.addView(testVoiceBtn)
        rootLayout.addView(voiceCard)

        // Start & Stop Buttons
        val startBtn = createButton("SAVE & START FLOATING MENU", "#E91E63").apply {
            setOnClickListener { checkPermissionsAndStart() }
        }
        val stopBtn = createButton("STOP FLOATING MENU", "#424242").apply {
            setOnClickListener {
                stopService(Intent(this@MainActivity, FloatingBubbleService::class.java))
                Toast.makeText(this@MainActivity, "Floating Menu Stopped", Toast.LENGTH_SHORT).show()
            }
        }
        rootLayout.addView(startBtn)
        rootLayout.addView(stopBtn)

        scrollView.addView(rootLayout)
        setContentView(scrollView)
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val allVoices = tts?.voices?.sortedWith(
                compareBy({ it.locale.displayLanguage }, { it.name })
            ) ?: emptyList()

            availableVoices = allVoices
            val voiceNames = if (allVoices.isNotEmpty()) {
                allVoices.map { "${it.locale.displayLanguage} (${it.name})" }
            } else {
                listOf("Default System Voice")
            }

            runOnUiThread {
                val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, voiceNames).apply {
                    setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
                }
                voiceSpinner.adapter = adapter
                val savedVoiceName = prefs.getString("tts_voice_name", "")
                val idx = allVoices.indexOfFirst { it.name == savedVoiceName }
                if (idx >= 0) voiceSpinner.setSelection(idx)
            }
        }
    }

    private fun testSelectedVoice() {
        val speed = 0.5f + (speedSeekBar.progress / 10f)
        val pitch = 0.5f + (pitchSeekBar.progress / 10f)
        tts?.setSpeechRate(speed)
        tts?.setPitch(pitch)

        if (availableVoices.isNotEmpty() && voiceSpinner.selectedItemPosition < availableVoices.size) {
            tts?.voice = availableVoices[voiceSpinner.selectedItemPosition]
        }

        val targetCode = languages[targetSpinner.selectedItemPosition].second
        val sampleText = when (targetCode) {
            TranslateLanguage.TAMIL -> "வணக்கம், தமிழ் மங்கா ரீடர் தயாராக உள்ளது."
            TranslateLanguage.KOREAN -> "안녕하세요, 만화 번역기가 준비되었습니다."
            TranslateLanguage.JAPANESE -> "こんにちは、漫画翻訳リーダーの準備ができました。"
            TranslateLanguage.HINDI -> "नमस्ते, मंगा रीडर तैयार है।"
            else -> "Hello, Manga Reader voice preview is ready."
        }
        tts?.speak(sampleText, TextToSpeech.QUEUE_FLUSH, null, "TEST_TTS")
    }

    private fun savePreferences() {
        val sourceCode = languages[sourceSpinner.selectedItemPosition].second
        val targetCode = languages[targetSpinner.selectedItemPosition].second
        val speed = 0.5f + (speedSeekBar.progress / 10f)
        val pitch = 0.5f + (pitchSeekBar.progress / 10f)
        val voiceName = if (availableVoices.isNotEmpty() && voiceSpinner.selectedItemPosition < availableVoices.size) {
            availableVoices[voiceSpinner.selectedItemPosition].name
        } else ""

        prefs.edit()
            .putString("source_lang", sourceCode)
            .putString("target_lang", targetCode)
            .putFloat("tts_speed", speed)
            .putFloat("tts_pitch", pitch)
            .putString("tts_voice_name", voiceName)
            .apply()
    }

    private fun checkPermissionsAndStart() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Please allow Display over other apps", Toast.LENGTH_LONG).show()
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
            return
        }
        val mpManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        screenCaptureLauncher.launch(mpManager.createScreenCaptureIntent())
    }

    private fun createCard(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(36, 32, 36, 32)
        background = GradientDrawable().apply {
            setColor(Color.parseColor("#1E1E1E"))
            cornerRadius = 24f
        }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(0, 0, 0, 32) }
    }

    private fun createSectionHeader(text: String) = TextView(this).apply {
        this.text = text
        textSize = 16f
        setTypeface(null, Typeface.BOLD)
        setTextColor(Color.WHITE)
        setPadding(0, 0, 0, 20)
    }

    private fun createLabel(text: String) = TextView(this).apply {
        this.text = text
        textSize = 13f
        setTextColor(Color.parseColor("#B0B0B0"))
        setPadding(0, 12, 0, 8)
    }

    private fun createSpinner(items: List<String>) = Spinner(this).apply {
        background = GradientDrawable().apply {
            setColor(Color.parseColor("#2C2C2C"))
            cornerRadius = 12f
        }
        setPadding(16, 16, 16, 16)
        adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_item, items).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(0, 0, 0, 16) }
    }

    private fun createButton(label: String, hexColor: String) = Button(this).apply {
        text = label
        textSize = 14f
        setTypeface(null, Typeface.BOLD)
        setTextColor(Color.WHITE)
        background = GradientDrawable().apply {
            setColor(Color.parseColor(hexColor))
            cornerRadius = 20f
        }
        gravity = Gravity.CENTER
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(0, 20, 0, 0) }
    }

    override fun onDestroy() {
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }
}
