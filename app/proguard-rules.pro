# WorkManager workers are instantiated by reflection
-keepclassmembers class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
# Custom Coil fetcher/keyer are registered by class
-keep class com.album.app.util.ThumbKey { *; }
-dontwarn org.checkerframework.**
-dontwarn javax.annotation.**
-keep class com.album.app.BuildConfig { *; }
