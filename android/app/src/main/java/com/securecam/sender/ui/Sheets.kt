package com.securecam.sender.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.securecam.sender.BuildConfig
import com.securecam.sender.PairInfo
import com.securecam.sender.PairParser
import com.securecam.sender.Preset
import com.securecam.sender.data.SecureStore

// ------------------------------------------------------------------ shared chrome
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppSheet(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = state,
        containerColor = Brand.Card,
        contentColor = Brand.TextHi,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            content = content,
        )
    }
}

@Composable
private fun SheetTitle(title: String, subtitle: String? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, color = Brand.TextHi, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        if (subtitle != null) Text(subtitle, color = Brand.TextLo, fontSize = 14.sp)
    }
}

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = Brand.TextHi,
    unfocusedTextColor = Brand.TextHi,
    focusedBorderColor = Brand.Cyan,
    unfocusedBorderColor = Brand.Stroke,
    focusedLabelColor = Brand.Cyan,
    unfocusedLabelColor = Brand.TextLo,
    cursorColor = Brand.Cyan,
)

// ------------------------------------------------------------------ QR scan
@Composable
fun ScanSheet(onResult: (String) -> Unit, onDismiss: () -> Unit) {
    AppSheet(onDismiss) {
        SheetTitle("Scan the QR code", "Point the camera at the code shown in the SecureCam app on your PC.")
        val frame = RoundedCornerShape(24.dp)
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(frame)
                .background(Color.Black)
                .border(2.dp, Brand.Cyan.copy(alpha = 0.6f), frame),
        ) {
            QrScannerView(Modifier.fillMaxSize(), onResult)
        }
        GhostButton("Cancel", onDismiss, Modifier.fillMaxWidth())
    }
}

// ------------------------------------------------------------------ manual pairing
@Composable
fun PairSheet(
    prefill: PairInfo?,
    preset: Preset,
    onPreset: (Preset) -> Unit,
    error: String?,
    onConnect: (PairInfo) -> Unit,
    onInvalid: () -> Unit,
    onDismiss: () -> Unit,
) {
    var server by remember(prefill) { mutableStateOf(prefill?.server ?: BuildConfig.DEFAULT_SIGNALING_URL) }
    var room by remember(prefill) { mutableStateOf(prefill?.room ?: "") }
    var pin by remember(prefill) { mutableStateOf(prefill?.pin ?: "") }

    AppSheet(onDismiss) {
        SheetTitle("Pairing details", "Enter the values shown in the pairing window on your PC.")
        OutlinedTextField(
            server, { server = it },
            label = { Text("Signaling server (wss://…)") },
            singleLine = true, colors = fieldColors(), shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            room, { room = it },
            label = { Text("Room ID") },
            singleLine = true, colors = fieldColors(), shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            pin, { pin = it.filter(Char::isDigit).take(6) },
            label = { Text("6-digit PIN") },
            singleLine = true, colors = fieldColors(), shape = RoundedCornerShape(14.dp),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            modifier = Modifier.fillMaxWidth(),
        )
        SectionLabel("Video quality")
        QualityChips(preset, onPreset)
        if (error != null) Text(error, color = Brand.Amber, fontSize = 13.sp)
        PrimaryButton(
            "Connect",
            onClick = { PairParser.fromFields(server, room, pin)?.let(onConnect) ?: onInvalid() },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

// ------------------------------------------------------------------ settings
object BatteryOpt {
    fun isIgnoring(ctx: Context): Boolean =
        (ctx.getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(ctx.packageName)

    /** One-tap system prompt; falls back to the general battery-optimisation list on devices that block it. */
    @SuppressLint("BatteryLife")
    fun request(ctx: Context) {
        try {
            ctx.startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                    .setData(Uri.parse("package:${ctx.packageName}")),
            )
        } catch (e: Exception) {
            runCatching { ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        }
    }
}

/** Re-reads the battery-optimisation state every time the app returns to the foreground. */
@Composable
private fun rememberIgnoringBatteryOptimizations(): State<Boolean> {
    val ctx = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val state = remember { mutableStateOf(BatteryOpt.isIgnoring(ctx)) }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) state.value = BatteryOpt.isIgnoring(ctx)
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    return state
}

@Composable
fun SettingsSheet(
    store: SecureStore,
    preset: Preset,
    onPreset: (Preset) -> Unit,
    streaming: Boolean,
    onDisconnect: () -> Unit,
    onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    val ignoring by rememberIgnoringBatteryOptimizations()
    var boot by remember { mutableStateOf(store.autoStartOnBoot) }
    var reconnect by remember { mutableStateOf(store.autoReconnect) }

    AppSheet(onDismiss) {
        SheetTitle("Settings")

        SectionLabel("Video quality")
        QualityChips(preset, onPreset)

        SectionLabel("Background")
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(Brand.Bg)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Unrestricted battery use", color = Brand.TextHi, fontWeight = FontWeight.Medium, fontSize = 15.sp)
                Text(
                    if (ignoring) "Allowed — streaming keeps running with the screen off."
                    else "Recommended: stops Android pausing the stream when SecureCam is minimised.",
                    color = if (ignoring) Brand.Emerald else Brand.TextLo,
                    fontSize = 12.sp,
                )
            }
            Spacer(Modifier.width(12.dp))
            if (ignoring) {
                Box(Modifier.size(10.dp).background(Brand.Emerald, CircleShape))
            } else {
                PrimaryButton("Allow", onClick = { BatteryOpt.request(ctx) }, modifier = Modifier.height(40.dp))
            }
        }

        SectionLabel("Startup")
        SwitchRow(
            "Auto-start on device boot",
            "Android only lets apps open the camera while you are using them, so after a restart you may get a one-tap notification.",
            boot,
            { boot = it; store.autoStartOnBoot = it },
        )
        SwitchRow(
            "Auto-reconnect to last paired PC",
            "Reuses the last Room ID and PIN (kept encrypted) while that PC session is still open.",
            reconnect,
            { reconnect = it; store.autoReconnect = it },
        )

        if (streaming) {
            PrimaryButton(
                "Disconnect & destroy session",
                onClick = onDisconnect,
                modifier = Modifier.fillMaxWidth(),
                container = Brand.Red,
                content = Color.White,
            )
        }
        Text(
            "Video and audio are end-to-end encrypted (DTLS-SRTP). The PC control channel uses the same encrypted connection.",
            color = Brand.TextLo,
            fontSize = 12.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
