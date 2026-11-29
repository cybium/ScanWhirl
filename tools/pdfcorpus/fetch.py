#!/usr/bin/env python3
"""Fetch and verify the pinned public PDF corpus.

Run with ``python -I tools/pdfcorpus/fetch.py``.

The manifest is the only source of truth: every row is an https URL pinned to an
upstream commit, a SHA-256, a byte size, a licence and the class the engine run
expects. This script downloads into a cache directory, re-hashes every byte and
fails closed on the first mismatch. It never executes, unpacks or interprets a
downloaded file, and it refuses any host that is not on the allowlist.

Exit codes: 0 verified, 1 any verification/download failure, 2 a malformed
manifest or bad invocation.
"""

from __future__ import annotations

import argparse
import concurrent.futures
import hashlib
import os
import re
import sys
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request

HOSTS = {"raw.githubusercontent.com"}
MAX_FILE_BYTES = 64 * 1024 * 1024
MAX_TOTAL_BYTES = 300 * 1024 * 1024
EXPECTED = {
    "open",
    "encrypted-needs-password",
} | {"typed-refusal-" + k for k in (
    "malformed", "unsupported", "limit", "io", "verification", "cancelled")}
COLUMNS = ["url", "sha256", "size", "licence", "source", "expected", "notes"]
PASSWORD_RE = re.compile(r"(?:^|; )password=(.*)$")
SHA_RE = re.compile(r"^[0-9a-f]{64}$")


def die(msg: str, code: int = 2) -> "NoReturn":  # type: ignore[name-defined]
    print("pdfcorpus: " + msg, file=sys.stderr)
    raise SystemExit(code)


def read_manifest(path: str) -> list[dict]:
    with open(path, "r", encoding="utf-8", newline="") as f:
        lines = f.read().splitlines()
    if not lines or lines[0].split("\t") != COLUMNS:
        die("manifest header must be: " + "\\t".join(COLUMNS))
    rows = []
    seen = set()
    total = 0
    for n, line in enumerate(lines[1:], start=2):
        if not line.strip():
            continue
        parts = line.split("\t")
        if len(parts) != len(COLUMNS):
            die("manifest line %d has %d columns, want %d" % (n, len(parts), len(COLUMNS)))
        url, sha, size, licence, source, expected, notes = parts
        parsed = urllib.parse.urlparse(url)
        if parsed.scheme != "https" or parsed.netloc not in HOSTS:
            die("line %d: host not allowlisted: %s" % (n, url))
        if not SHA_RE.match(sha):
            die("line %d: sha256 is not 64 lowercase hex chars" % n)
        if not size.isdigit() or int(size) <= 0 or int(size) > MAX_FILE_BYTES:
            die("line %d: size out of bounds: %s" % (n, size))
        if expected not in EXPECTED:
            die("line %d: unknown expected class: %s" % (n, expected))
        if not licence.strip():
            die("line %d: missing licence" % n)
        if url in seen:
            die("line %d: duplicate url %s" % (n, url))
        seen.add(url)
        total += int(size)
        if total > MAX_TOTAL_BYTES:
            die("manifest exceeds the %d MiB total budget" % (MAX_TOTAL_BYTES // 1048576))
        m = PASSWORD_RE.search(notes)
        rows.append({
            "url": url, "sha256": sha, "size": int(size), "licence": licence,
            "source": source, "expected": expected, "notes": notes,
            "password": (m.group(1) if m else ""),
        })
    if not rows:
        die("manifest has no rows")
    return rows


def local_name(index: int, url: str) -> str:
    name = urllib.parse.unquote(url.rsplit("/", 1)[-1])
    name = re.sub(r"[^A-Za-z0-9._-]", "_", name)
    return "%04d_%s" % (index + 1, name)


def digest(path: str) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def verify(path: str, row: dict) -> bool:
    try:
        if os.path.getsize(path) != row["size"]:
            return False
        return digest(path) == row["sha256"]
    except OSError:
        return False


def download(row: dict, dest: str) -> None:
    last = None
    for attempt in range(4):
        try:
            req = urllib.request.Request(row["url"], headers={
                "User-Agent": "scanwhirl-pdfcorpus/1 (+https://github.com/cybium/ScanWhirl)",
                "Accept": "application/pdf, */*",
            })
            with urllib.request.urlopen(req, timeout=90) as r:
                if r.status != 200:
                    raise OSError("HTTP %s" % r.status)
                declared = r.headers.get("Content-Length")
                if declared is not None and int(declared) != row["size"]:
                    raise OSError("Content-Length %s != manifest %d" % (declared, row["size"]))
                # Read one byte past the expected size: a bigger body is a mismatch.
                data = r.read(row["size"] + 1)
            if len(data) != row["size"]:
                raise OSError("downloaded %d bytes, manifest says %d" % (len(data), row["size"]))
            os.makedirs(os.path.dirname(dest), exist_ok=True)
            fd, tmp = tempfile.mkstemp(dir=os.path.dirname(dest), suffix=".part")
            try:
                with os.fdopen(fd, "wb") as f:
                    f.write(data)
                os.replace(tmp, dest)
            finally:
                if os.path.exists(tmp):
                    os.unlink(tmp)
            return
        except Exception as exc:  # network / size failure, retried
            last = exc
            time.sleep(1 + attempt * 2)
    raise OSError("download failed: %s: %s" % (row["url"], last))


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--manifest", required=True)
    ap.add_argument("--cache", required=True)
    ap.add_argument("--jobs", type=int, default=8)
    ap.add_argument("--check-only", action="store_true",
                    help="verify an existing cache without downloading")
    args = ap.parse_args()

    rows = read_manifest(args.manifest)
    files_dir = os.path.join(args.cache, "files")
    os.makedirs(files_dir, exist_ok=True)

    work = []
    for i, row in enumerate(rows):
        rel = "files/" + local_name(i, row["url"])
        path = os.path.join(args.cache, rel)
        row["relpath"] = rel
        if verify(path, row):
            continue
        if args.check_only:
            die("cache miss or hash mismatch: %s" % rel, 1)
        work.append((row, path))

    failures = []

    def one(item):
        row, path = item
        try:
            download(row, path)
        except Exception as exc:
            failures.append("%s (%s)" % (row["url"], exc))
            return
        if not verify(path, row):
            failures.append("%s: sha256/size mismatch after download" % row["url"])

    if work:
        print("pdfcorpus: downloading %d of %d files into %s"
              % (len(work), len(rows), args.cache))
        with concurrent.futures.ThreadPoolExecutor(max_workers=max(1, args.jobs)) as pool:
            list(pool.map(one, work))
    if failures:
        for failure in failures[:20]:
            print("pdfcorpus: FAIL " + failure, file=sys.stderr)
        die("%d file(s) failed verification; cache is not usable" % len(failures), 1)

    # Final whole-cache pass: no row is trusted because it was downloaded earlier.
    bad = [row["relpath"] for row in rows if not verify(os.path.join(args.cache, row["relpath"]), row)]
    if bad:
        die("post-download verification failed for %d file(s), first: %s" % (len(bad), bad[0]), 1)

    index = os.path.join(args.cache, "corpus-index.tsv")
    tmp = index + ".part"
    with open(tmp, "w", encoding="utf-8", newline="\n") as f:
        f.write("index\trelpath\texpected\tpassword\tsize\tsha256\tsource\tlicence\turl\n")
        for i, row in enumerate(rows):
            f.write("\t".join([
                str(i), row["relpath"], row["expected"], row["password"],
                str(row["size"]), row["sha256"], row["source"], row["licence"], row["url"],
            ]) + "\n")
    os.replace(tmp, index)

    total = sum(row["size"] for row in rows)
    print("pdfcorpus: OK %d files, %d bytes (%.1f MiB), all sha256 verified"
          % (len(rows), total, total / 1048576))
    print("pdfcorpus: index " + index)
    return 0


if __name__ == "__main__":
    sys.exit(main())
