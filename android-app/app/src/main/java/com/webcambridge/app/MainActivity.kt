package com.webcambridge.app

import android.Manifest
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: SharedPreferences
    private val api = SupabaseApi()

    private lateinit var loginView: LinearLayout
    private lateinit var controlView: LinearLayout
    private lateinit var emailInput: EditText
    private lateinit var passwordInput: EditText
    private lateinit var deviceNameInput: EditText
    private lateinit var errorText: TextView
    private lateinit var statusText: TextView
    private lateinit var previewView: SurfaceViewRenderer
    private lateinit var previewHint: TextView
    private lateinit var startBtn: Button
    private lateinit var switchCamBtn: Button
    private var useFront = false

    private var previewAttached = false
    private var attachedTrack: VideoTrack? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = getSharedPreferences("webcam_bridge", MODE_PRIVATE)

        loginView = findViewById(R.id.loginView)
        controlView = findViewById(R.id.controlView)
        emailInput = findViewById(R.id.emailInput)
        passwordInput = findViewById(R.id.passwordInput)
        deviceNameInput = findViewById(R.id.deviceNameInput)
        errorText = findViewById(R.id.errorText)
        statusText = findViewById(R.id.statusText)
        previewView = findViewById(R.id.previewView)
        previewHint = findViewById(R.id.previewHint)
        startBtn = findViewById(R.id.startBtn)
        switchCamBtn = findViewById(R.id.switchCamBtn)

        findViewById<Button>(R.id.loginBtn).setOnClickListener { doLogin() }
        startBtn.setOnClickListener { requestPermissionsAndStart() }
        useFront = prefs.getBoolean("use_front", false)
        switchCamBtn.setOnClickListener { onSwitchCameraClicked() }
        findViewById<Button>(R.id.stopBtn).setOnClickListener { stopStreaming() }
        findViewById<Button>(R.id.logoutBtn).setOnClickListener { logout() }

        // Pehle se saved session/device ho to usi se session restore karo
        val savedDeviceId = prefs.getString("device_id", null)
        val savedDeviceName = prefs.getString("device_name", null)
        val savedRefreshToken = prefs.getString("refresh_token", null)
        val savedUserId = prefs.getString("user_id", null)

        if (StreamingService.isRunning && SessionStore.api != null) {
            // Service pehle se chal rahi hai (app dobara khola) - session dobara restore na karo
            showControls()
        } else if (savedDeviceId != null && savedRefreshToken != null && savedUserId != null) {
            SessionStore.deviceId = savedDeviceId
            SessionStore.deviceName = savedDeviceName
            showControls()
            startBtn.isEnabled = false
            statusText.text = "Status: Session refresh ho raha hai…"

            api.restoreSession(savedRefreshToken, savedUserId) { success, error ->
                runOnUiThread {
                    startBtn.isEnabled = true
                    if (success) {
                        SessionStore.api = api
                        prefs.edit().putString("refresh_token", api.refreshToken).apply()
                        statusText.text = "Status: Offline"
                    } else {
                        statusText.text = "Status: Session expire ho gaya"
                        Toast.makeText(this, error ?: "Dobara login karein", Toast.LENGTH_LONG).show()
                        logout()
                    }
                }
            }
        }

        updateStatusUi()
    }

    override fun onStart() {
        super.onStart()
        // Service camera ready hone / band hone par yahan batayegi
        StreamingService.mediaListener = {
            runOnUiThread { syncPreview(); updateStatusUi() }
        }
        syncPreview()
        updateStatusUi()
    }

    override fun onStop() {
        // Background me preview render karke CPU/battery waste na karo
        StreamingService.mediaListener = null
        detachPreview()
        super.onStop()
    }

    // ---------- Live preview ----------

    private fun syncPreview() {
        if (StreamingService.videoTrack != null && StreamingService.isRunning) {
            attachPreview()
            if (previewAttached) previewView.setMirror(StreamingService.isFrontCamera)
        } else detachPreview()
    }

    private fun onSwitchCameraClicked() {
        if (StreamingService.isRunning) {
            StreamingService.requestSwitchCamera()
            // Service switch hone par mediaListener se label update hoga
            useFront = !StreamingService.isFrontCamera
        } else {
            useFront = !useFront
        }
        prefs.edit().putBoolean("use_front", useFront).apply()
        updateCameraLabel()
    }

    private fun updateCameraLabel() {
        val front = if (StreamingService.isRunning) StreamingService.isFrontCamera else useFront
        switchCamBtn.text = if (front) "Camera: Front (switch to Back)" else "Camera: Back (switch to Front)"
    }

    private fun attachPreview() {
        if (previewAttached) return
        val egl = StreamingService.eglBase ?: return
        val track = StreamingService.videoTrack ?: return
        try {
            previewView.init(egl.eglBaseContext, null)
            previewView.setEnableHardwareScaler(true)
            previewView.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
            previewView.setMirror(StreamingService.isFrontCamera)
            track.addSink(previewView)
            attachedTrack = track
            previewAttached = true
            previewHint.visibility = View.GONE
        } catch (e: Exception) {
            android.util.Log.e("WebcamBridge", "Preview attach fail: ${e.message}")
        }
    }

    private fun detachPreview() {
        if (!previewAttached) {
            previewHint.visibility = View.VISIBLE
            return
        }
        try { attachedTrack?.removeSink(previewView) } catch (_: Exception) {}
        try { previewView.release() } catch (_: Exception) {}
        attachedTrack = null
        previewAttached = false
        previewHint.visibility = View.VISIBLE
    }

    // ---------- Login / controls ----------

    private fun doLogin() {
        errorText.text = ""
        val email = emailInput.text.toString().trim()
        val password = passwordInput.text.toString()
        val name = deviceNameInput.text.toString().trim()

        if (email.isEmpty() || password.isEmpty() || name.isEmpty()) {
            errorText.text = "Sabhi fields bharein (id, password, device naam)"
            return
        }

        api.login(email, password) { success, error ->
            runOnUiThread {
                if (!success) { errorText.text = error ?: "Login fail ho gaya"; return@runOnUiThread }
                api.upsertDevice(name) { deviceId, err ->
                    runOnUiThread {
                        if (deviceId == null) { errorText.text = err ?: "Device save nahi ho saka"; return@runOnUiThread }
                        SessionStore.api = api
                        SessionStore.deviceId = deviceId
                        SessionStore.deviceName = name
                        prefs.edit()
                            .putString("device_id", deviceId)
                            .putString("device_name", name)
                            .putString("refresh_token", api.refreshToken)
                            .putString("user_id", api.userId)
                            .apply()
                        showControls()
                    }
                }
            }
        }
    }

    private fun showControls() {
        loginView.visibility = View.GONE
        controlView.visibility = View.VISIBLE
    }

    private fun requestPermissionsAndStart() {
        if (StreamingService.isCleaningUp) {
            Toast.makeText(this, "Pichla camera band ho raha hai, 1-2 sec baad try karein", Toast.LENGTH_SHORT).show()
            return
        }
        if (StreamingService.isRunning) {
            Toast.makeText(this, "Camera pehle se chal raha hai", Toast.LENGTH_SHORT).show()
            return
        }

        val needed = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.CAMERA)
        }
        if (needed.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, needed.toTypedArray(), 100)
            return
        }

        val nm = getSystemService(NOTIFICATION_SERVICE) as android.app.NotificationManager
        if (!nm.isNotificationPolicyAccessGranted) {
            Toast.makeText(this, "DND ke liye 'Notification access' allow karein", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
            return
        }

        startStreaming()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 100 && grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            requestPermissionsAndStart()
        }
    }

    private fun startStreaming() {
        if (StreamingService.isRunning) return
        startBtn.isEnabled = false   // double tap se bachne ke liye
        val intent = Intent(this, StreamingService::class.java).apply {
            putExtra(StreamingService.EXTRA_DEVICE_ID, SessionStore.deviceId)
            putExtra(StreamingService.EXTRA_DEVICE_NAME, SessionStore.deviceName)
            putExtra(StreamingService.EXTRA_USE_FRONT, useFront)
        }
        ContextCompat.startForegroundService(this, intent)
        updateStatusUi()
    }

    private fun stopStreaming() {
        stopService(Intent(this, StreamingService::class.java))
        detachPreview()
        statusText.text = "Status: Offline"
        startBtn.isEnabled = true
    }

    private fun updateStatusUi() {
        val running = StreamingService.isRunning
        statusText.text = if (running) "Status: Online ✅" else "Status: Offline"
        startBtn.isEnabled = !running
        updateCameraLabel()
    }

    private fun logout() {
        stopStreaming()
        prefs.edit().clear().apply()
        SessionStore.deviceId = null
        SessionStore.deviceName = null
        SessionStore.api = null
        controlView.visibility = View.GONE
        loginView.visibility = View.VISIBLE
    }

    override fun onDestroy() {
        detachPreview()
        super.onDestroy()
    }
}
