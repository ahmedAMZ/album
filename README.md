# Album

Gallery app (Jetpack Compose, Material 3, Media3, Coil).

## Build
    ./gradlew assembleRelease      # app/build/outputs/apk/release  (single APK)

## CI (GitHub Actions)
`.github/workflows/android.yml` builds ONE signed release APK on every push and publishes it
to the rolling "latest" GitHub Release (or to a tagged release for tags like `v1.0.0`).

### Updating the app
The APK is always signed with the same key (`app/album-release.jks`, committed on purpose), and
`versionCode` grows with every CI run, so each new APK installs directly over the previous one
as an update - no uninstall needed.

### Optional: use your own private key (repo secrets)
`KEYSTORE_BASE64` (base64 of the .jks), `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`.
Note: changing the signing key later forces a one-time uninstall of the installed app.
Create the base64 value with: `base64 -w0 release.jks`
