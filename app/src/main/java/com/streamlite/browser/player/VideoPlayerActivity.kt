package com.streamlite.browser.player

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.upstream.DefaultHttpDataSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.streamlite.browser.model.StreamType
import com.streamlite.browser.ui.theme.StreamLiteTheme
import okhttp3.OkHttpClient
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit

/**
 * Built-in fullscreen native Media3 (ExoPlayer) activity for playing scraped HLS/DASH/MP4 streams
 * as well as locally downloaded files.
 */
class VideoPlayerActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        val streamUrl = intent.getStringExtra(EXTRA_URL).orEmpty()
        val videoTitle = intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "StreamLite Player" }
        val streamTypeName = intent.getStringExtra(EXTRA_STREAM_TYPE)
        val streamType = streamTypeName?.let { runCatching { StreamType.valueOf(it) }.getOrNull() }
        val headersBundle = intent.getBundleExtra(EXTRA_HEADERS)
        val headers = buildMap {
            headersBundle?.keySet()?.forEach { key ->
                headersBundle.getString(key)?.let { value -> put(key, value) }
            }
        }
        val proxyHost = intent.getStringExtra(PROXY_HOST).orEmpty()
        val proxyPort = intent.getIntExtra(PROXY_PORT, 8080)

        if (streamUrl.isBlank()) {
            finish()
            return
        }

        setContent {
            StreamLiteTheme(darkTheme = true) {
                FullscreenPlayerScreen(
                    streamUrl = streamUrl,
                    title = videoTitle,
                    streamType = streamType,
                    headers = headers,
                    proxyHost = proxyHost,
                    proxyPort = proxyPort,
                    onBack = { finish() }
                )
            }
        }
    }

    companion object {
        private const val EXTRA_URL = "extra_url"
        private const val EXTRA_TITLE = "extra_title"
        private const val EXTRA_STREAM_TYPE = "extra_stream_type"
        private const val EXTRA_HEADERS = "extra_headers"
        private const val PROXY_HOST = "proxy_host"
        private const val PROXY_PORT = "proxy_port"

        fun createIntent(
            context: Context,
            url: String,
            title: String,
            headers: Map<String, String> = emptyMap(),
            streamType: StreamType? = null,
            proxyHost: String = "",
            proxyPort: Int = 8080
        ): Intent {
            val bundle = Bundle().apply {
                headers.forEach { (k, v) -> putString(k, v) }
            }
            return Intent(context, VideoPlayerActivity::class.java).apply {
                putExtra(EXTRA_URL, url)
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_STREAM_TYPE, streamType?.name)
                putExtra(EXTRA_HEADERS, bundle)
                putExtra(PROXY_HOST, proxyHost)
                putExtra(PROXY_PORT, proxyPort)
            }
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun FullscreenPlayerScreen(
    streamUrl: String,
    title: String,
    streamType: StreamType?,
    headers: Map<String, String>,
    proxyHost: String,
    proxyPort: Int,
    onBack: () -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current

    var resizeMode by remember { mutableIntStateOf(AspectRatioFrameLayout.RESIZE_MODE_FIT) }
    var playbackSpeed by remember { mutableFloatStateOf(1.0f) }
    var showSpeedMenu by remember { mutableStateOf(false) }
    var controlsVisible by remember { mutableStateOf(true) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var retryCount by remember { mutableIntStateOf(0) }
    val maxRetries = 3

    // Create OkHttpClient with proxy support
    val okHttpClient = remember(streamUrl, headers, proxyHost, proxyPort) {
        val builder = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)

        // Apply headers
        if (headers.isNotEmpty()) {
            builder.addInterceptor { chain ->
                val request = chain.request().newBuilder()
                headers.forEach { (k, v) -> request.addHeader(k, v) }
                chain.proceed(request.build())
            }
        }

        // Proxy support
        if (proxyHost.isNotBlank()) {
            val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress(proxyHost, proxyPort))
            builder.proxy(proxy)
        }

        builder.build()
    }

    // Custom DataSource.Factory using OkHttpClient with proxy
    val dataSourceFactory = remember(okHttpClient, headers) {
        object : DefaultHttpDataSource.Factory() {
            override fun createDataSource(): HttpDataSource {
                return DefaultHttpDataSource(
                    "StreamLitePlayer",
                    okHttpClient,
                    null,
                    DefaultHttpDataSource.DEFAULT_CONNECT_TIMEOUT_MILLIS,
                    DefaultHttpDataSource.DEFAULT_READ_TIMEOUT_MILLIS,
                    true
                ).apply {
                    if (headers.isNotEmpty()) {
                        headers.forEach { (k, v) -> defaultRequestProperties.set(k, v) }
                    }
                }
            }
        }
    }

    // ExoPlayer with retry logic
    val exoPlayer = remember(streamUrl, dataSourceFactory, streamType, retryCount) {
        val mediaSourceFactory = DefaultMediaSourceFactory(dataSourceFactory)

        val mediaItemBuilder = MediaItem.Builder().setUri(Uri.parse(streamUrl))
        when (streamType) {
            StreamType.HLS -> mediaItemBuilder.setMimeType(MimeTypes.APPLICATION_M3U8)
            StreamType.DASH -> mediaItemBuilder.setMimeType(MimeTypes.APPLICATION_MPD)
            StreamType.MP4 -> mediaItemBuilder.setMimeType(MimeTypes.VIDEO_MP4)
            StreamType.WEBM -> mediaItemBuilder.setMimeType(MimeTypes.VIDEO_WEBM)
            else -> {}
        }

        ExoPlayer.Builder(context)
            .setMediaSourceFactory(mediaSourceFactory)
            .build()
            .apply {
                addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) {
                        val errorMsg = "ভিডিও প্লে করতে সমস্যা হচ্ছে: ${error.errorCode} ${error.message ?: ""}"
                        Toast.makeText(context, errorMsg, Toast.LENGTH_LONG).show()
                        errorMessage = errorMsg
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_ENDED) {
                            // Video finished
                        }
                    }
                })
                setMediaItem(mediaItemBuilder.build())
                prepare()
                playWhenReady = true
            }
    }

    // Retry logic with LaunchedEffect
    LaunchedEffect(retryCount, exoPlayer.playbackState) {
        if (exoPlayer.playbackState == Player.STATE_ENDED || exoPlayer.playbackState == Player.STATE_IDLE) {
            // Check for error after a delay
        }
    }

    DisposableEffect(exoPlayer) {
        onDispose {
            exoPlayer.release()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                PlayerView(ctx).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                    player = exoPlayer
                    useController = true
                    setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                    setControllerVisibilityListener(
                        PlayerView.ControllerVisibilityListener { visibility ->
                            controlsVisible = (visibility == android.view.View.VISIBLE)
                        }
                    )
                }
            },
            update = { view ->
                view.resizeMode = resizeMode
            }
        )

        // Error overlay with retry button
        errorMessage?.let { msg ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.85f)),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Text(
                        text = "প্লে করতে সমস্যা",
                        color = Color.White,
                        style = MaterialTheme.typography.titleLarge
                    )
                    Text(
                        text = msg,
                        color = Color.White.copy(alpha = 0.8f),
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center
                    )
                    if (retryCount < maxRetries) {
                        Button(onClick = {
                            retryCount++
                            exoPlayer.seekTo(0)
                            exoPlayer.playWhenReady = true
                        }) {
                            Text("আবার চেষ্টা করুন (${retryCount}/${maxRetries})")
                        }
                    } else {
                        TextButton(onClick = onBack) {
                            Text("ফিরে যান")
                        }
                    }
                }
            }
        }

        if (controlsVisible && errorMessage == null) {
            Surface(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                shape = RoundedCornerShape(16.dp),
                color = Color.Black.copy(alpha = 0.65f)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = "Back",
                                tint = Color.White
                            )
                        }
                        Text(
                            text = title,
                            color = Color.White,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box {
                            TextButton(onClick = { showSpeedMenu = true }) {
                                Icon(
                                    imageVector = Icons.Rounded.Speed,
                                    contentDescription = "Playback Speed",
                                    tint = Color.White
                                )
                                Text(
                                    text = " ${playbackSpeed}x",
                                    color = Color.White
                                )
                            }
                            DropdownMenu(
                                expanded = showSpeedMenu,
                                onDismissRequest = { showSpeedMenu = false }
                            ) {
                                listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f).forEach { speed ->
                                    DropdownMenuItem(
                                        text = { Text("${speed}x") },
                                        onClick = {
                                            playbackSpeed = speed
                                            exoPlayer.playbackParameters = PlaybackParameters(speed)
                                            showSpeedMenu = false
                                        }
                                    )
                                }
                            }
                        }

                        IconButton(onClick = {
                            resizeMode = when (resizeMode) {
                                AspectRatioFrameLayout.RESIZE_MODE_FIT -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                                AspectRatioFrameLayout.RESIZE_MODE_FILL -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                                else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                            }
                        }) {
                            Icon(
                                imageVector = Icons.Rounded.AspectRatio,
                                contentDescription = "Aspect Ratio",
                                tint = Color.White
                            )
                        }

                        IconButton(onClick = {
                            retryCount++
                            exoPlayer.seekTo(0)
                            exoPlayer.playWhenReady = true
                        }) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "Retry",
                                tint = Color.White
                            )
                        }
                    }
                }
            }
        }
    }
}
