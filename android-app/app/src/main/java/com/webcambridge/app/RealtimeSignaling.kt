package com.webcambridge.app

import android.util.Log
import okhttp3.*
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Supabase Realtime "broadcast" ke through WebRTC signaling (offer/answer/ICE).
 * Phoenix channel protocol ka chhota hand-rolled client.
 * Logcat filter: tag = Signaling
 */
class RealtimeSignaling(
    private val deviceId: String,
    private val onSignal: (JSONObject) -> Unit
) {
    companion object { const val TAG = "Signaling" }

    private val client = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .build()
    private var ws: WebSocket? = null
    private val ref = AtomicInteger(1)
    private val topic = "realtime:device:$deviceId"
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private var heartbeatRunnable: Runnable? = null
    @Volatile private var closedByUser = false
    @Volatile private var joined = false

    fun connect() {
        closedByUser = false
        joined = false
        stopHeartbeat()
        try { ws?.cancel() } catch (_: Exception) {}

        val wsUrl = Config.SUPABASE_URL.replace("https://", "wss://") +
            "/realtime/v1/websocket?apikey=${Config.SUPABASE_ANON_KEY}&vsn=1.0.0"
        Log.i(TAG, "Connecting, topic=$topic")

        val request = Request.Builder().url(wsUrl).build()
        ws = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                Log.i(TAG, "WebSocket open, joining channel")
                val join = JSONObject().apply {
                    put("topic", topic)
                    put("event", "phx_join")
                    put("payload", JSONObject().apply {
                        put("config", JSONObject().apply {
                            put("broadcast", JSONObject().apply {
                                put("self", false); put("ack", false)
                            })
                            put("presence", JSONObject().apply { put("key", "") })
                            put("private", false)
                        })
                        val token = SessionStore.api?.accessToken
                        if (token != null) put("access_token", token)
                    })
                    put("ref", ref.getAndIncrement())
                }
                webSocket.send(join.toString())
                startHeartbeat(webSocket)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    val msg = JSONObject(text)
                    val event = msg.optString("event")
                    val msgTopic = msg.optString("topic")

                    when (event) {
                        "phx_reply" -> {
                            if (msgTopic == topic) {
                                val status = msg.optJSONObject("payload")?.optString("status")
                                if (status == "ok") {
                                    joined = true
                                    Log.i(TAG, "Channel JOINED ✅")
                                } else {
                                    Log.e(TAG, "Channel join FAIL: $text")
                                }
                            }
                        }
                        "phx_error", "phx_close" -> {
                            if (msgTopic == topic) {
                                Log.e(TAG, "Channel $event, reconnecting")
                                scheduleReconnect()
                            }
                        }
                        "broadcast" -> {
                            val payload = msg.optJSONObject("payload")
                            val bEvent = payload?.optString("event")
                            Log.i(TAG, "Broadcast received: event=$bEvent")
                            if (bEvent == "signal") {
                                val inner = payload.optJSONObject("payload")
                                if (inner != null) onSignal(inner)
                            }
                        }
                        "system", "presence_state", "presence_diff" -> {
                            Log.d(TAG, "Event $event: ${text.take(200)}")
                        }
                        else -> Log.d(TAG, "Event $event")
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Message parse error: ${e.message} | ${text.take(200)}")
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                Log.w(TAG, "WebSocket closed: $code $reason")
                if (ws === webSocket) scheduleReconnect()
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Log.e(TAG, "WebSocket failure: ${t.message}")
                if (ws === webSocket) scheduleReconnect()
            }
        })
    }

    private fun scheduleReconnect() {
        if (closedByUser) return
        joined = false
        stopHeartbeat()
        handler.postDelayed({ if (!closedByUser) connect() }, 3000)
    }

    private fun startHeartbeat(webSocket: WebSocket) {
        stopHeartbeat()
        val r = object : Runnable {
            override fun run() {
                if (ws !== webSocket) return
                webSocket.send(JSONObject().apply {
                    put("topic", "phoenix"); put("event", "heartbeat")
                    put("payload", JSONObject()); put("ref", ref.getAndIncrement())
                }.toString())
                handler.postDelayed(this, 25000)
            }
        }
        heartbeatRunnable = r
        handler.postDelayed(r, 25000)
    }

    private fun stopHeartbeat() {
        heartbeatRunnable?.let { handler.removeCallbacks(it) }
        heartbeatRunnable = null
    }

    fun send(payload: JSONObject) {
        Log.i(TAG, "Sending signal type=${payload.optString("type")} joined=$joined")
        ws?.send(JSONObject().apply {
            put("topic", topic)
            put("event", "broadcast")
            put("payload", JSONObject().apply {
                put("type", "broadcast"); put("event", "signal"); put("payload", payload)
            })
            put("ref", ref.getAndIncrement())
        }.toString())
    }

    fun close() {
        closedByUser = true
        stopHeartbeat()
        handler.removeCallbacksAndMessages(null)
        ws?.close(1000, "bye")
        ws = null
    }
}
