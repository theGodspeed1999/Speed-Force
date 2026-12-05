# Keep JavascriptInterface bridge used on older Android WebViews
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keepclassmembers class com.videograb.app.browser.BrowserTab$LegacyBridge {
    *;
}

# Preserve youtubedl-android reflection/mapper & native package helpers
-keep class com.yausername.** { *; }
-dontwarn com.yausername.**
-keepattributes Signature,InnerClasses,*Annotation*
