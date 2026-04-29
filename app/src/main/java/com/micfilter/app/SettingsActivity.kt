package com.micfilter.app

import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

class SettingsActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        val etHost   = findViewById<EditText>(R.id.etServerHost)
        val btnSave  = findViewById<Button>(R.id.btnSaveSettings)
        val tvStatus = findViewById<TextView>(R.id.tvSettingsStatus)

        // Load current value
        etHost.setText(ServerConfig.getHost(this))
        tvStatus.text = "Token Server: ${ServerConfig.tokenUrl(this)}\nLiveKit: ${ServerConfig.livekitUrl(this)}"

        btnSave.setOnClickListener {
            val ip = etHost.text.toString().trim()
            if (ip.isEmpty()) {
                Toast.makeText(this, "IP cannot be empty", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            // Basic validation
            val ipRegex = Regex("""^\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3}$""")
            if (!ipRegex.matches(ip)) {
                Toast.makeText(this, "Enter a valid IP address (e.g. 192.168.1.10)", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            ServerConfig.setHost(this, ip)
            tvStatus.text = "✓ Saved!\nToken Server: ${ServerConfig.tokenUrl(this)}\nLiveKit: ${ServerConfig.livekitUrl(this)}"
            Toast.makeText(this, "Server IP saved to $ip", Toast.LENGTH_SHORT).show()
        }

        val btnReset = findViewById<Button>(R.id.btnResetDefault)
        btnReset.setOnClickListener {
            etHost.setText(ServerConfig.DEFAULT_HOST)
            ServerConfig.setHost(this, ServerConfig.DEFAULT_HOST)
            tvStatus.text = "Reset to default: ${ServerConfig.DEFAULT_HOST}"
        }
    }
}
