package app.swipemute

import android.Manifest
import android.content.Intent
import androidx.core.net.toUri
import android.provider.Settings
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        EventLog.load(this)
        setContent {
            val colors = if (isSystemInDarkTheme()) dynamicDarkColorScheme(this) else dynamicLightColorScheme(this)
            MaterialTheme(colorScheme = colors) {
                Surface(Modifier.fillMaxSize()) { Screen() }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // The overlay permission is granted in the system settings: read it again on the way back.
        BubbleSettings.refresh(this)
    }

    @Composable
    private fun Screen() {
        val running by ListenerService.running.collectAsState()
        val muted by ListenerService.micMuted.collectAsState()
        val inCall by ListenerService.inCall.collectAsState()
        val lines by EventLog.lines.collectAsState()
        var showAll by rememberSaveable { mutableStateOf(false) }
        val highlights = remember(lines, showAll) { if (showAll) emptyList() else Highlight.fromLog(lines).asReversed() }
        val service = remember { Intent(this, ListenerService::class.java) }
        val askPermissions = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions()
        ) { granted ->
            // The connectedDevice service type needs the Bluetooth permission; notifications are optional.
            if (granted[Manifest.permission.BLUETOOTH_CONNECT] == true) startForegroundService(service)
            else Toast.makeText(this, R.string.permission_needed, Toast.LENGTH_LONG).show()
        }

        LazyColumn(
            Modifier.safeDrawingPadding(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { Header() }
            item { StatusCard(running, muted, inCall) }
            item {
                SwitchCard(R.string.listen_title, if (running) R.string.listen_on else R.string.listen_off, running, { on ->
                    if (on) askPermissions.launch(
                        arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.POST_NOTIFICATIONS)
                    ) else stopService(service)
                })
            }
            item { BubbleCard() }
            item { ButtonCard() }
            item { HowCard() }
            item {
                Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.activity_title),
                        Modifier.weight(1f),
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.titleSmall,
                    )
                    FilterChip(showAll, { showAll = !showAll }, { Text(stringResource(R.string.activity_all)) })
                }
            }
            if (showAll) {
                items(lines.asReversed()) { line ->
                    Text(line, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                }
            } else {
                if (highlights.isEmpty()) item {
                    Text(stringResource(R.string.activity_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                items(highlights) { HighlightRow(it) }
            }
        }
    }

    @Composable
    private fun Header() {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            // The launcher icon is adaptive, which painterResource cannot draw: compose its two layers instead.
            Image(
                painterResource(R.drawable.ic_launcher_foreground), null,
                Modifier.size(36.dp).clip(CircleShape).background(colorResource(R.color.ic_launcher_background))
                    // Launchers show the inner 72 of the 108dp canvas: scale it the same way.
                    .graphicsLayer { scaleX = 1.5f; scaleY = 1.5f },
            )
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineSmall)
        }
    }

    @Composable
    private fun StatusCard(running: Boolean, muted: Boolean, inCall: Boolean) {
        val scheme = MaterialTheme.colorScheme
        val look = when {
            !running -> StatusLook(R.drawable.ic_headset, R.string.status_idle, R.string.status_idle_text,
                scheme.surfaceContainerHigh, scheme.onSurface, scheme.surfaceContainerHighest, scheme.onSurfaceVariant)
            muted -> StatusLook(R.drawable.ic_mic_off, R.string.mic_muted, if (inCall) R.string.status_muted_text else R.string.status_wait_text,
                scheme.errorContainer, scheme.onErrorContainer, scheme.error, scheme.onError)
            else -> StatusLook(R.drawable.ic_mic, R.string.mic_on, if (inCall) R.string.status_on_text else R.string.status_wait_text,
                scheme.primaryContainer, scheme.onPrimaryContainer, scheme.primary, scheme.onPrimary)
        }
        val container by animateColorAsState(look.container, label = "container")
        val disc by animateColorAsState(look.disc, label = "disc")
        Card(
            Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(28.dp),
            colors = CardDefaults.cardColors(containerColor = container, contentColor = look.content),
        ) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(Modifier.size(96.dp).clip(CircleShape).background(disc), contentAlignment = Alignment.Center) {
                    Icon(painterResource(look.icon), null, Modifier.size(48.dp), tint = look.onDisc)
                }
                Text(stringResource(look.title), style = MaterialTheme.typography.headlineMedium)
                Text(stringResource(look.text), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
                if (running) Text(
                    stringResource(if (inCall) R.string.in_call else R.string.no_call),
                    Modifier.border(1.dp, look.content, RoundedCornerShape(8.dp)).padding(horizontal = 12.dp, vertical = 5.dp),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }

    private class StatusLook(
        @DrawableRes val icon: Int, @StringRes val title: Int, @StringRes val text: Int,
        val container: Color, val content: Color, val disc: Color, val onDisc: Color,
    )

    /** A card with a title, a line of explanation and a switch, plus an optional row underneath. */
    @Composable
    private fun SwitchCard(
        @StringRes title: Int, @StringRes text: Int, checked: Boolean, onChange: (Boolean) -> Unit,
        footer: @Composable () -> Unit = {},
    ) {
        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.padding(horizontal = 18.dp, vertical = 14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
                        Text(
                            stringResource(text),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = checked, onCheckedChange = onChange)
                }
                footer()
            }
        }
    }

    @Composable
    private fun BubbleCard() {
        val enabled by BubbleSettings.enabled.collectAsState()
        val allowed by BubbleSettings.allowed.collectAsState()
        val openPermission = {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, "package:$packageName".toUri()))
        }
        val text = when {
            !allowed -> R.string.bubble_needs_permission
            enabled -> R.string.bubble_on_text
            else -> R.string.bubble_off_text
        }
        SwitchCard(R.string.bubble_title, text, enabled && allowed, { on ->
            BubbleSettings.setEnabled(this@MainActivity, on)
            if (on && !allowed) openPermission()
        }) {
            if (!allowed) TextButton(onClick = openPermission) { Text(stringResource(R.string.bubble_grant)) }
        }
    }

    @Composable
    private fun ButtonCard() {
        val on = MeetButtonService.instance.collectAsState().value != null
        val openSettings = { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        // Android lets only the user turn an accessibility service on or off, so the switch opens the settings.
        SwitchCard(R.string.button_title, if (on) R.string.button_on_text else R.string.button_off_text, on, { openSettings() }) {
            TextButton(onClick = openSettings) { Text(stringResource(R.string.button_open_settings)) }
        }
    }

    @Composable
    private fun HowCard() {
        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.padding(horizontal = 18.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                HowRow(R.drawable.ic_arrow_down, R.string.how_down)
                HowRow(R.drawable.ic_arrow_up, R.string.how_up)
                Text(
                    stringResource(R.string.how_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    @Composable
    private fun HowRow(@DrawableRes icon: Int, @StringRes text: Int) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                Modifier.size(36.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                Icon(painterResource(icon), null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
            }
            Text(stringResource(text), style = MaterialTheme.typography.bodyLarge)
        }
    }

    @Composable
    private fun HighlightRow(entry: Highlight.Entry) {
        val scheme = MaterialTheme.colorScheme
        val tap = entry.source == Source.TAP
        val (text, dot) = when (entry.highlight) {
            Highlight.CALL_STARTED -> R.string.highlight_call_started to scheme.outline
            Highlight.CALL_ENDED -> R.string.highlight_call_ended to scheme.outline
            Highlight.MUTED -> (if (tap) R.string.highlight_tap_muted else R.string.highlight_muted) to scheme.error
            Highlight.UNMUTED -> (if (tap) R.string.highlight_tap_unmuted else R.string.highlight_unmuted) to scheme.primary
            Highlight.FAILED -> (if (tap) R.string.highlight_tap_failed else R.string.highlight_swipe_failed) to scheme.error
            Highlight.MUTE_LIFTED -> R.string.highlight_mute_lifted to scheme.primary
            Highlight.LIFT_FAILED -> R.string.highlight_lift_failed to scheme.error
            Highlight.STILL_MUTED -> R.string.highlight_still_muted to scheme.error
            Highlight.UNMUTED_LATER -> R.string.highlight_unmuted_later to scheme.primary
            Highlight.LISTENING_STARTED -> R.string.highlight_listening_started to scheme.outline
            Highlight.LISTENING_STOPPED -> R.string.highlight_listening_stopped to scheme.outline
            Highlight.LISTENING_REFUSED -> R.string.highlight_listening_refused to scheme.error
        }
        Column {
            Row(Modifier.padding(vertical = 8.dp, horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(entry.time, Modifier.width(72.dp), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                Box(Modifier.size(8.dp).clip(CircleShape).background(dot))
                Spacer(Modifier.width(12.dp))
                val label = stringResource(text)
                Text(if (entry.viaButton) label + stringResource(R.string.highlight_via_button) else label, style = MaterialTheme.typography.bodyMedium)
            }
            HorizontalDivider(color = scheme.outlineVariant)
        }
    }
}
