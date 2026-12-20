# Optical folio: native filing workflow, private proof

This is an Android implementation on top of the double-opt-in 5a07927 proof. It is not a browser render or a user-facing Library feature. At this stage the only two inputs are sealed fictional raster PDFs that the app creates in its private cache. The regular camera, external document pickers, Library, secure routes, output handoff, application navigation, regular debug and release manifests, and the official CI gates are unchanged.

## The scene and the outcome

Instead of an illustrated stepper or a list of equally weighted controls, the real paper leads. One row indexes the output positions, the actual page owns the stage, and the source and packet/PDF ordinal have physically separate labels. The selected source stays on stage when it moves. Replacing it switches that one slot to the replacement immediately and never shows old paper under a new source label. The selection sheet can be cancelled without changing the plan.

Before a PDF exists the Android renderer opens the selected sealed source. After build, the same stage opens the corresponding page of the exact checked generated PDF, not a source thumbnail reused as proof. The checked receipt is displayed after current-generation output actually renders; there are no upload, official compliance, or legibility checks. Sizes are actual bytes against the limit entered by the user. Position movement (130 ms) and first checked paper reveal (140 ms) are optional. They never move hit targets or delay actions. API 24/25, platform-disabled animations and low-RAM phones take the static path. All paths share identical state and text.

Design review used [Unslop by Damir Sokolovsky](https://github.com/heydamir/unslop/blob/main/skills/unslop/SKILL.md), CC BY 4.0, as a read-only design reference and did not install or run it. [Android animator policy](https://developer.android.com/reference/android/animation/ValueAnimator#areAnimatorsEnabled()) is version guarded. Modern portrait is primary; 320 dp is a compatibility check. No physical phone or refresh rate is inferred from the emulator fixtures.

## Exact private capture criteria

An opted-in Android build needs its exact SHA, APK SHA, API, locale, window density/size and source/receipt identifiers recorded alongside genuinely captured PNG/XML. Independently check the APK's merged manifest matrix as in the private proof. Start with synthetic A2, B1 and A1, with A2 active. Move A2 later: B1, A2, A1, the label becomes position 2 while the paper still visibly reads A2. Replace position 2 with B2: B1, B2, A1, the active and neighboring paper tokens confirm the precise change. Enter a large cap, then an impossible one; inspect the actual rendered output at position 2 and verify measured limit comparison. Close and confirm the owned workspace is removed. Source and output drawings use the same visible fixture token; compare PDF and source pixels independently and check the sources byte-for-byte.

Required hands-on cases after the build: English/Hindi (including native numeric input), light/dark, gesture/keyboard/TalkBack, 320 dp/API24 and modern portrait, animator scale zero and normal, rapid switch/cancel, muted low-memory path and impossible cap. A static source check or the opt-in Robolectric test is not equivalent to those device outcomes. Do not show simulated visuals as evidence. No native, device accessibility, or performance result has been claimed.

## Expansion boundary

The next real input must be launched by a dedicated camera-only activity result path with positive session ownership and bounded, validated, atomic staging. Existing RASTER, imported, Vault, signed and historical documents are not accepted by inference. Restore a durable recipe only when every private source version and the actual paper identity still match. Add explicit handoff separately through guarded existing export infrastructure; do not display a Saved or Sent verdict before the exact user-directed output has actually been written and verified. Never change existing camera or protected operations merely to admit more sources.
