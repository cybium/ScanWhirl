# DESIGN-FIX3 — Form photo (J1) + result screens

Builder 3. Branch `ovh/design-fix3`; releases `ci/design-fix3` and `cc/atlas-design-fix3`.
Base `origin/release/1.3.1-safety` (`e74e1588`), reference 1.3.0 = `42bafb0f`.
Files: `FormReadyActivity.kt`, `ToolResultActivity.kt`, `CompareView.kt`,
`ExportAuthorization.kt` (R2/R17 identity only).

Lead decisions followed: REVIEW-A wins over the GPT review; where they differ this is a
1.3.0 revert. No test assertion was weakened; tests that pinned the 1.3.1 look were re-pinned
and are called out.

## Result screen (`ToolResultActivity.kt`, `CompareView.kt`)

- **R1/R2 — Done removed.** The 1.3.1 top-right `Done` text action is gone; the header is
  1.3.0's back arrow + tool title only. This removes the `CompressDone` /
  `Form photoDone` / Hindi collision and the duplicate exit (back already returns to the
  Library). No replacement control.
- **R6 — one footer surface.** `rsBottomBar.background = null`. The existing `SwPrimaryBar`
  is the only surface (flat `tok_surface` + its 1 dp separator); the cyan commit is the only
  rounded fill. No outer capsule/moat. Top margin 8 dp.
- **R7/R8/R9 — quiet More options.** 1.3.0 disclosure restored: a 50 dp `textAction`
  ("More options" ↔ "Fewer options"), no `rs_more`, no `ic_sym_more_horiz`, no outline,
  always in the scroll column (never moves into the dock at 1.3× or in Hindi). The panel
  stays directly below it in the same column.
- **R10 — icon beside its label.** The footer commit's 20 dp glyph is an inline `ImageSpan`
  in the same centred text run as the label (`"  Share"`), not a compound drawable pinned
  to the view's left edge. Id, tag, click target and 56 dp height are unchanged.
- **R3 — whole image proof.** `previewHost` inside the 150 dp `visualHost` is now
  `MATCH_PARENT`, so the whole page is fitted (1.3.0's whole preview) instead of a 216 dp
  child clipped to 150 dp. `clipToOutline` keeps the rounded card.
- **R4 — visible expand cue.** The existing `previewHint` is now a visible 12 sp
  "Preview · open" scrim at the bottom of an expandable image proof; it is hidden for
  compare/state proofs and the TalkBack description is unchanged.
- **R5 — receipt hierarchy.** One receipt view, styled with spans: 14 sp secondary status,
  18 sp bold primary file name, 14 sp secondary "original kept" suffix. Same text content,
  same ids; the visible hierarchy matches 1.3.0.
- **R11/S2-4 — card labels inside the stroke.** `CompareView` padding is 16 dp start/end and
  12 dp bottom; `Before`/`After` labels have 16 dp start/end padding; `pageChip` has 12 dp
  bottom padding. Content is clipped to the 16 dp card shape.
- **R12 — capped compare chrome.** Panel labels, `Page 1` and `Zoomed preview` auto-size
  between 12 and 16 sp and the label rows are 32 dp (not 48 dp), so at 200 % the chrome no
  longer dominates the evidence. `CompareViewTest` was re-pinned: these labels are headings,
  not dead buttons.
- **R15/S2-3 — readable Sign/Redact proof.** `AFTER_ONLY` uses a 220 dp portrait card whose
  width is the decoded page's own aspect ratio, centred on the dark canvas. The page is no
  longer a postage stamp inside a wide 104 dp white strip. Compress's two wide panes are
  unchanged.
- **R24 — labels are headings.** `newLabel` no longer calls `SwStyle.asButton`; the
  "Show before/after" content description that promised a toggle is gone, and
  `ViewCompat.setAccessibilityHeading(true)` is set. Re-pinned in `CompareViewTest`.
- **R25 — no lone chip.** `AFTER_ONLY` hides the `Page 1` chip (there is no zoomed pair to
  caption); the After heading remains. Re-pinned in `ToolResultCompareTest`.
- **R19/R3 — no leading separator.** Image facts, page facts, receipt/library sentences and
  the applied-crop note join with `\u00A0· ` (no-break space before the middle dot), so a
  wrapped line can only break after the separator. The KB token stays in the facts line.
- **R17/R2 — no false failure on a normal result.** `alsoSave()` now obtains the **full**
  `ExportAuthorization` proof for the exact producer output and feeds that proof's file to
  the checked `DownloadSaver`. `ExportAuthorization` compares canonical identity on both
  sides of its path checks, so a symlinked app root no longer reports `UNVERIFIABLE` for
  ordinary Library bytes; byte/revision/protection refusals are unchanged. A Documents
  refusal is prefixed "Could not save: …" and never replaces the separate Library receipt.

## Form photo (`FormReadyActivity.kt`)

- **F1 — Choose photo in flow.** `pickButton` is in the setup column (after the framing row,
  16 dp top margin), not in the pinned dock; `applyBar` is hidden until an image exists and
  returns for the picked/crop states. Column bottom padding is 24 dp so the last setup row
  clears the picked dock.
- **F2 — pinned app bar.** Back + title are a sibling above the ScrollView; notice/About stay
  in the scroll. The title can no longer scroll away on picked/range/crop.
- **F3 — preset rows.** Every row after the first gets the same 8 dp gap as the chips in a
  row.
- **F4 — stacked range fields.** `minLines` is 1 when the pair is stacked, 2 only for the
  two-column baseline pairing.
- **F5/F6 — crop dock.** While crop handles are live the fixed dock holds **Apply crop**
  (the one filled primary) + **Cancel crop** (secondary) and **Make file is hidden**; the
  in-flow `Crop to fit` entry is hidden during the editor.
- **F7 — recrop after Apply.** `Crop to fit` is visible again whenever the editor is closed
  (including after Apply), so a frame can be refined; `Cancel crop` remains the undo.
- **F8 — truthful note.** After Apply the note is "Crop to fit · W × H", not
  "Whole photo kept".
- **F9 — Range lands on the proof.** Switching to Range scrolls the framing preview back
  under the rule block (same treatment as after picking).
- **F10 — rounded page.** `FitPreviewView.onDraw` clips to the card's 14 dp rounded shape.
- **F12 — preset type.** Preset chips are 14 sp like the other choice chips.
- **F8/R19 — separators.** The applied-crop note composes with `\u00A0· `.

## Reported, not edited (outside these files)

- **R22 duplicate "(2) (2)"**: `app/src/main/java/com/scanwhirl/app/util/ExportNames.kt:108`
  (`uniqueName`): it appends ` (n)` to a stem that already ends in ` (2)`. Fix is to strip a
  trailing `\s*\(\d+\)$` from the stem before numbering. `DocumentNames.unique` has the same
  shape. Not edited: `util/ExportNames.kt` is not in this lane's file set.
- **F11 number format**: `app/src/main/res/values/strings_form1.xml:17` and
  `values-hi/strings_form1.xml` (`form1_example` uses `%1$dx%2$d`, readout uses `x`).
  Strings are outside this lane's file set.
- **F13 / R21 Hindi copy**: `values-hi/strings_form1.xml` (`form1_kb_info`),
  `values-hi/strings_rs.xml` (`rs_more`, `tools_result_done`). Strings are outside this
  lane's file set.
- **R16 signed hero, R18 zoom-crop bleed, R23 void**: not changed in this pass.

## After renders (CI gate, this SHA)

Images are copied to `build\design-fix3-after\` from the gate artifact. The source sets are:

- `gate-result/renders/j1/form-crop/` and `j1/form-crop-applied/`
  (FP1 crop footer) and `j1/form-picked/`, `j1/form-range/`, `j1/form-passport/`.
- `gate-result/renders/w5b-result-image/` and `-scrolled`
  (whole proof, KB line, footer, More) and `w5b-result-pdf/` and `-scrolled`
  (proof inset, footer, More, receipt).

Variants (320/360 dp × 1.0/2.0 × light/dark + Hindi) as produced by `RenderMatrix.STANDARD`
(plus the extra 1.3 row for the W5b screens):

| width | font | light | dark | Hindi |
|---|---|---|---|---|
| 320 dp | 1.0 | `320dp-font100-light` | `320dp-font100-dark` | `320dp-font100-light-hi` |
| 320 dp | 2.0 | `320dp-font200-light` | `320dp-font200-dark` | `320dp-font200-light-hi` |
| 360 dp | 1.0 | `360dp-font100-light` | `360dp-font100-dark` | `360dp-font100-light-hi` |
| 360 dp | 2.0 | `360dp-font200-light` | `360dp-font200-dark` | `360dp-font200-light-hi` |

### 1.3.0 | before | after

| Item | 1.3.0 (`42bafb0f`) | Before (1.3.1 / phone) | After (this SHA) |
|---|---|---|---|
| Result header | back + title, no Done | `D/default/045`, `D/default/034`: title + Done collide at 320/2.0/Hindi | `w5b-result-pdf`, `w5b-result-image` at each variant: back + wrapping title, no Done |
| Result footer | in-flow buttons, no outline dock | `D/default/045`: double rounded outline, orphan glyph | one `SwPrimaryBar` surface; icon inline with label |
| Result More | 50 dp "More options"/"Fewer options" text | outlined `⋯ More` pill; moved into dock at 1.3×/Hindi | quiet 50 dp text in the column at every variant/locale |
| Image proof | whole ~200 dp preview | `G/w5b-result-image/320dp-font200-light`: 216 dp child in 150 dp host, cut page | `w5b-result-image` renders: whole page in the 150 dp card |
| Image KB facts | n/a (no J1) | leading `·` on the wrapped KB line | `w5b-result-image`: unpunctuated KB metadata line |
| Sign proof | n/a (no CompareView) | `D/default/034`: 43×88 dp page in a 104 dp strip | `AFTER_ONLY` 220 dp portrait card at page aspect (no gate fixture; code path) |
| Form photo setup | no such screen | `j1/form-picked` etc.: dock slices a rules row | `j1/form-picked`: Choose photo in flow; dock only after pick |
| Form crop | no such screen | `j1/form-crop/320dp-font200-light`: Cancel cut by Make file | `j1/form-crop`: Apply + Cancel in fixed dock, Make file hidden |
| Crop applied | no such screen | `form-crop-applied`: note says "Whole photo kept" | `form-crop-applied`: "Crop to fit · W × H"; Crop to fit returns |
| Normal result save | unchecked write | `D/default/045`: "bytes could not be verified" | `ResultAlsoSaveTest` real-compress test; no refusal on a normal result |

## Limits

- CI only: no local Gradle, emulator or adb was run here.
- 1.3.0 has no exact render pair for J1 or the W5b CompareView (those screens did not exist);
  the 1.3.0 column states that instead of inventing pixels.
- The Sign proof has no gate fixture; it is verified by source and unit path, not a PNG.
- External Documents/Share behaviour on the final binary still needs the founder's device
  pass; this report claims the verifier and the writer wiring, not an external-storage
  observation.
