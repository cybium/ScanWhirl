#!/usr/bin/env bash
# Make the Android SDK available on a bare Ubuntu CI host (Semaphore's ubuntu2204 image ships the
# JVM, Gradle and the wrapper tooling, but not the SDK). Idempotent: on a host that already has
# platforms/android-36 (GitHub's runner image) this exits immediately.
#
# Caller: export ANDROID_HOME=$HOME/android-sdk; export ANDROID_SDK_ROOT=$ANDROID_HOME; bash tools/ci/android_sdk.sh
set -uo pipefail

: "${ANDROID_HOME:?export ANDROID_HOME first}"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
SDKMANAGER="$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager"

if [ -d "$ANDROID_HOME/platforms/android-36" ] && [ -d "$ANDROID_HOME/build-tools/35.0.0" ]; then
  echo "android sdk already complete at $ANDROID_HOME"
  exit 0
fi

if [ ! -x "$SDKMANAGER" ]; then
  echo "installing Android command-line tools into $ANDROID_HOME"
  mkdir -p "$ANDROID_HOME/cmdline-tools"
  curl -fsSL --retry 3 --retry-delay 5 -o /tmp/cmdline-tools.zip \
    https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip
  # python3 (not unzip) because the stock image has no unzip package.
  python3 -m zipfile -e /tmp/cmdline-tools.zip "$ANDROID_HOME/cmdline-tools"
  rm -rf "$ANDROID_HOME/cmdline-tools/latest"
  mv "$ANDROID_HOME/cmdline-tools/cmdline-tools" "$ANDROID_HOME/cmdline-tools/latest"
  chmod +x "$ANDROID_HOME/cmdline-tools/latest/bin/"*
  rm -f /tmp/cmdline-tools.zip
fi

# compileSdk = 36; AGP 8.11 uses build-tools 35.0.0 by default, 36.0.0 is installed for lint/apkanalyzer.
yes | "$SDKMANAGER" --licenses > /dev/null 2>&1 || true
"$SDKMANAGER" --install "platforms;android-36" "build-tools;35.0.0" "build-tools;36.0.0" > /tmp/sdkmanager.log 2>&1 || {
  tail -n 40 /tmp/sdkmanager.log
  exit 1
}
ls "$ANDROID_HOME/platforms" "$ANDROID_HOME/build-tools"
