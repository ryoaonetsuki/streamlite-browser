package com.streamlite.browser.sniffer

import android.net.Uri
import com.streamlite.browser.model.StreamType

/**
 * Classifies network, MIME-type, and manifest-content stream URLs and supplies
 * the document-start WebView JavaScript hook for all frames (including cross-origin iframes).
 */
object VideoSniffer {

    private val ignoredSegmentExtensions = listOf(".ts", ".m4s", ".aac", ".vtt", ".srt", ".key")

    fun classifyStreamUrl(rawUrl: String): StreamType? {
        if (rawUrl.isBlank() ||
            rawUrl.startsWith("blob:", ignoreCase = true) ||
            rawUrl.startsWith("data:", ignoreCase = true)
        ) {
            return null
        }

        val lower = rawUrl.lowercase()
        val path = runCatching { Uri.parse(lower).path.orEmpty() }.getOrDefault(lower)

        // Ignore individual HLS/DASH media segments so we capture the master/variant playlist instead
        if (ignoredSegmentExtensions.any { path.endsWith(it) }) {
            return null
        }

        return when {
            path.endsWith(".m3u8") || lower.contains(".m3u8?") || lower.contains("format=m3u8") || lower.contains("type=m3u8") -> StreamType.HLS
            path.endsWith(".mpd") || lower.contains(".mpd?") || lower.contains("format=mpd") -> StreamType.DASH
            path.endsWith(".mp4") || lower.contains(".mp4?") || lower.contains("mime=video/mp4") || lower.contains("mime=video%2fmp4") -> StreamType.MP4
            path.endsWith(".webm") || lower.contains(".webm?") || lower.contains("mime=video/webm") || lower.contains("mime=video%2fwebm") -> StreamType.WEBM
            path.endsWith(".m4v") || path.endsWith(".mov") || path.endsWith(".mkv") ||
                path.endsWith(".flv") || path.endsWith(".avi") || path.endsWith(".3gp") ||
                path.endsWith(".ogv") || lower.contains("mime=video/") || lower.contains("mime=video%2f") -> StreamType.OTHER
            else -> null
        }
    }

    fun classifyContentType(contentType: String?): StreamType? {
        val ct = contentType?.lowercase() ?: return null
        return when {
            ct.contains("mpegurl") -> StreamType.HLS
            ct.contains("dash+xml") -> StreamType.DASH
            ct.contains("video/mp4") -> StreamType.MP4
            ct.contains("video/webm") -> StreamType.WEBM
            ct.startsWith("video/") -> StreamType.OTHER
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
     * Document-start script injected into EVERY frame (top page + nested cross-origin iframes).
     * - Hooks window.fetch and XMLHttpRequest to sniff Content-Type & #EXTM3U manifest content
     *   (catching extensionless or disguised .txt/.png/.jpg HLS playlists).
     * - Hooks HTMLMediaElement.prototype.play + capture-phase media events to detect playback
     *   across iframes and Shadow DOM.
     * - Listens for "pause_videos" from native Android via StreamLiteMsg when entering Fullscreen.
     */
    val VIDEO_HOOK_JS: String = """
        (function() {
            if (window.__streamLiteHookInstalled) return;
            window.__streamLiteHookInstalled = true;

            function postToNative(payload) {
                try {
                    var json = JSON.stringify(payload);
                    if (window.StreamLiteMsg && window.StreamLiteMsg.postMessage) {
                        window.StreamLiteMsg.postMessage(json);
                        return;
                    }
                    if (window.StreamLiteBridge) {
                        if (payload.event === 'stream' && window.StreamLiteBridge.onStreamDiscovered) {
                            window.StreamLiteBridge.onStreamDiscovered(
                                payload.url || '',
                                payload.title || '',
                                payload.streamType || '',
                                !!payload.isMaster
                            );
                        } else if (payload.event === 'playState' && window.StreamLiteBridge.onVideoPlayStateChanged) {
                            window.StreamLiteBridge.onVideoPlayStateChanged(
                                !!payload.isPlaying,
                                payload.src || '',
                                payload.title || '',
                                typeof payload.duration === 'number' ? payload.duration : -1
                            );
                        }
                    }
                } catch (e) {}
            }

            try {
                if (window.StreamLiteMsg) {
                    window.StreamLiteMsg.onmessage = function(ev) {
                        if (ev && ev.data === 'pause_videos') {
                            document.querySelectorAll('video').forEach(function(v) {
                                try { v.pause(); } catch (e) {}
                            });
                        }
                    };
                }
            } catch (e) {}

            function toAbsUrl(raw) {
                try {
                    return new URL(raw, window.location.href).href;
                } catch (e) {
                    return raw || '';
                }
            }

            function reportStream(url, streamType, isMaster) {
                if (!url || typeof url !== 'string') return;
                var abs = toAbsUrl(url);
                if (!abs || abs.indexOf('blob:') === 0 || abs.indexOf('data:') === 0) return;
                // Ignore individual .ts/.m4s chunks
                var cleanPath = abs.split('?')[0].toLowerCase();
                if (cleanPath.endsWith('.ts') || cleanPath.endsWith('.m4s') || cleanPath.endsWith('.vtt') || cleanPath.endsWith('.key')) return;

                postToNative({
                    event: 'stream',
                    url: abs,
                    streamType: streamType || '',
                    isMaster: !!isMaster,
                    referer: window.location.href || '',
                    title: document.title || ''
                });
            }

            function checkUrlHint(url) {
                if (!url || typeof url !== 'string') return '';
                var lower = url.toLowerCase();
                if (lower.indexOf('.m3u8') !== -1 || lower.indexOf('format=m3u8') !== -1) return 'HLS';
                if (lower.indexOf('.mpd') !== -1 || lower.indexOf('format=mpd') !== -1) return 'DASH';
                if (lower.indexOf('.mp4') !== -1 || lower.indexOf('video/mp4') !== -1 || lower.indexOf('video%2fmp4') !== -1) return 'MP4';
                if (lower.indexOf('.webm') !== -1 || lower.indexOf('video/webm') !== -1 || lower.indexOf('video%2fwebm') !== -1) return 'WEBM';
                if (lower.indexOf('.mkv') !== -1 || lower.indexOf('.mov') !== -1 || lower.indexOf('.m4v') !== -1 ||
                    lower.indexOf('.flv') !== -1 || lower.indexOf('.3gp') !== -1 || lower.indexOf('.ogv') !== -1 ||
                    lower.indexOf('mime=video') !== -1) return 'OTHER';
                return '';
            }

            function checkContentTypeHint(ct) {
                if (!ct) return '';
                var lower = ct.toLowerCase();
                if (lower.indexOf('mpegurl') !== -1) return 'HLS';
                if (lower.indexOf('dash+xml') !== -1) return 'DASH';
                if (lower.indexOf('video/mp4') !== -1) return 'MP4';
                if (lower.indexOf('video/webm') !== -1) return 'WEBM';
                if (lower.indexOf('video/') === 0) return 'OTHER';
                return '';
            }

            function looksLikeM3u8Buffer(buf) {
                if (!buf || buf.byteLength < 7) return false;
                var bytes = new Uint8Array(buf, 0, Math.min(buf.byteLength, 256));
                var str = '';
                for (var i = 0; i < bytes.length; i++) {
                    str += String.fromCharCode(bytes[i]);
                }
                return str.trimStart().indexOf('#EXTM3U') === 0;
            }

            function isMasterM3u8Buffer(buf) {
                if (!buf || buf.byteLength < 20) return false;
                var bytes = new Uint8Array(buf, 0, Math.min(buf.byteLength, 4096));
                var str = '';
                for (var i = 0; i < bytes.length; i++) {
                    str += String.fromCharCode(bytes[i]);
                }
                return str.indexOf('#EXT-X-STREAM-INF') !== -1;
            }

            // 1. Hook window.fetch BEFORE any player library runs
            var origFetch = window.fetch;
            if (origFetch) {
                window.fetch = function(input, init) {
                    var reqUrl = (typeof input === 'string') ? input : (input && input.url ? input.url : '');
                    var urlHint = checkUrlHint(reqUrl);
                    if (urlHint) reportStream(reqUrl, urlHint, false);

                    var p = origFetch.apply(this, arguments);
                    if (p && typeof p.then === 'function') {
                        p.then(function(response) {
                            try {
                                if (!response) return;
                                var finalUrl = response.url || reqUrl;
                                var ct = response.headers ? response.headers.get('content-type') : '';
                                var ctHint = checkContentTypeHint(ct);
                                if (ctHint) {
                                    reportStream(finalUrl, ctHint, false);
                                }
                                var lowerPath = (finalUrl || '').split('?')[0].toLowerCase();
                                var skipBodyCheck = lowerPath.endsWith('.ts') || lowerPath.endsWith('.m4s') ||
                                    lowerPath.endsWith('.js') || lowerPath.endsWith('.css') ||
                                    lowerPath.endsWith('.woff2') || lowerPath.endsWith('.svg');
                                if (!skipBodyCheck && response.clone) {
                                    var ctLower = (ct || '').toLowerCase();
                                    if (!ctLower || ctLower.indexOf('text') !== -1 || ctLower.indexOf('mpegurl') !== -1 ||
                                        ctLower.indexOf('xml') !== -1 || ctLower.indexOf('octet-stream') !== -1 ||
                                        ctLower.indexOf('json') === -1) {
                                        response.clone().text().then(function(txt) {
                                            if (typeof txt !== 'string') return;
                                            var trimmed = txt.trimStart();
                                            if (trimmed.indexOf('#EXTM3U') === 0) {
                                                var isMaster = txt.indexOf('#EXT-X-STREAM-INF') !== -1;
                                                reportStream(finalUrl, 'HLS', isMaster);
                                            } else if (trimmed.indexOf('<MPD') !== -1 && trimmed.indexOf('urn:mpeg:dash') !== -1) {
                                                reportStream(finalUrl, 'DASH', true);
                                            }
                                        }).catch(function() {});
                                    }
                                }
                            } catch (e) {}
                        }).catch(function() {});
                    }
                    return p;
                };
            }

            // 2. Hook XMLHttpRequest BEFORE hls.js / video.js / jwplayer runs
            var origOpen = XMLHttpRequest.prototype.open;
            var origSend = XMLHttpRequest.prototype.send;

            XMLHttpRequest.prototype.open = function(method, url) {
                try {
                    this.__slUrl = toAbsUrl(url);
                    var hint = checkUrlHint(this.__slUrl);
                    if (hint) reportStream(this.__slUrl, hint, false);
                } catch (e) {}
                return origOpen.apply(this, arguments);
            };

            XMLHttpRequest.prototype.send = function() {
                try {
                    if (!this.__slListenerAttached) {
                        this.__slListenerAttached = true;
                        this.addEventListener('load', function() {
                            try {
                                var finalUrl = this.responseURL || this.__slUrl || '';
                                var ct = '';
                                try { ct = this.getResponseHeader('content-type') || ''; } catch (e) {}
                                var ctHint = checkContentTypeHint(ct);
                                if (ctHint) reportStream(finalUrl, ctHint, false);

                                if (this.responseType === '' || this.responseType === 'text') {
                                    var txt = this.responseText;
                                    if (typeof txt === 'string') {
                                        var trimmed = txt.trimStart();
                                        if (trimmed.indexOf('#EXTM3U') === 0) {
                                            reportStream(finalUrl, 'HLS', txt.indexOf('#EXT-X-STREAM-INF') !== -1);
                                        } else if (trimmed.indexOf('<MPD') !== -1 && trimmed.indexOf('urn:mpeg:dash') !== -1) {
                                            reportStream(finalUrl, 'DASH', true);
                                        }
                                    }
                                } else if (this.responseType === 'arraybuffer' && this.response) {
                                    if (looksLikeM3u8Buffer(this.response)) {
                                        reportStream(finalUrl, 'HLS', isMasterM3u8Buffer(this.response));
                                    }
                                }
                            } catch (e) {}
                        });
                    }
                } catch (e) {}
                return origSend.apply(this, arguments);
            };

            // 3. Extract <video> source & notify playback state across iframes
            function extractVideoSrc(video) {
                if (!video) return '';
                if (video.currentSrc && video.currentSrc.indexOf('blob:') !== 0) return video.currentSrc;
                if (video.src && video.src.indexOf('blob:') !== 0) return video.src;
                var sources = video.querySelectorAll('source');
                for (var i = 0; i < sources.length; i++) {
                    if (sources[i].src && sources[i].src.indexOf('blob:') !== 0) {
                        return sources[i].src;
                    }
                }
                return video.currentSrc || video.src || '';
            }

            function notifyPlay(video) {
                if (!video) return;
                var src = extractVideoSrc(video);
                var dur = (typeof video.duration === 'number' && isFinite(video.duration)) ? video.duration : -1;
                if (src && src.indexOf('blob:') !== 0) {
                    reportStream(src, checkUrlHint(src), false);
                }
                postToNative({
                    event: 'playState',
                    isPlaying: true,
                    src: src,
                    duration: dur,
                    referer: window.location.href || '',
                    title: document.title || ''
                });
            }

            function notifyPause(video) {
                var anyPlaying = false;
                document.querySelectorAll('video').forEach(function(v) {
                    if (!v.paused && !v.ended) anyPlaying = true;
                });
                if (!anyPlaying) {
                    postToNative({
                        event: 'playState',
                        isPlaying: false,
                        src: extractVideoSrc(video),
                        duration: -1,
                        referer: window.location.href || '',
                        title: document.title || ''
                    });
                }
            }

            // Capture-phase listeners catch ALL <video> elements in this frame (even dynamically added ones)
            document.addEventListener('play', function(e) {
                if (e.target && e.target.tagName === 'VIDEO') notifyPlay(e.target);
            }, true);

            document.addEventListener('playing', function(e) {
                if (e.target && e.target.tagName === 'VIDEO') notifyPlay(e.target);
            }, true);

            document.addEventListener('loadedmetadata', function(e) {
                if (e.target && e.target.tagName === 'VIDEO') {
                    var src = extractVideoSrc(e.target);
                    if (src && src.indexOf('blob:') !== 0) {
                        reportStream(src, checkUrlHint(src), false);
                    }
                    if (!e.target.paused && !e.target.ended) {
                        notifyPlay(e.target);
                    }
                }
            }, true);

            document.addEventListener('pause', function(e) {
                if (e.target && e.target.tagName === 'VIDEO') notifyPause(e.target);
            }, true);

            document.addEventListener('ended', function(e) {
                if (e.target && e.target.tagName === 'VIDEO') notifyPause(e.target);
            }, true);

            // Hook HTMLMediaElement.prototype.play for programmatic playback
            try {
                var origVideoPlay = HTMLMediaElement.prototype.play;
                HTMLMediaElement.prototype.play = function() {
                    if (this && this.tagName === 'VIDEO') {
                        notifyPlay(this);
                    }
                    return origVideoPlay.apply(this, arguments);
                };
            } catch (e) {}
        })();
    """.trimIndent()
}
