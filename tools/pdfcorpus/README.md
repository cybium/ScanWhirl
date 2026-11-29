# Public PDF corpus harness

Hostile-input regression harness for ScanWhirl's digital-PDF engine. It is **not part
of the gate**: it has its own workflow, its own opt-in Gradle flag and its own
artifacts. Nothing in `tools/ci`, `gate.ps1` or `.github/workflows/gate.yml` is used
or modified.

The corpus is never committed. `manifest.tsv` pins every file by exact upstream URL
(commit SHA), SHA-256, byte size, licence and source; `fetch.py` downloads it into a
cache, verifies every byte and fails closed on any mismatch.

## Corpora and licences

Selected from the PDF Association index, <https://github.com/pdf-association/pdf-corpora>.
Every entry is publicly downloadable without registration and licensed for
redistribution/testing.

| Source (pinned commit) | Files | Licence | Upstream licence URL |
|---|---|---|---|
| `mozilla/pdf.js` @ `eb8b817f` — `test/pdfs` regression corpus | 96 | Apache-2.0 | https://github.com/mozilla/pdf.js/blob/master/LICENSE |
| `qpdf/qpdf` @ `534fa9a3` — `qpdf/qtest/qpdf` low-level test files | 80 | Apache-2.0 | https://github.com/qpdf/qpdf/blob/main/LICENSE.txt |
| `apache/pdfbox` @ `0dd22660` — PDFBox/ImageIO test resources | 37 | Apache-2.0 | https://github.com/apache/pdfbox/blob/trunk/LICENSE.txt |
| `veraPDF/veraPDF-corpus` @ `bb75f4f0` — TWG suite + Isartor files | 101 | CC-BY-4.0 | https://github.com/veraPDF/veraPDF-corpus (README) |
| `openpreserve/format-corpus` @ `366f068c` — Cabinet of Horrors, handbuilt well-formedness suite, govdocs1 error set | 72 | CC0-1.0 | https://github.com/openpreserve/format-corpus (README) |

386 files, 40.5 MiB total download.

Deliberately **not** used: the SafeDocs CC-MAIN/UNSAFE-DOCS corpora (millions of
files, multi-terabyte tarballs, no stable per-file URL or per-file licence, and
known-malicious payloads), and the Tika issue-tracker tarballs (no per-file pin or
licence statement). The harness only accepts `raw.githubusercontent.com`, exact
byte sizes and exact SHA-256 values.

## Manifest format

`manifest.tsv`, tab-separated, one row per file:

```
url  sha256  size  licence  source  expected  notes
```

* `expected` is the class the engine should produce:
  * `open` — parser opens it (text presence is recorded separately);
  * `typed-refusal-malformed` — the source declares the file corrupt/broken
    (qpdf `bad*`/`broken-*`, the handbuilt no-catalog/no-xref fixtures, govdocs1
    error cases);
  * `typed-refusal-unsupported` — public-key/certificate encryption that no
    password can open;
  * `encrypted-needs-password` — a published password is required. The password is
    in `notes` (`password=...`); the runner first proves the empty password is
    refused, then opens with the published one.
* Expectation rule, stated up front so the run cannot be fitted to its results:
  1. a published password ⇒ `encrypted-needs-password`;
  2. the upstream name/catalogue declares the file broken or unreadable ⇒
     `typed-refusal-malformed` / `typed-refusal-unsupported`;
  3. otherwise `open`, even when the file violates PDF/A or PDF well-formedness
     rules that a lenient parser may repair.
* A mismatch is reported, not failed: only an untyped crash, OOM, timeout, heap
  overshoot or plaintext leak fails the run.

## Running

```bash
python -I tools/pdfcorpus/fetch.py \
  --manifest tools/pdfcorpus/manifest.tsv --cache ~/.cache/scanwhirl-pdfcorpus

./gradlew :app:testDebugUnitTest -PpdfCorpus="$HOME/.cache/scanwhirl-pdfcorpus"

python -I tools/pdfcorpus/summarize.py \
  --manifest tools/pdfcorpus/manifest.tsv \
  --results app/build/pdfcorpus/corpus-result.tsv \
  --out app/build/pdfcorpus/summary.txt
```

`-PpdfCorpus` is the only switch. Without it the generated cases do not exist, the
package is excluded from the gate and the harness is dormant. With it,
`app/build.gradle.kts` generates one JUnit class per manifest row and the test task
runs with `forkEvery = 1`, `maxParallelForks = 1` and `maxHeapSize = 900m`, so each
file gets a fresh JVM and a hard process cap.

The runner has two engines behind the same classifier: the merged W7a
`PdfBoxEngine` (default) and, on a branch that contains W7b-1,
`-PpdfCorpusEngine=adapter` (`RemoteDigitalPdfEngine` over the adapter's own
`InProcessTransport`, i.e. the `:pdfengine` transport faked in-JVM the way its tests do).
The adapter driver is loaded by class name, so the tooling branch keeps compiling against
W7a alone.

## Results

`app/build/pdfcorpus/corpus-result.tsv`:

```
index source file expected result pages text wall_ms peak_heap_mb verdict detail
```

Classes: `open`, `invalid-password`, `typed-refusal-{malformed,unsupported,limit,io,
verification,cancelled}`, `crash`, `timeout`, `oom`.

`summary.txt` lists counts per class, the 20 slowest files, every crash/OOM/timeout,
every plaintext leak and every expected-class mismatch. The job fails on:

* an untyped crash (`crash`), `oom`, `timeout`, or wall time > 30 s;
* `peak_heap_mb` > 256;
* an encrypted fixture that opens without its password (`plaintext-leak`);
* a manifest row with no result (the JVM died before writing it).

## Notes

* Heap is measured as peak-minus-baseline of the Java heap (`Runtime` total-free,
  sampled every 5 ms) with a 256 MiB per-file budget; the fork's 900 MiB cap is the
  Robolectric floor (Robolectric itself needs ~300 MiB), not the file budget.
* A timed-out case records the row, calls `engine.cancel()` and abandons the daemon
  worker; the fork exits, so a non-cooperative parser cannot hang the corpus.
* `corpus-index.tsv` in the cache is written by `fetch.py` and consumed by the test;
  it is never committed or edited by hand.
