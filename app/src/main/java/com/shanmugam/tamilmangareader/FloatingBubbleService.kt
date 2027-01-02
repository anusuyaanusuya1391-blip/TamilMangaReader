package com.shanmugam.tamilmangareader

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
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
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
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

    private var bubbleView: View? = null
    private var statusBarView: TextView? = null
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private var tts: TextToSpeech? = null
    private var isTtsReady = false
    private var translator: Translator? = null
    private val textRecognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    private var screenWidth = 1080
    private var screenHeight = 2400
    private var screenDensity = 440

    private var isProcessing = false
    private var isSpeaking = false
    private var lastTranslatedText = ""
    private var retryCount = 0

    private val neonGreen = Color.parseColor("#00E676")
    private val bgDark = Color.parseColor("#E6141A1E")
    private val strokeDark = Color.parseColor("#243038")

    override fun onCreate() {
        super.onCreate()
        prefs = getSharedPreferences("GMV_PREFS", Context.MODE_PRIVATE)
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager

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
        showTopStatusBar()
        showFloatingBubble()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val resultCode = intent?.getIntExtra("RESULT_CODE", -1) ?: -1
        val data: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra("DATA", Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra("DATA")
        }

        if (resultCode != -1 && data != null && mediaProjection == null) {
            val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjection = mgr.getMediaProjection(resultCode, data)
            setupVirtualDisplay()
        }
        return START_STICKY
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            isTtsReady = true
            applyTtsSettings()
        }
    }

    private fun applyTtsSettings() {
        if (!isTtsReady) return
        val rate = prefs.getFloat("speech_rate", 1.1f)
        val pitch = prefs.getFloat("speech_pitch", 1.0f)
        val voiceName = prefs.getString("voice_name", "") ?: ""
        val targetLang = prefs.getString("target_lang", TranslateLanguage.TAMIL) ?: TranslateLanguage.TAMIL

        tts?.setSpeechRate(rate)
        tts?.setPitch(pitch)

        val voices = tts?.voices
        val chosen = if (voiceName.isNotEmpty()) {
            voices?.find { it.name == voiceName }
        } else {
            voices?.firstOrNull { it.locale.language.equals(targetLang, ignoreCase = true) }
        }
        if (chosen != null) {
            tts?.voice = chosen
        } else {
            tts?.language = Locale(targetLang)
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

    private fun setupVirtualDisplay() {
        imageReader = ImageReader.newInstance(
            screenWidth,
            screenHeight,
            PixelFormat.RGBA_8888,
            2
        )
        virtualDisplay = mediaProjection?.createVirtualDisplay(
            "GMV_ScreenCapture",
            screenWidth,
            screenHeight,
            screenDensity,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface,
            null,
            mainHandler
        )
    }

    private fun showTopStatusBar() {
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else
                @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(32)
        }

        statusBarView = TextView(this).apply {
            text = "● READY"
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(neonGreen)
            setPadding(dp(12), dp(5), dp(12), dp(5))
            background = GradientDrawable().apply {
                setColor(bgDark)
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), neonGreen)
            }
            visibility = View.GONE
        }

        windowManager.addView(statusBarView, params)
    }

    private fun updateStatus(text: String, show: Boolean = true) {
        mainHandler.post {
            statusBarView?.text = text
            statusBarView?.visibility = if (show) View.VISIBLE else View.GONE
        }
    }

    private fun showFloatingBubble() {
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else
                @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = dp(12)
            y = screenHeight / 3
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(6), dp(8), dp(6), dp(8))
            background = GradientDrawable().apply {
                setColor(bgDark)
                cornerRadius = dp(24).toFloat()
                setStroke(dp(1), strokeDark)
            }
        }

        // Button 1: Translate (文A) — Single-Tap 1 Scan
        val btnTranslate = createBubbleButton("文A", neonGreen) {
            if (!isProcessing) {
                retryCount = 0
                captureAndProcessScreen()
            }
        }

        // Button 2: Play / Pause (▶)
        val btnPlay = createBubbleButton("▶", Color.WHITE) {
            togglePlayPause()
        }

        // Button 3: Settings (⚙)
        val btnSettings = createBubbleButton("⚙", Color.parseColor("#B0BEC5")) {
            val intent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            startActivity(intent)
        }

        container.addView(btnTranslate)
        container.addView(spacer(dp(6)))
        container.addView(btnPlay)
        container.addView(spacer(dp(6)))
        container.addView(btnSettings)

        // Dragging support
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f

        container.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initialX - (event.rawX - initialTouchX).toInt()
                    params.y = initialY + (event.rawY - initialTouchY).toInt()
                    windowManager.updateViewLayout(bubbleView, params)
                    true
                }
                else -> false
            }
        }

        bubbleView = container
        windowManager.addView(bubbleView, params)
    }

    private fun createBubbleButton(symbol: String, color: Int, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = symbol
            textSize = 15f
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            setTextColor(color)
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#1E272E"))
                setStroke(dp(1), Color.parseColor("#37474F"))
            }
            setOnClickListener { onClick() }
        }
    }

    private fun captureAndProcessScreen() {
        val reader = imageReader ?: run {
            Toast.makeText(this, "Restart bubble from app", Toast.LENGTH_SHORT).show()
            return
        }

        isProcessing = true
        updateStatus("● SCANNING OCR...", true)

        mainHandler.postDelayed({
            try {
                val image = reader.acquireLatestImage()
                if (image == null) {
                    handleRetryOrFail()
                    return@postDelayed
                }

                val planes = image.planes
                val buffer = planes[0].buffer
                val pixelStride = planes[0].pixelStride
                val rowStride = planes[0].rowStride
                val rowPadding = rowStride - pixelStride * screenWidth

                val fullBitmap = Bitmap.createBitmap(
                    screenWidth + rowPadding / pixelStride,
                    screenHeight,
                    Bitmap.Config.ARGB_8888
                )
                fullBitmap.copyPixelsFromBuffer(buffer)
                image.close()

                // 50% Downscale for faster, smooth OCR without lag
                val scaledWidth = (screenWidth * 0.5f).toInt()
                val scaledHeight = (screenHeight * 0.5f).toInt()
                val cropped = Bitmap.createBitmap(fullBitmap, 0, 0, screenWidth, screenHeight)
                val scaledBitmap = Bitmap.createScaledBitmap(cropped, scaledWidth, scaledHeight, true)
                fullBitmap.recycle()
                cropped.recycle()

                runOcr(scaledBitmap)
            } catch (e: Exception) {
                handleRetryOrFail()
            }
        }, 120)
    }

    private fun handleRetryOrFail() {
        if (retryCount < 2) {
            retryCount++
            mainHandler.postDelayed({ captureAndProcessScreen() }, 250)
        } else {
            isProcessing = false
            updateStatus("● READY", false)
            Toast.makeText(this, "Scan missed. Tap 文A again.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun runOcr(bitmap: Bitmap) {
        val inputImage = InputImage.fromBitmap(bitmap, 0)
        textRecognizer.process(inputImage)
            .addOnSuccessListener { visionText ->
                bitmap.recycle()
                val rawText = visionText.text.trim()
                if (rawText.isEmpty()) {
                    isProcessing = false
                    updateStatus("● NO TEXT FOUND", true)
                    mainHandler.postDelayed({ updateStatus("● READY", false) }, 1500)
                    return@addOnSuccessListener
                }

                val autoTranslate = prefs.getBoolean("auto_translate", true)
                if (autoTranslate) {
                    translateText(rawText)
                } else {
                    lastTranslatedText = rawText
                    isProcessing = false
                    maybeSpeak(rawText)
                }
            }
            .addOnFailureListener {
                bitmap.recycle()
                isProcessing = false
                updateStatus("● OCR FAILED", true)
                mainHandler.postDelayed({ updateStatus("● READY", false) }, 1500)
            }
    }

    private fun translateText(text: String) {
        updateStatus("● TRANSLATING...", true)
        setupTranslator()
        val client = translator ?: return

        client.downloadModelIfNeeded()
            .addOnSuccessListener {
                client.translate(text)
                    .addOnSuccessListener { translated ->
                        lastTranslatedText = translated
                        isProcessing = false
                        updateStatus("● READY", false)
                        maybeSpeak(translated)
                    }
                    .addOnFailureListener {
                        isProcessing = false
                        updateStatus("● TRANSLATE FAILED", true)
                        mainHandler.postDelayed({ updateStatus("● READY", false) }, 1500)
                    }
            }
            .addOnFailureListener {
                isProcessing = false
                updateStatus("● MODEL MISSING", true)
                mainHandler.postDelayed({ updateStatus("● READY", false) }, 2000)
            }
    }

    private fun maybeSpeak(text: String) {
        val autoRead = prefs.getBoolean("auto_read", true)
        if (!autoRead || !isTtsReady) return
        applyTtsSettings()
        isSpeaking = true
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "GMV_READ")
    }

    private fun togglePlayPause() {
        if (!isTtsReady) return
        if (tts?.isSpeaking == true) {
            tts?.stop()
            isSpeaking = false
            updateStatus("● PAUSED", true)
            mainHandler.postDelayed({ updateStatus("● READY", false) }, 1000)
        } else if (lastTranslatedText.isNotEmpty()) {
            applyTtsSettings()
            isSpeaking = true
            tts?.speak(lastTranslatedText, TextToSpeech.QUEUE_FLUSH, null, "GMV_READ")
        } else {
            Toast.makeText(this, "Tap 文A to scan a page first", Toast.LENGTH_SHORT).show()
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                "GMV_CHANNEL",
                "Gemini MangaVoice Service",
                NotificationManager.IMPORTANCE_LOW
            )
            val mgr = getSystemService(NotificationManager::class.java)
            mgr.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, "GMV_CHANNEL")
        } else {
            @Suppress("DEPRECATION") Notification.Builder(this)
        }
        return builder
            .setContentTitle("Gemini MangaVoice Active")
            .setContentText("Tap 文A on the bubble to scan & read.")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .build()
    }

    private fun spacer(h: Int): View = View(this).apply { layoutParams = LinearLayout.LayoutParams(1, h) }
    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        bubbleView?.let { windowManager.removeView(it) }
        statusBarView?.let { windowManager.removeView(it) }
        virtualDisplay?.release()
        imageReader?.close()
        mediaProjection?.stop()
        tts?.stop()
        tts?.shutdown()
        translator?.close()
        textRecognizer.close()
        super.onDestroy()
    }
}
