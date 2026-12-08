package com.vsultra.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ExitToApp
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.vsultra.app.R
import com.vsultra.app.domain.LocalServerStatus
import com.vsultra.app.domain.ServerProfile
import com.vsultra.app.domain.SpringCheckpoint
import kotlin.math.roundToInt

@Composable
fun FloatingControlOverlay(
    profile: ServerProfile,
    serverStatus: LocalServerStatus?,
    springCheckpoint: SpringCheckpoint?,
    initialXFraction: Float,
    initialYFraction: Float,
    isMenuOpen: Boolean,
    onOpenMenuChange: (Boolean) -> Unit,
    onPositionChanged: (Float, Float) -> Unit,
    onReloadWebView: () -> Unit,
    onExitWorkspace: () -> Unit,
    onRestartServer: () -> Unit,
    onStopServer: () -> Unit,
    onProbeHealth: () -> Unit,
    onSyncAiWorkspace: () -> Unit,
    onJumpToTerminal: () -> Unit,
    onJumpToAiChat: () -> Unit,
    onJumpToServers: () -> Unit,
    onCreateOrdinaryBackup: () -> Unit,
    onLockOwnerSession: () -> Unit,
) {
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding(),
    ) {
        val density = LocalDensity.current
        val fabSizePx = with(density) { 52.dp.toPx() }
        val maxXPx = (with(density) { maxWidth.toPx() } - fabSizePx - 16f).coerceAtLeast(16f)
        val maxYPx = (with(density) { maxHeight.toPx() } - fabSizePx - 16f).coerceAtLeast(16f)

        var xPx by remember(initialXFraction, maxXPx) {
            mutableFloatStateOf((initialXFraction * maxXPx).coerceIn(12f, maxXPx))
        }
        var yPx by remember(initialYFraction, maxYPx) {
            mutableFloatStateOf((initialYFraction * maxYPx).coerceIn(12f, maxYPx))
        }

        Surface(
            modifier = Modifier
                .offset { IntOffset(xPx.roundToInt(), yPx.roundToInt()) }
                .size(52.dp)
                .shadow(10.dp, CircleShape)
                .clip(CircleShape)
                .border(1.5.dp, MaterialTheme.colorScheme.primary, CircleShape)
                .pointerInput(maxXPx, maxYPx) {
                    detectDragGestures(
                        onDragEnd = {
                            onPositionChanged((xPx / maxXPx).coerceIn(0f, 1f), (yPx / maxYPx).coerceIn(0f, 1f))
                        },
                    ) { change, dragAmount ->
                        change.consume()
                        xPx = (xPx + dragAmount.x).coerceIn(12f, maxXPx)
                        yPx = (yPx + dragAmount.y).coerceIn(12f, maxYPx)
                    }
                }
                .clickable { onOpenMenuChange(true) }
                .testTag("floating_control_fab"),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
            contentColor = MaterialTheme.colorScheme.primary,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Rounded.Tune,
                    contentDescription = stringResource(R.string.cd_floating_control),
                    modifier = Modifier.size(24.dp),
                )
            }
        }
    }

    if (isMenuOpen) {
        AlertDialog(
            onDismissRequest = { onOpenMenuChange(false) },
            title = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text("VS Ultra Control", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "${profile.name} • ${profile.workspaceSlug}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = { onOpenMenuChange(false) }) {
                        Icon(Icons.Rounded.Close, contentDescription = "Close control menu")
                    }
                }
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MenuCategoryHeader(Icons.Rounded.Code, "A. Workspace")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = { onOpenMenuChange(false); onReloadWebView() },
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Reload")
                        }
                        Button(
                            onClick = { onOpenMenuChange(false); onExitWorkspace() },
                            modifier = Modifier.weight(1f).testTag("exit_workspace_button"),
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.ExitToApp, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Exit IDE")
                        }
                    }

                    HorizontalDivider()
                    MenuCategoryHeader(Icons.Rounded.Dns, "B. Localhost & Servers")
                    Text(
                        "Status: ${serverStatus?.healthStatus ?: "REMOTE / EXTERNAL"} (port ${profile.localhostPort})",
                        style = MaterialTheme.typography.labelSmall,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(onClick = { onRestartServer(); onOpenMenuChange(false) }, modifier = Modifier.weight(1f)) {
                            Text("Restart")
                        }
                        OutlinedButton(onClick = { onProbeHealth(); onOpenMenuChange(false) }, modifier = Modifier.weight(1f)) {
                            Text("/health")
                        }
                        OutlinedButton(onClick = { onStopServer(); onOpenMenuChange(false) }, modifier = Modifier.weight(1f)) {
                            Text("Stop")
                        }
                    }

                    HorizontalDivider()
                    MenuCategoryHeader(Icons.Rounded.AutoFixHigh, "C. AI Workspace")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(onClick = { onSyncAiWorkspace(); onOpenMenuChange(false) }, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Rounded.Sync, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Sync Files")
                        }
                        OutlinedButton(onClick = { onOpenMenuChange(false); onJumpToAiChat() }, modifier = Modifier.weight(1f)) {
                            Text("AI Agent")
                        }
                    }

                    HorizontalDivider()
                    MenuCategoryHeader(Icons.Rounded.Terminal, "D. Terminal & E. GitHub")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(onClick = { onOpenMenuChange(false); onJumpToTerminal() }, modifier = Modifier.weight(1f)) {
                            Text("Terminal")
                        }
                        OutlinedButton(onClick = { onOpenMenuChange(false); onJumpToServers() }, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Rounded.Cloud, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Servers/Git")
                        }
                    }

                    HorizontalDivider()
                    MenuCategoryHeader(Icons.Rounded.Memory, "F. Spring Recovery & Runtime")
                    Text(
                        if (springCheckpoint != null) "Task: ${springCheckpoint.taskSummary} [${springCheckpoint.phase.name}]"
                        else "Spring Sensor: Clean / No active interruption",
                        style = MaterialTheme.typography.labelSmall,
                    )

                    HorizontalDivider()
                    MenuCategoryHeader(Icons.Rounded.Security, "G. Security & Backup")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(onClick = { onCreateOrdinaryBackup(); onOpenMenuChange(false) }, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Rounded.Backup, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("User Backup")
                        }
                        OutlinedButton(onClick = { onLockOwnerSession(); onOpenMenuChange(false) }, modifier = Modifier.weight(1f)) {
                            Text("Lock Vault")
                        }
                    }
                }
            },
            confirmButton = {
                OutlinedButton(onClick = { onOpenMenuChange(false) }) {
                    Text("Close")
                }
            },
        )
    }
}

@Composable
private fun MenuCategoryHeader(icon: ImageVector, title: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
        Text(title, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
    }
}
