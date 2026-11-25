package com.chessvision.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.chessvision.overlay.engine.ChessGameState
import com.chessvision.overlay.engine.StockfishEngine
import com.chessvision.overlay.ui.ArrowOverlayView
import com.chessvision.overlay.ui.CalibrationOverlayView
import com.chessvision.overlay.vision.BoardDetector
import com.chessvision.overlay.vision.LiteRTPieceClassifier
import com.chessvision.overlay.vision.SquareAnalyzer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ChessOverlayService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var captureLoopJob: Job? = null

    private lateinit var windowManager: WindowManager
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private var arrowView: ArrowOverlayView? = null
    private var controlPillView: View? = null
    private var calibrationView: CalibrationOverlayView? = null
    private var tvBestMove: TextView? = null
    private var btnFlipSide: Button? = null

    private lateinit var stockfish: StockfishEngine
    private lateinit var liteRTClassifier: LiteRTPieceClassifier
    private val gameState = ChessGameState()
    private val squareAnalyzer = SquareAnalyzer()

    @Volatile
    private var playingWhite = true

    @Volatile
    private var moveTimeMs = 160L

    @Volatile
    private var lockedBoardRect: Rect? = null

    private var screenWidth = 1080
    private var screenHeight = 2400
    private var screenDpi = 420

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        stockfish = StockfishEngine(this)
        liteRTClassifier = LiteRTPieceClassifier(this)
        readDisplayMetrics()
        loadSavedBoardRect()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                playingWhite = intent.getBooleanExtra(EXTRA_PLAYING_WHITE, true)
                moveTimeMs = intent.getLongExtra(EXTRA_MOVE_TIME_MS, 160L)
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, -1)
                val resultData = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }

                startForegroundWithNotification()
                setupOverlayViews()

                if (resultCode != -1 && resultData != null) {
                    startMediaProjection(resultCode, resultData)
                    startEngineAndLoop()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun startForegroundWithNotification() {
        val channelId = "chessvision_overlay_channel"
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            channelId,
            getString(R.string.notif_channel_name),
            NotificationManager.IMPORTANCE_LOW
        )
        nm.createNotificationChannel(channel)

        val notification: Notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(getString(R.string.notif_body))
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun fullScreenOverlayParams(touchable: Boolean): WindowManager.LayoutParams {
        val flags = if (touchable) {
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        } else {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        }
        return WindowManager.LayoutParams(
            screenWidth,
            screenHeight,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }

    private fun setupOverlayViews() {
        if (arrowView == null) {
            val av = ArrowOverlayView(this)
            windowManager.addView(av, fullScreenOverlayParams(touchable = false))
            arrowView = av
        }

        if (controlPillView == null) {
            val pill = LayoutInflater.from(this).inflate(R.layout.overlay_controls, null)
            val pillParams = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = 24
                y = 140
            }

            tvBestMove = pill.findViewById(R.id.tvBestMove)
            btnFlipSide = pill.findViewById(R.id.btnFlipSide)
            btnFlipSide?.text = if (playingWhite) "W" else "B"

            // Tap move label anytime to force an immediate best-move calculation
            tvBestMove?.setOnClickListener {
                serviceScope.launch { analyzeCurrentPosition() }
            }

            val dragHandle = pill.findViewById<TextView>(R.id.tvDragHandle)
            var initialX = 0
            var initialY = 0
            var touchX = 0f
            var touchY = 0f
            dragHandle.setOnTouchListener { _, event ->
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        initialX = pillParams.x
                        initialY = pillParams.y
                        touchX = event.rawX
                        touchY = event.rawY
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        pillParams.x = initialX + (event.rawX - touchX).toInt()
                        pillParams.y = initialY + (event.rawY - touchY).toInt()
                        windowManager.updateViewLayout(pill, pillParams)
                        true
                    }
                    else -> false
                }
            }

            pill.findViewById<Button>(R.id.btnLockBoard).setOnClickListener {
                openCalibrationFrame()
            }

            btnFlipSide?.setOnClickListener {
                playingWhite = !playingWhite
                btnFlipSide?.text = if (playingWhite) "W" else "B"
                resetGameAndAnalyze()
            }

            pill.findViewById<Button>(R.id.btnResetGame).setOnClickListener {
                resetGameAndAnalyze()
            }

            pill.findViewById<Button>(R.id.btnCloseOverlay).setOnClickListener {
                stopSelf()
            }

            windowManager.addView(pill, pillParams)
            controlPillView = pill
        }
    }

    private fun openCalibrationFrame() {
        if (calibrationView != null) return
        val defaultSize = (screenWidth * 0.94f).toInt()
        val initial = lockedBoardRect ?: Rect(
            (screenWidth - defaultSize) / 2,
            (screenHeight - defaultSize) / 2,
            (screenWidth + defaultSize) / 2,
            (screenHeight + defaultSize) / 2
        )

        val calView = CalibrationOverlayView(this, initial) { confirmedRect ->
            lockedBoardRect = confirmedRect
            saveBoardRect(confirmedRect)
            removeCalibrationView()
            resetGameAndAnalyze()
        }
        windowManager.addView(calView, fullScreenOverlayParams(touchable = true))
        calibrationView = calView
    }

    private fun removeCalibrationView() {
        calibrationView?.let {
            try { windowManager.removeView(it) } catch (_: Exception) {}
        }
        calibrationView = null
    }

    private fun startMediaProjection(resultCode: Int, data: Intent) {
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val proj = mpm.getMediaProjection(resultCode, data) ?: return
        proj.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                stopSelf()
            }
        }, null)
        mediaProjection = proj

        imageReader = ImageReader.newInstance(screenWidth, screenHeight, PixelFormat.RGBA_8888, 3)
        virtualDisplay = proj.createVirtualDisplay(
            "ChessVisionCapture",
            screenWidth,
            screenHeight,
            screenDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader!!.surface,
            null,
            null
        )
    }

    private fun startEngineAndLoop() {
        captureLoopJob?.cancel()
        captureLoopJob = serviceScope.launch {
            withContext(Dispatchers.Main) {
                tvBestMove?.text = "INIT..."
            }
            stockfish.start(threads = 2, hashMb = 64)

            if (playingWhite) {
                analyzeCurrentPosition()
            } else {
                withContext(Dispatchers.Main) {
                    val tag = if (stockfish.usingFallback) "AI" else "SF"
                    tvBestMove?.text = "$tag WAIT"
                }
            }

            while (isActive) {
                delay(120L)
                if (calibrationView != null) continue
                val frame = acquireLatestBitmap() ?: continue
                try {
                    processFrame(frame)
                } finally {
                    frame.recycle()
                }
            }
        }
    }

    private suspend fun processFrame(frame: Bitmap) {
        var rect = lockedBoardRect
        if (rect == null) {
            rect = BoardDetector.detectBoard(frame)
            if (rect != null) {
                lockedBoardRect = rect
                squareAnalyzer.resetBaseline(frame, rect, playingWhite)
                withContext(Dispatchers.Main) {
                    arrowView?.updateOverlay(rect, null, playingWhite, outline = true)
                    tvBestMove?.text = "LOCKED"
                }
                if (gameState.whiteToMove == playingWhite) {
                    analyzeCurrentPosition()
                }
            }
            return
        }

        if (!squareAnalyzer.hasBaseline()) {
            if (liteRTClassifier.isAvailable) {
                liteRTClassifier.classifyBoard(frame, rect, playingWhite)?.let { grid ->
                    gameState.setFromGrid(grid, playingWhite)
                }
            }
            squareAnalyzer.resetBaseline(frame, rect, playingWhite)
            if (gameState.whiteToMove == playingWhite) {
                analyzeCurrentPosition()
            }
            return
        }

        val legalMoves = gameState.generateLegalMoves()
        val detected = squareAnalyzer.detectMove(frame, rect, playingWhite, legalMoves)
        if (detected != null) {
            gameState.applyMove(detected)
            if (gameState.whiteToMove == playingWhite) {
                analyzeCurrentPosition()
            } else {
                withContext(Dispatchers.Main) {
                    arrowView?.updateOverlay(rect, null, playingWhite, outline = false)
                    tvBestMove?.text = "WAIT..."
                }
            }
        }
    }

    private suspend fun analyzeCurrentPosition() {
        withContext(Dispatchers.Main) {
            tvBestMove?.text = "THINK..."
        }
        val res = stockfish.findBestMove(gameState, moveTimeMs)
        val rect = lockedBoardRect
        withContext(Dispatchers.Main) {
            if (res != null) {
                val label = if (res.evalText.isNotEmpty()) {
                    "${res.engineTag}:${res.bestMove} ${res.evalText}"
                } else {
                    "${res.engineTag}:${res.bestMove}"
                }
                tvBestMove?.text = label
                arrowView?.updateOverlay(rect, res.bestMove, playingWhite, outline = false)
            } else {
                tvBestMove?.text = "NO MOVE"
                arrowView?.updateOverlay(rect, null, playingWhite, outline = false)
            }
        }
    }

    private fun resetGameAndAnalyze() {
        serviceScope.launch {
            gameState.reset()
            val frame = acquireLatestBitmap()
            val rect = lockedBoardRect
            if (frame != null && rect != null) {
                squareAnalyzer.resetBaseline(frame, rect, playingWhite)
                frame.recycle()
            }
            if (playingWhite) {
                analyzeCurrentPosition()
            } else {
                withContext(Dispatchers.Main) {
                    arrowView?.updateOverlay(rect, null, playingWhite, outline = false)
                    tvBestMove?.text = "WAIT..."
                }
            }
        }
    }

    private fun acquireLatestBitmap(): Bitmap? {
        val image = try {
            imageReader?.acquireLatestImage()
        } catch (_: Exception) {
            null
        } ?: return null

        return try {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * screenWidth
            val padded = Bitmap.createBitmap(
                screenWidth + rowPadding / pixelStride,
                screenHeight,
                Bitmap.Config.ARGB_8888
            )
            padded.copyPixelsFromBuffer(buffer)
            val cropped = Bitmap.createBitmap(padded, 0, 0, screenWidth, screenHeight)
            padded.recycle()
            cropped
        } catch (_: Exception) {
            null
        } finally {
            image.close()
        }
    }

    private fun readDisplayMetrics() {
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(dm)
        screenWidth = dm.widthPixels
        screenHeight = dm.heightPixels
        screenDpi = dm.densityDpi
    }

    private fun saveBoardRect(rect: Rect) {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putInt("left", rect.left)
            .putInt("top", rect.top)
            .putInt("right", rect.right)
            .putInt("bottom", rect.bottom)
            .apply()
    }

    private fun loadSavedBoardRect() {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val l = prefs.getInt("left", -1)
        val t = prefs.getInt("top", -1)
        val r = prefs.getInt("right", -1)
        val b = prefs.getInt("bottom", -1)
        if (l >= 0 && t >= 0 && r > l && b > t) {
            lockedBoardRect = Rect(l, t, r, b)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        captureLoopJob?.cancel()
        serviceScope.cancel()
        stockfish.stop()
        liteRTClassifier.close()
        removeCalibrationView()
        arrowView?.let { try { windowManager.removeView(it) } catch (_: Exception) {} }
        controlPillView?.let { try { windowManager.removeView(it) } catch (_: Exception) {} }
        virtualDisplay?.release()
        imageReader?.close()
        mediaProjection?.stop()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START = "com.chessvision.overlay.START"
        const val ACTION_STOP = "com.chessvision.overlay.STOP"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_PLAYING_WHITE = "playing_white"
        const val EXTRA_MOVE_TIME_MS = "move_time_ms"
        private const val NOTIF_ID = 1042
        private const val PREFS_NAME = "chessvision_prefs"
    }
}
