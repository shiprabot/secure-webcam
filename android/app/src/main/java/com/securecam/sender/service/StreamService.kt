package com.securecam.sender.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import com.securecam.sender.MainActivity
import com.securecam.sender.PairInfo
import com.securecam.sender.Phase
import com.securecam.sender.Preset
import com.securecam.sender.R
import com.securecam.sender.Route
import com.securecam.sender.StreamState
import com.securecam.sender.data.SecureStore
import com.securecam.sender.formatKbps
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Foreground service (types camera | microphone | dataSync): owns the camera + WebRTC pipeline so
 * streaming survives the app being minimised or the screen turning off. Its notification shows the
 * connection status and has Switch camera / Disconnect actions.
 */
class StreamService : LifecycleService() {
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private val svcScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var notifJob: Job? = null
    private var sessionStarted = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_SWITCH_CAMERA -> {
                controller.value?.switchCamera()
                return START_NOT_STICKY
            }
        }

        if (!enterForeground()) {
            // Android refused a background camera/microphone start (typical right after boot).
            val store = SecureStore.get(this)
            lastMessage.value = "Android blocked starting the camera in the background. Open SecureCam to reconnect."
            ReconnectNotifier.show(this, pairAvailable = store.lastPair != null)
            stopSelf()
            return START_NOT_STICKY
        }

        if (controller.value == null && intent != null) {
            val pair = PairInfo(
                intent.getStringExtra(EXTRA_SERVER).orEmpty(),
                intent.getStringExtra(EXTRA_ROOM).orEmpty(),
                intent.getStringExtra(EXTRA_PIN).orEmpty(),
            )
            val preset = runCatching { Preset.valueOf(intent.getStringExtra(EXTRA_PRESET).orEmpty()) }
                .getOrDefault(Preset.P720_30)
            lastMessage.value = ""
            ReconnectNotifier.cancel(this)
            acquireLocks()
            val store = SecureStore.get(this)
            val c = StreamController(applicationContext, this)
            c.onJoined = { store.saveLastPair(pair) } // remembered only once the server accepted it
            c.onEnded = { msg ->
                lastMessage.value = msg
                stopSelf()
            }
            controller.value = c
            sessionStarted = true
            c.start(pair, preset)
            startNotificationUpdates(c)
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent): IBinder? = super.onBind(intent)

    override fun onDestroy() {
        notifJob?.cancel()
        svcScope.cancel()
        controller.value?.stop()
        // The room is destroyed when a session ends on purpose, so the stored pairing is dead too.
        if (sessionStarted) SecureStore.get(this).clearLastPair()
        controller.value = null
        wakeLock?.takeIf { it.isHeld }?.release()
        wifiLock?.takeIf { it.isHeld }?.release()
        super.onDestroy()
    }

    /** Promotes the service to the foreground. Returns false if Android refuses. */
    private fun enterForeground(): Boolean {
        var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        val first = runCatching {
            ServiceCompat.startForeground(this, NOTIF_ID, buildNotification(StreamState()), types)
        }
        if (first.isSuccess) return true
        // Still satisfy startForegroundService()'s "must call startForeground" contract before bailing out.
        runCatching {
            ServiceCompat.startForeground(
                this, NOTIF_ID, buildNotification(StreamState()), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        }
        return false
    }

    private fun acquireLocks() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "securecam:stream").apply { acquire(12 * 3600_000L) }
        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF
        wifiLock = wm.createWifiLock(mode, "securecam:wifi").apply { acquire() }
    }

    // ------------------------------------------------------------ notification
    private fun startNotificationUpdates(c: StreamController) {
        notifJob?.cancel()
        notifJob = svcScope.launch {
            var last: Pair<String, String>? = null
            while (isActive) {
                val s = c.state.value
                val text = describe(s)
                if (text != last) {
                    last = text
                    getSystemService(NotificationManager::class.java)?.notify(NOTIF_ID, buildNotification(s))
                }
                delay(1_500)
            }
        }
    }

    private fun describe(s: StreamState): Pair<String, String> = when (s.phase) {
        Phase.STREAMING -> {
            val route = when (s.route) {
                Route.LAN -> " (LAN)"
                Route.WAN, Route.RELAY -> " (WAN)"
                Route.UNKNOWN -> ""
            }
            val lat = if (s.latencyMs >= 0) "${s.latencyMs} ms" else "– ms"
            val cam = if (s.backCamera) "Rear camera" else "Front camera"
            val mute = if (s.muted) " · Muted" else ""
            "SecureCam · Connected$route" to "$lat · ${formatKbps(s.bitrateKbps)} · $cam$mute"
        }
        Phase.ENDED -> "SecureCam · Disconnected" to s.message
        else -> "SecureCam" to s.message.ifBlank { "Starting…" }
    }

    private fun buildNotification(s: StreamState): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Streaming", NotificationManager.IMPORTANCE_LOW))
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            flags,
        )
        val switch = PendingIntent.getService(
            this, 1, Intent(this, StreamService::class.java).setAction(ACTION_SWITCH_CAMERA), flags,
        )
        val stop = PendingIntent.getService(
            this, 2, Intent(this, StreamService::class.java).setAction(ACTION_STOP), flags,
        )
        val (title, text) = describe(s)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setColor(0xFF38BDF8.toInt())
            .setContentTitle(title)
            .setContentText(text)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(open)
            .addAction(0, "Switch camera", switch)
            .addAction(0, "Disconnect", stop)
            .build()
    }

    companion object {
        val controller = MutableStateFlow<StreamController?>(null)
        val lastMessage = MutableStateFlow("")

        private const val CHANNEL = "stream"
        private const val NOTIF_ID = 42
        private const val ACTION_STOP = "com.securecam.sender.STOP"
        private const val ACTION_SWITCH_CAMERA = "com.securecam.sender.SWITCH_CAMERA"
        private const val EXTRA_SERVER = "server"
        private const val EXTRA_ROOM = "room"
        private const val EXTRA_PIN = "pin"
        private const val EXTRA_PRESET = "preset"

        fun start(ctx: Context, pair: PairInfo, preset: Preset) {
            val i = Intent(ctx, StreamService::class.java)
                .putExtra(EXTRA_SERVER, pair.server)
                .putExtra(EXTRA_ROOM, pair.room)
                .putExtra(EXTRA_PIN, pair.pin)
                .putExtra(EXTRA_PRESET, preset.name)
            ContextCompat.startForegroundService(ctx, i)
        }

        fun stop(ctx: Context) {
            ctx.startService(Intent(ctx, StreamService::class.java).setAction(ACTION_STOP))
        }
    }
}
