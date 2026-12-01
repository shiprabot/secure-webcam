package com.securecam.sender.service

import com.securecam.sender.StreamState
import org.json.JSONObject

/**
 * JSON protocol spoken over the WebRTC DataChannel named "control" (DTLS-encrypted, same
 * peer connection as the media).
 *
 *   PC -> phone   {"cmd":"switch_camera"} | {"cmd":"toggle_flash"} | {"cmd":"toggle_audio"}
 *                 {"cmd":"set_resolution","value":"720p"|"1080p"} | {"cmd":"reconnect"} | {"cmd":"disconnect"}
 *   phone -> PC   {"type":"status","activeCamera":"front"|"rear","flashOn":bool,"flashAvailable":bool,
 *                  "audioMuted":bool,"resolution":"720p"|"1080p","fps":int,"batteryLevel":int,
 *                  "charging":bool,"latencyMs":int,"bitrateKbps":int}
 */
object ControlProtocol {
    const val CHANNEL_LABEL = "control"
    const val MAX_MESSAGE_BYTES = 2048

    sealed class Command {
        object SwitchCamera : Command()
        object ToggleFlash : Command()
        object ToggleAudio : Command()
        data class SetResolution(val value: String) : Command()
        object Reconnect : Command()
        object Disconnect : Command()
    }

    /** Returns null for anything that is not a well-formed, known command. */
    fun parseCommand(text: String): Command? {
        if (text.length > MAX_MESSAGE_BYTES) return null
        val o = runCatching { JSONObject(text) }.getOrNull() ?: return null
        return when (o.optString("cmd")) {
            "switch_camera" -> Command.SwitchCamera
            "toggle_flash" -> Command.ToggleFlash
            "toggle_audio" -> Command.ToggleAudio
            "set_resolution" -> {
                val v = o.optString("value")
                if (v == "720p" || v == "1080p") Command.SetResolution(v) else null
            }
            "reconnect" -> Command.Reconnect
            "disconnect" -> Command.Disconnect
            else -> null
        }
    }

    fun statusJson(st: StreamState): String = JSONObject()
        .put("type", "status")
        .put("activeCamera", if (st.backCamera) "rear" else "front")
        .put("flashOn", st.torchOn)
        .put("flashAvailable", st.torchAvailable)
        .put("audioMuted", st.muted)
        .put("resolution", st.preset.quality)
        .put("fps", st.preset.fps)
        .put("batteryLevel", st.batteryLevel)
        .put("charging", st.charging)
        .put("latencyMs", st.latencyMs)
        .put("bitrateKbps", st.bitrateKbps)
        .toString()
}
