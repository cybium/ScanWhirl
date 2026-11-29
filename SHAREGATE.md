# SHAREGATE: one fail-closed export authorization

Base: `39828eff`. Gate: `store/ExportAuthorization.kt`.

`authorize(doc, revision, route, pages?)` returns `Allowed(Proof)` with the exact
path/size/SHA-256 and encryption proof of the outgoing bytes, or a typed `Refused`.
Unknown state is `UNVERIFIABLE`; stale snapshots are `STALE_REVISION`.

## Refusal rules

| State | Result |
|---|---|
| Vaulted (`vault.flag`, `vault2/<id>`, pending purge, `vault_open`) | `VAULTED` |
| Pending protect/unprotect/change/draft/import | `PENDING` |
| `locked.meta` beside a plain PDF | `NEEDS_REPAIR` |
| Legacy pre-1.2.0 RC4 lock (`/V 2 /R 3`, inline `/Encrypt`, 32-byte O/U) | allowed as whole PDF after a complete legacy dictionary proof; its current revision is still checked |
| Encrypted PDF with no lock record | `UNKNOWN_PASSWORD` |
| Missing/corrupt PDF or members | `UNREADABLE` |
| Digital without a matching `pdf_sha256`; non-owned/symlink path; unknown state | `UNVERIFIABLE` |
| Snapshot revision differs from the current document | `STALE_REVISION` |
| Whole protected PDF | allowed only when the outgoing bytes pass the AESV3 envelope proof |
| Selected pages / OCR text / clipboard / Office from a protected doc | `LOCKED` |

`PdfEncryptionProof` checks the effective trailer, `/Encrypt` reference, xref
offsets and the full `/Filter /Standard /V 5 /R 6 /Length 256 /CF /AESV3`
dictionary with 48-byte `/U` `/O`, 32-byte `/UE` `/OE` and 16-byte `/Perms`.
A tail containing the word `/Encrypt` is not proof.

## Route hooks (owner review list)

Central/unowned files:

| Route | File / line purpose | Owner |
|---|---|---|
| Share single/multi/selected/file | `util/ShareUtils.kt` `share`, `shareDocuments`, `shareFile`, `shareImages`; copies are hash-checked against the proof | unowned (ShareUtils) |
| ZIP export | `util/ZipExporter.kt` `export`, `exportFile(s)`, `exportItems` | lead |
| AutoExport | `store/AutoExport.kt` `afterSave` | W5b |
| Documents save | `util/DownloadSaver.kt` `savePdfFile(..., doc)` | W5b |
| PDF/images/Office/long image | `store/ScanRepository.kt` `pdfToImages`, `exportLongImage`, `exportWord`, `exportPowerPoint`, `exportExcel`, `runBatch(ExportPdf)` | lead |
| PDF/A | `tools/PdfAFlow.kt` `PdfAExport.export` | lead |
| Batch run and share-all | `ui/tools/BatchActivity.kt` `start`, `shareAll` | lead |
| Link index Share | `ui/tools/linkindex/LinkIndexActivity.kt` `lxShare` | lead |
| Share sheet | `ui/DocumentActionsSheet.kt` Share row | W5b |
| Result screen | `ui/ExportResultActivity.kt` `exportAllowed` for Open/Share/Save | W5b |

Live-lane one-line hooks (smallest possible; each calls the gate before the existing flow):

| File | Hook | Owner |
|---|---|---|
| `ui/shell/ShellActivity.kt` | `shareDocuments` guard `MULTI_SHARE`; row Share goes through `ShareUtils.share` | W5b |
| `ui/shell/LibraryScreen.kt` | no direct export: row callbacks end in ShellActivity/ShareUtils | W5b |
| `ui/tools/ToolResultActivity.kt` | `authorizeRoute(OPEN_WITH/SHARE/SAVE_COPY)` before Open, Share, Also save and Save-as | W5b |
| `ui/DocumentViewerActivity.kt` | `shareSelectedPages` guard `SELECTED_PAGES`; `savePdfCopy` guard `SAVE_COPY`; Share button risk remains at the central `ShareUtils` handoff so a vanished row still says "document gone" | J5 |
| `ui/OcrEditorActivity.kt` | `ocrExportAllowed` before Copy current/all (`CLIPBOARD`), Share current/all and `.txt` saves (`OCR_TEXT`) | J5 |
| `ui/PdfViewerActivity.kt` | `shareCurrent` guard for the document and for a standalone file | W7b-3 |
| `tools/LockFlow.kt` | both protected-copy Share calls guard `SHARE` | W7b-7 |
| `ui/ProtectionDialogs.kt` | `guardExport` lets a vanished/unreadable document reach its caller's own message or page fallback; the gate refuses the bytes | W7b-7 |

## Out of scope: non-document raw outgoing sites

This gate authorizes **documents and their derived share/export output**. The following raw
sites are explicitly out of scope and remain owned by their lanes:

| Site | Why out of scope |
|---|---|
| `ui/backup/BackupActivity.kt` full-backup archive share | Encrypted library archive, not a document revision; W7b-7 destination/SAF policy owns it |
| `ui/vault/VaultActivity.kt` Vault backup and recovery-code export | Vault control/credential payload, not Library document authority; W7b-7 owns it |
| `ui/qr/QrActivity.kt` QR text share | A text encoding the user entered, not a document member; W5b owns it |
| `ui/tools/BusinessCardActivity.kt` vCard | Contact result, gated as a scratch file through `shareFile`; not a Library revision |

## Print and public receipts

- **Print: N/A at this base.** There is no `PrintManager`/`PrintDocumentAdapter`
  in `app/src/main`; `Route.PRINT` is in the matrix and uses the same whole-PDF
  encrypted proof, so a future print adapter must call `authorize` first.
- **Already-public receipt Open** (`PdfOpener`, `SavedSnackbar.openExported`) is the
  scoped public-output path from the audit: it opens a URI the user already saved,
  not a fresh canonical export. It remains unchanged.
- The PDF reader's in-app preview (`unlockedPreviewPdf`) is never handed to another
  app; `authorizeFile` refuses its `preview_*` path if a caller tries.

## Evidence

- `ExportAuthorizationMatrixTest`: every route x every unsafe state is refused; the
  ordinary-document control allows every route; locked whole-PDF routes carry the
  AESV3 proof and locked page/text routes refuse.
- `ProtectedPdfExportTest`: the URI bytes read back from the chooser equal the stored
  encrypted PDF, are not the plaintext page JPEG, and pass `PdfEncryptionProof`.
- `StaleRevisionExportTest`: a changed document starts no chooser, fresh control does.
- `ExportRoutesFailClosedTest`: Share single/multi/selected, generic file, ZIP, Office,
  images, AutoExport and text/clipboard/print classification leave nothing; a source
  check pins the live-lane hooks.
- `ShareUtilsTest` multi-page fallback now re-reads the document after deleting the
  PDF, because the deletion is a real revision change. No assertion was weakened.
- `B4UtilsFixTest` now resets the process-wide Main dispatcher and idles one main
  turn after the multi-share call; the production multi-share path also starts its
  copy on a background scope and posts the chooser to the real main looper. No
  assertion was removed or weakened.

## Gate evidence

- Merged integration `d4e0350e`; SafePublish remains in `PdfAFlow`/`ZipExporter`,
  with `authorize` inside their writers and in `exportItems`.
- Run: `46247887666` (workflow `gate`) on merged code (HEAD `ff41b95e`).
- `GATE PASS tests=4029 failures=0 skipped=0 lint=[0 errors, 925 warnings]`.
- `lane_evidence.ps1` output is appended to `SHAREGATE-REPORT.md`.
