# SHAREGATE report

Base `39828eff`. Gate run `46239463003` on `02d417d8`.

## Built

- `store/ExportAuthorization.kt`: one `authorize(doc, revision, route, pages?)`.
  Returns `Allowed(Proof)` with path/size/SHA-256/AESV3 proof, or a typed refusal:
  `LOCKED`, `VAULTED`, `PENDING`, `NEEDS_REPAIR`, `UNKNOWN_PASSWORD`,
  `UNREADABLE`, `STALE_REVISION`, `UNVERIFIABLE`, `NO_CONTENT`.
- Whole protected PDFs are allowed only when the outgoing bytes carry a complete
  V5/R6 AESV3 envelope: effective trailer, `/Encrypt` xref object, standard
  dictionary, `/U` `/O` 48 bytes, `/UE` `/OE` 32 bytes, `/Perms` 16 bytes.
- Unknown state, unowned/symlink paths, Vault/decrypted/preview scratch and a
  document binder pointing at a cache copy are refusals.

## Routing

- Central: `ShareUtils` single/multi/selected/file, `ZipExporter`,
  `AutoExport`, `DownloadSaver.savePdfFile(doc)`, `ScanRepository`
  PDF/images/Office/long-image/batch-export, `PdfAFlow`, `BatchActivity`,
  `LinkIndexActivity`, `ExportResultActivity`, `ToolResultActivity`.
- Live lanes: `ToolResultActivity` (W5b), `DocumentViewerActivity` and
  `OcrEditorActivity` (J5), `PdfViewerActivity` (W7b-3), `LockFlow`/`ProtectionDialogs`
  (W7b-7), `ShellActivity` (W5b). `SHAREGATE.md` lists every hook and owner.
- Print: N/A at this base (no `PrintManager`/`PrintDocumentAdapter`); `Route.PRINT`
  is covered by the gate matrix so a future adapter must call it.
- Public receipt Open (`PdfOpener`, `SavedSnackbar.openExported`) remains the audited
  already-public path, not a fresh canonical export.

## Tests

- `ExportAuthorizationMatrixTest`: every route x every unsafe state refuses; ordinary
  control allows every route; protected whole-PDF proof and locked text/page refusals.
- `ProtectedPdfExportTest`: chooser URI bytes equal the stored encrypted PDF, not the
  plaintext JPEG, and pass `PdfEncryptionProof`.
- `StaleRevisionExportTest`: stale snapshot starts no chooser; fresh control does.
- `ExportRoutesFailClosedTest`: single/multi/selected share, generic file, ZIP, Office,
  images, AutoExport, text/clipboard/print classification; source check for live hooks.
- `ShareUtilsTest` fallback test re-reads the document after deleting the PDF (real
  revision change). No assertion removed or weakened.
- `B4UtilsFixTest` resets the process-wide Main dispatcher and idles one main turn;
  the multi-share production path starts its copy on a background scope and posts the
  chooser to the real main looper. No assertion removed or weakened.

## Known gaps

- `PrintManager` does not exist in this merge; route is gated but unexercised by a real
  print adapter.
- `PdfOpener` opens an already-public saved receipt; it has no document authority to
  re-check by design (audit PASS scoped public receipt).
- UI tap hooks are state-only (`quickRefusal`) to avoid main-thread hashing; the full
  byte proof runs on IO at the handoff.

## Evidence

`GATE PASS tests=3940 failures=0 skipped=0 lint=[0 errors, 866 warnings]`

`lane_ready.ps1` output will be pasted verbatim below after the run.
