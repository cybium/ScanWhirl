#!/usr/bin/env bash
# One known GitHub emulator and the already archived exact synthetic QA APK.
set -euo pipefail
test "${GITHUB_ACTIONS:-}" = true
test "${GITHUB_REPOSITORY:-}" = cybium/ScanWhirl
test "${GITHUB_REF:-}" = refs/heads/review/muse-independent-actions-native
test "$COHORT_PRODUCT_SHA" = 3b80d691c07e24f45ee89b1506f19d88b3ba2853
case "$LEG/$API_LEVEL/$ATLAS_JOURNEYS" in
  light/35/cohort_library|small24/24/w5b_results) ;;
  *) echo 'Unauthorized native evidence lane'; exit 8 ;;
esac
readonly dir="$GITHUB_WORKSPACE/tools/muse_independent_native"
readonly checkout="$RUNNER_TEMP/cohort-stock-$LEG"
export APK="$GITHUB_WORKSPACE/cohort-official-apk/app-debug.apk"
export OUT="$RUNNER_TEMP/cohort-raw-$LEG"
export ATLAS_MAX_MINUTES=18
readonly delivery="$RUNNER_TEMP/cohort-verified-$LEG"
readonly staging="$RUNNER_TEMP/cohort-staging-$LEG"
test ! -e "$checkout" && test ! -e "$OUT" && test ! -e "$delivery" && test ! -e "$staging"
printf '%s  %s\n' "$COHORT_APK_SHA256" "$APK" | sha256sum -c
git worktree add --detach "$checkout" "$COHORT_PRODUCT_SHA"
python3 "$dir/cohort_native_overlay.py" prepare "$checkout" "$LEG"
if ! bash "$checkout/tools/e2e/atlas.sh"; then
  # Preserve diagnosis only. Raw or unrelated captures do not travel on a failed declaration.
  python3 - "$OUT" "$delivery" <<'PY'
import json, pathlib, sys
source, output = map(pathlib.Path, sys.argv[1:])
path = source / 'report.json'
if path.is_file():
    output.mkdir()
    d = json.loads(path.read_bytes())
    result = {"leg":d.get("leg"),"sha":d.get("sha"),"provenance":d.get("provenance"),
              "verdict":d.get("verdict"),"navigation_errors":d.get("navigation_errors"),
              "native_proof_accepted":False}
    (output / "diagnostic.json").write_text(json.dumps(result, indent=2) + "\n")
PY
  exit 3
fi
python3 "$dir/cohort_native_overlay.py" summary "$OUT" "$LEG"
python3 - "$OUT" "$staging" "$delivery" <<'PY'
import json, hashlib, pathlib, re, sys
source, stage, output = map(pathlib.Path, sys.argv[1:])
path = source / 'independent-actions-proof.json'
raw_proof = path.read_bytes()
d = json.loads(raw_proof)
members = {}
for name, sha in d["file_sha256"].items():
    assert re.fullmatch(r"[A-Za-z0-9_.-]+\.(png|xml)", name)
    piece = source / name
    assert piece.is_file() and not piece.is_symlink()
    raw = piece.read_bytes()
    assert hashlib.sha256(raw).hexdigest() == sha
    members[name] = raw
names = {name for capture in d["captures"].values() for name in capture.values()}
assert names == set(members) and len(members) == 2 * len(d["captures"])
assert not stage.exists() and not output.exists()
stage.mkdir()
for name, raw in members.items():
    (stage / name).write_bytes(raw)
(stage / path.name).write_bytes(raw_proof)
# Same filesystem, atomically publish the complete validated directory.
stage.rename(output)
PY
