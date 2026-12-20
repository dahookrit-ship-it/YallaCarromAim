
package com.carromassist

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import org.opencv.android.OpenCVLoader

class MainActivity : AppCompatActivity() {

    companion object {
        const val REQUEST_OVERLAY = 1001
        const val REQUEST_SCREEN_CAPTURE = 1002
    }

    private lateinit var projectionManager: MediaProjectionManager
    private lateinit var statusText: TextView
    private lateinit var btnStart: Button
    private lateinit var btnStop: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusText = findViewById(R.id.statusText)
        btnStart = findViewById(R.id.btnStart)
        btnStop = findViewById(R.id.btnStop)

        projectionManager =
            getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager

        try {
            if (!OpenCVLoader.initDebug()) {
                Toast.makeText(this, "OpenCV initialization failed", Toast.LENGTH_LONG).show()
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Vision Engine Error: ${e.message}", Toast.LENGTH_LONG).show()
        }

        btnStart.setOnClickListener {
            checkAndStart()
        }

        btnStop.setOnClickListener {
            stopAssist()
        }

        updateUI(OverlayService.isRunning)
    }

    private fun checkAndStart() {
        try {
            if (!Settings.canDrawOverlays(this)) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivityForResult(intent, REQUEST_OVERLAY)
                return
            }

            requestScreenCapture()

        } catch (e: Exception) {
            showError("START ERROR: ${e.message}")
        }
    }

    private fun requestScreenCapture() {
        try {
            startActivityForResult(
                projectionManager.createScreenCaptureIntent(),
                REQUEST_SCREEN_CAPTURE
            )
        } catch (e: Exception) {
            showError("SCREEN CAPTURE ERROR: ${e.message}")
        }
    }

    @Deprecated("Deprecated in Android API")
    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?
    ) {
        super.onActivityResult(requestCode, resultCode, data)

        if (requestCode == REQUEST_OVERLAY) {
            if (Settings.canDrawOverlays(this)) {
                requestScreenCapture()
            } else {
                showError("Overlay permission denied")
            }
            return
        }

        if (requestCode == REQUEST_SCREEN_CAPTURE) {
            if (resultCode == Activity.RESULT_OK && data != null) {
                startOverlayService(resultCode, data)
            } else {
                showError("Screen capture permission denied")
            }
        }
    }

    private fun startOverlayService(resultCode: Int, data: Intent) {
        try {
            val serviceIntent = Intent(this, OverlayService::class.java).apply {
                putExtra(OverlayService.EXTRA_RESULT_CODE, resultCode)
                putExtra(OverlayService.EXTRA_RESULT_DATA, data)
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(serviceIntent)
            } else {
                startService(serviceIntent)
            }

            updateUI(true)

            Toast.makeText(this, "SENTRY ACTIVATED", Toast.LENGTH_SHORT).show()

        } catch (e: Exception) {
            updateUI(false)
            showError("SERVICE ERROR: ${e.message}")
        }
    }

    private fun stopAssist() {
        try {
            stopService(Intent(this, OverlayService::class.java))
            updateUI(false)
            Toast.makeText(this, "SENTRY STOPPED", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            showError("STOP ERROR: ${e.message}")
        }
    }

    private fun updateUI(running: Boolean) {
        statusText.text =
            if (running) "SENTRY: [ACTIVE]" else "SENTRY: [INACTIVE]"

        btnStart.visibility = if (running) View.GONE else View.VISIBLE
        btnStop.visibility = if (running) View.VISIBLE else View.GONE
    }

    private fun showError(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    override fun onResume() {
        super.onResume()

        if (::statusText.isInitialized) {
            updateUI(OverlayService.isRunning)
        }
    }
}
