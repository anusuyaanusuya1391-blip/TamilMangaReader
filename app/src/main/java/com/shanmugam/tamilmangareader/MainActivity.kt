package com.shanmugam.tamilmangareader

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.graphics.pdf.PdfRenderer
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.text.Editable
import android.text.StaticLayout
import android.text.TextPaint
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

    private val bgDark = Color.parseColor("#0B0F12")
    private val cardBg = Color.parseColor("#141A1E")
    private val cardStroke = Color.parseColor("#243038")
    private val neonGreen = Color.parseColor("#00E676")
    private val textPrimary = Color.parseColor("#F5F7FA")
    private val textSecondary = Color.parseColor("#90A4AE")

    private lateinit var rootFrame: FrameLayout
    private lateinit var readerView: View
    private lateinit var settingsView: View

    private var pdfRenderer: PdfRenderer? = null
    private var pdfDescriptor: ParcelFileDescriptor? = null
    private var imageUris: List<Uri> = emptyList()
    private var currentPageIndex = 0
    private var totalPages = 0
    private var currentBitmap: Bitmap? = null
    private var lastReaderText = ""
    private var isSpeakingNow = false

    private lateinit var ivMangaPage: ImageView
    private lateinit var tvSubtitle: TextView
    private lateinit var tvPageCounter: TextView
    private lateinit var tvReaderStatus: TextView
    private lateinit var btnPlayPause: TextView
    private lateinit var emptyStateLayout: LinearLayout

    private val allLanguages: List<Pair<String, String>> by lazy {
        TranslateLanguage.getAllLanguages().map { code ->
            val name = Locale(code).getDisplayLanguage(Locale.ENGLISH).replaceFirstChar { it.uppercase() }
            code to "$name ($code)"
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
    private var overlayOnImage = true

    private lateinit var tvSettingsStatus: TextView
    private lateinit var tvSourceLang: TextView
    private lateinit var tvTargetLang: TextView
    private lateinit var tvVoiceSelected: TextView
    private lateinit var tvVoiceWarning: TextView
    private lateinit var tvEngineSelected: TextView

    private val filePickerLauncher = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            val mime = contentResolver.getType(uris[0]) ?: ""
            if (mime.contains("pdf")) openPdf(uris[0]) else openImages(uris)
        }
    }

    private val overlayPermLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (Settings.canDrawOverlays(this)) requestScreenCapture()
        else Toast.makeText(this, "Overlay permission needed", Toast.LENGTH_SHORT).show()
    }

    private val captureLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            savePrefs()
            val intent = Intent(this, FloatingBubbleService::class.java).apply {
                putExtra("RESULT_CODE", result.resultCode)
                putExtra("DATA", result.data)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
            tvSettingsStatus.text = "● RUNNING • FLOATING BUBBLE ACTIVE"
            tvSettingsStatus.setTextColor(neonGreen)
            moveTaskToBack(true)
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

     // ==================== READER HOME UI ====================
    private fun buildReaderUI(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bgDark)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // Top Bar (Title + Status + Import + Settings Gear)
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
            background = roundBg(neonGreen, neonGreen, 8)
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
            background = roundBg(Color.parseColor("#1E272E"), cardStroke, 20)
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply {
                marginStart = dp(8)
            }
            setOnClickListener { showSettings(true) }
        }

        topBar.addView(titleCol)
        topBar.addView(btnImport)
        topBar.addView(btnSettings)
        root.addView(topBar)

        // Center Manga Page Viewer (Scrollable for tall images)
        val viewerFrame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
            setBackgroundColor(Color.parseColor("#080B0E"))
        }

        val imageScroll = ScrollView(this).apply {
            isFillViewport = true
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        ivMangaPage = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            adjustViewBounds = true
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        imageScroll.addView(ivMangaPage)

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
                text = "Open a PDF or Manga images to translate directly on the image & read aloud."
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
                background = roundBg(neonGreen, neonGreen, 10)
                setPadding(dp(20), dp(12), dp(20), dp(12))
                setOnClickListener {
                    filePickerLauncher.launch(arrayOf("application/pdf", "image/*"))
                }
            })
            addView(spacer(dp(12)))
            addView(createSecondaryButton("OPEN SETTINGS / FLOATING BUBBLE") {
                showSettings(true)
            })
        }

        viewerFrame.addView(imageScroll)
        viewerFrame.addView(emptyStateLayout)
        root.addView(viewerFrame)
        // Bottom Player & Subtitle Panel (T2S Style)
        val bottomPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(cardBg)
            setPadding(dp(14), dp(10), dp(14), dp(14))
        }

        tvSubtitle = TextView(this).apply {
            text = "Open a PDF/Image and tap 'SCAN' to translate on-image & read aloud..."
            textSize = 12f
            setTextColor(textPrimary)
            maxLines = 3
            background = roundBg(Color.parseColor("#0D1216"), cardStroke, 8)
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

        val btnScan = TextView(this).apply {
            text = "文A  SCAN"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.BLACK)
            background = roundBg(neonGreen, neonGreen, 20)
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

        btnPlayPause = createCircleCtrl("▶") {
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
        controlsRow.addView(btnScan)
        controlsRow.addView(btnPlayPause)
        controlsRow.addView(spacerW(dp(6)))
        controlsRow.addView(btnNext)

        bottomPanel.addView(controlsRow)
        root.addView(bottomPanel)
        return root
    }
     // ==================== SETTINGS UI (PART 1) ====================
    private fun buildSettingsUI(): View {
        val scroll = ScrollView(this).apply {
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

        // Settings Header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(8))
        }
        header.addView(TextView(this).apply {
            text = "←"
            textSize = 22f
            setTextColor(neonGreen)
            setPadding(0, 0, dp(12), 0)
            setOnClickListener { showSettings(false) }
        })
        header.addView(TextView(this).apply {
            text = "Settings & Bubble"
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
            setTextColor(textPrimary)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        root.addView(header)

        tvSettingsStatus = TextView(this).apply {
            text = "● READY • 100% OFFLINE MODE"
            textSize = 12f
            setTextColor(neonGreen)
            setPadding(0, 0, 0, dp(14))
        }
        root.addView(tvSettingsStatus)

        // Translation Languages Card
        val langCard = createCard("Translation Languages (50+ Searchable)")
        val srcPair = createSelectorRow("From (Source Language)", getLangDisplay(sourceLangCode)) {
            showSearchableLanguageDialog("Select Source Language") { code ->
                sourceLangCode = code
                tvSourceLang.text = getLangDisplay(code)
                savePrefs()
            }
        }
        langCard.addView(srcPair.first)
        tvSourceLang = srcPair.second
        langCard.addView(spacer(dp(10)))

        val tgtPair = createSelectorRow("To (Target Language)", getLangDisplay(targetLangCode)) {
            showSearchableLanguageDialog("Select Target Language") { code ->
                targetLangCode = code
                tvTargetLang.text = getLangDisplay(code)
                autoSelectVoiceForTarget(forceIfEmpty = true)
                updateVoiceUI()
                savePrefs()
            }
        }
        langCard.addView(tgtPair.first)
        tvTargetLang = tgtPair.second
        langCard.addView(spacer(dp(12)))

        langCard.addView(createSecondaryButton("DOWNLOAD OFFLINE TRANSLATION MODEL") {
            downloadMlKitModel()
        })
        root.addView(langCard)

        root.addView(spacer(dp(12)))

        // Auto-Translate & On-Image Overlay Toggles
        root.addView(createToggleCard(
            "Auto-Translate on Scan",
            "ML Kit Offline Translation Engine",
            autoTranslate
        ) {
            autoTranslate = it
            savePrefs()
        })

        root.addView(spacer(dp(10)))

        root.addView(createToggleCard(
            "Translate Directly on Image",
            "Draws translated text over manga speech bubbles",
            overlayOnImage
        ) {
            overlayOnImage = it
            savePrefs()
        })

        root.addView(spacer(dp(12)))
                // ==================== SETTINGS UI (PART 2) ====================
        // TTS & Reading Controls Card
        val ttsCard = createCard("Reading & Voice Controls")
        ttsCard.addView(createToggleCard(
            "Auto-Read Aloud (TTS)",
            "Automatically speaks translated manga text",
            autoRead
        ) {
            autoRead = it
            savePrefs()
        })
        ttsCard.addView(createSensitivitySlider(
            "Speech Rate (Speed)", 5, 25, (speechRate * 10).toInt(),
            { v -> String.format(Locale.US, "%.1fx", v / 10f) }
        ) { v ->
            speechRate = v / 10f
            tts?.setSpeechRate(speechRate)
            savePrefs()
        })
        ttsCard.addView(createSensitivitySlider(
            "Speech Pitch (Tone)", 5, 20, (speechPitch * 10).toInt(),
            { v -> String.format(Locale.US, "%.1fx", v / 10f) }
        ) { v ->
            speechPitch = v / 10f
            tts?.setPitch(speechPitch)
            savePrefs()
        })
        root.addView(ttsCard)

        root.addView(spacer(dp(12)))

        // Auto-Scroll & Sync Sensitivity Card
        val scrollCard = createCard("Auto-Scroll & Sync Sensitivity")
        scrollCard.addView(createToggleCard(
            "Auto-Scroll Page",
            "Scrolls manga automatically while reading",
            autoScroll
        ) {
            autoScroll = it
            savePrefs()
        })
        scrollCard.addView(spacer(dp(8)))
        scrollCard.addView(createToggleCard(
            "Sync Scroll With Voice",
            "Matches scroll pace to TTS speech",
            syncScrollWithVoice
        ) {
            syncScrollWithVoice = it
            savePrefs()
        })
        scrollCard.addView(createSensitivitySlider(
            "Scroll Speed", 10, 100, scrollSpeed,
            { v -> "$v%" }
        ) { v ->
            scrollSpeed = v
            savePrefs()
        })
        scrollCard.addView(createSensitivitySlider(
            "Sync Sensitivity", 10, 100, syncSensitivity,
            { v -> "$v%" }
        ) { v ->
            syncSensitivity = v
            savePrefs()
        })
        root.addView(scrollCard)

        root.addView(spacer(dp(12)))

        // Speech Engine & Voice Data Card
        val voiceCard = createCard("Speech Engine & Voice Data")
        val engPair = createSelectorRow("Speech Engine", "Google / System Default") {
            showEnginePickerDialog()
        }
        voiceCard.addView(engPair.first)
        tvEngineSelected = engPair.second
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
        voiceBtnRow.addView(createSecondaryButton("TEST VOICE") {
            testSelectedVoice()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(8) }
        })
        voiceBtnRow.addView(createSecondaryButton("MANAGE VOICE") {
            try {
                startActivity(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA))
            } catch (_: Exception) {}
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f)
        })
        voiceCard.addView(voiceBtnRow)
        root.addView(voiceCard)

        root.addView(spacer(dp(18)))

        // Start / Stop Floating Bubble Buttons
        root.addView(Button(this).apply {
            text = "SAVE & START FLOATING BUBBLE"
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.BLACK)
            background = roundBg(neonGreen, neonGreen, 10)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52)
            )
            setOnClickListener {
                savePrefs()
                checkOverlayAndStart()
            }
        })

        root.addView(spacer(dp(10)))

        root.addView(createSecondaryButton("STOP FLOATING BUBBLE") {
            stopService(Intent(this@MainActivity, FloatingBubbleService::class.java))
            tvSettingsStatus.text = "● STOPPED • 100% OFFLINE MODE"
            tvSettingsStatus.setTextColor(textSecondary)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46)
            )
        })

        scroll.addView(root)
        return scroll
    }
        // ==================== PDF & IMAGE READER ENGINE ====================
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
        stopSpeakingAndResetIcon()
        tvPageCounter.text = "Page ${currentPageIndex + 1} / $totalPages"
        try {
            if (pdfRenderer != null) {
                val page = pdfRenderer!!.openPage(currentPageIndex)
                val bmp = Bitmap.createBitmap(
                    page.width * 2, page.height * 2, Bitmap.Config.ARGB_8888
                )
                bmp.eraseColor(Color.WHITE)
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                page.close()
                currentBitmap = bmp
                ivMangaPage.setImageBitmap(bmp)
            } else if (imageUris.isNotEmpty()) {
                contentResolver.openInputStream(imageUris[currentPageIndex])?.use {
                    currentBitmap = BitmapFactory.decodeStream(it)
                    ivMangaPage.setImageBitmap(currentBitmap)
                }
            }
            lastReaderText = ""
            tvReaderStatus.text = "● READY • TAP SCAN"
            tvReaderStatus.setTextColor(neonGreen)
        } catch (e: Exception) {
            Toast.makeText(this, "Render Error: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun scanAndReadCurrentPage() {
        val baseBmp = currentBitmap ?: return Toast.makeText(
            this, "Import a PDF or Image first", Toast.LENGTH_SHORT
        ).show()

        stopSpeakingAndResetIcon()
        tvReaderStatus.text = "● SCANNING TEXT..."
        tvReaderStatus.setTextColor(Color.parseColor("#FFD54F"))

        val image = InputImage.fromBitmap(baseBmp, 0)
        textRecognizer.process(image)
            .addOnSuccessListener { visionText ->
                val blocks = visionText.textBlocks.filter {
                    it.text.trim().isNotEmpty() && it.boundingBox != null
                }
                if (blocks.isEmpty()) {
                    tvReaderStatus.text = "● NO TEXT FOUND"
                    tvReaderStatus.setTextColor(textSecondary)
                    return@addOnSuccessListener
                }

                if (!autoTranslate) {
                    val combined = blocks.joinToString(" ") { it.text.replace("\n", " ").trim() }
                    lastReaderText = combined
                    tvSubtitle.text = combined
                    if (autoRead) speakText(combined) else {
                        tvReaderStatus.text = "● READY"
                        tvReaderStatus.setTextColor(neonGreen)
                    }
                    return@addOnSuccessListener
                }

                tvReaderStatus.text = "● TRANSLATING ON IMAGE..."
                setupTranslator()
                translator?.downloadModelIfNeeded()
                    ?.addOnSuccessListener {
                        translateBlocksAndDraw(baseBmp, blocks)
                    }
                    ?.addOnFailureListener {
                        tvReaderStatus.text = "● DOWNLOAD MODEL IN SETTINGS"
                        tvReaderStatus.setTextColor(Color.parseColor("#FF5252"))
                        Toast.makeText(
                            this,
                            "Open ⚙ Settings and download offline translation model",
                            Toast.LENGTH_LONG
                        ).show()
                    }
            }
            .addOnFailureListener {
                tvReaderStatus.text = "● OCR FAILED"
                tvReaderStatus.setTextColor(Color.parseColor("#FF5252"))
            }
    }

    private fun translateBlocksAndDraw(
        baseBmp: Bitmap,
        blocks: List<com.google.mlkit.vision.text.Text.TextBlock>
    ) {
        val overlayBmp = baseBmp.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(overlayBmp)
        val bgPaint = Paint().apply {
            color = Color.argb(235, 255, 255, 255)
            style = Paint.Style.FILL
        }
        val borderPaint = Paint().apply {
            color = Color.argb(180, 0, 200, 100)
            style = Paint.Style.STROKE
            strokeWidth = 2f
        }

        val translatedPairs = MutableList<String?>(blocks.size) { null }
        var completed = 0

        blocks.forEachIndexed { idx, block ->
            val raw = block.text.replace("\n", " ").trim()
            val rect = block.boundingBox!!
            translator?.translate(raw)
                ?.addOnSuccessListener { translated ->
                    translatedPairs[idx] = translated
                    if (overlayOnImage) {
                        drawTranslatedBox(canvas, rect, translated, bgPaint, borderPaint)
                    }
                }
                ?.addOnFailureListener {
                    translatedPairs[idx] = raw
                }
                ?.addOnCompleteListener {
                    completed++
                    if (completed == blocks.size) {
                        if (overlayOnImage) {
                            ivMangaPage.setImageBitmap(overlayBmp)
                        }
                        val fullText = translatedPairs.filterNotNull().joinToString(" ")
                        lastReaderText = fullText
                        tvSubtitle.text = fullText
                        if (autoRead) {
                            speakText(fullText)
                        } else {
                            tvReaderStatus.text = "● TRANSLATED"
                            tvReaderStatus.setTextColor(neonGreen)
                        }
                    }
                }
        }
    }

    private fun drawTranslatedBox(
        canvas: Canvas,
        rect: Rect,
        text: String,
        bgPaint: Paint,
        borderPaint: Paint
    ) {
        val pad = 6
        val drawRect = RectF(
            (rect.left - pad).coerceAtLeast(0).toFloat(),
            (rect.top - pad).coerceAtLeast(0).toFloat(),
            (rect.right + pad).coerceAtMost(canvas.width).toFloat(),
            (rect.bottom + pad).coerceAtMost(canvas.height).toFloat()
        )
        canvas.drawRoundRect(drawRect, 6f, 6f, bgPaint)
        canvas.drawRoundRect(drawRect, 6f, 6f, borderPaint)

        val boxW = drawRect.width().toInt().coerceAtLeast(20)
        val textSizePx = (drawRect.height() * 0.28f).coerceIn(14f, 34f)
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = textSizePx
            typeface = Typeface.DEFAULT_BOLD
        }

        val layout = StaticLayout.Builder
            .obtain(text, 0, text.length, tp, boxW - 8)
            .setAlignment(android.text.Layout.Alignment.ALIGN_CENTER)
            .setIncludePad(false)
            .build()

        canvas.save()
        val dy = drawRect.top + ((drawRect.height() - layout.height) / 2f).coerceAtLeast(2f)
        canvas.translate(drawRect.left + 4f, dy)
        layout.draw(canvas)
        canvas.restore()
    }
        // ==================== TTS PLAY/PAUSE & TRANSLATOR ====================
    private fun speakText(text: String) {
        if (!isTtsReady || text.isBlank()) return
        tts?.setSpeechRate(speechRate)
        tts?.setPitch(speechPitch)
        val params = Bundle().apply {
            putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, "GMV_READ")
        }
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, params, "GMV_READ")
        isSpeakingNow = true
        updatePlayPauseUI()
        tvReaderStatus.text = "● READING ALOUD..."
        tvReaderStatus.setTextColor(neonGreen)
    }

    private fun toggleReaderSpeak() {
        if (isSpeakingNow || tts?.isSpeaking == true) {
            stopSpeakingAndResetIcon()
            tvReaderStatus.text = "● PAUSED"
            tvReaderStatus.setTextColor(Color.parseColor("#FFD54F"))
        } else if (lastReaderText.isNotEmpty()) {
            speakText(lastReaderText)
        } else {
            scanAndReadCurrentPage()
        }
    }

    private fun stopSpeakingAndResetIcon() {
        tts?.stop()
        isSpeakingNow = false
        updatePlayPauseUI()
    }

    private fun updatePlayPauseUI() {
        runOnUiThread {
            if (::btnPlayPause.isInitialized) {
                btnPlayPause.text = if (isSpeakingNow) "⏸" else "▶"
                btnPlayPause.setTextColor(if (isSpeakingNow) neonGreen else textPrimary)
            }
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            isTtsReady = true
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    isSpeakingNow = true
                    updatePlayPauseUI()
                }

                override fun onDone(utteranceId: String?) {
                    isSpeakingNow = false
                    updatePlayPauseUI()
                    runOnUiThread {
                        tvReaderStatus.text = "● FINISHED • READY"
                        tvReaderStatus.setTextColor(neonGreen)
                    }
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    isSpeakingNow = false
                    updatePlayPauseUI()
                }
            })

            if (selectedEnginePkg.isEmpty()) {
                selectedEnginePkg = tts?.defaultEngine ?: ""
            }
            if (::tvEngineSelected.isInitialized) {
                val engLabel = tts?.engines?.find { it.name == selectedEnginePkg }?.label
                    ?: selectedEnginePkg.ifEmpty { "System Default" }
                tvEngineSelected.text = engLabel
            }
            autoSelectVoiceForTarget(forceIfEmpty = true)
            updateVoiceUI()
        } else {
            isTtsReady = false
            if (::tvVoiceSelected.isInitialized) {
                tvVoiceSelected.text = "TTS Init Failed"
            }
        }
    }

    private fun setupTranslator() {
        translator?.close()
        val opts = TranslatorOptions.Builder()
            .setSourceLanguage(sourceLangCode)
            .setTargetLanguage(targetLangCode)
            .build()
        translator = Translation.getClient(opts)
    }

    private fun downloadMlKitModel() {
        tvSettingsStatus.text = "● DOWNLOADING OFFLINE MODEL..."
        tvSettingsStatus.setTextColor(Color.parseColor("#FFD54F"))
        setupTranslator()
        translator?.downloadModelIfNeeded()
            ?.addOnSuccessListener {
                tvSettingsStatus.text = "● MODEL READY • 100% OFFLINE"
                tvSettingsStatus.setTextColor(neonGreen)
                Toast.makeText(this, "Offline model downloaded!", Toast.LENGTH_SHORT).show()
            }
            ?.addOnFailureListener { e ->
                tvSettingsStatus.text = "● DOWNLOAD FAILED"
                tvSettingsStatus.setTextColor(Color.parseColor("#FF5252"))
                Toast.makeText(this, "Download failed: ${e.message}", Toast.LENGTH_LONG).show()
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
        // ==================== LANGUAGE, ENGINE & VOICE DIALOGS ====================
    private fun showSearchableLanguageDialog(title: String, onSelect: (String) -> Unit) {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(8))
            setBackgroundColor(cardBg)
        }
        val searchBox = EditText(this).apply {
            hint = "Search language..."
            setHintTextColor(textSecondary)
            setTextColor(textPrimary)
            setSingleLine(true)
            background = roundBg(Color.parseColor("#1B2329"), cardStroke, 8)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        val listView = ListView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(340)
            ).apply { topMargin = dp(10) }
        }
        wrap.addView(searchBox)
        wrap.addView(listView)

        var filtered = allLanguages
        val adapter = object : ArrayAdapter<Pair<String, String>>(
            this, android.R.layout.simple_list_item_1, filtered.toMutableList()
        ) {
            override fun getView(pos: Int, convertView: View?, parent: ViewGroup): View {
                val tv = (convertView as? TextView) ?: TextView(context).apply {
                    textSize = 14f
                    setTextColor(textPrimary)
                    setPadding(dp(12), dp(12), dp(12), dp(12))
                }
                tv.text = getItem(pos)?.second ?: ""
                return tv
            }
        }
        listView.adapter = adapter

        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(title)
            .setView(wrap)
            .setNegativeButton("Cancel", null)
            .create()

        searchBox.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val q = s?.toString()?.trim()?.lowercase(Locale.ENGLISH) ?: ""
                filtered = if (q.isEmpty()) allLanguages else allLanguages.filter {
                    it.second.lowercase(Locale.ENGLISH).contains(q)
                }
                adapter.clear()
                adapter.addAll(filtered)
                adapter.notifyDataSetChanged()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        listView.setOnItemClickListener { _, _, pos, _ ->
            val picked = adapter.getItem(pos) ?: return@setOnItemClickListener
            onSelect(picked.first)
            dialog.dismiss()
        }
        dialog.show()
    }

    private fun showEnginePickerDialog() {
        val engines = tts?.engines ?: return
        if (engines.isEmpty()) return
        val labels = engines.map { it.label }.toTypedArray()
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Select Speech Engine")
            .setItems(labels) { _, i ->
                selectedEnginePkg = engines[i].name
                tvEngineSelected.text = engines[i].label
                selectedVoiceName = ""
                tts?.stop()
                tts?.shutdown()
                isTtsReady = false
                tts = TextToSpeech(this, this, selectedEnginePkg)
                savePrefs()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showSearchableVoiceDialog() {
        val voices = tts?.voices?.sortedWith(
            compareBy({ it.locale.displayLanguage }, { it.isNetworkConnectionRequired }, { it.name })
        ) ?: emptyList()

        if (voices.isEmpty()) {
            Toast.makeText(this, "No TTS voices found", Toast.LENGTH_SHORT).show()
            return
        }

        val items = voices.map { v ->
            val mode = if (v.isNetworkConnectionRequired) "🌐 Online" else "⚡ Offline"
            val lang = v.locale.displayName
            v to "$lang • ${v.name} [$mode]"
        }

        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(8))
            setBackgroundColor(cardBg)
        }
        val searchBox = EditText(this).apply {
            hint = "Search voice (e.g., tamil, ta-in)..."
            setHintTextColor(textSecondary)
            setTextColor(textPrimary)
            setSingleLine(true)
            background = roundBg(Color.parseColor("#1B2329"), cardStroke, 8)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        val listView = ListView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(340)
            ).apply { topMargin = dp(10) }
        }
        wrap.addView(searchBox)
        wrap.addView(listView)

        val adapter = object : ArrayAdapter<Pair<Voice, String>>(
            this, android.R.layout.simple_list_item_1, items.toMutableList()
        ) {
            override fun getView(pos: Int, convertView: View?, parent: ViewGroup): View {
                val tv = (convertView as? TextView) ?: TextView(context).apply {
                    textSize = 13f
                    setTextColor(textPrimary)
                    setPadding(dp(10), dp(12), dp(10), dp(12))
                }
                tv.text = getItem(pos)?.second ?: ""
                return tv
            }
        }
        listView.adapter = adapter

        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Select Voice (${voices.size} available)")
            .setView(wrap)
            .setNegativeButton("Cancel", null)
            .create()

        searchBox.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val q = s?.toString()?.trim()?.lowercase(Locale.ENGLISH) ?: ""
                val filtered = if (q.isEmpty()) items else items.filter {
                    it.second.lowercase(Locale.ENGLISH).contains(q)
                }
                adapter.clear()
                adapter.addAll(filtered)
                adapter.notifyDataSetChanged()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        listView.setOnItemClickListener { _, _, pos, _ ->
            val picked = adapter.getItem(pos)?.first ?: return@setOnItemClickListener
            selectedVoiceName = picked.name
            tts?.voice = picked
            updateVoiceUI()
            savePrefs()
            dialog.dismiss()
        }
        dialog.show()
    }

    private fun autoSelectVoiceForTarget(forceIfEmpty: Boolean) {
        val voices = tts?.voices ?: return
        if (!forceIfEmpty && selectedVoiceName.isNotEmpty() && voices.any { it.name == selectedVoiceName }) {
            tts?.voice = voices.first { it.name == selectedVoiceName }
            return
        }
        val match = voices.filter {
            it.locale.language.equals(targetLangCode, ignoreCase = true)
        }.minByOrNull { if (it.isNetworkConnectionRequired) 1 else 0 }

        if (match != null) {
            selectedVoiceName = match.name
            tts?.voice = match
        } else {
            tts?.language = Locale(targetLangCode)
        }
    }

    private fun updateVoiceUI() {
        if (!::tvVoiceSelected.isInitialized) return
        val voice = tts?.voices?.find { it.name == selectedVoiceName }
        if (voice != null) {
            val mode = if (voice.isNetworkConnectionRequired) "🌐 Online" else "⚡ Offline"
            tvVoiceSelected.text = "${voice.locale.displayName} • ${voice.name} [$mode]"
            tvVoiceWarning.visibility = if (voice.isNetworkConnectionRequired) View.VISIBLE else View.GONE
        } else {
            tvVoiceSelected.text = if (selectedVoiceName.isNotEmpty()) selectedVoiceName else "System Default (${targetLangCode})"
            tvVoiceWarning.visibility = View.GONE
        }
    }

    private fun testSelectedVoice() {
        val sample = when (targetLangCode) {
            "ta" -> "வணக்கம்! ஜெமினி மங்காவாய்ஸ் தயாராக உள்ளது."
            "hi" -> "नमस्ते! जेमिनी मंगावॉइस तैयार है।"
            "ja" -> "こんにちは！ジェミニマンガボイスです。"
            else -> "Hello! Gemini MangaVoice is ready to read."
        }
        speakText(sample)
    }
        // ==================== PREFS & UI HELPERS ====================
    private fun loadPrefs() {
        sourceLangCode = prefs.getString("source_lang", TranslateLanguage.ENGLISH) ?: TranslateLanguage.ENGLISH
        targetLangCode = prefs.getString("target_lang", TranslateLanguage.TAMIL) ?: TranslateLanguage.TAMIL
        selectedVoiceName = prefs.getString("voice_name", "") ?: ""
        selectedEnginePkg = prefs.getString("tts_engine", "") ?: ""
        speechRate = prefs.getFloat("speech_rate", 1.1f)
        speechPitch = prefs.getFloat("speech_pitch", 1.0f)
        scrollSpeed = prefs.getInt("scroll_speed", 65)
        syncSensitivity = prefs.getInt("sync_sensitivity", 80)
        autoTranslate = prefs.getBoolean("auto_translate", true)
        autoRead = prefs.getBoolean("auto_read", true)
        autoScroll = prefs.getBoolean("auto_scroll", false)
        syncScrollWithVoice = prefs.getBoolean("sync_scroll_voice", true)
        overlayOnImage = prefs.getBoolean("overlay_on_image", true)
    }

    private fun savePrefs() {
        prefs.edit()
            .putString("source_lang", sourceLangCode)
            .putString("target_lang", targetLangCode)
            .putString("voice_name", selectedVoiceName)
            .putString("tts_engine", selectedEnginePkg)
            .putFloat("speech_rate", speechRate)
            .putFloat("speech_pitch", speechPitch)
            .putInt("scroll_speed", scrollSpeed)
            .putInt("sync_sensitivity", syncSensitivity)
            .putBoolean("auto_translate", autoTranslate)
            .putBoolean("auto_read", autoRead)
            .putBoolean("auto_scroll", autoScroll)
            .putBoolean("sync_scroll_voice", syncScrollWithVoice)
            .putBoolean("overlay_on_image", overlayOnImage)
            .apply()
    }

    private fun createCard(title: String): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundBg(cardBg, cardStroke, 12)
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
        initial: Boolean,
        onToggle: (Boolean) -> Unit
    ): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundBg(Color.parseColor("#182026"), cardStroke, 10)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                addView(TextView(context).apply {
                    text = title
                    textSize = 13f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(textPrimary)
                })
                addView(TextView(context).apply {
                    text = subtitle
                    textSize = 11f
                    setTextColor(textSecondary)
                })
            })
            addView(Switch(context).apply {
                isChecked = initial
                setOnCheckedChangeListener { _, checked -> onToggle(checked) }
            })
        }
    }

    private fun createSensitivitySlider(
        label: String,
        min: Int,
        max: Int,
        current: Int,
        format: (Int) -> String,
        onChange: (Int) -> Unit
    ): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(10), 0, 0)
            val tvVal = TextView(context).apply {
                text = format(current)
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setTextColor(neonGreen)
            }
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(TextView(context).apply {
                    text = label
                    textSize = 12f
                    setTextColor(textSecondary)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                addView(tvVal)
            })
            addView(SeekBar(context).apply {
                this.max = max - min
                progress = (current - min).coerceIn(0, max - min)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                        val v = min + p
                        tvVal.text = format(v)
                        if (fromUser) onChange(v)
                    }
                    override fun onStartTrackingTouch(sb: SeekBar?) {}
                    override fun onStopTrackingTouch(sb: SeekBar?) {}
                })
            })
        }
    }

    private fun createSelectorRow(
        label: String,
        value: String,
        onClick: () -> Unit
    ): Pair<LinearLayout, TextView> {
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        wrap.addView(TextView(this).apply {
            text = label
            textSize = 11f
            setTextColor(textSecondary)
            setPadding(0, 0, 0, dp(4))
        })
        val tv = TextView(this).apply {
            text = value
            textSize = 13f
            setTextColor(textPrimary)
            background = roundBg(Color.parseColor("#1B2329"), cardStroke, 8)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setOnClickListener { onClick() }
        }
        wrap.addView(tv)
        return wrap to tv
    }
        // ==================== FINAL HELPERS & CLEANUP ====================
    private fun createSecondaryButton(text: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            this.text = text
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(neonGreen)
            background = roundBg(Color.parseColor("#1B2329"), neonGreen, 8)
            setOnClickListener { onClick() }
        }
    }

    private fun createCircleCtrl(label: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(textPrimary)
            background = roundBg(Color.parseColor("#1E272E"), cardStroke, 20)
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
            setOnClickListener { onClick() }
        }
    }

    private fun roundBg(fill: Int, stroke: Int, radiusDp: Int): GradientDrawable {
        return GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dp(radiusDp).toFloat()
            setStroke(dp(1), stroke)
        }
    }

    private fun getLangDisplay(code: String): String {
        return allLanguages.find { it.first == code }?.second ?: code
    }

    private fun closePdf() {
        try {
            pdfRenderer?.close()
            pdfDescriptor?.close()
        } catch (_: Exception) {}
        pdfRenderer = null
        pdfDescriptor = null
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun spacer(h: Int): View = View(this).apply { layoutParams = LinearLayout.LayoutParams(1, h) }
    private fun spacerW(w: Int): View = View(this).apply { layoutParams = LinearLayout.LayoutParams(w, 1) }

    override fun onDestroy() {
        closePdf()
        stopSpeakingAndResetIcon()
        tts?.shutdown()
        translator?.close()
        textRecognizer.close()
        super.onDestroy()
    }
}






   

        
   
