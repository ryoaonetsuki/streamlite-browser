# Keep WebView @JavascriptInterface bridges intact under R8
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

-keepattributes JavascriptInterface
-keepattributes *Annotation*

# Keep Media3 / ExoPlayer reflection classes
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**

# Keep Jetpack Compose reflection / annotations
-keep class androidx.compose.runtime.** { *; }
-dontwarn androidx.compose.runtime.**

# Keep OkHttp reflection (used for HLS/direct downloading)
-keep class okhttp3.** { *; }
-dontwarn okhttp3.**
-keep class okio.** { *; }
-dontwarn okio.**

# Keep AndroidX WebKit helpers
-keep class androidx.webkit.** { *; }
-dontwarn androidx.webkit.**

# Keep StreamLite model classes (used via reflection by Media3/DataBinding)
-keep class com.streamlite.browser.model.** { *; }

# Keep MainActivity and VideoPlayerActivity entry points
-keep class com.streamlite.browser.MainActivity { *; }
-keep class com.streamlite.browser.player.VideoPlayerActivity { *; }

# Preserve names of native methods
-keepclasseswithmembers class * {
    native <methods>;
}
