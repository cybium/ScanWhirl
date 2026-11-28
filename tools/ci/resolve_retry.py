#!/usr/bin/env python3
"""Decide whether the dependency-resolution step may be retried.

The resolve step (`:app:ciResolveTestDeps`) runs before any test exists, so retrying it can never
mask a test outcome. But it must not retry a real error either: a compilation or configuration
failure is deterministic, and four attempts of a broken build only waste ten minutes.

Retry ONLY when this attempt's own output shows a *dependency-resolution* failure that is a network
problem:
  * a resolution line - `Could not resolve all files for configuration`, `Could not GET` or
    `Could not download` - with 429 / Too Many Requests / an HTTP 5xx / a timeout / a connection
    error on that line or within the next four lines (Gradle prints the status on a following line);
and NOT when the output shows a compile/script/configuration error (`e: file://`, `error:`,
`Unresolved reference:`, `Compilation failed`, `Could not compile`, `Script compilation error`,
`*compile*FAILED`, `A problem occurred evaluating|configuring`, `Could not create task`,
`Cannot add task`). A bare "429" in a source line or a message such as "(port 429 in use)" is not
resolution evidence.

Usage: python3 tools/ci/resolve_retry.py --log /tmp/resolve.log
Exit 0 = retry, 1 = do not retry. Prints the reason.
"""
import argparse
import os
import re
import sys

COMPILE = [
    re.compile(r"^e: file://", re.M),
    re.compile(r"^e: ", re.M),
    re.compile(r"^error:", re.M),
    re.compile(r"Unresolved reference:", re.I),
    re.compile(r"Compilation error", re.I),
    re.compile(r"Compilation failed", re.I),
    re.compile(r"Could not compile\b", re.I),
    re.compile(r"\bcompile\w*\s+FAILED\b", re.I),
    re.compile(r"Script compilation error", re.I),
    re.compile(r"A problem occurred (?:evaluating|configuring)", re.I),
    re.compile(r"Could not (?:create task|determine the dependencies)", re.I),
    re.compile(r"Cannot (?:add|create) task", re.I),
]
RESOLUTION = [
    re.compile(r"Could not resolve all files for configuration", re.I),
    re.compile(r"Could not GET\b", re.I),
    re.compile(r"Could not download\b", re.I),
]
NETWORK = re.compile(
    r"\b429\b|Too Many Requests|\b(?:status code|HTTP)\s*5\d\d\b|"
    r"timed out|Read timed out|connect timed out|Connection (?:reset|refused)|Unknown ?[Hh]ost",
    re.I,
)


def decide(output):
    """(retry: bool, reason: str)."""
    if not output.strip():
        return False, "no output from the resolution step"
    for pattern in COMPILE:
        hit = pattern.search(output)
        if hit:
            return False, "compile/script/configuration error, not a network problem: " + hit.group(0).strip()[:120]
    lines = output.splitlines()
    for i, line in enumerate(lines):
        if not any(p.search(line) for p in RESOLUTION):
            continue
        window = " ".join(lines[i:i + 5])
        hit = NETWORK.search(window)
        if hit:
            return True, "dependency resolution was throttled: " + line.strip()[:140]
    return False, "no dependency-resolution network failure in the output"


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--log", default="/tmp/resolve.log")
    args = ap.parse_args(argv)
    text = open(args.log, encoding="utf-8", errors="replace").read() if os.path.exists(args.log) else ""
    retry, reason = decide(text)
    print(("RETRY " if retry else "NO-RETRY ") + reason)
    return 0 if retry else 1


if __name__ == "__main__":
    sys.exit(main())
