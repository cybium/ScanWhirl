# Render harness (Robolectric, gate-time)

Every screen lane plugs its screens in here so the 15-minute gate finds layout defects the
41-minute atlas would only reach after a visual QA round. No emulator, no adb, no device.

`RenderMatrix` lays the REAL activity window out at an exact width and renders it to a PNG;
`UiInvariants` fails the gate with the view id and variant when the screen breaks a founder
rule. The gate uploads `gate-result/renders/**`; the harness also writes the same files to
`build/renders/`.

## Add a screen (about 10 lines)

```kotlin
@Test(timeout = 240_000)
fun `vault empty state is whole at 320 and 360 dp`() {
    RenderMatrix.render(
        screen = "vault-empty",
        primary = listOf(R.id.vaultSetup),
        texts = listOf(R.id.vaultTitle),
        noSlivers = listOf(R.id.vaultSetup),
        launch = { Robolectric.buildActivity(VaultActivity::class.java).setup() },
        prepare = { /* open a sheet / seed state for every variant */ }
    )
}
```

`launch` may also take its activity from a view factory: build the real activity, then
`setContentView(yourFactory(context))` inside it.

## Matrix

`RenderMatrix.STANDARD` = 320 dp and 360 dp wide, font 1.0 and 2.0, light and dark, plus
Hindi at 360 dp / 1.0. Pick a subset with `variants = listOf(RenderMatrix.Variant(360, 800,
2f, false))`; set `scrollToEnd = true` for a "reachable, not covered" capture.

## What every variant is checked for

| Check | Harm it prevents |
|---|---|
| `primary` fully visible, inside the window, not under `swNavScan`/`swShellNav` | an action hidden or covered at the fold, or under the Scan disc |
| `texts` have no ellipsis, no clipped line, no dropped end | clipped titles and primary labels (incl. font 2.0 and Hindi) |
| every clickable ≥ 48×48 dp (TouchDelegate included) | a sub-48 dp tap target |
| at most one filled accent button | two competing primaries |
| text ≥ 4.5:1, icons ≥ 3:1, alpha composited over the walked-up background | false-green contrast |
| `noSlivers` are fully visible or fully below the fold | the 16 dp `More` sliver |

Failures name the view id and variant, e.g.
`w5b-result-pdf/360dp-font200-light toolResultMore('More') is a 22px sliver at the fold`.

Skips (a photo behind text, a view mid-animation) are written to `manifest.txt` next to the
PNGs, never dropped silently.
