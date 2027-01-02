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
import android.os.Handler
import android.os.Looper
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
    private var baseOverlayBitmap: Bitmap? = null
    private var bubbleQueue: MutableList<Pair<Rect, String>> = mutableListOf()
    private var currentBubbleIndex = 0
    private var isSpeakingNow = false
    private var isPausedByUser = false

    private val scrollHandler = Handler(Looper.getMainLooper())
    private var autoScrollRunnable: Runnable? = null

    private lateinit var imageScroll: ScrollView
    private lateinit var ivMangaPage: ImageView
    private lateinit var tvSubtitle: TextView
    private lateinit var tvPageCounter: TextView
    private lateinit var tvBubbleCounter: TextView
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
    private var readRightToLeft = true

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

        // Center Manga Page Viewer (Scrollable for Auto-Scroll & Sync-Scroll)
        val viewerFrame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
            setBackgroundColor(Color.parseColor("#080B0E"))
        }

        imageScroll = ScrollView(this).apply {
            isFillViewport = true
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
                ivMangaPage = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            adjustViewBounds = true
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            minimumHeight = dp(500)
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
                text = "Open a PDF or Manga images to translate directly on the image & read aloud bubble-by-bubble."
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
                // Bottom Player & Live Bubble Controls (No Batch Collection)
        val bottomPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(cardBg)
            setPadding(dp(14), dp(10), dp(14), dp(14))
        }

        // Now-Reading Single Bubble Strip (Shows ONLY the active bubble)
        tvSubtitle = TextView(this).apply {
            text = "Tap '文A SCAN' to translate & read directly from bubbles..."
            textSize = 12f
            setTextColor(textPrimary)
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            background = roundBg(Color.parseColor("#0D1216"), cardStroke, 8)
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        bottomPanel.addView(tvSubtitle)
        bottomPanel.addView(spacer(dp(8)))

        // Counters Row: Page Counter + Active Bubble Counter
        val countersRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), 0, dp(2), dp(8))
        }
        tvPageCounter = TextView(this).apply {
            text = "Page 0 / 0"
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(textSecondary)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        tvBubbleCounter = TextView(this).apply {
            text = "Bubble 0 / 0"
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(neonGreen)
        }
        countersRow.addView(tvPageCounter)
        countersRow.addView(tvBubbleCounter)
        bottomPanel.addView(countersRow)

        // Controls Row: [⏮ Page] [⟨ Bubble] [文A SCAN] [▶/⏸ Play/Pause] [⟩ Bubble] [⏭ Page]
        val controlsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }

        val btnPrevPage = createCircleCtrl("⏮", dp(36)) {
            if (currentPageIndex > 0) {
                currentPageIndex--
                renderCurrentPage()
            }
        }

        val btnPrevBubble = createCircleCtrl("⟨", dp(36)) {
            skipToBubble(-1)
        }

        val btnScan = TextView(this).apply {
            text = "文A  SCAN"
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.BLACK)
            background = roundBg(neonGreen, neonGreen, 20)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(6)
                marginEnd = dp(6)
            }
            setOnClickListener { scanAndReadCurrentPage() }
        }

        // Music Player Style Play / Pause Button
        btnPlayPause = TextView(this).apply {
            text = "▶"
            textSize = 18f
            gravity = Gravity.CENTER
            setTextColor(Color.BLACK)
            background = roundBg(neonGreen, neonGreen, 24)
            layoutParams = LinearLayout.LayoutParams(dp(46), dp(46)).apply {
                marginEnd = dp(6)
            }
            setOnClickListener { toggleReaderSpeak() }
        }

        val btnNextBubble = createCircleCtrl("⟩", dp(36)) {
            skipToBubble(1)
        }

        val btnNextPage = createCircleCtrl("⏭", dp(36)) {
            if (currentPageIndex < totalPages - 1) {
                currentPageIndex++
                renderCurrentPage()
            }
        }

        controlsRow.addView(btnPrevPage)
        controlsRow.addView(spacerW(dp(4)))
        controlsRow.addView(btnPrevBubble)
        controlsRow.addView(btnScan)
        controlsRow.addView(btnPlayPause)
        controlsRow.addView(btnNextBubble)
        controlsRow.addView(spacerW(dp(4)))
        controlsRow.addView(btnNextPage)

        bottomPanel.addView(controlsRow)
        root.addView(bottomPanel)
        return root
    }

    // ==================== SETTINGS UI ====================
    private fun buildSettingsUI(): View {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(bgDark)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(28))
        }

        // Top Bar
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(12))
        }

        val btnBack = TextView(this).apply {
            text = "←"
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(textPrimary)
            background = roundBg(cardBg, cardStroke, 20)
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(10) }
            setOnClickListener { showSettings(false) }
        }

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(TextView(context).apply {
                text = "Engine & Voice Settings"
                textSize = 18f
                setTypeface(null, Typeface.BOLD)
                setTextColor(textPrimary)
            })
            tvSettingsStatus = TextView(context).apply {
                text = "● READY • OFFLINE ENGINE"
                textSize = 10f
                setTextColor(neonGreen)
            }
            addView(tvSettingsStatus)
        }

        topBar.addView(btnBack)
        topBar.addView(titleCol)
        root.addView(topBar)

        // Launch Floating Bubble CTA Card
        val launchCard = createCard("Floating Bubble Overlay (Chrome & Apps)")
        launchCard.addView(TextView(this).apply {
            text = "Use '文A' on any website or manga app to capture, translate on-screen, and read aloud bubble-by-bubble."
            textSize = 11f
            setTextColor(textSecondary)
            setPadding(0, 0, 0, dp(10))
        })
        launchCard.addView(Button(this).apply {
            text = "START FLOATING BUBBLE"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.BLACK)
            background = roundBg(neonGreen, neonGreen, 10)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setOnClickListener { checkOverlayAndStart() }
        })
        root.addView(launchCard)
        root.addView(spacer(dp(12)))

        // Reading Order & Translation Card
        val langCard = createCard("Languages & Manga Reading Order")

        langCard.addView(createToggleCard(
            "Manga Reading Order (Right → Left)",
            "ON = Japanese Manga (RTL) • OFF = Manhwa / Comics (LTR)",
            readRightToLeft
        ) {
            readRightToLeft = it
            savePrefs()
        })
        langCard.addView(spacer(dp(10)))

        val (srcRow, srcTv) = createSelectorRow("Source Language (OCR)", getLangDisplay(sourceLangCode)) {
            showSearchableLanguageDialog("Select Source Language") { code ->
                sourceLangCode = code
                tvSourceLang.text = getLangDisplay(code)
                setupTranslator()
                savePrefs()
            }
        }
        tvSourceLang = srcTv
        langCard.addView(srcRow)
        langCard.addView(spacer(dp(8)))

        val (tgtRow, tgtTv) = createSelectorRow("Target Language (Translation)", getLangDisplay(targetLangCode)) {
            showSearchableLanguageDialog("Select Target Language") { code ->
                targetLangCode = code
                tvTargetLang.text = getLangDisplay(code)
                setupTranslator()
                autoSelectVoiceForTarget(forceIfEmpty = true)
                updateVoiceUI()
                savePrefs()
            }
        }
        tvTargetLang = tgtTv
        langCard.addView(tgtRow)
        langCard.addView(spacer(dp(10)))

        langCard.addView(createSecondaryButton("DOWNLOAD / VERIFY OFFLINE MODEL") {
            downloadMlKitModel()
        })
        root.addView(langCard)
        root.addView(spacer(dp(12)))

        // Automation Toggles Card
        val autoCard = createCard("Automation & Display")
        autoCard.addView(createToggleCard(
            "Translate Directly On Image",
            "Draw translated text right inside speech bubbles",
            overlayOnImage
        ) {
            overlayOnImage = it
            savePrefs()
        })
        autoCard.addView(spacer(dp(8)))
        autoCard.addView(createToggleCard(
            "Auto-Translate On Page Open",
            "Automatically scan & translate when switching pages",
            autoTranslate
        ) {
            autoTranslate = it
            savePrefs()
        })
        autoCard.addView(spacer(dp(8)))
        autoCard.addView(createToggleCard(
            "Auto-Read Aloud",
            "Start speaking immediately when the 1st bubble translates",
            autoRead
        ) {
            autoRead = it
            savePrefs()
        })
        root.addView(autoCard)
        root.addView(spacer(dp(12)))
                // Voice & Engine Card
        val voiceCard = createCard("Speech Engine & Voice")

        val (engRow, engTv) = createSelectorRow(
            "Speech Engine",
            selectedEnginePkg.ifEmpty { "System Default Engine" }
        ) {
            showEnginePickerDialog()
        }
        tvEngineSelected = engTv
        voiceCard.addView(engRow)
        voiceCard.addView(spacer(dp(8)))

        val (voiceRow, voiceTv) = createSelectorRow(
            "Selected Voice (Online / Offline)",
            selectedVoiceName.ifEmpty { "Auto-select for target language" }
        ) {
            showSearchableVoiceDialog()
        }
        tvVoiceSelected = voiceTv
        voiceCard.addView(voiceRow)

        tvVoiceWarning = TextView(this).apply {
            text = "⚠ This voice requires an internet connection."
            textSize = 11f
            setTextColor(Color.parseColor("#FFB74D"))
            setPadding(0, dp(6), 0, 0)
            visibility = View.GONE
        }
        voiceCard.addView(tvVoiceWarning)
        voiceCard.addView(spacer(dp(10)))

        voiceCard.addView(createSensitivitySlider(
            "Speech Rate", 5, 25, (speechRate * 10).toInt(),
            { v -> String.format(Locale.ENGLISH, "%.1fx", v / 10f) }
        ) { v ->
            speechRate = v / 10f
            tts?.setSpeechRate(speechRate)
            savePrefs()
        })

        voiceCard.addView(createSensitivitySlider(
            "Speech Pitch", 5, 20, (speechPitch * 10).toInt(),
            { v -> String.format(Locale.ENGLISH, "%.1fx", v / 10f) }
        ) { v ->
            speechPitch = v / 10f
            tts?.setPitch(speechPitch)
            savePrefs()
        })

        voiceCard.addView(spacer(dp(12)))
        voiceCard.addView(createSecondaryButton("🔊  TEST SELECTED VOICE") {
            testSelectedVoice()
        })
        root.addView(voiceCard)
        root.addView(spacer(dp(12)))

        // Auto-Scroll & Sync Card
        val scrollCard = createCard("Auto-Scroll & Voice Sync")
        scrollCard.addView(createToggleCard(
            "Auto-Scroll Page",
            "Continuously scroll the manga page downward while reading",
            autoScroll
        ) {
            autoScroll = it
            savePrefs()
            if (it && isSpeakingNow) startAutoScroll() else stopAutoScroll()
        })
        scrollCard.addView(spacer(dp(8)))
        scrollCard.addView(createToggleCard(
            "Sync Scroll With Active Bubble",
            "Automatically jump the screen to the bubble currently being read",
            syncScrollWithVoice
        ) {
            syncScrollWithVoice = it
            savePrefs()
        })

        scrollCard.addView(createSensitivitySlider(
            "Auto-Scroll Speed", 10, 100, scrollSpeed,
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
        root.addView(spacer(dp(16)))

        root.addView(Button(this).apply {
            text = "DONE • BACK TO READER"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.BLACK)
            background = roundBg(neonGreen, neonGreen, 10)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setOnClickListener {
                savePrefs()
                showSettings(false)
            }
        })

        scroll.addView(root)
        return scroll
    }
        // ==================== PDF, IMAGES & TRANSLATOR ====================
    private fun openPdf(uri: Uri) {
        try {
            closePdf()
            imageUris = emptyList()
            pdfDescriptor = contentResolver.openFileDescriptor(uri, "r") ?: return
            pdfRenderer = PdfRenderer(pdfDescriptor!!)
            totalPages = pdfRenderer!!.pageCount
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
        bubbleQueue.clear()
        currentBubbleIndex = 0
        baseOverlayBitmap = null
        tvBubbleCounter.text = "Bubble 0 / 0"

        if (totalPages == 0) return
        tvPageCounter.text = "Page ${currentPageIndex + 1} / $totalPages"
        tvSubtitle.text = "Ready. Tap '文A SCAN' to translate & read directly from bubbles..."
        tvReaderStatus.text = "● PAGE LOADED"
        tvReaderStatus.setTextColor(neonGreen)

        val bmp: Bitmap? = if (pdfRenderer != null) {
            val page = pdfRenderer!!.openPage(currentPageIndex)
            val scale = 2
            val out = Bitmap.createBitmap(page.width * scale, page.height * scale, Bitmap.Config.ARGB_8888)
            out.eraseColor(Color.WHITE)
            page.render(out, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            page.close()
            out
        } else if (imageUris.isNotEmpty()) {
            contentResolver.openInputStream(imageUris[currentPageIndex])?.use {
                BitmapFactory.decodeStream(it)
            }
        } else null

        if (bmp != null) {
            currentBitmap = bmp
            ivMangaPage.setImageBitmap(bmp)
            imageScroll.scrollTo(0, 0)
            if (autoTranslate) scanAndReadCurrentPage()
        }
    }

    private fun setupTranslator() {
        translator?.close()
        val options = TranslatorOptions.Builder()
            .setSourceLanguage(sourceLangCode)
            .setTargetLanguage(targetLangCode)
            .build()
        translator = Translation.getClient(options)
    }

    private fun downloadMlKitModel() {
        tvSettingsStatus.text = "● DOWNLOADING MODEL..."
        tvSettingsStatus.setTextColor(Color.parseColor("#FFB74D"))
        translator?.downloadModelIfNeeded()
            ?.addOnSuccessListener {
                tvSettingsStatus.text = "● OFFLINE MODEL READY"
                tvSettingsStatus.setTextColor(neonGreen)
                Toast.makeText(this, "Offline translation model ready!", Toast.LENGTH_SHORT).show()
            }
            ?.addOnFailureListener { e ->
                tvSettingsStatus.text = "● MODEL ERROR"
                tvSettingsStatus.setTextColor(Color.parseColor("#FF5252"))
                Toast.makeText(this, "Download failed: ${e.message}", Toast.LENGTH_LONG).show()
            }
    }

    private fun checkOverlayAndStart() {
        savePrefs()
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
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        captureLauncher.launch(mpm.createScreenCaptureIntent())
    }
        // ==================== DIRECT BUBBLE-BY-BUBBLE ENGINE ====================
    private fun scanAndReadCurrentPage() {
        val bmp = currentBitmap ?: return
        stopSpeakingAndResetIcon()
        bubbleQueue.clear()
        currentBubbleIndex = 0
        tvBubbleCounter.text = "Bubble 0 / 0"
        tvReaderStatus.text = "● SCANNING BUBBLES..."
        tvReaderStatus.setTextColor(Color.parseColor("#FFB74D"))

        val image = InputImage.fromBitmap(bmp, 0)
        textRecognizer.process(image)
            .addOnSuccessListener { visionText ->
                val blocks = visionText.textBlocks.filter { it.text.isNotBlank() && it.boundingBox != null }
                if (blocks.isEmpty()) {
                    tvReaderStatus.text = "● NO TEXT FOUND"
                    tvReaderStatus.setTextColor(textSecondary)
                    tvSubtitle.text = "No readable text found on this page."
                    return@addOnSuccessListener
                }
                translateBlocksAndDraw(bmp, blocks)
            }
            .addOnFailureListener { e ->
                tvReaderStatus.text = "● SCAN ERROR"
                tvReaderStatus.setTextColor(Color.parseColor("#FF5252"))
                Toast.makeText(this, "OCR Error: ${e.message}", Toast.LENGTH_SHORT).show()
            }
    }

    private fun translateBlocksAndDraw(
        baseBmp: Bitmap,
        blocks: List<com.google.mlkit.vision.text.Text.TextBlock>
    ) {
        // Manga Reading Order: RTL (Right→Left) for Japanese Manga, LTR for Manhwa/Comics
        val sortedBlocks = if (readRightToLeft) {
            blocks.sortedWith(
                compareBy<com.google.mlkit.vision.text.Text.TextBlock>(
                    { (it.boundingBox?.top ?: 0) / 120 },
                    { -(it.boundingBox?.right ?: 0) }
                )
            )
        } else {
            blocks.sortedWith(
                compareBy<com.google.mlkit.vision.text.Text.TextBlock>(
                    { (it.boundingBox?.top ?: 0) / 120 },
                    { it.boundingBox?.left ?: 0 }
                )
            )
        }

        val overlayBmp = baseBmp.copy(Bitmap.Config.ARGB_8888, true)
        baseOverlayBitmap = overlayBmp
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

        bubbleQueue.clear()
        currentBubbleIndex = 0
        var startedReading = false

        // Translate and queue each bubble directly (no batch collection wait)
        sortedBlocks.forEach { block ->
            val raw = block.text.replace("\n", " ").trim()
            val rect = block.boundingBox ?: return@forEach
            translator?.translate(raw)
                ?.addOnSuccessListener { translated ->
                    if (overlayOnImage) {
                        drawTranslatedBox(canvas, rect, translated, bgPaint, borderPaint)
                        ivMangaPage.setImageBitmap(overlayBmp)
                    }
                    bubbleQueue.add(rect to translated)
                    runOnUiThread {
                        tvBubbleCounter.text = "Bubble ${currentBubbleIndex + 1} / ${bubbleQueue.size}"
                    }
                    // Start reading immediately as soon as the 1st bubble is translated
                    if (!startedReading && autoRead) {
                        startedReading = true
                        readNextBubbleInQueue()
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
        val rf = RectF(rect)
        canvas.drawRoundRect(rf, 8f, 8f, bgPaint)
        canvas.drawRoundRect(rf, 8f, 8f, borderPaint)

        val pad = 6
        val availW = (rect.width() - pad * 2).coerceAtLeast(24)
        val availH = (rect.height() - pad * 2).coerceAtLeast(20)

        var textSize = (availH * 0.42f).coerceIn(14f, 44f)
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            typeface = Typeface.DEFAULT_BOLD
            this.textSize = textSize
        }

        // Auto-shrink text until it fits cleanly inside the bubble
        var layout = StaticLayout.Builder.obtain(text, 0, text.length, tp, availW).build()
        while (layout.height > availH && textSize > 11f) {
            textSize -= 2f
            tp.textSize = textSize
            layout = StaticLayout.Builder.obtain(text, 0, text.length, tp, availW).build()
        }

        canvas.save()
        val dy = rect.top + pad + ((availH - layout.height) / 2f).coerceAtLeast(0f)
        canvas.translate((rect.left + pad).toFloat(), dy)
        layout.draw(canvas)
        canvas.restore()
    }

    private fun readNextBubbleInQueue() {
        if (currentBubbleIndex < 0) currentBubbleIndex = 0
        if (currentBubbleIndex >= bubbleQueue.size) {
            stopSpeakingAndResetIcon()
            runOnUiThread {
                tvReaderStatus.text = "● FINISHED • READY"
                tvReaderStatus.setTextColor(neonGreen)
            }
            return
        }

        val (rect, text) = bubbleQueue[currentBubbleIndex]
        highlightActiveBubble(rect)
        if (syncScrollWithVoice) scrollToBubble(rect)
        runOnUiThread {
            tvSubtitle.text = text
            tvBubbleCounter.text = "Bubble ${currentBubbleIndex + 1} / ${bubbleQueue.size}"
        }
        speakBubbleText(text)
    }

    private fun highlightActiveBubble(rect: Rect) {
        val base = baseOverlayBitmap ?: return
        val tempBmp = base.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(tempBmp)
        val activePaint = Paint().apply {
            color = neonGreen
            style = Paint.Style.STROKE
            strokeWidth = 6f
        }
        canvas.drawRoundRect(RectF(rect), 8f, 8f, activePaint)
        runOnUiThread {
            ivMangaPage.setImageBitmap(tempBmp)
        }
    }

    private fun scrollToBubble(rect: Rect) {
        val bmp = currentBitmap ?: return
        val imgHeight = ivMangaPage.height
        if (imgHeight <= 0 || bmp.height <= 0) return
        val targetY = (rect.centerY().toFloat() / bmp.height * imgHeight).toInt()
        val offset = (imageScroll.height * (syncSensitivity / 200f)).toInt()
        imageScroll.post {
            imageScroll.smoothScrollTo(0, (targetY - offset).coerceAtLeast(0))
        }
    }

    private fun startAutoScroll() {
        stopAutoScroll()
        autoScrollRunnable = object : Runnable {
            override fun run() {
                if (autoScroll && isSpeakingNow) {
                    val step = (scrollSpeed / 15).coerceAtLeast(1)
                    imageScroll.scrollBy(0, step)
                    scrollHandler.postDelayed(this, 30)
                }
            }
        }
        scrollHandler.post(autoScrollRunnable!!)
    }

    private fun stopAutoScroll() {
        autoScrollRunnable?.let { scrollHandler.removeCallbacks(it) }
        autoScrollRunnable = null
    }

    private fun skipToBubble(delta: Int) {
        if (bubbleQueue.isEmpty()) return
        val next = (currentBubbleIndex + delta).coerceIn(0, bubbleQueue.size - 1)
        currentBubbleIndex = next
        isPausedByUser = false
        readNextBubbleInQueue()
    }

    private fun toggleReaderSpeak() {
        if (bubbleQueue.isEmpty()) {
            scanAndReadCurrentPage()
            return
        }
        if (isSpeakingNow) {
            tts?.stop()
            isSpeakingNow = false
            isPausedByUser = true
            stopAutoScroll()
            updatePlayPauseUI()
            tvReaderStatus.text = "● PAUSED"
            tvReaderStatus.setTextColor(Color.parseColor("#FFB74D"))
        } else {
            isPausedByUser = false
            if (currentBubbleIndex >= bubbleQueue.size) currentBubbleIndex = 0
            readNextBubbleInQueue()
        }
    }

    private fun speakBubbleText(text: String) {
        if (!isTtsReady || text.isBlank()) {
            currentBubbleIndex++
            readNextBubbleInQueue()
            return
        }
        tts?.setSpeechRate(speechRate)
        tts?.setPitch(speechPitch)
        val id = "GMV_BUBBLE_$currentBubbleIndex"
        val params = Bundle().apply {
            putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, id)
        }
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, params, id)
        isSpeakingNow = true
        updatePlayPauseUI()
        if (autoScroll) startAutoScroll()
        runOnUiThread {
            tvReaderStatus.text = "● READING BUBBLE ${currentBubbleIndex + 1} / ${bubbleQueue.size}"
            tvReaderStatus.setTextColor(neonGreen)
        }
    }

    private fun stopSpeakingAndResetIcon() {
        tts?.stop()
        isSpeakingNow = false
        isPausedByUser = false
        stopAutoScroll()
        updatePlayPauseUI()
    }

    private fun updatePlayPauseUI() {
        runOnUiThread {
            if (isSpeakingNow) {
                btnPlayPause.text = "⏸"
                btnPlayPause.setTextColor(Color.BLACK)
                btnPlayPause.background = roundBg(neonGreen, neonGreen, 24)
            } else {
                btnPlayPause.text = "▶"
                btnPlayPause.setTextColor(Color.BLACK)
                btnPlayPause.background = roundBg(neonGreen, neonGreen, 24)
            }
        }
    }
        // ==================== TTS ENGINE & SEARCHABLE PICKERS ====================
    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            isTtsReady = true
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) {
                    if (isPausedByUser) return
                    if (utteranceId?.startsWith("GMV_BUBBLE_") == true) {
                        currentBubbleIndex++
                        runOnUiThread { readNextBubbleInQueue() }
                    } else {
                        isSpeakingNow = false
                        updatePlayPauseUI()
                    }
                }
                override fun onError(utteranceId: String?) {
                    isSpeakingNow = false
                    updatePlayPauseUI()
                }
            })
            autoSelectVoiceForTarget(forceIfEmpty = true)
            updateVoiceUI()
        } else {
            isTtsReady = false
            Toast.makeText(this, "TTS initialization failed", Toast.LENGTH_SHORT).show()
        }
    }

    private fun autoSelectVoiceForTarget(forceIfEmpty: Boolean) {
        if (!isTtsReady) return
        val voices = tts?.voices ?: return
        if (selectedVoiceName.isNotEmpty() && !forceIfEmpty) {
            val saved = voices.find { it.name == selectedVoiceName }
            if (saved != null) {
                tts?.voice = saved
                return
            }
        }
        val match = voices.find {
            it.locale.language.equals(targetLangCode, ignoreCase = true) && !it.isNetworkConnectionRequired
        } ?: voices.find {
            it.locale.language.equals(targetLangCode, ignoreCase = true)
        }
        if (match != null) {
            selectedVoiceName = match.name
            tts?.voice = match
        } else {
            tts?.language = Locale(targetLangCode)
        }
    }

    private fun updateVoiceUI() {
        val voices = tts?.voices ?: emptySet()
        val chosen = voices.find { it.name == selectedVoiceName }
        if (chosen != null) {
            val mode = if (chosen.isNetworkConnectionRequired) "Online" else "Offline"
            tvVoiceSelected.text = "${chosen.locale.displayName} • $mode"
            tvVoiceWarning.visibility = if (chosen.isNetworkConnectionRequired) View.VISIBLE else View.GONE
        } else {
            tvVoiceSelected.text = selectedVoiceName.ifEmpty { "Auto-select for target language" }
            tvVoiceWarning.visibility = View.GONE
        }
    }

    private fun testSelectedVoice() {
        if (!isTtsReady) return
        val sample = when (targetLangCode) {
            "ta" -> "வணக்கம்! உங்கள் தமிழ் மங்கா ரீடர் தயாராக உள்ளது."
            "hi" -> "नमस्ते! आपका मंगा रीडर तैयार है।"
            "ja" -> "こんにちは！準備ができました。"
            else -> "Hello! Your Manga voice reader is ready."
        }
        tts?.setSpeechRate(speechRate)
        tts?.setPitch(speechPitch)
        tts?.speak(sample, TextToSpeech.QUEUE_FLUSH, null, "GMV_TEST")
    }

    private fun showSearchableLanguageDialog(title: String, onSelect: (String) -> Unit) {
        showSearchableListDialog(title, allLanguages.map { it.second }) { idx ->
            onSelect(allLanguages[idx].first)
        }
    }

    private fun showEnginePickerDialog() {
        val engines = tts?.engines ?: emptyList()
        if (engines.isEmpty()) {
            Toast.makeText(this, "No extra TTS engines found", Toast.LENGTH_SHORT).show()
            return
        }
        val names = engines.map { "${it.label} (${it.name})" }
        AlertDialog.Builder(this)
            .setTitle("Select Speech Engine")
            .setItems(names.toTypedArray()) { _, which ->
                val eng = engines[which]
                selectedEnginePkg = eng.name
                tvEngineSelected.text = eng.label
                tts?.shutdown()
                tts = TextToSpeech(this, this, eng.name)
                savePrefs()
            }
            .show()
    }

    private fun showSearchableVoiceDialog() {
        val voices = (tts?.voices ?: emptySet()).toList()
            .sortedWith(compareBy({ it.locale.displayName }, { it.isNetworkConnectionRequired }))
        if (voices.isEmpty()) {
            Toast.makeText(this, "No voices available on this engine", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = voices.map { v ->
            val mode = if (v.isNetworkConnectionRequired) "Online" else "Offline"
            "${v.locale.displayName} • $mode • ${v.name}"
        }
        showSearchableListDialog("Select Voice (Online / Offline)", labels) { idx ->
            val chosen = voices[idx]
            selectedVoiceName = chosen.name
            tts?.voice = chosen
            updateVoiceUI()
            savePrefs()
        }
    }

    private fun showSearchableListDialog(
        title: String,
        items: List<String>,
        onPickOriginalIndex: (Int) -> Unit
    ) {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(8))
        }
        val searchEt = EditText(this).apply {
            hint = "Search..."
            setSingleLine(true)
        }
        val listView = ListView(this)
        container.addView(searchEt)
        container.addView(listView)

        val indexed = items.mapIndexed { i, label -> i to label }
        var filtered = indexed
        val adapter = ArrayAdapter(
            this,
            android.R.layout.simple_list_item_1,
            filtered.map { it.second }.toMutableList()
        )
        listView.adapter = adapter

        val dialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setView(container)
            .setNegativeButton("Close", null)
            .create()

        searchEt.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val q = s?.toString()?.trim()?.lowercase(Locale.ENGLISH) ?: ""
                filtered = if (q.isEmpty()) indexed else indexed.filter { it.second.lowercase(Locale.ENGLISH).contains(q) }
                adapter.clear()
                adapter.addAll(filtered.map { it.second })
                adapter.notifyDataSetChanged()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        listView.setOnItemClickListener { _, _, position, _ ->
            onPickOriginalIndex(filtered[position].first)
            dialog.dismiss()
        }
        dialog.show()
    }
        // ==================== PREFS & UI HELPERS ====================
    private fun loadPrefs() {
        sourceLangCode = prefs.getString("source_lang", TranslateLanguage.ENGLISH) ?: TranslateLanguage.ENGLISH
        targetLangCode = prefs.getString("target_lang", TranslateLanguage.TAMIL) ?: TranslateLanguage.TAMIL
        selectedVoiceName = prefs.getString("voice_name", "") ?: ""
        selectedEnginePkg = prefs.getString("engine_pkg", "") ?: ""
        speechRate = prefs.getFloat("speech_rate", 1.1f)
        speechPitch = prefs.getFloat("speech_pitch", 1.0f)
        scrollSpeed = prefs.getInt("scroll_speed", 65)
        syncSensitivity = prefs.getInt("sync_sensitivity", 80)
        autoTranslate = prefs.getBoolean("auto_translate", true)
        autoRead = prefs.getBoolean("auto_read", true)
        autoScroll = prefs.getBoolean("auto_scroll", false)
        syncScrollWithVoice = prefs.getBoolean("sync_scroll", true)
        overlayOnImage = prefs.getBoolean("overlay_on_image", true)
        readRightToLeft = prefs.getBoolean("read_rtl", true)
    }

    private fun savePrefs() {
        prefs.edit().apply {
            putString("source_lang", sourceLangCode)
            putString("target_lang", targetLangCode)
            putString("voice_name", selectedVoiceName)
            putString("engine_pkg", selectedEnginePkg)
            putFloat("speech_rate", speechRate)
            putFloat("speech_pitch", speechPitch)
            putInt("scroll_speed", scrollSpeed)
            putInt("sync_sensitivity", syncSensitivity)
            putBoolean("auto_translate", autoTranslate)
            putBoolean("auto_read", autoRead)
            putBoolean("auto_scroll", autoScroll)
            putBoolean("sync_scroll", syncScrollWithVoice)
            putBoolean("overlay_on_image", overlayOnImage)
            putBoolean("read_rtl", readRightToLeft)
            apply()
        }
    }

    private fun getLangDisplay(code: String): String {
        return allLanguages.find { it.first == code }?.second ?: code
    }

    private fun createCard(title: String): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundBg(cardBg, cardStroke, 14)
            setPadding(dp(14), dp(14), dp(14), dp(14))
            addView(TextView(context).apply {
                text = title
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                setTextColor(neonGreen)
                setPadding(0, 0, 0, dp(10))
            })
        }
    }

    private fun createSelectorRow(label: String, value: String, onClick: () -> Unit): Pair<LinearLayout, TextView> {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundBg(Color.parseColor("#0D1216"), cardStroke, 10)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setOnClickListener { onClick() }
        }
        row.addView(TextView(this).apply {
            text = label
            textSize = 10f
            setTextColor(textSecondary)
        })
        val valueTv = TextView(this).apply {
            text = value
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(textPrimary)
            setPadding(0, dp(2), 0, 0)
        }
        row.addView(valueTv)
        return row to valueTv
    }

    private fun createToggleCard(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundBg(Color.parseColor("#0D1216"), cardStroke, 10)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(TextView(context).apply {
                text = title
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setTextColor(textPrimary)
            })
            addView(TextView(context).apply {
                text = subtitle
                textSize = 10f
                setTextColor(textSecondary)
            })
        }
        val sw = Switch(this).apply {
            isChecked = checked
            setOnCheckedChangeListener { _, isChecked -> onChange(isChecked) }
        }
        row.addView(textCol)
        row.addView(sw)
        return row
    }

    private fun createSensitivitySlider(
        label: String,
        min: Int,
        max: Int,
        current: Int,
        formatter: (Int) -> String,
        onChange: (Int) -> Unit
    ): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(4))
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val tvLabel = TextView(this).apply {
            text = label
            textSize = 11f
            setTextColor(textSecondary)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val tvVal = TextView(this).apply {
            text = formatter(current)
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(neonGreen)
        }
        header.addView(tvLabel)
        header.addView(tvVal)
        box.addView(header)

        val seek = SeekBar(this).apply {
            this.max = max - min
            progress = (current - min).coerceIn(0, max - min)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    val v = p + min
                    tvVal.text = formatter(v)
                    onChange(v)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        box.addView(seek)
        return box
    }

    private fun createSecondaryButton(text: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            this.text = text
            textSize = 12f
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            setTextColor(neonGreen)
            background = roundBg(Color.parseColor("#11221B"), neonGreen, 10)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            setOnClickListener { onClick() }
        }
    }

    private fun createCircleCtrl(symbol: String, sizePx: Int, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = symbol
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(textPrimary)
            background = roundBg(Color.parseColor("#1E272E"), cardStroke, sizePx / 2)
            layoutParams = LinearLayout.LayoutParams(sizePx, sizePx)
            setOnClickListener { onClick() }
        }
    }
        private fun roundBg(fillColor: Int, strokeColor: Int, radiusDp: Int): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(fillColor)
            setStroke(dp(1), strokeColor)
            cornerRadius = dp(radiusDp).toFloat()
        }
    }

    private fun spacer(heightPx: Int): View {
        return View(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                heightPx
            )
        }
    }

    private fun spacerW(widthPx: Int): View {
        return View(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                widthPx,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
    }

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).toInt()
    }

    private fun closePdf() {
        try {
            pdfRenderer?.close()
            pdfDescriptor?.close()
        } catch (_: Exception) {}
        pdfRenderer = null
        pdfDescriptor = null
    }

    override fun onDestroy() {
        super.onDestroy()
        stopAutoScroll()
        tts?.stop()
        tts?.shutdown()
        translator?.close()
        closePdf()
    }
}








    
