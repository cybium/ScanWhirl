#!/usr/bin/env python3
"""Prove that tools/gate.ps1's $overlay carries every CI file the gate workflow calls.

gate.ps1 snapshots a lane worktree and overlays the lead's copy of the gate files, so a lane cannot
weaken the verdict and a lane that predates a gate change still gates correctly. When the gate grew
sharded (shard.init.gradle, run_shard_tests.sh, prefetch_robolectric.sh, shard_verdict.py,
test_inventory.py, test_shard_verdict.py, shard-map.txt, resolve_retry.py), the overlay had to grow
with it: a missing entry is either a fleet-wide gate outage (the file is absent from an old snapshot)
or a lane-editable verdict (the file exists but is the lane's own).

gate.ps1 overlays **itself**, so the gate.ps1 present in a snapshot is the lead's copy whose list
produced that snapshot. This test therefore validates that copy, and simulates the real old-lane case:
the lane's whole tree (including its old gate.ps1) + the lead's overlay.

  1. parses $overlay from tools/gate.ps1 (this tree; in the verdict job that is the overlaid copy);
  2. requires tools/gate.ps1 itself to be overlaid (otherwise the snapshot would keep the lane's list);
  3. collects every tools/... path gate.yml, run_shard_tests.sh and shard_verdict.py refer to,
     including transitive imports, and requires each to be in the list (or under tools/release);
  4. builds an old-lane tree from a pre-shard gate.ps1 (fixture, or --old-gate-file for a real one),
     applies exactly the $overlay list, then checks that the snapshot's gate.ps1 is the lead's, that
     every referenced file exists, and that both control suites run green from that tree.

Run: python3 tools/ci/test_gate_overlay.py [--old-gate-file PATH]
"""
import argparse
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

# A pre-shard gate.ps1 (round 1): the old single-line list. Used to model an old lane for real.
OLD_GATE_FIXTURE = """\
param([string]$Lane = "", [string]$Tests = "", [switch]$Lint)
$overlay = @(".github/workflows/gate.yml", "tools/ci/gate_verdict.py", "tools/ci/test_gate_verdict.py")
foreach ($rel in $overlay) { $null = $rel }
"""


def read_text(path):
    """Read a text file whatever Windows wrote it with (BOM/UTF-16 from PowerShell redirection)."""
    raw = open(path, "rb").read()
    if raw[:2] in (b"\xff\xfe", b"\xfe\xff"):
        return raw.decode("utf-16")
    return raw.decode("utf-8-sig", errors="replace")


def overlay_list(path=GATE_PS1):
    text = read_text(path)
    m = re.search(r"\$overlay\s*=\s*@\((.*?)\)", text, re.S)
    if not m:
        raise SystemExit("FAIL: could not parse $overlay from %s" % path)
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
                continue  # the PC driver, not part of the snapshot's run time
            req.add(hit)
    # shard_verdict imports modules next to it; run_shard_tests.sh calls resolve_retry.py
    for mod in IMPORT.findall(open(VERDICT, encoding="utf-8").read()):
        candidate = "tools/ci/%s.py" % mod
        if os.path.isfile(os.path.join(ROOT, candidate)):
            req.add(candidate)
    req.add("tools/ci/shard.init.gradle")
    req.add("tools/ci/shard-map.txt")
    req.add("tools/ci/gate_verdict.py")
    req.add("tools/ci/resolve_retry.py")
    # called by tools/ci/prefetch_robolectric.sh (the pinned table it reads is data, not a script)
    req.add("tools/ci/robolectric_sdks.py")
    req.add("tools/ci/robolectric-sdks.txt")
    return sorted(r for r in req if r.startswith("tools/"))


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--old-gate-file", metavar="PATH",
                    help="a real pre-overlay gate.ps1 to use as the old lane's copy")
    args = ap.parse_args(argv)

    overlay = overlay_list()
    refs = referenced_paths()
    problems = []

    # 1. the snapshot must carry the lead's gate.ps1, i.e. the list that produced it
    if "tools/gate.ps1" not in overlay:
        problems.append("tools/gate.ps1 is not in $overlay: the snapshot would keep the lane's own "
                        "overlay list and this test would validate the wrong copy")
    # 2. every referenced file is overlaid (tools/release/** is overlaid as a directory)
    for rel in refs:
        if rel in overlay or rel.startswith("tools/release/"):
            continue
        problems.append("not in $overlay: %s" % rel)
    for rel in overlay:
        if not os.path.isfile(os.path.join(ROOT, rel)):
            problems.append("overlay source missing in the lead's tree: %s" % rel)

    # 3. simulate a real old lane: its whole tree, including its old gate.ps1, then the overlay
    tmp = tempfile.mkdtemp(prefix="gate-overlay-")
    try:
        old_gate = OLD_GATE_FIXTURE
        if args.old_gate_file:
            old_gate = read_text(args.old_gate_file)
        old_files = {
            "tools/gate.ps1": old_gate,
            "tools/ci/gate_verdict.py": open(os.path.join(ROOT, "tools/ci/gate_verdict.py"),
                                             encoding="utf-8").read(),
            "tools/ci/test_gate_verdict.py": open(os.path.join(ROOT, "tools/ci/test_gate_verdict.py"),
                                                  encoding="utf-8").read(),
        }
        for rel, text in old_files.items():
            dest = os.path.join(tmp, rel)
            os.makedirs(os.path.dirname(dest), exist_ok=True)
            with open(dest, "w", encoding="utf-8") as fh:
                fh.write(text)
        if os.path.isdir(os.path.join(ROOT, "tools", "release")):
            shutil.copytree(os.path.join(ROOT, "tools", "release"), os.path.join(tmp, "tools", "release"))

        # the old lane's own list (parsed from its old gate.ps1) cannot cover the new gate
        try:
            old_list = overlay_list(os.path.join(tmp, "tools", "gate.ps1"))
        except SystemExit:
            old_list = []
        old_covered = [r for r in refs if r in old_list]
        old_missing = [r for r in refs if not os.path.isfile(os.path.join(tmp, r))]
        if not old_missing:
            problems.append("simulation is vacuous: the old snapshot already has every referenced file")

        # the overlay step, exactly as gate.ps1 does it (hash-object into the lane's index)
        for rel in overlay:
            src = os.path.join(ROOT, rel)
            if not os.path.isfile(src):
                continue
            dest = os.path.join(tmp, rel)
            os.makedirs(os.path.dirname(dest), exist_ok=True)
            shutil.copy2(src, dest)

        # after the overlay the snapshot must carry the lead's gate.ps1 and everything it calls
        if not os.path.isfile(os.path.join(tmp, "tools/gate.ps1")):
            problems.append("snapshot has no tools/gate.ps1 after the overlay")
        elif "tools/gate.ps1" in overlay:
            if open(os.path.join(tmp, "tools/gate.ps1"), "rb").read() != open(GATE_PS1, "rb").read():
                problems.append("snapshot's gate.ps1 is not the lead's copy after the overlay")
            else:
                snapshot_list = overlay_list(os.path.join(tmp, "tools/gate.ps1"))
                if set(snapshot_list) != set(overlay):
                    problems.append("snapshot's gate.ps1 has a different $overlay than the lead's")
        still_missing = [r for r in refs if not os.path.isfile(os.path.join(tmp, r))]
        if still_missing:
            problems.append("old lane still missing after the overlay: %s" % still_missing)

        for suite in ("tools.ci.test_gate_verdict", "tools.ci.test_shard_verdict",
                      "tools.ci.test_resolve_retry"):
            proc = subprocess.run([sys.executable, "-W", "ignore", "-m", "unittest", suite],
                                  cwd=tmp, capture_output=True, text=True)
            if proc.returncode != 0:
                problems.append("%s fails from the overlaid snapshot:\n%s"
                                % (suite, (proc.stderr or proc.stdout)[-1500:]))

        # negative case for the unsupported path: a snapshot built by the lane's OLD gate.ps1 (no
        # self-overlay) is incomplete, i.e. it goes RED, never green
        if not old_missing:
            problems.append("negative case missing: the old-runner snapshot should lack shard tools")
        print("old-runner snapshot would be RED: %d shard tool(s) missing" % len(old_missing))

        print("overlay entries: %d" % len(overlay))
        print("referenced files: %d" % len(refs))
        print("old lane's own list covers: %d of %d referenced files" % (len(old_covered), len(refs)))
        print("old lane missing before the overlay: %d" % len(old_missing))
    finally:
        shutil.rmtree(tmp, ignore_errors=True)

    if problems:
        for p in problems:
            print("FAIL", p)
        return 1
    print("PASS: gate.ps1 overlays itself and every CI file the gate calls")
    return 0


if __name__ == "__main__":
    sys.exit(main())
