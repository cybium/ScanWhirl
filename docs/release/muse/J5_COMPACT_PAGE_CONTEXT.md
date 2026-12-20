# Organize at 320dp: show the page position before the image

## Exact evidence

- Original SHA 827651c44f30106486a33e97d4703b67ed3ea79a, [original Atlas 50576360600](https://github.com/cybium/ScanWhirl/actions/runs/50576360600), small24/090-j5-selection-bar: only 93dp of selected grid and neither thumbnail's page number in view. Inspected original PNG.
- Verified predecessor c12700c7d33415bbaa60679b3f5987f7cb1461b6, [Atlas 50611445127](https://github.com/cybium/ScanWhirl/actions/runs/50611445127), same PNG/XML state on the same fictional fixture: selected grid is 203dp (+110dp), scrollable, with pinned Save copy and much more of the page. Both original current-slot labels show at most about 10dp of their bounds; visually only the glyph tips. Previous-slot context is entirely below the dock. The 4,344-test Gate and 390-state Atlas were verified for that predecessor, **not** proof that page context passed. Both PNGs were independently inspected.
- Source cause: item_page_grid.xml orders a fixed 3:4 preview before pageNum; PageGridView appends moved-record provenance after it. Being reachable with scrolling does not make those labels legible on first paint.

## Single-scope corrective design

In ordinary Organize only, while selected and at 320dp or narrower, place the existing current ordinal and existing previous-slot label ahead of their own paper, not on top of it. Paper uses the same 3:4 dimensions and keeps its content. A reserved but invisible line lets adjacent thumbnails align without inventing a previous-slot value for unaffected pages. No click, auto-scroll, zoom, storage, original file, draft sequence, route, page ID, page-context text, TalkBack action or entitlements changed. The original caption returns below the paper when leaving selection; large, protected and non-Organize layouts are unchanged.

**Tradeoff:** first paint gives some lower-photo area to page identity; the full-size image and 48dp bottom drag handle remain reachable with deliberate grid scrolling. The 48dp checkbox and action dock/Save remain in their original geometry. It is not a claim that every drag handle fits on the initial frame.

## Exact candidate-only acceptance

Use one authorized native GitHub run at a time, after the already queued flagship work. Gate with lint first (zero failures/skips/lint errors; no reduced 3,800 floor), then unchanged full five-leg Atlas; same exact source and APK SHA in all evidence, 390 existing required states. No local Gradle, emulator or adb. Supplemental assertions are separate, with no edits to journey selectors/thresholds.

1. **Compact first frame:** reproduce the original same 3-page fixture/reorder (same source hashes and API 24 / 320dp natural screenshot). Capture small24/090 prior to any navigation swipe. Compare complete page 1/2 ordinal bounds and clipping, and the real previous-slot label (the actually moved card only). All words/number glyphs readable and above the thumbnail; at least 96dp of paper visible in English; check previous-slot/ordinal contrast, no mark on document, pinned Save and enabled instructions. Two 48dp selection targets with clear state, pinned action sizes unchanged. Record actual visible image dimension; do not convert the design target into a candidate result.
2. **Same synthetic order:** select both, deliberately scroll to get a full drag handle and last page, back to page 1; orbit order/read actual marks. Rotate/save named copy, verify output actual page order/rotation and unchanged source document bytes; Undo and Back/cancel preserve the original behaviour. Verify correct spoken positions and current state, with keyboard and native TalkBack as separate evidence.
3. **Unchanged other layouts:** record compact Hindi at standard and larger text, and English/Hindi bigger devices plus usual original state captures. System 200% is the system setting; distinguish existing effective 130% cap from true 200% verification. Signs of clipping, cropped hits, new auto-scroll, unplanned identity changes, or frame dropping fail the corresponding check. Never demand captures from protected windows.
4. **Regression proof:** two added Robolectric cases drive real draft reorder, selected first viewport, complete bounds for current and previous-slot labels, no adjacent fake provenance, unchanged thumbnail size and source bytes, full select/Save targets, scroll to page 3 and restore normal footer. Git/static checks do not stand in for native afters.

No merge, package release, Play upload or competitive/SPUS claim.
