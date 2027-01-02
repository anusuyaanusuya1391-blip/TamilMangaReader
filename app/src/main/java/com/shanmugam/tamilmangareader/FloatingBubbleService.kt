package com.shanmugam.tamilmangareader

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

data class TranslatedBlock(val rect: Rect, val translatedText: String)

class TranslationOverlayView(context: Context) : View(context) {
    private var blocks: List<TranslatedBlock> = emptyList()
    private val bgPaint = Paint().apply {
        color = Color.argb(240, 255, 255, 255)
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint().apply {
        color = Color.parseColor("#E91E63")
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val textPaint = TextPaint().apply {
        color = Color.BLACK
        isAntiAlias = true
        typeface = Typeface.DEFAULT_BOLD
    }

    fun updateBlocks(newBlocks: List<TranslatedBlock>) {
        blocks = newBlocks
        postInvalidate()
    }

    fun clear() {
        blocks = emptyList()
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        for (block in blocks) {
            val rectF = RectF(block.rect)
            canvas.drawRoundRect(rectF, 12f, 12f, bgPaint)
            canvas.drawRoundRect(rectF, 12f, 12f, borderPaint)

            val width = maxOf(40, block.rect.width() - 16)
            textPaint.textSize = (block.rect.height() / 3.5f).coerceIn(22f, 38f)

            val staticLayout = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                StaticLayout.Builder.obtain(
                    block.translatedText, 0, block.translatedText.length, textPaint, width
                ).setAlignment(Layout.Alignment.ALIGN_CENTER).build()
            } else {
                @Suppress("DEPRECATION")
                StaticLayout(
                    block.translatedText, textPaint, width,
                    Layout.Alignment.ALIGN_CENTER, 1.0f, 0.0f, false
                )
            }

            canvas.save()
            val dy = block.rect.top + (block.rect.height() - staticLayout.height) / 2f
            canvas.translate(block.rect.left + 8f, maxOf(block.rect.top.toFloat(), dy))
            staticLayout.draw(canvas)
            canvas.restore()
        }
    }
}

class FloatingBubbleService : Service(), TextToSpeech.OnInitListener {

    private lateinit var windowManager: WindowManager
    private lateinit var overlayView: TranslationOverlayView
    private lateinit var bubbleContainer: LinearLayout
    private lateinit var mainBubbleFrame: FrameLayout
    private lateinit var mainBubbleBtn: Button
    private lateinit var loadingSpinner: ProgressBar
    private lateinit var menuLayout: LinearLayout
    private lateinit var autoBtn: Button
    private lateinit var playPauseBtn: Button

    private lateinit var tts: TextToSpeech
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var translator: Translator? = null

    private var isTranslatorReady = false
    private var isMenuExpanded = false
    private var isAutoMode = false
    private var isProcessing = false
    private var lastPageSignature = ""
    private var lastSpokenText = ""
    private var availableVoices: List<Voice> = emptyList()
    private var currentVoiceIndex = 0

    private val mainHandler = Handler(Looper.getMainLooper())
    private val SCAN_INTERVAL_MS = 2500L

    private var sourceLangCode = TranslateLanguage.ENGLISH
    private var targetLangCode = TranslateLanguage.TAMIL
    private var ttsSpeed = 1.1f
    private var ttsPitch = 1.0f
    private var ttsVoiceName = ""

    private val autoScanRunnable = object : Runnable {
        override fun run() {
            if (isAutoMode) {
                if (!isProcessing) {
                    captureAndTranslateOverlay(isSingleShot = false)
                }
                mainHandler.postDelayed(this, SCAN_INTERVAL_MS)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        loadPreferences()
        startForegroundNotification()
        tts = TextToSpeech(this, this)
        setupTranslator()
        setupOverlayAndIconMenu()
    }

    private fun loadPreferences() {
        val prefs = getSharedPreferences("MangaReaderPrefs", Context.MODE_PRIVATE)
        sourceLangCode = prefs.getString("source_lang", TranslateLanguage.ENGLISH) ?: TranslateLanguage.ENGLISH
        targetLangCode = prefs.getString("target_lang", TranslateLanguage.TAMIL) ?: TranslateLanguage.TAMIL
        ttsSpeed = prefs.getFloat("tts_speed", 1.1f)
        ttsPitch = prefs.getFloat("tts_pitch", 1.0f)
        ttsVoiceName = prefs.getString("tts_voice_name", "") ?: ""
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundNotification()
        val resultCode = intent?.getIntExtra("RESULT_CODE", Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra("RESULT_DATA", Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra("RESULT_DATA")
        }

        if (resultCode == Activity.RESULT_OK && resultData != null) {
            try {
                val mpManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                mediaProjection = mpManager.getMediaProjection(resultCode, resultData)
                mediaProjection?.registerCallback(object : MediaProjection.Callback() {
                    override fun onStop() {
                        stopAutoMode()
                        virtualDisplay?.release()
                        imageReader?.close()
                        showToast("Screen capture stopped.")
                        stopSelf()
                    }
                }, mainHandler)
                setupVirtualDisplay()
            } catch (e: Exception) {
                showToast("Capture Error: ${e.message}")
            }
        }
        return START_NOT_STICKY
    }

    private fun startForegroundNotification() {
        val channelId = "manga_reader_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId, "Tamil Manga Reader Service", NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val notification: Notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("Tamil Manga Translator Active")
            .setContentText("Tap floating icon to translate")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(1, notification)
        }
    }

    private fun setupTranslator() {
        setLoading(true)
        val options = TranslatorOptions.Builder()
            .setSourceLanguage(sourceLangCode)
            .setTargetLanguage(targetLangCode)
            .build()
        translator = Translation.getClient(options)

        val conditions = DownloadConditions.Builder().build()
        translator?.downloadModelIfNeeded(conditions)
            ?.addOnSuccessListener {
                isTranslatorReady = true
                setLoading(false)
                showToast("Ready ($sourceLangCode → $targetLangCode)")
            }
            ?.addOnFailureListener { e ->
                setLoading(false)
                showToast("Download failed: ${e.message}")
            }
    }

    private fun setLoading(loading: Boolean) {
        mainHandler.post {
            loadingSpinner.visibility = if (loading) View.VISIBLE else View.GONE
            mainBubbleBtn.text = if (loading) "" else if (isMenuExpanded) "✕" else "文A"
        }
    }

    private fun setupOverlayAndIconMenu() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        // Full-screen overlay (touches pass through to manga)
        overlayView = TranslationOverlayView(this)
        val overlayParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            layoutType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        )
        windowManager.addView(overlayView, overlayParams)

        bubbleContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }

        // Icon-Only 6 Buttons Menu (no text labels)
        menuLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            visibility = View.GONE
            setPadding(0, 0, 0, 12)
        }

        val translateBtn = createIconCircle("文A", "#E91E63") {
            captureAndTranslateOverlay(isSingleShot = true)
            toggleMenu(false)
        }
        autoBtn = createIconCircle("⟳", "#757575") {
            if (isAutoMode) stopAutoMode() else startAutoMode()
        }
        playPauseBtn = createIconCircle("▶", "#2196F3") {
            togglePlayPause()
        }
        val voiceBtn = createIconCircle("🎙", "#9C27B0") {
            switchNextVoice()
        }
        val clearBtn = createIconCircle("🧹", "#F44336") {
            overlayView.clear()
            lastPageSignature = ""
            if (::tts.isInitialized) tts.stop()
            showToast("Cleared")
        }
        val settingsBtn = createIconCircle("⚙", "#FF9800") {
            val intent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            startActivity(intent)
            toggleMenu(false)
        }

        menuLayout.addView(translateBtn)
        menuLayout.addView(autoBtn)
        menuLayout.addView(playPauseBtn)
        menuLayout.addView(voiceBtn)
        menuLayout.addView(clearBtn)
        menuLayout.addView(settingsBtn)

        // Main Bubble with integrated Loading Spinner
        mainBubbleFrame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(126, 126)
        }

        mainBubbleBtn = Button(this).apply {
            text = "文A"
            textSize = 15f
            isAllCaps = false
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, 0)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#E91E63"))
                setStroke(4, Color.WHITE)
            }
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        loadingSpinner = ProgressBar(this).apply {
            isIndeterminate = true
            visibility = View.GONE
            indeterminateDrawable.setColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN)
            layoutParams = FrameLayout.LayoutParams(70, 70).apply {
                gravity = Gravity.CENTER
            }
        }

        mainBubbleFrame.addView(mainBubbleBtn)
        mainBubbleFrame.addView(loadingSpinner)

        bubbleContainer.addView(menuLayout)
        bubbleContainer.addView(mainBubbleFrame)

        val bubbleParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = 24
            y = 350
        }

        mainBubbleBtn.setOnTouchListener(object : View.OnTouchListener {
            private var initialX = 0
            private var initialY = 0
            private var initialTouchX = 0f
            private var initialTouchY = 0f
            private var isClick = false

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        initialX = bubbleParams.x
                        initialY = bubbleParams.y
                        initialTouchX = event.rawX
                        initialTouchY = event.rawY
                        isClick = true
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (initialTouchX - event.rawX).toInt()
                        val dy = (event.rawY - initialTouchY).toInt()
                        if (Math.abs(dx) > 10 || Math.abs(dy) > 10) isClick = false
                        bubbleParams.x = initialX + dx
                        bubbleParams.y = initialY + dy
                        windowManager.updateViewLayout(bubbleContainer, bubbleParams)
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (isClick) {
                            toggleMenu(!isMenuExpanded)
                        }
                        return true
                    }
                }
                return false
            }
        })

        windowManager.addView(bubbleContainer, bubbleParams)
    }

    private fun toggleMenu(expand: Boolean) {
        isMenuExpanded = expand
        menuLayout.visibility = if (expand) View.VISIBLE else View.GONE
        if (loadingSpinner.visibility != View.VISIBLE) {
            mainBubbleBtn.text = if (expand) "✕" else "文A"
        }
    }

    private fun createIconCircle(icon: String, hexColor: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = icon
            textSize = 18f
            isAllCaps = false
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, 0)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor(hexColor))
                setStroke(3, Color.WHITE)
            }
            layoutParams = LinearLayout.LayoutParams(108, 108).apply {
                setMargins(0, 0, 0, 12)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun startAutoMode() {
        if (!isTranslatorReady) {
            showToast("Still downloading language model...")
            return
        }
        isAutoMode = true
        lastPageSignature = ""
        autoBtn.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#00C853"))
            setStroke(3, Color.WHITE)
        }
        showToast("Auto-Scroll ON")
        mainHandler.post(autoScanRunnable)
    }

    private fun stopAutoMode() {
        isAutoMode = false
        isProcessing = false
        setLoading(false)
        mainHandler.removeCallbacks(autoScanRunnable)
        autoBtn.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#757575"))
            setStroke(3, Color.WHITE)
        }
        overlayView.clear()
        if (::tts.isInitialized) tts.stop()
        showToast("Auto-Scroll OFF")
    }

    private fun togglePlayPause() {
        if (!::tts.isInitialized) return
        if (tts.isSpeaking) {
            tts.stop()
            playPauseBtn.text = "▶"
            showToast("Paused")
        } else if (lastSpokenText.isNotEmpty()) {
            playPauseBtn.text = "⏸"
            tts.speak(lastSpokenText, TextToSpeech.QUEUE_FLUSH, null, "MANGA_TTS")
            showToast("Reading...")
        } else {
            showToast("Tap 文A to translate first")
        }
    }

    private fun switchNextVoice() {
        if (availableVoices.isEmpty()) {
            showToast("No extra voices on device")
            return
        }
        currentVoiceIndex = (currentVoiceIndex + 1) % availableVoices.size
        val nextVoice = availableVoices[currentVoiceIndex]
        tts.voice = nextVoice
        showToast("Voice: ${nextVoice.locale.displayLanguage}")
    }

    private fun setupVirtualDisplay() {
        try {
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(metrics)
            imageReader = ImageReader.newInstance(metrics.widthPixels, metrics.heightPixels, PixelFormat.RGBA_8888, 2)
            virtualDisplay = mediaProjection?.createVirtualDisplay(
                "ScreenCapture", metrics.widthPixels, metrics.heightPixels, metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, imageReader?.surface, null, mainHandler
            )
        } catch (e: Exception) {
            showToast("Display Error: ${e.message}")
        }
    }

    private fun getOcrRecognizer() = when (sourceLangCode) {
        TranslateLanguage.KOREAN -> TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())
        TranslateLanguage.JAPANESE -> TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
        else -> TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    private fun captureAndTranslateOverlay(isSingleShot: Boolean) {
        if (!isTranslatorReady) {
            showToast("Still downloading language model...")
            return
        }
        try {
            val image = imageReader?.acquireLatestImage()
            if (image == null) {
                showToast("No image - Scroll slightly or Share Entire Screen")
                return
            }
            isProcessing = true
            setLoading(true)

            val planes = image.planes
            val buffer = planes[0].buffer
            val pixelStride = planes[0].pixelStride
            val rowStride = planes[0].rowStride
            val rowPadding = rowStride - pixelStride * image.width

            val bitmap = Bitmap.createBitmap(
                image.width + rowPadding / pixelStride, image.height, Bitmap.Config.ARGB_8888
            )
            bitmap.copyPixelsFromBuffer(buffer)
            image.close()

            val croppedBitmap = Bitmap.createBitmap(bitmap, 0, 0, image.width, image.height)
            val inputImage = InputImage.fromBitmap(croppedBitmap, 0)

            getOcrRecognizer().process(inputImage)
                .addOnSuccessListener { visionText ->
                    val blocks = visionText.textBlocks
                    if (blocks.isEmpty()) {
                        showToast("0 text blocks found")
                        overlayView.clear()
                        lastPageSignature = ""
                        isProcessing = false
                        setLoading(false)
                        return@addOnSuccessListener
                    }

                    val currentSignature = blocks.joinToString("|") { it.text.trim() }
                    if (!isSingleShot && currentSignature == lastPageSignature) {
                        isProcessing = false
                        setLoading(false)
                        return@addOnSuccessListener
                    }
                    lastPageSignature = currentSignature

                    val translatedBlocks = mutableListOf<TranslatedBlock>()
                    val allSpeechText = StringBuilder()
                    val remaining = AtomicInteger(blocks.size)

                    for (block in blocks) {
                        val rect = block.boundingBox
                        val originalText = block.text.replace("\n", " ").trim()
                        if (rect == null || originalText.isBlank()) {
                            if (remaining.decrementAndGet() == 0) finishTranslation(translatedBlocks, allSpeechText.toString(), isSingleShot)
                            continue
                        }

                        translator?.translate(originalText)
                            ?.addOnSuccessListener { translated ->
                                synchronized(translatedBlocks) {
                                    translatedBlocks.add(TranslatedBlock(rect, translated))
                                    allSpeechText.append(translated).append(". ")
                                }
                                if (remaining.decrementAndGet() == 0) finishTranslation(translatedBlocks, allSpeechText.toString(), isSingleShot)
                            }
                            ?.addOnFailureListener {
                                if (remaining.decrementAndGet() == 0) finishTranslation(translatedBlocks, allSpeechText.toString(), isSingleShot)
                            }
                    }
                }
                .addOnFailureListener { e ->
                    showToast("OCR Err: ${e.message}")
                    isProcessing = false
                    setLoading(false)
                }
        } catch (e: Exception) {
            showToast("Cap Err: ${e.message}")
            isProcessing = false
            setLoading(false)
        }
    }

    private fun finishTranslation(blocks: List<TranslatedBlock>, speechText: String, isSingleShot: Boolean) {
        mainHandler.post {
            if ((isAutoMode || isSingleShot) && blocks.isNotEmpty()) {
                overlayView.updateBlocks(blocks)
                lastSpokenText = speechText
                playPauseBtn.text = "⏸"
                tts.speak(speechText, TextToSpeech.QUEUE_FLUSH, null, "MANGA_TTS")
                showToast("Translated ${blocks.size} blocks")
            }
            isProcessing = false
            setLoading(false)
        }
    }

    private fun showToast(message: String) {
        mainHandler.post { Toast.makeText(this, message, Toast.LENGTH_SHORT).show() }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts.setSpeechRate(ttsSpeed)
            tts.setPitch(ttsPitch)

            availableVoices = tts.voices?.sortedWith(
                compareBy({ it.locale.displayLanguage }, { it.name })
            ) ?: emptyList()

            val savedVoice = if (ttsVoiceName.isNotEmpty()) {
                availableVoices.find { it.name == ttsVoiceName }
            } else null

            if (savedVoice != null) {
                tts.voice = savedVoice
                currentVoiceIndex = availableVoices.indexOf(savedVoice).coerceAtLeast(0)
            } else {
                val locale = when (targetLangCode) {
                    TranslateLanguage.KOREAN -> Locale.KOREAN
                    TranslateLanguage.JAPANESE -> Locale.JAPANESE
                    TranslateLanguage.ENGLISH -> Locale.US
                    else -> Locale("ta", "IN")
                }
                tts.setLanguage(locale)
            }
        }
    }

    override fun onDestroy() {
        stopAutoMode()
        super.onDestroy()
        if (::overlayView.isInitialized) windowManager.removeView(overlayView)
        if (::bubbleContainer.isInitialized) windowManager.removeView(bubbleContainer)
        if (::tts.isInitialized) {
            tts.stop()
            tts.shutdown()
        }
        translator?.close()
        virtualDisplay?.release()
        mediaProjection?.stop()
        imageReader?.close()
    }
}
