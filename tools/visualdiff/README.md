# visualdiff: golden-image regression checks for ScanWhirl renders

`tools/visualdiff/` compares the Robolectric render PNGs published by the gate
(`gate-result/w5d-renders/`, `gate-result/w5e-renders/`, `gate-result/renders/<screen>/`,
`gate-result/j5-renders/`, and so on) against an approved baseline. Acceptors use it to
review only the regions that actually changed; builders use it before asking for acceptance.

It is Python + Pillow only. It never runs Gradle, an emulator or adb, and it never edits
`.github/workflows/gate.yml` or `tools/ci/`.

## What you get

- One diff PNG per pair: changed pixels in **magenta** over a dimmed baseline, changed
  regions outlined in **cyan**.
- Changed-pixel count and percentage, plus bounding boxes of changed regions.
- `NEW` (no baseline), `MISSING` (baseline only) and `SIZE-CHANGED` renders.
- `report.html` (review this), `report.md` (quick summary) and `summary.json` (machine
  readable), sorted by change size.
- Exit codes: `0` no change beyond tolerance, `1` changes, `2` error.

## For acceptors: review a new run

The rule: **download the previous approved baseline and the new run, run vdiff, review only
the flagged regions.** Do not eyeball every screen again.

```powershell
# 1. Scratch space outside the repo (downloaded artifacts are untrusted data).
$art = "$env:TEMP\scanwhirl-vdiff"
$store = "C:\Users\Cybium\Desktop\ScanWhirl 2.0\native-plan-20261127\vqa-baselines"

# 2. The latest approved baseline. Use whichever lane/sha was approved last.
python -I tools/visualdiff/baseline.py list --store $store
#    ... or fetch the gate run that was approved:
python -I tools/visualdiff/baseline.py fetch --run <approved-run-id> --dest "$art\baseline-<run>"

# 3. The candidate run to accept (headSha is the commit under review).
gh run view <new-run-id> --json headSha,conclusion,workflowName
python -I tools/visualdiff/baseline.py fetch --run <new-run-id> --dest "$art\candidate-<run>"

# 4. Diff the same relative tree on both sides.
python -I tools/visualdiff/vdiff.py `
  "$store\w5d\<sha>\renders" `
  "$art\candidate-<run>\gate-result\w5d-renders" `
  --out "$art\vdiff-<run>"

# 5. Review only the flagged rows.
start "$art\vdiff-<run>\report.html"
```

The exit code is the gate for scripts: `0` means the candidate is within tolerance;
`1` means at least one render changed, is new, is missing or changed size. Review the
flagged rows in `report.html`: each shows baseline, candidate and the diff. Magenta marks
changed pixels; cyan outlines the changed regions. The bounding boxes are also in
`report.md`, `summary.json` and under each diff image.

Compare like with like: the baseline and candidate directories must have the same layout
(for example `gate-result/w5d-renders` on both sides). Mixing `w5d-renders` with `renders/`
produces a wall of `NEW`/`MISSING`, which is a user error, not a visual regression.

### After acceptance: promote the new baseline

Only promote a candidate that a review file actually approves.

```powershell
python -I tools/visualdiff/baseline.py promote `
  --from "$art\candidate-<run>\gate-result\w5d-renders" `
  --lane w5d --sha <commit-sha> --run-id <new-run-id> `
  --review "C:\Users\Cybium\Desktop\ScanWhirl 2.0\native-plan-20261127\build\W5d-ACCEPT.md" `
  --store $store
python -I tools/visualdiff/baseline.py verify "$store\w5d\<sha>"
```

The store lives outside the repo:

```
<store>/<lane>/<sha>/
    renders/...        approved render tree (contents of the promoted --from dir)
    manifest.json      lane, sha, source run, sha256 of every file, review sha256
    APPROVED.md        copy of the approving review file
```

Promote the render directory itself (for example `gate-result\w5d-renders`), so its
contents sit directly under `renders/` and match the candidate tree one to one.

`--store` can also be set once with `SCANWHIRL_VQA_BASELINES`. `promote` refuses path
traversal, symlinks, empty candidates and overwriting an existing baseline without
`--force`.

## Tolerance and determinism

Defaults: `--threshold 12` (per-channel, 0-255) and `--min-cluster 6` (connected pixels).
A pixel counts as changed only when the largest R/G/B/A difference exceeds the threshold.
Changed clusters smaller than the minimum are dropped, so isolated 1-px antialiasing noise
is ignored while real text, icon, colour, layout and size changes survive.

These defaults come from measurement, not taste (details in
`native-plan-20261127/build/VISUALDIFF-REPORT.md`):

- W5d renders from two gate runs of the same commit (`46178316058` vs `46178338043`) are
  **byte-identical, 26/26 PNGs**, as is a third run (`46179547114`). Robolectric renders
  therefore add no re-render noise on this lane, so the threshold only needs to absorb
  antialiasing that can appear across host/font changes. Zero-delta re-renders are not
  flagged; synthetic AA noise and 1-px spikes are also not flagged (controls in the report).
- W5b is **not** fully deterministic: two same-SHA runs (`46198083227` vs `46199517300`,
  commit `184f7412`) differ on 10 of 47 renders. In `w5b-library-selection` and `w5b-pro`,
  the "Scan" hero icon and label flip between white and near-black (up to 2198 px, 0.27%).
  That is a real visible difference, not AA noise, so do not raise the tolerance to hide
  it. Review those screens by hand; if a lane is known-flaky, either fix the determinism
  or pass `--ignore 'w5b-pro/*'` (and say so in the acceptance).

Raising `--threshold` above 20 hides genuine palette changes; a white to black flip is a
250 channel delta. If a diff looks like AA, first check the boxes and the max delta in
`summary.json` rather than widening the tolerance.

## Commands

```
vdiff.py <baseline_dir> <candidate_dir> --out <report_dir>
    [--threshold 12] [--min-cluster 6] [--ignore GLOB] [--no-copies] [--quiet]

baseline.py fetch   --run <id> [--dest <dir>] [--name gate-result] [--repo cybium/ScanWhirl]
baseline.py promote --from <dir> --lane <lane> --sha <sha> --review <file> [--run-id <id>]
                    [--store <dir>] [--force] [--note <text>]
baseline.py list    [--store <dir>] [--lane <lane>] [--json]
baseline.py show    <baseline-dir> [--json]
baseline.py verify  <baseline-dir> [--json]

determinism.py <dir_a> <dir_b> [--json <file>] [--threshold N] [--min-cluster N]
controls.py    --render <png> --out <dir> [--rerun-render <png>]
```

`determinism.py` classifies every pair as byte-identical, pixel-identical, AA-only,
different, size-changed, new or missing, and exits `1` on a real difference.
`controls.py` proves the negative control (4 px button move and text recolour are flagged)
and the noise control (AA jitter and 1-px spikes are not) on a real render.

## Tests

```powershell
python -I tools/visualdiff/tests/test_visualdiff.py
```

21 unit tests cover matching, thresholds, minimum clusters, bbox output, magenta diff
pixels, structural statuses, report ordering, error exit codes, the baseline manifest and
sha256 verification, and determinism classification. No network, Gradle or device required.

## Layout

```
tools/visualdiff/
    vdiff.py             compare two render trees, write reports
    baseline.py          promote/list/show/verify baselines, fetch artifacts
    determinism.py       same-commit render determinism measurement
    controls.py          negative and AA-noise controls on a real render
    tests/test_visualdiff.py
    README.md
```
