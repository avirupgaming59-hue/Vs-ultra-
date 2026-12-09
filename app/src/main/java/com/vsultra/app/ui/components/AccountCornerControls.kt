package com.vsultra.app.ui.components

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.credentials.CredentialManager
import com.vsultra.app.R
import com.vsultra.app.core.firebase.onGoogleSignInClicked
import com.vsultra.app.core.firebase.signOutUser
import com.vsultra.app.core.github.DeviceCodePrompt
import com.vsultra.app.domain.FirebaseAvailabilityState
import com.vsultra.app.domain.OwnerRoleState
import com.vsultra.app.ui.theme.LocalVsExtraColors

/**
 * Vector Google "G" company logo rendered cleanly via Compose Canvas.
 */
@Composable
fun GoogleLogoIcon(
    modifier: Modifier = Modifier,
    size: Dp = 15.dp,
) {
    Surface(
        modifier = modifier.size(size + 4.dp),
        shape = CircleShape,
        color = Color.White,
    ) {
        Canvas(modifier = Modifier.padding(2.dp).size(size)) {
            val w = this.size.width
            val h = this.size.height
            val strokeWidth = w * 0.21f
            val inset = strokeWidth / 2f
            val arcSize = Size(w - strokeWidth, h - strokeWidth)
            val topLeft = Offset(inset, inset)

            // Red top arc
            drawArc(
                color = Color(0xFFEA4335),
                startAngle = 205f,
                sweepAngle = 115f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = strokeWidth, cap = StrokeCap.Butt),
            )
            // Yellow left arc
            drawArc(
                color = Color(0xFFFBBC05),
                startAngle = 140f,
                sweepAngle = 70f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = strokeWidth, cap = StrokeCap.Butt),
            )
            // Green bottom arc
            drawArc(
                color = Color(0xFF34A853),
                startAngle = 40f,
                sweepAngle = 105f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = strokeWidth, cap = StrokeCap.Butt),
            )
            // Blue right arc
            drawArc(
                color = Color(0xFF4285F4),
                startAngle = -5f,
                sweepAngle = 52f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = strokeWidth, cap = StrokeCap.Butt),
            )
            // Blue horizontal crossbar of "G"
            drawLine(
                color = Color(0xFF4285F4),
                start = Offset(w * 0.50f, h * 0.50f),
                end = Offset(w - inset * 0.4f, h * 0.50f),
                strokeWidth = strokeWidth,
                cap = StrokeCap.Butt,
            )
        }
    }
}

/**
 * Vector GitHub Octocat company logo rendered via normalized 24x24 Canvas Path.
 */
@Composable
fun GitHubLogoIcon(
    modifier: Modifier = Modifier,
    size: Dp = 15.dp,
    tint: Color = MaterialTheme.colorScheme.onSurface,
) {
    Canvas(modifier = modifier.size(size)) {
        val sx = this.size.width / 24f
        val sy = this.size.height / 24f
        val path = Path().apply {
            moveTo(12f, 2f)
            cubicTo(6.475f, 2f, 2f, 6.475f, 2f, 12f)
            cubicTo(2f, 16.425f, 4.862f, 20.162f, 8.838f, 21.488f)
            cubicTo(9.338f, 21.575f, 9.525f, 21.275f, 9.525f, 21.012f)
            cubicTo(9.525f, 20.775f, 9.512f, 19.988f, 9.512f, 19.15f)
            cubicTo(7f, 19.612f, 6.35f, 18.538f, 6.15f, 17.975f)
            cubicTo(6.038f, 17.688f, 5.55f, 16.8f, 5.125f, 16.562f)
            cubicTo(4.775f, 16.375f, 4.275f, 15.912f, 5.112f, 15.9f)
            cubicTo(5.9f, 15.888f, 6.462f, 16.625f, 6.65f, 16.925f)
            cubicTo(7.55f, 18.438f, 8.988f, 18.012f, 9.562f, 17.75f)
            cubicTo(9.65f, 17.1f, 9.912f, 16.662f, 10.2f, 16.412f)
            cubicTo(7.975f, 16.162f, 5.65f, 15.3f, 5.65f, 11.475f)
            cubicTo(5.65f, 10.388f, 6.038f, 9.488f, 6.675f, 8.788f)
            cubicTo(6.575f, 8.538f, 6.225f, 7.512f, 6.775f, 6.138f)
            cubicTo(6.775f, 6.138f, 7.612f, 5.875f, 9.525f, 7.162f)
            cubicTo(10.325f, 6.938f, 11.175f, 6.825f, 12.025f, 6.825f)
            cubicTo(12.875f, 6.825f, 13.725f, 6.938f, 14.525f, 7.162f)
            cubicTo(16.438f, 5.862f, 17.275f, 6.138f, 17.275f, 6.138f)
            cubicTo(17.825f, 7.512f, 17.475f, 8.538f, 17.375f, 8.788f)
            cubicTo(18.012f, 9.488f, 18.4f, 10.375f, 18.4f, 11.475f)
            cubicTo(18.4f, 15.312f, 16.062f, 16.162f, 13.838f, 16.412f)
            cubicTo(14.2f, 16.725f, 14.512f, 17.325f, 14.512f, 18.262f)
            cubicTo(14.512f, 19.6f, 14.5f, 20.675f, 14.5f, 21.012f)
            cubicTo(14.5f, 21.275f, 14.688f, 21.588f, 15.188f, 21.488f)
            cubicTo(19.138f, 20.162f, 22f, 16.412f, 22f, 12f)
            cubicTo(22f, 6.475f, 17.525f, 2f, 12f, 2f)
            close()
        }
        scale(scaleX = sx, scaleY = sy, pivot = Offset.Zero) {
            drawPath(path = path, color = tint)
        }
    }
}

/**
 * Compact top-right corner company-logo sign-in cluster placed inside TopAppBar actions.
 * Keeps visual pills small (~30.dp height) while honoring 48.dp minimum touch targets.
 */
@Composable
fun TopRightAccountCornerActions(
    ownerState: OwnerRoleState,
    gitHubUsername: String,
    onOpenAccountHub: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val extra = LocalVsExtraColors.current
    val googleCd = stringResource(R.string.cd_google_logo)
    val githubCd = stringResource(R.string.cd_github_logo)

    Row(
        modifier = modifier.padding(end = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Small Google logo sign-in / account pill
        Box(
            modifier = Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .clip(RoundedCornerShape(16.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = ripple(bounded = true),
                    role = Role.Button,
                    onClick = onOpenAccountHub,
                )
                .semantics { contentDescription = googleCd }
                .testTag("corner_google_login_button"),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
                border = BorderStroke(
                    width = 1.dp,
                    color = if (ownerState.isSignedIn) extra.success.copy(alpha = 0.65f) else MaterialTheme.colorScheme.outline.copy(alpha = 0.6f),
                ),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    GoogleLogoIcon(size = 13.dp)
                    Text(
                        text = if (ownerState.isSignedIn) {
                            ownerState.email.substringBefore('@').take(8).ifBlank { "Google" }
                        } else {
                            stringResource(R.string.action_sign_in_compact)
                        },
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (ownerState.isSignedIn) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(extra.success),
                        )
                    }
                }
            }
        }

        // Small GitHub logo button
        Box(
            modifier = Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .clip(RoundedCornerShape(16.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = ripple(bounded = true),
                    role = Role.Button,
                    onClick = onOpenAccountHub,
                )
                .semantics { contentDescription = githubCd }
                .testTag("corner_github_login_button"),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
                border = BorderStroke(
                    width = 1.dp,
                    color = if (gitHubUsername.isNotBlank()) extra.success.copy(alpha = 0.65f) else MaterialTheme.colorScheme.outline.copy(alpha = 0.6f),
                ),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    GitHubLogoIcon(size = 14.dp)
                    if (gitHubUsername.isNotBlank()) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(extra.success),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Small compact Google Sign-In pill button with Google logo.
 */
@Composable
fun CompactGoogleLogoSignInButton(
    isSignedIn: Boolean,
    email: String,
    onAuthSuccess: () -> Unit,
    onAuthError: (String) -> Unit,
    onSignOut: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context: Context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }
    var isLoading by remember { mutableStateOf(false) }

    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (isSignedIn) {
            Surface(
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    GoogleLogoIcon(size = 15.dp)
                    Text(
                        text = email.ifBlank { "Google Connected" },
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            OutlinedButton(
                onClick = {
                    signOutUser(credentialManager, scope) {
                        onSignOut()
                    }
                },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                modifier = Modifier.height(36.dp).testTag("account_hub_google_signout"),
            ) {
                Text("Sign Out", style = MaterialTheme.typography.labelSmall)
            }
        } else {
            OutlinedButton(
                onClick = {
                    isLoading = true
                    onGoogleSignInClicked(
                        context = context,
                        credentialManager = credentialManager,
                        onAuthSuccess = {
                            isLoading = false
                            onAuthSuccess()
                        },
                        onAuthError = { msg ->
                            isLoading = false
                            onAuthError(msg)
                        },
                        scope = scope,
                        onAuthCancelled = { isLoading = false },
                    )
                },
                enabled = !isLoading,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                modifier = Modifier.height(36.dp).testTag("google_sign_in_button"),
            ) {
                if (isLoading) {
                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                } else {
                    GoogleLogoIcon(size = 14.dp)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Google Sign In", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

/**
 * Compact modal opened from top-right corner logos containing ALL account sign-in/signup providers
 * (Google Cloud Sync/Owner Identity + GitHub PAT & Codespaces).
 */
@Composable
fun AccountLoginHubDialog(
    ownerState: OwnerRoleState,
    gitHubUsername: String,
    deviceCodePrompt: DeviceCodePrompt?,
    firebaseAvailability: FirebaseAvailabilityState = FirebaseAvailabilityState.AVAILABLE,
    onDismiss: () -> Unit,
    onGoogleAuthChanged: () -> Unit,
    onConnectGitHubPat: (String) -> Unit,
    onDisconnectGitHub: () -> Unit,
    onRequestGitHubDeviceFlow: (String) -> Unit = {},
    onAuthNotification: (severity: String, title: String, detail: String) -> Unit,
) {
    val extra = LocalVsExtraColors.current
    var authError by remember { mutableStateOf<String?>(null) }
    var githubToken by remember { mutableStateOf("") }
    var deviceClientId by remember { mutableStateOf("") }
    var showPatInput by remember { mutableStateOf(false) }
    var showDeviceInput by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(R.string.action_account_hub),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "Connect accounts optionally for cloud sync, Owner backup vault, or GitHub Codespaces.",
                    style = MaterialTheme.typography.bodySmall,
                    color = extra.textMuted,
                )

                // 1. Google Account section (compact logo button)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        if (ownerState.isVerifiedOwner) "Google • Verified Owner" else "Google Account",
                        style = MaterialTheme.typography.labelLarge,
                    )
                    if (firebaseAvailability != FirebaseAvailabilityState.AVAILABLE) {
                        Text(
                            "Firebase unavailable (${firebaseAvailability.label}). Add app/google-services.json to enable Google Sign-In & Cloud Sync.",
                            style = MaterialTheme.typography.labelSmall,
                            color = extra.warning,
                        )
                    }

                    CompactGoogleLogoSignInButton(
                        isSignedIn = ownerState.isSignedIn,
                        email = ownerState.email,
                        onAuthSuccess = {
                            authError = null
                            onGoogleAuthChanged()
                            onAuthNotification("success", "Google Signed In", "Cloud sync & identity refreshed.")
                        },
                        onAuthError = { msg -> authError = msg },
                        onSignOut = {
                            authError = null
                            onGoogleAuthChanged()
                            onAuthNotification("info", "Signed Out", "Switched to local workspace mode.")
                        },
                    )
                    authError?.let { err ->
                        Text(err, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                    }
                }

                HorizontalDivider()

                // 2. GitHub Account section (compact logo button)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("GitHub & Codespaces", style = MaterialTheme.typography.labelLarge)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (gitHubUsername.isNotBlank()) {
                            Surface(
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    GitHubLogoIcon(size = 15.dp)
                                    Text("@$gitHubUsername", style = MaterialTheme.typography.labelMedium)
                                }
                            }
                            OutlinedButton(
                                onClick = onDisconnectGitHub,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                modifier = Modifier.height(36.dp).testTag("account_hub_github_disconnect"),
                            ) {
                                Text("Disconnect", style = MaterialTheme.typography.labelSmall)
                            }
                        } else {
                            OutlinedButton(
                                onClick = { showPatInput = !showPatInput; showDeviceInput = false },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                modifier = Modifier.height(36.dp).testTag("account_hub_github_connect_button"),
                            ) {
                                GitHubLogoIcon(size = 14.dp)
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("PAT Sign In", style = MaterialTheme.typography.labelMedium)
                            }
                            OutlinedButton(
                                onClick = { showDeviceInput = !showDeviceInput; showPatInput = false },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                modifier = Modifier.height(36.dp),
                            ) {
                                Text("Device Flow", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }

                    if (showPatInput && gitHubUsername.isBlank()) {
                        OutlinedTextField(
                            value = githubToken,
                            onValueChange = { githubToken = it },
                            label = { Text("GitHub PAT (ghp_...)") },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("account_hub_github_pat_input"),
                        )
                        Button(
                            onClick = {
                                if (githubToken.isNotBlank()) {
                                    onConnectGitHubPat(githubToken.trim())
                                    githubToken = ""
                                    showPatInput = false
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            modifier = Modifier.height(36.dp),
                        ) {
                            Text("Verify & Connect", style = MaterialTheme.typography.labelSmall)
                        }
                    }

                    if (showDeviceInput && gitHubUsername.isBlank()) {
                        OutlinedTextField(
                            value = deviceClientId,
                            onValueChange = { deviceClientId = it },
                            label = { Text("GitHub OAuth App Client ID") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Button(
                            onClick = {
                                if (deviceClientId.isNotBlank()) {
                                    onRequestGitHubDeviceFlow(deviceClientId.trim())
                                    showDeviceInput = false
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            modifier = Modifier.height(36.dp),
                        ) {
                            Text("Start Device Flow", style = MaterialTheme.typography.labelSmall)
                        }
                    }

                    deviceCodePrompt?.let { dc ->
                        Text(
                            "Device Code: ${dc.userCode} -> ${dc.verificationUri}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        },
    )
}
