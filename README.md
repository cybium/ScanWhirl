# ScanWhirl for Android

This branch contains the free 1.4.0 development candidate, based on a2b540b72d44aee7542b83fc079fa07eef54fde1. All included tools are available without a purchase. The app has no Play Billing dependency or subscription flow. File size and format checks still apply.

## Try a QR image offline

Open Tools and select QR. If the camera scanner cannot start, select **Read QR from a photo**. Choose a clear image up to 12 MB in the system picker. The app decodes it locally and uses the same result screen and local history as a camera scan. Use Clear to remove history. Opening a web link is a separate action.

## Build and verify

Use the GitHub-hosted workflows for this branch. The debug build uses JDK 17, Android SDK 36 and `./gradlew :app:assembleDebug`. The minimum Android API is 24. The unit workflow prepares Robolectric SDKs before running `:app:testDebugUnitTest`. Fault injection requires a separate build with `-PtestBuild`. Keep signing credentials out of CI.

## Release status

Independent review is pending. No closed test has started. The candidate keeps the original package ID and version code for upgrade checks. Do not distribute CI builds as production updates.

The camera scanner and some recognition features depend on Google Play services and may require a module download. Saved-image QR decoding uses ZXing Core. See [license scope and third-party notices](LICENSE.md). Source rights and redistribution review remain open.
