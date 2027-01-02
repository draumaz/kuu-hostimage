// SPDX-License-Identifier: GPL-3.0-only
@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalTextApi::class)

package dev.kuu.hostimage

import android.app.BroadcastOptions
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject
import java.util.Locale

// Same variable face and display axes as Pacepip.
private val flex = FontFamily(Font(R.font.google_sans_flex,
    variationSettings = FontVariation.Settings(
        FontVariation.Setting("wdth", 116f), FontVariation.Setting("wght", 735f),
        FontVariation.Setting("ROND", 100f), FontVariation.Setting("opsz", 32f))))
private val display = TextStyle(fontFamily = flex, letterSpacing = (-0.6).sp, fontFeatureSettings = "tnum")
private val palette @Composable get() = MaterialTheme.colorScheme

private data class Session(
    val state: String = "CHECKING",
    val ready: Boolean = false,
    val mode: String? = null,
    val bytes: Long = 0,
    val connected: Boolean = false,
    val waitingForHost: Boolean = false,
    val error: String? = null
) {
    val idle get() = state == "IDLE"
    val selectable get() = idle && ready
    companion object {
        fun parse(raw: String?): Session = runCatching {
            val json = JSONObject(requireNotNull(raw))
            require(json.getInt("api") == 1 && json.getBoolean("readOnly"))
            Session(json.getString("state"), json.getBoolean("available"),
                json.opt("mode") as? String, json.getLong("bytes"),
                connected = json.optBoolean("enumerated"), error = json.opt("error") as? String)
        }.getOrElse { Session("IDLE", error = "UNAVAILABLE") }
    }
}

class MainActivity : ComponentActivity() {
    private val handshake = InitialHandshake()
    private var session by mutableStateOf(Session())
    private var visible = false
    private var busy = false
    private var pending: String? = null
    private val handler = Handler(Looper.getMainLooper())
    private val refresh = Runnable { command("status") }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.setHideOverlayWindows(true)
        window.decorView.filterTouchesWhenObscured = true
        setContent { Home(session, ::command) }
    }

    override fun onResume() {
        super.onResume()
        visible = true
        command("status")
    }

    override fun onPause() {
        visible = false
        pending = null
        handler.removeCallbacks(refresh)
        super.onPause()
    }

    private fun command(op: String) {
        if (!visible || (op.startsWith("request ") && !hasWindowFocus())) return
        if (busy) {
            if (op != "status" && pending == null) pending = op
            return
        }
        busy = true
        handler.removeCallbacks(refresh)
        val request = Intent("$packageName.CONTROL").setPackage("android")
            .addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY)
            .putExtra("command", op)
        val options = BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle()
        sendOrderedBroadcast(request, null, options, object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                busy = false
                val current = Session.parse(resultData)
                if (op.startsWith("request ")) {
                    val picker = getResultExtras(false)
                    val callback = picker?.getBinder("callback")
                    if (callback != null) {
                        val launched = visible && hasWindowFocus() && !isFinishing && !isDestroyed &&
                            current.state == "PICKING" && op == "request ${picker.getString("mode")}" &&
                            runCatching {
                                startActivity(Intent(this@MainActivity, PickActivity::class.java)
                                    .putExtras(picker).putExtra("shareOnSelection", true))
                            }.isSuccess
                        // A late response must cancel only its own selection.
                        if (!launched) kotlin.concurrent.thread {
                            runCatching { applicationContext.respond(callback, -1)?.close() }
                        }
                    }
                }
                if (!visible) return
                session = current.copy(waitingForHost = handshake.waiting(
                    current.state == "ACTIVE", current.connected, SystemClock.elapsedRealtime()))
                val next = pending
                pending = null
                if (next != null && (next == "stop" || session.selectable)) command(next)
                else handler.postDelayed(refresh, if (session.idle) 3000L else 700L)
            }
        }, null, 0, null, null)
    }
}

@Composable
private fun Pane(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    Box(modifier, contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 560.dp).fillMaxWidth().safeDrawingPadding()
            .verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 32.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp), content = content)
    }
}

// Measure the full edge-to-edge window first. An app in split screen or on a
// folded Duo already has its own bounds and must not reserve another hinge.
@Composable
private fun ImageScreen(first: @Composable () -> Unit, second: @Composable () -> Unit) {
    val context = LocalContext.current
    MaterialExpressiveTheme(colorScheme = if (isSystemInDarkTheme()) dynamicDarkColorScheme(context)
        else dynamicLightColorScheme(context), motionScheme = MotionScheme.expressive()) {
        Surface(Modifier.fillMaxSize(), color = palette.surface) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val w = constraints.maxWidth
                val h = constraints.maxHeight
                val span = maxOf(w, h)
                if (android.os.Build.DEVICE == "duo" && minOf(w, h) == 1800 && (span == 2784 || span == 2700)) {
                    val gap = with(androidx.compose.ui.platform.LocalDensity.current) {
                        (span - 2700).toDp()
                    }
                    if (w > h) Row(Modifier.fillMaxSize()) {
                        Pane(Modifier.weight(1f).fillMaxHeight()) { first() }
                        Spacer(Modifier.width(gap))
                        Pane(Modifier.weight(1f).fillMaxHeight()) { second() }
                    } else Column(Modifier.fillMaxSize()) {
                        Pane(Modifier.weight(1f).fillMaxWidth()) { first() }
                        Spacer(Modifier.height(gap))
                        Pane(Modifier.weight(1f).fillMaxWidth()) { second() }
                    }
                } else Pane(Modifier.fillMaxSize()) { first(); second() }
            }
        }
    }
}

@Composable
private fun Heading(text: String, large: Boolean = false) {
    Text(text, Modifier.semantics { heading() }, style = display,
        fontSize = if (large) 44.sp else 22.sp, lineHeight = if (large) 49.sp else 28.sp)
}

@Composable
private fun Hero(icon: ImageVector, title: String, detail: String, error: Boolean = false,
    progress: Boolean = false) {
    Surface(Modifier.fillMaxWidth().animateContentSize(), shape = RoundedCornerShape(40.dp),
        color = if (error) palette.errorContainer else palette.primaryContainer) {
        Column(Modifier.padding(24.dp)) {
            Box(Modifier.size(68.dp).clip(MaterialShapes.Cookie9Sided.toShape())
                .background(if (error) palette.error else palette.primary), Alignment.Center) {
                Icon(icon, null, Modifier.size(34.dp), if (error) palette.onError else palette.onPrimary)
            }
            Spacer(Modifier.height(22.dp))
            Text(title, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = display, fontSize = 28.sp, lineHeight = 34.sp)
            Spacer(Modifier.height(8.dp))
            Text(detail, style = MaterialTheme.typography.bodyLarge)
            if (progress) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 20.dp))
        }
    }
}

@Composable
private fun Group(vararg items: Triple<ImageVector, String, String>) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        items.forEachIndexed { i, (icon, title, description) ->
            val top = if (i == 0) 30.dp else 7.dp
            val bottom = if (i == items.lastIndex) 30.dp else 7.dp
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(top, top, bottom, bottom))
                .background(palette.surfaceContainer).padding(18.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, null, Modifier.background(palette.secondaryContainer, CircleShape)
                    .padding(11.dp).size(22.dp), tint = palette.onSecondaryContainer)
                Column(Modifier.weight(1f).padding(start = 16.dp)) {
                    Text(title, style = display, fontSize = 17.sp, lineHeight = 23.sp)
                    Text(description, Modifier.padding(top = 3.dp),
                        style = MaterialTheme.typography.bodyMedium, color = palette.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun Action(title: String, icon: ImageVector, onClick: () -> Unit) {
    Button(onClick = onClick, modifier = Modifier.fillMaxWidth().heightIn(min = 62.dp),
        shapes = ButtonDefaults.shapes()) {
        Icon(icon, null)
        Spacer(Modifier.width(10.dp))
        Text(title, style = display, fontSize = 18.sp)
    }
}

private fun failure(error: String?) = when (error) {
    "NO_SPACE" -> "Free space for a copy of the image and at least 1 GiB extra."
    "CONTROLLER_ACCESS" -> "Android could not read the USB controller. Check for a Kuu update."
    "NO_LUN", "LUN_ACCESS" -> "Android could not access the USB disk slot. Check for a Kuu update."
    "POLICY_BLOCKED" -> "Unlock the owner profile and make sure USB data is allowed."
    "BUSY" -> "Finish or cancel the current share before starting another."
    "USB_IN_USE" -> "Another USB drive is active. Eject it before sharing this image."
    "USB_MODE" -> "In USB preferences, turn off tethering or other USB functions and select No data transfer."
    "USB_NOT_READY" -> "Wait a moment for USB to finish switching. If this continues, reconnect the data cable."
    "INVALID_IMAGE" -> "Check the image size and select a complete local file."
    "STAGE_FAILED", "COPY_TIMEOUT" -> "The image could not be copied. Check the file and free space."
    "INTERRUPTED", "USB_CHANGED" -> "The USB session changed. Select your image again."
    "USB_TIMEOUT", "USB_ERROR" -> "The connection ended. Check the cable and try again."
    else -> "Check the USB connection and try again."
}

@Composable
private fun Status(s: Session) {
    val amount = String.format(Locale.getDefault(), "%.1f MiB", s.bytes / 1048576.0)
    when (s.state) {
        "CHECKING" -> Hero(Icons.Rounded.Usb, "Checking USB", "Looking for the USB controller.")
        "PICKING" -> Hero(Icons.Rounded.FolderOpen, "Choosing an image", "Select a file on your device to continue.")
        "STAGING" -> Hero(Icons.Rounded.Storage, "Preparing image", "$amount copied. Keep your device unlocked.", progress = true)
        "SWITCHING", "ACTIVE" -> when {
            s.state == "SWITCHING" || s.waitingForHost ->
                Hero(Icons.Rounded.Cable, "Connecting", "Waiting for the computer to recognize the image.", progress = true)
            s.connected -> Hero(Icons.Rounded.Devices, "Connected", "$amount shared read-only.")
            else -> Hero(Icons.Rounded.Cable, "Ready to connect", "Connect a computer with a USB data cable.")
        }
        "RESTORING" -> Hero(Icons.Rounded.Eject, "Restoring USB", "Wait for your regular connection to return.", progress = true)
        "ERROR" -> Hero(Icons.Rounded.UsbOff, "Eject incomplete", "Release the drive on the computer and retry here.", true)
        else -> when {
            !s.ready -> Hero(Icons.Rounded.UsbOff, "USB unavailable", failure(s.error), true)
            s.error != null && s.error != "CANCELLED" -> Hero(Icons.Rounded.UsbOff, "Sharing stopped", failure(s.error), true)
            else -> Hero(Icons.Rounded.Usb, "Ready to share", "Turn your device into a read-only USB drive for a computer.")
        }
    }
}

@Composable
private fun Home(s: Session, command: (String) -> Unit) {
    var optical by rememberSaveable { mutableStateOf(false) }
    val cd = s.mode?.let { it == "cdrom" } ?: optical
    val haptic = LocalHapticFeedback.current
    ImageScreen(first = {
        Heading(stringResource(R.string.app_name), large = true)
        Status(s)
        if (s.state == "ACTIVE" || s.state == "STAGING") {
            Action(if (s.state == "ACTIVE") "Eject" else "Cancel copy", Icons.Rounded.Eject) { command("stop") }
        } else if (s.state == "ERROR") {
            Action("Retry USB restore", Icons.Rounded.Usb) { command("stop") }
        }
    }, second = {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Heading("Share as")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
                listOf(false, true).forEach { disc ->
                    ToggleButton(checked = cd == disc, enabled = s.idle, onCheckedChange = {
                        if (cd != disc) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            optical = disc
                        }
                    }, modifier = Modifier.weight(1f).heightIn(min = 56.dp)
                        .semantics { role = Role.RadioButton },
                        shapes = if (disc) ButtonGroupDefaults.connectedTrailingButtonShapes()
                            else ButtonGroupDefaults.connectedLeadingButtonShapes(),
                        contentPadding = PaddingValues(horizontal = 8.dp)) {
                        Icon(if (disc) Icons.Rounded.Album else Icons.Rounded.Usb, null, Modifier.size(21.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(if (disc) R.string.cdrom else R.string.disk), style = display, fontSize = 16.sp)
                    }
                }
            }
            Text(if (cd) "Choose an ISO up to 2,250 MiB from Downloads or internal storage."
                else "Choose a disk image or hybrid ISO up to 8 GiB from Downloads or internal storage.",
                Modifier.padding(horizontal = 10.dp), color = palette.onSurfaceVariant)
            if (s.selectable) Text(
                "Selecting a file shares the entire image read-only with the connected computer.",
                Modifier.padding(horizontal = 10.dp), color = palette.onSurface)
            if (s.selectable) Action("Choose image", Icons.Rounded.FolderOpen) {
                command(if (cd) "request cdrom" else "request disk")
            } else if (s.idle) Action("Check again", Icons.Rounded.Usb) { command("status") }
            else if (s.state == "SWITCHING" || s.state == "PICKING")
                Action("Cancel", Icons.Rounded.Eject) { command("stop") }
        }
        Group(
            Triple(Icons.Rounded.Shield, "Read-only", "The computer can read the whole image. Your other files stay private."),
            Triple(Icons.Rounded.ScreenLockPortrait, "Keep unlocked", "Locking the device stops sharing. Eject before unplugging."),
            Triple(Icons.Rounded.Storage, "Temporary copy", "Keep the size of the image plus 1 GiB free on your device.")
        )
    })
}

@Composable
internal fun ConfirmImage(name: String, size: Long, optical: Boolean, accept: () -> Unit, cancel: () -> Unit) {
    val mode = stringResource(if (optical) R.string.cdrom else R.string.disk)
    ImageScreen(first = {
        Heading(stringResource(R.string.app_name), large = true)
        Hero(if (optical) Icons.Rounded.Album else Icons.Rounded.Usb,
            stringResource(R.string.confirm, mode), stringResource(R.string.warning))
    }, second = {
        Group(Triple(Icons.Rounded.FolderOpen, "Selected image", name),
            Triple(Icons.Rounded.Storage, "Image size", String.format(Locale.getDefault(), "%,d bytes", size)))
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Action(stringResource(R.string.start), Icons.Rounded.Shield, accept)
            FilledTonalButton(onClick = cancel, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                shapes = ButtonDefaults.shapes()) {
                Text(stringResource(android.R.string.cancel), style = display, fontSize = 18.sp)
            }
        }
    })
}
