package com.rokid.hermes

import android.os.Bundle
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

class SettingsActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = Prefs(this)

        val host = EditText(this).apply {
            hint = "Hermes host (e.g. 192.168.1.100)"
            setText(prefs.host)
        }
        val port = EditText(this).apply {
            hint = "Hermes ACP port (default 7778)"
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(prefs.port.toString())
        }
        val eleven = EditText(this).apply {
            hint = "ElevenLabs API key"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(prefs.elevenLabsApiKey)
        }
        val voice = EditText(this).apply {
            hint = "ElevenLabs voice ID"
            setText(prefs.voiceId)
        }
        val sessionNote = TextView(this).apply {
            text     = "Session ID is persisted automatically. Clear it here to force a new session."
            textSize = 12f
            setPadding(0, 16, 0, 4)
        }
        val clearSession = Button(this).apply {
            text = "Clear saved session"
            setOnClickListener {
                prefs.savedSessionId = ""
                Toast.makeText(this@SettingsActivity,
                    "Session cleared — will create new on next connect",
                    Toast.LENGTH_SHORT).show()
            }
        }

        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 48, 24, 24)
            addView(TextView(this@SettingsActivity).apply {
                text     = "Hermes Settings"
                textSize = 20f
            })
            addView(host)
            addView(port)
            addView(eleven)
            addView(voice)
            addView(sessionNote)
            addView(clearSession)
            addView(Button(this@SettingsActivity).apply {
                text = "Save"
                setOnClickListener {
                    prefs.host             = host.text.toString().trim()
                    prefs.port             = port.text.toString().toIntOrNull() ?: 7778
                    prefs.elevenLabsApiKey = eleven.text.toString().trim()
                    prefs.voiceId          = voice.text.toString().trim()
                    Toast.makeText(this@SettingsActivity, "Settings saved", Toast.LENGTH_SHORT).show()
                    finish()
                }
            })
        })
    }
}
