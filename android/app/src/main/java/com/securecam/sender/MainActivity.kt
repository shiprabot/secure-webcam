package com.securecam.sender

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.securecam.sender.data.SecureStore
import com.securecam.sender.ui.AppRoot
import com.securecam.sender.ui.SecureCamTheme
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {
    private val deepLink = MutableStateFlow<String?>(null)
    private val reconnectRequest = MutableStateFlow(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        // Opening the Keystore-backed store can take a moment; warm it up off the main thread.
        Thread { runCatching { SecureStore.get(applicationContext) } }.start()
        handle(intent)
        setContent { SecureCamTheme { AppRoot(deepLink, reconnectRequest) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(i: Intent?) {
        deepLink.value = i?.dataString
        if (i?.getBooleanExtra(EXTRA_RECONNECT, false) == true) reconnectRequest.value = true
    }

    companion object {
        /** Set by the "Reconnect to your PC" notification. */
        const val EXTRA_RECONNECT = "com.securecam.sender.RECONNECT"
    }
}
