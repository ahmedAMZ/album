plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val keystorePath: String? = System.getenv("KEYSTORE_FILE")
// "owner/repo" the in-app updater reads releases from. On GitHub Actions it is the repository being built;
// for local builds set  album.updateRepo=owner/repo  in gradle.properties (empty = updater off).
// Release number family (version.properties at the project root): the build is named <base>.<CI run number>.
val baseVersion: String = file("../version.properties").takeIf { it.exists() }?.readLines()
    ?.firstOrNull { it.startsWith("base=") }?.substringAfter("base=")?.trim().orEmpty().ifEmpty { "1.0" }
val updateRepo: String = System.getenv("GITHUB_REPOSITORY") ?: (project.findProperty("album.updateRepo") as String?) ?: ""

android {
    namespace = "com.album.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.album.app"
        minSdk = 30
        targetSdk = 35
        resourceConfigurations += listOf("en", "ar")
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }   // FFmpeg native libraries: phones only, keeps the APK small
        versionCode = (System.getenv("VERSION_CODE") ?: "1").toInt()
        versionName = System.getenv("VERSION_NAME") ?: "$baseVersion.0"
        buildConfigField("String", "UPDATE_REPO", "\"$updateRepo\"")
    }
    signingConfigs {
        // Every build is signed with the SAME key, so a new APK always installs over the old one as an update.
        // Priority: keystore from CI secrets, otherwise the keystore committed in the repo (app/album-release.jks).
        create("release") {
            if (keystorePath != null) {
                storeFile = file(requireNotNull(keystorePath))
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            } else {
                storeFile = file("album-release.jks")
                storePassword = "albumstore"
                keyAlias = "album"
                keyPassword = "albumstore"
            }
        }
    }
    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release")
        }
    }
    packaging {
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "/META-INF/*.version", "DebugProbesKt.bin")
    }
    lint {
        abortOnError = false
        checkReleaseBuilds = false
        sarifReport = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
        freeCompilerArgs += "-Xskip-metadata-version-check"   // the FFmpeg library may be built with a newer Kotlin
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.datastore:datastore-preferences:1.1.1")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    // installs the baseline profile on sideloaded / GitHub APKs too (Play does it on its own)
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("androidx.media3:media3-exoplayer:1.7.1")
    implementation("androidx.media3:media3-ui:1.7.1")
    implementation("androidx.media3:media3-transformer:1.7.1")   // video editing: trim / rotate / mirror / crop / mute
    implementation("androidx.media3:media3-effect:1.7.1")
    implementation("androidx.media3:media3-common:1.7.1")
    // FFmpeg software decoders (from the Next Player project): H.264, HEVC, VP8, VP9, AV1 and AC3, E-AC3, DTS, TrueHD, FLAC, Opus, Vorbis, ALAC, MP3, AAC ...
    implementation("io.github.anilbeesetti:nextlib-media3ext:1.7.1-0.9.0")
}
