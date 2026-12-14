# Keep WebView @JavascriptInterface bridges intact under R8
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

-keepattributes JavascriptInterface
-keepattributes *Annotation*

# Keep Media3 / ExoPlayer reflection classes
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**
