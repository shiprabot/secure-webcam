package com.securecam.sender

import android.net.Uri
import java.util.Locale

enum class Preset(
    val label: String, val width: Int, val height: Int, val fps: Int,
    val maxKbps: Int, val minKbps: Int,
) {
    P720_30("720p · 30", 1280, 720, 30, 4_000, 1_000),
    P1080_30("1080p · 30", 1920, 1080, 30, 8_000, 2_500),
    P1080_60("1080p · 60", 1920, 1080, 60, 12_000, 4_000);

    /** Quality id used on the control channel: "720p" or "1080p". */
    val quality: String get() = if (height >= 1080) "1080p" else "720p"

    companion object {
        /** Resolves a remote `set_resolution` value. Keeps 60 fps when already on 1080p60. */
        fun forQuality(q: String, current: Preset): Preset? = when (q) {
            "720p" -> P720_30
            "1080p" -> if (current == P1080_60) P1080_60 else P1080_30
            else -> null
        }
    }
}

enum class Route(val label: String) {
    UNKNOWN("Connecting…"),
    LAN("Local Wi-Fi (LAN)"),
    WAN("Internet (WAN)"),
    RELAY("Internet (WAN, TURN relay)"),
}

enum class Phase { IDLE, CONNECTING, WAITING, NEGOTIATING, STREAMING, RECONNECTING, ENDED }

data class PairInfo(val server: String, val room: String, val pin: String)

data class StreamState(
    val phase: Phase = Phase.IDLE,
    val message: String = "",
    val route: Route = Route.UNKNOWN,
    val bitrateKbps: Int = 0,
    val latencyMs: Int = -1,
    val torchOn: Boolean = false,
    val torchAvailable: Boolean = false,
    val muted: Boolean = false,
    val backCamera: Boolean = true,
    val preset: Preset = Preset.P720_30,
    val batteryLevel: Int = -1,
    val charging: Boolean = false,
)

fun formatKbps(kbps: Int): String =
    if (kbps >= 1000) String.format(Locale.US, "%.1f Mbps", kbps / 1000.0) else "$kbps kbps"

object PairParser {
    private val ROOM = Regex("^[A-Za-z0-9_-]{22,64}$")
    private val PIN = Regex("^\\d{6}$")

    /** Only TLS WebSockets are accepted. */
    fun normalizeServer(raw: String): String? {
        var s = raw.trim().trimEnd('/')
        if (s.startsWith("https://", ignoreCase = true)) s = "wss://" + s.substring(8)
        return if (s.startsWith("wss://", ignoreCase = true) && s.length > 8) s else null
    }

    fun fromFields(server: String, room: String, pin: String): PairInfo? {
        val srv = normalizeServer(server) ?: return null
        val r = room.trim()
        val p = pin.trim()
        return if (ROOM.matches(r) && PIN.matches(p)) PairInfo(srv, r, p) else null
    }

    fun parse(raw: String): PairInfo? {
        val u = runCatching { Uri.parse(raw.trim()) }.getOrNull() ?: return null
        if (u.scheme != "securecam" || u.host != "pair") return null
        return fromFields(
            u.getQueryParameter("s") ?: return null,
            u.getQueryParameter("r") ?: return null,
            u.getQueryParameter("p") ?: return null,
        )
    }
}
