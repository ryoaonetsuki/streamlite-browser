package com.streamlite.browser.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.util.concurrent.CopyOnWriteArraySet
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.streamlite.browser.model.DetectedVideo
import com.streamlite.browser.model.DownloadStatus
import com.streamlite.browser.model.QuickBookmark
import com.streamlite.browser.sniffer.AdBlocker
import com.streamlite.browser.sniffer.VideoSniffer

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BrowserScreen(
    viewModel: BrowserViewModel,
    initialUrl: String? = null
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val uiState by viewModel.uiState.collectAsState()
    val downloadTasks by viewModel.downloadTasks.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    var customHtmlView by remember { mutableStateOf<View?>(null) }
    var customViewCallback by remember { mutableStateOf<WebChromeClient.CustomViewCallback?>(null) }

    val webView = remember {
        WebView(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setLayerType(View.LAYER_TYPE_HARDWARE, null)

            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                mediaPlaybackRequiresUserGesture = false
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                useWideViewPort = true
                loadWithOverviewMode = true
                builtInZoomControls = true
                displayZoomControls = false
                setSupportZoom(true)
            }

            val cookieManager = CookieManager.getInstance()
            cookieManager.setAcceptCookie(true)
            cookieManager.setAcceptThirdPartyCookies(this, true)
        }
    }

    val userAgent = remember { webView.settings.userAgentString.orEmpty() }
    val frameReplyProxies = remember { CopyOnWriteArraySet<JavaScriptReplyProxy>() }

    fun pauseAllVideosInFrames() {
        frameReplyProxies.forEach { proxy ->
            runCatching { proxy.postMessage("pause_videos") }
        }
        webView.evaluateJavascript(
            "document.querySelectorAll('video').forEach(function(v){ try{ v.pause(); }catch(e){} });",
            null
        )
    }

    DisposableEffect(webView) {
        var adBlockScriptHandler: ScriptHandler? = null

        val bridge = object {
            @JavascriptInterface
            fun onStreamDiscovered(url: String, title: String, streamType: String, isMaster: Boolean) {
                mainHandler.post {
                    val pageUrl = viewModel.uiState.value.currentUrl
                    val cookie = if (pageUrl.isNotBlank()) {
                        runCatching { CookieManager.getInstance().getCookie(pageUrl) }.getOrNull()
                    } else null
                    val headers = VideoSniffer.sanitizeHeaders(null, pageUrl, userAgent, cookie)
                    val explicit = when (streamType.uppercase()) {
                        "HLS" -> com.streamlite.browser.model.StreamType.HLS
                        "DASH" -> com.streamlite.browser.model.StreamType.DASH
                        "MP4" -> com.streamlite.browser.model.StreamType.MP4
                        "WEBM" -> com.streamlite.browser.model.StreamType.WEBM
                        "OTHER" -> com.streamlite.browser.model.StreamType.OTHER
                        else -> null
                    }
                    viewModel.onStreamDetected(
                        url = url,
                        headers = headers,
                        titleHint = title,
                        explicitType = explicit,
                        isMasterPlaylist = isMaster
                    )
                }
            }

            @JavascriptInterface
            fun onVideoPlayStateChanged(isPlaying: Boolean, srcUrl: String, title: String, duration: Double) {
                mainHandler.post {
                    viewModel.onVideoPlayStateChanged(
                        isPlaying = isPlaying,
                        srcUrl = srcUrl,
                        titleHint = title,
                        durationSeconds = duration,
                        userAgent = userAgent
                    )
                }
            }
        }

        webView.addJavascriptInterface(bridge, "StreamLiteBridge")

        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.addWebMessageListener(
                webView,
                "StreamLiteMsg",
                setOf("*")
            ) { _, message, _, _, replyProxy ->
                frameReplyProxies.add(replyProxy)
                val data = message.data
                if (!data.isNullOrBlank()) {
                    mainHandler.post {
                        viewModel.handleWebMessage(data, userAgent)
                    }
                }
            }
        }

        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(
                webView,
                VideoSniffer.VIDEO_HOOK_JS,
                setOf("*")
            )
            if (viewModel.uiState.value.adBlockEnabled) {
                adBlockScriptHandler = WebViewCompat.addDocumentStartJavaScript(
                    webView,
                    AdBlocker.COSMETIC_AND_POPUP_BLOCK_JS,
                    setOf("*")
                )
            }
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val targetUrl = request?.url?.toString().orEmpty()
                if (targetUrl.startsWith("intent://", ignoreCase = true) ||
                    targetUrl.startsWith("market://", ignoreCase = true)
                ) {
                    return true
                }
                val pageUrl = viewModel.uiState.value.currentUrl
                if (viewModel.uiState.value.adBlockEnabled && AdBlocker.isBlocked(targetUrl, pageUrl)) {
                    mainHandler.post { viewModel.incrementBlockedCount() }
                    return true
                }
                return false
            }

            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val url = request?.url?.toString().orEmpty()
                val pageUrl = viewModel.uiState.value.currentUrl
                if (url.isNotEmpty() && viewModel.uiState.value.adBlockEnabled && AdBlocker.isBlocked(url, pageUrl)) {
                    mainHandler.post { viewModel.incrementBlockedCount() }
                    return AdBlocker.emptyResponse()
                }
                if (VideoSniffer.classifyStreamUrl(url) != null) {
                    val cookie = if (pageUrl.isNotBlank()) {
                        runCatching { CookieManager.getInstance().getCookie(pageUrl) }.getOrNull()
                    } else null
                    val headers = VideoSniffer.sanitizeHeaders(
                        requestHeaders = request?.requestHeaders,
                        pageUrl = pageUrl,
                        userAgent = userAgent,
                        cookie = cookie
                    )
                    mainHandler.post {
                        viewModel.onStreamDetected(url, headers)
                    }
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                frameReplyProxies.clear()
                if (!url.isNullOrBlank()) {
                    viewModel.onPageStarted(url)
                }
                viewModel.onNavigationStateChanged(
                    canGoBack = view?.canGoBack() == true,
                    canGoForward = view?.canGoForward() == true
                )
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (viewModel.uiState.value.adBlockEnabled) {
                    view?.evaluateJavascript(AdBlocker.COSMETIC_AND_POPUP_BLOCK_JS, null)
                }
                view?.evaluateJavascript(VideoSniffer.VIDEO_HOOK_JS, null)
                viewModel.onNavigationStateChanged(
                    canGoBack = view?.canGoBack() == true,
                    canGoForward = view?.canGoForward() == true
                )
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                if (viewModel.uiState.value.adBlockEnabled) {
                    view?.evaluateJavascript(AdBlocker.COSMETIC_AND_POPUP_BLOCK_JS, null)
                }
                view?.evaluateJavascript(VideoSniffer.VIDEO_HOOK_JS, null)
                viewModel.onNavigationStateChanged(
                    canGoBack = view?.canGoBack() == true,
                    canGoForward = view?.canGoForward() == true
                )
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                viewModel.onPageProgress(newProgress)
            }

            override fun onReceivedTitle(view: WebView?, title: String?) {
                viewModel.onPageTitle(title)
            }

            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                customHtmlView = view
                customViewCallback = callback
            }

            override fun onHideCustomView() {
                customViewCallback?.onCustomViewHidden()
                customViewCallback = null
                customHtmlView = null
            }
        }

        onDispose {
            runCatching { adBlockScriptHandler?.remove() }
            frameReplyProxies.clear()
            webView.destroy()
        }
    }

    LaunchedEffect(initialUrl) {
        if (!initialUrl.isNullOrBlank()) {
            val target = viewModel.onNavigateRequested(initialUrl)
            webView.loadUrl(target)
        }
    }

    LaunchedEffect(uiState.toastMessage) {
        uiState.toastMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.consumeToast()
        }
    }

    BackHandler(enabled = customHtmlView != null || !uiState.isHomeVisible) {
        when {
            customHtmlView != null -> {
                customViewCallback?.onCustomViewHidden()
                customViewCallback = null
                customHtmlView = null
            }
            webView.canGoBack() -> webView.goBack()
            else -> {
                webView.loadUrl("about:blank")
                viewModel.goHome()
            }
        }
    }

    if (customHtmlView != null) {
        AndroidView(
            modifier = Modifier
                .fillMaxSize()
                .background(androidx.compose.ui.graphics.Color.Black),
            factory = { ctx ->
                FrameLayout(ctx).apply {
                    addView(customHtmlView)
                }
            }
        )
        return
    }

    val activeDownloadCount = downloadTasks.count {
        it.status == DownloadStatus.QUEUED || it.status == DownloadStatus.DOWNLOADING
    }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .imePadding(),
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            BrowserTopBar(
                addressText = uiState.addressBarText,
                isHomeVisible = uiState.isHomeVisible,
                isLoading = uiState.isLoading,
                progress = uiState.progress,
                detectedCount = uiState.detectedVideos.size,
                onAddressChange = viewModel::onAddressBarChanged,
                onSubmitUrl = { query ->
                    focusManager.clearFocus()
                    val url = viewModel.onNavigateRequested(query)
                    webView.loadUrl(url)
                },
                onReloadOrStop = {
                    if (uiState.isLoading) {
                        webView.stopLoading()
                    } else if (!uiState.isHomeVisible) {
                        webView.reload()
                    }
                },
                onOpenStreams = { viewModel.setShowDetectedSheet(true) }
            )
        },
        bottomBar = {
            BrowserBottomBar(
                canGoBack = !uiState.isHomeVisible && uiState.canGoBack,
                canGoForward = !uiState.isHomeVisible && uiState.canGoForward,
                adBlockEnabled = uiState.adBlockEnabled,
                blockedOnPageCount = uiState.blockedOnPageCount,
                activeDownloadCount = activeDownloadCount,
                totalDownloadCount = downloadTasks.size,
                onBack = {
                    if (webView.canGoBack()) webView.goBack() else viewModel.goHome()
                },
                onForward = {
                    if (webView.canGoForward()) webView.goForward()
                },
                onHome = {
                    webView.stopLoading()
                    pauseAllVideosInFrames()
                    viewModel.goHome()
                },
                onOpenAdBlock = { viewModel.setShowAdBlockSheet(true) },
                onOpenDownloads = { viewModel.setShowDownloadsSheet(true) },
                onOpenProxy = { viewModel.setShowProxySheet(true) },
                proxyHost = uiState.proxyHost
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (uiState.isHomeVisible) {
                HomeStartPage(
                    bookmarks = viewModel.quickBookmarks,
                    onOpenUrl = { url ->
                        val target = viewModel.onNavigateRequested(url)
                        webView.loadUrl(target)
                    }
                )
            } else {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { webView }
                )
            }

            // Automatic 3-Button Video Overlay (Download, Fullscreen, Copy)
            val activeVideo = uiState.activeVideo
            AnimatedVisibility(
                visible = uiState.shouldShowOverlayButtons && activeVideo != null,
                enter = fadeIn() + slideInVertically(initialOffsetY = { it / 2 }),
                exit = fadeOut() + slideOutVertically(targetOffsetY = { it / 2 }),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 14.dp, bottom = 14.dp)
            ) {
                if (activeVideo != null) {
                    VideoActionOverlayPill(
                        video = activeVideo,
                        onDownload = { viewModel.downloadVideo(activeVideo) },
                        onFullscreen = {
                            pauseAllVideosInFrames()
                            viewModel.openFullscreenPlayer(context, activeVideo)
                        },
                        onCopy = { viewModel.copyVideoUrl(context, activeVideo) },
                        onDismiss = viewModel::dismissOverlayForCurrentPlay
                    )
                }
            }
        }
    }

    if (uiState.showDetectedSheet) {
        DetectedStreamsSheet(
            videos = uiState.detectedVideos,
            onDismiss = { viewModel.setShowDetectedSheet(false) },
            onPlayFullscreen = { video ->
                viewModel.setShowDetectedSheet(false)
                pauseAllVideosInFrames()
                viewModel.openFullscreenPlayer(context, video)
            },
            onDownload = { video ->
                viewModel.downloadVideo(video)
            },
            onCopy = { video ->
                viewModel.copyVideoUrl(context, video)
            }
        )
    }

    if (uiState.showDownloadsSheet) {
        DownloadsSheet(
            context = context,
            tasks = downloadTasks,
            onDismiss = { viewModel.setShowDownloadsSheet(false) },
            onClearCompleted = viewModel::clearCompletedDownloads
        )
    }

    if (uiState.showAdBlockSheet) {
        AdBlockSheet(
            enabled = uiState.adBlockEnabled,
            blockedOnPage = uiState.blockedOnPageCount,
            totalBlocked = uiState.totalBlockedCount,
            ruleCount = uiState.adBlockRuleCount,
            isUpdating = uiState.isUpdatingFilters,
            onDismiss = { viewModel.setShowAdBlockSheet(false) },
            onToggle = viewModel::toggleAdBlock,
            onSyncFilters = viewModel::syncAdBlockFilters
        )
    }

    if (uiState.showProxySheet) {
        ProxySettingsSheet(
            proxyHost = uiState.proxyHost,
            proxyPort = uiState.proxyPort,
            onDismiss = { viewModel.setShowProxySheet(false) },
            onSave = { host, port ->
                viewModel.setShowProxySheet(false)
                viewModel.setProxySettings(host, port)
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProxySettingsSheet(
    proxyHost: String,
    proxyPort: Int,
    onDismiss: () -> Unit,
    onSave: (String, Int) -> Unit
) {
    var host by remember { mutableStateOf(proxyHost) }
    var port by remember { mutableStateOf(proxyPort.toString()) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = "Proxy Settings",
                style = MaterialTheme.typography.titleMedium
            )
            Text(
                text = "ভিডিও প্লে করতে সমস্যা হলে প্রক্সি সার্ভার ব্যবহার করুন।",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            OutlinedTextField(
                value = host,
                onValueChange = { host = it },
                label = { Text("Proxy Host (e.g. proxy.example.com)") },
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = port,
                onValueChange = { port = it },
                label = { Text("Proxy Port (e.g. 8080)") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                TextButton(onClick = onDismiss) {
                    Text("Cancel")
                }
                Button(onClick = {
                    val portNum = port.toIntOrNull() ?: 8080
                    onSave(host, portNum)
                }) {
                    Text("Save")
                }
            }
        }
    }
}

@Composable
private fun VideoActionOverlayPill(
    video: DetectedVideo,
    onDownload: () -> Unit,
    onFullscreen: () -> Unit,
    onCopy: () -> Unit,
    onDismiss: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
        tonalElevation = 8.dp,
        shadowElevation = 10.dp
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            OverlayActionButton(
                icon = Icons.Rounded.Download,
                label = "Download",
                onClick = onDownload
            )
            OverlayActionButton(
                icon = Icons.Rounded.Fullscreen,
                label = "Fullscreen",
                highlighted = true,
                onClick = onFullscreen
            )
            OverlayActionButton(
                icon = Icons.Rounded.ContentCopy,
                label = "Copy",
                onClick = onCopy
            )
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(30.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Hide",
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun OverlayActionButton(
    icon: ImageVector,
    label: String,
    highlighted: Boolean = false,
    onClick: () -> Unit
) {
    val containerColor = if (highlighted) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.primaryContainer
    }
    val contentColor = if (highlighted) {
        MaterialTheme.colorScheme.onPrimary
    } else {
        MaterialTheme.colorScheme.onPrimaryContainer
    }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = containerColor,
        modifier = Modifier
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = contentColor,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = label,
                color = contentColor,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
private fun BrowserTopBar(
    addressText: String,
    isHomeVisible: Boolean,
    isLoading: Boolean,
    progress: Int,
    detectedCount: Int,
    onAddressChange: (String) -> Unit,
    onSubmitUrl: (String) -> Unit,
    onReloadOrStop: () -> Unit,
    onOpenStreams: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp
    ) {
        Column(modifier = Modifier.statusBarsPadding()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp),
                    shape = RoundedCornerShape(22.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = when {
                                isHomeVisible -> Icons.Rounded.Search
                                addressText.startsWith("https://") -> Icons.Rounded.Lock
                                else -> Icons.Rounded.Public
                            },
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Box(
                            modifier = Modifier.weight(1f),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            if (addressText.isEmpty()) {
                                Text(
                                    text = "Search or enter URL...",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            BasicTextField(
                                value = addressText,
                                onValueChange = onAddressChange,
                                singleLine = true,
                                textStyle = TextStyle(
                                    color = MaterialTheme.colorScheme.onSurface,
                                    fontSize = 14.sp
                                ),
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                                keyboardActions = KeyboardActions(
                                    onGo = { onSubmitUrl(addressText) }
                                ),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        if (!isHomeVisible) {
                            IconButton(
                                onClick = onReloadOrStop,
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(
                                    imageVector = if (isLoading) Icons.Rounded.Close else Icons.Rounded.Refresh,
                                    contentDescription = if (isLoading) "Stop" else "Reload",
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }

                IconButton(onClick = onOpenStreams) {
                    BadgedBox(
                        badge = {
                            if (detectedCount > 0) {
                                Badge { Text(detectedCount.toString()) }
                            }
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.VideoLibrary,
                            contentDescription = "Detected Videos",
                            tint = if (detectedCount > 0) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                }
            }

            if (isLoading) {
                LinearProgressIndicator(
                    progress = { (progress / 100f).coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp)
                )
            }
        }
    }
}

@Composable
private fun BrowserBottomBar(
    canGoBack: Boolean,
    canGoForward: Boolean,
    adBlockEnabled: Boolean,
    blockedOnPageCount: Int,
    activeDownloadCount: Int,
    totalDownloadCount: Int,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onHome: () -> Unit,
    onOpenAdBlock: () -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenProxy: () -> Unit,
    proxyHost: String = ""
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 4.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .height(54.dp)
                .padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.SpaceAround,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack, enabled = canGoBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Back"
                )
            }
            IconButton(onClick = onForward, enabled = canGoForward) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                    contentDescription = "Forward"
                )
            }
            IconButton(onClick = onHome) {
                Icon(
                    imageVector = Icons.Rounded.Home,
                    contentDescription = "Home"
                )
            }
            IconButton(onClick = onOpenAdBlock) {
                BadgedBox(
                    badge = {
                        if (adBlockEnabled && blockedOnPageCount > 0) {
                            Badge { Text(blockedOnPageCount.toString()) }
                        }
                    }
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Shield,
                        contentDescription = "AdBlocker",
                        tint = if (adBlockEnabled) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
            }
            IconButton(onClick = onOpenDownloads) {
                BadgedBox(
                    badge = {
                        if (activeDownloadCount > 0) {
                            Badge { Text(activeDownloadCount.toString()) }
                        } else if (totalDownloadCount > 0) {
                            Badge(containerColor = MaterialTheme.colorScheme.secondary) {
                                Text(totalDownloadCount.toString())
                            }
                        }
                    }
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Download,
                        contentDescription = "Downloads"
                    )
                }
            }
            IconButton(onClick = onOpenProxy) {
                BadgedBox(
                    badge = {
                        if (proxyHost.isNotBlank()) {
                            Badge { Text("P") }
                        }
                    }
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Lock,
                        contentDescription = "Proxy Settings",
                        tint = if (proxyHost.isNotBlank()) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun HomeStartPage(
    bookmarks: List<QuickBookmark>,
    onOpenUrl: (String) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(modifier = Modifier.height(28.dp))

        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.size(64.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Rounded.Public,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(34.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))
        Text(
            text = "StreamLite Browser",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "Play any web video to pop up Download, Fullscreen & Copy controls automatically.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(modifier = Modifier.height(28.dp))

        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            contentPadding = PaddingValues(4.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(bookmarks) { item ->
                Card(
                    onClick = { onOpenUrl(item.url) },
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp)
                    ) {
                        Text(
                            text = item.title,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = item.subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}
