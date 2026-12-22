# WorkManager workers are instantiated by reflection
-keepclassmembers class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
# Custom Coil fetcher/keyer are registered by class
-keep class com.album.app.util.ThumbKey { *; }
-dontwarn org.checkerframework.**
-dontwarn javax.annotation.**
-keep class com.album.app.BuildConfig { *; }

# FFmpeg decoders (NextLib): native code looks these classes up by name
-keep class io.github.anilbeesetti.nextlib.** { *; }
-keepclasseswithmembernames class * { native <methods>; }
-dontwarn io.github.anilbeesetti.nextlib.**
-keep class androidx.media3.decoder.** { *; }
