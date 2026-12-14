package com.streamlite.browser.sniffer

import android.content.Context
import android.net.Uri
import android.webkit.WebResourceResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * uBlock-inspired multi-layer Ad & Tracker Blocker:
 * 1) O(1) domain & parent-domain lookup (bundled offline list + optional online synced hosts/filter lists).
 * 2) URL path & VAST/IMA video-ad pattern blocking.
 * 3) Cosmetic CSS injection + anti-popunder / anti-clickjack scriptlet for WebView pages.
 */
object AdBlocker {

    private val blockedDomainsRef = AtomicReference<Set<String>>(emptySet())
    private const val CUSTOM_LIST_FILE = "adblock_synced_domains.txt"

    private val fallbackVideoAdPatterns = listOf(
        "/pagead/",
        "/doubleclick/",
        "/adservice/",
        "/adserver",
        "/vast.",
        "/vast?",
        "vast_tag",
        "vasttag",
        "/vmap.",
        "/vmap?",
        "imasdk.googleapis.com",
        "googima",
        "/prebid",
        "/preroll",
        "/midroll",
        "/popunder",
        "/pop.js",
        "/ads.js",
        "/adframe",
        "/banner_ad",
        "/outstream",
        "adsco.re",
        "acscdn",
        "al5sm",
        "onclick",
        "popads",
        "popcash"
    )

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    // Lightweight, reliable community filter lists (Peter Lowe's Ad & Tracking list + StevenBlack hosts)
    private val filterListSources = listOf(
        "https://pgl.yoyo.org/adservers/serverlist.php?hostformat=nohtml&showintro=0&mimetype=plaintext",
        "https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts"
    )

    fun init(context: Context) {
        if (blockedDomainsRef.get().isNotEmpty()) return
        val combined = HashSet<String>(4096)

        runCatching {
            context.assets.open("adblock_domains.txt").bufferedReader().useLines { lines ->
                lines.forEach { parseHostLine(it)?.let(combined::add) }
            }
        }

        val customFile = File(context.filesDir, CUSTOM_LIST_FILE)
        if (customFile.exists()) {
            runCatching {
                customFile.bufferedReader().useLines { lines ->
                    lines.forEach { parseHostLine(it)?.let(combined::add) }
                }
            }
        }

        blockedDomainsRef.set(combined)
    }

    fun ruleCount(): Int = blockedDomainsRef.get().size

    /**
     * Downloads fresh uBlock-compatible domain lists (Peter Lowe + StevenBlack) into local storage
     * and reloads the in-memory filter set.
     */
    suspend fun updateFilterLists(context: Context): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val freshDomains = HashSet<String>(100_000)

            // Keep bundled baseline first
            context.assets.open("adblock_domains.txt").bufferedReader().useLines { lines ->
                lines.forEach { parseHostLine(it)?.let(freshDomains::add) }
            }

            var fetchedAny = false
            for (url in filterListSources) {
                runCatching {
                    val req = Request.Builder()
                        .url(url)
                        .header("User-Agent", "StreamLiteBrowser/1.0")
                        .build()
                    httpClient.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) {
                            resp.body?.charStream()?.buffered()?.useLines { lines ->
                                lines.forEach { parseHostLine(it)?.let(freshDomains::add) }
                            }
                            fetchedAny = true
                        }
                    }
                }
            }

            if (!fetchedAny) {
                throw IllegalStateException("Could not reach filter list servers")
            }

            val customFile = File(context.filesDir, CUSTOM_LIST_FILE)
            customFile.bufferedWriter().use { writer ->
                freshDomains.forEach { domain ->
                    writer.write(domain)
                    writer.newLine()
                }
            }

            blockedDomainsRef.set(freshDomains)
            freshDomains.size
        }
    }

    fun isBlocked(url: String, pageUrl: String = ""): Boolean {
        if (url.isBlank() || url.startsWith("data:", true) || url.startsWith("blob:", true)) {
            return false
        }

        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return false
        val host = uri.host?.lowercase() ?: return false
        val pageHost = runCatching { Uri.parse(pageUrl).host?.lowercase() }.getOrNull()

        // Never accidentally block first-party media/document host unless it's explicitly an ad domain
        val domains = blockedDomainsRef.get()
        if (isHostInSet(host, domains)) {
            return true
        }

        // Check URL path/query signatures for third-party VAST/banner ad scripts
        if (pageHost == null || (host != pageHost && !host.endsWith(".$pageHost"))) {
            val lowerUrl = url.lowercase()
            if (fallbackVideoAdPatterns.any { lowerUrl.contains(it) }) {
                return true
            }
        }

        return false
    }

    private fun isHostInSet(host: String, domains: Set<String>): Boolean {
        if (domains.isEmpty()) return false
        var current: String = host
        while (true) {
            if (domains.contains(current)) return true
            val dotIndex = current.indexOf('.')
            if (dotIndex < 0 || dotIndex == current.lastIndex) break
            current = current.substring(dotIndex + 1)
        }
        return false
    }

    private fun parseHostLine(rawLine: String): String? {
        val trimmed = rawLine.trim()
        if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("!")) return null

        // Handle hosts-file syntax ("0.0.0.0 example.com" or "127.0.0.1 example.com")
        val rawToken: String? = if (trimmed.startsWith("0.0.0.0") || trimmed.startsWith("127.0.0.1")) {
            trimmed.split(Regex("\\s+")).getOrNull(1)
        } else if (trimmed.startsWith("||") && trimmed.endsWith("^")) {
            trimmed.removePrefix("||").removeSuffix("^")
        } else {
            trimmed.substringBefore('#').trim()
        }
        val token = rawToken ?: return null

        val clean = token.lowercase()
        if (clean.isEmpty() ||
            clean == "localhost" ||
            clean == "localhost.localdomain" ||
            clean == "local" ||
            clean.contains("/") ||
            clean.contains("*") ||
            !clean.contains(".")
        ) {
            return null
        }
        return clean
    }

    fun emptyResponse(): WebResourceResponse =
        WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))

    /**
     * uBlock-style cosmetic filtering & scriptlets designed to run at document-start
     * across BOTH the main frame and nested cross-origin iframes:
     * - Blocks background window.open() popunders.
     * - Injects cosmetic CSS hiding ad slots, banners, and video ad overlays.
     * - Neutralizes transparent click-hijack overlays and floating bonus/promo ad boxes inside players.
     */
    val COSMETIC_AND_POPUP_BLOCK_JS: String = """
        (function() {
            if (window.__streamLiteAdBlockInstalled) return;
            window.__streamLiteAdBlockInstalled = true;

            // 1. Block unsolicited popups / popunders immediately at document-start
            try {
                var origOpen = window.open;
                window.open = function(url) {
                    try {
                        if (!url || (typeof url === 'string' && (url.indexOf('http') === 0 || url === 'about:blank'))) {
                            return null;
                        }
                    } catch (e) {}
                    return origOpen ? origOpen.apply(this, arguments) : null;
                };
            } catch (e) {}

            // 2. Inject uBlock-style cosmetic hiding CSS once DOM root exists
            var cssText = [
                'ins.adsbygoogle',
                '[id^="div-gpt-ad"]',
                '[id*="google_ads_iframe"]',
                '[class*="adsbygoogle"]',
                '[data-ad-slot]',
                '[data-ad-client]',
                '.ad-banner',
                '.ad-container',
                '.ad-wrapper',
                '.ads-wrapper',
                '.sponsored-content',
                '.video-ads',
                '.ytp-ad-module',
                '.ytp-ad-overlay-container',
                '.jw-ads',
                '.vjs-ad-playing .vjs-ad-control-bar',
                '.vast-blocker',
                'iframe[src*="doubleclick.net"]',
                'iframe[src*="googlesyndication.com"]',
                'iframe[src*="adsterra"]',
                'iframe[src*="exoclick"]',
                'iframe[src*="popads"]',
                'iframe[src*="acscdn"]',
                'iframe[src*="hilltopads"]',
                'iframe[src*="tsyndicate"]'
            ].join(', ') + ' { display: none !important; visibility: hidden !important; height: 0 !important; min-height: 0 !important; pointer-events: none !important; }';

            function injectStyle() {
                if (document.getElementById('__streamlite_adblock_css')) return;
                var target = document.head || document.documentElement;
                if (!target) return;
                var style = document.createElement('style');
                style.id = '__streamlite_adblock_css';
                style.type = 'text/css';
                style.textContent = cssText;
                target.appendChild(style);
            }

            // 3. Defuse transparent click-jacking overlays & floating promo/bonus ad boxes inside players
            var adKeywords = [
                'get bonus',
                'claim your bonus',
                'hurry up',
                'before time runs out',
                '1xbet',
                'melbet',
                'mostbet',
                'bet now',
                'casino',
                'spin and win',
                'claim prize'
            ];

            function isSafePlayerElement(el) {
                if (!el) return true;
                var tag = (el.tagName || '').toUpperCase();
                if (tag === 'VIDEO' || tag === 'AUDIO' || tag === 'SOURCE') return true;
                if (el.querySelector && el.querySelector('video')) return true;
                var cls = (typeof el.className === 'string' ? el.className : '').toLowerCase();
                if (cls.indexOf('control') !== -1 || cls.indexOf('vjs-') !== -1 || cls.indexOf('jw-') !== -1 || cls.indexOf('plyr') !== -1) {
                    // Only allow actual player controls, not jw-ads
                    if (cls.indexOf('ad') === -1) return true;
                }
                return false;
            }

            function cleanPlayerOverlays() {
                try {
                    injectStyle();

                    // Remove transparent click-hijack anchors/divs directly over <video>
                    document.querySelectorAll('video').forEach(function(video) {
                        var parent = video.parentElement;
                        if (!parent) return;
                        parent.querySelectorAll('a[target="_blank"], div[onclick]').forEach(function(el) {
                            var rect = el.getBoundingClientRect();
                            var vRect = video.getBoundingClientRect();
                            if (vRect.width > 0 && rect.width >= vRect.width * 0.5 && rect.height >= vRect.height * 0.5 && el.innerText.trim() === '') {
                                el.style.setProperty('display', 'none', 'important');
                                el.style.setProperty('pointer-events', 'none', 'important');
                            }
                        });
                    });

                    // Hide floating fixed/absolute promo/bonus ad popups inside embed players
                    var candidates = document.querySelectorAll('div, section, aside, a');
                    for (var i = 0; i < candidates.length; i++) {
                        var el = candidates[i];
                        if (isSafePlayerElement(el)) continue;
                        var style = window.getComputedStyle(el);
                        if (style.position !== 'fixed' && style.position !== 'absolute') continue;
                        var z = parseInt(style.zIndex, 10);
                        if (isNaN(z) && style.position !== 'fixed') continue;
                        var text = (el.innerText || '').toLowerCase().trim();
                        if (text.length > 0 && text.length < 240) {
                            for (var k = 0; k < adKeywords.length; k++) {
                                if (text.indexOf(adKeywords[k]) !== -1) {
                                    el.style.setProperty('display', 'none', 'important');
                                    el.style.setProperty('visibility', 'hidden', 'important');
                                    el.style.setProperty('pointer-events', 'none', 'important');
                                    break;
                                }
                            }
                        }
                    }
                } catch (e) {}
            }

            if (document.readyState === 'loading') {
                document.addEventListener('DOMContentLoaded', cleanPlayerOverlays);
            } else {
                cleanPlayerOverlays();
            }

            var obs = new MutationObserver(function() {
                cleanPlayerOverlays();
            });
            var startObs = function() {
                if (document.documentElement) {
                    obs.observe(document.documentElement, { childList: true, subtree: true });
                }
            };
            startObs();
            setInterval(cleanPlayerOverlays, 1500);
        })();
    """.trimIndent()
}
