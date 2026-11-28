#!/usr/bin/env python3
"""Fail-closed verdict for a SHARDED gate run (tools/ci/shard.init.gradle).

The gate's authority is tools/ci/gate_verdict.py (tightened in the same change: floor 3800, and a
filtered run can only ever print TARGETED, never GATE). This script only makes sure that the shards
together are the unsharded suite, and then hands the MERGED XML to gate_verdict.py with the same env
semantics (TESTS_OUTCOME, LINT_OUTCOME, LINT_REQUIRED, MIN_FULL_TESTS).

A PASS needs ALL of:
  1. every shard 0..N-1 has its own result set (dir with shard-classes.txt, shard-status.txt, XML);
  2. every shard's test step outcome is success (a crashed fork, a timeout, a cancelled job and a
     missing artifact all fail here - none of them can produce a pass);
  3. every shard reported the SAME candidate universe (sha256 of the sorted class list);
  4. every shard reported the SAME assignment, that assignment is an exact partition of the
     universe, every shard owns at least one class, and it equals the map + hash rule recomputed
     here (a shard that silently ignored tools/ci/shard-map.txt fails);
  5. every shard produced at least one test, no test class ran in two shards, every class that ran
     was assigned to that shard, and every timed class in the map that still exists ran exactly once
     (a class silently dropped by the shard filter fails);
  6. the merged set passes gate_verdict.py (test count floor, failures, skipped, lint, ...).

A TARGETED run (a filter in .ci/test-filter.txt, i.e. gate.ps1 -Tests / ci/<lane>-t) keeps 1-2, 4
and 6 but expects a subset: shards with no matching class may be empty, and the inventory and
map-completeness checks do not apply. Its verdict line is "TARGETED PASS|FAIL", never "GATE".

Usage (CI):
  SHARD_TOTAL=4 SHARD_RESULTS_DIR=shards python3 tools/ci/shard_verdict.py
Self-test:
  python3 -m unittest tools/ci/test_shard_verdict.py
"""
import glob
import hashlib
import os
import re
import shutil
import subprocess
import sys
import filecmp
import xml.etree.ElementTree as ET

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import gate_verdict as gv  # noqa: E402  (the gate; floor 3800, filtered => TARGETED)
import test_inventory as inv_mod  # noqa: E402  (independent inventory of @Test classes)

MERGED_DIR = "app/build/test-results/testDebugUnitTest"
# RenderMatrix / W5d render tests write gate-result/<name>-renders/** at the workspace root of their
# shard job; the verdict merges those trees into one gate-result/ for the artifact.
EVIDENCE_DIR = "gate-result"
# Mirrors the floor in gate_verdict.py (which defaults to the same value). shard_verdict refuses to
# run with anything lower: a typo or a missing MIN_FULL_TESTS must fail closed, never open.
GATE_FLOOR = 3800


def java_string_hash(text):
    """java.lang.String.hashCode(); the fallback rule in tools/ci/shard.init.gradle."""
    h = 0
    for ch in text:
        h = (31 * h + ord(ch)) & 0xFFFFFFFF
    if h >= 0x80000000:
        h -= 0x100000000
    return h


def shard_of(fqcn, mapped, total):
    if fqcn in mapped:
        return mapped[fqcn]
    return (java_string_hash(fqcn) & 0x7FFFFFFF) % total


def read_map(path):
    """fqcn -> shard from tools/ci/shard-map.txt (comments and blank lines ignored)."""
    mapped = {}
    if not os.path.isfile(path):
        raise ValueError("map file missing: %s" % path)
    with open(path, encoding="utf-8") as fh:
        for raw in fh:
            line = raw.rstrip("\r\n")
            if not line.strip() or line.lstrip().startswith("#"):
                continue
            parts = line.split("\t")
            if len(parts) != 2:
                raise ValueError("bad map line %r in %s" % (line, path))
            fqcn, shard = parts[0].strip(), parts[1].strip()
            if not fqcn or not shard.lstrip("-").isdigit():
                raise ValueError("bad map line %r in %s" % (line, path))
            if fqcn in mapped:
                raise ValueError("duplicate %s in %s" % (fqcn, path))
            mapped[fqcn] = int(shard)
    if not mapped:
        raise ValueError("map file has no assignments: %s" % path)
    return mapped


def read_classes_file(path):
    """fqcn -> shard from a shard's shard-classes.txt."""
    mapping = {}
    with open(path, encoding="utf-8") as fh:
        for raw in fh:
            line = raw.rstrip("\r\n")
            if not line.strip() or line.lstrip().startswith("#"):
                continue
            parts = line.split("\t")
            if len(parts) != 2:
                raise ValueError("bad line %r in %s" % (line, path))
            fqcn, shard = parts[0].strip(), parts[1].strip()
            if not fqcn or not shard.isdigit():
                raise ValueError("bad line %r in %s" % (line, path))
            if fqcn in mapping:
                raise ValueError("duplicate class %s in %s" % (fqcn, path))
            mapping[fqcn] = int(shard)
    if not mapping:
        raise ValueError("no classes in %s" % path)
    return mapping


def universe_hash(mapping):
    blob = "\n".join(sorted(mapping))
    return hashlib.sha256(blob.encode("utf-8")).hexdigest()


def find_xmls(shard_dir):
    """JUnit XMLs of one shard, wherever the job unpacked them."""
    patterns = [
        os.path.join(shard_dir, MERGED_DIR, "*.xml"),
        os.path.join(shard_dir, "*.xml"),
        os.path.join(shard_dir, "**", "TEST-*.xml"),
    ]
    found = []
    for pat in patterns:
        found += glob.glob(pat, recursive=True)
    return sorted({os.path.normpath(p) for p in found})


def read_suites(xml_paths):
    """[(suite, tests, failures+errors, skipped, seconds)] and the list of unreadable files."""
    suites, bad = [], []
    for path in xml_paths:
        try:
            root = ET.parse(path).getroot()
        except (ET.ParseError, OSError):
            bad.append(os.path.basename(path))
            continue
        name = (root.get("name") or "").split("$")[0]
        fail = int(root.get("failures", 0) or 0) + int(root.get("errors", 0) or 0)
        suites.append((name, int(root.get("tests", 0) or 0), fail,
                       int(root.get("skipped", 0) or 0), float(root.get("time", 0) or 0)))
    return suites, bad


def _status_of(shard_dir):
    path = os.path.join(shard_dir, "shard-status.txt")
    if not os.path.isfile(path):
        return None
    with open(path, encoding="utf-8", errors="replace") as fh:
        text = fh.read().strip()
    return text.splitlines()[0].strip() if text else ""


def shard_dir_for(results_dir, index):
    """Accept '0' (Semaphore artifact layout) and 'shard-0' (GitHub artifact folder)."""
    for name in (str(index), "shard-%d" % index, "shard_%d" % index):
        candidate = os.path.join(results_dir, name)
        if os.path.isdir(candidate):
            return candidate
    return os.path.join(results_dir, str(index))


def preflight(total, results_dir, map_path, expected_tests=None, expected_classes=None,
              inventory_dir=None, allowed_skips=(), targeted=False):
    """Checks 1-5. Returns (ok, reasons, diagnostics, shard_dirs, sizes)."""
    reasons = []
    diag = []
    sizes = []
    shard_dirs = []
    if total < 2:
        return False, ["SHARD_TOTAL=%r (a sharded verdict needs >= 2)" % total], diag, [], sizes

    try:
        mapped = read_map(map_path)
    except (ValueError, OSError) as exc:
        return False, ["shard map: %s" % exc], diag, [], sizes

    mappings, statuses, per_shard = {}, {}, {}
    for i in range(total):
        shard_dir = shard_dir_for(results_dir, i)
        shard_dirs.append(shard_dir)
        if not os.path.isdir(shard_dir):
            reasons.append("shard %d: no result set at %s (missing job, crashed runner or failed artifact upload)"
                           % (i, shard_dir))
            continue
        status = _status_of(shard_dir)
        statuses[i] = status
        if status is None:
            reasons.append("shard %d: shard-status.txt missing (test step outcome unknown)" % i)
        elif status != "success":
            reasons.append("shard %d: test step outcome=%s (not success)" % (i, status))
        classes_file = os.path.join(shard_dir, "shard-classes.txt")
        if not os.path.isfile(classes_file):
            reasons.append("shard %d: shard-classes.txt missing (init script did not run - full suite again?)" % i)
        else:
            try:
                mappings[i] = read_classes_file(classes_file)
            except (ValueError, OSError) as exc:
                reasons.append("shard %d: universe file unreadable: %s" % (i, exc))
        xmls = find_xmls(shard_dir)
        if not xmls and not targeted:
            reasons.append("shard %d: no JUnit XML results" % i)
        suites, bad = read_suites(xmls)
        if bad:
            reasons.append("shard %d: unreadable XML: %s" % (i, ",".join(bad[:5])))
        per_shard[i] = {"xmls": xmls, "suites": suites,
                        "tests": sum(s[1] for s in suites),
                        "failures": sum(s[2] for s in suites),
                        "skipped": sum(s[3] for s in suites),
                        "seconds": sum(s[4] for s in suites)}
        if per_shard[i]["tests"] <= 0 and not targeted:
            reasons.append("shard %d: empty shard (0 tests)" % i)

    if reasons:
        return False, reasons, diag, shard_dirs, sizes
    if targeted and sum(v["tests"] for v in per_shard.values()) <= 0:
        return False, ["targeted run: no test matched the filter in any shard"], diag, shard_dirs, sizes

    # 3. identical universes
    hashes = {}
    for i, mapping in mappings.items():
        hashes[i] = universe_hash(mapping)
    if len(set(hashes.values())) != 1:
        detail = ", ".join("%d:%s" % (i, hashes[i][:12]) for i in sorted(hashes))
        return False, ["shard universes differ (%s) - shards did not see the same candidate classes" % detail], diag, shard_dirs, sizes
    universe = mappings[0]
    uhash = hashes[0]

    # 4. one assignment, exact partition, and it must be what the map+hash rule says
    expected = {fqcn: shard_of(fqcn, mapped, total) for fqcn in universe}
    for i, mapping in mappings.items():
        if mapping != expected:
            diff = [c for c in expected if mapping.get(c) != expected[c]]
            reasons.append("shard %d: assignment differs from map+hash rule for %d class(es), e.g. %s"
                           % (i, len(diff), diff[:3]))
    counts = [sum(1 for s in expected.values() if s == k) for k in range(total)]
    if 0 in counts:
        reasons.append("assignment is not a partition: shard(s) %s own no class (counts=%s)"
                       % ([k for k, c in enumerate(counts) if c == 0], counts))
    if sum(counts) != len(universe):
        reasons.append("assignment is not a partition: %d classes but counts sum to %d"
                       % (len(universe), sum(counts)))

    # 5. results: exactly one shard per test class, only that shard's classes, nothing lost
    seen = {}
    skipped_classes = {}
    for i in sorted(per_shard):
        for name, tests, _fail, skips, _sec in per_shard[i]["suites"]:
            if name in seen:
                reasons.append("class %s ran in shards %d and %d (partition broken)" % (name, seen[name][0], i))
                continue
            seen[name] = (i, tests)
            if skips:
                skipped_classes[name] = skips
            if name not in expected:
                reasons.append("class %s ran in shard %d but is not in the candidate universe" % (name, i))
            elif expected[name] != i:
                reasons.append("class %s ran in shard %d but is assigned to shard %d" % (name, i, expected[name]))
    timed_in_universe = [c for c in mapped if c in universe]
    lost = sorted(c for c in timed_in_universe if c not in seen)
    if lost and not targeted:
        reasons.append("%d timed class(es) from the map exist but produced no result, e.g. %s"
                       % (len(lost), lost[:5]))
    if expected_tests is not None and sum(v["tests"] for v in per_shard.values()) != expected_tests:
        reasons.append("merged test count %d != expected %d"
                       % (sum(v["tests"] for v in per_shard.values()), expected_tests))
    if expected_classes is not None and len(seen) != expected_classes:
        reasons.append("merged class count %d != expected %d" % (len(seen), expected_classes))

    # 6. skips: a skipped test is a hole unless the baseline skips exactly that class too.
    disallowed = sorted(c for c in skipped_classes if c not in set(allowed_skips))
    if disallowed:
        reasons.append("%d class(es) skipped tests (%s); a sharded run may only skip what the baseline "
                       "skips" % (len(disallowed), disallowed[:5]))

    # 7. independent inventory from app/src/test: every @Test class must run, exactly once.
    #    A targeted run intentionally runs a subset, so the inventory does not apply there.
    inv = {}
    if inventory_dir is not None and not targeted:
        inv, _where = inv_mod.inventory(inventory_dir)
        if not inv:
            reasons.append("inventory: no @Test classes found under %s/app/src/test (cannot prove coverage)"
                           % inventory_dir)
        else:
            missing = sorted(set(inv) - set(seen))
            if missing:
                reasons.append("%d inventoried @Test class(es) produced no result, e.g. %s"
                               % (len(missing), missing[:5]))
            unknown = sorted(set(seen) - set(inv))
            if unknown:
                reasons.append("%d class(es) ran that are not in the source inventory (unreviewed coverage "
                               "change), e.g. %s" % (len(unknown), unknown[:5]))
            short = []
            for fqcn, methods in inv.items():
                if fqcn in seen and seen[fqcn][1] < len(methods):
                    short.append((fqcn, len(methods), seen[fqcn][1]))
            if short:
                reasons.append("%d class(es) ran fewer test cases than they declare @Test methods, e.g. %s"
                               % (len(short), ["%s declares %d ran %d" % s for s in short[:3]]))
        diag.append("SHARD inventory=%d classes %d @Test methods (source scan)"
                    % (len(inv), sum(len(v) for v in inv.values())))

    total_tests = sum(v["tests"] for v in per_shard.values())
    for i in sorted(per_shard):
        diag.append("SHARD %d status=%s classes=%d tests=%d skipped=%d failures=%d time=%.1fs xmls=%d"
                    % (i, statuses.get(i), counts[i], per_shard[i]["tests"], per_shard[i]["skipped"],
                       per_shard[i]["failures"], per_shard[i]["seconds"], len(per_shard[i]["xmls"])))
    diag.append("SHARD universe=%d classes sha256=%s" % (len(universe), uhash))
    diag.append("SHARD partition=%s (classes per shard)" % counts)
    diag.append("SHARD merged tests=%d classes=%d (map timings=%d, of which present=%d)%s"
                % (total_tests, len(seen), len(mapped), len(timed_in_universe),
                   " TARGETED" if targeted else ""))
    sizes = [counts, total_tests, len(universe), len(seen)]
    ok = not reasons
    return ok, reasons, diag, shard_dirs, sizes

def merge_into(merged_dir, shard_dirs):
    """Replace merged_dir with exactly the shards' XMLs (and their *-renders folders).

    The `*-renders` trees under the test results (W5e/RenderMatrix) go through the same
    byte-comparison merge as the gate-result evidence: a same-named file with different bytes is a
    collision (returned to the caller so the verdict fails), identical bytes are copied once, and a
    symlink is refused. Returns (copied_xml_count, problems).
    """
    if os.path.isdir(merged_dir):
        shutil.rmtree(merged_dir)
    os.makedirs(merged_dir)
    copied = 0
    problems = []
    seen_renders = {}
    for shard_idx, shard_dir in enumerate(shard_dirs):
        for path in find_xmls(shard_dir):
            dest = os.path.join(merged_dir, os.path.basename(path))
            if os.path.exists(dest):
                raise ValueError("two shards produced %s - refusing to merge" % os.path.basename(path))
            shutil.copy2(path, dest)
            copied += 1
        # UI render attachments: "renders" or "*-renders" directories under the shard's test results.
        base = os.path.join(shard_dir, MERGED_DIR)
        for root, dirs, files in os.walk(base):
            dirs[:] = sorted(d for d in dirs if not os.path.islink(os.path.join(root, d)))
            for name in sorted(files):
                src = os.path.join(root, name)
                rel = os.path.relpath(src, base).replace(os.sep, "/")
                top = rel.split("/")[0]
                if top != "renders" and not top.endswith("-renders"):
                    continue
                if "/" not in rel:
                    continue  # a file directly in the test-results dir (XML handled above)
                if os.path.islink(src):
                    problems.append("symlinked evidence refused: %s (shard %d)" % (rel, shard_idx))
                    continue
                dest = os.path.join(merged_dir, rel)
                if rel in seen_renders:
                    first_idx, first_src = seen_renders[rel]
                    if filecmp.cmp(first_src, src, shallow=False):
                        continue
                    problems.append(
                        "render collision: %s differs between shard %d and shard %d "
                        "(identical bytes are allowed, different bytes are not)"
                        % (rel, first_idx, shard_idx))
                    continue
                parent = os.path.dirname(dest)
                if parent:
                    os.makedirs(parent, exist_ok=True)
                shutil.copy2(src, dest)
                seen_renders[rel] = (shard_idx, src)
    return copied, problems


def merge_evidence(shard_dirs, dest_dir=EVIDENCE_DIR):
    """Copy <shard>/gate-result/** into dest_dir; fail on one path with different bytes.

    Identical bytes are allowed (a shared render can legitimately be produced by more than one
    shard); a same-named file with different content means the evidence is ambiguous, so the caller
    turns it into a GATE FAIL naming both shards. Symlinked files/directories are refused: evidence
    must be the bytes the test wrote, not a link the old `cp -a` would have preserved.
    """
    problems = []
    owners = {}
    if os.path.isdir(dest_dir) and not os.path.islink(dest_dir):
        shutil.rmtree(dest_dir)
    elif os.path.islink(dest_dir):
        os.remove(dest_dir)
    os.makedirs(dest_dir, exist_ok=True)
    for idx, shard_dir in enumerate(shard_dirs):
        src_root = os.path.join(shard_dir, EVIDENCE_DIR)
        if os.path.islink(src_root):
            problems.append("symlinked evidence tree refused: %s (shard %d)" % (src_root, idx))
            continue
        if not os.path.isdir(src_root):
            continue
        for root, dirs, files in os.walk(src_root):
            dirs[:] = sorted(d for d in dirs if not os.path.islink(os.path.join(root, d)))
            for name in sorted(files):
                src = os.path.join(root, name)
                rel = os.path.relpath(src, src_root).replace(os.sep, "/")
                if os.path.islink(src):
                    problems.append("symlinked evidence refused: %s (shard %d)" % (rel, idx))
                    continue
                dest = os.path.join(dest_dir, rel)
                if rel in owners:
                    first_idx, first_src = owners[rel]
                    if filecmp.cmp(first_src, src, shallow=False):
                        continue
                    problems.append(
                        "render collision: %s differs between shard %d and shard %d "
                        "(identical bytes are allowed, different bytes are not)"
                        % (rel, first_idx, idx))
                    continue
                parent = os.path.dirname(dest)
                if parent:
                    os.makedirs(parent, exist_ok=True)
                shutil.copy2(src, dest)
                owners[rel] = (idx, src)
    return problems, len(owners)


def merge_test_results(merged_dir, shard_dirs):
    """merge_into() that returns merge problems instead of raising, for the always-step.

    On a red run the XMLs/W5e renders must still reach the artifact, so the always-step calls this;
    the verdict then re-merges (and does raise on a duplicate XML, as before).
    """
    try:
        copied, problems = merge_into(merged_dir, shard_dirs)
        return copied, problems
    except (ValueError, OSError) as exc:
        return 0, ["test-results merge failed: %s" % exc]


def _gate_via_cli(env, merged_dir, lint_report, xml_paths):
    """Run the unchanged gate_verdict.py exactly as gate.yml does (same env, same globs)."""
    proc = subprocess.run([sys.executable, os.path.join("tools", "ci", "gate_verdict.py"), "test"],
                          env=env, capture_output=True, text=True)
    text = open("gate-result.txt", encoding="utf-8").read().rstrip("\n") if os.path.exists("gate-result.txt") else proc.stdout
    return proc.returncode == 0, text.splitlines()


def run(total, results_dir, map_path="tools/ci/shard-map.txt", lint_required=False, lint_outcome="",
        lint_report=None, privacy_outcome=None, min_full_tests=0, merged_dir=MERGED_DIR,
        expected_tests=None, expected_classes=None, gate_fn=None, merged_glob=None,
        inventory_dir=".", allowed_skips=(), targeted=None, gate_ref=None, filter_present=None,
        evidence_dir=EVIDENCE_DIR, evidence_problems_path="evidence-problems.txt"):
    """Full verdict. Returns (ok, lines) with the 'GATE|TARGETED PASS|FAIL ...' line last.

    Targeted mode is bound to the ref: the workflow sets SHARD_FILTERED from endsWith(ref,'-t') and
    GATE_REF. A filter file on a ref that is not a -t ref is a hard FAIL ("filtered run on a
    full-gate branch"), never a TARGETED pass, so a stray filter cannot turn a gate into a subset.
    """
    if filter_present is None:
        filter_present = os.path.exists(".ci/test-filter.txt")
    ref = gate_ref if gate_ref is not None else os.environ.get("GATE_REF", "")
    shard_filtered = os.environ.get("SHARD_FILTERED")
    if targeted is None:
        if shard_filtered is not None:
            targeted = shard_filtered == "1"
        elif ref:
            targeted = ref.endswith("-t")
        else:
            # Fail closed for an unbound caller: a filter with no ref is treated as a FULL gate and
            # therefore fails below, instead of silently becoming a targeted subset.
            targeted = False
    prefix = "TARGETED" if targeted else "GATE"
    if filter_present and not targeted:
        return False, ["%s FAIL shards=%d merged=0 (filtered run on a full-gate branch: "
                       ".ci/test-filter.txt present on %s)" % (prefix, total, ref or "a ref that is not -t")]
    gate_fn = gate_fn or _gate_via_cli
    # Fail closed on the floor: a missing or mistyped value must never lower it.
    floor = min_full_tests or GATE_FLOOR
    if floor < GATE_FLOOR:
        return False, ["%s FAIL shards=%d merged=0 (MIN_FULL_TESTS=%r is below the gate floor %d; "
                       "lowering the floor needs a deliberate, reviewed test removal)"
                       % (prefix, total, min_full_tests, GATE_FLOOR)]
    ok, reasons, diag, shard_dirs, sizes = preflight(total, results_dir, map_path,
                                                     expected_tests, expected_classes,
                                                     inventory_dir, allowed_skips, targeted)
    if not ok:
        lines = diag + ["SHARD REASON %s" % r for r in reasons]
        lines.append("%s FAIL shards=%d merged=0 (shard preflight failed)" % (prefix, total))
        return False, lines

    copied_xmls, render_problems = merge_into(merged_dir, shard_dirs)
    # Render evidence (gate-result/**) was merged by tools/ci/merge_evidence.py in an `if: always()`
    # step BEFORE this verdict, so it is in the artifact even when the run is red. Its collision
    # findings arrive as a file and fail the verdict here.
    evidence_problems = []
    if evidence_problems_path and os.path.isfile(evidence_problems_path):
        with open(evidence_problems_path, encoding="utf-8", errors="replace") as fh:
            evidence_problems = [line.strip() for line in fh if line.strip()]
    evidence_count = 0
    if os.path.isdir(evidence_dir):
        for _root, _dirs, files in os.walk(evidence_dir):
            evidence_count += len(files)
    if merged_glob is None:
        xml_paths = sorted(glob.glob(os.path.join(merged_dir, "*.xml")))
    else:  # tests inject explicit paths
        xml_paths = merged_glob
    # lint_report is resolved by main() (gate_verdict's globs); None here means "no report", which
    # is a FAIL when lint is required. Never fall back to a report lying around in the workspace:
    # that is how a control case could silently pass.

    env = dict(os.environ)
    env.update({
        "TESTS_OUTCOME": "success",   # every shard reported success (checked above)
        "LINT_OUTCOME": lint_outcome or "",
        "LINT_REQUIRED": "true" if lint_required else "false",
        "MIN_FULL_TESTS": str(floor),
        "SHARD_FILTERED": "1" if targeted else "0",
    })
    gate_ok, gate_lines = gate_fn(env, merged_dir, lint_report, xml_paths)

    reasons = list(evidence_problems) + list(render_problems)
    if privacy_outcome != "success":
        reasons.append("privacy manifest step outcome=%s (not success)" % (privacy_outcome or "missing"))
    if not gate_ok:
        reasons.append("merged gate verdict failed")
    if len(xml_paths) == 0:
        reasons.append("merged set is empty")

    # Exactly one verdict line, always last, always anchored on GATE/TARGETED. The inner
    # gate_verdict.py already prints TARGETED for a filtered run; force the prefix anyway so a
    # mis-detected mode cannot leak a GATE line into a targeted run (or the reverse).
    gate_lines = [l.strip() for l in gate_lines if l.strip()]
    merged = gate_lines[-1] if gate_lines else ""
    if not re.match(r"^(GATE|TARGETED) (PASS|FAIL)\b", merged):
        merged = "%s FAIL tests=0 failures=0 skipped=0 lint=[missing]" % prefix
    merged = re.sub(r"^(GATE|TARGETED) ", prefix + " ", merged, count=1)
    says_pass = merged.startswith(prefix + " PASS")
    if reasons and says_pass:
        merged = prefix + " FAIL" + merged[len(prefix) + len(" PASS"):]

    lines = [l for l in diag if l.strip()]
    lines.append("SHARD evidence=%d file(s) merged from the shard gate-result trees" % evidence_count)
    if reasons:
        lines += ["SHARD REASON %s" % r for r in reasons]
        lines += [l for l in gate_lines if l.startswith("REASON ")]
    else:
        lines += [l for l in gate_lines if not re.match(r"^(GATE|TARGETED) (PASS|FAIL)\b", l)]
    lines.append(merged)
    return (not reasons and says_pass), lines


def main(argv=None):
    argv = sys.argv[1:] if argv is None else argv
    if argv:
        print("usage: shard_verdict.py   (env: SHARD_TOTAL, SHARD_RESULTS_DIR, ...)", file=sys.stderr)
        return 2
    targeted = os.path.exists(".ci/test-filter.txt") or os.environ.get("SHARD_FILTERED", "") == "1"
    ref = os.environ.get("GATE_REF", "")
    if ref and not ref.endswith("-t"):
        targeted = False   # only a ci/<lane>-t run can be a targeted subset
    prefix = "TARGETED" if targeted else "GATE"
    # No stale verdict may survive a crash: both files are removed before anything runs, so a run
    # that dies leaves "no result file" (fail closed) instead of an old PASS line.
    for stale in ("gate-result.txt", "shard-result.txt"):
        try:
            os.remove(stale)
        except OSError:
            pass
    try:
        total = int(os.environ.get("SHARD_TOTAL", ""))
    except ValueError:
        print("%s FAIL shards (SHARD_TOTAL missing or not an integer)" % prefix)
        return 1
    results_dir = os.environ.get("SHARD_RESULTS_DIR", "shards")
    map_path = os.environ.get("SHARD_MAP", "tools/ci/shard-map.txt")
    lint_required = os.environ.get("LINT_REQUIRED", "").lower() == "true"
    lint_outcome = os.environ.get("LINT_OUTCOME", "")
    privacy_outcome = os.environ.get("PRIVACY_OUTCOME") or "missing"
    raw_floor = os.environ.get("MIN_FULL_TESTS", "").strip()
    try:
        min_full_tests = int(raw_floor) if raw_floor else GATE_FLOOR
    except ValueError:
        print("%s FAIL shards: MIN_FULL_TESTS=%r is not an integer (fail closed)" % (prefix, raw_floor))
        return 1
    expected_tests = int(os.environ["SHARD_EXPECTED_TESTS"]) if os.environ.get("SHARD_EXPECTED_TESTS") else None
    expected_classes = int(os.environ["SHARD_EXPECTED_CLASSES"]) if os.environ.get("SHARD_EXPECTED_CLASSES") else None
    allowed_skips = tuple(s.strip() for s in os.environ.get("SHARD_ALLOWED_SKIPS", "").split(",") if s.strip())
    inventory_dir = os.environ.get("SHARD_INVENTORY_ROOT", ".")
    lint_report = gv._first(gv.LINT_REPORT_GLOBS) if lint_required else None

    ok, lines = run(total=total, results_dir=results_dir, map_path=map_path,
                    lint_required=lint_required, lint_outcome=lint_outcome,
                    lint_report=lint_report,
                    privacy_outcome=privacy_outcome, min_full_tests=min_full_tests,
                    expected_tests=expected_tests, expected_classes=expected_classes,
                    inventory_dir=inventory_dir, allowed_skips=allowed_skips, targeted=targeted)
    text = "\n".join(lines)
    verdict_lines = [l for l in text.splitlines() if re.match(r"^(GATE|TARGETED) (PASS|FAIL)\b", l)]
    if len(verdict_lines) != 1 or text.splitlines()[-1] != verdict_lines[0]:
        # Never publish an ambiguous result file: one verdict line, and it is the last line.
        print("%s FAIL shards: internal error, %d verdict lines" % (prefix, len(verdict_lines)))
        return 1
    print(text)
    with open("shard-result.txt", "w", encoding="utf-8") as fh:
        fh.write(text + "\n")
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as fh:
            fh.write("```\n" + text + "\n```\n")
    # gate-result.txt is the file gate.ps1 reads, and its last line must be the verdict.
    with open("gate-result.txt", "w", encoding="utf-8") as fh:
        fh.write(text + "\n")
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
