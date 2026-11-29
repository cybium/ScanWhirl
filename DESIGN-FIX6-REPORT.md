# DESIGN-FIX6-REPORT — ET1, ET2, Merge, Unlock, selected chips, QR

Worktree `lanes/designfix6`, branch `ovh/design-fix6`, base `origin/release/1.3.1-safety`
(`e74e1588`). Fix commit `7340f45a`. Files touched: `ToolSetupActivity.kt`, `MergePdfActivity.kt`,
`LockToolsActivity.kt`, `QrScanner.kt`, `strings_co.xml` (+ `values-hi`), their tests. No change to
`gate.yml`, `tools/ci` or `gate.ps1`; no assertions weakened.

## Before | after

"Before" = the exact frames the review cited (artifact names unchanged). "After" = frames written
by `DesignFix6RenderTest` to `gate-result/designfix6-renders/`, shipped in the gate artifact.

| Row | Before (review evidence) | After (this tree, gate artifact) |
| --- | --- | --- |
| ET1 ZIP, no inputs | `E/tool-zip-font200.png` — bare "Options" | `designfix6-renders/zip-no-options-360-dark.png` — no "Options", no placeholder |
| ET1 Long image | `E/tool-long_image-font200.png` — "Options / This tool has no options." | `designfix6-renders/long-image-fact-360-light.png` — outcome fact only |
| ET1 Clear metadata / Slides | `E/tool-remove_metadata-font200.png`, `tool-to_powerpoint-font200.png` | same rule; asserted by `DesignFix6UiTest` (fact kept, heading gone) |
| ET2 Pages empty | `P/pages_by_range-320-dark-font200.png`, `-320-light-font200.png` — bright Continue, no document | `designfix6-renders/pages-empty-320-dark-font200.png` — no-document hint + greyed Continue |
| ET2 Pages real range | same legs with no range gate | `designfix6-renders/pages-valid-range-360-light.png` — enabled once the range is valid |
| Merge receipt | `A/020-tool-merge.png` — "New copy saved. Original kept." before any merge | `designfix6-renders/merge-prospective-360-light.png` — "Saves a new copy. Your original stays as it is." |
| Unlock empty | `A/047-tool-unlock.png` — Scan, From this phone and From a PDF file compete | `designfix6-renders/unlock-empty-360-light.png` — one PDF file action, no-eligible title |
| Selected chip tick | `A/034-tool-to-excel.png`, `E/tool-to_excel-font200.png` — white tick on light teal | `designfix6-renders/selected-chip-360-light.png` — tick in the label's selected ink |
| QR failure copy | `A/019-tool-qr-code.png` — cause repeated in the error | no device camera/Play-services frame in CI; copy is asserted by `QrFailureCopyTest` |

## Fixes

- **ET1** `ToolSetupActivity`: `buildOptions()` no longer adds "This tool has no options." (and the
  now-empty ZIP branch is gone). The "Options" heading is added only when `optionsHost` holds a real
  control; a `note()` fact is tagged `NOTE_TAG` and never counts. Long image, Clear metadata and
  Slides keep their truthful outcome fact; Excel/Word/PDF-to-JPG keep the heading.
- **ET2** `ToolSetupActivity`: `runReady()` is the same fact check the run performs — for the
  combined Pages route a selected document plus a range that `PageRanges.parse` accepts. Blank,
  out-of-document and backwards ranges leave Continue disabled, non-clickable and at 0.38 alpha;
  `updateRangePreview()` re-evaluates it on every keystroke. With no document the screen shows its
  existing `tools_setup_no_docs` hint and the greyed Continue.
- **Merge receipt** `ToolSetupActivity.buildNameOption()` and `MergePdfActivity.promptName()` show
  the new prospective `co_new_copy_prospective` ("Saves a new copy. Your original stays as it is." /
  Hindi). `co_new_copy_receipt` is unchanged and no longer used before a run in these two screens.
- **Unlock** `LockToolsActivity`: the Unlock caller passes no Scan/Import empty callbacks, always
  offers the single explicit "From a PDF file" action, uses the truthful `r3fit_no_locked` title
  and its own truthful body ("Choose a password-protected PDF from your phone." / Hindi) when no
  protected document exists, and hides the shared picker's duplicate "From this phone" link.
  `DocumentPicker.show` gained an optional `noEligibleBody` so a host can state that truth; Protect
  is unchanged.
- **Selected chips** `ToolSetupActivity.paintChip()`: the compound `ic_sym_check` gets a
  `PorterDuffColorFilter` of the same selected ink as the label (`cyan_primary`); the outlined
  selected surface and the tick both stay.
- **Spacing** `ToolSetupActivity`: one vertical rhythm for every option layout - 16 dp between
  stacked groups (source, outcome control, range field and each option group) and 8 dp from a
  label to its own control. `note()` carries no hidden vertical padding any more; `addNote()`
  places each supporting fact with the same token. This closes the touching boxes on the Pages
  empty state and the helper-on-heading gap in Merge.
- **QR** `QrScanner.kt`: the generic fallback (`s1_reason_scanner_failed`) is passed through
  directly, so it is not nested inside `qr_scanner_error`; a specific reason still uses the
  template.

## Tests

New: `ui/tools/DesignFix6UiTest.kt` (ET1 heading/placeholder, ET2 empty/blank/invalid/valid range,
Merge prospective copy, selected/unselected chip ink), `ui/qr/QrFailureCopyTest.kt`,
`designfix6/DesignFix6RenderTest.kt` (the after frames).
Updated to the new intended behaviour (not weakened): `ToolSetupNameCoTest` (prospective note, no
pre-commit receipt), `ToolSetupContinueFixTextTest` (Pages range gate), `R3PickerEmptyTest` and
`W6PickerPilotTest` (Unlock has one real route).

## Gate

Pushed to `ci/design-fix6` (full gate) and `cc/atlas-design-fix6` (CircleCI screen atlas).

## Flag (outside this lane's files)

`BatchActivity.showActionSheet()` still prints `co_new_copy_receipt` before its run; the same
past-tense receipt rule applies there, but that file belongs to another lane.
