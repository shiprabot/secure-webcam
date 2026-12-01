package com.securecam.sender.net

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** WSS signaling with automatic reconnect. Events are delivered on an OkHttp thread. */
class SignalingClient(
    private val server: String,
    private val room: String,
    private val pin: String,
    private val scope: CoroutineScope,
    private val onEvent: (JSONObject) -> Unit,
) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)
        .build()

    @Volatile private var ws: WebSocket? = null
    @Volatile private var stopped = false
    @Volatile private var backoff = 1_000L
    private var job: Job? = null

    fun start() {
        job = scope.launch(Dispatchers.IO) {
            while (isActive && !stopped) {
                val finished = CompletableDeferred<Boolean>() // true => terminal, do not reconnect
                val request = Request.Builder().url("$server/ws/$room").build()
                val socket = http.newWebSocket(request, object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        webSocket.send(JSONObject().put("type", "join").put("pin", pin).toString())
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        val m = runCatching { JSONObject(text) }.getOrNull() ?: return
                        backoff = 1_000L
                        onEvent(m)
                        val type = m.optString("type")
                        if (type == "closed" || (type == "error" && m.optString("code") in FATAL)) {
                            finished.complete(true)
                        }
                    }

                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        finished.complete(false)
                    }

                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        finished.complete(response?.code == 410)
                    }
                })
                ws = socket
                val heartbeat = launch {
                    while (isActive) {
                        delay(15_000)
                        socket.send("{\"type\":\"ping\"}")
                    }
                }
                val terminal = finished.await()
                heartbeat.cancel()
                ws = null
                runCatching { socket.close(1000, null) }
                if (terminal || stopped) break
                onEvent(JSONObject().put("type", "_offline"))
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(10_000L)
            }
        }
    }

    fun send(obj: JSONObject) {
        ws?.send(obj.toString())
    }

    /** Tells the server to destroy the room, then disconnects. */
    fun bye() {
        ws?.send("{\"type\":\"bye\"}")
        stop()
    }

    fun stop() {
        stopped = true
        ws?.close(1000, "bye") // queued after any pending message
        job?.cancel()
    }

    private companion object {
        val FATAL = setOf(
            "bad_pin", "bad_pin_format", "too_many_attempts", "no_such_room",
            "room_full", "bad_request", "auth_timeout",
        )
    }
}
