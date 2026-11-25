package com.chessvision.overlay

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.chessvision.overlay.engine.ChessGameState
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

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    private fun selectedSideAndTime(): Pair<Boolean, Long> {
        val playingWhite = rgSide.checkedRadioButtonId == R.id.rbWhite
        val moveTimeMs = when (rgSpeed.checkedRadioButtonId) {
            R.id.rbUltraFast -> 100L
            R.id.rbStrong -> 400L
            else -> 200L
        }
        return playingWhite to moveTimeMs
    }

    private val mediaProjectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val (playingWhite, moveTimeMs) = selectedSideAndTime()
            val serviceIntent = Intent(this, ChessOverlayService::class.java).apply {
                action = ChessOverlayService.ACTION_START
                putExtra(ChessOverlayService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(ChessOverlayService.EXTRA_RESULT_DATA, result.data)
                putExtra(ChessOverlayService.EXTRA_PLAYING_WHITE, playingWhite)
                putExtra(ChessOverlayService.EXTRA_MOVE_TIME_MS, moveTimeMs)
            }
            ContextCompat.startForegroundService(this, serviceIntent)
            tvStatus.text = "Status: Screen-Scan + Manual Overlay running!"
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
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            } else {
                Toast.makeText(this, "Overlay permission already granted!", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<Button>(R.id.btnStartManual).setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Please grant Draw Over Apps permission first.", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            val (playingWhite, moveTimeMs) = selectedSideAndTime()
            val serviceIntent = Intent(this, ChessOverlayService::class.java).apply {
                action = ChessOverlayService.ACTION_START_MANUAL
                putExtra(ChessOverlayService.EXTRA_PLAYING_WHITE, playingWhite)
                putExtra(ChessOverlayService.EXTRA_MOVE_TIME_MS, moveTimeMs)
            }
            ContextCompat.startForegroundService(this, serviceIntent)
            tvStatus.text = "Status: Manual Mini-Board running! Open any chess app."
        }

        findViewById<Button>(R.id.btnStartOverlay).setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Please grant Draw Over Apps permission first.", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val captureIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                projectionManager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
            } else {
                projectionManager.createScreenCaptureIntent()
            }
            mediaProjectionLauncher.launch(captureIntent)
        }

        findViewById<Button>(R.id.btnStopOverlay).setOnClickListener {
            startService(Intent(this, ChessOverlayService::class.java).apply { action = ChessOverlayService.ACTION_STOP })
            tvStatus.text = "Status: Stopped"
        }
    }

    private fun runEngineSelfTest() {
        CoroutineScope(Dispatchers.IO).launch {
            val probe = StockfishEngine(applicationContext)
            probe.start(threads = 1, hashMb = 16)
            val sfRes = probe.findBestMove(ChessGameState(), 100L)
            val isSf = !probe.usingFallback && sfRes?.engineTag == "SF"
            val info = probe.diagnosticMessage
            probe.stop()

            withContext(Dispatchers.Main) {
                if (isSf) {
                    tvEngineDiag.setTextColor(Color.parseColor("#10B981"))
                    tvEngineDiag.text = "Engine: Stockfish READY ($info)"
                } else {
                    tvEngineDiag.setTextColor(Color.parseColor("#FBBF24"))
                    tvEngineDiag.text = "Engine: Fallback AI ($info)"
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        tvStatus.text = if (Settings.canDrawOverlays(this)) "Status: Overlay permission ready" else "Status: Grant Draw Over Apps permission first"
    }
}
