package com.rokid.hermes

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var tvStatus:    TextView
    private lateinit var tvTranscript: TextView
    private lateinit var tvResponse:   TextView

    private val responseBuffer = StringBuilder()

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result[Manifest.permission.RECORD_AUDIO] == true) {
            startHermes()
        } else {
            tvStatus.text = "Microphone permission required"
        }
    }

    // -----------------------------------------------------------------------
    // Broadcast receiver — service → UI updates
    // -----------------------------------------------------------------------

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                HermesService.ACTION_STATUS_UPDATE ->
                    tvStatus.text = intent.getStringExtra(HermesService.EXTRA_STATUS)

                HermesService.ACTION_TRANSCRIPT -> {
                    val text = intent.getStringExtra(HermesService.EXTRA_TEXT) ?: ""
                    tvTranscript.text = "You: $text"
                    tvResponse.text   = ""
                    responseBuffer.clear()
                }

                HermesService.ACTION_RESPONSE_CHUNK -> {
                    val chunk = intent.getStringExtra(HermesService.EXTRA_TEXT) ?: ""
                    responseBuffer.append(chunk)
                    tvResponse.text = "Hermes: ${responseBuffer}"
                }

                HermesService.ACTION_RESPONSE_DONE -> {
                    val full = intent.getStringExtra(HermesService.EXTRA_TEXT) ?: ""
                    tvResponse.text = "Hermes: $full"
                }
            }
        }
    }

    // -----------------------------------------------------------------------
    // Lifecycle
    // -----------------------------------------------------------------------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        tvStatus = TextView(this).apply {
            text     = "Initializing…"
            textSize = 16f
            setPadding(0, 0, 0, 16)
        }
        tvTranscript = TextView(this).apply {
            text     = ""
            textSize = 14f
            setPadding(0, 0, 0, 8)
        }
        tvResponse = TextView(this).apply {
            text     = ""
            textSize = 14f
            setPadding(0, 0, 0, 16)
        }

        val btnStart = Button(this).apply {
            text = "Start listening"
            setOnClickListener { ensurePermissionsThenStart() }
        }
        val btnStop = Button(this).apply {
            text = "Stop listening"
            setOnClickListener {
                startService(Intent(this@MainActivity, HermesService::class.java).apply {
                    action = HermesService.ACTION_STOP_LISTENING
                })
            }
        }
        val btnSettings = Button(this).apply {
            text = "Settings"
            setOnClickListener {
                startActivity(Intent(this@MainActivity, SettingsActivity::class.java))
            }
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 48, 24, 24)
            addView(tvStatus)
            addView(tvTranscript)
            addView(ScrollView(this@MainActivity).apply {
                addView(tvResponse)
            })
            addView(btnStart)
            addView(btnStop)
            addView(btnSettings)
        }
        setContentView(content)
    }

    override fun onResume() {
        super.onResume()
        val filter = IntentFilter().apply {
            addAction(HermesService.ACTION_STATUS_UPDATE)
            addAction(HermesService.ACTION_TRANSCRIPT)
            addAction(HermesService.ACTION_RESPONSE_CHUNK)
            addAction(HermesService.ACTION_RESPONSE_DONE)
        }
        registerReceiver(receiver, filter, RECEIVER_NOT_EXPORTED)
    }

    override fun onPause() {
        super.onPause()
        unregisterReceiver(receiver)
    }

    // -----------------------------------------------------------------------

    private fun ensurePermissionsThenStart() {
        val needed = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            needed += Manifest.permission.POST_NOTIFICATIONS
        }
        val missing = needed.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) startHermes() else permissionLauncher.launch(missing.toTypedArray())
    }

    private fun startHermes() {
        ContextCompat.startForegroundService(this, Intent(this, HermesService::class.java))
        startService(Intent(this, HermesService::class.java).apply {
            action = HermesService.ACTION_START_LISTENING
        })
        tvStatus.text = "Connecting to Hermes…"
    }
}
