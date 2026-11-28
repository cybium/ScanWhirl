#!/usr/bin/env python3
"""Decide whether the dependency-resolution step may be retried.

The resolve step (`:app:ciResolveTestDeps`) runs before any test exists, so retrying it can never
mask a test outcome. But it must not retry a real error either: a compilation or configuration
failure is deterministic, and three retries of a broken build only waste ten minutes.

Retry ONLY when this attempt's own output looks like a network / resolution problem:
  * `Could not resolve` / `Could not GET` / `Could not download`
  * HTTP 429 or "Too Many Requests"
  * an HTTP 5xx status
  * a timeout, connection reset/refused, or unknown host
and NOT when it shows a compile/script error (`e: file://`, `Unresolved reference`,
`Compilation error`, `Could not compile`, `Script compilation error`).

Usage: python3 tools/ci/resolve_retry.py --log /tmp/resolve.log
Exit 0 = retry, 1 = do not retry. Prints the reason.
"""
import argparse
import os
import re
import sys

NETWORK = [
    re.compile(r"Could not (?:resolve|GET|download)\b", re.I),
    re.compile(r"\b429\b|Too Many Requests", re.I),
    re.compile(r"\b(?:status code|HTTP)\s*5\d\d\b", re.I),
    re.compile(r"\btimed out\b|\bRead timed out\b|\bconnect timed out\b", re.I),
    re.compile(r"Connection (?:reset|refused)\b|UnknownHost|Unknown host", re.I),
]
COMPILE = [
    re.compile(r"^e: file://", re.M),
    re.compile(r"Unresolved reference:", re.I),
    re.compile(r"Compilation error", re.I),
    re.compile(r"Could not compile\b", re.I),
    re.compile(r"Script compilation error", re.I),
    re.compile(r"^e: ", re.M),
]


def decide(output):
    """(retry: bool, reason: str)."""
    if not output.strip():
        return False, "no output from the resolution step"
    for pattern in COMPILE:
        hit = pattern.search(output)
        if hit:
            return False, "compile/script error, not a network problem: " + hit.group(0).strip()[:120]
    for pattern in NETWORK:
        hit = pattern.search(output)
        if hit:
            return True, "network/resolution problem: " + hit.group(0).strip()[:120]
    return False, "not a network/resolution problem"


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
