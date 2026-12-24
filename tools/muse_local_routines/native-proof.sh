#!/usr/bin/env bash
set -euo pipefail
test "${GITHUB_ACTIONS:-}" = true
test "${GITHUB_REPOSITORY:-}" = cybium/ScanWhirl
test "${GITHUB_REF:-}" = refs/heads/review/muse-local-routines-native-v1
test "$(git rev-parse HEAD)" = "${GITHUB_SHA:?}"
out="${RUNNER_TEMP:?}/routine-ocr-report"
test -d "$out"
apk=app/build/outputs/apk/debug/app-debug.apk
testapk=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
target=com.scanwhirl.app.test
runner=com.scanwhirl.app.routinesproof.LocalRoutineInstrumentation
stage() { printf '{"stage":"%s","sha":"%s"}\n' "$1" "$GITHUB_SHA" > "$out/stage.json"; }
case "${1:-}" in
  compare)
    stage "paired-apk-manifests"
    test -f "$apk" && test -f "$testapk"
    analyzer="$(command -v apkanalyzer || printf '%s' "$ANDROID_SDK_ROOT/cmdline-tools/latest/bin/apkanalyzer")"
    test -x "$analyzer"
    "$analyzer" manifest print "$RUNNER_TEMP/routine-thin-latin.apk" > "$RUNNER_TEMP/routine-thin.xml"
    "$analyzer" manifest print "$apk" > "$RUNNER_TEMP/routine-bundled.xml"
    "$analyzer" manifest print "$testapk" > "$RUNNER_TEMP/routine-test.xml"
    python3 - "$RUNNER_TEMP" "$apk" "$testapk" <<'PY'
import hashlib, json, os, sys, xml.etree.ElementTree as ET
from pathlib import Path
temp, apk, testapk = Path(sys.argv[1]), Path(sys.argv[2]), Path(sys.argv[3])
key = "{http://schemas.android.com/apk/res/android}"
target = "com.scanwhirl.app.test"
roots = [ET.parse(temp / f"routine-{kind}.xml").getroot() for kind in ("thin", "bundled", "test")]
base, bundled, test = roots
assert base.get("package") == bundled.get("package") == target
assert test.get("package") != target
assert len(test.findall("instrumentation")) == 1
entry = test.find("instrumentation")
assert entry.get(key + "targetPackage") == target
assert entry.get(key + "name") == "com.scanwhirl.app.routinesproof.LocalRoutineInstrumentation"
assert all(p.get(key + "name") != "android.permission.INTERNET" for root in roots for p in root if p.tag.startswith("uses-permission"))
def components(root):
    app = root.find("application")
    assert app.attrib.get(key + "allowBackup") == "false"
    return {(child.tag, child.get(key + "name")) for child in app if child.tag in
            {"activity", "activity-alias", "provider", "receiver", "service"} and
            (child.get(key + "exported") == "true" or (child.get(key + "exported") is None
              and (child.tag == "provider" or child.find("intent-filter") is not None)))}
assert components(bundled) == components(base), "exported component footprint changed"
def proof(p):
    return {"bytes": p.stat().st_size, "sha256": hashlib.file_digest(p.open("rb"), "sha256").hexdigest()}
a, b = proof(temp / "routine-thin-latin.apk"), proof(apk)
assert b["bytes"] > a["bytes"], "unexpected packaged size change"
report = {"source_sha": os.environ["GITHUB_SHA"], "thin_latin": a, "bundled_latin": b,
          "instrumentation": proof(testapk), "debug_apk_delta": b["bytes"] - a["bytes"],
          "test_package": test.get("package"), "runner": entry.get(key+"name"),
          "same_exported_components": True, "no_internet_permission": True,
          "variant": "debug test APK, identical flags except bundled Latin dependency"}
(temp / "routine-ocr-report" / "paired-apk.json").write_text(json.dumps(report, indent=2))
print("Bundled Latin added", report["debug_apk_delta"], "bytes in this paired debug build.")
PY
    stage "paired-apk-verified"
    ;;
  witness)
    stage "fresh-aosp-owner"
    test "$(adb devices | awk '$2=="device"{print $1}')" = "${ANDROID_SERIAL:?}"
    [[ "$ANDROID_SERIAL" =~ ^emulator-[0-9]+$ ]]
    [[ "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" = 1 ]]
    [[ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 35 ]]
    [[ "$(adb shell getprop ro.product.cpu.abi | tr -d '\r')" = x86_64 ]]
    manifest="$out/paired-apk.json"
    test -f "$manifest"
    expected="$(jq -er .bundled_latin.sha256 "$manifest")"
    package="$(jq -er .test_package "$manifest")"
    [[ "$package" =~ ^com\.scanwhirl\.app\.test\.[a-zA-Z0-9_.]+$ ]]
    [[ "$(sha256sum "$apk" | cut -d ' ' -f 1)" = "$expected" ]]
    [[ "$(sha256sum "$testapk" | cut -d ' ' -f 1)" = "$(jq -er .instrumentation.sha256 "$manifest")" ]]
    installed="$(adb shell pm list packages | tr -d '\r')"
    grep -E '^package:[A-Za-z0-9_.]+$' <<<"$installed" >/dev/null
    if grep -E "^package:(com\.google\.android\.gms|com\.scanwhirl\.app\.test|$package)$" <<<"$installed" >/dev/null; then
      echo "Fresh AOSP precondition did not hold." >&2
      exit 1
    fi
    revision="$(awk -F= '$1=="Pkg.Revision" {print $2}' "$ANDROID_SDK_ROOT/system-images/android-35/default/x86_64/source.properties" | tr -d '\r')"
    [[ "$revision" = 2 ]]
    stage "verify-disposable-guest-root"
    test "$(adb shell getprop ro.debuggable | tr -d '\r')" = 1
    adb root >/dev/null
    timeout 25s adb wait-for-device
    for _ in {1..12}; do
      [[ "$(adb shell id -u 2>/dev/null | tr -d '\r')" = 0 ]] && break
      sleep 1
    done
    [[ "$(adb shell id -u | tr -d '\r')" = 0 ]]
    [[ "$(adb devices | awk '$2=="device"{print $1}')" = "$ANDROID_SERIAL" ]]
    [[ "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" = 1 ]]
    [[ "$(adb shell getprop ro.build.version.sdk | tr -d '\r')" = 35 ]]
    [[ "$(adb shell getprop ro.product.cpu.abi | tr -d '\r')" = x86_64 ]]
    stage "block-ipv4-and-ipv6-guest-egress"
    for tool in iptables ip6tables; do
      adb shell "$tool" -w 5 -t filter -I OUTPUT 1 '!' -o lo -j DROP
    done
    adb shell cmd connectivity airplane-mode enable >/dev/null
    offline() {
      local tool first
      [[ "$(adb shell settings get global airplane_mode_on | tr -d '\r')" = 1 ]] || return 1
      for tool in iptables ip6tables; do
        adb shell "$tool" -w 5 -t filter -C OUTPUT '!' -o lo -j DROP || return 1
        first="$(adb shell "$tool" -w 5 -t filter -S OUTPUT | tr -d '\r' |
                 awk '$1=="-A" && $2=="OUTPUT" && !seen { print; seen=1 }')" || return 1
        [[ "$first" = '-A OUTPUT ! -o lo -j DROP' ]] || return 1
      done
    }
    stage "verify-block-before-install"
    for _ in {1..15}; do offline && break; sleep 1; done
    offline
    stage "install-only-exact-debug-artifacts"
    adb install "$apk" | tr -d '\r' | grep -Fx Success >/dev/null
    adb install "$testapk" | tr -d '\r' | grep -Fx Success >/dev/null
    adb shell pm list instrumentation | tr -d '\r' | grep -Fx "instrumentation:$package/$runner (target=$target)" >/dev/null
    offline
    stage "fictional-real-engine-witness"
    raw="$RUNNER_TEMP/routine-instrumentation-output"
    set +e
    timeout 145s adb shell am instrument -w "$package/$runner" >"$raw" 2>&1
    rc=$?
    set -e
    offline
    python3 - "$raw" "$out" "$rc" "$revision" "$expected" <<'PY'
import json, os, re, sys
from pathlib import Path
raw, out, rc, revision, apk = sys.argv[1:]
text = Path(raw).read_text(errors="replace")
hits = re.findall(r"^INSTRUMENTATION_RESULT: ([a-z_]+)=(.*)$", text, re.M)
values = dict(hits)
codes = re.findall(r"^INSTRUMENTATION_CODE: (-?\d+)$", text, re.M)
base = {"source_sha": os.environ["GITHUB_SHA"], "apk_sha256": apk, "aosp_image_revision": revision,
        "api": 35, "abi": "x86_64", "offline_checked_before_and_after": True, "guest_ipv4_ipv6_egress_blocked": True,
        "no_gms_at_start": True}
expected = {"result": "offline_read_only_ocr", "fictional_documents": "2", "hindi_reads": "2",
            "latin_reads": "2", "originals_corrections_and_global_script_unchanged": "true",
            "stale_refused": "true"}
success = rc == "0" and codes == ["-1"] and len(hits) == len(values) and values == expected
if success:
    base.update({"status": "PASS", **expected})
else:
    stage = values.get("stage", "")
    failure = values.get("failure_class", "")
    base.update({"status": "HOLD", "runner_exit": int(rc),
        "native_stage": stage if re.fullmatch(r"[a-z0-9-]{1,60}", stage) else "no-bounded-stage",
        "native_failure_class": failure if re.fullmatch(r"[A-Za-z0-9_]{1,80}", failure) else "unavailable"})
(Path(out) / "native-result.json").write_text(json.dumps(base, indent=2))
print("Native OCR witness:", base["status"], base.get("native_stage", "complete"))
if not success:
    sys.exit(3)
PY
    stage "native-proof-complete"
    ;;
  *) exit 2 ;;
esac
