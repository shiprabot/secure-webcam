package com.securecam.sender.service

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.SystemClock
import androidx.camera.core.MeteringPoint
import androidx.camera.core.Preview
import androidx.lifecycle.LifecycleOwner
import com.securecam.sender.PairInfo
import com.securecam.sender.Phase
import com.securecam.sender.Preset
import com.securecam.sender.StreamState
import com.securecam.sender.camera.CameraController
import com.securecam.sender.net.SignalingClient
import com.securecam.sender.rtc.RtcManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import org.webrtc.PeerConnection

/** Glue between signaling, WebRTC, the camera and the PC's remote control. Lives inside StreamService. */
class StreamController(private val app: Context, owner: LifecycleOwner) {
    val state = MutableStateFlow(StreamState())
    var onEnded: ((String) -> Unit)? = null

    /** Fired once the signaling server accepted our Room ID + PIN (the pairing is valid). */
    var onJoined: (() -> Unit)? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val rtc = RtcManager(app, ::sendOffer, ::onPcState, ::onControlOpen, ::onControlMessage)
    private val camera = CameraController(
        app, owner,
        onFrame = { rtc.pushFrame(it) },
        onError = { msg -> scope.launch { end(msg) } },
    )
    private var signaling: SignalingClient? = null
    private var iceServers: List<PeerConnection.IceServer> = emptyList()
    private var peerPresent = false
    private var statsJob: Job? = null
    private var retryJob: Job? = null
    private var batteryJob: Job? = null
    private var syncJob: Job? = null
    private var stopped = false
    private var lastSwitchAt = 0L

    fun start(pair: PairInfo, preset: Preset) {
        state.update { it.copy(phase = Phase.CONNECTING, message = "Connecting to signaling server…", preset = preset) }
        camera.bind(back = true, preset = preset) { torch -> state.update { it.copy(torchAvailable = torch) } }
        startBatteryMonitor()
        startStatusSync()
        signaling = SignalingClient(pair.server, pair.room, pair.pin, scope) { m ->
            scope.launch { onSignal(m) }
        }.also { it.start() }
    }

    // ------------------------------------------------------------ signaling events
    private fun onSignal(m: JSONObject) {
        if (stopped) return
        when (m.optString("type")) {
            "joined" -> {
                onJoined?.invoke()
                iceServers = parseIce(m.optJSONArray("iceServers"))
                peerPresent = m.optBoolean("peerPresent")
                if (!peerPresent) set(Phase.WAITING, "Waiting for the PC receiver…")
                else if (!(state.value.phase == Phase.STREAMING && rtc.isConnected)) negotiate()
            }
            "peer-joined" -> { peerPresent = true; negotiate() }
            "peer-left" -> {
                peerPresent = false
                statsJob?.cancel()
                rtc.closePeer()
                set(Phase.WAITING, "PC disconnected — waiting for it to return…")
            }
            "signal" -> {
                val d = m.optJSONObject("data")
                if (d?.optString("kind") == "answer") rtc.setAnswer(d.optString("sdp"))
            }
            "_offline" -> if (state.value.phase != Phase.STREAMING) set(Phase.RECONNECTING, "Reconnecting to signaling…")
            "closed" -> end("Session closed (${m.optString("reason")})")
            "error" -> end(errorText(m.optString("code")))
        }
    }

    private fun negotiate() {
        set(Phase.NEGOTIATING, "Negotiating secure connection…")
        rtc.startNegotiation(iceServers, state.value.preset)
    }

    private fun sendOffer(sdp: String) {
        signaling?.send(
            JSONObject().put("type", "signal")
                .put("data", JSONObject().put("kind", "offer").put("sdp", sdp)),
        )
    }

    private fun onPcState(s: PeerConnection.PeerConnectionState) {
        scope.launch {
            when (s) {
                PeerConnection.PeerConnectionState.CONNECTED -> {
                    retryJob?.cancel()
                    set(Phase.STREAMING, "Streaming (DTLS-SRTP encrypted)")
                    startStats()
                }
                PeerConnection.PeerConnectionState.DISCONNECTED -> retry(5_000)
                PeerConnection.PeerConnectionState.FAILED -> retry(500)
                else -> {}
            }
        }
    }

    private fun retry(delayMs: Long) {
        retryJob?.cancel()
        retryJob = scope.launch {
            delay(delayMs)
            if (peerPresent && !rtc.isConnected && !stopped) negotiate()
        }
    }

    private fun startStats() {
        statsJob?.cancel()
        statsJob = scope.launch {
            while (isActive) {
                rtc.pollStats { s ->
                    scope.launch {
                        state.update { it.copy(route = s.route, bitrateKbps = s.kbps, latencyMs = s.rttMs) }
                    }
                }
                delay(1_000)
            }
        }
    }

    // ------------------------------------------------------------ remote control (DataChannel "control")
    private fun onControlOpen() {
        scope.launch { pushStatus() }
    }

    private fun onControlMessage(text: String) {
        val cmd = ControlProtocol.parseCommand(text) ?: return
        scope.launch { handle(cmd) }
    }

    private fun handle(cmd: ControlProtocol.Command) {
        if (stopped) return
        when (cmd) {
            ControlProtocol.Command.SwitchCamera -> switchCamera()
            ControlProtocol.Command.ToggleFlash -> toggleTorch()
            ControlProtocol.Command.ToggleAudio -> toggleMute()
            is ControlProtocol.Command.SetResolution -> {
                val next = Preset.forQuality(cmd.value, state.value.preset)
                if (next != null && next != state.value.preset) setPreset(next) else pushStatus()
            }
            ControlProtocol.Command.Reconnect -> reconnect()
            ControlProtocol.Command.Disconnect -> end("Disconnected from the PC")
        }
    }

    /** Sends the current settings to the PC so its buttons mirror the phone. */
    private fun pushStatus() {
        if (!stopped) rtc.sendControl(ControlProtocol.statusJson(state.value))
    }

    private fun startStatusSync() {
        syncJob?.cancel()
        syncJob = scope.launch {
            // Push immediately whenever a setting changes, from the phone or from the PC ...
            launch {
                state
                    .map { s -> listOf(s.backCamera, s.torchOn, s.torchAvailable, s.muted, s.preset, s.batteryLevel, s.charging) }
                    .distinctUntilChanged()
                    .collect { pushStatus() }
            }
            // ... plus a slow heartbeat that carries live latency / bitrate.
            while (isActive) {
                delay(5_000)
                pushStatus()
            }
        }
    }

    private fun startBatteryMonitor() {
        batteryJob?.cancel()
        batteryJob = scope.launch {
            while (isActive) {
                readBattery()
                delay(15_000)
            }
        }
    }

    private fun readBattery() {
        val i = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        val status = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val pct = if (level >= 0 && scale > 0) level * 100 / scale else -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        state.update { it.copy(batteryLevel = pct, charging = charging) }
    }

    /** Re-runs the WebRTC negotiation with the PC without touching signaling or the camera. */
    fun reconnect() {
        if (stopped) return
        statsJob?.cancel()
        retryJob?.cancel()
        if (peerPresent) negotiate()
    }

    // ------------------------------------------------------------ user controls
    fun attachPreview(sp: Preview.SurfaceProvider) = camera.attachPreview(sp)
    fun detachPreview() = camera.detachPreview()
    fun focus(p: MeteringPoint) = camera.focus(p)

    fun toggleTorch() {
        if (!state.value.torchAvailable) { pushStatus(); return }
        val on = !state.value.torchOn
        camera.setTorch(on)
        state.update { it.copy(torchOn = on) }
    }

    fun toggleMute() {
        val muted = !state.value.muted
        rtc.setMuted(muted)
        state.update { it.copy(muted = muted) }
    }

    /** Rebinds CameraX to the other lens. The WebRTC track and peer connection stay up, so the stream only pauses briefly. */
    fun switchCamera() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastSwitchAt < 800) return
        lastSwitchAt = now
        val back = !state.value.backCamera
        state.update { it.copy(backCamera = back, torchOn = false) }
        camera.bind(back, state.value.preset) { torch -> state.update { it.copy(torchAvailable = torch) } }
    }

    fun setPreset(p: Preset) {
        state.update { it.copy(preset = p, torchOn = false) }
        camera.bind(state.value.backCamera, p) { torch -> state.update { it.copy(torchAvailable = torch) } }
        rtc.applyBitrate(p)
    }

    // ------------------------------------------------------------ teardown
    private fun end(msg: String) {
        if (stopped) return
        set(Phase.ENDED, msg)
        onEnded?.invoke(msg)
    }

    fun stop() {
        if (stopped) return
        stopped = true
        statsJob?.cancel()
        retryJob?.cancel()
        batteryJob?.cancel()
        syncJob?.cancel()
        signaling?.bye()
        camera.release()
        rtc.release()
        scope.cancel()
    }

    private fun set(phase: Phase, msg: String) = state.update { it.copy(phase = phase, message = msg) }

    private fun parseIce(arr: JSONArray?): List<PeerConnection.IceServer> {
        val out = ArrayList<PeerConnection.IceServer>()
        if (arr == null) return out
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val urls = ArrayList<String>()
            when (val u = o.opt("urls")) {
                is JSONArray -> for (j in 0 until u.length()) urls.add(u.getString(j))
                is String -> urls.add(u)
            }
            if (urls.isEmpty()) continue
            val b = PeerConnection.IceServer.builder(urls)
            if (o.has("username")) b.setUsername(o.getString("username"))
            if (o.has("credential")) b.setPassword(o.getString("credential"))
            out.add(b.createIceServer())
        }
        return out
    }

    private fun errorText(code: String) = when (code) {
        "bad_pin" -> "Wrong PIN."
        "too_many_attempts" -> "Too many wrong PINs — the room was destroyed. Generate a new QR on the PC."
        "no_such_room" -> "Room not found. Is the PC receiver running with a fresh QR code?"
        "room_full" -> "This room already has a phone connected."
        else -> "Signaling error ($code)."
    }
}
