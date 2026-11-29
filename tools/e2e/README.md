# Real-Android E2E smoke (free GitHub runners)

The Robolectric gate proves logic on the JVM. This job proves the *same APK the
phone gets* actually starts and draws on a real Android system image: a missing
view, a crash on launch, an untranslated label or a clipping bottom bar only
shows up here.

| file | role |
| --- | --- |
| `.github/workflows/e2e.yml` | build one test APK, then run the smoke on API 35 and API 36 (matrix) |
| `tools/e2e/smoke.sh` | everything that happens inside the booted emulator (adb only) |
| `tools/e2e/flows.sh` / `flow_driver.py` | F1–F9 device checklist journeys after smoke, text/description driven |
| `tools/e2e/uitool.py` | uiautomator dump / find-by-view-id / tap / screenshot sanity |
| `tools/e2e/make_pdf.py` | writes the two self-authored PDF fixtures at run time |
| `tools/e2e/run_e2e.ps1` | push a worktree snapshot to `ci/e2e-<name>` and print the run URL |
| `tools/e2e/atlas.py` / `atlas.sh` | CI-only screen atlas: walk every screen, screenshot + XML + quality flags |
| `.github/workflows/atlas.yml` | build once, then five legs: light / dark / 200% font / API 24 small phone / Hindi |

## How to run it

```powershell
# any lane worktree, branch ci/e2e-<lane>
powershell -File tools/e2e/run_e2e.ps1 -Lane e1emulator
# a specific name, e.g. proof on an integration-equal commit
powershell -File tools/e2e/run_e2e.ps1 -Lane e1emulator -Name integration
```

Or by hand: Actions -> **e2e** -> *Run workflow* with a branch/tag/SHA. Pushes to
`ci/e2e-*` start it automatically. `run_e2e.ps1` never writes any ref other than
`ci/e2e-<name>`; integration stays the lead's.

## What one run does

Per API level (35 and 36, `google_apis` x86_64 image):

1. installs `app-debug.apk` built with `-PtestBuild` (`com.scanwhirl.app.test`),
   no runtime permission is granted;
2. pushes two generated PDFs to `/sdcard/Download` (proves the fixture path
   works; never personal or corpus files);
3. for both languages (`en`, `hi`) and both font scales (`1.0`, `2.0`):
   launches the app and walks Library -> Tools -> Vault -> Me -> centre Create
   sheet, screenshotting each screen and dumping the uiautomator XML;
4. rotates once on the Library and asserts the process survives and the UI is
   still there;
5. scans logcat for a `FATAL EXCEPTION` or `am_anr` naming the test package and
   asserts the process is still alive;
6. writes `artifacts/<api>/summary.md` (PASS/FAIL table) and uploads the whole
   folder (screenshots, XML, logcat) for seven days.

Then `flows.sh` runs the migrated device checklist on the **same** emulator/APK:
generated three-page PDF import through the system Downloads picker; complete
Tools catalogue and two recent tools in order; Settings and A/अ language chooser;
EN/HI trust pills at 200%; EN/HI Compress first-frame action bounds (48 dp,
reported in pixels) and a real target-size result; page-delete Undo plus rotation;
encrypted backup creation and a nonzero-size receipt (no restore); EN/HI Vault
copy; and cold start with a verified item in Trash. Each check appends a PASS/FAIL
row to `summary.md` and retains named screenshots/XML (`F1_*` ... `F9_*`).
Secure backup screenshots may be black: their XML is the evidence.

These journeys accept only `com.scanwhirl.app.test`, `GITHUB_ACTIONS=true`, and
one `emulator-*` device with `ro.kernel.qemu=1`. They never use the physical phone.
Only self-generated fictional documents are imported. No app source or app data
is injected. A missing accessible control is a failed check, not a coordinate
fallback or a reason to modify production source.

Harness-only negative tests (no adb):
`python -m unittest discover -s tools/e2e -p test_flow_driver.py -v`.
The runner snapshots the selected lane's harness exactly; it no longer substitutes
workflow/scripts from another checkout.

The job fails on any FAIL row: a crash, an ANR, a screen that never appears, a
blank screenshot, a missing language, or the app process dying.

Emulator noise is handled explicitly and is never treated as evidence: the
script sets `hide_error_dialogs` and taps "Wait" on any system "… isn't
responding" dialog (usually Pixel Launcher on a cold, slow runner) because that
dialog becomes the focused window and would otherwise hide the app from every
uiautomator dump. The number dismissed is reported in `summary.md` as
`system dialogs`, so a noisy runner stays visible. The app's own crashes and
ANRs are still fatal - they come from logcat, not from the dialog.

## Design decisions

- **No fixed coordinates.** Every tap comes from a fresh `uiautomator dump`,
  matched on the view ids the app sets (`swNavLibrary`, `swNavTools`,
  `swNavVault`, `swNavMe`, `swNavScan`, `swToolsSearch`, `swVaultStatus`,
  `swMeList`, `swCreateScan`, `swHomeSearch`). Ids are locale independent, so the
  same walk works in English and Hindi, and a moved button cannot silently make
  the test tap empty space.
- **Language** uses Android's per-app locale:
  `adb shell cmd locale set-app-locales com.scanwhirl.app.test --locales hi`.
  That is the documented path for this app (`util/AppLanguage.kt` reads
  `AppCompatDelegate.getApplicationLocales()` first, and its comment names this
  exact command). The script verifies the locale took effect *and* that the
  Hindi nav label is actually drawn.
- **Font scale** uses `settings put system font_scale 2.0` plus a force-stop, so
  the app restarts with the new density instead of being reconfigured live.
- **API images**: both `system-images;android-35;google_apis;x86_64` and
  `...;android-36;google_apis;x86_64` exist in Google's SDK repository, so both
  legs run. A missing image fails the leg loudly instead of being skipped.
- **No secrets**: the debug/test build needs no keystore, no Play key and no
  network. `-PciUnsignedRelease` is not used here; the smoke installs the debug
  variant only.

## Not covered (by design)

- Play Billing, the ML Kit OCR model download and the document scanner need the
  Play Store, which the `google_apis` image does not ship. Those flows stay on
   outside this emulator checklist; no worker physical-phone pass is authorized.
- The Vault is only opened as a screen; PIN entry and decryption are Robolectric
  and phone-session territory.
- Screenshots prove layout, not correctness of content. Read the artifact when
  a run looks doubtful.

## Screen atlas (separate workflow)

Push any snapshot to `ci/atlas-<name>` (e.g. `ci/atlas-baseline`) or run the
**atlas** workflow with a `workflow_dispatch` ref. Five legs run in parallel:
API 35 light, API 35 dark (`cmd uimode night yes`), API 35 at `font_scale=2.0`,
API 24 at a **true 320 dp** (`wm size 640x1136` at 320 dpi = 320.0 dp wide, and
the leg fails if the measured width is not 320 ±1), and API 35 Hindi (`cmd locale
set-app-locales ... --locales hi-IN`, which the app reads as its own language
setting). Each uploads `atlas-<leg>` with `index.html` (thumbnail grid + flags),
`report.json`, numbered PNG/XML pairs and a logcat. The walk reuses the same
emulator-only guards and ids; it generates two fictional PNGs and one PDF at run
time, stops at the Vault passcode setup, and never enters a secret. Flags are
findings for review, not job failures; a black FLAG_SECURE screenshot is marked
secure rather than failed.

**The leg verdict is the manifest, not a screen count.** Every leg report has a
required-state list (the core shell/tools walk plus each journey plugin's
`REQUIRED` states), and the leg FAILS (red, exit 2) on: a missing required
state, a required navigation or capture failure, a timeout, the wrong Hindi
locale, a small leg that is not 320 ±1 dp, a 0-byte/all-black non-secure
capture, two states declared in the same `MUST_DIFFER` pair/group sharing one
sha256, or a stale/tampered capture file. There is no "at least N screens" rule.
Each required state records captured/failed, its positive-open evidence (top
activity/package/anchors), the PNG and its sha256 (and the XML plus its sha256;
the width state is an environment check with no capture).

Identical image hashes are only a failure inside a declared `MUST_DIFFER` pair or
group (e.g. a reorder grid vs its after-drop screen, or a tool's setup vs its
result). An unchanged screen re-captured for two unrelated reasons is recorded as
INFO in `report.json` and the step summary, never as a red leg.

`report.json` also carries provenance (commit SHA, APK sha256 and the sha256 of
`atlas.py`, every journey plugin and both workflow files), the mode, the number
of adb calls, the verdict reasons/INFO, and timing: the leg's wall minutes and
`push_to_verdict_minutes` (from the pushed commit, or the dispatch/pipeline
creation, to the written verdict). The workflow uploads artifacts even on a
failed leg (`if: always()`).

**Targeted correction rounds.** `ATLAS_JOURNEYS=j5,j34` (the `journeys` input on
workflow_dispatch; `journeys` param on CircleCI) runs the core smoke — launch,
library, the shell tabs — plus only the named plugins, on the legs a plugin
declares (`LEGS`), and states the mode in the report. A targeted run is
correction-round evidence only: `merge_evidence: false`; the full atlas stays
mandatory for merge candidates and releases. Goal: ≤15 min per leg (J5 measured
below).

**Scope.** GitHub runs `ATLAS_SCOPE=full`. CircleCI sets `ATLAS_SCOPE=core`
(every required state plus the journeys, without the exploratory Me/Settings/
Photos tail) because its machine executor is slower: with the 45-minute deadline
the tail could be cut, and a timeout correctly fails the leg. A core-scope report
has `merge_evidence: false`; the GitHub full atlas is the merge evidence.

**Hierarchy reuse.** One uiautomator dump is reused while no tap, scroll, key or
transition has happened since, and never for more than 0.4 s; every input
invalidates it. `report.json`'s `adb_calls` records the leg's adb call count.

A tool tile counts as reached only when its own screen is the top activity/root
(the expected activity/picker per tool is in `atlas.py`), so a GMS module error,
another tool's activity or the search results fail the capture; `37/37` in
`report.json` means every tool tile reached a screen its contract accepts. Note
that several picker-first tools share the app's one document picker, so a shared
picker frame proves "a picker for a picker-first tool opened", not which tile was
tapped; the Scan tile's fallback is the app's own sheet/review. Read
`report.json`'s `verdict` (the
green check now means the same thing: the required manifest passed). The Hindi
leg is red when the first dump is not Hindi.

On the API 35 `google_apis` image the ML Kit document-scanner module cannot
install, so the Scan tile follows the app's own documented photo fallback to its
real `ScanReviewActivity` (labelled as such); the GMS error page is never
recorded as Scan. On API 24 the app shows its own "Scanner not available" sheet,
which is captured and labelled as the Scan fallback.

## Journey plugins

`tools/e2e/journeys/` holds one walker per journey (`*.py` with `walk(ctx)`),
discovered automatically and run after the core walks. Lanes add or change their
own file there instead of editing `atlas.py`, so merging five journey lanes does
not mean five whole-file conflicts. See `tools/e2e/journeys/README.md` for the
`ctx` helpers (tap by id/text, wait for an activity, capture with the
positive-open gate, the bounded TAB-to-fixture picker).

