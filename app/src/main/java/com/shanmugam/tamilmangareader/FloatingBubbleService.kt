package com.shanmugam.tamilmangareader

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.text.StaticLayout
import android.text.TextPaint
import android.util.DisplayMetrics
import android.view.*
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.Locale

class FloatingBubbleService : Service(), TextToSpeech.OnInitListener {

    private lateinit var windowManager: WindowManager
    private lateinit var prefs: SharedPreferences
    private val mainHandler = Handler(Looper.getMainLooper())

    private var bubbleView: LinearLayout? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var overlayView: ImageView? = null

    private var btnTranslate: TextView? = null
    private var btnPlayPause: TextView? = null
    private var btnClear: TextView? = null
    private var btnClose: TextView? = null

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private var screenWidth = 1080
    private var screenHeight = 2400
    private var screenDensity = 420

    private var tts: TextToSpeech? = null
    private var isTtsReady = false
    private var translator: Translator? = null
    private val textRecognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    private var bubbleQueue: MutableList<Pair<Rect, String>> = mutableListOf()
    private var currentBubbleIndex = 0
    private var isSpeakingNow = false
    private var isPausedByUser = false
    private var baseOverlayBitmap: Bitmap? = null

    private val neonGreen = Color.parseColor("#00E676")
    private val darkBg = Color.parseColor("#E6141A1E")

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        prefs = getSharedPreferences("GMV_PREFS", Context.MODE_PRIVATE)

        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(metrics)
        screenWidth = metrics.widthPixels
        screenHeight = metrics.heightPixels
        screenDensity = metrics.densityDpi

        createNotificationChannel()
        startForeground(101, buildNotification())

        tts = TextToSpeech(this, this)
        setupTranslator()
        createFloatingBubble()
    }
       override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent != null && intent.hasExtra("RESULT_CODE") && intent.hasExtra("DATA")) {
            val resultCode = intent.getIntExtra("RESULT_CODE", Activity.RESULT_CANCELED)
            @Suppress("DEPRECATION")
            val data: Intent? = intent.getParcelableExtra("DATA")
            if (resultCode == Activity.RESULT_OK && data != null) {
                setupMediaProjection(resultCode, data)
            }
        }
        return START_STICKY
    }

    private fun setupMediaProjection(resultCode: Int, data: Intent) {
        try {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjection?.stop()
            mediaProjection = mpm.getMediaProjection(resultCode, data)
                        mediaProjection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    stopSelf()
                }
            }, mainHandler)


            imageReader?.close()
            imageReader = ImageReader.newInstance(
                screenWidth,
                screenHeight,
                PixelFormat.RGBA_8888,
                2
            )

            virtualDisplay?.release()
            virtualDisplay = mediaProjection?.createVirtualDisplay(
                "GMV_Capture",
                screenWidth,
                screenHeight,
                screenDensity,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader?.surface,
                null,
                mainHandler
            )
            Toast.makeText(this, "Floating Bubble Ready!", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Capture Error: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun createFloatingBubble() {
        val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        bubbleParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            layoutType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 20
            y = 300
        }

        bubbleView = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundBg(darkBg, neonGreen, 28)
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }

        btnTranslate = makeBubbleBtn("文A", neonGreen, Color.BLACK) {
            captureAndTranslateScreen()
        }
        btnPlayPause = makeBubbleBtn("▶", Color.parseColor("#243038"), Color.WHITE) {
            togglePlayPause()
        }
        btnClear = makeBubbleBtn("✕", Color.parseColor("#243038"), Color.parseColor("#FFB74D")) {
            clearOverlayAndStop()
        }
        btnClose = makeBubbleBtn("■", Color.parseColor("#243038"), Color.parseColor("#FF5252")) {
            stopSelf()
        }

        bubbleView?.addView(btnTranslate)
        bubbleView?.addView(btnPlayPause)
        bubbleView?.addView(btnClear)
        bubbleView?.addView(btnClose)

        setupBubbleDrag()
        windowManager.addView(bubbleView, bubbleParams)
    }

    private fun makeBubbleBtn(label: String, bg: Int, fg: Int, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            textSize = 13f
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            setTextColor(fg)
            background = roundBg(bg, Color.TRANSPARENT, 18)
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(36)).apply {
                marginStart = dp(3)
                marginEnd = dp(3)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun setupBubbleDrag() {
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f

        bubbleView?.setOnTouchListener { _, event ->
            val params = bubbleParams ?: return@setOnTouchListener false
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initialX + (event.rawX - initialTouchX).toInt()
                    params.y = initialY + (event.rawY - initialTouchY).toInt()
                    windowManager.updateViewLayout(bubbleView, params)
                    true
                }
                else -> false
            }
        }
    }
        private fun captureAndTranslateScreen() {
        val reader = imageReader
        if (reader == null) {
            Toast.makeText(this, "Restart bubble from app settings", Toast.LENGTH_SHORT).show()
            return
        }

        clearOverlayAndStop()
        bubbleView?.visibility = View.INVISIBLE

        mainHandler.postDelayed({
            try {
                val image = reader.acquireLatestImage()
                if (image == null) {
                    bubbleView?.visibility = View.VISIBLE
                    Toast.makeText(this, "No screen frame yet, tap 文A again", Toast.LENGTH_SHORT).show()
                    return@postDelayed
                }

                val planes = image.planes
                val buffer = planes[0].buffer
                val pixelStride = planes[0].pixelStride
                val rowStride = planes[0].rowStride
                val rowPadding = rowStride - pixelStride * screenWidth

                val bmp = Bitmap.createBitmap(
                    screenWidth + rowPadding / pixelStride,
                    screenHeight,
                    Bitmap.Config.ARGB_8888
                )
                bmp.copyPixelsFromBuffer(buffer)
                image.close()

                val cropped = Bitmap.createBitmap(bmp, 0, 0, screenWidth, screenHeight)
                bubbleView?.visibility = View.VISIBLE
                processScreenBitmap(cropped)
            } catch (e: Exception) {
                bubbleView?.visibility = View.VISIBLE
                Toast.makeText(this, "Capture failed: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }, 120)
    }

    private fun processScreenBitmap(screenBmp: Bitmap) {
        val input = InputImage.fromBitmap(screenBmp, 0)
        textRecognizer.process(input)
            .addOnSuccessListener { visionText ->
                val blocks = visionText.textBlocks.filter {
                    it.text.isNotBlank() && it.boundingBox != null
                }
                if (blocks.isEmpty()) {
                    Toast.makeText(this, "No text detected on screen", Toast.LENGTH_SHORT).show()
                    return@addOnSuccessListener
                }

                val readRtl = prefs.getBoolean("read_rtl", true)
                val sortedBlocks = if (readRtl) {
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

                val overlayBmp = Bitmap.createBitmap(screenWidth, screenHeight, Bitmap.Config.ARGB_8888)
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
                isPausedByUser = false
                var startedReading = false

                sortedBlocks.forEach { block ->
                    val raw = block.text.replace("\n", " ").trim()
                    val rect = block.boundingBox ?: return@forEach
                    translator?.translate(raw)
                        ?.addOnSuccessListener { translated ->
                            drawTranslatedBox(canvas, rect, translated, bgPaint, borderPaint)
                            showOverlayBitmap(overlayBmp)
                            bubbleQueue.add(rect to translated)
                            if (!startedReading && prefs.getBoolean("auto_read", true)) {
                                startedReading = true
                                readNextBubbleInQueue()
                            }
                        }
                }
            }
            .addOnFailureListener { e ->
                Toast.makeText(this, "OCR error: ${e.message}", Toast.LENGTH_SHORT).show()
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

        var textSize = (availH * 0.42f).coerceIn(14f, 40f)
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            typeface = Typeface.DEFAULT_BOLD
            this.textSize = textSize
        }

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

    private fun showOverlayBitmap(bmp: Bitmap) {
        mainHandler.post {
            if (overlayView == null) {
                val layoutType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                } else {
                    @Suppress("DEPRECATION")
                    WindowManager.LayoutParams.TYPE_PHONE
                }

                val params = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    layoutType,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT
                )

                overlayView = ImageView(this).apply {
                    scaleType = ImageView.ScaleType.FIT_XY
                }
                windowManager.addView(overlayView, params)
                bubbleView?.let {
                    windowManager.removeView(it)
                    windowManager.addView(it, bubbleParams)
                }
            }
            overlayView?.setImageBitmap(bmp)
        }
    }
        private fun readNextBubbleInQueue() {
        if (currentBubbleIndex < 0) currentBubbleIndex = 0
        if (currentBubbleIndex >= bubbleQueue.size) {
            isSpeakingNow = false
            updatePlayPauseIcon()
            return
        }

        val (rect, text) = bubbleQueue[currentBubbleIndex]
        highlightActiveBubble(rect)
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
        showOverlayBitmap(tempBmp)
    }

    private fun speakBubbleText(text: String) {
        if (!isTtsReady || text.isBlank()) {
            currentBubbleIndex++
            readNextBubbleInQueue()
            return
        }
        val rate = prefs.getFloat("speech_rate", 1.1f)
        val pitch = prefs.getFloat("speech_pitch", 1.0f)
        tts?.setSpeechRate(rate)
        tts?.setPitch(pitch)

        val id = "GMV_FLOAT_$currentBubbleIndex"
        val params = Bundle().apply {
            putString(TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID, id)
        }
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, params, id)
        isSpeakingNow = true
        updatePlayPauseIcon()
    }

    private fun togglePlayPause() {
        if (bubbleQueue.isEmpty()) {
            captureAndTranslateScreen()
            return
        }
        if (isSpeakingNow) {
            tts?.stop()
            isSpeakingNow = false
            isPausedByUser = true
            updatePlayPauseIcon()
        } else {
            isPausedByUser = false
            if (currentBubbleIndex >= bubbleQueue.size) currentBubbleIndex = 0
            readNextBubbleInQueue()
        }
    }

    private fun updatePlayPauseIcon() {
        mainHandler.post {
            btnPlayPause?.text = if (isSpeakingNow) "⏸" else "▶"
            btnPlayPause?.setTextColor(if (isSpeakingNow) Color.BLACK else Color.WHITE)
            btnPlayPause?.background = roundBg(
                if (isSpeakingNow) neonGreen else Color.parseColor("#243038"),
                Color.TRANSPARENT,
                18
            )
        }
    }

    private fun clearOverlayAndStop() {
        tts?.stop()
        isSpeakingNow = false
        isPausedByUser = false
        bubbleQueue.clear()
        currentBubbleIndex = 0
        baseOverlayBitmap = null
        updatePlayPauseIcon()

        mainHandler.post {
            overlayView?.let {
                try {
                    windowManager.removeView(it)
                } catch (_: Exception) {}
                overlayView = null
            }
        }
    }

    private fun setupTranslator() {
        val src = prefs.getString("source_lang", TranslateLanguage.ENGLISH) ?: TranslateLanguage.ENGLISH
        val tgt = prefs.getString("target_lang", TranslateLanguage.TAMIL) ?: TranslateLanguage.TAMIL
        translator?.close()
        val options = TranslatorOptions.Builder()
            .setSourceLanguage(src)
            .setTargetLanguage(tgt)
            .build()
        translator = Translation.getClient(options)
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            isTtsReady = true
            val targetLang = prefs.getString("target_lang", TranslateLanguage.TAMIL) ?: TranslateLanguage.TAMIL
            val savedVoice = prefs.getString("voice_name", "") ?: ""
            val voices = tts?.voices
            val match = if (savedVoice.isNotEmpty()) {
                voices?.find { it.name == savedVoice }
            } else {
                voices?.find {
                    it.locale.language.equals(targetLang, ignoreCase = true) && !it.isNetworkConnectionRequired
                } ?: voices?.find {
                    it.locale.language.equals(targetLang, ignoreCase = true)
                }
            }
            if (match != null) tts?.voice = match else tts?.language = Locale(targetLang)

            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) {
                    if (isPausedByUser) return
                    if (utteranceId?.startsWith("GMV_FLOAT_") == true) {
                        currentBubbleIndex++
                        mainHandler.post { readNextBubbleInQueue() }
                    }
                }
                override fun onError(utteranceId: String?) {
                    isSpeakingNow = false
                    updatePlayPauseIcon()
                }
            })
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                "GMV_CHANNEL",
                "MangaVoice Bubble Service",
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        return NotificationCompat.Builder(this, "GMV_CHANNEL")
            .setContentTitle("Gemini MangaVoice")
            .setContentText("Floating translator bubble is active")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .build()
    }

    private fun roundBg(fillColor: Int, strokeColor: Int, radiusDp: Int): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(fillColor)
            setStroke(dp(1), strokeColor)
            cornerRadius = dp(radiusDp).toFloat()
        }
    }

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).toInt()
    }

    override fun onDestroy() {
        super.onDestroy()
        clearOverlayAndStop()
        bubbleView?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {}
            bubbleView = null
        }
        virtualDisplay?.release()
        imageReader?.close()
        mediaProjection?.stop()
        tts?.shutdown()
        translator?.close()
    }
}


 

    
