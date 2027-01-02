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

    private lateinit var ivMangaPage: ImageView
    private lateinit var tvSubtitle: TextView
    private lateinit var tvPageCounter: TextView
    private lateinit var tvReaderStatus: TextView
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
    private var autoTranslate = true
    private var autoRead = true

    private lateinit var tvSettingsStatus: TextView
    private lateinit var tvSourceLang: TextView
    private lateinit var tvTargetLang: TextView
    private lateinit var tvVoiceSelected: TextView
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

    private fun buildReaderUI(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bgDark)
            layoutParams = FrameLayout.LayoutParams(-1, -1)
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(10))
            setBackgroundColor(cardBg)
        }

        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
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
            setOnClickListener { filePickerLauncher.launch(arrayOf("application/pdf", "image/*")) }
        }

        val btnSettings = TextView(this).apply {
            text = "⚙"
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(textPrimary)
            background = roundBg(Color.parseColor("#1E272E"), cardStroke, 20)
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginStart = dp(8) }
            setOnClickListener { showSettings(true) }
        }

        topBar.addView(titleCol)
        topBar.addView(btnImport)
        topBar.addView(btnSettings)
        root.addView(topBar)

        val viewerFrame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
            setBackgroundColor(Color.parseColor("#080B0E"))
        }

        ivMangaPage = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = FrameLayout.LayoutParams(-1, -1)
        }

        emptyStateLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(24), dp(24), dp(24))
            addView(TextView(context).apply { text = "📚"; textSize = 44f; gravity = Gravity.CENTER })
            addView(spacer(dp(10)))
            addView(TextView(context).apply {
                text = "Offline Manga & PDF Reader"
                textSize = 18f
                setTypeface(null, Typeface.BOLD)
                setTextColor(textPrimary)
                gravity = Gravity.CENTER
            })
            addView(spacer(dp(8)))
            addView(Button(context).apply {
                text = "IMPORT PDF / MANGA IMAGES"
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.BLACK)
                background = roundBg(neonGreen, neonGreen, 10)
                setPadding(dp(20), dp(12), dp(20), dp(12))
                setOnClickListener { filePickerLauncher.launch(arrayOf("application/pdf", "image/*")) }
            })
            addView(spacer(dp(12)))
            addView(createSecondaryButton("OPEN SETTINGS / FLOATING BUBBLE") { showSettings(true) })
        }

        viewerFrame.addView(ivMangaPage)
        viewerFrame.addView(emptyStateLayout)
        root.addView(viewerFrame)

        val bottomPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(cardBg)
            setPadding(dp(14), dp(10), dp(14), dp(14))
        }

        tvSubtitle = TextView(this).apply {
            text = "Tap 'SCAN & READ' after opening a page..."
            textSize = 13f
            setTextColor(textPrimary)
            maxLines = 4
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
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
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
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                marginStart = dp(8)
                marginEnd = dp(8)
            }
            setOnClickListener { scanAndReadCurrentPage() }
        }
        val btnPlay = createCircleCtrl("▶") { toggleReaderSpeak() }
        val btnNext = createCircleCtrl("⏭") {
            if (currentPageIndex < totalPages - 1) {
                currentPageIndex++
                renderCurrentPage()
            }
        }

        controlsRow.addView(tvPageCounter)
        controlsRow.addView(btnPrev)
        controlsRow.addView(btnScan)
        controlsRow.addView(btnPlay)
        controlsRow.addView(spacerW(dp(6)))
        controlsRow.addView(btnNext)
        bottomPanel.addView(controlsRow)
        root.addView(bottomPanel)
        return root
    }

    private fun buildSettingsUI(): View {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(bgDark)
            isFillViewport = true
            layoutParams = FrameLayout.LayoutParams(-1, -1)
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(20), dp(16), dp(28))
        }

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
        })
        root.addView(header)

        tvSettingsStatus = TextView(this).apply {
            text = "● READY • OFFLINE MODE"
            textSize = 12f
            setTextColor(neonGreen)
            setPadding(0, 0, 0, dp(12))
        }
        root.addView(tvSettingsStatus)

        val langCard = createCard("Translation Languages")
        val srcPair = createSelectorRow("From (Source)", getLangDisplay(sourceLangCode)) {
            showLangDialog("Source Language") { code ->
                sourceLangCode = code
                tvSourceLang.text = getLangDisplay(code)
                savePrefs()
            }
        }
        langCard.addView(srcPair.first)
        tvSourceLang = srcPair.second
        langCard.addView(spacer(dp(10)))

        val tgtPair = createSelectorRow("To (Target)", getLangDisplay(targetLangCode)) {
            showLangDialog("Target Language") { code ->
                targetLangCode = code
                tvTargetLang.text = getLangDisplay(code)
                savePrefs()
            }
        }
        langCard.addView(tgtPair.first)
        tvTargetLang = tgtPair.second
        langCard.addView(spacer(dp(10)))
        langCard.addView(createSecondaryButton("DOWNLOAD OFFLINE MODEL") { downloadMlKitModel() })
        root.addView(langCard)

        root.addView(spacer(dp(12)))
        val voiceCard = createCard("Speech Engine & Voice")
        val engPair = createSelectorRow("Engine", "Default") { showEngineDialog() }
        voiceCard.addView(engPair.first)
        tvEngineSelected = engPair.second
        voiceCard.addView(spacer(dp(10)))

        val vPair = createSelectorRow("Voice (Online/Offline)", "Loading...") { showVoiceDialog() }
        voiceCard.addView(vPair.first)
        tvVoiceSelected = vPair.second
        voiceCard.addView(spacer(dp(10)))
        voiceCard.addView(createSecondaryButton("TEST VOICE") { testVoice() })
        root.addView(voiceCard)

        root.addView(spacer(dp(16)))
        root.addView(Button(this).apply {
            text = "SAVE & START FLOATING BUBBLE"
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.BLACK)
            background = roundBg(neonGreen, neonGreen, 10)
            layoutParams = LinearLayout.LayoutParams(-1, dp(52))
            setOnClickListener {
                savePrefs()
                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    overlayPermLauncher.launch(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                } else {
                    requestScreenCapture()
                }
            }
        })
        root.addView(spacer(dp(10)))
             root.addView(createSecondaryButton("STOP FLOATING BUBBLE") {}.apply {
            layoutParams = LinearLayout.LayoutParams(-1, dp(46))
            setOnClickListener {
                stopService(Intent(this@MainActivity, FloatingBubbleService::class.java))
                tvSettingsStatus.text = "● STOPPED"
            }
        })
             

        scroll.addView(root)
        return scroll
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
                contentResolver.openInputStream(imageUris[currentPageIndex])?.use {
                    currentBitmap = BitmapFactory.decodeStream(it)
                    ivMangaPage.setImageBitmap(currentBitmap)
                }
            }
            tvReaderStatus.text = "● READY • TAP SCAN"
        } catch (e: Exception) {
            Toast.makeText(this, "Error: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun scanAndReadCurrentPage() {
        val bmp = currentBitmap ?: return Toast.makeText(this, "Import a PDF/Image first", Toast.LENGTH_SHORT).show()
        tvReaderStatus.text = "● SCANNING..."
        textRecognizer.process(InputImage.fromBitmap(bmp, 0))
            .addOnSuccessListener { result ->
                val raw = result.text.trim()
                if (raw.isEmpty()) {
                    tvReaderStatus.text = "● NO TEXT FOUND"
                    return@addOnSuccessListener
                }
                if (autoTranslate) {
                    tvReaderStatus.text = "● TRANSLATING..."
                    setupTranslator()
                    translator?.downloadModelIfNeeded()?.addOnSuccessListener {
                        translator?.translate(raw)?.addOnSuccessListener { translated ->
                            lastReaderText = translated
                            tvSubtitle.text = translated
                            tvReaderStatus.text = "● READING..."
                            speakText(translated)
                        }
                    }?.addOnFailureListener {
                        tvReaderStatus.text = "● DOWNLOAD MODEL IN SETTINGS"
                    }
                } else {
                    lastReaderText = raw
                    tvSubtitle.text = raw
                    speakText(raw)
                }
            }
            .addOnFailureListener { tvReaderStatus.text = "● OCR FAILED" }
    }

    private fun speakText(text: String) {
        if (!isTtsReady) return
        tts?.setSpeechRate(speechRate)
        tts?.setPitch(speechPitch)
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "GMV")
    }

    private fun toggleReaderSpeak() {
        if (tts?.isSpeaking == true) {
            tts?.stop()
            tvReaderStatus.text = "● PAUSED"
        } else if (lastReaderText.isNotEmpty()) {
            speakText(lastReaderText)
        } else {
            scanAndReadCurrentPage()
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
        tvSettingsStatus.text = "● DOWNLOADING..."
        setupTranslator()
        translator?.downloadModelIfNeeded()
            ?.addOnSuccessListener { tvSettingsStatus.text = "● MODEL READY" }
            ?.addOnFailureListener { tvSettingsStatus.text = "● DOWNLOAD FAILED" }
    }

    private fun requestScreenCapture() {
        val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        captureLauncher.launch(mgr.createScreenCaptureIntent())
    }

    private fun loadPrefs() {
        sourceLangCode = prefs.getString("source_lang", TranslateLanguage.ENGLISH) ?: TranslateLanguage.ENGLISH
        targetLangCode = prefs.getString("target_lang", TranslateLanguage.TAMIL) ?: TranslateLanguage.TAMIL
        selectedVoiceName = prefs.getString("voice_name", "") ?: ""
        selectedEnginePkg = prefs.getString("tts_engine", "") ?: ""
        speechRate = prefs.getFloat("speech_rate", 1.1f)
        speechPitch = prefs.getFloat("speech_pitch", 1.0f)
        autoTranslate = prefs.getBoolean("auto_translate", true)
        autoRead = prefs.getBoolean("auto_read", true)
    }

    private fun savePrefs() {
        prefs.edit()
            .putString("source_lang", sourceLangCode)
            .putString("target_lang", targetLangCode)
            .putString("voice_name", selectedVoiceName)
            .putString("tts_engine", selectedEnginePkg)
            .putFloat("speech_rate", speechRate)
            .putFloat("speech_pitch", speechPitch)
            .putBoolean("auto_translate", autoTranslate)
            .putBoolean("auto_read", autoRead)
            .apply()
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            isTtsReady = true
            tvEngineSelected.text = if (selectedEnginePkg.isNotEmpty()) selectedEnginePkg else (tts?.defaultEngine ?: "Default")
            tvVoiceSelected.text = if (selectedVoiceName.isNotEmpty()) selectedVoiceName else "Tap to choose voice"
        }
    }

    private fun showLangDialog(title: String, onSel: (String) -> Unit) {
        val items = allLanguages.map { it.second }.toTypedArray()
        AlertDialog.Builder(this).setTitle(title).setItems(items) { _, i -> onSel(allLanguages[i].first) }.show()
    }

    private fun showEngineDialog() {
        val engines = tts?.engines ?: return
        AlertDialog.Builder(this).setTitle("Speech Engine")
            .setItems(engines.map { it.label }.toTypedArray()) { _, i ->
                selectedEnginePkg = engines[i].name
                tts?.shutdown()
                tts = TextToSpeech(this, this, selectedEnginePkg)
                savePrefs()
            }.show()
    }

    private fun showVoiceDialog() {
        val voices = tts?.voices?.sortedBy { it.locale.displayLanguage } ?: return
        val names = voices.map { "${it.locale.displayLanguage} - ${it.name}" }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Select Voice")
            .setItems(names) { _, i ->
                selectedVoiceName = voices[i].name
                tts?.voice = voices[i]
                tvVoiceSelected.text = selectedVoiceName
                savePrefs()
            }.show()
    }

    private fun testVoice() {
        val msg = if (targetLangCode == "ta") "வணக்கம், ஜெமினி மங்காவாய்ஸ் தயாராக உள்ளது." else "Hello, Gemini MangaVoice is ready."
        speakText(msg)
    }

    private fun closePdf() {
        try {
            pdfRenderer?.close()
            pdfDescriptor?.close()
        } catch (_: Exception) {}
        pdfRenderer = null
        pdfDescriptor = null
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

    private fun createSelectorRow(label: String, value: String, onClick: () -> Unit): Pair<LinearLayout, TextView> {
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

    private fun createSecondaryButton(text: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            this.text = text
            textSize = 11f
            setTextColor(neonGreen)
            background = roundBg(Color.parseColor("#1B2329"), neonGreen, 8)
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

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun spacer(h: Int): View = View(this).apply { layoutParams = LinearLayout.LayoutParams(1, h) }
    private fun spacerW(w: Int): View = View(this).apply { layoutParams = LinearLayout.LayoutParams(w, 1) }

    override fun onDestroy() {
        closePdf()
        tts?.stop()
        tts?.shutdown()
        translator?.close()
        textRecognizer.close()
        super.onDestroy()
    }
}
