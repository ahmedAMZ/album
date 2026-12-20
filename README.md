# Album

Gallery app (Jetpack Compose, Material 3, Media3, Coil).

## Build
    ./gradlew assembleDebug        # app/build/outputs/apk/debug
    ./gradlew assembleRelease

## CI (GitHub Actions)
`.github/workflows/android.yml` runs lint, unit tests, debug/release APK and AAB on every push/PR.
Push a tag like `v1.0.0` to publish a GitHub Release with the files.

### Optional release signing (repo secrets)
`KEYSTORE_BASE64` (base64 of the .jks), `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`.
Without them the release APK is signed with the debug key (installable, not for Play Store).
Create the base64 value with: `base64 -w0 release.jks`
