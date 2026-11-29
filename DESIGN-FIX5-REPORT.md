# DESIGN-FIX5 report — B1, B2, PR1, VA1

Base: `origin/release/1.3.1-safety` = `e74e1588` (candidate tree `ee46aede`, 1.3.0 reference `42bafb0f`).
Lane: `ovh/design-fix5` → pushed as `ci/design-fix5` and `cc/atlas-design-fix5`.
Gate: run **46297301654** — **GATE PASS** (shards 0–3, lint, manifest, verdict).
CI only: no local Gradle, emulator or adb run. All pixel evidence below comes from the gate
artifact (`app/build/test-results/testDebugUnitTest/**-renders/`, `gate-result/**`).

## B1 — primary ink on the accent (S1 candidate)

### Cause (traced, not a palette change)

The fill and the ink were resolved by **two different resource paths at two different times**:

* fill — `SwStyle.commitBackground(context)` → `SwStyle.color(context, tok_accent)` → a plain
  `getColor` read of the current configuration;
* ink — `ContextCompat.getColorStateList(context, sel_kit_primary_text)`, a **compiled colour
  state list**. Its `<item android:color="@color/tok_on_accent">` keeps the value from the
  resource configuration that populated the CSL cache. The gate matrix walks light → dark →
  light and the cached ink then stays on the previous mode while the fill follows the new one.

This is visible in the exact candidate renders as **both polarities of the same bug**:

| Evidence (candidate `ee46aede`) | Observed | Meaning |
|---|---|---|
| `K/c1-primary-default/320dp-font200-dark.png` | `#FFFFFF` on `#2FD3E3` (1.82:1) | day ink, night fill |
| `K/c1-primary-working/320dp-font200-light.png` | `#05252A` on `#007884` (~2.1:1) | night ink, day fill |
| `K/c1-primary-disabled/320dp-font200-light.png` | `#9DB2B8` on `#E3EAEC` (~1.9:1) | night disabled ink, day disabled fill |
| `S/backup-password-sheet-dark-font200.png` (review) | `#FFFFFF` on `#2FD3E3` (1.82:1) | same sheet-host path |

The tokens are not wrong: night already declares `tok_on_accent = #05252A` (8.85:1 on
`#2FD3E3`), day declares `#FFFFFF` on `#007884` (5.22:1). The failure is the mixed pair.

### Fix

* `SwPrimaryBar.kt` / `SwSheet.kt`: the commit ink is now a `ColorStateList` built **in code**
  from the same `Context` that paints the fill, in the same construction moment
  (`commitInkColors(context)`): enabled `tok_on_accent`, disabled `tok_text_2`.
  `sel_kit_primary_text` is no longer inflated by the kit, so its cached value cannot override
  the live host.
* `res/color/sel_kit_primary_text.xml`: enabled `?attr/colorOnPrimary`, disabled
  `?attr/colorOnSurfaceVariant` — the remaining XML consumers (Material style) bind to the same
  host theme that supplies `colorPrimary`, instead of a colour resource that can outlive a
  `uiMode` change.
* `BackupActivity.askPassword`: `Continue` is a real disabled control until both fields hold the
  same password of at least `FullBackup.MIN_PASSWORD` characters. Enabled/disabled/working all
  use the same pair; the click-time length/mismatch guards are unchanged.

### Verification matrix (after gate)

| State | Light | Dark |
|---|---|---|
| enabled | `c1-primary-default/360dp-font100-light.png` | `c1-primary-default/360dp-font100-dark.png` |
| disabled | `c1-primary-disabled/360dp-font100-light.png` | `c1-primary-disabled/360dp-font100-dark.png` |
| working | `c1-primary-working/360dp-font100-light.png` | `c1-primary-working/360dp-font100-dark.png` |
| sheet | `backup-password-sheet-light-font200.png` (Continue disabled on open) | `backup-password-sheet-dark-font200.png` |

Expected: day pair `#FFFFFF/#007884`, night pair `#05252A/#2FD3E3`, disabled pair
`tok_text_2/tok_surface_3` in each mode; no white glyph on `#2FD3E3`.

### Observed after (gate 46292636563, tree `ed706229`)

* `kit-renders/c1-primary-default/320dp-font200-dark.png` — dark ink on `#2FD3E3` (night pair).
* `kit-renders/c1-primary-working/320dp-font200-light.png` — white ink on `#007884` (day pair).
* `w5d-renders/backup-password-sheet-dark-font200.png` — Continue is the disabled pair
  (`tok_surface_3` fill, `tok_text_2` ink), visibly disabled.
* `w5d-renders/backup-password-sheet-320-light-font200.png` — same disabled pair at 320/2.0.

## B2 — About gap and the backup create choice (S3)

* `about_message` (EN `values/strings.xml`, HI `values-hi/strings.xml`): `\n\n` → `\n`.
  Before: `about-sheet-light-font200.png` / `about-sheet-dark-font200.png` (large unexplained
  gap after the version). After: same names in the new gate, one normal section gap.
* `BackupActivity.startBackup`: one short fact stays visible; the last sentence of
  `backup_choose_note` (the Vault/storage sentence, split at `.`/`।`) moves into the existing
  **More** sheet as its content, beside `backup_explain` (the sheet message itself stays
  `backup_explain`, as the W5d assertion requires). Before:
  `backup-choice-sheet-light-font200.png` / `-dark-`; after: same names.
* The two protect choices are **equal rows** (`tok_surface_2` fill, `tok_line` stroke, same
  56dp height, same 16dp ink, same width). Before: a filled primary over a bare text row. The
  two security choices themselves, their order and their actions are unchanged. Before:
  `backup-choice-sheet-320-light-font200.png`; after: same name.

## PR1 — Pro offline/unknown price (S2)

`ProScreen.showPrice()` now attaches the measured pinned offer **only when Play returned a real
price**. With an unknown price the offer is removed from the window: the placeholder amount is
`GONE` and the `Get Pro` purchase surface is detached. The truthful payment disclosure
("One payment. No subscription.") moves into the page flow with the price card, so it is still
readable; `Price unavailable` + `Try again` + `Continue free`/`Restore purchase` follow in normal
flow. `setPrice()` moves the card back into the measured offer and attaches it when a price
arrives. Trust chips use `SwFlowLayout`, so they wrap as whole pills instead of being squeezed to
an ellipsis.

Before: `polish1-renders/pro-320-light-font200.png` (pinned `Price shown by Google Play` card
covering the free/Restore pair; Restore clipped) and the matching `pro-320-dark-font200.png`.
After: same names; free/Restore whole and reachable; compact offer present only in the loaded
state. 320dp/2× and Hindi rows are covered by the same test matrix.

Contract update (not a weakened assertion): `ProFreeChipsTest` previously required the pinned
offer, price line and `Get Pro` to be visible in the unknown-price state — the exact state PR1
removes. It now asserts, at 1.0/1.3/2.0 and English/Hindi: promise chips whole and uncut,
`Price unavailable` and `Try again` whole, **no** `swProOffer`, **no** `swProBuy`, the placeholder
price not painted, and `Continue free`/`Restore` present in normal flow.

## VA1 — Vault setup framing (S3)

`VaultActivity.render()` → `paintVaultAction()`: while the Vault does not exist, **Recovery
code** and **Backup file** are plain `tok_text_2` status text with no outline, no plate and no
action glyph; when setup exists they return to the same outlined actions. `VaultActivity`'s
form, passcode gates, recovery flow and the encrypted-file behaviour are untouched; `Move back`
is not reintroduced. `VaultScreen` was inspected and has no outlined unavailable status rows.

Before: `w5e-renders/vault-setup-font200.png` (two tinted outline plates behind the setup sheet).
After: same name in the new gate.

## Review C additions (same lane)

* **S1-1 long sheets** — `SwSheet` body is now a bounded `MATCH_PARENT × 0dp` weight-1 viewport
  (not `WRAP_CONTENT`), `isFitToContents` + `skipCollapsed`, scrollbar on, and the root adds the
  navigation-bar inset to its 16dp bottom pad. The pinned footer therefore stays above the nav
  for the Backup choice/More/About sheets at 2.0. Shared: every `SwSheet` render (kit C4, J34
  More, document actions, backup, About) is re-checked by the gate.
* **S1-6 switch** — `sel_switch_track.xml` / `sel_switch_thumb.xml` restore 1.3.0's OFF/ON
  polarity. The exact 1.3.0 idle pair (`cyan_border_idle` track + `text_hologram_mid` thumb) is
  1.05:1 and would fail the kit's 3:1 gate, so the review's permitted alternative is used:
  OFF `tok_boundary` track + `tok_surface` thumb, ON `tok_accent` + `tok_on_accent`, disabled
  `tok_surface_3` + `tok_line`. OFF is no longer the heavy neutral `#707980` pill with a white
  thumb; ON carries the accent thumb in night.
* **S1-4 Restore** — `ActionStack` stacks when `fontScale ≥ 1.6` as well as when the measured
  labels do not fit, so 320/2.0 and Hindi get two full-width actions with two-line labels.
* **S2-8 Backup status** — Vault status and “No backup yet” use `tok_text_hologram_mid`, not
  `rv_accent`; only real links (More) keep accent ink.
* **S2-9 recovery code** — a 14sp caption “Vault recovery code (24 letters, 4 per group)” sits
  above the field; the field hint/format is kept as its content description.
* **S2-11 About** — `about_message` restored to the 1.3.0 body (no ads, Play-services
  disclosure, Developer, support email, privacy URL) with the single `\n` gap after the version;
  the nav rows stay in the scrollable body bounded by S1-1.
* **S1-5** — as above: disabled `tok_surface_3`/`tok_text_2`, enabled dark `tok_on_accent` on the
  night accent; the dark label matches “Create backup”.

Not in this lane: S1-2/S1-3/S2-12 (Library empty, OCR chip, OCR Save) belong to the Library/OCR
owners; S2-1/S2-2/S2-3 (Me/Settings row copy and icons) are not in the kit-colour/row files
handed to this lane; S2-6 needs the eighth Pro tool data and is left for the Pro owner.

## Shared-kit collateral check (SwSheet / SwPrimaryBar)

These two components are shared by the result, viewer, J1/J5 and backup screens. The change is
limited to the commit ink binding; no geometry, copy, state machine or listener changed.

| Render family | Expected collateral |
|---|---|
| `kit-renders/c1-primary-*` (default/disabled/working, 320/360, 1.0/2.0, light/dark/HI) | the fix target; enabled ink follows the fill mode |
| `kit-renders/c4-sheet-commands` | unchanged (no primary) |
| `kit-renders/c6-result-summary` / `c6-result-proof` | same layout, ink now always paired with the accent |
| `j5-renders/*-selection-bar` | same Save bar geometry; ink paired with the accent |
| `renders/w5b-result-*` | same result footer; ink paired with the accent |
| `w5d-renders/backup-*` | password sheet opens with a disabled Continue; choice sheet shows equal rows; More keeps `backup_explain` message |
| `renders/j1/*`, viewer renders | no SwSheet/SwPrimaryBar geometry change |

No global colour override was added; `tok_accent`/`tok_on_accent`/`tok_text_2` remain the only
pair used, and both are read from the host context at construction.
