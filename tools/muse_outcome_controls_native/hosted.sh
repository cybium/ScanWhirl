#!/usr/bin/env bash
set -euo pipefail
test "${GITHUB_ACTIONS:-}" = true
test "${RUNNER_ENVIRONMENT:-}" = github-hosted
test "${GITHUB_REPOSITORY:-}" = cybium/ScanWhirl
test "${GITHUB_EVENT_NAME:-}" = push
test "${GITHUB_REF:-}" = refs/heads/review/muse-outcome-controls-observe
lane="$RUNNER_TEMP/outcome-controls-native"
export APK="$lane/app-debug.apk" OUT="$lane/raw"
here="$GITHUB_WORKSPACE/tools/muse_outcome_controls_native"
if [ "${1:-}" = build ]; then
  cd "$lane/product"
  product="$(python3 -c 'import json,sys;print(json.load(open(sys.argv[1]))["product"])' "$lane/ready.json")"
  test "$(git rev-parse HEAD)" = "$product"
  test -z "$(git status --porcelain)"
  ./gradlew :app:assembleDebug -PtestBuild --no-daemon -q
  test -z "$(git status --porcelain)"
  test ! -e "$APK"
  cp app/build/outputs/apk/debug/app-debug.apk "$APK"
  aapt2="$(find "$ANDROID_SDK_ROOT/build-tools" -name aapt2 -type f | sort -V | tail -n 1)"
  badging="$("$aapt2" dump badging "$APK")"
  grep -q "^package: name='com.scanwhirl.app.test' " <<< "$badging"
  grep -qx 'application-debuggable' <<< "$badging"
  python3 - "$lane" <<'PY'
import hashlib,json,sys
from pathlib import Path
lane=Path(sys.argv[1])
binding=json.loads((lane/"ready.json").read_text())
apk=lane/"app-debug.apk"
with apk.open("rb") as f: binding["apk_sha256"]=hashlib.file_digest(f,"sha256").hexdigest()
binding["apk_bytes"]=apk.stat().st_size
assert 54_000_000 < binding["apk_bytes"] < 65_000_000
with (lane/"one-stock.json").open("x") as f: json.dump(binding,f)
print("Exact product TestBuild:",binding["product"],"debug APK SHA-256:",binding["apk_sha256"],flush=True)
PY
  exit 0
fi
test "${1:-}" = witness
readarray -t pins < <(python3 -c 'import json,sys; p=json.load(open(sys.argv[1])); print(p["apk_sha256"]);print(p["apk_bytes"])' "$lane/one-stock.json")
test "${#pins[@]}" = 2
test "$(stat -c %s "$APK")" = "${pins[1]}"
printf '%s  %s\n' "${pins[0]}" "$APK" | sha256sum -c -
mapfile -t devices < <(adb devices | awk 'NR > 1 && NF {print $1 " " $2}')
test "${#devices[@]}" = 1
[[ "${devices[0]}" =~ ^(emulator-[0-9]+)\ device$ ]]
export ANDROID_SERIAL="${BASH_REMATCH[1]}"
test "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" = 1
test "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 35
packages="$(adb shell pm list packages com.scanwhirl.app | tr -d '\r')"
if grep -Eq '^package:com\.scanwhirl\.app(\.test)?$' <<< "$packages"; then
  echo 'Refusing a nonfresh test profile'; exit 49
fi
installed="$(adb install "$APK" | tr -d '\r')"
test "$(tail -n 1 <<< "$installed")" = Success
adb shell settings put system font_scale 1.0
export LEG=light API_LEVEL=35 ATLAS_JOURNEYS=muse_outcome_controls_native ATLAS_MAX_MINUTES=17
python3 -B "$here/witness.py"
