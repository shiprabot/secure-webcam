package com.securecam.sender.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.securecam.sender.data.SecureStore

/**
 * Runs after the device has booted and been unlocked (encrypted storage is only readable then).
 * Honours the "Auto-start on device boot" and "Auto-reconnect to last paired PC" settings.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val store = SecureStore.get(context)
        if (!store.autoStartOnBoot) return

        val pair = store.lastPair
        if (store.autoReconnect && pair != null) {
            val started = runCatching { StreamService.start(context, pair, store.preset) }.isSuccess
            // If Android refuses a background camera start, StreamService falls back to the
            // same notification itself; this covers the case where startForegroundService() throws.
            if (!started) ReconnectNotifier.show(context, pairAvailable = true)
        } else {
            ReconnectNotifier.show(context, pairAvailable = false)
        }
    }
}
