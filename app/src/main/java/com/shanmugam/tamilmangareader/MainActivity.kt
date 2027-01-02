package com.shanmugam.tamilmangareader

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.pdf.PdfRenderer
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.Locale

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    private lateinit var prefs: SharedPreferences
    private var tts: TextToSpeech? = null
    private var isTtsReady = false
    private var translator: Translator? = null
    private val textRecognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    // Theme Colors (Black & Neon Green T2S Style)
    private val bgDark = Color.parseColor("#0B0F12")
    private val cardBg = Color.parseColor("#141A1E")
    private val cardStroke = Color.parseColor("#243038")
    private val neonGreen = Color.parseColor("#00E676")
    private val dimGrey = Color.parseColor("#455A64")
    private val textPrimary = Color.parseColor("#F5F7FA")
    private val textSecondary = Color.parseColor("#90A4AE")

    // Screen Navigation (Reader = Home, Settings = Gear Icon)
    private lateinit var rootFrame: FrameLayout
    private lateinit var readerView: View
    private lateinit var settingsView: View

    // PDF / Image Reader State
    private var pdfRenderer: PdfRenderer? = null
    private var pdfDescriptor: ParcelFileDescriptor? = null
    private var imageUris: List<Uri> = emptyList()
    private var currentPageIndex = 0
    private var totalPages = 0
    private var currentBitmap: Bitmap? = null
    private var lastReaderText = ""

    private lateinit var ivMangaPage: ImageView
    private lateinit var tvSubtitle: TextView
    private lateinit var tvPageCounter: TextView
    private lateinit var tvReaderStatus: TextView
    private lateinit var emptyStateLayout: LinearLayout

    // Settings State
    private val allLanguages: List<Pair<String, String>> by lazy {
        TranslateLanguage.getAllLanguages().map { code ->
            val locale = Locale(code)
            val displayName = locale.getDisplayLanguage(Locale.ENGLISH)
                .replaceFirstChar { it.uppercase() }
            code to "$displayName ($code)"
        }.sortedBy { it.second }
    }

    private var sourceLangCode = TranslateLanguage.ENGLISH
    private var targetLangCode = TranslateLanguage.TAMIL
    private var selectedVoiceName = ""
    private var selectedEnginePkg = ""
    private var speechRate = 1.1f
    private var speechPitch = 1.0f
    private var scrollSpeed = 65
    private var syncSensitivity = 80
    private var autoTranslate = true
    private var autoRead = true
    private var autoScroll = false
    private var syncScrollWithVoice = true

    private lateinit var tvSettingsStatus: TextView
    private lateinit var tvSourceLang: TextView
    private lateinit var tvTargetLang: TextView
    private lateinit var tvVoiceSelected: TextView
    private lateinit var tvVoiceWarning: TextView
    private lateinit var tvEngineSelected: TextView

    // Launchers
    private val filePickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            val first = uris[0]
            val mime = contentResolver.getType(first) ?: ""
            if (mime.contains("pdf")) {
                openPdf(first)
            } else {
                openImages(uris)
            }
        }
    }

    private val overlayPermLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (Settings.canDrawOverlays(this)) {
            requestScreenCapture()
        } else {
            Toast.makeText(this, "Overlay permission needed", Toast.LENGTH_SHORT).show()
        }
    }

    private val captureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            savePrefs()
            val intent = Intent(this, FloatingBubbleService::class.java).apply {
                putExtra("RESULT_CODE", result.resultCode)
                putExtra("DATA", result.data)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
            tvSettingsStatus.text = "● RUNNING • FLOATING BUBBLE ACTIVE"
            tvSettingsStatus.setTextColor(neonGreen)
            moveTaskToBack(true)
        } else {
            Toast.makeText(this, "Screen capture cancelled", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("GMV_PREFS", Context.MODE_PRIVATE)
        loadPrefs()
        tts = TextToSpeech(this, this)
        setupTranslator()

        rootFrame = FrameLayout(this).apply { setBackgroundColor(bgDark) }
        readerView = buildReaderUI()
        settingsView = buildSettingsUI().apply { visibility = View.GONE }

        rootFrame.addView(readerView)
        rootFrame.addView(settingsView)
        setContentView(rootFrame)
    }

    private fun showSettings(show: Boolean) {
        readerView.visibility = if (show) View.GONE else View.VISIBLE
        settingsView.visibility = if (show) View.VISIBLE else View.GONE
    }

    // ==================== 1. T2S READER HOME UI ====================
    private fun buildReaderUI(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bgDark)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // Top Bar (Logo + Import + Settings Gear)
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(10))
            setBackgroundColor(cardBg)
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(TextView(context).apply {
                text = "Gemini MangaVoice"
                textSize = 18f
                setTypeface(null, Typeface.BOLD)
                setTextColor(textPrimary)
            })
            tvReaderStatus = TextView(context).apply {
                text = "● OFFLINE READER READY"
                textSize = 10f
                setTextColor(neonGreen)
            }
            addView(tvReaderStatus)
        }

        val btnImport = TextView(this).apply {
            text = "+ PDF/IMG"
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.BLACK)
            background = roundBg(neonGreen, neonGreen, 8f)
            setPadding(dp(10), dp(7), dp(10), dp(7))
            setOnClickListener {
                filePickerLauncher.launch(arrayOf("application/pdf", "image/*"))
            }
        }

        val btnSettings = TextView(this).apply {
            text = "⚙"
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(textPrimary)
            background = roundBg(Color.parseColor("#1E272E"), cardStroke, 20f)
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginStart = dp(8) }
            setOnClickListener { showSettings(true) }
        }

        topBar.addView(titleCol)
        topBar.addView(btnImport)
        topBar.addView(btnSettings)
        root.addView(topBar)

        // Center Manga Page Viewer
        val viewerFrame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            setBackgroundColor(Color.parseColor("#080B0E"))
        }

        ivMangaPage = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        emptyStateLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(24), dp(24), dp(24))
            addView(TextView(context).apply {
                text = "📚"
                textSize = 44f
                gravity = Gravity.CENTER
            })
            addView(spacer(dp(10)))
            addView(TextView(context).apply {
                text = "Offline Manga & PDF Reader"
                textSize = 18f
                setTypeface(null, Typeface.BOLD)
                setTextColor(textPrimary)
                gravity = Gravity.CENTER
            })
            addView(spacer(dp(6)))
            addView(TextView(context).apply {
                text = "Open a PDF or Manga images to auto-translate & read aloud in Tamil."
                textSize = 12f
                setTextColor(textSecondary)
                gravity = Gravity.CENTER
            })
            addView(spacer(dp(18)))
            addView(Button(context).apply {
                text = "IMPORT PDF / MANGA IMAGES"
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.BLACK)
                background = roundBg(neonGreen, neonGreen, 10f)
                setPadding(dp(20), dp(12), dp(20), dp(12))
                setOnClickListener {
                    filePickerLauncher.launch(arrayOf("application/pdf", "image/*"))
                }
            })
            addView(spacer(dp(12)))
            addView(createSecondaryButton("OR START FLOATING BUBBLE (CHROME)") {
                showSettings(true)
            })
        }

        viewerFrame.addView(ivMangaPage)
        viewerFrame.addView(emptyStateLayout)
        root.addView(viewerFrame)

        // Bottom T2S Player & Subtitle Panel
        val bottomPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundBg(cardBg, cardStroke, 0f)
            setPadding(dp(14), dp(10), dp(14), dp(14))
        }

        tvSubtitle = TextView(this).apply {
            text = "Tap 'SCAN & READ' after opening a page..."
            textSize = 13f
            setTextColor(textPrimary)
            maxLines = 4
            background = roundBg(Color.parseColor("#0D1216"), cardStroke, 8f)
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        bottomPanel.addView(tvSubtitle)

        bottomPanel.addView(spacer(dp(10)))

        val controlsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        tvPageCounter = TextView(this).apply {
            text = "0 / 0"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(textSecondary)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val btnPrev = createCircleCtrl("⏮") {
            if (currentPageIndex > 0) {
                currentPageIndex--
                renderCurrentPage()
            }
        }
        val btnScanRead = TextView(this).apply {
            text = "文A  SCAN & READ"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.BLACK)
            background = roundBg(neonGreen, neonGreen, 20f)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(8)
                marginEnd = dp(8)
            }
            setOnClickListener { scanAndReadCurrentPage() }
        }
        val btnPlayPause = createCircleCtrl("▶") {
            toggleReaderSpeak()
        }
        val btnNext = createCircleCtrl("⏭") {
            if (currentPageIndex < totalPages - 1) {
                currentPageIndex++
                renderCurrentPage()
            }
        }

        controlsRow.addView(tvPageCounter)
        controlsRow.addView(btnPrev)
        controlsRow.addView(btnScanRead)
        controlsRow.addView(btnPlayPause)
        controlsRow.addView(spacerW(dp(6)))
        controlsRow.addView(btnNext)
        bottomPanel.addView(controlsRow)

        root.addView(bottomPanel)
        return root
    }

    private fun createCircleCtrl(label: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(textPrimary)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#1E272E"))
                setStroke(dp(1), cardStroke)
            }
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
            setOnClickListener { onClick() }
        }
    }

    private fun openPdf(uri: Uri) {
        try {
            closePdf()
            imageUris = emptyList()
            pdfDescriptor = contentResolver.openFileDescriptor(uri, "r") ?: return
            pdfRenderer = PdfRenderer(pdfDescriptor!!)
            totalPages = pdfRenderer?.pageCount ?: 0
            currentPageIndex = 0
            emptyStateLayout.visibility = View.GONE
            renderCurrentPage()
        } catch (e: Exception) {
            Toast.makeText(this, "PDF Error: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun openImages(uris: List<Uri>) {
        closePdf()
        imageUris = uris
        totalPages = uris.size
        currentPageIndex = 0
        emptyStateLayout.visibility = View.GONE
        renderCurrentPage()
    }

    private fun renderCurrentPage() {
        tts?.stop()
        tvPageCounter.text = "Page ${currentPageIndex + 1} / $totalPages"
        try {
            if (pdfRenderer != null) {
                val page = pdfRenderer!!.openPage(currentPageIndex)
                val bmp = Bitmap.createBitmap(page.width * 2, page.height * 2, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.WHITE)
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                page.close()
                currentBitmap = bmp
                ivMangaPage.setImageBitmap(bmp)
            } else if (imageUris.isNotEmpty()) {
                contentResolver.openInputStream(imageUris[currentPageIndex])?.use { stream ->
                    val bmp = BitmapFactory.decodeStream(stream)
                    currentBitmap = bmp
                    ivMangaPage.setImageBitmap(bmp)
                }
            }
            tvReaderStatus.text = "● PAGE READY • TAP SCAN & READ"
        } catch (e: Exception) {
            Toast.makeText(this, "Render Error: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun scanAndReadCurrentPage() {
        val bmp = currentBitmap ?: run {
            Toast.makeText(this, "Import a PDF or Image first", Toast.LENGTH_SHORT).show()
            return
        }
        tvReaderStatus.text = "● SCANNING OCR..."
        val input = InputImage.fromBitmap(bmp, 0)
        textRecognizer.process(input)
            .addOnSuccessListener { visionText ->
                val raw = visionText.text.trim()
                if (raw.isEmpty()) {
                    tvReaderStatus.text = "● NO TEXT FOUND"
                    tvSubtitle.text = "No text detected on this page."
                    return@addOnSuccessListener
                }
                if (autoTranslate) {
                    tvReaderStatus.text = "● TRANSLATING..."
                    setupTranslator()
                    translator?.downloadModelIfNeeded()
                        ?.addOnSuccessListener {
                            translator?.translate(raw)
                                ?.addOnSuccessListener { translated ->
                                    lastReaderText = translated
                                    tvSubtitle.text = translated
                                    tvReaderStatus.text = "● READING ALOUD..."
                                    speakText(translated)
                                }
                                ?.addOnFailureListener {
                                    tvReaderStatus.text = "● TRANSLATE FAILED"
                                }
                        }
                        ?.addOnFailureListener {
                            tvReaderStatus.text = "● DOWNLOAD MODEL IN SETTINGS"
                            Toast.makeText(this, "Open Settings → Download Offline Model", Toast.LENGTH_LONG).show()
                        }
                } else {
                    lastReaderText = raw
                    tvSubtitle.text = raw
                    speakText(raw)
                }
            }
            .addOnFailureListener {
                tvReaderStatus.text = "● OCR FAILED"
            }
    }

    private fun speakText(text: String) {
        if (!isTtsReady) return
        tts?.setSpeechRate(speechRate)
        tts?.setPitch(speechPitch)
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "GMV_READER")
    }

    private fun toggleReaderSpeak() {
        if (tts?.isSpeaking == true) {
            tts?.stop()
            tvReaderStatus.text = "● PAUSED"
        } else if (lastReaderText.isNotEmpty()) {
            speakText(lastReaderText)
            tvReaderStatus.text = "● READING ALOUD..."
        } else {
            scanAndReadCurrentPage()
        }
    }

    private fun closePdf() {
        try {
            pdfRenderer?.close()
            pdfDescriptor?.close()
        } catch (_: Exception) {}
        pdfRenderer = null
        pdfDescriptor = null
    }

    // ==================== 2. SETTINGS SCREEN UI ====================
    private fun buildSettingsUI(): View {
        val scrollView = ScrollView(this).apply {
            setBackgroundColor(bgDark)
            isFillViewport = true
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(20), dp(16), dp(28))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_    subtitle = "ML Kit Offline Engine (Zero Filter)",
                initialOn = autoTranslate,
                onToggle = { isOn ->
                    autoTranslate = isOn
                    savePrefs()
                }
            )
        )

        root.addView(spacer(dp(12)))

        // Section 3: Auto-Read Aloud (TTS) Card with Rate & Pitch Sliders
        val ttsCard = createToggleCard(
            title = "Auto-Read Aloud (TTS)",
            subtitle = "T2S Voice Engine • Rate & Pitch Sensitivity",
            initialOn = autoRead,
            onToggle = { isOn ->
                autoRead = isOn
                savePrefs()
            }
        )
        ttsCard.addView(
            createSensitivitySlider(
                label = "Speech Rate",
                min = 5,
                max = 25,
                value = (speechRate * 10).toInt(),
                format = { v -> String.format(Locale.US, "%.1fx", v / 10f) },
                onChanged = { v ->
                    speechRate = v / 10f
                    tts?.setSpeechRate(speechRate)
                    savePrefs()
                }
            )
        )
        ttsCard.addView(
            createSensitivitySlider(
                label = "Speech Pitch",
                min = 5,
                max = 20,
                value = (speechPitch * 10).toInt(),
                format = { v -> String.format(Locale.US, "%.1fx", v / 10f) },
                onChanged = { v ->
                    speechPitch = v / 10f
                    tts?.setPitch(speechPitch)
                    savePrefs()
                }
            )
        )
        root.addView(ttsCard)

        root.addView(spacer(dp(12)))

        // Section 4: Auto-Scroll Card
        val scrollCard = createToggleCard(
            title = "Auto-Scroll",
            subtitle = "Off = Manual 1-Tap Scan per page",
            initialOn = autoScroll,
            onToggle = { isOn ->
                autoScroll = isOn
                savePrefs()
            }
        )
        scrollCard.addView(
            createSensitivitySlider(
                label = "Scroll Speed",
                min = 10,
                max = 100,
                value = scrollSpeed,
                format = { v -> "$v%" },
                onChanged = { v ->
                    scrollSpeed = v
                    savePrefs()
                }
            )
        )
        root.addView(scrollCard)

        root.addView(spacer(dp(12)))

        // Section 5: Sync Scroll with Voice Rate
        val syncCard = createToggleCard(
            title = "Sync Scroll with Voice Rate",
            subtitle = "Pace scales dynamically with TTS speech rate",
            initialOn = syncScrollWithVoice,
            onToggle = { isOn ->
                syncScrollWithVoice = isOn
                savePrefs()
            }
        )
        syncCard.addView(
            createSensitivitySlider(
                label = "Sync Sensitivity",
                min = 10,
                max = 100,
                value = syncSensitivity,
                format = { v -> "$v%" },
                onChanged = { v ->
                    syncSensitivity = v
                    savePrefs()
                }
            )
        )
        root.addView(syncCard)

        root.addView(spacer(dp(14)))

        // Section 6: Speech Engine & Online/Offline Voice Picker Card
        val voiceCard = createCard("Speech Engine & Voice Data")
        val enginePair = createSelectorRow("Speech Engine", "Google / System Default") {
            showEnginePickerDialog()
        }
        voiceCard.addView(enginePair.first)
        tvEngineSelected = enginePair.second

        voiceCard.addView(spacer(dp(10)))

        val voicePair = createSelectorRow("Speech Voice (Online / Offline)", "Loading voices...") {
            showSearchableVoiceDialog()
        }
        voiceCard.addView(voicePair.first)
        tvVoiceSelected = voicePair.second

        tvVoiceWarning = TextView(this).apply {
            text = "* Online voice uses network data and may have higher latency."
            textSize = 11f
            setTextColor(textSecondary)
            visibility = View.GONE
            setPadding(0, dp(6), 0, 0)
        }
        voiceCard.addView(tvVoiceWarning)

        val voiceBtnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(12), 0, 0)
        }
        val testVoiceBtn = createSecondaryButton("TEST VOICE").apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(8) }
            setOnClickListener { testSelectedVoice() }
        }
        val manageVoiceBtn = createSecondaryButton("MANAGE VOICE DATA").apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f)
            setOnClickListener {
                try {
                    startActivity(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA))
                } catch (e: Exception) {
                    Toast.makeText(this@MainActivity, "Open System TTS Settings", Toast.LENGTH_SHORT).show()
                }
            }
        }
        voiceBtnRow.addView(testVoiceBtn)
        voiceBtnRow.addView(manageVoiceBtn)
        voiceCard.addView(voiceBtnRow)
        root.addView(voiceCard)

        root.addView(spacer(dp(20)))

        // Action Buttons
        val startBtn = Button(this).apply {
            text = "SAVE & START FLOATING BUBBLE"
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.BLACK)
            background = roundBg(neonGreen, neonGreen, 10f)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52))
            setOnClickListener {
                savePrefs()
                checkOverlayAndStart()
            }
        }
        root.addView(startBtn)

        root.addView(spacer(dp(10)))

        val stopBtn = createSecondaryButton("STOP FLOATING BUBBLE").apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46))
            setOnClickListener {
                stopService(Intent(this@MainActivity, FloatingBubbleService::class.java))
                tvStatus.text = "● STOPPED • 100% OFFLINE MODE"
                tvStatus.setTextColor(textSecondary)
            }
        }
        root.addView(stopBtn)

        scrollView.addView(root)
        return scrollView
    }

    private fun updateVoiceUI() {
        val voices = tts?.voices ?: return
        val current = voices.find { it.name == selectedVoiceName }
        if (current != null) {
            val tag = if (current.isNetworkConnectionRequired) "Online" else "Offline"
            val langName = current.locale.getDisplayLanguage(Locale.ENGLISH)
            tvVoiceSelected.text = "$langName - ${current.name} [$tag]"
            tvVoiceWarning.visibility = if (current.isNetworkConnectionRequired) View.VISIBLE else View.GONE
        } else {
            tvVoiceSelected.text = "Tap to choose Voice (Online / Offline)"
            tvVoiceWarning.visibility = View.GONE
        }
        val defaultEngine = tts?.defaultEngine ?: "System Default"
        tvEngineSelected.text = if (selectedEnginePkg.isNotEmpty()) selectedEnginePkg else defaultEngine
    }

    private fun showSearchableLanguageDialog(title: String, onSelected: (String) -> Unit) {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(8))
        }
        val searchBox = EditText(this).apply {
            hint = "Search language..."
            setSingleLine()
        }
        val listView = ListView(this)
        val filtered = allLanguages.toMutableList()
        val adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, filtered.map { it.second }.toMutableList())
        listView.adapter = adapter

        searchBox.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val q = s?.toString()?.trim()?.lowercase() ?: ""
                filtered.clear()
                filtered.addAll(allLanguages.filter { it.second.lowercase().contains(q) })
                adapter.clear()
                adapter.addAll(filtered.map { it.second })
                adapter.notifyDataSetChanged()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        container.addView(searchBox)
        container.addView(listView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(360)))

        val dialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setView(container)
            .setNegativeButton("Cancel", null)
            .create()

        listView.setOnItemClickListener { _, _, position, _ ->
            onSelected(filtered[position].first)
            dialog.dismiss()
        }
        dialog.show()
    }

    private fun showEnginePickerDialog() {
        val engines = tts?.engines ?: emptyList()
        if (engines.isEmpty()) {
            Toast.makeText(this, "No TTS engines found", Toast.LENGTH_SHORT).show()
            return
        }
        val names = engines.map { it.label }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Select Speech Engine")
            .setItems(names) { _, which ->
                selectedEnginePkg = engines[which].name
                tts?.shutdown()
                tts = TextToSpeech(this, this, selectedEnginePkg)
                savePrefs()
            }
            .show()
    }

    private fun showSearchableVoiceDialog() {
        val voices = tts?.voices?.sortedWith(
            compareBy<Voice> { it.locale.getDisplayLanguage(Locale.ENGLISH) }
                              .thenBy { it.isNetworkConnectionRequired }
                .thenBy { it.name }
        ) ?: emptyList()

        if (voices.isEmpty()) {
            Toast.makeText(this, "No TTS voices found on device", Toast.LENGTH_SHORT).show()
            return
        }

        val voiceItems = voices.map { v ->
            val mode = if (v.isNetworkConnectionRequired) "Online 📶" else "Offline"
            val lang = v.locale.getDisplayLanguage(Locale.ENGLISH)
            v to "$lang • Voice (${v.name}) [$mode]"
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(8))
        }
        val searchBox = EditText(this).apply {
            hint = "Search voice (e.g. Tamil, Online, Japanese)..."
            setSingleLine()
        }
        val listView = ListView(this)
        val filtered = voiceItems.toMutableList()
        val adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, filtered.map { it.second }.toMutableList())
        listView.adapter = adapter

        searchBox.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val q = s?.toString()?.trim()?.lowercase() ?: ""
                filtered.clear()
                filtered.addAll(voiceItems.filter { it.second.lowercase().contains(q) })
                adapter.clear()
                adapter.addAll(filtered.map { it.second })
                adapter.notifyDataSetChanged()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        container.addView(searchBox)
        container.addView(listView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(380)))

        val dialog = AlertDialog.Builder(this)
            .setTitle("Select Speech Voice (Online / Offline)")
            .setView(container)
            .setNegativeButton("Cancel", null)
            .create()

        listView.setOnItemClickListener { _, _, position, _ ->
            val chosen = filtered[position].first
            selectedVoiceName = chosen.name
            tts?.voice = chosen
            savePrefs()
            updateVoiceUI()
            dialog.dismiss()
        }
        dialog.show()
    }

    private fun testSelectedVoice() {
        if (!isTtsReady) {
            Toast.makeText(this, "TTS initializing...", Toast.LENGTH_SHORT).show()
            return
        }
        tts?.setSpeechRate(speechRate)
        tts?.setPitch(speechPitch)
        val sample = when (targetLangCode) {
            "ta" -> "வணக்கம், ஜெமினி மங்காவாய்ஸ் தயாராக உள்ளது."
            "hi" -> "नमस्ते, जेमिनी मंगावॉइस तैयार है।"
            "ja" -> "こんにちは、ジェミニ・マンガボイスです。"
            else -> "Hello, Gemini MangaVoice is ready to read."
        }
        tts?.speak(sample, TextToSpeech.QUEUE_FLUSH, null, "TEST_VOICE")
    }

    private fun downloadMlKitModel() {
        tvStatus.text = "● DOWNLOADING MODEL ($sourceLangCode → $targetLangCode)..."
        val options = TranslatorOptions.Builder()
            .setSourceLanguage(sourceLangCode)
            .setTargetLanguage(targetLangCode)
            .build()
        val translator = Translation.getClient(options)
        translator.downloadModelIfNeeded()
            .addOnSuccessListener {
                tvStatus.text = "● MODEL READY • OFFLINE ($sourceLangCode → $targetLangCode)"
                Toast.makeText(this, "Offline model downloaded!", Toast.LENGTH_SHORT).show()
                translator.close()
            }
            .addOnFailureListener { e ->
                tvStatus.text = "● MODEL DOWNLOAD FAILED"
                Toast.makeText(this, "Error: ${e.message}", Toast.LENGTH_SHORT).show()
                translator.close()
            }
    }

    private fun checkOverlayAndStart() {
        if (!Settings.canDrawOverlays(this)) {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            overlayPermLauncher.launch(intent)
        } else {
            requestScreenCapture()
        }
    }

    private fun requestScreenCapture() {
        val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        captureLauncher.launch(mgr.createScreenCaptureIntent())
    }

    private fun createCard(title: String): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundBg(cardBg, cardStroke, 12f)
            setPadding(dp(14), dp(14), dp(14), dp(14))
            addView(TextView(context).apply {
                text = title
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                setTextColor(textPrimary)
                setPadding(0, 0, 0, dp(10))
            })
        }
    }

    private fun createToggleCard(
        title: String,
        subtitle: String,
        initialOn: Boolean,
        onToggle: (Boolean) -> Unit
    ): LinearLayout {
        var state = initialOn
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundBg(cardBg, cardStroke, 12f)
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(TextView(context).apply {
                text = title
                textSize = 15f
                setTypeface(null, Typeface.BOLD)
                setTextColor(textPrimary)
            })
            addView(TextView(context).apply {
                text = subtitle
                textSize = 11f
                setTextColor(textSecondary)
            })
        }

        val dotContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        val dot = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(14), dp(14)).apply { marginEnd = dp(6) }
        }
        val label = TextView(this).apply {
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
        }

        fun renderDot() {
            dot.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (state) neonGreen else dimGrey)
                if (state) setStroke(dp(2), Color.parseColor("#8000E676"))
            }
            label.text = if (state) "ON" else "OFF"
            label.setTextColor(if (state) neonGreen else textSecondary)
        }
        renderDot()

        dotContainer.addView(dot)
        dotContainer.addView(label)
        dotContainer.setOnClickListener {
            state = !state
            renderDot()
            onToggle(state)
        }

        topRow.addView(textCol)
        topRow.addView(dotContainer)
        card.addView(topRow)
        return card
    }

    private fun createSensitivitySlider(
        label: String,
        min: Int,
        max: Int,
        value: Int,
        format: (Int) -> String,
        onChanged: (Int) -> Unit
    ): View {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(10), 0, 0)
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val tvLabel = TextView(this).apply {
            text = label
            textSize = 12f
            setTextColor(textSecondary)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val tvVal = TextView(this).apply {
            text = format(value)
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(neonGreen)
        }
        header.addView(tvLabel)
        header.addView(tvVal)
        wrap.addView(header)

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, 0)
        }
        val seekBar = SeekBar(this).apply {
            this.max = max - min
            progress = (value - min).coerceIn(0, max - min)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            progressDrawable.setTint(neonGreen)
            thumb.setTint(neonGreen)
        }
        val btnMinus = createStepButton("-") {
            if (seekBar.progress > 0) seekBar.progress -= 1
        }
        val btnPlus = createStepButton("+") {
            if (seekBar.progress < seekBar.max) seekBar.progress += 1
        }

        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                val actual = p + min
                tvVal.text = format(actual)
                onChanged(actual)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        row.addView(seekBar)
        row.addView(spacerW(dp(6)))
        row.addView(btnMinus)
        row.addView(spacerW(dp(4)))
        row.addView(btnPlus)
        wrap.addView(row)
        return wrap
    }

    private fun createStepButton(text: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            this.text = text
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(textPrimary)
            background = roundBg(Color.parseColor("#1E272E"), cardStroke, 6f)
            layoutParams = LinearLayout.LayoutParams(dp(30), dp(30))
            setOnClickListener { onClick() }
        }
    }

    private fun createSelectorRow(label: String, value: String, onClick: () -> Unit): Pair<LinearLayout, TextView> {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        wrap.addView(TextView(this).apply {
            text = label
            textSize = 11f
            setTextColor(textSecondary)
            setPadding(0, 0, 0, dp(4))
        })
        val tvVal = TextView(this).apply {
            text = value
            textSize = 14f
            setTextColor(textPrimary)
            background = roundBg(Color.parseColor("#1B2329"), cardStroke, 8f)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setOnClickListener { onClick() }
        }
        wrap.addView(tvVal)
        return wrap to tvVal
    }

    private fun createSecondaryButton(text: String, onClick: () -> Unit = {}): Button {
        return Button(this).apply {
            this.text = text
            textSize = 12f
            setTextColor(neonGreen)
            background = roundBg(Color.parseColor("#1B2329"), neonGreen, 8f)
            setOnClickListener { onClick() }
        }
    }

    private fun roundBg(fill: Int, stroke: Int, radiusDp: Float): GradientDrawable {
        return GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dp(radiusDp.toInt()).toFloat()
            setStroke(dp(1), stroke)
        }
    }

    private fun getLangDisplay(code: String): String {
        return allLanguages.find { it.first == code }?.second ?: code
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun spacer(h: Int): View = View(this).apply { layoutParams = LinearLayout.LayoutParams(1, h) }
    private fun spacerW(w: Int): View = View(this).apply { layoutParams = LinearLayout.LayoutParams(w, 1) }

    override fun onDestroy() {
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }
}
  
