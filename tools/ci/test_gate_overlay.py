#!/usr/bin/env python3
"""Prove that tools/gate.ps1's $overlay carries every CI file the gate workflow calls.

gate.ps1 snapshots a lane worktree and overlays the lead's copy of the gate files, so a lane cannot
weaken the verdict and a lane that predates a gate change still gates correctly. When the gate grew
sharded (shard.init.gradle, run_shard_tests.sh, prefetch_robolectric.sh, shard_verdict.py,
test_inventory.py, test_shard_verdict.py, shard-map.txt), the overlay had to grow with it: a missing
entry is either a fleet-wide gate outage (the file is absent from an old snapshot) or a lane-editable
verdict (the file exists but is the lane's own).

This test reads gate.ps1 and gate.yml as text (no PowerShell, no Gradle):
  1. collects every tools/... path gate.yml, run_shard_tests.sh and shard_verdict.py refer to,
     including transitive references (init script, map, imported modules);
  2. requires each of them to be in gate.ps1's $overlay list (or under tools/release, which is
     overlaid as a directory);
  3. simulates an old-lane snapshot (a tree with the pre-shard files only, i.e. no shard scripts),
     applies exactly the $overlay list, and checks that every referenced file now exists and that the
     control suites (`test_gate_verdict.py`, `test_shard_verdict.py`) run green from that tree.

Run: python3 tools/ci/test_gate_overlay.py
"""
import os
import re
import shutil
import subprocess
import sys
import tempfile

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))
GATE_PS1 = os.path.join(ROOT, "tools", "gate.ps1")
GATE_YML = os.path.join(ROOT, ".github", "workflows", "gate.yml")
RUNNER = os.path.join(HERE, "run_shard_tests.sh")
VERDICT = os.path.join(HERE, "shard_verdict.py")

TOOL_PATH = re.compile(r"tools/[A-Za-z0-9_][A-Za-z0-9_./-]*")
IMPORT = re.compile(r"^import\s+([A-Za-z_]\w*)(?:\s+as\s+\w+)?\s*(?:#.*)?$", re.M)


def overlay_list():
    text = open(GATE_PS1, encoding="utf-8").read()
    m = re.search(r"\$overlay\s*=\s*@\((.*?)\n\s*\)", text, re.S)
    if not m:
        raise SystemExit("FAIL: could not parse $overlay from tools/gate.ps1")
    return [p.replace("\\", "/") for p in re.findall(r'"([^"]+)"', m.group(1))]


def referenced_paths():
    """Every tools/... file the gate needs at run time (direct + transitive)."""
    req = set()
    for path in (GATE_YML, RUNNER):
        text = open(path, encoding="utf-8").read()
        # comments name the local driver (tools/gate.ps1) and the benchmark workflows; only real
        # command lines count
        code = "\n".join(l for l in text.splitlines() if not l.lstrip().startswith("#"))
        for hit in TOOL_PATH.findall(code):
            hit = hit.rstrip(".,;:)`\"'")
            if hit.endswith("/**") or "*" in hit:
                continue
            if hit == "tools/gate.ps1":
                continue  # the PC driver, not part of the snapshot
            req.add(hit)
    # shard_verdict imports modules next to it
    for mod in IMPORT.findall(open(VERDICT, encoding="utf-8").read()):
        candidate = "tools/ci/%s.py" % mod
        if os.path.isfile(os.path.join(ROOT, candidate)):
            req.add(candidate)
    # the init script the runner passes on the command line and the map it reads
    req.add("tools/ci/shard.init.gradle")
    req.add("tools/ci/shard-map.txt")
    # gate_verdict (release mode) is imported by shard_verdict but also run directly
    req.add("tools/ci/gate_verdict.py")
    return sorted(r for r in req if r.startswith("tools/"))


def main():
    overlay = overlay_list()
    refs = referenced_paths()
    problems = []

    # 1. every referenced file is overlaid (tools/release/** is overlaid as a directory)
    for rel in refs:
        if rel in overlay:
            continue
        if rel.startswith("tools/release/"):
            continue
        problems.append("not in $overlay: %s" % rel)
    for rel in overlay:
        if not os.path.isfile(os.path.join(ROOT, rel)):
            problems.append("overlay source missing in the lead's tree: %s" % rel)

    # 2. simulate an old-lane snapshot: only the pre-shard files exist, then apply the overlay
    tmp = tempfile.mkdtemp(prefix="gate-overlay-")
    try:
        old = ["tools/ci/gate_verdict.py", "tools/ci/test_gate_verdict.py"]
        for rel in old:
            dest = os.path.join(tmp, rel)
            os.makedirs(os.path.dirname(dest), exist_ok=True)
            shutil.copy2(os.path.join(ROOT, rel), dest)
        if os.path.isdir(os.path.join(ROOT, "tools", "release")):
            shutil.copytree(os.path.join(ROOT, "tools", "release"),
                            os.path.join(tmp, "tools", "release"))
        for rel in refs:
            if rel in overlay and not os.path.exists(os.path.join(tmp, rel)):
                pass  # expected: the old lane does not have the new files
        pre_missing = [r for r in refs if r in overlay and not os.path.exists(os.path.join(tmp, r))]
        if not pre_missing:
            problems.append("simulation is vacuous: the old snapshot already has every file")

        # the overlay step, exactly as gate.ps1 does it (hash-object into the lane's index)
        for rel in overlay:
            src = os.path.join(ROOT, rel)
            if not os.path.isfile(src):
                continue
            dest = os.path.join(tmp, rel)
            os.makedirs(os.path.dirname(dest), exist_ok=True)
            shutil.copy2(src, dest)

        still_missing = [r for r in refs if not os.path.isfile(os.path.join(tmp, r))]
        if still_missing:
            problems.append("old snapshot still missing after the overlay: %s" % still_missing)

        # and the overlaid verdict actually works from that tree
        for suite in ("tools.ci.test_gate_verdict", "tools.ci.test_shard_verdict"):
            proc = subprocess.run([sys.executable, "-W", "ignore", "-m", "unittest", suite],
                                  cwd=tmp, capture_output=True, text=True)
            if proc.returncode != 0:
                problems.append("%s fails from the overlaid snapshot:\n%s"
                                % (suite, (proc.stderr or proc.stdout)[-1500:]))

        print("overlay entries: %d" % len(overlay))
        print("referenced files: %d" % len(refs))
        print("old-snapshot gaps the overlay fixes: %d (%s)"
              % (len(pre_missing), ", ".join(os.path.basename(p) for p in pre_missing)))
    finally:
        shutil.rmtree(tmp, ignore_errors=True)

    if problems:
        for p in problems:
            print("FAIL", p)
        return 1
    print("PASS: gate.ps1 overlays every CI file the gate calls")
    return 0


if __name__ == "__main__":
    sys.exit(main())
