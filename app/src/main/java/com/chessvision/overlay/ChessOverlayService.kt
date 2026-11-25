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
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.chessvision.overlay.engine.ChessGameState
import com.chessvision.overlay.engine.CloudChessApi
import com.chessvision.overlay.engine.EngineResult
import com.chessvision.overlay.engine.StockfishEngine
import com.chessvision.overlay.ui.ArrowOverlayView
import com.chessvision.overlay.ui.CalibrationOverlayView
import com.chessvision.overlay.vision.BoardSnapshot
import com.chessvision.overlay.vision.BoardUpdateResult
import com.chessvision.overlay.vision.PieceTemplateRecognizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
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
    private var captureThread: HandlerThread? = null

    private var arrowView: ArrowOverlayView? = null
    private var controlPillView: View? = null
    private var calibrationView: CalibrationOverlayView? = null
    private var tvDragHandle: TextView? = null
    private var tvBestMove: TextView? = null
    private var tvSubInfo: TextView? = null
    private var btnFlipSide: Button? = null
    private var btnMinimize: Button? = null
    private var llButtons: LinearLayout? = null
    private var isMinimized = false

    private lateinit var stockfish: StockfishEngine
    private val gameState = ChessGameState()
    private val historyStack = ArrayDeque<String>()
    private val recognizer = PieceTemplateRecognizer()

    @Volatile private var playingWhite = true
    @Volatile private var moveTimeMs = 180L
    @Volatile private var onlineMode = true
    @Volatile private var showExtras = true
    @Volatile private var lockedBoardRect: Rect? = null
    @Volatile private var isBusy = false
    @Volatile private var gotFirstFrame = false
    @Volatile private var latestSnap: BoardSnapshot? = null

    private var lastObservedSnap: BoardSnapshot? = null
    private var lastMotionSnap: BoardSnapshot? = null
    private var sawBoardChange = false
    private var quietTicks = 0

    private var screenWidth = 1080
    private var screenHeight = 2400
    private var screenDpi = 420

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        stockfish = StockfishEngine(this)
        readDisplayMetrics()
        loadSavedBoardRect()
        // Auto-load saved piece theme from previous session for instant mid-game scanning!
        recognizer.loadTemplates(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { stopSelf(); return START_NOT_STICKY }
            ACTION_START -> {
                playingWhite = intent.getBooleanExtra(EXTRA_PLAYING_WHITE, true)
                moveTimeMs = intent.getLongExtra(EXTRA_MOVE_TIME_MS, 180L)
                onlineMode = intent.getBooleanExtra(EXTRA_ONLINE_MODE, true)
                showExtras = intent.getBooleanExtra(EXTRA_SHOW_EXTRAS, true)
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
                    startEngineAndLoop()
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
            ).apply { gravity = Gravity.TOP or Gravity.START; x = 14; y = 136 }

            tvDragHandle = pill.findViewById(R.id.tvDragHandle)
            tvBestMove = pill.findViewById(R.id.tvBestMove)
            tvSubInfo = pill.findViewById(R.id.tvSubInfo)
            btnFlipSide = pill.findViewById(R.id.btnFlipSide)
            btnMinimize = pill.findViewById(R.id.btnMinimize)
            llButtons = pill.findViewById(R.id.llButtons)
            btnFlipSide?.text = if (playingWhite) "W" else "B"

            tvBestMove?.setOnClickListener { serviceScope.launch { forceFullScanAndAnalyze() } }
            pill.findViewById<Button>(R.id.btnScanNow).setOnClickListener { serviceScope.launch { forceFullScanAndAnalyze() } }
            pill.findViewById<Button>(R.id.btnUndo).setOnClickListener { undoLastPosition() }

            btnMinimize?.setOnClickListener {
                isMinimized = !isMinimized
                llButtons?.visibility = if (isMinimized) View.GONE else View.VISIBLE
                tvSubInfo?.visibility = if (isMinimized) View.GONE else View.VISIBLE
                btnMinimize?.text = if (isMinimized) "+" else "-"
            }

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

    private fun startEngineAndLoop() {
        captureLoopJob?.cancel()
        captureLoopJob = serviceScope.launch {
            withContext(Dispatchers.Main) { tvBestMove?.text = "INIT..." }
            stockfish.start(threads = 2, hashMb = 32)
            withContext(Dispatchers.Main) {
                tvBestMove?.text = "AUTO..."
                tvSubInfo?.text = if (recognizer.isTrained) "Saved theme loaded • Auto-live active" else "Open any new chess game to auto-learn"
            }

            var liveAuditCounter = 0
            while (isActive) {
                delay(110L)
                if (calibrationView != null || isBusy) continue
                val snap = latestSnap ?: continue

                if (!recognizer.isTrained) {
                    if (recognizer.looksLikeStartingBoard(snap)) resetGameAndLearn()
                    continue
                }

                val prev = lastMotionSnap
                lastMotionSnap = snap
                val frameStep = if (prev != null) recognizer.maxMotion(prev, snap) else 0f

                val ref = lastObservedSnap
                if (ref == null) { lastObservedSnap = snap; continue }

                val deltaFromRef = recognizer.maxMotion(ref, snap)
                if (deltaFromRef > 8.0f) {
                    sawBoardChange = true
                    if (frameStep > 6.5f) quietTicks = 0 else quietTicks++
                } else if (sawBoardChange) {
                    quietTicks++
                }

                liveAuditCounter++
                val auditTriggered = if (!sawBoardChange && liveAuditCounter >= 4 && frameStep < 5.0f) {
                    liveAuditCounter = 0
                    recognizer.hasBoardChangedVisually(snap, gameState.board)
                } else false

                if ((sawBoardChange && quietTicks >= 2) || auditTriggered) {
                    sawBoardChange = false
                    quietTicks = 0
                    liveAuditCounter = 0
                    recognizeCleanBoardAndAnalyze(forceDirect = false)
                }
            }
        }
    }

    private suspend fun captureCleanSnapshot(): BoardSnapshot? {
        val currentSnap = latestSnap
        if (arrowView?.hasVisibleArrow != true) return currentSnap
        val beforeSnap = currentSnap
        withContext(Dispatchers.Main) { arrowView?.setHiddenForCapture(true) }
        delay(90L)
        return latestSnap ?: beforeSnap
    }

    private fun pushHistory() {
        historyStack.addLast(gameState.toFen())
        if (historyStack.size > 40) historyStack.removeFirst()
    }

    private fun undoLastPosition() {
        serviceScope.launch {
            if (isBusy || historyStack.isEmpty()) return@launch
            isBusy = true
            try {
                val prevFen = historyStack.removeLast()
                gameState.loadFromFen(prevFen)
                analyzeCurrentPosition(latestSnap)
            } finally { isBusy = false }
        }
    }

    private suspend fun recognizeCleanBoardAndAnalyze(forceDirect: Boolean) {
        if (isBusy) return
        isBusy = true
        try {
            val clean = captureCleanSnapshot()
            if (clean == null) {
                withContext(Dispatchers.Main) { arrowView?.setHiddenForCapture(false) }
                return
            }

            if (forceDirect && recognizer.isTrained) {
                pushHistory()
                val directBoard = recognizer.recognizeFullBoard(clean)
                gameState.setFromRecognizedBoard(directBoard, playingWhite)
                analyzeCurrentPosition(clean)
            } else {
                when (val update = recognizer.resolveBoardUpdate(clean, gameState, playingWhite)) {
                    is BoardUpdateResult.Moves -> {
                        pushHistory()
                        for (m in update.moves) gameState.applyMove(m)
                        if (gameState.whiteToMove == playingWhite) {
                            analyzeCurrentPosition(clean)
                        } else {
                            withContext(Dispatchers.Main) {
                                arrowView?.updateOverlay(lockedBoardRect, null, playingWhite, extras = showExtras)
                                tvBestMove?.setTextColor(Color.parseColor("#94A3B8"))
                                tvBestMove?.text = "WAIT..."
                                tvSubInfo?.text = "Opponent turn..."
                            }
                        }
                    }
                    is BoardUpdateResult.FullResync -> {
                        pushHistory()
                        gameState.setFromRecognizedBoard(update.board, playingWhite)
                        analyzeCurrentPosition(clean)
                    }
                    is BoardUpdateResult.NoChange -> {
                        withContext(Dispatchers.Main) { arrowView?.setHiddenForCapture(false) }
                    }
                }
            }
            delay(95L)
            lastObservedSnap = latestSnap ?: clean
            lastMotionSnap = lastObservedSnap
        } finally { isBusy = false }
    }

    private suspend fun forceFullScanAndAnalyze() {
        if (!recognizer.isTrained) { resetGameAndLearn(); return }
        recognizeCleanBoardAndAnalyze(forceDirect = true)
    }

    private suspend fun queryEngines(stateCopy: ChessGameState): EngineResult? {
        return coroutineScope {
            val localDeferred = async { stockfish.findBestMove(stateCopy, moveTimeMs) }
            val cloudDeferred = if (onlineMode) async { CloudChessApi.queryBestAnalysis(stateCopy) } else null
            val cloudRes = cloudDeferred?.await()
            val localRes = localDeferred.await()

            when {
                cloudRes != null && (cloudRes.engineTag == "TB" || cloudRes.engineTag == "CLD") -> cloudRes
                localRes != null && cloudRes != null && cloudRes.engineTag == "BK" -> {
                    localRes.copy(detailText = "${cloudRes.detailText} • ${localRes.detailText}")
                }
                else -> localRes ?: cloudRes
            }
        }
    }

    private suspend fun analyzeCurrentPosition(cleanSnap: BoardSnapshot?) {
        withContext(Dispatchers.Main) {
            tvBestMove?.setTextColor(Color.parseColor("#FBBF24"))
            tvBestMove?.text = "THINK..."
        }
        var result = queryEngines(gameState.copy())

        if (result != null && cleanSnap != null && recognizer.isTrained && result.bestMove.length >= 4) {
            val fc = result.bestMove[0] - 'a'
            val fr = '8' - result.bestMove[1]
            val fromSq = fr * 8 + fc
            if (fromSq in 0..63 && !recognizer.isSquareOwnedBy(cleanSnap, fromSq, playingWhite)) {
                val directBoard = recognizer.recognizeFullBoard(cleanSnap)
                gameState.setFromRecognizedBoard(directBoard, playingWhite)
                result = queryEngines(gameState.copy())
            }
        }

        val rect = lockedBoardRect
        val readableMove = result?.let { gameState.formatUciReadable(it.bestMove) } ?: ""
        withContext(Dispatchers.Main) {
            if (result != null) {
                // Color-code winning mate (gold), danger (red), normal advantage (emerald)
                val myCp = if (playingWhite) result.cpWhite else -result.cpWhite
                val moveColor = when {
                    result.evalText.startsWith("M") || result.evalText.startsWith("WIN") -> "#FBBF24"
                    result.evalText.startsWith("-M") || myCp <= -280 -> "#F87171"
                    else -> "#10B981"
                }
                tvBestMove?.setTextColor(Color.parseColor(moveColor))
                tvBestMove?.text = if (result.evalText.isNotEmpty()) {
                    "${result.engineTag}:$readableMove ${result.evalText}"
                } else {
                    "${result.engineTag}:$readableMove"
                }
                tvSubInfo?.text = result.detailText.ifEmpty { "Green=#1 • Blue=#2 • Red=Opp" }
                arrowView?.updateOverlay(rect, result.bestMove, playingWhite, result.altMove, result.oppReply, result.cpWhite, showExtras)
            } else {
                tvBestMove?.setTextColor(Color.parseColor("#94A3B8"))
                tvBestMove?.text = "NO MOVE"
                tvSubInfo?.text = "Tap Scan to re-read board"
                arrowView?.updateOverlay(rect, null, playingWhite, extras = showExtras)
            }
        }
    }

    private fun resetGameAndLearn() {
        serviceScope.launch {
            isBusy = true
            try {
                gameState.reset()
                historyStack.clear()
                sawBoardChange = false
                quietTicks = 0
                withContext(Dispatchers.Main) {
                    arrowView?.updateOverlay(lockedBoardRect, null, playingWhite, extras = showExtras)
                    tvBestMove?.setTextColor(Color.parseColor("#38BDF8"))
                    tvBestMove?.text = "LEARN..."
                    tvSubInfo?.text = "Learning & saving piece theme..."
                }
                delay(110L)
                val clean = latestSnap
                if (clean != null) recognizer.learnFromStartingPosition(clean, applicationContext)
                if (playingWhite) {
                    analyzeCurrentPosition(clean)
                } else {
                    withContext(Dispatchers.Main) {
                        tvBestMove?.setTextColor(Color.parseColor("#94A3B8"))
                        tvBestMove?.text = "WAIT..."
                        tvSubInfo?.text = "Theme saved! Waiting for White..."
                    }
                }
                delay(95L)
                lastObservedSnap = latestSnap ?: clean
                lastMotionSnap = lastObservedSnap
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
        captureLoopJob?.cancel(); serviceScope.cancel()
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
        const val EXTRA_ONLINE_MODE = "online_mode"
        const val EXTRA_SHOW_EXTRAS = "show_extras"
        private const val NOTIF_ID = 1042
        private const val PREFS_NAME = "chessvision_prefs"
    }
}
