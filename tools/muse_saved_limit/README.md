# Saved limit: one settings-only routine experiment

This is a small useful preset and a future routine primitive, not ScanWhirl's assistant.
It is based on exact full-matrix QA e0b78369c1738f5f892c1608246e4084a67401c0.
Do not merge it into the Adjust/Merge or OCR proof lines. No voice, natural language, automatic
operation, output or fresh-offline OCR claim comes from this branch.

When you already opened Compress for an ordinary Library scan, select the target-size mode.
Enter a custom cap and opt in via Saved limit. On a different chosen scan, the same control
can fill the saved exact byte cap. It neither starts compression nor makes claims about fit.
The usual Compress button, output, originals, eligibility and save behavior remain separate.
The only durable content is one validated byte count in an app-private atomic no-backup file.
The feature does not store the file, output, history, names, prompt, labels or receipt. Forget
removes the setting explicitly. Opening/closing the settings sheet does not create an output.

## What this provides for a future assistant

An eventual phrase such as "use my saved limit on this PDF" can map to a typed proposal
UseSavedCompressLimit, not directly to a button or file operation. The app must resolve this
PDF from an explicit current selection, bind its ordinary file identity and revision, disclose
the exact cap, and pass it to the same fill-only boundary only after review. There is no
natural-language integration here. Don't promote a new Routines entry or brand this assistant
capability if users prefer the existing quick choices, if custom recurring caps are rare,
if selection + review is not faster on repeated real tasks, or if a native mounted test shows
clipped or misleading controls, stale handoff, a mistaken write, or difficulty forgetting.

## Verification

The host JVM checks only a narrow, deliberately data-free binary record. They don't test
Android persistence, controls or compression. Before promotion run the existing relevant
Compress protection/setup and Hindi/compact suites, then one native same-APK fixture witness:
select ordinary A, enter 175123 B, save that cap, close, choose B, use the saved cap, confirm
B and exact input populated, close without submitting, and prove no output and unchanged
source fingerprints. Then cold relaunch, forget, reopen and verify it is gone. Include target
mode switching, altered/stale or protected source refusal, actual 48dp controls and a real
IME dismiss/return. Keep first use and repeat time separate on the user's target device.
