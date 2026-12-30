package com.adfreeyoutube

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private lateinit var toggleButton: Button
    private lateinit var statusText: TextView
    private var blocking = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        toggleButton = findViewById(R.id.toggle_button)
        statusText = findViewById(R.id.status_text)

        // Paso 1: detectar la app de YouTube instalada
        if (!isYouTubeInstalled()) {
            statusText.setText(R.string.youtube_not_found)
            toggleButton.isEnabled = false
        } else {
            statusText.setText(R.string.youtube_found)
            toggleButton.setOnClickListener { toggleBlocking() }
        }
    }

    private fun isYouTubeInstalled(): Boolean {
        return try {
            packageManager.getPackageInfo("com.google.android.youtube", 0)
            true
        } catch (e: PackageManager.NameNotFoundException) {
            false
        }
    }

    private fun toggleBlocking() {
        if (blocking) {
            startService(
                Intent(this, AdBlockVpnService::class.java).setAction(AdBlockVpnService.ACTION_STOP)
            )
            blocking = false
            updateUi()
        } else {
            // El sistema pide permiso de VPN una sola vez; luego arrancamos el servicio
            val intent = VpnService.prepare(this)
            if (intent != null) {
                startActivityForResult(intent, REQUEST_VPN)
            } else {
                startBlocking()
            }
        }
    }

    private fun startBlocking() {
        val serviceIntent = Intent(this, AdBlockVpnService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(serviceIntent)
        } else {
            startService(serviceIntent)
        }
        blocking = true
        updateUi()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_VPN && resultCode == Activity.RESULT_OK) {
            startBlocking()
        } else if (requestCode == REQUEST_VPN) {
            statusText.setText(R.string.vpn_permission_denied)
        }
    }

    private fun updateUi() {
        toggleButton.setText(
            if (blocking) R.string.button_on else R.string.button_off
        )
        statusText.setText(
            if (blocking) R.string.status_blocking else R.string.status_idle
        )
    }

    companion object {
        private const val REQUEST_VPN = 1001
    }
}