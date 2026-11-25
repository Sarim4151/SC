package com.chessvision.overlay

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.CheckBox
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.chessvision.overlay.engine.ChessGameState
import com.chessvision.overlay.engine.CloudChessApi
import com.chessvision.overlay.engine.StockfishEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var tvStatus: TextView
    private lateinit var tvEngineDiag: TextView
    private lateinit var rgSide: RadioGroup
    private lateinit var rgSpeed: RadioGroup
    private lateinit var cbOnlineMode: CheckBox

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    private val mediaProjectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val playingWhite = rgSide.checkedRadioButtonId == R.id.rbWhite
            val moveTimeMs = when (rgSpeed.checkedRadioButtonId) {
                R.id.rbUltraFast -> 80L
                R.id.rbStrong -> 350L
                else -> 160L
            }
            val serviceIntent = Intent(this, ChessOverlayService::class.java).apply {
                action = ChessOverlayService.ACTION_START
                putExtra(ChessOverlayService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(ChessOverlayService.EXTRA_RESULT_DATA, result.data)
                putExtra(ChessOverlayService.EXTRA_PLAYING_WHITE, playingWhite)
                putExtra(ChessOverlayService.EXTRA_MOVE_TIME_MS, moveTimeMs)
                putExtra(ChessOverlayService.EXTRA_ONLINE_MODE, cbOnlineMode.isChecked)
            }
            ContextCompat.startForegroundService(this, serviceIntent)
            tvStatus.text = "Status: Overlay running! Open your chess app."
        } else {
            tvStatus.text = "Status: Screen capture permission denied."
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)
        tvEngineDiag = findViewById(R.id.tvEngineDiag)
        rgSide = findViewById(R.id.rgSide)
        rgSpeed = findViewById(R.id.rgSpeed)
        cbOnlineMode = findViewById(R.id.cbOnlineMode)

        runEngineSelfTest()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        findViewById<Button>(R.id.btnOverlayPerm).setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            } else {
                Toast.makeText(this, "Overlay permission already granted!", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<Button>(R.id.btnStartOverlay).setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Please grant Draw Over Apps permission first.", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val captureIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                projectionManager.createScreenCaptureIntent(
                    MediaProjectionConfig.createConfigForDefaultDisplay()
                )
            } else {
                projectionManager.createScreenCaptureIntent()
            }
            mediaProjectionLauncher.launch(captureIntent)
        }

        findViewById<Button>(R.id.btnStopOverlay).setOnClickListener {
            val stopIntent = Intent(this, ChessOverlayService::class.java).apply {
                action = ChessOverlayService.ACTION_STOP
            }
            startService(stopIntent)
            tvStatus.text = "Status: Stopped"
        }
    }

    private fun runEngineSelfTest() {
        CoroutineScope(Dispatchers.IO).launch {
            val probe = StockfishEngine(applicationContext)
            probe.start(threads = 1, hashMb = 16)
            val state = ChessGameState()
            val sfRes = probe.findBestMove(state, 80L)
            val isSf = !probe.usingFallback && sfRes?.engineTag == "SF"
            val info = probe.diagnosticMessage
            probe.stop()

            val cloudRes = CloudChessApi.queryBestAnalysis(state)
            val cloudStatus = if (cloudRes != null) "Online Cloud OK" else "Offline"

            withContext(Dispatchers.Main) {
                if (isSf) {
                    tvEngineDiag.setTextColor(Color.parseColor("#10B981"))
                    tvEngineDiag.text = "Stockfish READY ($info) • $cloudStatus"
                } else {
                    tvEngineDiag.setTextColor(Color.parseColor("#FBBF24"))
                    tvEngineDiag.text = "Fallback AI ($info) • $cloudStatus"
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (Settings.canDrawOverlays(this)) {
            tvStatus.text = "Status: Overlay permission ready"
        } else {
            tvStatus.text = "Status: Grant Draw Over Apps permission first"
        }
    }
}
