package com.streamlite.browser.downloader

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.streamlite.browser.model.DetectedVideo
import com.streamlite.browser.model.DownloadStatus
import com.streamlite.browser.model.DownloadTask
import com.streamlite.browser.model.StreamType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Lightweight video downloader supporting both direct MP4/WebM files and HLS (.m3u8) streams,
 * forwarding captured Referer, Cookie, and User-Agent headers.
 */
class VideoDownloader(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Proxy settings (can be set via setProxySettings)
    private var proxyHost: String = ""
    private var proxyPort: Int = 8080

    private var client: OkHttpClient = buildClient()

    private fun buildClient(): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .followRedirects(true)
        if (proxyHost.isNotBlank()) {
            builder.proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress(proxyHost, proxyPort)))
        }
        return builder.build()
    }

    fun setProxySettings(host: String, port: Int) {
        proxyHost = host
        proxyPort = port
        client = buildClient()
    }

    private val _tasks = MutableStateFlow<List<DownloadTask>>(emptyList())
    val tasks: StateFlow<List<DownloadTask>> = _tasks.asStateFlow()

    fun enqueue(video: DetectedVideo): DownloadTask {
        val safeTitle = sanitizeFileName(video.title.ifBlank { "stream_${System.currentTimeMillis()}" })
        val ext = if (video.type == StreamType.HLS) "ts" else video.type.extension
        val fileName = "${safeTitle}_${System.currentTimeMillis() % 10000}.$ext"
        val id = UUID.randomUUID().toString()

        val initialTask = DownloadTask(
            id = id,
            fileName = fileName,
            url = video.url,
            type = video.type,
            progress = 0,
            status = DownloadStatus.QUEUED,
            statusDetail = "Preparing..."
        )
        _tasks.update { listOf(initialTask) + it }

        // Rebuild client to ensure latest proxy settings are applied
        client = buildClient()

        scope.launch {
            runDownload(initialTask, video.headers)
        }
        return initialTask
    }

    fun clearCompleted() {
        _tasks.update { list ->
            list.filter { it.status == DownloadStatus.QUEUED || it.status == DownloadStatus.DOWNLOADING }
        }
    }

    private fun runDownload(task: DownloadTask, headers: Map<String, String>) {
        updateTask(task.id) {
            it.copy(status = DownloadStatus.DOWNLOADING, statusDetail = "Connecting...")
        }

        val mimeType = when (task.type) {
            StreamType.HLS -> "video/mp2t"
            StreamType.WEBM -> "video/webm"
            else -> "video/mp4"
        }

        try {
            val (outputUri, outputStream) = openDownloadDestination(task.fileName, mimeType)
            outputStream.use { out ->
                if (task.type == StreamType.HLS) {
                    downloadHlsStream(task.id, task.url, headers, out)
                } else {
                    downloadDirectFile(task.id, task.url, headers, out)
                }
            }
            updateTask(task.id) {
                it.copy(
                    status = DownloadStatus.COMPLETED,
                    progress = 100,
                    statusDetail = "Saved to Downloads/StreamLite",
                    savedUri = outputUri
                )
            }
        } catch (e: Exception) {
            updateTask(task.id) {
                it.copy(
                    status = DownloadStatus.FAILED,
                    statusDetail = e.message?.take(80) ?: "Download failed"
                )
            }
        }
    }

    private fun downloadDirectFile(
        taskId: String,
        url: String,
        headers: Map<String, String>,
        output: OutputStream
    ) {
        val request = buildRequest(url, headers)
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("HTTP ${response.code}")
            }
            val body = response.body ?: throw IllegalStateException("Empty response body")
            val totalBytes = body.contentLength()
            var downloaded = 0L
            val buffer = ByteArray(16 * 1024)

            body.byteStream().use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read == -1) break
                    output.write(buffer, 0, read)
                    downloaded += read
                    val pct = if (totalBytes > 0) ((downloaded * 100) / totalBytes).toInt().coerceIn(0, 100) else -1
                    updateTask(taskId) {
                        it.copy(
                            progress = pct,
                            bytesDownloaded = downloaded,
                            statusDetail = if (pct >= 0) "$pct% (${formatSize(downloaded)})" else formatSize(downloaded)
                        )
                    }
                }
            }
        }
    }

    private fun downloadHlsStream(
        taskId: String,
        manifestUrl: String,
        headers: Map<String, String>,
        output: OutputStream
    ) {
        val (mediaPlaylistUrl, playlistBody) = resolveMediaPlaylist(manifestUrl, headers)
        val parsed = parseHlsSegments(mediaPlaylistUrl, playlistBody)
        if (parsed.segments.isEmpty()) {
            throw IllegalStateException("No playable segments found in M3U8")
        }

        // Write fMP4/init segment if present
        parsed.initSegmentUrl?.let { initUrl ->
            val initBytes = fetchBytes(initUrl, headers)
            output.write(initBytes)
        }

        val keyCache = mutableMapOf<String, ByteArray>()
        var totalDownloaded = 0L
        val totalSegments = parsed.segments.size

        parsed.segments.forEachIndexed { index, segment ->
            var bytes = fetchBytes(segment.url, headers)
            if (segment.keyUrl != null) {
                val key = keyCache.getOrPut(segment.keyUrl) { fetchBytes(segment.keyUrl, headers) }
                bytes = decryptAes128(bytes, key, segment.iv, parsed.mediaSequence + index)
            }
            output.write(bytes)
            totalDownloaded += bytes.size

            val pct = (((index + 1) * 100) / totalSegments).coerceIn(0, 100)
            updateTask(taskId) {
                it.copy(
                    progress = pct,
                    bytesDownloaded = totalDownloaded,
                    statusDetail = "Segment ${index + 1}/$totalSegments (${formatSize(totalDownloaded)})"
                )
            }
        }
    }

    private fun resolveMediaPlaylist(url: String, headers: Map<String, String>): Pair<String, String> {
        val body = fetchString(url, headers)
        val lines = body.lines().map { it.trim() }
        if (!lines.any { it.startsWith("#EXT-X-STREAM-INF") }) {
            return url to body
        }

        // Pick highest bandwidth variant playlist from Master M3U8
        var bestBandwidth = -1L
        var bestVariantUrl: String? = null
        for (i in lines.indices) {
            val line = lines[i]
            if (line.startsWith("#EXT-X-STREAM-INF")) {
                val bwMatch = Regex("BANDWIDTH=(\\d+)").find(line)
                val bw = bwMatch?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
                val nextUri = lines.drop(i + 1).firstOrNull { it.isNotBlank() && !it.startsWith("#") }
                if (nextUri != null && bw >= bestBandwidth) {
                    bestBandwidth = bw
                    bestVariantUrl = resolveRelativeUrl(url, nextUri)
                }
            }
        }

        val targetUrl = bestVariantUrl ?: throw IllegalStateException("Empty master playlist")
        return targetUrl to fetchString(targetUrl, headers)
    }

    private data class HlsSegment(
        val url: String,
        val keyUrl: String?,
        val iv: ByteArray?
    )

    private data class ParsedHlsPlaylist(
        val mediaSequence: Int,
        val initSegmentUrl: String?,
        val segments: List<HlsSegment>
    )

    private fun parseHlsSegments(baseUrl: String, playlistBody: String): ParsedHlsPlaylist {
        val segments = mutableListOf<HlsSegment>()
        var currentKeyUrl: String? = null
        var currentIv: ByteArray? = null
        var initSegmentUrl: String? = null
        var mediaSequence = 0

        for (rawLine in playlistBody.lines()) {
            val line = rawLine.trim()
            if (line.isBlank()) continue

            when {
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> {
                    mediaSequence = line.substringAfter(":").trim().toIntOrNull() ?: 0
                }
                line.startsWith("#EXT-X-MAP:") -> {
                    val uriMatch = Regex("URI=\"([^\"]+)\"").find(line)
                    uriMatch?.groupValues?.getOrNull(1)?.let {
                        initSegmentUrl = resolveRelativeUrl(baseUrl, it)
                    }
                }
                line.startsWith("#EXT-X-KEY:") -> {
                    if (line.contains("METHOD=NONE")) {
                        currentKeyUrl = null
                        currentIv = null
                    } else if (line.contains("METHOD=AES-128")) {
                        val uriMatch = Regex("URI=\"([^\"]+)\"").find(line)
                        currentKeyUrl = uriMatch?.groupValues?.getOrNull(1)?.let {
                            resolveRelativeUrl(baseUrl, it)
                        }
                        val ivMatch = Regex("IV=0x([0-9a-fA-F]+)").find(line)
                        currentIv = ivMatch?.groupValues?.getOrNull(1)?.let { hexToBytes(it) }
                    }
                }
                !line.startsWith("#") -> {
                    segments.add(
                        HlsSegment(
                            url = resolveRelativeUrl(baseUrl, line),
                            keyUrl = currentKeyUrl,
                            iv = currentIv
                        )
                    )
                }
            }
        }
        return ParsedHlsPlaylist(mediaSequence, initSegmentUrl, segments)
    }

    private fun decryptAes128(data: ByteArray, key: ByteArray, explicitIv: ByteArray?, sequence: Int): ByteArray {
        val iv = explicitIv ?: ByteArray(16).apply {
            this[12] = ((sequence ushr 24) and 0xFF).toByte()
            this[13] = ((sequence ushr 16) and 0xFF).toByte()
            this[14] = ((sequence ushr 8) and 0xFF).toByte()
            this[15] = (sequence and 0xFF).toByte()
        }
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(data)
    }

    private fun hexToBytes(hex: String): ByteArray {
        val padded = hex.padStart(32, '0').takeLast(32)
        return ByteArray(16) { i ->
            padded.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }

    private fun fetchString(url: String, headers: Map<String, String>): String {
        val request = buildRequest(url, headers)
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IllegalStateException("HTTP ${response.code}")
            return response.body?.string() ?: ""
        }
    }

    private fun fetchBytes(url: String, headers: Map<String, String>): ByteArray {
        val request = buildRequest(url, headers)
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IllegalStateException("HTTP ${response.code}")
            return response.body?.bytes() ?: ByteArray(0)
        }
    }

    private fun buildRequest(url: String, headers: Map<String, String>): Request {
        val builder = Request.Builder().url(url)
        headers.forEach { (k, v) ->
            if (k.isNotBlank() && v.isNotBlank()) {
                builder.header(k, v)
            }
        }
        return builder.build()
    }

    private fun resolveRelativeUrl(baseUrl: String, relative: String): String {
        return runCatching {
            URI(baseUrl).resolve(relative).toString()
        }.getOrDefault(relative)
    }

    private fun openDownloadDestination(fileName: String, mimeType: String): Pair<Uri, OutputStream> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/StreamLite")
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Could not create MediaStore entry")
            val stream = resolver.openOutputStream(uri)
                ?: throw IllegalStateException("Could not open output stream")
            return uri to stream
        } else {
            @Suppress("DEPRECATION")
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "StreamLite"
            )
            if (!dir.exists()) dir.mkdirs()
            val file = File(dir, fileName)
            return Uri.fromFile(file) to FileOutputStream(file)
        }
    }

    private fun updateTask(id: String, transform: (DownloadTask) -> DownloadTask) {
        _tasks.update { list ->
            list.map { if (it.id == id) transform(it) else it }
        }
    }

    private fun sanitizeFileName(raw: String): String {
        return raw.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .replace(Regex("_+"), "_")
            .trim('_')
            .take(40)
            .ifBlank { "video" }
    }

    private fun formatSize(bytes: Long): String {
        val kb = bytes / 1024.0
        val mb = kb / 1024.0
        return if (mb >= 1.0) String.format("%.1f MB", mb) else String.format("%.0f KB", kb)
    }
}
