"""Control cases for tools/ci/shard_verdict.py: every known false-green path must FAIL.

Run: python3 -m unittest tools/ci/test_shard_verdict.py
The fake shard trees below are what the CI jobs upload (shard-classes.txt, shard-status.txt, XML).
"""
import os
import re
import shutil
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import gate_verdict as gv  # noqa: E402
import shard_verdict as sv  # noqa: E402

TOTAL = 4
CLASSES = [
    "com.x.AAlphaTest", "com.x.BBravoTest", "com.x.CCharlieTest", "com.x.DDeltaTest",
    "com.x.EEchoTest", "com.x.FFoxtrotTest", "com.x.GGolfTest", "com.x.HHotelTest",
    "com.x.IIndiaTest", "com.x.JJulietTest", "com.x.KKiloTest", "com.x.LLimaTest",
]
# A map that deliberately assigns the first 8 classes and leaves 4 on the hash fallback, so a
# test also proves that the fallback rule in the verdict matches the one in shard.init.gradle.
MAP = {c: i % TOTAL for i, c in enumerate(CLASSES[:8])}


def xml_for(name, tests=1, failures=0, skipped=0):
    return ('<testsuite name="%s" tests="%d" skipped="%d" failures="%d" errors="0" time="1.0">'
            '<testcase classname="%s" name="t"/></testsuite>'
            % (name, tests, skipped, failures, name))


def inproc_gate(env, merged_dir, lint_report, xml_paths):
    """The merged gate, called like gate_verdict.main() (no subprocess).

    The fake suite is 12 tests, so the full-suite floor is not applied here: the floor is validated
    in shard_verdict.run() and exercised by test_floor_below_gate_floor_fails and by the gate_verdict
    control tests. Everything else (TARGETED prefix, lint, skipped, failures) is the real code.
    """
    ok, lines = gv.test_verdict(
        tests_outcome=env.get("TESTS_OUTCOME", ""),
        lint_required=env.get("LINT_REQUIRED", "").lower() == "true",
        lint_outcome=env.get("LINT_OUTCOME", ""),
        xml_paths=xml_paths,
        lint_report=lint_report,
        filtered=env.get("SHARD_FILTERED") == "1",
        min_full_tests=0,
        targeted_ref=env.get("SHARD_FILTERED") == "1",
    )
    return ok, lines


class Base(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.addCleanup(self.dir.cleanup)
        self.root = self.dir.name
        self.results = os.path.join(self.root, "shards")
        self.merged = os.path.join(self.root, "merged")
        self.src = os.path.join(self.root, "src")
        os.makedirs(self.results)
        self.map_path = os.path.join(self.root, "shard-map.txt")
        self.evidence_dir = os.path.join(self.root, "gate-result")
        self.evidence_problems = os.path.join(self.root, "evidence-problems.txt")
        self.write_map(MAP)
        self.write_sources()
        self.build()

    # --- builders -------------------------------------------------------------
    def write_sources(self, classes=None):
        """One Kotlin file per inventoried class, one @Test method each (same as xml_for)."""
        classes = CLASSES if classes is None else classes
        for fqcn in classes:
            pkg, simple = fqcn.rsplit(".", 1)
            d = os.path.join(self.src, "app", "src", "test", "java", *pkg.split("."))
            os.makedirs(d, exist_ok=True)
            with open(os.path.join(d, simple + ".kt"), "w", encoding="utf-8") as fh:
                fh.write("package %s\n\nclass %s {\n    @Test\n    fun a() {}\n}\n" % (pkg, simple))
    def write_map(self, mapping):
        with open(self.map_path, "w", encoding="utf-8") as fh:
            for name, shard in sorted(mapping.items()):
                fh.write("%s\t%d\n" % (name, shard))

    def assignment(self):
        return {c: sv.shard_of(c, MAP, TOTAL) for c in CLASSES}

    def write_universe(self, shard, mapping=None):
        mapping = self.assignment() if mapping is None else mapping
        path = os.path.join(self.results, str(shard), "shard-classes.txt")
        with open(path, "w", encoding="utf-8") as fh:
            for name, s in sorted(mapping.items()):
                fh.write("%s\t%d\n" % (name, s))

    def write_xml(self, shard, name, tests=1, failures=0, skipped=0, subdir=True):
        d = os.path.join(self.results, str(shard), "app", "build", "test-results", "testDebugUnitTest") \
            if subdir else os.path.join(self.results, str(shard))
        os.makedirs(d, exist_ok=True)
        with open(os.path.join(d, "TEST-%s.xml" % name), "w", encoding="utf-8") as fh:
            fh.write(xml_for(name, tests, failures, skipped))

    def build(self, status="success", xmls=True):
        assign = self.assignment()
        for shard in range(TOTAL):
            os.makedirs(os.path.join(self.results, str(shard)), exist_ok=True)
            self.write_universe(shard)
            if status is not None:
                with open(os.path.join(self.results, str(shard), "shard-status.txt"), "w") as fh:
                    fh.write(status + "\n")
        if xmls:
            for name, shard in assign.items():
                self.write_xml(shard, name)

    # --- runner ---------------------------------------------------------------
    def verdict(self, **kw):
        # Hermetic: the control cases must not see a .ci/test-filter.txt committed in the tree they
        # run from (the -t branch commits one); every case states the filter explicitly.
        args = dict(total=TOTAL, results_dir=self.results, map_path=self.map_path,
                    lint_required=False, lint_outcome="", lint_report=None,
                    privacy_outcome="success", min_full_tests=sv.GATE_FLOOR, merged_dir=self.merged,
                    gate_fn=inproc_gate, inventory_dir=self.src, targeted=False, filter_present=False,
                    evidence_dir=self.evidence_dir, evidence_problems_path=self.evidence_problems)
        args.update(kw)
        return sv.run(**args)

    def merge_evidence(self):
        """What the workflow's `if: always()` step does before the verdict."""
        shard_dirs = [os.path.join(self.results, str(i)) for i in range(TOTAL)]
        problems, count = sv.merge_evidence(shard_dirs, self.evidence_dir)
        with open(self.evidence_problems, "w", encoding="utf-8") as fh:
            for p in problems:
                fh.write(p + "\n")
        return problems, count


class TestShardVerdict(Base):
    def test_clean_pass(self):
        ok, lines = self.verdict()
        self.assertTrue(ok, lines)
        self.assertTrue(lines[-1].startswith("GATE PASS tests=12 failures=0 skipped=0"), lines[-1])

    def test_pass_requires_all_shards_non_empty(self):
        ok, lines = self.verdict()
        self.assertTrue(ok, lines)
        part = [l for l in lines if l.startswith("SHARD partition=")]
        self.assertEqual(len(part), 1, lines)
        counts = [int(x) for x in re.findall(r"\d+", part[0].split("=")[1].split("(")[0])]
        self.assertEqual(len(counts), TOTAL)
        self.assertEqual(sum(counts), len(CLASSES))
        self.assertTrue(all(c > 0 for c in counts), part)

    def test_universe_order_does_not_matter(self):
        mapping = dict(reversed(list(self.assignment().items())))
        self.write_universe(2, mapping)
        ok, lines = self.verdict()
        self.assertTrue(ok, lines)

    def test_explicit_expected_counts(self):
        ok, lines = self.verdict(expected_tests=12, expected_classes=12)
        self.assertTrue(ok, lines)
        ok, lines = self.verdict(expected_tests=11)
        self.assertFalse(ok)
        ok, lines = self.verdict(expected_classes=11)
        self.assertFalse(ok)

    # --- CONTROL CASES: each must FAIL ---------------------------------------
    def test_missing_shard_dir(self):
        shutil.rmtree(os.path.join(self.results, "3"))
        ok, lines = self.verdict()
        self.assertFalse(ok)
        self.assertTrue(any("shard 3" in l and "no result set" in l for l in lines), lines)
        self.assertTrue(lines[-1].startswith("GATE FAIL"))

    def test_missing_all_shards(self):
        shutil.rmtree(self.results)
        ok, lines = self.verdict()
        self.assertFalse(ok)

    def test_crashed_fork_status_failure(self):
        with open(os.path.join(self.results, "1", "shard-status.txt"), "w") as fh:
            fh.write("failure\n")
        ok, lines = self.verdict()
        self.assertFalse(ok)
        self.assertTrue(any("shard 1: test step outcome=failure" in l for l in lines), lines)

    def test_cancelled_or_missing_status(self):
        with open(os.path.join(self.results, "2", "shard-status.txt"), "w") as fh:
            fh.write("cancelled\n")
        os.remove(os.path.join(self.results, "0", "shard-status.txt"))
        ok, lines = self.verdict()
        self.assertFalse(ok)
        self.assertTrue(any("shard 0: shard-status.txt missing" in l for l in lines), lines)

    def test_empty_shard_no_xml(self):
        for f in os.listdir(os.path.join(self.results, "1", "app", "build", "test-results", "testDebugUnitTest")):
            if f.endswith(".xml"):
                os.remove(os.path.join(self.results, "1", "app", "build", "test-results", "testDebugUnitTest", f))
        ok, lines = self.verdict()
        self.assertFalse(ok)
        self.assertTrue(any("shard 1: no JUnit XML" in l for l in lines), lines)

    def test_empty_shard_zero_tests(self):
        d = os.path.join(self.results, "1", "app", "build", "test-results", "testDebugUnitTest")
        for f in os.listdir(d):
            if f.endswith(".xml"):
                os.remove(os.path.join(d, f))
        name = [c for c, s in self.assignment().items() if s == 1][0]
        self.write_xml(1, name, tests=0)
        ok, lines = self.verdict()
        self.assertFalse(ok)
        self.assertTrue(any("empty shard" in l or "merged test count" in l for l in lines), lines)

    def test_universe_mismatch(self):
        partial = {k: v for k, v in self.assignment().items() if k != "com.x.LLimaTest"}
        self.write_universe(2, partial)
        ok, lines = self.verdict()
        self.assertFalse(ok)
        self.assertTrue(any("universes differ" in l for l in lines), lines)

    def test_universe_file_missing(self):
        os.remove(os.path.join(self.results, "1", "shard-classes.txt"))
        ok, lines = self.verdict()
        self.assertFalse(ok)
        self.assertTrue(any("shard-classes.txt missing" in l for l in lines), lines)

    def test_universe_file_unreadable(self):
        with open(os.path.join(self.results, "1", "shard-classes.txt"), "w") as fh:
            fh.write("com.x.BrokenTest not-a-number\n")
        ok, lines = self.verdict()
        self.assertFalse(ok)

    def test_assignments_disagree_between_shards(self):
        # Two shards report different (but both self-consistent looking) universes of the same size:
        # the swap keeps the universe hash identical and only the assignment changes.
        mapping = self.assignment()
        a = [c for c, s in mapping.items() if s == 0][0]
        b = [c for c, s in mapping.items() if s == 1][0]
        mapping[a], mapping[b] = 1, 0
        self.write_universe(3, mapping)
        ok, lines = self.verdict()
        self.assertFalse(ok)
        self.assertTrue(any("assignment differs" in l for l in lines), lines)

    def test_map_not_applied_by_a_shard(self):
        # All shards agree, but the assignment ignores shard-map.txt (hash only).
        mapping = {c: (sv.java_string_hash(c) & 0x7FFFFFFF) % TOTAL for c in CLASSES}
        for shard in range(TOTAL):
            self.write_universe(shard, mapping)
        ok, lines = self.verdict()
        self.assertFalse(ok)
        self.assertTrue(any("assignment differs from map+hash rule" in l for l in lines), lines)

    def test_empty_shard_by_assignment(self):
        # Agreement, but every class lands on shard 0: not a partition.
        mapping = {c: 0 for c in CLASSES}
        self.write_map(mapping)
        for shard in range(TOTAL):
            self.write_universe(shard, mapping)
        ok, lines = self.verdict()
        self.assertFalse(ok)
        self.assertTrue(any("own no class" in l for l in lines), lines)

    def test_class_ran_in_two_shards(self):
        name = [c for c, s in self.assignment().items() if s == 0][0]
        self.write_xml(1, name)
        ok, lines = self.verdict()
        self.assertFalse(ok)
        self.assertTrue(any("ran in shards" in l for l in lines), lines)

    def test_class_ran_in_wrong_shard(self):
        name = [c for c, s in self.assignment().items() if s == 0][0]
        os.remove(os.path.join(self.results, "0", "app", "build", "test-results",
                               "testDebugUnitTest", "TEST-%s.xml" % name))
        self.write_xml(2, name)
        ok, lines = self.verdict()
        self.assertFalse(ok)
        self.assertTrue(any("is assigned to shard 0" in l for l in lines), lines)

    def test_unknown_class_ran(self):
        self.write_xml(0, "com.x.UniverseMissingTest")
        ok, lines = self.verdict()
        self.assertFalse(ok)
        self.assertTrue(any("not in the candidate universe" in l for l in lines), lines)

    def test_timed_class_silently_dropped(self):
        name = [c for c, s in self.assignment().items() if s == 2][0]
        os.remove(os.path.join(self.results, "2", "app", "build", "test-results",
                               "testDebugUnitTest", "TEST-%s.xml" % name))
        ok, lines = self.verdict()
        self.assertFalse(ok)
        self.assertTrue(any("produced no result" in l for l in lines), lines)

    def test_unreadable_xml(self):
        d = os.path.join(self.results, "0", "app", "build", "test-results", "testDebugUnitTest")
        with open(os.path.join(d, "TEST-Broken.xml"), "w") as fh:
            fh.write("<testsuite tests=")
        ok, lines = self.verdict()
        self.assertFalse(ok)
        self.assertTrue(any("unreadable XML" in l for l in lines), lines)

    def test_merged_below_floor(self):
        ok, lines = self.verdict(min_full_tests=1800)
        self.assertFalse(ok)
        self.assertTrue(lines[-1].startswith("GATE FAIL"), lines[-1])

    def test_failed_test_in_a_shard(self):
        name = [c for c, s in self.assignment().items() if s == 3][0]
        self.write_xml(3, name, tests=2, failures=1)
        ok, lines = self.verdict()
        self.assertFalse(ok)
        self.assertTrue(lines[-1].startswith("GATE FAIL"), lines[-1])

    def test_lint_required_but_failed(self):
        rep = os.path.join(self.root, "lint.txt")
        with open(rep, "w") as fh:
            fh.write("0 errors, 3 warnings\n")
        ok, lines = self.verdict(lint_required=True, lint_outcome="failure", lint_report=rep)
        self.assertFalse(ok)
        self.assertTrue(any("lint" in l.lower() for l in lines if l.startswith(("SHARD REASON", "REASON"))), lines)

    def test_lint_required_but_report_missing(self):
        ok, lines = self.verdict(lint_required=True, lint_outcome="success", lint_report=None)
        self.assertFalse(ok)

    def test_lint_errors(self):
        rep = os.path.join(self.root, "lint2.txt")
        with open(rep, "w") as fh:
            fh.write("/w/app/src/main/A.kt:3: Error: WrongConstant [WrongConstant]\n  x\n1 errors, 0 warnings\n")
        ok, lines = self.verdict(lint_required=True, lint_outcome="success", lint_report=rep)
        self.assertFalse(ok)

    def test_privacy_manifest_failed(self):
        ok, lines = self.verdict(privacy_outcome="failure")
        self.assertFalse(ok)
        self.assertTrue(any("privacy manifest" in l for l in lines), lines)

    def test_map_file_missing(self):
        os.remove(self.map_path)
        ok, lines = self.verdict()
        self.assertFalse(ok)
        self.assertTrue(any("map file missing" in l for l in lines), lines)

    def test_floor_below_gate_floor_fails(self):
        # MIN_FULL_TESTS=100 must be rejected outright, never applied as a lower floor.
        ok, lines = self.verdict(min_full_tests=100)
        self.assertFalse(ok)
        self.assertTrue(any("below the gate floor" in l for l in lines), lines)
        self.assertTrue(lines[-1].startswith("GATE FAIL"), lines[-1])

    def test_floor_zero_is_the_gate_default(self):
        # min_full_tests=0 means "unset": run() substitutes GATE_FLOOR rather than disabling it.
        seen = {}

        def gate(env, merged_dir, lint_report, xml_paths):
            seen.update(env)
            return True, ["GATE PASS tests=12 failures=0 skipped=0 lint=[skipped]"]

        ok, lines = self.verdict(min_full_tests=0, gate_fn=gate)
        self.assertTrue(ok, lines)
        self.assertEqual(seen.get("MIN_FULL_TESTS"), str(sv.GATE_FLOOR))

    def test_missing_privacy_outcome_fails(self):
        # fail closed: an unset PRIVACY_OUTCOME is "missing", not "skip the check"
        ok, lines = self.verdict(privacy_outcome=None)
        self.assertFalse(ok)
        self.assertTrue(any("privacy manifest" in l for l in lines), lines)

    # --- targeted runs (a filter file): PASS/FAIL, never GATE -----------------
    def targeted(self, **kw):
        return self.verdict(targeted=True, **kw)

    def test_targeted_run_prints_targeted_never_gate(self):
        ok, lines = self.targeted()
        self.assertTrue(ok, lines)
        self.assertTrue(lines[-1].startswith("TARGETED PASS tests=12"), lines[-1])
        self.assertFalse(any(l.startswith("GATE ") for l in lines), lines)

    def test_targeted_run_allows_empty_shards_but_needs_one_test(self):
        # a shard with none of the filtered classes has no XML; that is fine for a targeted run
        for f in os.listdir(os.path.join(self.results, "2", "app", "build", "test-results",
                                         "testDebugUnitTest")):
            if f.endswith(".xml"):
                os.remove(os.path.join(self.results, "2", "app", "build", "test-results",
                                       "testDebugUnitTest", f))
        ok, lines = self.targeted()
        self.assertTrue(ok, lines)
        # ... but with nothing anywhere it is a FAIL
        for shard in range(TOTAL):
            d = os.path.join(self.results, str(shard), "app", "build", "test-results", "testDebugUnitTest")
            for f in os.listdir(d) if os.path.isdir(d) else []:
                if f.endswith(".xml"):
                    os.remove(os.path.join(d, f))
        ok, lines = self.targeted()
        self.assertFalse(ok)
        self.assertTrue(any("no test matched" in l for l in lines), lines)

    def test_targeted_run_with_a_failure_is_targeted_fail(self):
        name = [c for c, s in self.assignment().items() if s == 3][0]
        self.write_xml(3, name, tests=2, failures=1)
        ok, lines = self.targeted()
        self.assertFalse(ok)
        self.assertTrue(lines[-1].startswith("TARGETED FAIL"), lines[-1])
        self.assertFalse(any(l.startswith("GATE ") for l in lines), lines)

    def test_targeted_run_still_rejects_duplicates_and_wrong_shard(self):
        name = [c for c, s in self.assignment().items() if s == 0][0]
        self.write_xml(1, name)
        ok, lines = self.targeted()
        self.assertFalse(ok)
        self.assertTrue(any("ran in shards" in l for l in lines), lines)

    def test_targeted_run_with_missing_shard_is_targeted_fail(self):
        shutil.rmtree(os.path.join(self.results, "3"))
        ok, lines = self.targeted()
        self.assertFalse(ok)
        self.assertTrue(lines[-1].startswith("TARGETED FAIL"), lines[-1])

    def test_targeted_run_skips_the_inventory(self):
        # a subset cannot match the whole inventory; the inventory must not be applied
        self.write_sources(CLASSES + ["com.x.MMikeTest"])
        ok, lines = self.targeted()
        self.assertTrue(ok, lines)
        # ... while a full gate on the same tree fails on it
        ok, lines = self.verdict()
        self.assertFalse(ok)

    def test_filter_on_a_full_gate_ref_fails(self):
        # control: .ci/test-filter.txt on a ref that does not end in -t is a hard FAIL, never TARGETED
        ok, lines = self.verdict(filter_present=True, targeted=False,
                                 gate_ref="refs/heads/ci/rollout-shard")
        self.assertFalse(ok)
        self.assertTrue(lines[-1].startswith("GATE FAIL"), lines[-1])
        self.assertTrue(any("filtered run on a full-gate branch" in l for l in lines), lines)
        self.assertFalse(any(l.startswith("TARGETED ") for l in lines), lines)

    def test_filter_on_a_targeted_ref_is_allowed(self):
        ok, lines = self.verdict(filter_present=True, targeted=True,
                                 gate_ref="refs/heads/ci/rollout-shard-t")
        self.assertTrue(ok, lines)
        self.assertTrue(lines[-1].startswith("TARGETED PASS"), lines[-1])

    # --- render evidence merge (W5d / RenderMatrix render collisions) ----------
    def write_render(self, shard, rel, data):
        path = os.path.join(self.results, str(shard), "gate-result", *rel.split("/"))
        os.makedirs(os.path.dirname(path), exist_ok=True)
        with open(path, "wb") as fh:
            fh.write(data)

    def test_render_collision_with_different_bytes_fails(self):
        self.write_render(0, "w5d-renders/about.png", b"AAA")
        self.write_render(1, "w5d-renders/about.png", b"BBB")
        problems, _count = self.merge_evidence()
        self.assertEqual(len(problems), 1, problems)
        ok, lines = self.verdict()
        self.assertFalse(ok)
        self.assertTrue(any("render collision" in l and "w5d-renders/about.png" in l
                            and "shard 0 and shard 1" in l for l in lines), lines)
        self.assertTrue(lines[-1].startswith("GATE FAIL"), lines[-1])

    def test_render_identical_bytes_in_two_shards_is_allowed(self):
        self.write_render(0, "w5d-renders/about.png", b"SAME")
        self.write_render(1, "w5d-renders/about.png", b"SAME")
        problems, _count = self.merge_evidence()
        self.assertEqual(problems, [])
        ok, lines = self.verdict()
        self.assertTrue(ok, lines)
        merged = os.path.join(self.evidence_dir, "w5d-renders", "about.png")
        self.assertTrue(os.path.isfile(merged), merged)
        with open(merged, "rb") as fh:
            self.assertEqual(fh.read(), b"SAME")
        self.assertTrue(any("SHARD evidence=1" in l for l in lines), lines)

    def test_render_evidence_from_several_shards_is_merged(self):
        self.write_render(0, "w5d-renders/a.png", b"A")
        self.write_render(3, "w5d-renders/b.png", b"B")
        self.merge_evidence()
        ok, lines = self.verdict()
        self.assertTrue(ok, lines)
        base = os.path.join(self.evidence_dir, "w5d-renders")
        self.assertEqual(sorted(os.listdir(base)), ["a.png", "b.png"])

    def test_render_evidence_is_merged_even_when_preflight_fails(self):
        # the artifact must carry renders on a RED run too: the always-step merges before the verdict
        shutil.rmtree(os.path.join(self.results, "3"))
        self.write_render(0, "w5d-renders/about.png", b"AAA")
        self.merge_evidence()
        self.assertTrue(os.path.isfile(
            os.path.join(self.evidence_dir, "w5d-renders", "about.png")))
        ok, lines = self.verdict()
        self.assertFalse(ok)
        self.assertTrue(lines[-1].startswith("GATE FAIL"), lines[-1])

    def test_w5e_render_collision_under_test_results_fails(self):
        for shard, data in ((2, b"one"), (3, b"two")):
            path = os.path.join(self.results, str(shard), "app", "build", "test-results",
                                "testDebugUnitTest", "w5e-renders", "home.png")
            os.makedirs(os.path.dirname(path), exist_ok=True)
            with open(path, "wb") as fh:
                fh.write(data)
        ok, lines = self.verdict()
        self.assertFalse(ok)
        self.assertTrue(any("render collision" in l and "w5e-renders/home.png" in l
                            and "shard 2 and shard 3" in l for l in lines), lines)

    def test_w5e_render_identical_bytes_is_allowed(self):
        for shard in (2, 3):
            path = os.path.join(self.results, str(shard), "app", "build", "test-results",
                                "testDebugUnitTest", "w5e-renders", "home.png")
            os.makedirs(os.path.dirname(path), exist_ok=True)
            with open(path, "wb") as fh:
                fh.write(b"same")
        ok, lines = self.verdict()
        self.assertTrue(ok, lines)
        self.assertTrue(os.path.isfile(
            os.path.join(self.merged, "w5e-renders", "home.png")))

    # --- the always-step CLI (tools/ci/merge_evidence.py) ---------------------
    def test_merge_evidence_cli_writes_problems_and_merges_test_results_on_red(self):
        import merge_evidence as me
        shutil.rmtree(os.path.join(self.results, "3"))          # a preflight failure
        self.write_render(0, "w5d-renders/about.png", b"AAA")   # gate-result evidence
        code = me.main(["--results-dir", self.results, "--dest", self.evidence_dir,
                        "--problems", self.evidence_problems, "--shards", str(TOTAL),
                        "--test-results", self.merged])
        self.assertEqual(code, 0)
        self.assertTrue(os.path.isfile(os.path.join(self.evidence_dir, "w5d-renders", "about.png")))
        self.assertTrue(os.path.isfile(os.path.join(self.merged, "TEST-com.x.AAlphaTest.xml")))
        ok, lines = self.verdict()
        self.assertFalse(ok)
        self.assertTrue(lines[-1].startswith("GATE FAIL"), lines[-1])

    def test_merge_evidence_cli_failure_is_written_to_the_problems_file(self):
        import merge_evidence as me
        blocker = os.path.join(self.root, "dest-is-a-file")
        with open(blocker, "w") as fh:
            fh.write("x")
        code = me.main(["--results-dir", self.results, "--dest", blocker,
                        "--problems", self.evidence_problems, "--shards", str(TOTAL),
                        "--test-results", ""])
        self.assertEqual(code, 0, "a merge failure must not crash the step")
        problems = open(self.evidence_problems, encoding="utf-8").read()
        self.assertIn("evidence merge failed", problems)

    def test_merge_evidence_cli_requires_the_matrix_size(self):
        import merge_evidence as me
        saved = os.environ.pop("SHARD_TOTAL", None)
        try:
            code = me.main(["--results-dir", self.results, "--dest", self.evidence_dir,
                            "--problems", self.evidence_problems, "--test-results", ""])
        finally:
            if saved is not None:
                os.environ["SHARD_TOTAL"] = saved
        self.assertEqual(code, 2, "no hardcoded shard count: SHARD_TOTAL/--shards is required")

    def test_main_binds_ref_and_fails_on_a_filter_on_a_full_ref(self):
        # main() reads SHARD_FILTERED/GATE_REF itself: a filter file on a full ref must be GATE FAIL
        import contextlib
        import io
        import os
        import shutil as sh
        cwd = os.getcwd()
        tmp = os.path.join(self.root, "main-case")
        os.makedirs(tmp)
        sh.copytree(self.results, os.path.join(tmp, "shards"))
        sh.copy2(self.map_path, os.path.join(tmp, "shard-map.txt"))
        sh.copytree(self.src, os.path.join(tmp, "src"))
        os.makedirs(os.path.join(tmp, ".ci"))
        with open(os.path.join(tmp, ".ci", "test-filter.txt"), "w") as fh:
            fh.write("com.x.ATest\n")
        saved = {k: os.environ.get(k) for k in
                 ("SHARD_TOTAL", "SHARD_RESULTS_DIR", "SHARD_MAP", "GATE_REF", "SHARD_FILTERED",
                  "SHARD_INVENTORY_ROOT", "PRIVACY_OUTCOME", "MIN_FULL_TESTS", "LINT_REQUIRED")}
        os.environ.update({"SHARD_TOTAL": str(TOTAL), "SHARD_RESULTS_DIR": "shards",
                           "SHARD_MAP": "shard-map.txt", "GATE_REF": "refs/heads/ci/rollout-shard",
                           "SHARD_FILTERED": "0", "SHARD_INVENTORY_ROOT": "src",
                           "PRIVACY_OUTCOME": "success", "MIN_FULL_TESTS": "3800",
                           "LINT_REQUIRED": "false"})
        try:
            os.chdir(tmp)
            with contextlib.redirect_stdout(io.StringIO()):
                code = sv.main([])
            self.assertEqual(code, 1)
            txt = open("gate-result.txt", encoding="utf-8").read()
            self.assertIn("filtered run on a full-gate branch", txt)
            self.assertFalse(any(l.startswith("TARGETED PASS") for l in txt.splitlines()))
        finally:
            os.chdir(cwd)
            for k, v in saved.items():
                if v is None:
                    os.environ.pop(k, None)
                else:
                    os.environ[k] = v

    def test_total_below_two(self):
        ok, lines = self.verdict(total=1)
        self.assertFalse(ok)

    def test_merge_refuses_duplicate_xml(self):
        name = [c for c, s in self.assignment().items() if s == 0][0]
        self.write_xml(1, name)
        with self.assertRaises(ValueError):
            sv.merge_into(self.merged, [os.path.join(self.results, str(i)) for i in range(TOTAL)])

    def test_github_artifact_folder_names(self):
        # The GitHub workflow downloads artifacts as shards/shard-0 .. shard-3.
        renamed = os.path.join(self.root, "gh")
        os.makedirs(renamed)
        for i in range(TOTAL):
            shutil.move(os.path.join(self.results, str(i)), os.path.join(renamed, "shard-%d" % i))
        ok, lines = self.verdict(results_dir=renamed)
        self.assertTrue(ok, lines)

    def test_merged_dir_holds_every_xml_once(self):
        ok, lines = self.verdict()
        self.assertTrue(ok, lines)
        xmls = sorted(os.listdir(self.merged))
        self.assertEqual(len([f for f in xmls if f.endswith(".xml")]), len(CLASSES))

    # --- inventory (independent source scan) control cases --------------------
    def test_inventory_class_with_no_result_fails(self):
        # A test class exists in the sources but the shards never ran it.
        self.write_sources(CLASSES + ["com.x.MMikeTest"])
        ok, lines = self.verdict()
        self.assertFalse(ok)
        self.assertTrue(any("produced no result" in l for l in lines), lines)

    def test_result_not_in_inventory_fails(self):
        # A class ran but the sources do not declare it: unreviewed coverage.
        os.remove(os.path.join(self.src, "app", "src", "test", "java", "com", "x", "LLimaTest.kt"))
        ok, lines = self.verdict()
        self.assertFalse(ok)
        self.assertTrue(any("not in the source inventory" in l for l in lines), lines)

    def test_fewer_cases_than_declared_fails(self):
        # The class declares two @Test methods but only one ran (a method silently dropped).
        p = os.path.join(self.src, "app", "src", "test", "java", "com", "x", "KKiloTest.kt")
        with open(p, "w", encoding="utf-8") as fh:
            fh.write("package com.x\n\nclass KKiloTest {\n    @Test\n    fun a() {}\n"
                     "    @Test\n    fun b() {}\n}\n")
        ok, lines = self.verdict()
        self.assertFalse(ok)
        self.assertTrue(any("fewer test cases than they declare" in l for l in lines), lines)

    def test_empty_inventory_fails(self):
        shutil.rmtree(self.src)
        os.makedirs(os.path.join(self.src, "app", "src", "test"))
        ok, lines = self.verdict()
        self.assertFalse(ok)
        self.assertTrue(any("no @Test classes found" in l for l in lines), lines)

    def test_skipped_test_fails(self):
        # A skipped test is a hole. Nothing is on the allowlist, so it must fail.
        self.write_xml(0, "com.x.AAlphaTest", tests=2, skipped=1)
        ok, lines = self.verdict()
        self.assertFalse(ok)
        self.assertTrue(any("skipped tests" in l for l in lines), lines)

    def test_skipped_test_allowed_by_baseline_still_fails_the_merged_gate(self):
        # Allowing a skip in the shard preflight must not turn the merged gate green: gate_verdict
        # still requires skipped=0, so an allowlisted skip stays a FAIL.
        self.write_xml(0, "com.x.AAlphaTest", tests=2, skipped=1)
        ok, lines = self.verdict(allowed_skips=("com.x.AAlphaTest",))
        self.assertFalse(ok)
        self.assertTrue(lines[-1].startswith("GATE FAIL"), lines[-1])


if __name__ == "__main__":
    unittest.main()
