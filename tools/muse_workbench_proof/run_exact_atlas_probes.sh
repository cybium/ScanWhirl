#!/usr/bin/env bash
# Hosted and synthetic test only. Never install to a local/physical device.
set -euo pipefail
test "${GITHUB_ACTIONS:-}" = 'true'
test "${GITHUB_REPOSITORY:-}" = 'cybium/ScanWhirl'
test "${GITHUB_REF:-}" = "refs/heads/review/muse-workbench-actions-9ed615c"
readonly product='9ed615c117ef632a4a0a837e9965be879e019273'
readonly digest='5c74c04a1e7eba7915c9f3ee5ecc41072a1a330ab5a0d13ebb564f206208a315'
readonly ptr="$GITHUB_WORKSPACE/tools/muse_workbench_proof"
case "$LEG/$ATLAS_JOURNEYS/$API_LEVEL" in
  light/scan_review/35) probe='edit-review-sidecar'; export MUSE_EDIT_EXPECTED_SHA="$product" MUSE_EDIT_APK_SHA256="$digest";;
  small24/w5b_results/24) probe='result-reach-sidecar'; export MUSE_RESULT_EXPECTED_SHA="$product" MUSE_RESULT_APK_SHA256="$digest";;
  *) echo 'Wrong exact supplement leg'; exit 41 ;;
esac
export OUT="$RUNNER_TEMP/muse-workbench-actions-$LEG"
export APK="$GITHUB_WORKSPACE/verified-existing-test-apk/app-debug.apk"
printf '%s  %s\n' "$digest" "$APK" | sha256sum -c -
work="$RUNNER_TEMP/muse-workbench-exact-src-$LEG"
test ! -e "$work"
git worktree add --detach "$work" "$product"
python3 "$ptr/$probe/prepare_overlay.py" "$work"
# No artifact can be written by the source check itself. Normal official test files
# stay untouched; only the disposable copy intercepts the two synthetic routes.
bash "$work/tools/e2e/atlas.sh"
python3 - "$product" "$digest" "$OUT" "$LEG" <<'PY'
import hashlib, json, pathlib, sys
sha, apk, output, leg = sys.argv[1:]
folder = pathlib.Path(output)
report = json.loads((folder/'report.json').read_text())
assert report['sha'] == report['provenance']['commit'] == sha
assert report['provenance']['apk_sha256'] == apk
assert report['leg'] == leg and str(report['api']) == ('35' if leg == 'light' else '24')
if leg == 'small24':
    assert abs(report['dp_width'] - 320) <= 1.0
assert report['verdict']['status'] == 'PASS' and report['mode']['merge_evidence'] is False
need = {
    'light':{'retake-dialog-page-1', 'retake-cancelled-same-review',
             'decoded-crop-ready-not-applied', 'crop-cancelled-same-editor-page',
             'jump-synthetic-page-1-before', 'jump-synthetic-page-3-after',
             'jump-synthetic-page-1-after'},
    'small24':{'pdf-native-terminal-remove-not-tapped', 'form-photo-details-actually-open',
               'form-photo-details-closed-no-action', 'pdf-pager-wrapped-without-action',
               'form-photo-preview-reachable-no-action'},
}[leg]
scenes = report['screens']
native = {}
file_hashes = {}
for scene in scenes:
    if scene.get('capture_status') == 'ok' and not scene.get('secure'):
        name = scene['slug']
        if name in need:
            for key in ('png','xml'):
                file = scene[key]
                assert pathlib.Path(file).name == file and (folder/file).is_file()
                file_hashes[file] = hashlib.sha256((folder/file).read_bytes()).hexdigest()
            native[name]=scene['png']
assert need <= set(native), (need - set(native))
(folder/'critical-native-proof.json').write_text(json.dumps({
    'app_source_sha':sha,'app_apk_sha256':apk,'leg':leg, 'native_proven':native,
    'file_sha256':file_hashes, 'original_full_atlas':50634658136,'official_release_evidence':False,
},indent=2)+'\n')
PY