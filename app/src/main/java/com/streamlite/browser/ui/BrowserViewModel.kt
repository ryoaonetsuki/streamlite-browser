package com.streamlite.browser.ui

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.webkit.CookieManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.streamlite.browser.downloader.VideoDownloader
import com.streamlite.browser.model.DetectedVideo
import com.streamlite.browser.model.DownloadTask
import com.streamlite.browser.model.QuickBookmark
import com.streamlite.browser.model.StreamType
import com.streamlite.browser.player.VideoPlayerActivity
import com.streamlite.browser.sniffer.AdBlocker
import com.streamlite.browser.sniffer.VideoSniffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class BrowserUiState(
    val isHomeVisible: Boolean = true,
    val currentUrl: String = "",
    val addressBarText: String = "",
    val pageTitle: String = "StreamLite",
    val progress: Int = 0,
    val isLoading: Boolean = false,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val adBlockEnabled: Boolean = true,
    val blockedOnPageCount: Int = 0,
    val totalBlockedCount: Int = 0,
    val adBlockRuleCount: Int = 0,
    val isUpdatingFilters: Boolean = false,
    val isVideoPlaying: Boolean = false,
    val hasVideoPlayedOnPage: Boolean = false,
    val overlayDismissedForCurrentPlay: Boolean = false,
    val detectedVideos: List<DetectedVideo> = emptyList(),
    val activeVideo: DetectedVideo? = null,
    val showDetectedSheet: Boolean = false,
    val showDownloadsSheet: Boolean = false,
    val showAdBlockSheet: Boolean = false,
    val showProxySheet: Boolean = false,
    val proxyHost: String = "",
    val proxyPort: Int = 8080,
    val autoProxyEnabled: Boolean = true,
    val toastMessage: String? = null
) {
    val shouldShowOverlayButtons: Boolean
        get() = !isHomeVisible &&
            !overlayDismissedForCurrentPlay &&
            (isVideoPlaying || hasVideoPlayedOnPage) &&
            activeVideo != null
}

class BrowserViewModel(application: Application) : AndroidViewModel(application) {

    val downloader = VideoDownloader(application.applicationContext)
    val downloadTasks: StateFlow<List<DownloadTask>> = downloader.tasks

    private val _uiState = MutableStateFlow(BrowserUiState())
    val uiState: StateFlow<BrowserUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            AdBlocker.init(application.applicationContext)
            _uiState.update { it.copy(adBlockRuleCount = AdBlocker.ruleCount()) }
        }
    }

    val quickBookmarks = listOf(
        QuickBookmark(
            title = "Google",
            subtitle = "Search any site",
            url = "https://www.google.com"
        ),
        QuickBookmark(
            title = "HLS.js Demo",
            subtitle = "Open-source M3U8 test player",
            url = "https://hlsjs.video-dev.org/demo/"
        ),
        QuickBookmark(
            title = "Video.js Demo",
            subtitle = "HTML5 MP4 & stream test",
            url = "https://videojs.com/"
        ),
        QuickBookmark(
            title = "Internet Archive",
            subtitle = "Open-source & public domain videos",
            url = "https://archive.org/details/movies"
        )
    )

    // Built-in free public proxy list (auto-rotated for protected video playback)
    val builtInProxies = listOf(
        "51.158.68.68:8811",
        "51.89.181.7:3128",
        "13.89.212.120:3128",
        "3.139.78.83:8080",
        "18.136.18.182:8080",
        "15.206.225.25:80",
        "54.209.220.160:80",
        "52.90.4.186:3128",
        "35.164.187.34:3128",
        "13.233.160.45:8080"
    )

    fun normalizeUrl(rawInput: String): String {
        val trimmed = rawInput.trim()
        if (trimmed.isBlank()) return "https://www.google.com"
        if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return trimmed
        }
        if (!trimmed.contains(" ") && trimmed.contains(".")) {
            return "https://$trimmed"
        }
        val encoded = URLEncoder.encode(trimmed, "UTF-8")
        return "https://www.google.com/search?q=$encoded"
    }

    fun onAddressBarChanged(text: String) {
        _uiState.update { it.copy(addressBarText = text) }
    }

    fun onNavigateRequested(rawInput: String): String {
        val targetUrl = normalizeUrl(rawInput)
        _uiState.update {
            it.copy(
                isHomeVisible = false,
                currentUrl = targetUrl,
                addressBarText = targetUrl,
                blockedOnPageCount = 0,
                isVideoPlaying = false,
                hasVideoPlayedOnPage = false,
                overlayDismissedForCurrentPlay = false,
                detectedVideos = emptyList(),
                activeVideo = null
            )
        }
        return targetUrl
    }

    fun goHome() {
        _uiState.update {
            it.copy(
                isHomeVisible = true,
                currentUrl = "",
                addressBarText = "",
                pageTitle = "StreamLite",
                progress = 0,
                isLoading = false,
                blockedOnPageCount = 0,
                isVideoPlaying = false,
                hasVideoPlayedOnPage = false,
                overlayDismissedForCurrentPlay = false,
                detectedVideos = emptyList(),
                activeVideo = null
            )
        }
    }

    fun onPageStarted(url: String) {
        _uiState.update { state ->
            val hostChanged = runCatching {
                Uri.parse(state.currentUrl).host != Uri.parse(url).host ||
                    Uri.parse(state.currentUrl).path != Uri.parse(url).path
            }.getOrDefault(true)

            state.copy(
                isHomeVisible = false,
                currentUrl = url,
                addressBarText = url,
                isLoading = true,
                blockedOnPageCount = if (hostChanged) 0 else state.blockedOnPageCount,
                isVideoPlaying = if (hostChanged) false else state.isVideoPlaying,
                hasVideoPlayedOnPage = if (hostChanged) false else state.hasVideoPlayedOnPage,
                overlayDismissedForCurrentPlay = if (hostChanged) false else state.overlayDismissedForCurrentPlay,
                detectedVideos = if (hostChanged) emptyList() else state.detectedVideos,
                activeVideo = if (hostChanged) null else state.activeVideo
            )
        }
    }

    fun onPageProgress(progress: Int) {
        _uiState.update {
            it.copy(
                progress = progress,
                isLoading = progress in 1..99
            )
        }
    }

    fun onPageTitle(title: String?) {
        if (!title.isNullOrBlank()) {
            _uiState.update { it.copy(pageTitle = title) }
        }
    }

    fun onNavigationStateChanged(canGoBack: Boolean, canGoForward: Boolean) {
        _uiState.update {
            it.copy(canGoBack = canGoBack, canGoForward = canGoForward)
        }
    }

    fun toggleAdBlock() {
        _uiState.update { state ->
            val next = !state.adBlockEnabled
            state.copy(
                adBlockEnabled = next,
                toastMessage = if (next) "AdBlocker enabled" else "AdBlocker paused"
            )
        }
    }

    fun incrementBlockedCount() {
        _uiState.update {
            it.copy(
                blockedOnPageCount = it.blockedOnPageCount + 1,
                totalBlockedCount = it.totalBlockedCount + 1
            )
        }
    }

    fun setShowAdBlockSheet(show: Boolean) {
        _uiState.update { it.copy(showAdBlockSheet = show) }
    }

    fun syncAdBlockFilters() {
        if (_uiState.value.isUpdatingFilters) return
        _uiState.update { it.copy(isUpdatingFilters = true) }
        viewModelScope.launch {
            val result = AdBlocker.updateFilterLists(getApplication())
            _uiState.update { state ->
                result.fold(
                    onSuccess = { count ->
                        state.copy(
                            isUpdatingFilters = false,
                            adBlockRuleCount = count,
                            toastMessage = "Filter lists synced ($count domains)"
                        )
                    },
                    onFailure = { err ->
                        state.copy(
                            isUpdatingFilters = false,
                            toastMessage = "Sync failed: ${err.message ?: "Network error"}"
                        )
                    }
                )
            }
        }
    }

    fun handleWebMessage(rawJson: String, userAgent: String) {
        val obj = runCatching { JSONObject(rawJson) }.getOrNull() ?: return
        val event = obj.optString("event")
        val pageUrl = _uiState.value.currentUrl
        val referer = obj.optString("referer").ifBlank { pageUrl }
        val cookie = if (referer.isNotBlank()) {
            runCatching { CookieManager.getInstance().getCookie(referer) }.getOrNull()
        } else null
        val headers = VideoSniffer.sanitizeHeaders(null, referer, userAgent, cookie)

        when (event) {
            "stream" -> {
                val url = obj.optString("url")
                val title = obj.optString("title")
                val typeHint = obj.optString("streamType")
                val isMaster = obj.optBoolean("isMaster", false)
                val explicitType = parseStreamTypeHint(typeHint)
                onStreamDetected(
                    url = url,
                    headers = headers,
                    titleHint = title,
                    explicitType = explicitType,
                    isMasterPlaylist = isMaster
                )
            }
            "playState" -> {
                val isPlaying = obj.optBoolean("isPlaying", false)
                val src = obj.optString("src")
                val title = obj.optString("title")
                val duration = obj.optDouble("duration", -1.0)
                onVideoPlayStateChanged(
                    isPlaying = isPlaying,
                    srcUrl = src,
                    titleHint = title,
                    durationSeconds = duration,
                    referer = referer,
                    userAgent = userAgent
                )
            }
        }
    }

    private fun parseStreamTypeHint(hint: String): StreamType? = when (hint.uppercase()) {
        "HLS" -> StreamType.HLS
        "DASH" -> StreamType.DASH
        "MP4" -> StreamType.MP4
        "WEBM" -> StreamType.WEBM
        "OTHER" -> StreamType.OTHER
        else -> null
    }

    fun onStreamDetected(
        url: String,
        headers: Map<String, String>,
        titleHint: String = "",
        allowFallbackType: Boolean = false,
        explicitType: StreamType? = null,
        isMasterPlaylist: Boolean = false,
        isLikelyAd: Boolean = false
    ) {
        if (url.isBlank() || url.startsWith("blob:", true) || url.startsWith("data:", true)) return
        val currentPageUrl = _uiState.value.currentUrl
        if (_uiState.value.adBlockEnabled && AdBlocker.isBlocked(url, currentPageUrl)) {
            return
        }

        val type = explicitType
            ?: VideoSniffer.classifyStreamUrl(url)
            ?: if (allowFallbackType && (url.startsWith("http://", true) || url.startsWith("https://", true))) {
                StreamType.OTHER
            } else {
                return
            }

        _uiState.update { state ->
            val resolvedTitle = titleHint.ifBlank { state.pageTitle }.ifBlank { "Stream" }
            val existing = state.detectedVideos.firstOrNull { it.url == url }
            val newItem = DetectedVideo(
                url = url,
                title = resolvedTitle,
                type = type,
                headers = headers,
                isMasterPlaylist = isMasterPlaylist || (existing?.isMasterPlaylist == true),
                isLikelyAd = isLikelyAd && (existing?.isLikelyAd != false)
            )

            val updatedList = state.detectedVideos
                .filterNot { it.url == url }
                .let { listOf(newItem) + it }
                .sortedByDescending { streamPriority(it) }

            val best = updatedList.firstOrNull()
            state.copy(
                detectedVideos = updatedList,
                activeVideo = best
            )
        }
    }

    fun onVideoPlayStateChanged(
        isPlaying: Boolean,
        srcUrl: String?,
        titleHint: String,
        durationSeconds: Double = -1.0,
        referer: String = "",
        userAgent: String = ""
    ) {
        val isShortAdClip = durationSeconds > 0.0 && durationSeconds < 25.0
        if (!srcUrl.isNullOrBlank()) {
            val state = _uiState.value
            val effectiveReferer = referer.ifBlank { state.currentUrl }
            val cookie = if (effectiveReferer.isNotBlank()) {
                runCatching { CookieManager.getInstance().getCookie(effectiveReferer) }.getOrNull()
            } else null
            val fallbackHeaders = VideoSniffer.sanitizeHeaders(
                requestHeaders = null,
                pageUrl = effectiveReferer,
                userAgent = userAgent.ifBlank { "Mozilla/5.0" },
                cookie = cookie
            )
            onStreamDetected(
                url = srcUrl,
                headers = fallbackHeaders,
                titleHint = titleHint,
                allowFallbackType = true,
                isLikelyAd = isShortAdClip
            )
        }
        _uiState.update { state ->
            state.copy(
                isVideoPlaying = isPlaying,
                hasVideoPlayedOnPage = state.hasVideoPlayedOnPage || isPlaying,
                overlayDismissedForCurrentPlay = if (isPlaying) false else state.overlayDismissedForCurrentPlay
            )
        }
    }

    fun dismissOverlayForCurrentPlay() {
        _uiState.update { it.copy(overlayDismissedForCurrentPlay = true) }
    }

    fun setShowDetectedSheet(show: Boolean) {
        _uiState.update { it.copy(showDetectedSheet = show) }
    }

    fun setShowDownloadsSheet(show: Boolean) {
        _uiState.update { it.copy(showDownloadsSheet = show) }
    }

    fun copyVideoUrl(context: Context, video: DetectedVideo) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Stream URL", video.url))
        _uiState.update {
            it.copy(toastMessage = "Stream link copied (${video.type.label})")
        }
    }

    fun openFullscreenPlayer(context: Context, video: DetectedVideo) {
        // Resolve master playlist to best variant before playing
        val resolvedUrl = if (video.isMasterPlaylist) {
            resolveMasterPlaylistIfNeeded(video.url, video.headers)
        } else {
            video.url
        }

        // Auto-proxy rotation: use built-in proxy if no manual proxy set
        val (finalProxyHost, finalProxyPort) = if (_uiState.value.proxyHost.isNotBlank()) {
            _uiState.value.proxyHost to _uiState.value.proxyPort
        } else if (_uiState.value.autoProxyEnabled && builtInProxies.isNotEmpty()) {
            // Rotate proxy based on current time (changes every 10 minutes)
            val index = (System.currentTimeMillis() / (10 * 60 * 1000) % builtInProxies.size).toInt()
            val proxy = builtInProxies[index]
            val parts = proxy.split(":")
            parts[0] to parts[1].toInt()
        } else {
            "" to 8080
        }

        val intent = VideoPlayerActivity.createIntent(
            context = context,
            url = resolvedUrl,
            title = video.title,
            headers = video.headers,
            streamType = video.type,
            proxyHost = finalProxyHost,
            proxyPort = finalProxyPort
        )
        context.startActivity(intent)
    }

    fun setProxySettings(host: String, port: Int) {
        _uiState.update { it.copy(proxyHost = host, proxyPort = port) }
        downloader.setProxySettings(host, port)
    }

    fun setShowProxySheet(show: Boolean) {
        _uiState.update { it.copy(showProxySheet = show) }
    }

    fun downloadVideo(video: DetectedVideo) {
        downloader.enqueue(video)
        _uiState.update {
            it.copy(toastMessage = "Downloading ${video.type.label}...")
        }
    }

    fun clearCompletedDownloads() {
        downloader.clearCompleted()
    }

    fun consumeToast() {
        _uiState.update { it.copy(toastMessage = null) }
    }

    private fun streamPriority(video: DetectedVideo): Int {
        if (video.isLikelyAd) return -10
        // Deprioritize master playlists - they're not directly playable
        val masterPenalty = if (video.isMasterPlaylist) -50 else 0
        val base = when (video.type) {
            StreamType.HLS -> 40
            StreamType.DASH -> 30
            StreamType.MP4 -> 20
            StreamType.WEBM -> 10
            StreamType.OTHER -> 5
        }
        return base + masterPenalty
    }

    /**
     * Resolve master HLS playlist to best variant (highest bandwidth).
     * Returns the media playlist URL if successful, or original URL if already a media playlist.
     */
    private fun resolveMasterPlaylistIfNeeded(url: String, headers: Map<String, String>): String {
        if (!url.lowercase().contains(".m3u8")) return url
        return try {
            val client = okhttp3.OkHttpClient.Builder()
                .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
                .build()

            val request = okhttp3.Request.Builder()
                .url(url)
                .headers(okhttp3.Headers.Builder().let { b -> headers.forEach { (k, v) -> b.add(k, v) }; b.build() })
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use url
                val body = response.body?.string() ?: return@use url
                val lines = body.lines().map { it.trim() }

                // If not a master playlist, return as-is
                if (!lines.any { it.startsWith("#EXT-X-STREAM-INF") }) return@use url

                // Parse master playlist for best bandwidth variant
                var bestBandwidth = -1L
                var bestVariantUrl: String? = null

                for (i in lines.indices) {
                    val line = lines[i]
                    if (line.startsWith("#EXT-X-STREAM-INF")) {
                        val bwMatch = java.util.regex.Pattern.compile("BANDWIDTH=(\\d+)").matcher(line)
                        val bw = if (bwMatch.find()) bwMatch.group(1).toLongOrNull() ?: 0L else 0L
                        val nextUri = lines.drop(i + 1).firstOrNull { it.isNotBlank() && !it.startsWith("#") }
                        if (nextUri != null && bw >= bestBandwidth) {
                            bestBandwidth = bw
                            bestVariantUrl = resolveRelativeUrl(url, nextUri)
                        }
                    }
                }

                bestVariantUrl ?: url
            }
        } catch (e: Exception) {
            url
        }
    }

    private fun resolveRelativeUrl(baseUrl: String, relative: String): String {
        return try {
            java.net.URI(baseUrl).resolve(relative).toString()
        } catch (e: Exception) {
            relative
        }
    }
}
