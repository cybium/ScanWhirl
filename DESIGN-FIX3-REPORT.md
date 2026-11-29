# DESIGN-FIX3 — FP1, R1, R2, R3

Builder 3. Branch `ovh/design-fix3`, base `origin/release/1.3.1-safety` (`e74e1588`).
Files: `FormReadyActivity.kt`, `ToolResultActivity.kt`, `CompareView.kt`,
`ExportAuthorization.kt` (R2 identity only). Tests: `J1RenderMatrixTest.kt`,
`ResultAlsoSaveTest.kt` (one new success case). No test assertion was weakened.

## What changed

### FP1 — Form photo preset rows and the active-crop footer (`FormReadyActivity.kt`)

- Every preset row after the first now gets the same **8 dp** gap that separates the two
  chips inside a row (`topMargin`, `index > 0`). The scroll body can no longer show two
  touching preset bands.
- `Crop to fit` stays the one entry action in the content. `Apply crop` and `Cancel crop`
  moved into the existing fixed `formReadyApplyBar` (now a vertical dock). While the crop
  handles are live, the dock is **Apply crop (the one filled primary) + Cancel crop
  (secondary)**, and **Make file is hidden**. When the crop editor exits, Make file returns;
  an applied crop can still be cancelled from the same dock.
- Crop geometry, the encoder, the writer, and the exported bytes are untouched.
- `J1RenderMatrixTest` now pins: the 8 dp row gap, Apply/Cancel visible in crop, Make file
  GONE in crop, Apply reachable from the fixed bar, and Make file VISIBLE again after Apply.

### R1 — Result header and footer (`ToolResultActivity.kt`, `CompareView.kt`)

- Header: an independent Done cell, `minimumWidth`/`minimumHeight` **48 dp**, with an
  explicit **8 dp** gap from the title. The title wraps on word boundaries (no 11 sp
  autosize). At **2x** the header stacks: title row, then the same Done cell in its own
  row with an 8 dp top gap.
- Proof: `CompareView` keeps the stroke on the outer rounded container only, insets every child
  horizontally, and clips to the same 16 dp shape. Before/After canvases and labels no longer
  paint over the proof edge.
- Footer: the `rsBottomBar` host no longer paints a second rounded stroked box. The one
  footer surface is the existing `SwPrimaryBar` (flat `tok_surface` + its 1 dp separator),
  with the existing single filled commit. No action, id, or callback changed.

### R3 — Image KB facts line (`ToolResultActivity.kt`)

- The KB token from `rs_image_facts` is now an unpunctuated metadata line of its own
  (`tag=result-image-size`). The dimension/type facts stay on the hero line joined with a
  no-break separator. A wrapped facts line can never begin with `·`, at any width/font.
- The line is hidden for PDF, file, state-only and already-compact results.

### R2 — Documents copy (`ToolResultActivity.kt`, `ExportAuthorization.kt`)

- `alsoSave()` still does the cheap state check, then inside the IO work calls
  `verifiedSaveSource()`: the **full** `ExportAuthorization.authorize(...)` (or
  `authorizeFile` for an exported file) for the exact output, and feeds
  **that proof's file** to the existing checked `DownloadSaver.saveFile` writer. The
  verifier still hashes and still refuses a stale revision, a replaced output, a protected
  or Vault byte set, and an unknown route.
- `ExportAuthorization` now compares canonical path identity on **both** sides of the
  directory/file/page checks. On a device whose app root is reached through a symlinked
  mount (`/data/user/0` → `/data/data`) this was reporting `UNVERIFIABLE` for ordinary
  Library bytes. All root, published-folder, Library-file, page-bytes, PDF-header and
  encryption checks are unchanged.
- A Documents refusal is now shown as `Could not save: <reason>` (existing
  `tools_result_save_failed` string) while the separate Library receipt line stays intact,
  so the two destinations cannot be read as one failure.
- New test: a real `compressScanForResult` output → result screen → **Also save** →
  exactly one Documents row holding the producer's exact bytes, no refusal.
- No bypass was added: `authorizeRoute` and the full gate remain mandatory.

## Render matrix

CI gate renders for this SHA are written to `gate-result/renders/` (artifact
`gate-result`, run for `ci/design-fix3`). Variants are exactly:

| width | font | light | dark | Hindi |
|---|---|---|---|---|
| 320 dp | 1.0 | `320dp-font100-light` | `320dp-font100-dark` | `320dp-font100-light-hi` |
| 320 dp | 2.0 | `320dp-font200-light` | `320dp-font200-dark` | `320dp-font200-light-hi` |
| 360 dp | 1.0 | `360dp-font100-light` | `360dp-font100-dark` | `360dp-font100-light-hi` |
| 360 dp | 2.0 | `360dp-font200-light` | `360dp-font200-dark` | `360dp-font200-light-hi` |

FP1 uses `gate-result/renders/j1/form-crop/<variant>.png` and
`.../j1/form-crop-applied/<variant>.png`; R1/R3 use
`gate-result/renders/w5b-result-pdf/<variant>.png` and
`.../w5b-result-image/<variant>.png` (plus the `-scrolled` captures).

## Per item: 1.3.0 | before | after

### FP1

- **1.3.0:** no Form photo screen (J1 is new after 1.3.0); no comparable element.
- **Before:** `build/device-rc131` Form photo crop evidence cited in the review
  (`G/j1/form-crop/320dp-font200-dark.png`, `.../320dp-font200-light.png`,
  `.../form-crop-applied/...`): Apply crop quiet, Cancel crop below the fold, Make file the
  bright commit, preset rows abutting.
- **After:** `gate-result/renders/j1/form-crop/` and `form-crop-applied/` at every variant
  above; the crop footer is the fixed bar (Apply filled + Cancel secondary, Make file GONE).

### R1

- **1.3.0:** the result header was the page title itself ("Done" / a compress headline) with
  actions below; there was no independent Done cell and no CompareView proof. The 1.3.0
  source at `42bafb0f` shows no separate Done control.
- **Before:** `build/device-rc131/default/045-compress-result.png` (Done adjacent to
  "Compress", Before/After painting over the proof card, stroked box around the Share
  commit) and the review's `G/w5b-result-pdf/320dp-font200-light-hi.png` /
  `320dp-font200-dark.png`.
- **After:** `gate-result/renders/w5b-result-pdf/<variant>.png` — 48 dp Done cell with an
  8 dp title gap (stacked at 2x), inset/clipped proof, one flat SwPrimaryBar footer.

### R3

- **1.3.0:** no image result in this shape (the image result is the J1 hand-off added after
  1.3.0). The 1.3.0 result did not carry `rs_image_facts`.
- **Before:** `G/w5b-result-image/320dp-font200-light.png` (leading `·` on the wrapped KB
  line) and `.../w5b-result-image-scrolled/320dp-font200-light.png`.
- **After:** `gate-result/renders/w5b-result-image/<variant>.png` — hero line has no
  leading separator; KB is an unpunctuated metadata line; both remain visible.

### R2

- **1.3.0:** `42bafb0f` predates the sharegate verifier; "Also save" wrote the output into
  Documents, but there was no byte/authority proof. This fix does not revert to that
  unchecked route.
- **Before:** `build/device-rc131/default/045-compress-result.png` — Library copy stated,
  then "The document's bytes could not be verified, so nothing was sent." The same refusal
  is recorded for the Form photo save in `build/device-rc131/index.md`.
- **After:** `ResultAlsoSaveTest.a real compress output reaches Documents with its exact
  bytes` (real producer output, exact bytes, no error) and the gate render
  `gate-result/renders/w5b-result-image/...` (normal image result, no refusal). On a
  refusal, the screen now says `Could not save: …` under the separate Library receipt.

## Limits

- CI only: no local Gradle, emulator or adb was run here.
- 1.3.0 has no exact render pair for J1 or the W5b CompareView (those screens did not
  exist); the 1.3.0 column states that rather than inventing pixels.
- Phone save/share on the final binary still needs the founder's device pass; this report
  claims the verifier and the writer wiring, not an external-storage observation.
