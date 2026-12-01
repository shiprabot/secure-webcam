package com.securecam.sender.rtc

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.camera.core.ImageProxy
import com.securecam.sender.Preset
import com.securecam.sender.Route
import com.securecam.sender.camera.YuvConverter
import com.securecam.sender.service.ControlProtocol
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RTCStats
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.VideoFrame
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max

data class LiveStats(val route: Route, val kbps: Int, val rttMs: Int)

/**
 * Owns the PeerConnectionFactory, the camera/mic tracks and one PeerConnection per negotiation.
 * Each PeerConnection also carries the "control" DataChannel (PC -> phone commands, phone -> PC status).
 * Callbacks arrive on WebRTC threads.
 */
class RtcManager(
    ctx: Context,
    private val onOffer: (String) -> Unit,
    private val onPcState: (PeerConnection.PeerConnectionState) -> Unit,
    private val onControlOpen: () -> Unit,
    private val onControlMessage: (String) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val eglBase = EglBase.create()
    private val factory: PeerConnectionFactory
    private val videoSource: org.webrtc.VideoSource
    private val videoTrack: org.webrtc.VideoTrack
    private val audioSource: org.webrtc.AudioSource
    private val audioTrack: org.webrtc.AudioTrack

    @Volatile private var pc: PeerConnection? = null
    @Volatile private var control: DataChannel? = null
    @Volatile private var gen = 0
    private var lastBytes = -1L
    private var lastTs = 0L
    private var lastKbps = 0
    private var capturerStarted = false

    val isConnected: Boolean
        get() = pc?.connectionState() == PeerConnection.PeerConnectionState.CONNECTED

    init {
        PeerConnectionFactory.initialize(
            PeerConnectionFactory.InitializationOptions.builder(ctx.applicationContext).createInitializationOptions(),
        )
        factory = PeerConnectionFactory.builder()
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(eglBase.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(eglBase.eglBaseContext))
            .createPeerConnectionFactory()
        videoSource = factory.createVideoSource(false)
        videoTrack = factory.createVideoTrack("video0", videoSource)
        audioSource = factory.createAudioSource(MediaConstraints())
        audioTrack = factory.createAudioTrack("audio0", audioSource)
    }

    // ------------------------------------------------------------ media in
    fun pushFrame(img: ImageProxy) {
        if (!capturerStarted) {
            videoSource.capturerObserver.onCapturerStarted(true)
            capturerStarted = true
        }
        val buffer = YuvConverter.toI420(img)
        val frame = VideoFrame(buffer, img.imageInfo.rotationDegrees, System.nanoTime())
        videoSource.capturerObserver.onFrameCaptured(frame)
        frame.release()
    }

    fun setMuted(muted: Boolean) {
        audioTrack.setEnabled(!muted)
    }

    // ------------------------------------------------------------ negotiation
    fun startNegotiation(iceServers: List<PeerConnection.IceServer>, preset: Preset) {
        closePeer()
        val myGen = ++gen
        val sent = AtomicBoolean(false)

        val cfg = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_ONCE
        }

        val observer = object : PeerConnection.Observer {
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {
                if (state == PeerConnection.IceGatheringState.COMPLETE) sendOffer(myGen, sent)
            }
            override fun onConnectionChange(state: PeerConnection.PeerConnectionState) {
                if (myGen == gen) onPcState(state)
            }
            override fun onSignalingChange(s: PeerConnection.SignalingState) {}
            override fun onIceConnectionChange(s: PeerConnection.IceConnectionState) {}
            override fun onIceConnectionReceivingChange(b: Boolean) {}
            override fun onIceCandidate(c: IceCandidate) {}
            override fun onIceCandidatesRemoved(c: Array<out IceCandidate>) {}
            override fun onAddStream(s: MediaStream) {}
            override fun onRemoveStream(s: MediaStream) {}
            override fun onDataChannel(d: DataChannel) {}
            override fun onRenegotiationNeeded() {}
        }

        val peer = factory.createPeerConnection(cfg, observer) ?: return
        pc = peer
        lastBytes = -1L
        // The data channel must exist before createOffer() so the SDP carries the SCTP section.
        peer.createDataChannel(ControlProtocol.CHANNEL_LABEL, DataChannel.Init().apply { ordered = true })
            ?.let { dc ->
                control = dc
                dc.registerObserver(object : DataChannel.Observer {
                    override fun onBufferedAmountChange(previousAmount: Long) {}
                    override fun onStateChange() {
                        if (myGen == gen && dc.state() == DataChannel.State.OPEN) onControlOpen()
                    }
                    override fun onMessage(buffer: DataChannel.Buffer) {
                        if (myGen != gen || buffer.binary) return
                        val n = buffer.data.remaining()
                        if (n <= 0 || n > ControlProtocol.MAX_MESSAGE_BYTES) return
                        val bytes = ByteArray(n)
                        buffer.data.get(bytes)
                        onControlMessage(String(bytes, Charsets.UTF_8))
                    }
                })
            }
        peer.addTrack(videoTrack, listOf("stream0"))
        peer.addTrack(audioTrack, listOf("stream0"))
        applyBitrate(preset)

        peer.createOffer(object : SimpleSdp() {
            override fun onCreateSuccess(desc: SessionDescription) {
                peer.setLocalDescription(object : SimpleSdp() {
                    override fun onSetSuccess() {
                        applyBitrate(preset)
                        // Non-trickle: wait for gathering (host + srflx + relay) then send one complete offer.
                        main.postDelayed({ sendOffer(myGen, sent) }, 3_000)
                    }
                }, desc)
            }
        }, MediaConstraints())
    }

    private fun sendOffer(myGen: Int, sent: AtomicBoolean) {
        if (myGen != gen || !sent.compareAndSet(false, true)) return
        pc?.localDescription?.description?.let(onOffer)
    }

    fun setAnswer(sdp: String) {
        pc?.setRemoteDescription(SimpleSdp(), SessionDescription(SessionDescription.Type.ANSWER, sdp))
    }

    fun applyBitrate(preset: Preset) {
        val sender = pc?.senders?.firstOrNull { it.track()?.kind() == "video" } ?: return
        val params = sender.parameters
        params.encodings.forEach {
            it.maxBitrateBps = preset.maxKbps * 1000
            it.minBitrateBps = preset.minKbps * 1000
            it.maxFramerate = preset.fps
        }
        sender.setParameters(params)
    }

    /** Sends one JSON text message on the control channel. Returns false when the channel is not open. */
    fun sendControl(json: String): Boolean {
        val dc = control ?: return false
        if (dc.state() != DataChannel.State.OPEN) return false
        return runCatching {
            dc.send(DataChannel.Buffer(ByteBuffer.wrap(json.toByteArray(Charsets.UTF_8)), false))
        }.getOrDefault(false)
    }

    fun closePeer() {
        gen++
        val oldChannel = control
        control = null
        runCatching {
            oldChannel?.unregisterObserver()
            oldChannel?.close()
            oldChannel?.dispose()
        }
        val old = pc
        pc = null
        old?.close()
        old?.dispose()
    }

    fun release() {
        closePeer()
        runCatching {
            videoTrack.dispose(); videoSource.dispose()
            audioTrack.dispose(); audioSource.dispose()
            factory.dispose(); eglBase.release()
        }
    }

    // ------------------------------------------------------------ stats
    fun pollStats(cb: (LiveStats) -> Unit) {
        val peer = pc ?: return
        peer.getStats { report ->
            val map = report.statsMap
            var bytes = -1L
            for (s in map.values) {
                if (s.type == "outbound-rtp" && s.members["kind"] == "video") {
                    bytes = (s.members["bytesSent"] as? Number)?.toLong() ?: bytes
                }
            }
            val selectedId = map.values.firstOrNull { it.type == "transport" }
                ?.members?.get("selectedCandidatePairId") as? String
            val pair = selectedId?.let { map[it] }
                ?: map.values.firstOrNull {
                    it.type == "candidate-pair" && it.members["nominated"] == true && it.members["state"] == "succeeded"
                }
            val rtt = ((pair?.members?.get("currentRoundTripTime") as? Number)?.toDouble()?.times(1000))?.toInt() ?: -1

            val now = SystemClock.elapsedRealtime()
            if (bytes >= 0 && lastBytes >= 0 && now > lastTs) {
                lastKbps = ((bytes - lastBytes) * 8 / (now - lastTs)).toInt() // bits/ms == kbit/s
            }
            lastBytes = bytes
            lastTs = now
            cb(LiveStats(classify(map, pair), max(lastKbps, 0), rtt))
        }
    }

    private fun classify(map: Map<String, RTCStats>, pair: RTCStats?): Route {
        if (pair == null) return Route.UNKNOWN
        val l = map[pair.members["localCandidateId"] as? String ?: ""]
        val r = map[pair.members["remoteCandidateId"] as? String ?: ""]
        if (l == null || r == null) return Route.UNKNOWN
        if (l.members["candidateType"] == "relay" || r.members["candidateType"] == "relay") return Route.RELAY
        val lip = (l.members["address"] ?: l.members["ip"]) as? String
        val rip = (r.members["address"] ?: r.members["ip"]) as? String
        return if (isPrivate(lip) && isPrivate(rip)) Route.LAN else Route.WAN
    }

    private fun isPrivate(ip: String?): Boolean {
        if (ip.isNullOrEmpty()) return false
        if (ip.endsWith(".local")) return true
        if (ip.contains(':')) {
            val x = ip.lowercase()
            return x == "::1" || x.startsWith("fc") || x.startsWith("fd") ||
                x.startsWith("fe8") || x.startsWith("fe9") || x.startsWith("fea") || x.startsWith("feb")
        }
        val p = ip.split('.').mapNotNull { it.toIntOrNull() }
        if (p.size != 4) return false
        return p[0] == 10 || (p[0] == 172 && p[1] in 16..31) || (p[0] == 192 && p[1] == 168) ||
            (p[0] == 169 && p[1] == 254) || p[0] == 127
    }

    open class SimpleSdp : SdpObserver {
        override fun onCreateSuccess(desc: SessionDescription) {}
        override fun onSetSuccess() {}
        override fun onCreateFailure(error: String?) {}
        override fun onSetFailure(error: String?) {}
    }
}
