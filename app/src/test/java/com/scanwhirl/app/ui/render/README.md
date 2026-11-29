# Render harness (Robolectric, gate-time)

Every screen lane plugs its screens in here so the 15-minute gate finds layout defects the
41-minute atlas would only reach after a visual QA round. No emulator, no adb, no device.

`RenderMatrix` lays the REAL activity window out at an exact width, renders it to a PNG, and
runs the fail-closed `UiInvariants` on the rendered pixels. The gate uploads
`gate-result/renders/**`; the harness also writes `build/renders/`.

## Add a screen (about 10 lines)

```kotlin
@Test(timeout = 600_000)
fun `vault empty state is whole at every look`() {
    RenderMatrix.render(
        screen = "vault-empty",
        primary = listOf(R.id.vaultSetup),      // REQUIRED: the screen fails without it
        actions = listOf(R.id.vaultSetup),      // controls that must never be a fold sliver
        minFilledPrimaries = 1,                 // the screen promises one filled primary
        launch = { Robolectric.buildActivity(VaultActivity::class.java).setup() },
        prepare = { /* seed state for every variant */ }
    )
}
```

Text is **auto-discovered**: every visible TextView in the window is checked, so a label you
forgot to declare cannot hide a defect. `scrollToEnd = true` renders a second look after every
ScrollView on the screen is scrolled to its end.

## Matrix

`RenderMatrix.STANDARD` = 320 and 360 dp wide, font 1.0 and 2.0, light and dark, plus Hindi at
320 and 360 dp in both sizes. Pick a subset with
`variants = listOf(RenderMatrix.Variant(360, 800, 2f, false))`.

## What every variant is checked for

| Check | Harm it prevents |
|---|---|
| every line break follows a space, hyphen or separator; a word must fit | `Compres` / `s`, `Watermar` / `k` |
| text is not cut by an ancestor or the fold, or proves reachable by scrolling | a where-line half under the dock |
| the primary is fully visible, inside the window, clear of `swNavScan`/`swShellNav` | an action hidden or covered at the fold |
| `actions` are fully visible or fully outside the fold, at EVERY font | the 16 dp `More` sliver |
| every clickable has 48×48 dp of VISIBLE size | a clipped 16 dp tap target |
| exactly the declared number of filled primaries (real background fill vs the surface) | two competing primaries, or none |
| text ≥ 4.5:1, icons ≥ 3:1 measured from the rendered PIXELS (mode = background, covered ink = text) | false-green contrast over the real background |

Failures name the view and the variant, e.g.
`w5b-result-pdf/320dp-font200-light rsTitle('Compress') breaks inside a word at line 2`.

Skips (a busy photo behind text, a view outside the render) are written to `manifest.txt`
next to the PNGs — never dropped silently.

## Prove the harness cannot go vacuous

`UiInvariantsControlTest` builds one deliberately broken layout per invariant (mid-word break,
ancestor clip, fold sliver, two filled primaries, low contrast, no primary) and asserts each
one fails with the expected message, plus one clean layout that passes. Run it whenever you
change `UiInvariants`.
