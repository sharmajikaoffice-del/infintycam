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
        const val EXTRA_USE_FRONT = "use_front"
        private const val TAG = "WebcamBridge"

        @Volatile var isRunning = false
            private set

        // Activity ka preview in dono ko use karta hai
        @Volatile var eglBase: EglBase? = null
            private set
        @Volatile var videoTrack: VideoTrack? = null
            private set

        // Camera ready / service band hone par Activity ko batane ke liye
        @Volatile var mediaListener: (() -> Unit)? = null

        // Abhi front camera chal raha hai ya back (preview mirror ke liye)
        @Volatile var isFrontCamera = false
            private set
        // Purana WebRTC cleanup background me chal raha ho to naya start mat karo
        @Volatile var isCleaningUp = false
            private set
        @Volatile private var instance: StreamingService? = null

        /** Chalte hue camera front <-> back badalta hai. */
        fun requestSwitchCamera(): Boolean {
            val svc = instance ?: return false
            svc.switchCamera()
            return true
        }
    }

    private var pcFactory: PeerConnectionFactory? = null
    private var peerConnection: PeerConnection? = null
    private var videoCapturer: VideoCapturer? = null
    private var videoSource: VideoSource? = null
    private var surfaceHelper: SurfaceTextureHelper? = null
    private var signaling: RealtimeSignaling? = null
    private lateinit var api: SupabaseApi
    private var deviceId: String = ""
    private var notificationManager: NotificationManager? = null
    private var switching = false

    private val pendingCandidates = mutableListOf<IceCandidate>()
    private var remoteSet = false
    private val pcLock = Any()
    @Volatile private var pcGeneration = 0
    // Signaling (OkHttp) thread ko block na karne ke liye saare offer/candidate yahan process hote hain
    private val rtcExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "RtcSignalWorker") }

    private val heartbeatHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var currentStatus = "online"
    private var beats = 0
    private val heartbeatRunnable = object : Runnable {
        override fun run() {
            api.touchLastSeen(deviceId, currentStatus)
            beats++
            // Access token ~1 ghante me expire hota hai, isliye ~45 min par refresh
            if (beats % 135 == 0) refreshSession()
            heartbeatHandler.postDelayed(this, 20_000)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Dobara Start aaye to kuch na karo (pehle yahi camera 2 baar khol raha tha)
        if (isRunning) return START_NOT_STICKY

        deviceId = intent?.getStringExtra(EXTRA_DEVICE_ID) ?: ""
        val deviceName = intent?.getStringExtra(EXTRA_DEVICE_NAME) ?: "Phone"
        if (deviceId.isEmpty()) { stopSelf(); return START_NOT_STICKY }
        if (isCleaningUp) { stopSelf(); return START_NOT_STICKY }
        isRunning = true
        isFrontCamera = intent?.getBooleanExtra(EXTRA_USE_FRONT, false) ?: false

        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(
                    NOTIF_ID, buildNotification(deviceName),
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
                )
            } else {
                startForeground(NOTIF_ID, buildNotification(deviceName))
            }
            enableDnd(true)

            api = SessionStore.api ?: SupabaseApi()
            initWebRtc()
            currentStatus = "online"
            api.updateStatus(deviceId, currentStatus)
            heartbeatHandler.postDelayed(heartbeatRunnable, 20_000)

            signaling = RealtimeSignaling(deviceId) { payload -> handleSignal(payload) }
            signaling?.connect()

            mediaListener?.invoke()
        } catch (e: Exception) {
            android.util.Log.e(TAG, "Start fail: ${e.message}", e)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        instance = null
        rtcExecutor.shutdownNow()
        heartbeatHandler.removeCallbacks(heartbeatRunnable)
        if (::api.isInitialized) api.updateStatus(deviceId, "offline")
        signaling?.close()

        // Pehle preview ko batao ki track hatne wala hai
        videoTrack = null
        mediaListener?.invoke()

        // Saare native references local me lo; service ke fields turant clear
        val pc: PeerConnection?
        synchronized(pcLock) { pc = peerConnection; peerConnection = null }
        val capturer = videoCapturer; videoCapturer = null
        val source = videoSource; videoSource = null
        val helper = surfaceHelper; surfaceHelper = null
        val factory = pcFactory; pcFactory = null
        val egl = eglBase; eglBase = null

        enableDnd(false)

        // PeerConnection.close()/stopCapture() native me block hote hain.
        // Main thread par chalane se ANR aa raha tha, isliye background thread me.
        isCleaningUp = true
        Thread({
            try {
                // Activity ko preview sink hatane ka waqt do
                Thread.sleep(300)
                try { capturer?.stopCapture() } catch (_: Exception) {}
                try { pc?.close() } catch (_: Exception) {}
                try { pc?.dispose() } catch (_: Exception) {}
                try { capturer?.dispose() } catch (_: Exception) {}
                try { source?.dispose() } catch (_: Exception) {}
                try { helper?.dispose() } catch (_: Exception) {}
                try { factory?.dispose() } catch (_: Exception) {}
                try { egl?.release() } catch (_: Exception) {}
            } finally {
                isCleaningUp = false
            }
        }, "WebRtcCleanup").start()

        super.onDestroy()
    }

    private fun refreshSession() {
        val rt = api.refreshToken ?: return
        val uid = api.userId ?: return
        api.restoreSession(rt, uid) { ok, _ ->
            if (ok) {
                // Naya refresh token save karo, warna app restart par login toot jayega
                getSharedPreferences("webcam_bridge", MODE_PRIVATE)
                    .edit().putString("refresh_token", api.refreshToken).apply()
            }
        }
    }

    // ---------- WebRTC setup ----------

    private fun initWebRtc() {
        val egl = EglBase.create()
        eglBase = egl

        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(applicationContext)
                .createInitializationOptions()
        )
        // Hardware encoder: software VP8 720p par phone garam hokar slow ho jata tha
        pcFactory = PeerConnectionFactory.builder()
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(egl.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(egl.eglBaseContext))
            .createPeerConnectionFactory()

        val factory = pcFactory!!
        videoCapturer = createCameraCapturer(isFrontCamera)
        val source = factory.createVideoSource(false)
        videoSource = source
        val helper = SurfaceTextureHelper.create("CaptureThread", egl.eglBaseContext)
        surfaceHelper = helper
        videoCapturer?.initialize(helper, applicationContext, source.capturerObserver)
        videoCapturer?.startCapture(1280, 720, 24)

        videoTrack = factory.createVideoTrack("webcam-bridge-video", source)

        peerConnection = buildPeerConnection()
    }

    private fun buildPeerConnection(): PeerConnection? {
        val iceServers = Config.ICE_SERVERS.map {
            val b = PeerConnection.IceServer.builder(it.url)
            if (it.username != null) b.setUsername(it.username)
            if (it.credential != null) b.setPassword(it.credential)
            b.createIceServer()
        }
        val config = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
        }

        val gen = ++pcGeneration
        val pc = pcFactory?.createPeerConnection(config, object : PeerConnection.Observer {
            override fun onIceCandidate(candidate: IceCandidate) {
                if (gen != pcGeneration) return   // purane PC ke candidates ignore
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
                if (gen != pcGeneration) return
                android.util.Log.i(TAG, "ICE state: $state")
                when (state) {
                    PeerConnection.IceConnectionState.CONNECTED,
                    PeerConnection.IceConnectionState.COMPLETED -> {
                        currentStatus = "in_use"
                        api.updateStatus(deviceId, currentStatus)
                    }
                    PeerConnection.IceConnectionState.DISCONNECTED,
                    PeerConnection.IceConnectionState.FAILED,
                    PeerConnection.IceConnectionState.CLOSED -> {
                        // PC se connection toota, camera abhi bhi ready hai
                        currentStatus = "online"
                        api.updateStatus(deviceId, currentStatus)
                    }
                    else -> {}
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
        })
        videoTrack?.let { pc?.addTrack(it, listOf("webcam-bridge-stream")) }
        return pc
    }

    /** Har naye offer par fresh PeerConnection. Camera aur track wahi rehte hain,
     *  isliye camera dobara nahi khulta. Purana PC alag thread me band hota hai
     *  (close() native me block ho sakta hai). */
    private fun recreatePeerConnection(): PeerConnection? {
        val newPc = buildPeerConnection()
        val old: PeerConnection?
        synchronized(pcLock) {
            old = peerConnection
            peerConnection = newPc
            pendingCandidates.clear()
            remoteSet = false
        }
        if (old != null) {
            Thread({
                try { old.close() } catch (_: Exception) {}
                try { old.dispose() } catch (_: Exception) {}
            }, "PcDispose").start()
        }
        return newPc
    }

    private fun limitBitrate() {
        peerConnection?.senders?.forEach { s ->
            try {
                val p = s.parameters
                p.encodings.forEach {
                    it.maxBitrateBps = 2_500_000
                    it.maxFramerate = 24
                }
                p.degradationPreference = RtpParameters.DegradationPreference.MAINTAIN_FRAMERATE
                s.parameters = p
            } catch (e: Exception) {
                android.util.Log.w(TAG, "Bitrate cap fail: ${e.message}")
            }
        }
    }

    private val cameraEvents = object : CameraVideoCapturer.CameraEventsHandler {
        override fun onCameraError(error: String?) { android.util.Log.e(TAG, "Camera error: $error") }
        override fun onCameraDisconnected() { android.util.Log.e(TAG, "Camera disconnected") }
        override fun onCameraFreezed(error: String?) { android.util.Log.e(TAG, "Camera freezed: $error") }
        override fun onCameraOpening(cameraName: String?) { android.util.Log.i(TAG, "Camera opening: $cameraName") }
        override fun onFirstFrameAvailable() { android.util.Log.i(TAG, "First camera frame captured ✅") }
        override fun onCameraClosed() { android.util.Log.i(TAG, "Camera closed") }
    }

    /** preferFront=true -> front camera pehle, na mile to back. false -> ulta. */
    private fun createCameraCapturer(preferFront: Boolean): VideoCapturer? {
        val enumerator = Camera2Enumerator(applicationContext)
        val names = enumerator.deviceNames
        val first = names.firstOrNull {
            if (preferFront) enumerator.isFrontFacing(it) else enumerator.isBackFacing(it)
        }
        val second = names.firstOrNull {
            if (preferFront) enumerator.isBackFacing(it) else enumerator.isFrontFacing(it)
        }
        val chosen = first ?: second ?: return null
        isFrontCamera = enumerator.isFrontFacing(chosen)
        return enumerator.createCapturer(chosen, cameraEvents)
    }

    /** Capturer badal kar front/back switch. Track aur PeerConnection wahi rehte hain,
     *  isliye PC par stream bina reconnect ke chalti rehti hai. */
    private fun switchCamera() {
        if (switching || !isRunning) return
        val helper = surfaceHelper ?: return
        val source = videoSource ?: return
        switching = true
        val wantFront = !isFrontCamera
        Thread({
            try {
                val old = videoCapturer
                try { old?.stopCapture() } catch (_: Exception) {}
                try { old?.dispose() } catch (_: Exception) {}

                val cap = createCameraCapturer(wantFront)
                if (cap == null) { android.util.Log.e(TAG, "Switch fail: camera nahi mila"); return@Thread }
                cap.initialize(helper, applicationContext, source.capturerObserver)
                cap.startCapture(1280, 720, 24)
                videoCapturer = cap
                mediaListener?.invoke()   // preview mirror update
            } catch (e: Exception) {
                android.util.Log.e(TAG, "Camera switch fail: ${e.message}", e)
            } finally {
                switching = false
            }
        }, "CameraSwitch").start()
    }

    // ---------- Signaling messages ----------

    private fun handleSignal(payload: JSONObject) {
        // OkHttp reader thread ko turant free karo; kaam worker thread par
        try {
            rtcExecutor.execute {
                try { processSignal(payload) }
                catch (e: Exception) { android.util.Log.e(TAG, "Signal process fail: ${e.message}", e) }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {}
    }

    private fun processSignal(payload: JSONObject) {
        val from = payload.optString("from")
        val type = payload.optString("type")
        android.util.Log.i(TAG, "Signal in: type=$type from=$from")
        if (from != "pc") return

        when (type) {
            "offer" -> {
                val sdpObj = payload.getJSONObject("sdp")
                val offer = SessionDescription(SessionDescription.Type.OFFER, sdpObj.getString("sdp"))
                val pc = recreatePeerConnection()
                if (pc == null) { android.util.Log.e(TAG, "PeerConnection ban nahi paya"); return }
                android.util.Log.i(TAG, "Offer mila, front=$isFrontCamera, track=${videoTrack != null}, senders=${pc.senders.size}")
                pc.setRemoteDescription(object : SimpleSdpObserver() {
                    override fun onSetSuccess() {
                        val toAdd: List<IceCandidate>
                        synchronized(pcLock) {
                            if (pc !== peerConnection) return   // naya offer aa gaya, ye purana hai
                            remoteSet = true
                            toAdd = pendingCandidates.toList()
                            pendingCandidates.clear()
                        }
                        toAdd.forEach { pc.addIceCandidate(it) }
                        pc.createAnswer(object : SimpleSdpObserver() {
                            override fun onCreateSuccess(desc: SessionDescription?) {
                                if (desc == null) return
                                pc.setLocalDescription(object : SimpleSdpObserver() {
                                    override fun onSetSuccess() { limitBitrate() }
                                    override fun onSetFailure(p0: String?) {
                                        android.util.Log.e(TAG, "setLocalDescription fail: $p0")
                                    }
                                }, desc)
                                android.util.Log.i(TAG, "Answer bhej raha hu")
                                signaling?.send(JSONObject().apply {
                                    put("type", "answer"); put("from", "phone")
                                    put("sdp", JSONObject().apply {
                                        put("type", "answer"); put("sdp", desc.description)
                                    })
                                })
                            }
                            override fun onCreateFailure(p0: String?) {
                                android.util.Log.e(TAG, "createAnswer fail: $p0")
                            }
                        }, MediaConstraints())
                    }
                    override fun onSetFailure(p0: String?) {
                        android.util.Log.e(TAG, "setRemoteDescription fail: $p0")
                    }
                }, offer)
            }
            "candidate" -> {
                val c = payload.getJSONObject("candidate")
                val ic = IceCandidate(
                    c.optString("sdpMid", "0"),
                    c.getInt("sdpMLineIndex"),
                    c.getString("candidate")
                )
                val pc: PeerConnection?
                val ready: Boolean
                synchronized(pcLock) {
                    pc = peerConnection
                    ready = remoteSet
                    if (!ready) pendingCandidates.add(ic)
                }
                if (ready) pc?.addIceCandidate(ic)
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
        val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        try {
            audioManager.ringerMode =
                if (enable) AudioManager.RINGER_MODE_SILENT else AudioManager.RINGER_MODE_NORMAL
        } catch (_: SecurityException) {}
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
