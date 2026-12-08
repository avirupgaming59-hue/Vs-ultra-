package com.vsultra.app.ui.screens

import android.annotation.SuppressLint
import android.net.Uri
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.vsultra.app.core.webview.VsUltraWebBridge
import com.vsultra.app.core.webview.WebViewOriginPolicy
import com.vsultra.app.domain.LocalServerStatus
import com.vsultra.app.domain.ServerProfile
import com.vsultra.app.domain.SpringCheckpoint
import com.vsultra.app.ui.components.FloatingControlOverlay
import com.vsultra.app.viewmodel.VsUltraViewModel

internal fun detachAndDestroyWebView(view: WebView?) {
    view ?: return
    runCatching {
        view.stopLoading()
        view.removeJavascriptInterface("VsUltraBridge")
        (view.parent as? ViewGroup)?.removeView(view)
        view.destroy()
    }
}

internal data class RenderCrashDecision(
    val nextCrashCount: Int,
    val shouldAutoRecreate: Boolean,
    val useSoftwareLayer: Boolean,
    val diagnosticMessage: String,
)

internal fun evaluateRenderProcessGone(
    previousCrashCount: Int,
    didCrash: Boolean,
): RenderCrashDecision {
    val nextCount = previousCrashCount + 1
    val reason = if (didCrash) {
        "Chromium renderer process crashed (likely GPU/SwiftShader or page memory spike)."
    } else {
        "Chromium renderer process was terminated by Android OS under memory pressure."
    }
    return RenderCrashDecision(
        nextCrashCount = nextCount,
        shouldAutoRecreate = nextCount == 1,
        useSoftwareLayer = true,
        diagnosticMessage = "$reason Safe software-compositor fallback enabled.",
    )
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WorkspaceWebViewScreen(
    viewModel: VsUltraViewModel,
    profile: ServerProfile,
    overrideUrl: String? = null,
    serverStatus: LocalServerStatus?,
    springCheckpoint: SpringCheckpoint?,
    fabXFraction: Float,
    fabYFraction: Float,
    onExitWorkspace: () -> Unit,
    onJumpToTerminal: () -> Unit,
    onJumpToAiChat: () -> Unit,
    onJumpToServers: () -> Unit,
) {
    val isPreviewMode = !overrideUrl.isNullOrBlank()
    val initialUrl = remember(profile.url, overrideUrl) {
        overrideUrl?.takeIf { it.isNotBlank() } ?: profile.url
    }

    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var currentUrl by remember(initialUrl) { mutableStateOf(initialUrl) }
    val atomicCurrentUrl = remember(initialUrl) { java.util.concurrent.atomic.AtomicReference(initialUrl) }
    var loadProgress by remember { mutableIntStateOf(0) }
    var connectionError by remember { mutableStateOf<String?>(null) }
    var rendererCrashError by remember { mutableStateOf<String?>(null) }
    var renderCrashCount by remember { mutableIntStateOf(0) }
    var useSoftwareLayer by remember { mutableStateOf(false) }
    var webViewGeneration by remember { mutableIntStateOf(0) }
    var menuOpen by remember { mutableStateOf(false) }

    val allowedHost = remember(initialUrl) { runCatching { Uri.parse(initialUrl).host }.getOrNull() }

    BackHandler {
        val wv = webViewRef
        if (wv != null && wv.canGoBack()) {
            wv.goBack()
        } else {
            onExitWorkspace()
        }
    }

    DisposableEffect(webViewGeneration) {
        onDispose {
            detachAndDestroyWebView(webViewRef)
            webViewRef = null
        }
    }

    Surface(modifier = Modifier.fillMaxSize().testTag("workspace_webview_root")) {
        Box(modifier = Modifier.fillMaxSize()) {
            if (rendererCrashError == null) {
                key(webViewGeneration, initialUrl) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize().testTag("workspace_webview"),
                        factory = { ctx ->
                            WebView(ctx).apply {
                                layoutParams = ViewGroup.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                )
                                if (useSoftwareLayer) {
                                    setLayerType(View.LAYER_TYPE_SOFTWARE, null)
                                }
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                    setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
                                }
                                settings.apply {
                                    javaScriptEnabled = true
                                    domStorageEnabled = true
                                    allowFileAccess = false
                                    allowContentAccess = false
                                    mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                                    useWideViewPort = true
                                    loadWithOverviewMode = true
                                    builtInZoomControls = false
                                    displayZoomControls = false
                                }
                                CookieManager.getInstance().setAcceptCookie(true)
                                val bridge = VsUltraWebBridge(
                                    currentOriginProvider = { atomicCurrentUrl.get() },
                                    allowedHostProvider = { allowedHost },
                                    activeWorkspaceSlugProvider = { profile.workspaceSlug },
                                    onRequestOpenMenu = { post { menuOpen = true } },
                                    onHostStatusMessage = { msg -> viewModel.pushNotification("info", "Workbench", msg) },
                                )
                                addJavascriptInterface(bridge, "VsUltraBridge")
                                webChromeClient = object : WebChromeClient() {
                                    override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                        loadProgress = newProgress
                                    }
                                    override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                                        if (consoleMessage?.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                                            viewModel.runtime.recordRuntimeError(
                                                "WebViewJS",
                                                "${consoleMessage.sourceId()}:${consoleMessage.lineNumber()} ${consoleMessage.message()}",
                                            )
                                        }
                                        return super.onConsoleMessage(consoleMessage)
                                    }
                                }
                                webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                        val nextUrl = request?.url?.toString().orEmpty()
                                        if (request?.isForMainFrame != true && (nextUrl == "about:blank" || nextUrl.startsWith("blob:"))) {
                                            return false
                                        }
                                        return !WebViewOriginPolicy.isTrustedOrigin(nextUrl, allowedHost)
                                    }

                                    override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                                        val next = url ?: initialUrl
                                        atomicCurrentUrl.set(next)
                                        currentUrl = next
                                        connectionError = null
                                        rendererCrashError = null
                                    }

                                    override fun onReceivedError(
                                        view: WebView?,
                                        request: WebResourceRequest?,
                                        error: WebResourceError?,
                                    ) {
                                        if (request?.isForMainFrame == true) {
                                            val msg = "${error?.description ?: "Connection refused"} ($initialUrl)"
                                            viewModel.runtime.recordRuntimeError("WebViewHTTP", msg)
                                            connectionError = msg
                                        }
                                    }

                                    override fun onRenderProcessGone(
                                        view: WebView?,
                                        detail: RenderProcessGoneDetail?,
                                    ): Boolean {
                                        val crashed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                            detail?.didCrash() == true
                                        } else {
                                            true
                                        }
                                        val decision = evaluateRenderProcessGone(renderCrashCount, crashed)
                                        renderCrashCount = decision.nextCrashCount
                                        useSoftwareLayer = decision.useSoftwareLayer

                                        detachAndDestroyWebView(view)
                                        if (webViewRef == view) {
                                            webViewRef = null
                                        }

                                        viewModel.pushNotification(
                                            "warning",
                                            "WebView Renderer Recovered",
                                            decision.diagnosticMessage,
                                        )
                                        if (decision.shouldAutoRecreate) {
                                            webViewGeneration += 1
                                        } else {
                                            rendererCrashError = "${decision.diagnosticMessage} ($currentUrl)"
                                        }
                                        return true
                                    }
                                }
                                loadUrl(initialUrl)
                                webViewRef = this
                            }
                        },
                    )
                }
            }

            if (isPreviewMode) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.92f),
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .safeDrawingPadding()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    shape = MaterialTheme.shapes.small,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            "App Preview Only (Dev Server — Not VS Code Workbench)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                        TextButton(onClick = onExitWorkspace) {
                            Text("Exit")
                        }
                    }
                }
            }

            if (loadProgress in 1..99 && rendererCrashError == null) {
                LinearProgressIndicator(
                    progress = { loadProgress / 100f },
                    modifier = Modifier.fillMaxWidth().align(Alignment.TopCenter),
                )
            }

            (rendererCrashError ?: connectionError)?.let { err ->
                Box(
                    modifier = Modifier.fillMaxSize().safeDrawingPadding().padding(20.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Card(
                        modifier = Modifier.fillMaxWidth().widthIn(max = 460.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    ) {
                        Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(
                                if (rendererCrashError != null) "Workbench Renderer Recovery" else "Workbench Connection Diagnostics",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                            Text(
                                if (rendererCrashError != null) {
                                    "The host app stayed alive. Reload in Software Rendering Safe Mode, or return to Servers to choose another endpoint."
                                } else {
                                    "Verify your Remote code-server / OpenVSCode endpoint or Termux fallback is online and reachable from this device."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = {
                                    if (rendererCrashError != null) {
                                        rendererCrashError = null
                                        renderCrashCount = 0
                                        useSoftwareLayer = true
                                        webViewGeneration += 1
                                    } else {
                                        connectionError = null
                                        webViewRef?.reload()
                                    }
                                }) {
                                    Text(if (rendererCrashError != null) "Reload Safe Mode" else "Retry")
                                }
                                OutlinedButton(onClick = onExitWorkspace) { Text("Back to Servers") }
                            }
                        }
                    }
                }
            }

            FloatingControlOverlay(
                profile = profile,
                serverStatus = serverStatus,
                springCheckpoint = springCheckpoint,
                initialXFraction = fabXFraction,
                initialYFraction = fabYFraction,
                isMenuOpen = menuOpen,
                onOpenMenuChange = { menuOpen = it },
                onPositionChanged = { x, y -> viewModel.saveFabPosition(x, y) },
                onReloadWebView = {
                    if (rendererCrashError != null) {
                        rendererCrashError = null
                        webViewGeneration += 1
                    } else {
                        webViewRef?.reload()
                    }
                },
                onExitWorkspace = onExitWorkspace,
                onRestartServer = { viewModel.restartServerForProfile(profile) },
                onStopServer = { viewModel.stopServerForProfile(profile) },
                onProbeHealth = { viewModel.probeProfile(profile) },
                onSyncAiWorkspace = { viewModel.syncBidirectional() },
                onJumpToTerminal = onJumpToTerminal,
                onJumpToAiChat = onJumpToAiChat,
                onJumpToServers = onJumpToServers,
                onCreateOrdinaryBackup = { viewModel.createOrdinaryBackup() },
                onLockOwnerSession = { viewModel.lockOwnerSession() },
            )
        }
    }
}
