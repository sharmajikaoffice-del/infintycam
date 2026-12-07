package com.webcambridge.app

import okhttp3.*
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicInteger

/**
 * Supabase Realtime ka "broadcast" feature hi WebRTC signaling (offer/answer/
 * ICE candidates) bhejne ke liye use hota hai. Ye chhota hand-rolled client
 * hai (Phoenix channel protocol), taaki koi bhaari SDK na laani pade.
 */
class RealtimeSignaling(
    private val deviceId: String,
    private val onSignal: (JSONObject) -> Unit
) {
    private var ws: WebSocket? = null
    private val ref = AtomicInteger(1)
    private val topic = "realtime:device:$deviceId"
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private var heartbeatRunnable: Runnable? = null

    fun connect() {
        val client = OkHttpClient()
        val wsUrl = Config.SUPABASE_URL.replace("https://", "wss://") +
            "/realtime/v1/websocket?apikey=${Config.SUPABASE_ANON_KEY}&vsn=1.0.0"

        val request = Request.Builder().url(wsUrl).build()
        ws = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val join = JSONObject().apply {
                    put("topic", topic)
                    put("event", "phx_join")
                    put("payload", JSONObject().apply {
                        put("config", JSONObject().apply {
                            put("broadcast", JSONObject().apply {
                                put("self", false); put("ack", false)
                            })
                        })
                    })
                    put("ref", ref.getAndIncrement())
                }
                webSocket.send(join.toString())
                startHeartbeat(webSocket)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val msg = JSONObject(text)
                if (msg.optString("event") == "broadcast") {
                    val payload = msg.optJSONObject("payload")
                    if (payload?.optString("event") == "signal") {
                        onSignal(payload.getJSONObject("payload"))
                    }
                }
            }
        })
    }

    private fun startHeartbeat(webSocket: WebSocket) {
        heartbeatRunnable = object : Runnable {
            override fun run() {
                webSocket.send(JSONObject().apply {
                    put("topic", "phoenix"); put("event", "heartbeat")
                    put("payload", JSONObject()); put("ref", ref.getAndIncrement())
                }.toString())
                handler.postDelayed(this, 25000)
            }
        }
        handler.postDelayed(heartbeatRunnable!!, 25000)
    }

    fun send(payload: JSONObject) {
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
        heartbeatRunnable?.let { handler.removeCallbacks(it) }
        ws?.close(1000, "bye")
        ws = null
    }
}
