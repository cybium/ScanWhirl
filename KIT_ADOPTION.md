# Kit adoption — C1–C8 (lane `ovh/kit2`)

The shared Views kit now implements DESIGN_DIRECTION §C. Every screen lane adopts these
components instead of forking a local dock, rail, pager, sheet or chip style. Public APIs that
existed before this lane are unchanged; new behaviour is additive. The only intentional visual
changes to old components are listed under “What was upgraded in place”.

Files you own stay yours: this lane did **not** edit any live-lane screen. Adopt the snippets
below inside your own worktree.

## Component index

| Spec | Class / entry point | What it replaces |
|---|---|---|
| C1 | `SwPrimaryBar` (`SwResultActionArea` is the result variant) | floating primary buttons, commit buttons outside the layout, footers that cover content |
| C2 | `SwEditorToolRail` + `EditorTool` | mixed icon tiles / text links / outlined pills in one workspace row, sideways-scrolling tool strips |
| C3 | `SwPagePager` | full-bleed page capsule, separate stacked Previous/Next outlines |
| C4 | `SwSheet.setCommands(...)` + `SwSheetActionRow` | ragged outline stacks and ungrouped sheet actions |
| C5 | `SwChip.bindChoice(...)` + `SwSegmentedControl` | checked outlines, weak tonal presets, two disconnected mode buttons |
| C6 | `SwOutcomeBlock`, `SwFactsBlock`, `SwReceiptBlock`, `SwPreviewCard`, `SwResultActionArea` | generic “PDF ready” hero, facts below proof, stacked secondary buttons |
| C7 | `SwSettingRow` (+ `SwStyle.groupCard()`) | hand-built Settings/Me rows with mixed trailing controls |
| C8 | `SwHelperBanner` | hint capsules over the paper, tutorial cards, clickable info text |

---

## C1 — bottom primary bar

```kotlin
val bar = SwPrimaryBar(this).apply {
    setPrimary(getString(R.string.save_to_phone), R.drawable.ic_sym_download) { save() }
}
root.addView(scrollViewport, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
root.addView(bar)                       // sibling: reserves its own space, never overlays
bar.padForInsets(root)                 // ONLY if the root does not already apply insets
```

* One button, 56dp minimum, 16dp radius, 16sp/700, centred icon+text group; `tok_accent` /
  `tok_on_accent`; disabled is `tok_surface_3` / `tok_text_2` with no ripple.
* `setWorking("Saving…")` keeps the footprint, blocks a second submit and states the activity.
* `SwResultActionArea` adds `createMoreButton()` — place it in the **header**; secondary actions
  belong in the More sheet, never in the dock.
* Wrap the scroll viewport in `weight=1`; never `FrameLayout` the bar over the last row.

## C2 — editor/viewer tool rail

```kotlin
val rail = SwEditorToolRail(this).apply {
    setTools(listOf(
        SwEditorToolRail.EditorTool("hide", getString(R.string.hide_box),
            R.drawable.ic_sw_private, checkable = true, checked = true),
        SwEditorToolRail.EditorTool("select", getString(R.string.select_pages),
            R.drawable.ic_sw_checkbox_on),
        SwEditorToolRail.EditorTool("find", getString(R.string.find_button),
            R.drawable.ic_sw_search_pages)
    ))
    onTool = { tool -> when (tool.id) { "hide" -> armHide(); /* … */ } }
    onMore = { overflow -> openMoreSheet(overflow) }
}
rail.setChecked("hide", true)           // persistent armed state
```

* One row, 16dp outer inset, 8dp gaps, ≥56×64dp cells, 24dp glyph, 14sp/600 label, 12dp face.
* **More is always pinned last and labelled.** Allocation uses measured EN/HI label widths; the
  tools that do not fit arrive in `onMore` (the hidden `overflowTools()`), so More never runs off
  the edge and the rail never scrolls sideways.
* Armed = `tok_accent_soft` + 1dp `tok_accent` + visible check + `tok_text` label; TalkBack
  hears “armed”. Launch actions (More/Find) are buttons, not checkable.
* Caller order = priority order. For J4 pass Hide box, Select, Find; Find overflows first.

## C3 — page pager

```kotlin
val pager = SwPagePager(this).apply {
    bind(page = 1, count = 6)                    // 1-based; hides itself on a single page
    onPrevious = { goPage(page - 1) }
    onNext = { goPage(page + 1) }
}
root.addView(pager, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
    gravity = Gravity.CENTER_HORIZONTAL
})
```

* Centred wrap-content; hard cap **244dp** or parent-32dp; 48dp arrow targets; 14sp/700 counter;
  `tok_surface_2` track at 12dp; no per-arrow round backing.
* `bind()` disables the arrows at the ends but keeps their position and visible muted glyph.
* Review counts: `setCounter("1 of 2 to check", "1 of 2 to check")`, then
  `setNavigationEnabled(canBack, canForward)`. The actual page identity stays separate.
* Long localized counts stack on their own line above the same arrows; nothing is cropped.

## C4 — action / More sheets

```kotlin
SwSheet.builder(this)
    .setTitle(R.string.doc_actions)
    .setCommands(listOf(
        SwSheetCommandGroup(getString(R.string.group_edit), listOf(
            SwSheetCommand("rename", getString(R.string.rename_copy), R.drawable.ic_sym_drive_file_rename),
            SwSheetCommand("rotate", getString(R.string.action_rotate), R.drawable.ic_sw_rotate)
        )),
        SwSheetCommandGroup(getString(R.string.group_page_zoom), listOf(
            SwSheetCommand("page", getString(R.string.go_to_page), R.drawable.ic_sw_focus_page)
        )),
        SwSheetCommandGroup(null, listOf(
            SwSheetCommand("trash", getString(R.string.move_to_trash),
                R.drawable.ic_sw_delete, destructive = true)
        ))
    )) { id -> handle(id) }
    .build()
    .show()
```

* Opaque `tok_surface`, 24dp **top** corners, square bottom, one 48dp title/close header, one
  exit, one body scroller. Group labels 14sp/500; rows 56dp with 24dp icon + 12dp gap + 16sp/600
  label; one inset separator **between groups only**; destructive rows in `tok_danger`.
* `checked = true/false` on a command makes it a one-of radio (state applied on tap); plain
  commands are actions. Multi-select stays `setOptions(..., multiChecked = ...)` + one Apply.
* Existing `setOptions`, `setInput`, `setPrimary`, `setSecondary`, `lockDrag`, `secure`,
  `keepOpenOnPrimary`, `setPrimaryStayOpen` and all ids are unchanged.

## C5 — choice chips and segmented controls

```kotlin
chip.bindChoice(R.drawable.ic_sw_pdf_file, getString(R.string.pdf_only), checked = isPdf)
chip.setOnClickListener { chip.setChecked(!chip.isChecked); filter(isPdf = chip.isChecked) }

segmented.setSegments(
    listOf(
        SwSegmentedControl.Segment("range", getString(R.string.range)),
        SwSegmentedControl.Segment("exact", getString(R.string.exact))
    ),
    selectedId = modeId
) { id -> modeId = id; keepPerModeValues() }
```

* ON is unmistakable: `tok_accent_soft` over the real surface, 1dp `tok_accent`, visible check,
  `tok_text` 700 ink, plus CheckBox/RadioButton semantics. OFF has a functional `tok_boundary`.
* Chips are ≥48dp and flow-wrap as whole targets (`SwFlowLayout`); no horizontal scroll for
  required choices.
* Two peer modes in one `SwSegmentedControl` track; when the measured labels cannot share the
  width they join vertically at full width with the same order/state.
* Existing `SwChip.bind(...)` action chips and `Widget.ScanWhirl.Button.ModeToggle` keep their
  APIs; the style now has real `state_checked` fill/stroke/ink.

## C6 — result primitives

```kotlin
val body = LinearLayout(this).apply { orientation = VERTICAL; setPadding(dp(16), …) }
body.addView(SwOutcomeBlock(this).apply {
    bind(getString(R.string.photo_ready), getString(R.string.inside_range),
        R.drawable.ic_sym_check_circle, SwTone.OK)
})
body.addView(SwFactsBlock(this).apply {
    setFacts(listOf(
        SwFactsBlock.Fact.comparison(getString(R.string.size), "18.6 KB", "42 KB"),
        SwFactsBlock.Fact(getString(R.string.dimensions), "1654 × 2339 px"),
        SwFactsBlock.Fact(getString(R.string.format), "JPEG")
    ))
})
body.addView(SwReceiptBlock(this).apply {
    bind(getString(R.string.saved_to_library), "Form photo · 29 Nov 2026")
    setAction(getString(R.string.open)) { openOutput() }
})
body.addView(SwPreviewCard(this).apply {
    setSingle(pageDrawable, getString(R.string.saved_copy_page_1))
    setExpandable(true, inPlace = true)
})
root.addView(scroll(body), weight1)
root.addView(SwResultActionArea(this).apply {
    setPrimary(getString(R.string.save_to_phone), R.drawable.ic_sym_download) { save() }
})
```

Order is fixed: task header → outcome → facts → receipt → proof → one primary. Secondary
actions (Adjust, Show in Library, Keep this copy) go in one More sheet behind the header
`createMoreButton()`. The preview card is the single expand entry (≥48dp). Facts values use
non-breaking spaces inside each measurement so “18.6 KB” never splits; at 320/2.0 labels stack
above values.

## C7 — list / settings rows

```kotlin
val card = LinearLayout(this).apply {
    orientation = VERTICAL
    background = SwStyle.groupCard(this@Screen)
}
card.addView(SwSettingRow(this).apply {
    bind(R.drawable.ic_sw_settings, getString(R.string.appearance),
        getString(R.string.appearance_sub), trailing = SwSettingRow.Trailing.CHEVRON)
})
card.addView(SwSettingRow(this).apply {
    bind(R.drawable.ic_sw_saved, getString(R.string.save_copies),
        trailing = SwSettingRow.Trailing.SWITCH, checked = prefs.alsoSave)
    onSwitchChanged = { prefs.alsoSave = it }
})
```

* One 16dp group card, no radius between adjacent rows; row state layer 12dp; 56dp title-only /
  64dp with subtitle; 16dp sides, 8dp vertical; 24dp icon + 12dp; 16sp/600 + 14sp/400.
* One trailing affordance: chevron, radio, check, value or switch. Switch rows expose one named
  toggle (the switch is decorative to TalkBack) and no nested duplicate stop.
* Destructive rows use `tok_danger`; disabled rows stay readable, lose the chevron and do not
  ripple. `ToolRow` remains the tools/search destination row; `DocCard` remains the thumbnail row.

## C8 — instruction / helper banner

```kotlin
SwHelperBanner(this).apply {
    bind(getString(R.string.drag_to_hide), SwHelperBanner.Kind.NEUTRAL)
}
```

* In-flow only, 16dp gutters, 12dp radius, 12dp/8dp padding, optional 20dp icon, 16sp/500,
  wraps whole words and grows. `WARN`/`ERROR`/`OK` use the semantic soft fills; passive (no
  pressed/checked/disabled, not clickable). Warn/error are live-polite; neutral is not a live
  region. One short instruction per screen: move education to the More sheet, not a second banner.

---

## Before → after, per live lane

### W5b (results, Library/shell, Tools, Pro)
* **Before:** result hero + stacked outlined actions; facts after proof; footer can cover the
  last receipt line at 2.0. Library selection uses a tall pill card; Tools/Pro mix tile grids.
* **After:** `ToolResultActivity.render` composes `SwOutcomeBlock` → `SwFactsBlock` →
  `SwReceiptBlock` → `SwPreviewCard` → `SwResultActionArea`; one `createMoreButton()` in the
  header; `LibraryScreen` uses `SwSettingRow`/`SwChip.bindChoice`; Pro/feature lists use
  `SwSettingRow` and full-width `ToolRow`. No second filled action.

### J1 (Form photo)
* **Before:** inline preset chips/units, `Choose photo` inside the fields, measured facts split
  between “1 KB” and “18.6 KB”, primary Share pinned under a secondary.
* **After:** `SwSegmentedControl` for Range/Exact (or `SwChip.bindChoice` for presets),
  `SwHelperBanner` for the in-flow crop/rules instruction, `SwPrimaryBar` for the one commit,
  and the C6 order on the result (`Fact.comparison` for actual size vs 20–50 KB, dimensions,
  format, real DPI only when measured). Adjust goes in More.

### J2 (Compress)
* **Before:** four differently styled estimates, disconnected target pills, “Continue”, footer
  under the Options row; missed result leads with Share.
* **After:** one `SwSegmentedControl` for Quality/Aim, one radio list (`SwSheet.setOptions` or
  `SwSettingRow` RADIO rows) with right-aligned estimates, `SwChip.bindChoice` for target chips,
  `SwHelperBanner` for the one validation error. Missed result = `SwOutcomeBlock` (WARN) +
  `Fact.comparison` + `SwPrimaryBar("Choose another size")`; “Keep this copy” is a quiet More row.

### J3+J4 (Sign, Hide, Review)
* **Before:** Sign/Text icon tiles + Date/More outlines + Find bare link in one row; full-width
  page capsule; separate stacked Previous/Next in Review; hint over the paper; ragged More stack.
* **After:** one `SwEditorToolRail` (Sign, Text, Date, More; Hide box, Select, Find, More), with
  `setChecked` for the armed box and `onMore` for overflow; `SwPagePager` inside the 16dp margins
  (`setCounter` for “1 of 2 to check”); `SwHelperBanner` above the page, never over it;
  `SwSheet.setCommands` groups Edit / Page & zoom / Help and removes signing commands from Hide;
  Review acknowledgement + Save gate use `SwPrimaryBar`, Hidden/Original uses
  `SwSegmentedControl`. The full-bleed `pageNav` capsule painted in
  `StampEditorActivity.paintChrome` is **deprecated** — replace the whole `pageNav` block with
  `SwPagePager`.

### J5 (Organize pages)
* **Before:** Save above a 2×2 tool grid; tall count header; selection actions reorder between
  1.0 and Hindi; generic “PDF ready” result.
* **After:** `SwEditorToolRail` as the compact contextual rail **above** the `SwPrimaryBar` Save
  dock (Rotate, Move, then overflow Extract/Delete), count + exit stay visible, grid keeps a real
  scroll viewport; `SwSettingRow`/`SwChip.bindChoice` for card selection and group cues; result
  uses C6 with “Organized copy saved” and Adjust in More.

### W7b-3 (digital import, read/preview, export)
* **Before:** import notice can appear as an inline card with a second Cancel/Close; preview
  failure copy is a bare sentence; export receipts are loose text lines.
* **After:** `SwHelperBanner` (WARN) only on the rasterising path, one `SwPrimaryBar("Import")`;
  preview failure = `SwOutcomeBlock(DANGER)` + one retry primary (no pretend file/location);
  successful export = C6 receipt with real location/name and one Share primary; More owns
  secondary export actions. Keep the digital/security behaviour untouched.

### W7b-7 (protection, digital Vault)
* **Before:** setup sheet competes with an in-page hero; protection methods look like two
  primary buttons; recovery routes are inline links; Vault empty state stacks two cards.
* **After:** `SwSheet.setCommands` for More/recovery routes, `SwSegmentedControl` or radio rows
  for equal security methods, `SwPrimaryBar` for the one Continue/Create, `SwHelperBanner` for
  the retention/warning fact, `SwEmptyState` unchanged for no-content. `lockDrag`/`secure`
  semantics are preserved (the drawing/password surface never moves under a stroke).

### polish1 (Me, Settings, About, Backup)
* **Before:** Me boxes each destination, About uses plain links, Backup has stacked emphatic
  actions and teal status lines; chips/radios differ per sheet.
* **After:** one `SwStyle.groupCard()` per group with `SwSettingRow` (chevron/switch/value),
  `SwSheet.setCommands` for Restore/privacy details, `SwPrimaryBar` for Create backup,
  `SwHelperBanner` for the single “No backup yet” status, `SwChip.bindChoice`/radio rows for
  Theme/Text size/Language. `SwEmptyState` remains the only empty composition.

---

## What was upgraded in place (compatible, but visible)

* `SwSheet` chrome: 16dp gutters, 24dp top corners, no cyan panel outline, 22sp/700 title,
  48dp grip region, 16sp message/options, 56dp primary at 16dp radius, one exit. Existing ids,
  `setOptions`, `setInput`, `setPrimary*`, `setSecondary*`, `lockDrag`, `secure` all still work.
* `SwSettingRow`: now 16/14sp type, 56/64dp heights, `tok_chevron`, optional switch/value/radio
  and `setChecked`; the original `bind(icon,title,subtitle)` still compiles.
* `SwChip`: choice variant added; action `bind` unchanged. `SwType` role sizes are now the
  spec's 22/16/14/12; Hindi metadata/captions resolve to 14sp through `values-hi`.
* `Widget.ScanWhirl.Button.Primary` / `.Commit` share geometry, Manrope 16sp/700 and the
  disabled selector; `ModeToggle`, `Chip` and `Chip.Home` now have real checked state lists.
* `Widget.ScanWhirl.Button.DockItem` is **deprecated** for workspace tool rows (see its comment);
  `ReviewTool` matches the C2 cell. Neither is referenced by any new kit component.
* `SwType` uses the bundled Manrope and the tested platform Devanagari fallback for Hindi; kit
  text keeps `includeFontPadding` in Hindi so matras stay attached.

## Deprecated / caller list

| Old treatment | Where it lives | Action |
|---|---|---|
| full-bleed page capsule (`pageNav` background, 999f arrow circles) | `ui/stamp/StampEditorActivity.kt` (J3+J4), `res/layout/activity_stamp_editor.xml` | replace with `SwPagePager` in J3+J4; the kit exposes no capsule |
| `Widget.ScanWhirl.Button.DockItem` as a workspace rail | `activity_page_viewer.xml` (merged viewer), `activity_document_viewer.xml` (J5) | migrate to `SwEditorToolRail`; style kept for legacy destination docks |
| `Widget.ScanWhirl.Button.ReviewTool` single-line 12sp cells | `activity_scan_review.xml` (merged review screen) | style now matches C2; no API change |
| hand-painted `ModeToggle` colours | `activity_scan_review.xml` | style now has real `state_checked` selectors |

No live-lane screen file was edited by this lane.

## Evidence

* `app/src/test/java/com/scanwhirl/app/ui/kit/KitRenderTest.kt` renders 13 component screens
  across 320/360dp × font 1.0/2.0 × light/dark + Hindi, writes every PNG under
  `build/test-results/testDebugUnitTest/kit-renders/<screen>/`, and runs `KitUiInvariants`.
* `KitComponentContractTest` pins geometry/semantics for C1–C8; `KitUiInvariantsControlTest`
  proves the checks fail on a 32dp target, a mid-word break, an over-wide pager, a duplicate
  filled primary and an overlapping bar.
* `KitUiInvariants` covers clipping/ellipsis, mid-word breaks, visible 48dp targets, the single
  accent-filled primary, component width bounds, bar/content separation and composited text/icon
  contrast from the rendered pixels.
