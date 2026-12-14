package com.streamlite.browser.model

import android.net.Uri

enum class StreamType(val label: String, val extension: String) {
    HLS("HLS (M3U8)", "ts"),
    DASH("DASH (MPD)", "mpd"),
    MP4("MP4", "mp4"),
    WEBM("WebM", "webm"),
    OTHER("Video", "mp4")
}

data class DetectedVideo(
    val url: String,
    val title: String,
    val type: StreamType,
    val headers: Map<String, String> = emptyMap(),
    val isMasterPlaylist: Boolean = false,
    val isLikelyAd: Boolean = false,
    val detectedAt: Long = System.currentTimeMillis()
)

enum class DownloadStatus {
    QUEUED,
    DOWNLOADING,
    COMPLETED,
    FAILED
}

data class DownloadTask(
    val id: String,
    val fileName: String,
    val url: String,
    val type: StreamType,
    val progress: Int = 0, // 0..100, or -1 if indeterminate
    val status: DownloadStatus = DownloadStatus.QUEUED,
    val statusDetail: String = "Queued",
    val savedUri: Uri? = null,
    val bytesDownloaded: Long = 0L
)

data class QuickBookmark(
    val title: String,
    val subtitle: String,
    val url: String
)
