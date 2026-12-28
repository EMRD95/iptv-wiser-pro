# Keep application models and Room entities.
-keep class dev.openstream.tv.data.db.** { *; }
-keep class dev.openstream.tv.data.api.** { *; }

# Media3
-dontwarn androidx.media3.**

# VLC
-keep class org.videolan.libvlc.** { *; }
-dontwarn org.videolan.**

# OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**

# Keep native methods
-keepclasseswithmembernames class * {
    native <methods>;
}
