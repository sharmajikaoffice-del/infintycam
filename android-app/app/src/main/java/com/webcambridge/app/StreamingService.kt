package com.webcambridge.app

import android.app.*
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import org.json.JSONObject
import org.webrtc.*

class StreamingService : Service() {

    companion object {
        const val CHANNEL_ID = "webcam_bridge_channel"
        const val NOTIF_ID = 1
        const val EXTRA_DEVICE_ID = "device_id"
        const val EXTRA_DEVICE_NAME = "device_name"

        var isRunning = false
            private set
    }

    private lateinit var eglBase: EglBase
    private lateinit var pcFactory: PeerConnectionFactory
    private var peerConnection: PeerConnection? = null
    private var videoCapturer: VideoCapturer? = null
    private var signaling: RealtimeSignaling? = null
    private lateinit var api: SupabaseApi
    private var deviceId: String = ""
    private var notificationManager: NotificationManager? = null
    private val heartbeatHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var currentStatus = "online"
    private val heartbeatRunnable = object : Runnable {
        override fun run() {
            api.touchLastSeen(deviceId, currentStatus)
            heartbeatHandler.postDelayed(this, 20_000)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        deviceId = intent?.getStringExtra(EXTRA_DEVICE_ID) ?: ""
        val deviceName = intent?.getStringExtra(EXTRA_DEVICE_NAME) ?: "Phone"

        startForeground(NOTIF_ID, buildNotification(deviceName))
        enableDnd(true)

        api = SessionStore.api ?: SupabaseApi()
        initWebRtc()
        currentStatus = "online"
        api.updateStatus(deviceId, currentStatus)
        heartbeatHandler.postDelayed(heartbeatRunnable, 20_000)

        signaling = RealtimeSignaling(deviceId) { payload -> handleSignal(payload) }
        signaling?.connect()

        isRunning = true
        return START_STICKY
    }

    override fun onDestroy() {
        heartbeatHandler.removeCallbacks(heartbeatRunnable)
        api.updateStatus(deviceId, "offline")
        signaling?.close()
        peerConnection?.close()
        videoCapturer?.stopCapture()
        videoCapturer?.dispose()
        enableDnd(false)
        isRunning = false
        super.onDestroy()
    }

    // ---------- WebRTC setup ----------

    private fun initWebRtc() {
        eglBase = EglBase.create()
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(applicationContext)
                .createInitializationOptions()
        )
        pcFactory = PeerConnectionFactory.builder()
            .setVideoEncoderFactory(SoftwareVideoEncoderFactory())
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(eglBase.eglBaseContext))
            .createPeerConnectionFactory()

        videoCapturer = createCameraCapturer()
        val videoSource = pcFactory.createVideoSource(false)
        val surfaceHelper = SurfaceTextureHelper.create("CaptureThread", eglBase.eglBaseContext)
        videoCapturer?.initialize(surfaceHelper, applicationContext, videoSource.capturerObserver)
        videoCapturer?.startCapture(1280, 720, 30)

        val videoTrack = pcFactory.createVideoTrack("webcam-bridge-video", videoSource)

        val iceServers = Config.ICE_SERVERS.map {
            val b = PeerConnection.IceServer.builder(it.url)
            if (it.username != null) b.setUsername(it.username)
            if (it.credential != null) b.setPassword(it.credential)
            b.createIceServer()
        }

        peerConnection = pcFactory.createPeerConnection(
            PeerConnection.RTCConfiguration(iceServers),
            object : PeerConnection.Observer {
                override fun onIceCandidate(candidate: IceCandidate) {
                    signaling?.send(JSONObject().apply {
                        put("type", "candidate"); put("from", "phone")
                        put("candidate", JSONObject().apply {
                            put("candidate", candidate.sdp)
                            put("sdpMid", candidate.sdpMid)
                            put("sdpMLineIndex", candidate.sdpMLineIndex)
                        })
                    })
                }
                override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
                    if (state == PeerConnection.IceConnectionState.CONNECTED) {
                        currentStatus = "in_use"
                        api.updateStatus(deviceId, currentStatus)
                    } else if (state == PeerConnection.IceConnectionState.DISCONNECTED ||
                        state == PeerConnection.IceConnectionState.FAILED) {
                        // PC se connection toota, lekin camera abhi bhi "online"/ready hai
                        currentStatus = "online"
                        api.updateStatus(deviceId, currentStatus)
                    }
                }
                override fun onSignalingChange(p0: PeerConnection.SignalingState?) {}
                override fun onIceConnectionReceivingChange(p0: Boolean) {}
                override fun onIceGatheringChange(p0: PeerConnection.IceGatheringState?) {}
                override fun onIceCandidatesRemoved(p0: Array<out IceCandidate>?) {}
                override fun onAddStream(p0: MediaStream?) {}
                override fun onRemoveStream(p0: MediaStream?) {}
                override fun onDataChannel(p0: DataChannel?) {}
                override fun onRenegotiationNeeded() {}
                override fun onAddTrack(p0: RtpReceiver?, p1: Array<out MediaStream>?) {}
            }
        )
        peerConnection?.addTrack(videoTrack)
    }

private fun createCameraCapturer(): VideoCapturer? {
    val enumerator = Camera2Enumerator(applicationContext)
    val deviceNames = enumerator.deviceNames
    val events = object : CameraVideoCapturer.CameraEventsHandler {
        override fun onCameraError(error: String?) {
            android.util.Log.e("WebcamBridge", "Camera error: $error")
        }
        override fun onCameraDisconnected() {
            android.util.Log.e("WebcamBridge", "Camera disconnected")
        }
        override fun onCameraFreezed(error: String?) {
            android.util.Log.e("WebcamBridge", "Camera freezed: $error")
        }
        override fun onCameraOpening(cameraName: String?) {
            android.util.Log.i("WebcamBridge", "Camera opening: $cameraName")
        }
        override fun onFirstFrameAvailable() {
            android.util.Log.i("WebcamBridge", "First camera frame captured ✅")
        }
        override fun onCameraClosed() {
            android.util.Log.i("WebcamBridge", "Camera closed")
        }
    }
    // Peechhe wala (back) camera prefer karo; na mile to front le lo
    for (name in deviceNames) if (enumerator.isBackFacing(name)) {
        return enumerator.createCapturer(name, events)
    }
    for (name in deviceNames) if (enumerator.isFrontFacing(name)) {
        return enumerator.createCapturer(name, events)
    }
    return null
}

    // ---------- Signaling messages handle karna ----------

    private fun handleSignal(payload: JSONObject) {
        if (payload.optString("from") != "pc") return

        when (payload.optString("type")) {
            "offer" -> {
                val sdpObj = payload.getJSONObject("sdp")
                val offer = SessionDescription(SessionDescription.Type.OFFER, sdpObj.getString("sdp"))
                peerConnection?.setRemoteDescription(SimpleSdpObserver(), offer)
                peerConnection?.createAnswer(object : SimpleSdpObserver() {
                    override fun onCreateSuccess(desc: SessionDescription?) {
                         if (desc == null) return
                        peerConnection?.setLocalDescription(SimpleSdpObserver(), desc)
                        signaling?.send(JSONObject().apply {
                            put("type", "answer"); put("from", "phone")
                            put("sdp", JSONObject().apply {
                                put("type", "answer"); put("sdp", desc.description)
                            })
                        })
                    }
                }, MediaConstraints())
            }
            "candidate" -> {
                val c = payload.getJSONObject("candidate")
                peerConnection?.addIceCandidate(
                    IceCandidate(c.getString("sdpMid"), c.getInt("sdpMLineIndex"), c.getString("candidate"))
                )
            }
        }
    }

    // ---------- DND control ----------

    private fun enableDnd(enable: Boolean) {
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (notificationManager?.isNotificationPolicyAccessGranted == true) {
            notificationManager?.setInterruptionFilter(
                if (enable) NotificationManager.INTERRUPTION_FILTER_NONE
                else NotificationManager.INTERRUPTION_FILTER_ALL
            )
        }
        // Call ko bhi silent karna ho to ringer mode bhi silent kar dete hain
        val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audioManager.ringerMode = if (enable) AudioManager.RINGER_MODE_SILENT else AudioManager.RINGER_MODE_NORMAL
    }

    private fun buildNotification(deviceName: String): Notification {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID, "Webcam Bridge", NotificationManager.IMPORTANCE_LOW
            )
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Webcam Bridge — $deviceName")
            .setContentText("Camera ready hai, PC se connect ho sakta hai")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setOngoing(true)
            .build()
    }
}

open class SimpleSdpObserver : SdpObserver {
    override fun onCreateSuccess(p0: SessionDescription?) {}
    override fun onSetSuccess() {}
    override fun onCreateFailure(p0: String?) {}
    override fun onSetFailure(p0: String?) {}
}
