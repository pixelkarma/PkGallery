# PkGallery

PkGallery is a local photo manager for Android and GrapheneOS. It opens at the newest photos, supports a resizable grid and favorites, and includes reversible filters, crop and adjustments. It handles Android's Open with action for images, including from PkCamera.

## Photos and edits

A DNG keeps its RAW data, an embedded edited JPEG preview, and a PkGallery XMP recipe. JPEG, HEIC and other rendered originals keep their file contents when edited. PkGallery stores those recipes in its library and renders them for sharing. Android 11 or later is needed for system Trash and its confirmation prompt.

The app groups existing PkCamera RAW pairs within the same folder. It uses the existing camera JPEG as the editing source when available. A standalone DNG uses Android's DNG decoder, plus camera crop and filter metadata when present. **Share** renders the edit for other apps. **Share DNG** sends the portable RAW file.

The embedded DNG recipe uses the namespace `https://pixelkarma.com/ns/pkgallery/1.0/`. The `Recipe` element contains JSON with a version, filter ID, crop values, and adjustment values. `app/src/main/java/com/pixelkarma/pkgallery/EditModel.kt` defines the fields and their units.

## Build and version

Use JDK 17 and Android SDK 35.

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

`VERSION` is the shared source for the APK and PkLauncher. Fetch tags and run `./release.sh --bump-only` to advance the patch in `0.1.x` automatically. Commit that change before tagging a release. Use `./release.sh --build-only` with `PKGALLERY_KEYSTORE` and `PKGALLERY_KEYSTORE_PASSWORD_FILE` to build and sign the release APK. Publish that APK on the matching stable GitHub release. Keep the same release signing key for future updates.
