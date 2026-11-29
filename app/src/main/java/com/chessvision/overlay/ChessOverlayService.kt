package com.chessvision.overlay

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.ColorStateList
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
import com.chessvision.overlay.ui.MiniBoardView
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

class ChessOverlayService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private lateinit var windowManager: WindowManager
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null

    private var arrowView: ArrowOverlayView? = null
    private var controlPillView: View? = null
    private var miniBoardContainer: View? = null
    private var miniBoardView: MiniBoardView? = null
    private var calibrationView: CalibrationOverlayView? = null
    private var tvDragHandle: TextView? = null
    private var tvBestMove: TextView? = null
    private var btnFlipSide: Button? = null
    private var btnMiniFlipSide: Button? = null

    private lateinit var stockfish: StockfishEngine
    private val gameState = ChessGameState()
    private val historyStack = ArrayDeque<String>()
    private val recognizer = PieceTemplateRecognizer()

    @Volatile private var playingWhite = true
    @Volatile private var moveTimeMs = 350L
    @Volatile private var lockedBoardRect: Rect? = null
    @Volatile private var isBusy = false
    @Volatile private var gotFirstFrame = false
    @Volatile private var frameCounter = 0L
    @Volatile private var lastExtractMs = 0L
    @Volatile private var captureFreshNow = false
    private var pillCollapsed = false
    @Volatile private var latestSnap: BoardSnapshot? = null
    @Volatile private var lastBestUci: String? = null
    @Volatile private var manualOnlyMode = false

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
            ACTION_START_MANUAL -> {
                manualOnlyMode = true
                playingWhite = intent.getBooleanExtra(EXTRA_PLAYING_WHITE, true)
                moveTimeMs = intent.getLongExtra(EXTRA_MOVE_TIME_MS, 350L)
                startForegroundWithNotification(isMediaProjection = false)
                setupOverlayViews()
                showMiniBoard()
                initStockfish(autoAnalyzeIfWhite = true)
            }
            ACTION_START -> {
                manualOnlyMode = false
                playingWhite = intent.getBooleanExtra(EXTRA_PLAYING_WHITE, true)
                moveTimeMs = intent.getLongExtra(EXTRA_MOVE_TIME_MS, 350L)
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val resultData = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }
                startForegroundWithNotification(isMediaProjection = true)
                setupOverlayViews()
                if (resultCode == Activity.RESULT_OK && resultData != null) {
                    startMediaProjection(resultCode, resultData)
                    initStockfish(autoAnalyzeIfWhite = false)
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun startForegroundWithNotification(isMediaProjection: Boolean) {
        val channelId = "chessvision_overlay_channel"
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(channelId, getString(R.string.notif_channel_name), NotificationManager.IMPORTANCE_LOW))
        val notification: Notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(getString(R.string.notif_body))
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val fgsType = if (isMediaProjection) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            startForeground(NOTIF_ID, notification, fgsType)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && isMediaProjection) {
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
            btnFlipSide = pill.findViewById(R.id.btnFlipSide)
            updateSideButtons()

            if (manualOnlyMode) {
                tvDragHandle?.setTextColor(Color.parseColor("#38BDF8"))
            }

            pill.findViewById<Button>(R.id.btnBoardToggle).setOnClickListener { toggleMiniBoard() }
            pill.findViewById<Button>(R.id.btnScanNow).setOnClickListener {
                if (manualOnlyMode) showMiniBoard() else manualScanAndAnalyze()
            }
            tvBestMove?.setOnClickListener {
                if (manualOnlyMode) toggleMiniBoard() else manualScanAndAnalyze()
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
            btnFlipSide?.setOnClickListener { flipPlayerColor() }
            pill.findViewById<Button>(R.id.btnResetGame).setOnClickListener { resetGameAndLearn() }
            pill.findViewById<Button>(R.id.btnCloseOverlay).setOnClickListener { stopSelf() }
            val pillActions = pill.findViewById<View>(R.id.pillActions)
            val btnCollapse = pill.findViewById<Button>(R.id.btnCollapsePill)
            btnCollapse.setOnClickListener {
                pillCollapsed = !pillCollapsed
                pillActions.visibility = if (pillCollapsed) View.GONE else View.VISIBLE
                btnCollapse.text = if (pillCollapsed) "+" else "−"
            }
            windowManager.addView(pill, pillParams)
            controlPillView = pill
        }
    }

    private fun toggleMiniBoard() {
        if (miniBoardContainer != null) hideMiniBoard() else showMiniBoard()
    }

    private fun showMiniBoard() {
        if (miniBoardContainer != null) {
            miniBoardView?.updateBoard(gameState, playingWhite, lastBestUci)
            return
        }
        val container = LayoutInflater.from(this).inflate(R.layout.overlay_miniboard, null)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24
            y = 240
        }

        val dragLabel = container.findViewById<TextView>(R.id.tvMiniDrag)
        var ix = 0; var iy = 0; var tx = 0f; var ty = 0f
        dragLabel.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> { ix = params.x; iy = params.y; tx = event.rawX; ty = event.rawY; true }
                MotionEvent.ACTION_MOVE -> { params.x = ix + (event.rawX - tx).toInt(); params.y = iy + (event.rawY - ty).toInt(); windowManager.updateViewLayout(container, params); true }
                else -> false
            }
        }

        val mbView = container.findViewById<MiniBoardView>(R.id.miniBoardView)
        mbView.onMovePlayed = { move ->
            serviceScope.launch {
                pushHistory()
                gameState.applyMove(move)
                lastBestUci = null
                withContext(Dispatchers.Main) { mbView.updateBoard(gameState, playingWhite, null) }
                if (gameState.whiteToMove == playingWhite) {
                    analyzeCurrentPosition(null)
                } else {
                    withContext(Dispatchers.Main) {
                        arrowView?.updateOverlay(lockedBoardRect, null, playingWhite)
                        tvBestMove?.text = "OPP TURN"
                    }
                }
            }
        }
        mbView.updateBoard(gameState, playingWhite, lastBestUci)

        container.findViewById<Button>(R.id.btnPlayBest).setOnClickListener {
            val uci = lastBestUci ?: return@setOnClickListener
            serviceScope.launch {
                pushHistory()
                if (gameState.applyUciMove(uci)) {
                    lastBestUci = null
                    withContext(Dispatchers.Main) {
                        mbView.updateBoard(gameState, playingWhite, null)
                        arrowView?.updateOverlay(lockedBoardRect, null, playingWhite)
                        tvBestMove?.text = "OPP TURN"
                    }
                }
            }
        }

        container.findViewById<Button>(R.id.btnMiniUndo).setOnClickListener {
            serviceScope.launch {
                if (historyStack.isEmpty()) return@launch
                gameState.loadFromFen(historyStack.removeLast())
                lastBestUci = null
                withContext(Dispatchers.Main) { mbView.updateBoard(gameState, playingWhite, null) }
                if (gameState.whiteToMove == playingWhite) {
                    analyzeCurrentPosition(null)
                } else {
                    withContext(Dispatchers.Main) {
                        arrowView?.updateOverlay(lockedBoardRect, null, playingWhite)
                        tvBestMove?.text = "OPP TURN"
                    }
                }
            }
        }

        btnMiniFlipSide = container.findViewById(R.id.btnMiniFlipSide)
        btnMiniFlipSide?.setOnClickListener { flipPlayerColor() }
        updateSideButtons()
        container.findViewById<Button>(R.id.btnMiniHide).setOnClickListener { hideMiniBoard() }

        windowManager.addView(container, params)
        miniBoardContainer = container
        miniBoardView = mbView
    }

    private fun hideMiniBoard() {
        miniBoardContainer?.let { try { windowManager.removeView(it) } catch (_: Exception) {} }
        miniBoardContainer = null
        miniBoardView = null
        btnMiniFlipSide = null
    }

    private fun updateSideButtons() {
        val label = if (playingWhite) "♔ W" else "♚ B"
        val bg = if (playingWhite) Color.parseColor("#F8FAFC") else Color.parseColor("#1E293B")
        val fg = if (playingWhite) Color.parseColor("#0F172A") else Color.parseColor("#F8FAFC")
        for (btn in listOf(btnFlipSide, btnMiniFlipSide)) {
            btn?.text = label
            btn?.backgroundTintList = ColorStateList.valueOf(bg)
            btn?.setTextColor(fg)
        }
    }

    private fun flipPlayerColor() {
        if (isBusy) return
        playingWhite = !playingWhite
        lastBestUci = null
        updateSideButtons()
        if (manualOnlyMode) {
            serviceScope.launch {
                withContext(Dispatchers.Main) {
                    arrowView?.updateOverlay(lockedBoardRect, null, playingWhite)
                    miniBoardView?.updateBoard(gameState, playingWhite, null)
                }
                if (gameState.whiteToMove == playingWhite) {
                    analyzeCurrentPosition(null)
                } else {
                    withContext(Dispatchers.Main) { tvBestMove?.text = "OPP TURN" }
                }
            }
            return
        }
        serviceScope.launch {
            isBusy = true
            try {
                withContext(Dispatchers.Main) {
                    arrowView?.updateOverlay(lockedBoardRect, null, playingWhite)
                    miniBoardView?.updateBoard(gameState, playingWhite, null)
                    tvBestMove?.text = if (playingWhite) "WHITE..." else "BLACK..."
                }
                // Wait for a fresh frame captured with the new playingWhite orientation
                captureFreshNow = true
                val countBefore = frameCounter
                var waited = 0L
                while (frameCounter == countBefore && waited < 300L) {
                    delay(25L); waited += 25L
                }
                val snap = latestSnap
                if (snap != null && recognizer.looksLikeStartingPosition(snap)) {
                    gameState.reset()
                    historyStack.clear()
                    recognizer.learnFromStartingPosition(snap, applicationContext)
                    if (playingWhite) analyzeCurrentPosition(snap)
                    else withContext(Dispatchers.Main) { tvBestMove?.text = "OPP TURN" }
                } else if (snap != null && recognizer.isTrained) {
                    val directBoard = recognizer.recognizeFullBoard(snap, playingWhite)
                    val testState = ChessGameState()
                    testState.setFromRecognizedBoard(directBoard, playingWhite)
                    if (testState.isLegalForStockfish()) {
                        gameState.setFromRecognizedBoard(directBoard, playingWhite)
                        analyzeCurrentPosition(snap)
                    } else {
                        withContext(Dispatchers.Main) { tvBestMove?.text = "TAP SCAN" }
                    }
                } else {
                    withContext(Dispatchers.Main) { tvBestMove?.text = if (playingWhite) "YOU: W" else "YOU: B" }
                }
            } finally { isBusy = false }
        }
    }

    private fun pushHistory() {
        historyStack.addLast(gameState.toFen())
        if (historyStack.size > 60) historyStack.removeFirst()
    }

    private fun openCalibrationFrame() {
        if (calibrationView != null) return
        val defaultSize = (screenWidth * 0.94f).toInt()
        val initial = lockedBoardRect ?: Rect((screenWidth - defaultSize) / 2, (screenHeight - defaultSize) / 2, (screenWidth + defaultSize) / 2, (screenHeight + defaultSize) / 2)
        val calView = CalibrationOverlayView(this, initial) { confirmedRect ->
            lockedBoardRect = confirmedRect; saveBoardRect(confirmedRect); removeCalibrationView()
            serviceScope.launch {
                delay(140L)
                val snap = latestSnap
                if (snap != null && recognizer.looksLikeStartingPosition(snap)) {
                    resetGameAndLearn()
                } else {
                    withContext(Dispatchers.Main) {
                        tvBestMove?.text = if (recognizer.isTrained) "LOCKED" else "TAP NEW"
                    }
                }
            }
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
                val now = System.currentTimeMillis()
                if (rect != null && (captureFreshNow || now - lastExtractMs >= 250L)) {
                    lastExtractMs = now
                    captureFreshNow = false
                    val snap = recognizer.extractSnapshot(img, rect, playingWhite)
                    if (snap != null) {
                        latestSnap = snap
                        frameCounter++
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

    private fun initStockfish(autoAnalyzeIfWhite: Boolean) {
        serviceScope.launch {
            withContext(Dispatchers.Main) { tvBestMove?.text = "INIT..." }
            stockfish.start(threads = 1, hashMb = 16)
            if (autoAnalyzeIfWhite && playingWhite) {
                analyzeCurrentPosition(null)
            } else {
                withContext(Dispatchers.Main) {
                    tvBestMove?.text = if (manualOnlyMode) "OPP TURN" else if (recognizer.isTrained) "TAP SCAN" else "TAP NEW"
                }
            }
        }
    }

    private suspend fun captureCleanSnapshot(): BoardSnapshot? {
        val before = latestSnap
        val countBefore = frameCounter
        captureFreshNow = true
        if (arrowView?.hasVisibleArrow == true) {
            withContext(Dispatchers.Main) { arrowView?.setHiddenForCapture(true) }
            var waited = 0L
            while (frameCounter == countBefore && waited < 350L) {
                delay(25L); waited += 25L
            }
            delay(40L)
        } else {
            var waited = 0L
            while (frameCounter == countBefore && waited < 140L) {
                delay(20L); waited += 20L
            }
        }
        return latestSnap ?: before
    }

    private fun manualScanAndAnalyze() {
        if (isBusy) return
        serviceScope.launch {
            isBusy = true
            try {
                if (lockedBoardRect == null) { withContext(Dispatchers.Main) { tvBestMove?.text = "TAP LOCK" }; return@launch }
                if (!recognizer.isTrained) { withContext(Dispatchers.Main) { tvBestMove?.text = "TAP NEW" }; return@launch }
                val clean = captureCleanSnapshot()
                if (clean == null) {
                    withContext(Dispatchers.Main) { arrowView?.setHiddenForCapture(false); tvBestMove?.text = "NO FRAME" }
                    return@launch
                }
                pushHistory()
                when (val update = recognizer.resolveManualScan(clean, gameState, playingWhite)) {
                    is BoardUpdateResult.Moves -> { for (m in update.moves) gameState.applyMove(m) }
                    is BoardUpdateResult.FullResync -> gameState.setFromRecognizedBoard(update.board, playingWhite)
                    is BoardUpdateResult.SyncOpponentTurn -> {
                        gameState.applyMove(update.move)
                        lastBestUci = null
                        withContext(Dispatchers.Main) {
                            arrowView?.updateOverlay(lockedBoardRect, null, playingWhite)
                            miniBoardView?.updateBoard(gameState, playingWhite, null)
                            tvBestMove?.text = "OPP TURN"
                        }
                        return@launch
                    }
                    is BoardUpdateResult.OpponentTurn -> {
                        lastBestUci = null
                        withContext(Dispatchers.Main) {
                            arrowView?.updateOverlay(lockedBoardRect, null, playingWhite)
                            miniBoardView?.updateBoard(gameState, playingWhite, null)
                            tvBestMove?.text = "OPP TURN"
                        }
                        return@launch
                    }
                    is BoardUpdateResult.NoChange -> {}
                }
                analyzeCurrentPosition(clean)
            } finally { isBusy = false }
        }
    }

    private suspend fun analyzeCurrentPosition(cleanSnap: BoardSnapshot?) {
        if (gameState.whiteToMove != playingWhite) {
            lastBestUci = null
            withContext(Dispatchers.Main) {
                arrowView?.updateOverlay(lockedBoardRect, null, playingWhite)
                miniBoardView?.updateBoard(gameState, playingWhite, null)
                tvBestMove?.text = "OPP TURN"
            }
            return
        }
        withContext(Dispatchers.Main) { tvBestMove?.text = "THINK..." }
        var res = stockfish.findBestMove(gameState, moveTimeMs)

        if (res != null && cleanSnap != null && recognizer.isTrained && res.bestMove.length >= 4) {
            val fc = res.bestMove[0] - 'a'; val fr = '8' - res.bestMove[1]; val fromSq = fr * 8 + fc
            if (fromSq in 0..63 && !recognizer.isSquareOwnedBy(cleanSnap, fromSq, playingWhite)) {
                val directBoard = recognizer.recognizeFullBoard(cleanSnap, playingWhite)
                val test = ChessGameState()
                test.setFromRecognizedBoard(directBoard, playingWhite)
                if (test.isLegalForStockfish()) {
                    gameState.setFromRecognizedBoard(directBoard, playingWhite)
                    res = stockfish.findBestMove(gameState, moveTimeMs)
                } else {
                    res = null
                }
            }
            // Final verification: never draw an arrow starting from an empty or opponent square
            val finalMove = res?.bestMove
            if (finalMove != null && finalMove.length >= 4) {
                val fc2 = finalMove[0] - 'a'; val fr2 = '8' - finalMove[1]; val fromSq2 = fr2 * 8 + fc2
                val boardPiece = if (fromSq2 in 0..63) gameState.board[fromSq2] else '.'
                val pieceMatchesSide = boardPiece != '.' && ((boardPiece in 'A'..'Z') == playingWhite)
                if (fromSq2 !in 0..63 || !pieceMatchesSide || !recognizer.isSquareOwnedBy(cleanSnap, fromSq2, playingWhite)) {
                    res = null
                }
            }
        }
        // Even in manual mode, guarantee the suggested move belongs to playingWhite
        val checkMove = res?.bestMove
        if (checkMove != null && checkMove.length >= 4) {
            val fc3 = checkMove[0] - 'a'; val fr3 = '8' - checkMove[1]; val fromSq3 = fr3 * 8 + fc3
            val p3 = if (fromSq3 in 0..63) gameState.board[fromSq3] else '.'
            if (p3 == '.' || ((p3 in 'A'..'Z') != playingWhite)) {
                res = null
            }
        }

        lastBestUci = res?.bestMove
        val rect = lockedBoardRect
        val readable = res?.let { gameState.formatUciReadable(it.bestMove) } ?: ""
        withContext(Dispatchers.Main) {
            if (res != null) {
                tvBestMove?.text = if (res.evalText.isNotEmpty()) "${res.engineTag}:$readable ${res.evalText}" else "${res.engineTag}:$readable"
                arrowView?.updateOverlay(rect, res.bestMove, playingWhite)
                miniBoardView?.updateBoard(gameState, playingWhite, res.bestMove)
            } else {
                tvBestMove?.text = if (cleanSnap != null) "RESCAN" else "NO MOVE"
                arrowView?.updateOverlay(rect, null, playingWhite)
                miniBoardView?.updateBoard(gameState, playingWhite, null)
            }
        }
    }

    private fun resetGameAndLearn() {
        if (isBusy) return
        serviceScope.launch {
            isBusy = true
            try {
                gameState.reset()
                historyStack.clear()
                lastBestUci = null
                withContext(Dispatchers.Main) {
                    arrowView?.updateOverlay(lockedBoardRect, null, playingWhite)
                    miniBoardView?.updateBoard(gameState, playingWhite, null)
                    tvBestMove?.text = if (manualOnlyMode) "RESET..." else "LEARN..."
                }
                var learned = true
                if (!manualOnlyMode) {
                    delay(140L)
                    val initialSnap = latestSnap
                    if (initialSnap != null) {
                        val detectedWhite = recognizer.detectBottomIsWhite(initialSnap, playingWhite)
                        if (detectedWhite != null && detectedWhite != playingWhite) {
                            playingWhite = detectedWhite
                            withContext(Dispatchers.Main) { updateSideButtons() }
                            // Wait for next frame extracted with the corrected playingWhite orientation
                            captureFreshNow = true
                            val cBefore = frameCounter
                            var w = 0L
                            while (frameCounter == cBefore && w < 300L) { delay(25L); w += 25L }
                        }
                    }
                    learned = latestSnap?.let { recognizer.learnFromStartingPosition(it, applicationContext) } ?: false
                }
                if (!manualOnlyMode && !learned && !recognizer.isTrained) {
                    withContext(Dispatchers.Main) { tvBestMove?.text = "START BD!" }
                } else if (playingWhite) {
                    analyzeCurrentPosition(if (manualOnlyMode) null else latestSnap)
                } else {
                    withContext(Dispatchers.Main) { tvBestMove?.text = "OPP TURN" }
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
        serviceScope.cancel(); stockfish.stop(); removeCalibrationView(); hideMiniBoard()
        arrowView?.let { try { windowManager.removeView(it) } catch (_: Exception) {} }
        controlPillView?.let { try { windowManager.removeView(it) } catch (_: Exception) {} }
        virtualDisplay?.release(); imageReader?.close(); mediaProjection?.stop(); captureThread?.quitSafely()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START = "com.chessvision.overlay.START"
        const val ACTION_START_MANUAL = "com.chessvision.overlay.START_MANUAL"
        const val ACTION_STOP = "com.chessvision.overlay.STOP"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_PLAYING_WHITE = "playing_white"
        const val EXTRA_MOVE_TIME_MS = "move_time_ms"
        private const val NOTIF_ID = 1042
        private const val PREFS_NAME = "chessvision_prefs"
    }
}
