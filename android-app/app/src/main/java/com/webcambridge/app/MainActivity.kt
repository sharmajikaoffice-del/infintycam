package com.webcambridge.app

import android.Manifest
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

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

        findViewById<Button>(R.id.loginBtn).setOnClickListener { doLogin() }
        findViewById<Button>(R.id.startBtn).setOnClickListener { requestPermissionsAndStart() }
        findViewById<Button>(R.id.stopBtn).setOnClickListener { stopStreaming() }
        findViewById<Button>(R.id.logoutBtn).setOnClickListener { logout() }

        // Pehle se saved session/device ho to usi se session restore karo
        val savedDeviceId = prefs.getString("device_id", null)
        val savedDeviceName = prefs.getString("device_name", null)
        val savedRefreshToken = prefs.getString("refresh_token", null)
        val savedUserId = prefs.getString("user_id", null)

        if (savedDeviceId != null && savedRefreshToken != null && savedUserId != null) {
            SessionStore.deviceId = savedDeviceId
            SessionStore.deviceName = savedDeviceName
            showControls()
            findViewById<Button>(R.id.startBtn).isEnabled = false
            statusText.text = "Status: Session refresh ho raha hai…"

            api.restoreSession(savedRefreshToken, savedUserId) { success, error ->
                runOnUiThread {
                    findViewById<Button>(R.id.startBtn).isEnabled = true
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
        loginView.visibility = android.view.View.GONE
        controlView.visibility = android.view.View.VISIBLE
    }

    private fun requestPermissionsAndStart() {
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
        val intent = Intent(this, StreamingService::class.java).apply {
            putExtra(StreamingService.EXTRA_DEVICE_ID, SessionStore.deviceId)
            putExtra(StreamingService.EXTRA_DEVICE_NAME, SessionStore.deviceName)
        }
        ContextCompat.startForegroundService(this, intent)
        updateStatusUi()
    }

    private fun stopStreaming() {
        stopService(Intent(this, StreamingService::class.java))
        statusText.text = "Status: Offline"
    }

    private fun updateStatusUi() {
        statusText.text = if (StreamingService.isRunning) "Status: Online ✅" else "Status: Offline"
    }

    private fun logout() {
        stopStreaming()
        prefs.edit().clear().apply()
        SessionStore.deviceId = null
        SessionStore.deviceName = null
        controlView.visibility = android.view.View.GONE
        loginView.visibility = android.view.View.VISIBLE
    }
}
