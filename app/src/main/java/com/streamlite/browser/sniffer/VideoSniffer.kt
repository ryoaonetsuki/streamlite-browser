package com.streamlite.browser.sniffer

import android.net.Uri
import com.streamlite.browser.model.StreamType

/**
 * Classifies network & DOM stream URLs and supplies the WebView JavaScript hook
 * for detecting HTML5 video playback and dynamically fetched stream manifests.
 */
object VideoSniffer {

    private val ignoredSegmentExtensions = listOf(".ts", ".m4s", ".aac", ".vtt", ".srt", ".key")

    fun classifyStreamUrl(rawUrl: String): StreamType? {
        if (rawUrl.isBlank() || rawUrl.startsWith("blob:", ignoreCase = true) || rawUrl.startsWith("data:", ignoreCase = true)) {
            return null
        }

        val lower = rawUrl.lowercase()
        val path = runCatching { Uri.parse(lower).path.orEmpty() }.getOrDefault(lower)

        // Ignore individual HLS/DASH media chunks so we capture the master/variant playlist instead
        if (ignoredSegmentExtensions.any { path.endsWith(it) }) {
            return null
        }

        return when {
            path.endsWith(".m3u8") || lower.contains(".m3u8?") || lower.contains("format=m3u8") -> StreamType.HLS
            path.endsWith(".mpd") || lower.contains(".mpd?") -> StreamType.DASH
            path.endsWith(".mp4") || lower.contains(".mp4?") || lower.contains("mime=video/mp4") -> StreamType.MP4
            path.endsWith(".webm") || lower.contains(".webm?") || lower.contains("mime=video/webm") -> StreamType.WEBM
            path.endsWith(".m4v") || path.endsWith(".mov") || path.endsWith(".mkv") -> StreamType.OTHER
            else -> null
        }
    }

    fun sanitizeHeaders(
        requestHeaders: Map<String, String>?,
        pageUrl: String?,
        userAgent: String,
        cookie: String?
    ): Map<String, String> {
        val result = linkedMapOf<String, String>()
        if (!requestHeaders.isNullOrEmpty()) {
            requestHeaders["Referer"]?.let { result["Referer"] = it }
            requestHeaders["referer"]?.let { result["Referer"] = it }
            requestHeaders["Origin"]?.let { result["Origin"] = it }
            requestHeaders["origin"]?.let { result["Origin"] = it }
        }
        if (!result.containsKey("Referer") && !pageUrl.isNullOrBlank()) {
            result["Referer"] = pageUrl
        }
        result["User-Agent"] = userAgent
        if (!cookie.isNullOrBlank()) {
            result["Cookie"] = cookie
        }
        return result
    }

    /**
     * Injected into every page after load/navigation.
     * Hooks <video> play/pause events, <source> tags, fetch(), and XMLHttpRequest
     * so both direct <video> streams and dynamically fetched HLS/MP4 manifests are captured.
     */
    val VIDEO_HOOK_JS: String = """
        (function() {
            if (window.__streamLiteHookInstalled) {
                if (typeof window.__streamLiteScanVideos === 'function') {
                    window.__streamLiteScanVideos();
                }
                return;
            }
            window.__streamLiteHookInstalled = true;

            function reportStream(url) {
                try {
                    if (typeof url === 'string' && url.length > 8 && !url.startsWith('blob:') && !url.startsWith('data:')) {
                        if (window.StreamLiteBridge && window.StreamLiteBridge.onStreamDiscovered) {
                            window.StreamLiteBridge.onStreamDiscovered(url, document.title || '');
                        }
                    }
                } catch (e) {}
            }

            function extractVideoSrc(video) {
                if (!video) return '';
                if (video.currentSrc && !video.currentSrc.startsWith('blob:')) return video.currentSrc;
                if (video.src && !video.src.startsWith('blob:')) return video.src;
                var sources = video.querySelectorAll('source');
                for (var i = 0; i < sources.length; i++) {
                    if (sources[i].src && !sources[i].src.startsWith('blob:')) {
                        return sources[i].src;
                    }
                }
                return video.currentSrc || video.src || '';
            }

            function bindVideo(video) {
                if (!video || video.dataset.streamLiteBound === '1') return;
                video.dataset.streamLiteBound = '1';

                var initialSrc = extractVideoSrc(video);
                if (initialSrc) reportStream(initialSrc);

                video.addEventListener('loadedmetadata', function() {
                    var src = extractVideoSrc(video);
                    if (src) reportStream(src);
                });

                video.addEventListener('play', function() {
                    var src = extractVideoSrc(video);
                    if (src) reportStream(src);
                    if (window.StreamLiteBridge && window.StreamLiteBridge.onVideoPlayStateChanged) {
                        window.StreamLiteBridge.onVideoPlayStateChanged(true, src, document.title || '');
                    }
                });

                video.addEventListener('playing', function() {
                    var src = extractVideoSrc(video);
                    if (src) reportStream(src);
                    if (window.StreamLiteBridge && window.StreamLiteBridge.onVideoPlayStateChanged) {
                        window.StreamLiteBridge.onVideoPlayStateChanged(true, src, document.title || '');
                    }
                });

                video.addEventListener('pause', function() {
                    var anyPlaying = false;
                    document.querySelectorAll('video').forEach(function(v) {
                        if (!v.paused && !v.ended) anyPlaying = true;
                    });
                    if (!anyPlaying && window.StreamLiteBridge && window.StreamLiteBridge.onVideoPlayStateChanged) {
                        window.StreamLiteBridge.onVideoPlayStateChanged(false, extractVideoSrc(video), document.title || '');
                    }
                });

                video.addEventListener('ended', function() {
                    if (window.StreamLiteBridge && window.StreamLiteBridge.onVideoPlayStateChanged) {
                        window.StreamLiteBridge.onVideoPlayStateChanged(false, extractVideoSrc(video), document.title || '');
                    }
                });
            }

            window.__streamLiteScanVideos = function() {
                document.querySelectorAll('video').forEach(bindVideo);
            };

            // Hook fetch() to detect dynamic .m3u8 / .mpd / .mp4 requests
            var origFetch = window.fetch;
            if (origFetch) {
                window.fetch = function(input, init) {
                    try {
                        var url = (typeof input === 'string') ? input : (input && input.url ? input.url : '');
                        if (url && (url.indexOf('.m3u8') !== -1 || url.indexOf('.mpd') !== -1 || url.indexOf('.mp4') !== -1)) {
                            reportStream(url);
                        }
                    } catch (e) {}
                    return origFetch.apply(this, arguments);
                };
            }

            // Hook XMLHttpRequest.open()
            var origOpen = XMLHttpRequest.prototype.open;
            XMLHttpRequest.prototype.open = function(method, url) {
                try {
                    if (typeof url === 'string' && (url.indexOf('.m3u8') !== -1 || url.indexOf('.mpd') !== -1 || url.indexOf('.mp4') !== -1)) {
                        var absUrl = new URL(url, window.location.href).href;
                        reportStream(absUrl);
                    }
                } catch (e) {}
                return origOpen.apply(this, arguments);
            };

            window.__streamLiteScanVideos();

            var observer = new MutationObserver(function(mutations) {
                mutations.forEach(function(m) {
                    m.addedNodes.forEach(function(node) {
                        if (node.nodeType === 1) {
                            if (node.tagName === 'VIDEO') {
                                bindVideo(node);
                            } else if (node.querySelectorAll) {
                                node.querySelectorAll('video').forEach(bindVideo);
                            }
                        }
                    });
                });
            });

            if (document.body) {
                observer.observe(document.body, { childList: true, subtree: true });
            }
        })();
    """.trimIndent()
}
