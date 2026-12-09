package com.vsultra.app.ui.workspace

import android.annotation.SuppressLint
import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.vsultra.app.core.github.GitHubService
import com.vsultra.app.core.runtime.LocalWorkspaceService
import com.vsultra.app.core.runtime.RuntimeManager
import com.vsultra.app.core.runtime.WorkbenchVerifier
import com.vsultra.app.core.storage.InternalStorageManager
import com.vsultra.app.core.webview.VsCodeDomainPolicy
import com.vsultra.app.core.webview.VsUltraWebBridge
import com.vsultra.app.domain.CodespaceRecord
import com.vsultra.app.domain.EnvironmentScope
import com.vsultra.app.domain.LocalCodeServerSession
import com.vsultra.app.domain.WorkbenchKind
import com.vsultra.app.domain.WorkspaceHubMode
import com.vsultra.app.ui.screens.detachAndDestroyWebView
import com.vsultra.app.ui.screens.evaluateRenderProcessGone
import com.vsultra.app.ui.screens.isInternalErrorOrBlankUrl
import com.vsultra.app.ui.screens.scheduleSafeDestroyWebView
import com.vsultra.app.ui.theme.VsUltraTheme
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class VsCodeWorkspaceViewModel(application: Application) : AndroidViewModel(application) {
    val storage = InternalStorageManager(application)
    val runtime = RuntimeManager(application, storage)
    val gitHubService = GitHubService(application)

    override fun onCleared() {
        runtime.shutdownAll()
        super.onCleared()
    }
}

internal fun isLoopbackUrl(url: String?): Boolean {
    if (url.isNullOrBlank()) return false
    val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return false
    val host = uri.host?.lowercase()?.removePrefix("[")?.removeSuffix("]") ?: return false
    return host == "127.0.0.1" || host == "localhost" || host == "::1" || host == "10.0.2.2"
}

/**
 * Chromeless full-screen VS Code Workspace Hub Activity.
 * Zero browser UI: no URL bar, no browser navigation bar, no home button, no browser tabs, no three-dots menu.
 * Supports GitHub Codespaces (*.github.dev), AI Localhost (http://127.0.0.1:<port>), Built-in Terminal,
 * and Active Port Preview inside a single edge-to-edge WebView with adjustResize viewport ergonomics.
 */
class VsCodeWorkspaceActivity : ComponentActivity() {

    private var activeWebView: WebView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val initialUrl = intent?.getStringExtra(EXTRA_URL)?.takeIf { it.isNotBlank() }
            ?: "https://github.com/codespaces"
        val workspaceSlug = intent?.getStringExtra(EXTRA_WORKSPACE_SLUG)?.takeIf { it.isNotBlank() }
            ?: "ai-workspace"
        val modeName = intent?.getStringExtra(EXTRA_WORKSPACE_MODE) ?: WorkspaceHubMode.GITHUB_CODESPACES.name
        val initialMode = runCatching { WorkspaceHubMode.valueOf(modeName) }
            .getOrDefault(WorkspaceHubMode.GITHUB_CODESPACES)
        val desktopUaDefault = intent?.getBooleanExtra(EXTRA_DESKTOP_UA, true) ?: true
        val localHttpReady = intent?.getBooleanExtra(EXTRA_LOCAL_HTTP_READY, false) ?: false
        val startupDiagnostics = intent?.getStringExtra(EXTRA_STARTUP_DIAGNOSTICS).orEmpty()
        val launchCommand = intent?.getStringExtra(EXTRA_LAUNCH_COMMAND).orEmpty()
        val fallbackPreviewUrl = intent?.getStringExtra(EXTRA_FALLBACK_PREVIEW_URL)

        setContent {
            val hubVm: VsCodeWorkspaceViewModel = viewModel()
            VsUltraTheme {
                VsCodeWorkspaceHubScreen(
                    initialUrl = initialUrl,
                    workspaceSlug = workspaceSlug,
                    initialMode = initialMode,
                    initialDesktopUserAgent = desktopUaDefault,
                    initialLocalHttpReady = localHttpReady,
                    initialStartupDiagnostics = startupDiagnostics,
                    initialLaunchCommand = launchCommand,
                    initialFallbackPreviewUrl = fallbackPreviewUrl,
                    hubViewModel = hubVm,
                    onWebViewRefChanged = { activeWebView = it },
                    onExit = { finish() },
                )
            }
        }
    }

    override fun onPause() {
        super.onPause()
        runCatching { CookieManager.getInstance().flush() }
        activeWebView?.onPause()
    }

    override fun onResume() {
        super.onResume()
        activeWebView?.onResume()
    }

    override fun onDestroy() {
        runCatching { CookieManager.getInstance().flush() }
        detachAndDestroyWebView(activeWebView)
        activeWebView = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_URL = "extra_vscode_url"
        const val EXTRA_TITLE = "extra_vscode_title"
        const val EXTRA_WORKSPACE_MODE = "extra_workspace_mode"
        const val EXTRA_WORKSPACE_SLUG = "extra_workspace_slug"
        const val EXTRA_DESKTOP_UA = "extra_desktop_ua"
        const val EXTRA_LOCAL_HTTP_READY = "extra_local_http_ready"
        const val EXTRA_STARTUP_DIAGNOSTICS = "extra_startup_diagnostics"
        const val EXTRA_LAUNCH_COMMAND = "extra_launch_command"
        const val EXTRA_FALLBACK_PREVIEW_URL = "extra_fallback_preview_url"

        const val DESKTOP_LINUX_USER_AGENT =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

        fun createIntent(
            context: Context,
            url: String,
            mode: WorkspaceHubMode,
            workspaceSlug: String = "ai-workspace",
            title: String = mode.label,
            desktopUserAgent: Boolean = true,
            localHttpReady: Boolean = false,
            startupDiagnostics: String = "",
            launchCommand: String = "",
            fallbackPreviewUrl: String? = null,
        ): Intent = Intent(context, VsCodeWorkspaceActivity::class.java).apply {
            putExtra(EXTRA_URL, url)
            putExtra(EXTRA_TITLE, title)
            putExtra(EXTRA_WORKSPACE_MODE, mode.name)
            putExtra(EXTRA_WORKSPACE_SLUG, workspaceSlug)
            putExtra(EXTRA_DESKTOP_UA, desktopUserAgent)
            putExtra(EXTRA_LOCAL_HTTP_READY, localHttpReady)
            if (startupDiagnostics.isNotBlank()) putExtra(EXTRA_STARTUP_DIAGNOSTICS, startupDiagnostics)
            if (launchCommand.isNotBlank()) putExtra(EXTRA_LAUNCH_COMMAND, launchCommand)
            if (!fallbackPreviewUrl.isNullOrBlank()) putExtra(EXTRA_FALLBACK_PREVIEW_URL, fallbackPreviewUrl)
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun VsCodeWorkspaceHubScreen(
    initialUrl: String,
    workspaceSlug: String,
    initialMode: WorkspaceHubMode,
    initialDesktopUserAgent: Boolean = true,
    initialLocalHttpReady: Boolean = false,
    initialStartupDiagnostics: String = "",
    initialLaunchCommand: String = "",
    initialFallbackPreviewUrl: String? = null,
    hubViewModel: VsCodeWorkspaceViewModel? = null,
    onWebViewRefChanged: (WebView?) -> Unit = {},
    onExit: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val storage = remember(hubViewModel, context) {
        hubViewModel?.storage ?: InternalStorageManager(context.applicationContext)
    }
    val runtime = remember(hubViewModel, context, storage) {
        hubViewModel?.runtime ?: RuntimeManager(context.applicationContext, storage)
    }
    val gitHubService = remember(hubViewModel, context) {
        hubViewModel?.gitHubService ?: GitHubService(context.applicationContext)
    }

    val serviceState by LocalWorkspaceService.serviceState.collectAsStateWithLifecycle()
    val serverStatuses by runtime.serverStatuses.collectAsStateWithLifecycle()

    var activeModeName by rememberSaveable { mutableStateOf(initialMode.name) }
    val activeMode = runCatching { WorkspaceHubMode.valueOf(activeModeName) }.getOrDefault(initialMode)
    fun setMode(m: WorkspaceHubMode) {
        activeModeName = m.name
    }

    var targetUrl by rememberSaveable(initialUrl) { mutableStateOf(initialUrl) }
    val atomicUrl = remember(initialUrl) { AtomicReference(initialUrl) }
    var approvedLoadUrl by rememberSaveable(initialUrl) {
        mutableStateOf(
            if (!isLoopbackUrl(initialUrl) || initialLocalHttpReady) initialUrl else "",
        )
    }
    var readinessRetryNonce by remember { mutableIntStateOf(0) }
    var isAwaitingLocalServer by remember { mutableStateOf(false) }

    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var webViewGeneration by remember { mutableIntStateOf(0) }
    var loadProgress by remember { mutableIntStateOf(0) }
    var desktopUserAgent by rememberSaveable { mutableStateOf(initialDesktopUserAgent) }
    var useSoftwareLayer by rememberSaveable { mutableStateOf(false) }
    var crashCount by rememberSaveable { mutableIntStateOf(0) }
    var connectionError by remember { mutableStateOf<String?>(null) }
    var rendererCrashError by rememberSaveable { mutableStateOf<String?>(null) }

    var drawerOpen by remember { mutableStateOf(false) }
    var showExtraKeys by rememberSaveable { mutableStateOf(true) }
    var ctrlArmed by remember { mutableStateOf(false) }
    var altArmed by remember { mutableStateOf(false) }

    var codespaces by remember { mutableStateOf<List<CodespaceRecord>>(emptyList()) }
    var isCodespaceBusy by remember { mutableStateOf(false) }
    var codespaceStatusNote by remember { mutableStateOf<String?>(null) }
    var isGitHubSignedIn by remember { mutableStateOf(gitHubService.getStoredToken().isNotBlank()) }
    var aiLocalhostSession by remember { mutableStateOf<LocalCodeServerSession?>(null) }
    var fallbackPreviewUrl by rememberSaveable { mutableStateOf(initialFallbackPreviewUrl) }
    val terminalLines = remember {
        mutableStateListOf("VS Shell PTY ready ($workspaceSlug). Run commands or load localhost:<port>.")
    }

    val allowedHost = remember(targetUrl) { runCatching { Uri.parse(targetUrl).host }.getOrNull() }

    LaunchedEffect(Unit) {
        if (gitHubService.getStoredToken().isNotBlank()) {
            isGitHubSignedIn = true
            gitHubService.listCodespaces().onSuccess { codespaces = it }
        }
    }

    // Loopback HTTP readiness verification before dispatching WebView navigation (prevents ERR_CONNECTION_REFUSED race)
    LaunchedEffect(targetUrl, readinessRetryNonce) {
        val currentTarget = targetUrl
        if (!isLoopbackUrl(currentTarget)) {
            approvedLoadUrl = currentTarget
            isAwaitingLocalServer = false
            return@LaunchedEffect
        }
        isAwaitingLocalServer = true
        suspend fun checkLocalReady(): Boolean =
            if (activeMode == WorkspaceHubMode.PORT_PREVIEW) {
                runtime.probeHttpListening(currentTarget)
            } else {
                WorkbenchVerifier.verifyEndpoint(currentTarget, WorkbenchKind.LOCAL_OFFICIAL_VSCODE).verified
            }
        var httpOk = checkLocalReady()
        if (!httpOk) {
            // Brief readiness window in case local runtime / QEMU hostfwd is completing startup
            repeat(5) {
                delay(250)
                if (checkLocalReady()) {
                    httpOk = true
                    return@repeat
                }
            }
        }
        isAwaitingLocalServer = false
        if (httpOk) {
            connectionError = null
            approvedLoadUrl = currentTarget
            atomicUrl.set(currentTarget)
            webViewRef?.let { wv ->
                if (wv.url != currentTarget) {
                    wv.loadUrl(currentTarget)
                }
            }
        } else {
            val sessionDiag = aiLocalhostSession?.startupDiagnostics?.takeIf { it.isNotBlank() }
                ?: initialStartupDiagnostics.takeIf { it.isNotBlank() }
                ?: if (initialLaunchCommand.isNotBlank()) {
                    "Local workbench is not listening on $currentTarget yet. Start in Termux: `$initialLaunchCommand`"
                } else {
                    "No HTTP server listening on $currentTarget yet. Start code-server in Termux or forward QEMU port."
                }
            connectionError = sessionDiag
        }
    }

    BackHandler {
        when {
            drawerOpen -> drawerOpen = false
            webViewRef?.canGoBack() == true -> webViewRef?.goBack()
            else -> onExit()
        }
    }

    DisposableEffect(webViewGeneration) {
        onDispose {
            runCatching { CookieManager.getInstance().flush() }
            onWebViewRefChanged(null)
            detachAndDestroyWebView(webViewRef)
            webViewRef = null
        }
    }

    if (hubViewModel == null) {
        DisposableEffect(Unit) {
            onDispose {
                runtime.shutdownAll()
            }
        }
    }

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .testTag("vscode_workspace_hub_root"),
        color = Color(0xFF0D1117),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
            ) {
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    if (rendererCrashError == null) {
                        key(webViewGeneration) {
                            AndroidView(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .testTag("vscode_chromeless_webview"),
                                factory = { ctx ->
                                    WebView(ctx).apply {
                                        layoutParams = ViewGroup.LayoutParams(
                                            ViewGroup.LayoutParams.MATCH_PARENT,
                                            ViewGroup.LayoutParams.MATCH_PARENT,
                                        )
                                        if (useSoftwareLayer) {
                                            setLayerType(android.view.View.LAYER_TYPE_SOFTWARE, null)
                                        }
                                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                            setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
                                        }
                                        val defaultMobileUa = settings.userAgentString
                                        settings.apply {
                                            javaScriptEnabled = true
                                            domStorageEnabled = true
                                            @Suppress("DEPRECATION")
                                            databaseEnabled = true
                                            allowFileAccess = true
                                            allowContentAccess = true
                                            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                            mediaPlaybackRequiresUserGesture = false
                                            useWideViewPort = true
                                            loadWithOverviewMode = true
                                            setSupportZoom(false)
                                            builtInZoomControls = false
                                            displayZoomControls = false
                                            userAgentString = if (desktopUserAgent) {
                                                VsCodeWorkspaceActivity.DESKTOP_LINUX_USER_AGENT
                                            } else {
                                                defaultMobileUa
                                            }
                                        }
                                        tag = defaultMobileUa

                                        val cookieMgr = CookieManager.getInstance()
                                        cookieMgr.setAcceptCookie(true)
                                        cookieMgr.setAcceptThirdPartyCookies(this, true)

                                        val bridge = VsUltraWebBridge(
                                            currentOriginProvider = { atomicUrl.get() },
                                            allowedHostProvider = { allowedHost },
                                            activeWorkspaceSlugProvider = { workspaceSlug },
                                            onRequestOpenMenu = { post { drawerOpen = true } },
                                            onHostStatusMessage = { msg -> terminalLines += "[bridge] $msg" },
                                        )
                                        addJavascriptInterface(bridge, "VsUltraBridge")

                                        webChromeClient = object : WebChromeClient() {
                                            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                                loadProgress = newProgress
                                            }

                                            override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                                                if (consoleMessage?.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                                                    val line = "[JS] ${consoleMessage.sourceId()}:${consoleMessage.lineNumber()} ${consoleMessage.message()}"
                                                    runtime.recordRuntimeError("WebViewJS", line)
                                                    if (terminalLines.size < 200) terminalLines += line
                                                }
                                                return super.onConsoleMessage(consoleMessage)
                                            }

                                            override fun onPermissionRequest(request: PermissionRequest?) {
                                                val originStr = request?.origin?.toString()
                                                if (VsCodeDomainPolicy.shouldStayInsideWebView(originStr, allowedHost)) {
                                                    request?.grant(request.resources)
                                                } else {
                                                    request?.deny()
                                                }
                                            }
                                        }

                                        webViewClient = object : WebViewClient() {
                                            override fun shouldOverrideUrlLoading(
                                                view: WebView?,
                                                request: WebResourceRequest?,
                                            ): Boolean {
                                                val nextUrl = request?.url?.toString().orEmpty()
                                                if (request?.isForMainFrame != true && (nextUrl == "about:blank" || nextUrl.startsWith("blob:"))) {
                                                    return false
                                                }
                                                if (VsCodeDomainPolicy.shouldStayInsideWebView(nextUrl, allowedHost)) {
                                                    return false
                                                }
                                                // Unrelated external link: open externally without disrupting active workspace
                                                if (nextUrl.startsWith("http://", ignoreCase = true) || nextUrl.startsWith("https://", ignoreCase = true)) {
                                                    runCatching {
                                                        val extIntent = Intent(Intent.ACTION_VIEW, Uri.parse(nextUrl)).apply {
                                                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                        }
                                                        ctx.startActivity(extIntent)
                                                    }
                                                }
                                                return true
                                            }

                                            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                                if (isInternalErrorOrBlankUrl(url)) return
                                                val next = url!!
                                                atomicUrl.set(next)
                                                targetUrl = next
                                                connectionError = null
                                                rendererCrashError = null
                                            }

                                            override fun onPageFinished(view: WebView?, url: String?) {
                                                runCatching { CookieManager.getInstance().flush() }
                                            }

                                            override fun onReceivedError(
                                                view: WebView?,
                                                request: WebResourceRequest?,
                                                error: WebResourceError?,
                                            ) {
                                                if (request?.isForMainFrame == true) {
                                                    val codeStr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                                                        " [err=${error?.errorCode}]"
                                                    } else ""
                                                    val msg = "${error?.description ?: "Connection failed"}$codeStr ($targetUrl)"
                                                    runtime.recordRuntimeError("WebViewHTTP", msg)
                                                    connectionError = msg
                                                }
                                            }

                                            override fun onReceivedHttpError(
                                                view: WebView?,
                                                request: WebResourceRequest?,
                                                errorResponse: WebResourceResponse?,
                                            ) {
                                                if (request?.isForMainFrame == true) {
                                                    val status = errorResponse?.statusCode ?: return
                                                    if (status >= 500 || status == 404) {
                                                        val msg = "HTTP $status ${errorResponse.reasonPhrase.orEmpty()} (${request.url})"
                                                        runtime.recordRuntimeError("WebViewHTTP", msg)
                                                        connectionError = msg
                                                    }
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
                                                val decision = evaluateRenderProcessGone(crashCount, crashed)
                                                crashCount = decision.nextCrashCount
                                                useSoftwareLayer = decision.useSoftwareLayer
                                                runtime.recordRuntimeError("WebViewRenderer", decision.diagnosticMessage)
                                                onWebViewRefChanged(null)
                                                scheduleSafeDestroyWebView(view)
                                                if (webViewRef == view) webViewRef = null
                                                if (decision.shouldAutoRecreate) {
                                                    webViewGeneration += 1
                                                } else {
                                                    rendererCrashError = "${decision.diagnosticMessage} ($targetUrl)"
                                                }
                                                return true
                                            }
                                        }

                                        if (approvedLoadUrl.isNotBlank()) {
                                            loadUrl(approvedLoadUrl)
                                        }
                                        webViewRef = this
                                        onWebViewRefChanged(this)
                                    }
                                },
                                update = { wv ->
                                    val defaultUa = (wv.tag as? String) ?: wv.settings.userAgentString
                                    val desiredUa = if (desktopUserAgent) {
                                        VsCodeWorkspaceActivity.DESKTOP_LINUX_USER_AGENT
                                    } else {
                                        defaultUa
                                    }
                                    if (wv.settings.userAgentString != desiredUa) {
                                        wv.settings.userAgentString = desiredUa
                                        if (approvedLoadUrl.isNotBlank()) wv.loadUrl(approvedLoadUrl)
                                    }
                                    val desiredUrl = approvedLoadUrl
                                    if (desiredUrl.isNotBlank() && atomicUrl.get() != desiredUrl && wv.url != desiredUrl) {
                                        atomicUrl.set(desiredUrl)
                                        wv.loadUrl(desiredUrl)
                                    }
                                },
                            )
                        }
                    }

                    if ((loadProgress in 1..99 || isAwaitingLocalServer) && rendererCrashError == null) {
                        LinearProgressIndicator(
                            progress = { if (isAwaitingLocalServer && loadProgress == 0) 0.25f else loadProgress / 100f },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(2.dp)
                                .align(Alignment.TopCenter),
                        )
                    }

                    (rendererCrashError ?: connectionError)?.let { err ->
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .safeDrawingPadding()
                                .padding(20.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Card(
                                modifier = Modifier.fillMaxWidth().widthIn(max = 480.dp),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            ) {
                                Column(
                                    modifier = Modifier.padding(18.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Text(
                                        if (rendererCrashError != null) "VS Code Renderer Recovery" else "Workspace Endpoint Unreachable",
                                        style = MaterialTheme.typography.titleMedium,
                                    )
                                    Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(onClick = {
                                            if (rendererCrashError != null) {
                                                rendererCrashError = null
                                                crashCount = 0
                                                useSoftwareLayer = true
                                                webViewGeneration += 1
                                            } else {
                                                connectionError = null
                                                if (isLoopbackUrl(targetUrl)) {
                                                    readinessRetryNonce += 1
                                                } else {
                                                    approvedLoadUrl = targetUrl
                                                    webViewRef?.loadUrl(targetUrl)
                                                }
                                            }
                                        }) {
                                            Text(if (rendererCrashError != null) "Reload Safe Mode" else "Retry")
                                        }
                                        val fallback = fallbackPreviewUrl
                                        if (rendererCrashError == null && !fallback.isNullOrBlank() && targetUrl != fallback) {
                                            OutlinedButton(onClick = {
                                                setMode(WorkspaceHubMode.PORT_PREVIEW)
                                                connectionError = null
                                                targetUrl = fallback
                                                approvedLoadUrl = fallback
                                                atomicUrl.set(fallback)
                                                webViewRef?.loadUrl(fallback)
                                            }) {
                                                Text("Preview App")
                                            }
                                        }
                                        OutlinedButton(onClick = { drawerOpen = true }) {
                                            Text("Switch Mode")
                                        }
                                        OutlinedButton(onClick = onExit) {
                                            Text("Exit")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Docked Extra Keys Toolbar at the bottom (respects adjustResize + imePadding so VS Code status bar stays clear)
                ExtraKeysToolbar(
                    expanded = showExtraKeys,
                    ctrlArmed = ctrlArmed,
                    altArmed = altArmed,
                    onToggleExpanded = { showExtraKeys = !showExtraKeys },
                    onKeyPressed = { key ->
                        when (key.id) {
                            "ctrl" -> ctrlArmed = !ctrlArmed
                            "alt" -> altArmed = !altArmed
                            else -> {
                                WebViewKeyInjector.injectKey(webViewRef, key, ctrlArmed, altArmed)
                                ctrlArmed = false
                                altArmed = false
                            }
                        }
                    },
                )
            }

            // Edge-Swipe Mode Switcher Drawer (replaces top chrome completely)
            WorkspaceEdgeDrawerOverlay(
                isOpen = drawerOpen,
                activeMode = activeMode,
                currentUrl = targetUrl,
                desktopUserAgent = desktopUserAgent,
                showExtraKeys = showExtraKeys,
                serviceState = serviceState,
                codespaces = codespaces,
                isCodespaceBusy = isCodespaceBusy,
                codespaceStatusNote = codespaceStatusNote,
                isGitHubSignedIn = isGitHubSignedIn,
                aiLocalhostSession = aiLocalhostSession,
                terminalLines = terminalLines,
                activeLocalPorts = serverStatuses.keys.sorted(),
                onOpenChange = { drawerOpen = it },
                onSelectMode = { setMode(it) },
                onToggleDesktopUa = { desktopUserAgent = it },
                onToggleExtraKeys = { showExtraKeys = it },
                onToggleWakeLock = { enabled ->
                    if (!serviceState.isRunning) {
                        LocalWorkspaceService.start(
                            context = context,
                            port = aiLocalhostSession?.port ?: 8080,
                            modeLabel = activeMode.label,
                            wakeLockEnabled = enabled,
                        )
                    } else {
                        LocalWorkspaceService.setWakeLockEnabled(context, enabled)
                    }
                },
                onConnectGitHubPat = { pat ->
                    scope.launch {
                        isCodespaceBusy = true
                        gitHubService.verifyAndFetchUser(pat)
                            .onSuccess { user ->
                                isGitHubSignedIn = true
                                codespaceStatusNote = "Signed in as @$user. Loading Codespaces..."
                                gitHubService.listCodespaces()
                                    .onSuccess { codespaces = it; codespaceStatusNote = "Loaded ${it.size} Codespace(s) for @$user." }
                                    .onFailure { codespaceStatusNote = it.message }
                            }
                            .onFailure { err ->
                                codespaceStatusNote = err.message ?: "GitHub PAT verification failed"
                            }
                        isCodespaceBusy = false
                    }
                },
                onFetchCodespacesForInput = { rawInput ->
                    scope.launch {
                        isCodespaceBusy = true
                        codespaceStatusNote = null
                        val trimmed = rawInput.trim()
                        if (trimmed.isEmpty()) {
                            if (gitHubService.getStoredToken().isBlank()) {
                                isGitHubSignedIn = false
                                codespaceStatusNote = "GitHub Sign-In required: enter PAT below to list Codespaces."
                            } else {
                                gitHubService.listCodespaces()
                                    .onSuccess {
                                        codespaces = it
                                        codespaceStatusNote = "Loaded ${it.size} Codespace(s)."
                                    }
                                    .onFailure { codespaceStatusNote = it.message ?: "Failed to list Codespaces" }
                            }
                        } else {
                            when (val parsed = gitHubService.parseRepoOrCodespaceUrl(trimmed)) {
                                null -> codespaceStatusNote = "Enter owner/repo, https://github.com/<owner>/<repo>, or *.github.dev URL."
                                else -> when (parsed.kind) {
                                    GitHubService.ParsedInputKind.REPOSITORY -> {
                                        if (gitHubService.getStoredToken().isBlank()) {
                                            isGitHubSignedIn = false
                                            codespaceStatusNote = "Sign in to GitHub below to fetch Codespaces for ${parsed.owner}/${parsed.repo}."
                                        } else {
                                            gitHubService.listRepoCodespaces(parsed.owner, parsed.repo)
                                                .onSuccess {
                                                    codespaces = it
                                                    codespaceStatusNote = "Repo ${parsed.owner}/${parsed.repo}: ${it.size} Codespace(s)."
                                                }
                                                .onFailure { codespaceStatusNote = it.message ?: "Repo lookup failed" }
                                        }
                                    }
                                    GitHubService.ParsedInputKind.CODESPACE_DIRECT_URL -> {
                                        setMode(WorkspaceHubMode.GITHUB_CODESPACES)
                                        targetUrl = parsed.directCodespaceUrl
                                        approvedLoadUrl = parsed.directCodespaceUrl
                                        connectionError = null
                                        drawerOpen = false
                                    }
                                    GitHubService.ParsedInputKind.CODESPACE_NAME -> {
                                        if (gitHubService.getStoredToken().isBlank()) {
                                            isGitHubSignedIn = false
                                            codespaceStatusNote = "Sign in to GitHub below before starting ${parsed.codespaceName}."
                                        } else {
                                            gitHubService.launchCodespaceAndWaitReady(parsed.codespaceName)
                                                .onSuccess { cs ->
                                                    setMode(WorkspaceHubMode.GITHUB_CODESPACES)
                                                    targetUrl = cs.webUrl
                                                    approvedLoadUrl = cs.webUrl
                                                    connectionError = null
                                                    drawerOpen = false
                                                }
                                                .onFailure { codespaceStatusNote = it.message ?: "Unable to start Codespace" }
                                        }
                                    }
                                }
                            }
                        }
                        isCodespaceBusy = false
                    }
                },
                onLaunchCodespace = { cs ->
                    scope.launch {
                        isCodespaceBusy = true
                        codespaceStatusNote = "Starting ${cs.displayName}..."
                        gitHubService.launchCodespaceAndWaitReady(cs.name)
                            .onSuccess { ready ->
                                setMode(WorkspaceHubMode.GITHUB_CODESPACES)
                                targetUrl = ready.webUrl
                                approvedLoadUrl = ready.webUrl
                                connectionError = null
                                drawerOpen = false
                            }
                            .onFailure { codespaceStatusNote = it.message ?: "Unable to start ${cs.displayName}" }
                        isCodespaceBusy = false
                    }
                },
                onOpenOfficialVsCodeWeb = {
                    val url = "https://vscode.dev"
                    connectionError = null
                    setMode(WorkspaceHubMode.GITHUB_CODESPACES)
                    targetUrl = url
                    approvedLoadUrl = url
                    atomicUrl.set(url)
                    webViewRef?.loadUrl(url)
                    drawerOpen = false
                },
                onLaunchAiLocalhost = { preferredPort ->
                    scope.launch {
                        val session = runtime.startLocalCodeServerWorkspace(
                            scope = EnvironmentScope.USER_FACING,
                            workspaceSlug = workspaceSlug,
                            preferredPort = preferredPort,
                            wakeLockEnabled = serviceState.wakeLockHeld,
                            mode = WorkspaceHubMode.AI_LOCALHOST,
                        )
                        aiLocalhostSession = session
                        fallbackPreviewUrl = session.fallbackPreviewUrl
                        setMode(WorkspaceHubMode.AI_LOCALHOST)
                        targetUrl = session.workbenchUrl
                        readinessRetryNonce += 1
                        drawerOpen = false
                    }
                },
                onRunDrawerTerminalCommand = { cmd ->
                    terminalLines += "$ $cmd"
                    scope.launch {
                        val res = runtime.executeCommand(cmd, EnvironmentScope.USER_FACING, workspaceSlug)
                        if (res.stdout.isNotBlank()) terminalLines += res.stdout.trimEnd()
                        if (res.stderr.isNotBlank()) terminalLines += "ERR: ${res.stderr.trimEnd()}"
                    }
                },
                onOpenPortInWebView = { port ->
                    LocalWorkspaceService.start(
                        context = context,
                        port = port,
                        modeLabel = activeMode.label,
                        wakeLockEnabled = serviceState.wakeLockHeld,
                    )
                    val next = "http://127.0.0.1:$port"
                    targetUrl = next
                    readinessRetryNonce += 1
                    connectionError = null
                    drawerOpen = false
                },
                onReloadWebView = {
                    connectionError = null
                    if (isLoopbackUrl(targetUrl)) {
                        readinessRetryNonce += 1
                    } else {
                        webViewRef?.loadUrl(targetUrl)
                    }
                },
                onExitWorkspace = onExit,
            )
        }
    }
}
