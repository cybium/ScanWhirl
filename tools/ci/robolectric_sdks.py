#!/usr/bin/env python3
"""Keep the Robolectric prefetch list in sync with the SDKs the test sources actually use.

Robolectric downloads `org.robolectric:android-all-instrumented:<version>` at TEST RUNTIME through
its own resolver, not through Gradle, so a Maven 429 for a jar the prefetch did not cover fails
tests (deflake4: API 24 + 26, 8 tests). This module is the single source of truth:

  * `--used`     every SDK level named by an `@Config(sdk = ...)` under app/src/test
  * `--pinned`   the artifact versions from tools/ci/robolectric-sdks.txt, one per line
  * `--check`    exit 1 if a used API is not pinned (used by the prefetch script and the gate)
  * `--json`     {used: [...], pinned: {...}, missing: [...]}

Parsing: `@Config(` is followed to its matching close paren (Configurations can carry qualifiers),
then `sdk = [24, 26]` / `sdk = 24` is read. A symbolic SDK value is reported as unparsed rather than
silently ignored.

Usage: python3 tools/ci/robolectric_sdks.py --check
"""
import argparse
import glob
import json
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
PINNED_FILE = os.path.join(ROOT, "tools", "ci", "robolectric-sdks.txt")
TEST_SOURCE_GLOB = os.path.join(ROOT, "app", "src", "test", "**", "*.kt")
CONFIG = re.compile(r"@Config\s*\(")
SDK_LIST = re.compile(r"sdk\s*=\s*\[\s*([0-9][0-9,\s]*)\]")
SDK_ONE = re.compile(r"sdk\s*=\s*([0-9]+)")
# sdk = Build.VERSION_CODES.X / sdk = [LOLLIPOP] -> cannot be resolved statically here
SDK_SYMBOLIC = re.compile(r"sdk\s*=\s*\[?\s*([A-Za-z][\w.]*)")


def read_pinned(path=None):
    path = path or PINNED_FILE
    pinned = {}
    with open(path, encoding="utf-8-sig") as fh:
        for raw in fh:
            line = raw.strip()
            if not line or line.startswith("#"):
                continue
            parts = line.split("\t")
            if len(parts) != 2 or not parts[0].strip().isdigit():
                raise ValueError("bad line in %s: %r (want 'api<TAB>version')" % (path, raw))
            pinned[int(parts[0])] = parts[1].strip()
    if not pinned:
        raise ValueError("%s has no entries" % path)
    return pinned


def scan_used(paths=None):
    """(levels: sorted list, symbolic: list of (file, text)) from the @Config annotations."""
    levels = set()
    symbolic = []
    for path in sorted(paths or glob.glob(TEST_SOURCE_GLOB, recursive=True)):
        text = open(path, encoding="utf-8-sig", errors="replace").read()
        for match in CONFIG.finditer(text):
            depth = 0
            index = match.end() - 1
            while index < len(text):
                if text[index] == "(":
                    depth += 1
                elif text[index] == ")":
                    depth -= 1
                    if depth == 0:
                        break
                index += 1
            annotation = text[match.start():index + 1]
            found = False
            for hit in SDK_LIST.finditer(annotation):
                for value in hit.group(1).split(","):
                    if value.strip().isdigit():
                        levels.add(int(value.strip()))
                        found = True
            for hit in SDK_ONE.finditer(annotation):
                levels.add(int(hit.group(1)))
                found = True
            if not found:
                symbolic_hit = SDK_SYMBOLIC.search(annotation)
                if symbolic_hit:
                    symbolic.append((path, annotation.replace("\n", " ")[:160]))
    return sorted(levels), symbolic


def check(pinned=None, used=None):
    pinned = read_pinned() if pinned is None else pinned
    used = scan_used()[0] if used is None else used
    missing = [level for level in used if level not in pinned]
    return missing


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--used", action="store_true", help="print every @Config sdk level")
    ap.add_argument("--pinned", action="store_true", help="print the pinned artifact versions")
    ap.add_argument("--check", action="store_true", help="fail if a used SDK is not pinned")
    ap.add_argument("--json", action="store_true")
    args = ap.parse_args(argv)

    pinned = read_pinned()
    used, symbolic = scan_used()
    missing = [level for level in used if level not in pinned]
    if args.json:
        print(json.dumps({"used": used, "pinned": pinned, "missing": missing,
                          "symbolic": symbolic}, indent=2))
        return 0
    if args.used:
        for level in used:
            print(level)
        return 0
    if args.pinned:
        for level in sorted(pinned):
            print(pinned[level])
        return 0
    if args.check:
        for path, annotation in symbolic:
            print("ERROR symbolic @Config sdk (cannot be pinned): %s: %s"
                  % (os.path.relpath(path, ROOT), annotation))
        for level in missing:
            print("ERROR app/src/test uses @Config(sdk = %d) but tools/ci/robolectric-sdks.txt has "
                  "no jar for it" % level)
        if missing or symbolic:
            return 1
        print("robolectric sdk pinning ok: %s" % ", ".join(str(x) for x in used))
        return 0
    print("used: %s" % used)
    print("pinned: %s" % sorted(pinned))
    print("missing: %s" % missing)
    return 0 if not missing else 1


if __name__ == "__main__":
    sys.exit(main())
