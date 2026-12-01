package com.securecam.sender.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.securecam.sender.PairInfo
import com.securecam.sender.Preset

/**
 * App settings plus the last paired room, kept in EncryptedSharedPreferences
 * (AES-256-GCM values, AES-256-SIV keys, master key in the Android Keystore).
 *
 * If the Keystore is unusable the settings fall back to plain preferences, but the pairing
 * (Room ID + PIN) is then never persisted.
 */
class SecureStore private constructor(
    private val prefs: SharedPreferences,
    private val encrypted: Boolean,
) {
    var autoStartOnBoot: Boolean
        get() = prefs.getBoolean(K_BOOT, false)
        set(v) = prefs.edit().putBoolean(K_BOOT, v).apply()

    var autoReconnect: Boolean
        get() = prefs.getBoolean(K_RECONNECT, false)
        set(v) = prefs.edit().putBoolean(K_RECONNECT, v).apply()

    var preset: Preset
        get() = runCatching { Preset.valueOf(prefs.getString(K_PRESET, "").orEmpty()) }
            .getOrDefault(Preset.P720_30)
        set(v) = prefs.edit().putString(K_PRESET, v.name).apply()

    val lastPair: PairInfo?
        get() {
            if (!encrypted) return null
            val s = prefs.getString(K_SERVER, null)
            val r = prefs.getString(K_ROOM, null)
            val p = prefs.getString(K_PIN, null)
            return if (s.isNullOrEmpty() || r.isNullOrEmpty() || p.isNullOrEmpty()) null else PairInfo(s, r, p)
        }

    fun saveLastPair(pair: PairInfo) {
        if (!encrypted) return
        prefs.edit()
            .putString(K_SERVER, pair.server)
            .putString(K_ROOM, pair.room)
            .putString(K_PIN, pair.pin)
            .apply()
    }

    fun clearLastPair() {
        prefs.edit().remove(K_SERVER).remove(K_ROOM).remove(K_PIN).apply()
    }

    companion object {
        private const val FILE = "securecam_secure_prefs"
        private const val FILE_PLAIN = "securecam_plain_prefs"
        private const val K_BOOT = "auto_start_on_boot"
        private const val K_RECONNECT = "auto_reconnect"
        private const val K_PRESET = "preset"
        private const val K_SERVER = "last_server"
        private const val K_ROOM = "last_room"
        private const val K_PIN = "last_pin"

        @Volatile private var instance: SecureStore? = null

        fun get(context: Context): SecureStore =
            instance ?: synchronized(this) {
                instance ?: open(context.applicationContext).also { instance = it }
            }

        private fun open(ctx: Context): SecureStore {
            fun create(): SharedPreferences {
                val key = MasterKey.Builder(ctx)
                    .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                    .build()
                return EncryptedSharedPreferences.create(
                    ctx, FILE, key,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
                )
            }
            return try {
                SecureStore(create(), true)
            } catch (first: Exception) {
                // Keystore entry invalidated (lock-screen reset, restored device...): the old
                // file is unreadable, so discard it and start clean.
                runCatching { ctx.deleteSharedPreferences(FILE) }
                try {
                    SecureStore(create(), true)
                } catch (second: Exception) {
                    SecureStore(ctx.getSharedPreferences(FILE_PLAIN, Context.MODE_PRIVATE), false)
                }
            }
        }
    }
}
