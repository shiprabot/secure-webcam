package com.securecam.sender.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.securecam.sender.PairInfo
import com.securecam.sender.PairParser
import com.securecam.sender.R
import com.securecam.sender.StreamState
import com.securecam.sender.data.SecureStore
import com.securecam.sender.service.StreamController
import com.securecam.sender.service.StreamService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

private val IDLE_STATE: StateFlow<StreamState> = MutableStateFlow(StreamState())

@Composable
fun AppRoot(deepLink: StateFlow<String?>, reconnectRequest: MutableStateFlow<Boolean>) {
    val ctx = LocalContext.current
    val store = remember { SecureStore.get(ctx) }
    val controller by StreamService.controller.collectAsStateWithLifecycle()
    val lastMessage by StreamService.lastMessage.collectAsStateWithLifecycle()
    val link by deepLink.collectAsStateWithLifecycle()
    val reconnectFlag by reconnectRequest.collectAsStateWithLifecycle()

    var preset by remember { mutableStateOf(store.preset) }
    var pending by remember { mutableStateOf<PairInfo?>(null) }
    var confirm by remember { mutableStateOf<PairInfo?>(null) }
    var prefill by remember { mutableStateOf<PairInfo?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var showScan by remember { mutableStateOf(false) }
    var showManual by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var lastPair by remember { mutableStateOf(store.lastPair) }

    val c = controller
    val live by (c?.state ?: IDLE_STATE).collectAsStateWithLifecycle()
    val shownPreset = if (c != null) live.preset else preset

    val streamPerms = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        val pair = pending
        pending = null
        if (pair != null && res[Manifest.permission.CAMERA] == true) {
            StreamService.start(ctx, pair, preset)
        } else {
            error = "Camera permission is required to stream."
        }
    }
    val scanPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) showScan = true else error = "Camera permission is required to scan the QR code."
    }

    fun begin(pair: PairInfo) {
        error = null
        pending = pair
        val perms = mutableListOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) perms += Manifest.permission.POST_NOTIFICATIONS
        streamPerms.launch(perms.toTypedArray())
    }

    fun changePreset(p: com.securecam.sender.Preset) {
        preset = p
        store.preset = p
        controller?.setPreset(p)
    }

    // A securecam://pair link opens the pairing sheet pre-filled (it never starts the camera by itself).
    LaunchedEffect(link) {
        link?.let { PairParser.parse(it) }?.let {
            prefill = it
            showManual = true
        }
    }

    // Auto-reconnect: when the toggle is on, or when the user tapped the "Reconnect" notification.
    var autoTried by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(reconnectFlag) {
        val pair = store.lastPair
        val auto = !autoTried && store.autoReconnect && link == null
        if (controller == null && pair != null && (reconnectFlag || auto)) begin(pair)
        autoTried = true
        if (reconnectFlag) reconnectRequest.value = false
    }

    // The stored pairing changes as sessions start and end.
    LaunchedEffect(controller, lastMessage) { lastPair = store.lastPair }

    Box(Modifier.fillMaxSize().background(Brand.Bg)) {
        if (c != null) {
            StreamScreen(c, onSettings = { showSettings = true })
        } else {
            HomeScreen(
                message = error ?: lastMessage.ifBlank { null },
                lastPair = lastPair,
                onScan = { error = null; scanPerm.launch(Manifest.permission.CAMERA) },
                onManual = { error = null; prefill = null; showManual = true },
                onReconnect = { lastPair?.let { begin(it) } },
                onSettings = { showSettings = true },
            )
        }
    }

    if (c == null && showScan) {
        ScanSheet(
            onResult = { raw ->
                showScan = false
                val pair = PairParser.parse(raw)
                if (pair == null) error = "That is not a SecureCam QR code." else confirm = pair
            },
            onDismiss = { showScan = false },
        )
    }
    if (c == null && showManual) {
        PairSheet(
            prefill = prefill,
            preset = shownPreset,
            onPreset = ::changePreset,
            error = error,
            onConnect = { showManual = false; begin(it) },
            onInvalid = { error = "Check the server (wss://…), Room ID and 6-digit PIN." },
            onDismiss = { showManual = false },
        )
    }
    if (showSettings) {
        SettingsSheet(
            store = store,
            preset = shownPreset,
            onPreset = ::changePreset,
            streaming = c != null,
            onDisconnect = { showSettings = false; StreamService.stop(ctx) },
            onDismiss = { showSettings = false },
        )
    }
    confirm?.let { pair ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            containerColor = Brand.Card,
            titleContentColor = Brand.TextHi,
            textContentColor = Brand.TextLo,
            title = { Text("Start streaming?") },
            text = { Text("Your camera and microphone will be sent, end-to-end encrypted, to the PC you paired with.") },
            confirmButton = {
                TextButton(onClick = { confirm = null; begin(pair) }) { Text("Start", color = Brand.Cyan) }
            },
            dismissButton = {
                TextButton(onClick = { confirm = null }) { Text("Cancel", color = Brand.TextLo) }
            },
        )
    }
}

// ------------------------------------------------------------------ home
@Composable
fun HomeScreen(
    message: String?,
    lastPair: PairInfo?,
    onScan: () -> Unit,
    onManual: () -> Unit,
    onReconnect: () -> Unit,
    onSettings: () -> Unit,
) {
    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xFF111B33), Brand.Bg))),
    ) {
        RoundIconButton(
            R.drawable.ic_settings, "Settings", onSettings,
            Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(16.dp),
        )
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Image(
                painterResource(R.drawable.brand_logo),
                contentDescription = null,
                modifier = Modifier.size(112.dp).clip(RoundedCornerShape(28.dp)),
            )
            Spacer(Modifier.height(20.dp))
            Text("SecureCam", color = Brand.TextHi, fontSize = 30.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Text(
                "Turn this phone into an encrypted webcam for your PC.",
                color = Brand.TextLo, fontSize = 15.sp, textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(28.dp))
            if (message != null) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Brand.Amber.copy(alpha = 0.14f))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                ) { Text(message, color = Brand.Amber, fontSize = 13.sp) }
                Spacer(Modifier.height(16.dp))
            }
            PrimaryButton("Scan QR from PC", onScan, Modifier.fillMaxWidth())
            Spacer(Modifier.height(12.dp))
            GhostButton("Enter pairing details", onManual, Modifier.fillMaxWidth())
            if (lastPair != null) {
                Spacer(Modifier.height(12.dp))
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(Brand.Card)
                        .clickable(onClick = onReconnect)
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Reconnect to last PC", color = Brand.TextHi, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                        Text(
                            lastPair.server.removePrefix("wss://").substringBefore('/'),
                            color = Brand.TextLo, fontSize = 12.sp, maxLines = 1,
                        )
                    }
                    Text("Connect", color = Brand.Cyan, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                }
            }
        }
    }
}

// ------------------------------------------------------------------ streaming
@Composable
fun StreamScreen(c: StreamController, onSettings: () -> Unit) {
    val ctx = LocalContext.current
    val st by c.state.collectAsStateWithLifecycle()
    val previewView = remember {
        PreviewView(ctx).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
    }
    DisposableEffect(previewView) {
        c.attachPreview(previewView.surfaceProvider)
        onDispose { c.detachPreview() }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            factory = { previewView },
            modifier = Modifier.fillMaxSize().pointerInput(Unit) {
                detectTapGestures { o -> c.focus(previewView.meteringPointFactory.createPoint(o.x, o.y)) } // tap-to-focus
            },
        )
        Box(
            Modifier.fillMaxWidth().height(150.dp).align(Alignment.TopCenter)
                .background(Brush.verticalGradient(listOf(Color(0xB3000000), Color.Transparent))),
        )
        Box(
            Modifier.fillMaxWidth().height(210.dp).align(Alignment.BottomCenter)
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xB3000000)))),
        )

        // Floating status pill + disconnect
        Row(
            Modifier.align(Alignment.TopStart).fillMaxWidth().statusBarsPadding().padding(12.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            StatusPill(st, Modifier.weight(1f))
            RoundIconButton(R.drawable.ic_power, "Disconnect", onClick = { StreamService.stop(ctx) }, danger = true)
        }

        // Floating translucent control bar
        Row(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(16.dp)
                .glass(RoundedCornerShape(32.dp))
                .padding(horizontal = 8.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            ControlButton(
                R.drawable.ic_switch_camera,
                if (st.backCamera) "Front" else "Rear",
                onClick = { c.switchCamera() },
            )
            ControlButton(
                R.drawable.ic_flash, "Torch",
                onClick = { c.toggleTorch() },
                active = st.torchOn, enabled = st.torchAvailable,
            )
            ControlButton(
                if (st.muted) R.drawable.ic_mic_off else R.drawable.ic_mic,
                if (st.muted) "Unmute" else "Mute",
                onClick = { c.toggleMute() },
                active = st.muted, activeColor = Brand.Red, activeContent = Color.White,
            )
            ControlButton(R.drawable.ic_settings, "Settings", onClick = onSettings)
        }
    }
}
