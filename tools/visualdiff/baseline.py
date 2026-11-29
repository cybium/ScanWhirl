#!/usr/bin/env python3
"""Baseline store for ScanWhirl golden-image renders.

A baseline is a directory of approved renders plus a manifest of sha256s and
the approving review file, stored OUTSIDE the repo:

    <store>/<lane>/<sha>/
        renders/...            approved render tree (same layout as gate-result)
        manifest.json          sha256 of every file + review sha256
        APPROVED.md            copy of the approving review file

Commands
    promote   copy an approved candidate render tree into the store
    list      list stored baselines
    show      print one baseline manifest
    verify    re-hash a stored baseline
    fetch     gh run download <id> -n gate-result into a scratch directory

Only Python + the `gh` CLI.  Never invokes Gradle, adb or an emulator.

Usage examples:
    python -I baseline.py promote --from gate-result/w5d-renders \
        --lane w5d --sha 9b66f939 --review ../review.md \
        --store "C:/Users/Cybium/Desktop/ScanWhirl 2.0/native-plan-20261127/vqa-baselines"
    python -I baseline.py list --store <store>
    python -I baseline.py fetch --run 46178316058 --dest .\run-46178316058
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
from datetime import datetime, timezone
from pathlib import Path

IMAGE_SUFFIXES = {".png", ".jpg", ".jpeg", ".webp"}
NAME_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._-]*$")
DEFAULT_REPO = "cybium/ScanWhirl"


class BaselineError(RuntimeError):
    """Fatal, user-facing error (exit code 2)."""


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as fh:
        for chunk in iter(lambda: fh.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def _safe_name(value: str, label: str) -> str:
    if not NAME_RE.match(value) or value in (".", ".."):
        raise BaselineError(f"invalid {label} {value!r}: use letters, digits, '.', '_' and '-'")
    return value


def _resolve_store(value: str | None) -> Path:
    raw = value or os.environ.get("SCANWHIRL_VQA_BASELINES")
    if not raw:
        raise BaselineError(
            "--store is required (or set SCANWHIRL_VQA_BASELINES); "
            "the store must live outside the repo, e.g. "
            "native-plan-20261127/vqa-baselines"
        )
    return Path(raw).expanduser()


def _inside(path: Path, root: Path) -> bool:
    try:
        path.resolve().relative_to(root.resolve())
        return True
    except ValueError:
        return False


def _iter_files(root: Path) -> list[Path]:
    found = []
    for dirpath, dirnames, filenames in os.walk(root, followlinks=False):
        dirnames.sort()
        for name in dirnames:
            if Path(dirpath, name).is_symlink():
                raise BaselineError(f"symlink in candidate tree: {Path(dirpath, name)}")
        for name in sorted(filenames):
            p = Path(dirpath, name)
            if p.is_symlink():
                raise BaselineError(f"symlink in candidate tree: {p}")
            if p.is_file():
                found.append(p)
    return found


def _review_copy_name(review: Path) -> str:
    return "APPROVED.md"


def promote(
    source: Path,
    lane: str,
    sha: str,
    review: Path,
    store: Path,
    run_id: str | None = None,
    note: str | None = None,
    force: bool = False,
) -> Path:
    lane = _safe_name(lane, "lane")
    sha = _safe_name(sha, "sha")
    if not source.is_dir():
        raise BaselineError(f"candidate render dir does not exist: {source}")
    if not review.is_file():
        raise BaselineError(f"approving review file does not exist: {review}")
    store = store.expanduser()
    dest = store / lane / sha
    if not _inside(dest, store):
        raise BaselineError(f"refusing to write outside the store: {dest}")
    if dest.exists():
        if not force:
            raise BaselineError(f"baseline already exists: {dest} (use --force to replace it)")

    files = _iter_files(source)
    if not files:
        raise BaselineError(f"candidate render dir is empty: {source}")
    if not any(p.suffix.lower() in IMAGE_SUFFIXES for p in files):
        raise BaselineError(f"candidate render dir has no render images: {source}")

    if dest.exists():
        shutil.rmtree(dest)
    renders = dest / "renders"
    renders.mkdir(parents=True)

    entries = []
    for src in files:
        rel = src.relative_to(source)
        out = renders / rel
        out.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(src, out)
        entries.append(
            {
                "path": rel.as_posix(),
                "sha256": sha256_file(out),
                "bytes": out.stat().st_size,
            }
        )

    review_dest = dest / _review_copy_name(review)
    shutil.copy2(review, review_dest)
    manifest = {
        "schema": 1,
        "tool": "tools/visualdiff/baseline.py",
        "lane": lane,
        "sha": sha,
        "created_at": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "source_run": run_id,
        "note": note,
        "review": {
            "file": review_dest.name,
            "original_name": review.name,
            "sha256": sha256_file(review_dest),
        },
        "image_count": sum(1 for e in entries if Path(e["path"]).suffix.lower() in IMAGE_SUFFIXES),
        "file_count": len(entries),
        "files": entries,
    }
    (dest / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    return dest


def load_manifest(baseline_dir: Path) -> dict:
    manifest = baseline_dir / "manifest.json"
    if not manifest.is_file():
        raise BaselineError(f"not a baseline (no manifest.json): {baseline_dir}")
    try:
        data = json.loads(manifest.read_text(encoding="utf-8"))
    except json.JSONDecodeError as exc:
        raise BaselineError(f"bad manifest {manifest}: {exc}") from exc
    if not isinstance(data, dict) or data.get("schema") != 1:
        raise BaselineError(f"unsupported manifest schema in {manifest}")
    return data


def iter_baselines(store: Path, lane: str | None = None) -> list[Path]:
    store = store.expanduser()
    if not store.is_dir():
        raise BaselineError(f"baseline store does not exist: {store}")
    out = []
    for manifest in sorted(store.glob("*/*/manifest.json")):
        if lane and manifest.parent.parent.name != lane:
            continue
        out.append(manifest.parent)
    return out


def list_baselines(store: Path, lane: str | None = None, as_json: bool = False) -> int:
    rows = []
    for baseline in iter_baselines(store, lane):
        try:
            m = load_manifest(baseline)
        except BaselineError as exc:
            rows.append({"dir": str(baseline), "error": str(exc)})
            continue
        rows.append(
            {
                "lane": m.get("lane"),
                "sha": m.get("sha"),
                "created_at": m.get("created_at"),
                "source_run": m.get("source_run"),
                "images": m.get("image_count"),
                "review": (m.get("review") or {}).get("original_name"),
                "dir": str(baseline),
            }
        )
    if as_json:
        print(json.dumps(rows, indent=2))
    else:
        if not rows:
            print(f"no baselines in {store}")
        for row in rows:
            if "error" in row:
                print(f"BROKEN {row['dir']}: {row['error']}")
            else:
                print(
                    f"{row['lane']:12} {row['sha']:16} {row['created_at']}  "
                    f"run={row['source_run'] or '-':12} images={row['images']}  {row['dir']}"
                )
    return 0


def verify_baseline(baseline: Path, as_json: bool = False) -> int:
    m = load_manifest(baseline)
    problems = []
    for entry in m.get("files", []):
        target = baseline / "renders" / entry["path"]
        if not target.is_file():
            problems.append(f"missing: {entry['path']}")
            continue
        actual = sha256_file(target)
        if actual != entry["sha256"]:
            problems.append(f"sha256 mismatch: {entry['path']} (manifest {entry['sha256'][:12]}, file {actual[:12]})")
    review = m.get("review") or {}
    if review.get("file"):
        review_path = baseline / review["file"]
        if not review_path.is_file():
            problems.append(f"missing review file: {review['file']}")
        elif sha256_file(review_path) != review.get("sha256"):
            problems.append(f"review sha256 mismatch: {review['file']}")
    if as_json:
        print(json.dumps({"baseline": str(baseline), "ok": not problems, "problems": problems}, indent=2))
    else:
        status = "OK" if not problems else "BROKEN"
        print(f"{status} {baseline} ({len(m.get('files', []))} files)")
        for problem in problems:
            print(f"  - {problem}")
    return 0 if not problems else 1


def fetch_run(run_id: str, dest: Path, name: str = "gate-result", repo: str = DEFAULT_REPO, force: bool = False) -> int:
    gh = shutil.which("gh")
    if not gh:
        raise BaselineError("gh CLI not found on PATH")
    if dest.exists() and any(dest.iterdir()) and not force:
        raise BaselineError(f"destination is not empty: {dest} (use --force)")
    dest.mkdir(parents=True, exist_ok=True)
    cmd = [gh, "run", "download", str(run_id), "-n", name, "-D", str(dest)]
    if repo:
        cmd += ["-R", repo]
    print("running:", " ".join(cmd))
    proc = subprocess.run(cmd)
    if proc.returncode != 0:
        raise BaselineError(f"gh run download failed with exit code {proc.returncode}")
    renders = []
    for path in dest.rglob("*"):
        if path.is_dir() and any(p.suffix.lower() in IMAGE_SUFFIXES for p in path.iterdir() if p.is_file()):
            renders.append(path)
    print(f"downloaded {name} from run {run_id} to {dest}")
    for path in renders:
        count = sum(1 for p in path.rglob("*") if p.is_file() and p.suffix.lower() in IMAGE_SUFFIXES)
        print(f"  render dir: {path} ({count} images)")
    print("next: python -I tools/visualdiff/vdiff.py <baseline>/renders <render dir> --out <report>")
    return 0


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(prog="baseline.py", description="ScanWhirl VQA baseline store.")
    sub = parser.add_subparsers(dest="command", required=True)

    def add_store(p):
        p.add_argument(
            "--store",
            help="baseline store root outside the repo (default: $SCANWHIRL_VQA_BASELINES)",
        )

    promote_p = sub.add_parser("promote", help="promote an approved candidate set to the store")
    promote_p.add_argument("--from", dest="source", type=Path, required=True, help="approved render dir")
    promote_p.add_argument("--lane", required=True, help="lane name, e.g. w5d")
    promote_p.add_argument("--sha", required=True, help="commit sha (short or full)")
    promote_p.add_argument("--review", type=Path, required=True, help="approving review file")
    promote_p.add_argument("--run-id", help="gate run id the renders came from")
    promote_p.add_argument("--note", help="free-form note stored in the manifest")
    promote_p.add_argument("--force", action="store_true", help="replace an existing baseline")
    add_store(promote_p)

    list_p = sub.add_parser("list", help="list stored baselines")
    list_p.add_argument("--lane", help="filter by lane")
    list_p.add_argument("--json", action="store_true")
    add_store(list_p)

    show_p = sub.add_parser("show", help="print a baseline manifest")
    show_p.add_argument("baseline", type=Path)
    show_p.add_argument("--json", action="store_true")

    verify_p = sub.add_parser("verify", help="re-hash a stored baseline")
    verify_p.add_argument("baseline", type=Path)
    verify_p.add_argument("--json", action="store_true")

    fetch_p = sub.add_parser("fetch", help="gh run download <id> -n gate-result")
    fetch_p.add_argument("--run", required=True, help="gate run id")
    fetch_p.add_argument("--dest", type=Path, required=True, help="scratch dir for the artifact")
    fetch_p.add_argument("--name", default="gate-result", help="artifact name (default gate-result)")
    fetch_p.add_argument("--repo", default=DEFAULT_REPO)
    fetch_p.add_argument("--force", action="store_true")
    return parser


def main(argv: list[str] | None = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    try:
        if args.command == "promote":
            dest = promote(
                args.source,
                args.lane,
                args.sha,
                args.review,
                _resolve_store(args.store),
                run_id=args.run_id,
                note=args.note,
                force=args.force,
            )
            print(f"promoted baseline: {dest}")
            return 0
        if args.command == "list":
            return list_baselines(_resolve_store(args.store), lane=args.lane, as_json=args.json)
        if args.command == "show":
            m = load_manifest(args.baseline)
            print(json.dumps(m, indent=2) if args.json else
                  f"{m['lane']}/{m['sha']} {m['created_at']} images={m['image_count']} "
                  f"run={m.get('source_run')} review={m['review']['original_name']}")
            return 0
        if args.command == "verify":
            return verify_baseline(args.baseline, as_json=args.json)
        if args.command == "fetch":
            return fetch_run(args.run, args.dest, name=args.name, repo=args.repo, force=args.force)
    except BaselineError as exc:
        print(f"baseline: error: {exc}", file=sys.stderr)
        return 2
    except OSError as exc:
        print(f"baseline: error: {exc}", file=sys.stderr)
        return 2
    return 2


if __name__ == "__main__":
    sys.exit(main())
