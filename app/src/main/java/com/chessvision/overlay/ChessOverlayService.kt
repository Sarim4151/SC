package com.chessvision.overlay

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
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
import com.chessvision.overlay.vision.BoardSnapshot
import com.chessvision.overlay.vision.BoardUpdateResult
import com.chessvision.overlay.vision.PieceTemplateRecognizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Clean v5.0 Service:
 * - NO background auto-scan (never misreads drags, gray dots, or Game Over popups!)
 * - 1-tap Scan reads the spotless board, updates state, verifies piece ownership, and draws ONE green Stockfish arrow.
 * - Rock-solid 1-thread 16MB Stockfish (SF:) always.
 */
class ChessOverlayService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private lateinit var windowManager: WindowManager
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null

    private var arrowView: ArrowOverlayView? = null
    private var controlPillView: View? = null
    private var calibrationView: CalibrationOverlayView? = null
    private var tvDragHandle: TextView? = null
    private var tvBestMove: TextView? = null
    private var btnFlipSide: Button? = null

    private lateinit var stockfish: StockfishEngine
    private val gameState = ChessGameState()
    private val recognizer = PieceTemplateRecognizer()

    @Volatile private var playingWhite = true
    @Volatile private var moveTimeMs = 200L
    @Volatile private var lockedBoardRect: Rect? = null
    @Volatile private var isBusy = false
    @Volatile private var gotFirstFrame = false
    @Volatile private var latestSnap: BoardSnapshot? = null

    private var screenWidth = 1080
    private var screenHeight = 2400
    private var screenDpi = 420

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        stockfish = StockfishEngine(this)
        readDisplayMetrics()
        loadSavedBoardRect()
        recognizer.loadTemplates(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { stopSelf(); return START_NOT_STICKY }
            ACTION_START -> {
                playingWhite = intent.getBooleanExtra(EXTRA_PLAYING_WHITE, true)
                moveTimeMs = intent.getLongExtra(EXTRA_MOVE_TIME_MS, 200L)
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val resultData = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }
                startForegroundWithNotification()
                setupOverlayViews()
                if (resultCode == Activity.RESULT_OK && resultData != null) {
                    startMediaProjection(resultCode, resultData)
                    initStockfish()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun startForegroundWithNotification() {
        val channelId = "chessvision_overlay_channel"
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(channelId, getString(R.string.notif_channel_name), NotificationManager.IMPORTANCE_LOW))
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
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        } else {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        }
        return WindowManager.LayoutParams(screenWidth, screenHeight, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, flags, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START; x = 0; y = 0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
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
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
            ).apply { gravity = Gravity.TOP or Gravity.START; x = 16; y = 140 }

            tvDragHandle = pill.findViewById(R.id.tvDragHandle)
            tvBestMove = pill.findViewById(R.id.tvBestMove)
            btnFlipSide = pill.findViewById(R.id.btnFlipSide)
            btnFlipSide?.text = if (playingWhite) "W" else "B"

            tvBestMove?.setOnClickListener { manualScanAndAnalyze() }
            pill.findViewById<Button>(R.id.btnScanNow).setOnClickListener { manualScanAndAnalyze() }

            var ix = 0; var iy = 0; var tx = 0f; var ty = 0f
            tvDragHandle?.setOnTouchListener { _, event ->
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> { ix = pillParams.x; iy = pillParams.y; tx = event.rawX; ty = event.rawY; true }
                    MotionEvent.ACTION_MOVE -> { pillParams.x = ix + (event.rawX - tx).toInt(); pillParams.y = iy + (event.rawY - ty).toInt(); windowManager.updateViewLayout(pill, pillParams); true }
                    else -> false
                }
            }
            pill.findViewById<Button>(R.id.btnLockBoard).setOnClickListener { openCalibrationFrame() }
            btnFlipSide?.setOnClickListener { playingWhite = !playingWhite; btnFlipSide?.text = if (playingWhite) "W" else "B"; resetGameAndLearn() }
            pill.findViewById<Button>(R.id.btnResetGame).setOnClickListener { resetGameAndLearn() }
            pill.findViewById<Button>(R.id.btnCloseOverlay).setOnClickListener { stopSelf() }
            windowManager.addView(pill, pillParams)
            controlPillView = pill
        }
    }

    private fun openCalibrationFrame() {
        if (calibrationView != null) return
        val defaultSize = (screenWidth * 0.94f).toInt()
        val initial = lockedBoardRect ?: Rect((screenWidth - defaultSize) / 2, (screenHeight - defaultSize) / 2, (screenWidth + defaultSize) / 2, (screenHeight + defaultSize) / 2)
        val calView = CalibrationOverlayView(this, initial) { confirmedRect ->
            lockedBoardRect = confirmedRect; saveBoardRect(confirmedRect); removeCalibrationView(); resetGameAndLearn()
        }
        windowManager.addView(calView, fullScreenOverlayParams(touchable = true))
        calibrationView = calView
    }

    private fun removeCalibrationView() {
        calibrationView?.let { try { windowManager.removeView(it) } catch (_: Exception) {} }
        calibrationView = null
    }

    private fun startMediaProjection(resultCode: Int, data: Intent) {
        virtualDisplay?.release(); imageReader?.close(); mediaProjection?.stop(); captureThread?.quitSafely()

        val ht = HandlerThread("ChessVisionCaptureThread").apply { start() }
        val bgHandler = Handler(ht.looper)
        captureThread = ht

        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val proj = mpm.getMediaProjection(resultCode, data) ?: return
        proj.registerCallback(object : MediaProjection.Callback() { override fun onStop() { stopSelf() } }, Handler(Looper.getMainLooper()))
        mediaProjection = proj

        val reader = ImageReader.newInstance(screenWidth, screenHeight, PixelFormat.RGBA_8888, 3)
        reader.setOnImageAvailableListener({ r ->
            val img = try { r.acquireLatestImage() } catch (_: Exception) { null } ?: return@setOnImageAvailableListener
            try {
                val rect = lockedBoardRect
                if (rect != null) {
                    val snap = recognizer.extractSnapshot(img, rect, playingWhite)
                    if (snap != null) {
                        latestSnap = snap
                        if (!gotFirstFrame) {
                            gotFirstFrame = true
                            Handler(Looper.getMainLooper()).post { tvDragHandle?.setTextColor(Color.parseColor("#10B981")) }
                        }
                    }
                }
            } finally { img.close() }
        }, bgHandler)
        imageReader = reader

        virtualDisplay = proj.createVirtualDisplay(
            "ChessVisionCapture", screenWidth, screenHeight, screenDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.surface, null, bgHandler
        )
    }

    private fun initStockfish() {
        serviceScope.launch {
            withContext(Dispatchers.Main) { tvBestMove?.text = "INIT..." }
            stockfish.start(threads = 1, hashMb = 16)
            withContext(Dispatchers.Main) {
                tvBestMove?.text = if (recognizer.isTrained) "TAP SCAN" else "TAP NEW"
            }
        }
    }

    private suspend fun captureCleanSnapshot(): BoardSnapshot? {
        val before = latestSnap
        if (arrowView?.hasVisibleArrow == true) {
            withContext(Dispatchers.Main) { arrowView?.setHiddenForCapture(true) }
            delay(95L)
        }
        return latestSnap ?: before
    }

    private fun manualScanAndAnalyze() {
        if (isBusy) return
        serviceScope.launch {
            isBusy = true
            try {
                if (lockedBoardRect == null) {
                    withContext(Dispatchers.Main) { tvBestMove?.text = "TAP LOCK" }
                    return@launch
                }
                if (!recognizer.isTrained) {
                    withContext(Dispatchers.Main) { tvBestMove?.text = "TAP NEW" }
                    return@launch
                }

                val clean = captureCleanSnapshot()
                if (clean == null) {
                    withContext(Dispatchers.Main) {
                        arrowView?.setHiddenForCapture(false)
                        tvBestMove?.text = "NO FRAME"
                    }
                    return@launch
                }

                when (val update = recognizer.resolveManualScan(clean, gameState, playingWhite)) {
                    is BoardUpdateResult.Moves -> {
                        for (m in update.moves) gameState.applyMove(m)
                    }
                    is BoardUpdateResult.FullResync -> {
                        gameState.setFromRecognizedBoard(update.board, playingWhite)
                    }
                    is BoardUpdateResult.NoChange -> { }
                }

                analyzeCurrentPosition(clean)
            } finally {
                isBusy = false
            }
        }
    }

    private suspend fun analyzeCurrentPosition(cleanSnap: BoardSnapshot?) {
        withContext(Dispatchers.Main) { tvBestMove?.text = "THINK..." }
        var res = stockfish.findBestMove(gameState, moveTimeMs)

        // Visual sanity guard: verify recommended source square actually holds OUR OWN piece!
        if (res != null && cleanSnap != null && recognizer.isTrained && res.bestMove.length >= 4) {
            val fc = res.bestMove[0] - 'a'
            val fr = '8' - res.bestMove[1]
            val fromSq = fr * 8 + fc
            if (fromSq in 0..63 && !recognizer.isSquareOwnedBy(cleanSnap, fromSq, playingWhite)) {
                val directBoard = recognizer.recognizeFullBoard(cleanSnap)
                gameState.setFromRecognizedBoard(directBoard, playingWhite)
                res = stockfish.findBestMove(gameState, moveTimeMs)
            }
        }

        val rect = lockedBoardRect
        val readable = res?.let { gameState.formatUciReadable(it.bestMove) } ?: ""
        withContext(Dispatchers.Main) {
            if (res != null) {
                tvBestMove?.text = if (res.evalText.isNotEmpty()) "${res.engineTag}:$readable ${res.evalText}" else "${res.engineTag}:$readable"
                arrowView?.updateOverlay(rect, res.bestMove, playingWhite)
            } else {
                tvBestMove?.text = "NO MOVE"
                arrowView?.updateOverlay(rect, null, playingWhite)
            }
        }
    }

    private fun resetGameAndLearn() {
        if (isBusy) return
        serviceScope.launch {
            isBusy = true
            try {
                gameState.reset()
                withContext(Dispatchers.Main) {
                    arrowView?.updateOverlay(lockedBoardRect, null, playingWhite)
                    tvBestMove?.text = "LEARN..."
                }
                delay(110L)
                val clean = latestSnap
                if (clean != null) {
                    recognizer.learnFromStartingPosition(clean, applicationContext)
                }
                if (playingWhite) {
                    analyzeCurrentPosition(clean)
                } else {
                    withContext(Dispatchers.Main) { tvBestMove?.text = "READY (B)" }
                }
            } finally { isBusy = false }
        }
    }

    private fun readDisplayMetrics() {
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(dm)
        screenWidth = dm.widthPixels; screenHeight = dm.heightPixels; screenDpi = dm.densityDpi
    }

    private fun saveBoardRect(rect: Rect) {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putInt("left", rect.left).putInt("top", rect.top).putInt("right", rect.right).putInt("bottom", rect.bottom).apply()
    }

    private fun loadSavedBoardRect() {
        val p = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val l = p.getInt("left", -1); val t = p.getInt("top", -1); val r = p.getInt("right", -1); val b = p.getInt("bottom", -1)
        if (l >= 0 && t >= 0 && r > l && b > t) lockedBoardRect = Rect(l, t, r, b)
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
        stockfish.stop(); removeCalibrationView()
        arrowView?.let { try { windowManager.removeView(it) } catch (_: Exception) {} }
        controlPillView?.let { try { windowManager.removeView(it) } catch (_: Exception) {} }
        virtualDisplay?.release(); imageReader?.close(); mediaProjection?.stop()
        captureThread?.quitSafely()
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
