"""Control cases for tools/ci/gate_verdict.py: every known false-green path must FAIL.

Run: python3 -m unittest tools/ci/test_gate_verdict.py   (also runs as the first CI step)
"""
import os
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import gate_verdict as gv  # noqa: E402

PASS_XML = '<testsuite name="com.x.ATest" tests="3" skipped="0" failures="0" errors="0"><testcase classname="com.x.ATest" name="a"/></testsuite>'
FAIL_XML = ('<testsuite name="com.x.BTest" tests="2" skipped="0" failures="1" errors="0">'
            '<testcase classname="com.x.BTest" name="b"><failure message="boom">x</failure></testcase></testsuite>')
SKIP_XML = '<testsuite name="com.x.CTest" tests="1" skipped="1" failures="0" errors="0"/>'


class Base(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.addCleanup(self.dir.cleanup)

    def file(self, name, text):
        p = os.path.join(self.dir.name, name)
        with open(p, "w", encoding="utf-8") as fh:
            fh.write(text)
        return p

    def verdict(self, **kw):
        args = dict(tests_outcome="success", lint_required=False, lint_outcome="skipped",
                    xml_paths=[self.file("a.xml", PASS_XML)], lint_report=None,
                    filtered=False, min_full_tests=0)
        args.update(kw)
        return gv.test_verdict(**args)


class TestGate(Base):
    def test_clean_pass_without_lint(self):
        ok, lines = self.verdict()
        self.assertTrue(ok, lines)
        self.assertTrue(lines[-1].startswith("GATE PASS tests=3 failures=0 skipped=0 lint=[skipped]"))

    def test_clean_pass_with_required_lint(self):
        rep = self.file("lint.txt", "No issues\n0 errors, 528 warnings")
        ok, lines = self.verdict(lint_required=True, lint_outcome="success", lint_report=rep)
        self.assertTrue(ok, lines)

    # --- control cases: each must FAIL ---
    def test_passing_xml_but_gradle_failed(self):
        ok, lines = self.verdict(tests_outcome="failure")
        self.assertFalse(ok)
        self.assertTrue(lines[-1].startswith("GATE FAIL"))

    def test_tests_cancelled_or_missing_outcome(self):
        for outcome in ("cancelled", "", "skipped"):
            ok, _ = self.verdict(tests_outcome=outcome)
            self.assertFalse(ok, outcome)

    def test_no_xml(self):
        ok, _ = self.verdict(xml_paths=[])
        self.assertFalse(ok)

    def test_failed_test(self):
        ok, lines = self.verdict(xml_paths=[self.file("a.xml", PASS_XML), self.file("b.xml", FAIL_XML)])
        self.assertFalse(ok)
        self.assertTrue(any(l.startswith("FAIL BTest > b") for l in lines))

    def test_skipped_test(self):
        ok, _ = self.verdict(xml_paths=[self.file("c.xml", SKIP_XML)])
        self.assertFalse(ok)

    def test_unreadable_xml(self):
        ok, _ = self.verdict(xml_paths=[self.file("a.xml", PASS_XML), self.file("t.xml", "<testsuite tests=")])
        self.assertFalse(ok)

    def test_lint_required_but_report_missing(self):
        ok, lines = self.verdict(lint_required=True, lint_outcome="success", lint_report=None)
        self.assertFalse(ok)
        self.assertIn("lint=[missing report]", lines[-1])

    def test_lint_step_failed_with_clean_old_report(self):
        rep = self.file("lint.txt", "0 errors, 1 warnings")
        ok, _ = self.verdict(lint_required=True, lint_outcome="failure", lint_report=rep)
        self.assertFalse(ok)

    def test_lint_errors(self):
        rep = self.file("lint.txt", "/w/app/src/main/A.kt:3: Error: WrongConstant [WrongConstant]\n  x\n1 errors, 0 warnings")
        ok, lines = self.verdict(lint_required=True, lint_outcome="success", lint_report=rep)
        self.assertFalse(ok)
        self.assertTrue(any(l.startswith("LINT main/A.kt") for l in lines))

    def test_full_suite_below_floor(self):
        ok, _ = self.verdict(min_full_tests=1800)
        self.assertFalse(ok)

    # --- targeted (filtered) runs: PASS/FAIL, but never a GATE -----------------
    def test_filtered_run_prints_targeted_pass_never_gate_pass(self):
        ok, lines = self.verdict(filtered=True, targeted_ref=True, xml_paths=[self.file("a.xml", PASS_XML)])
        self.assertTrue(ok, lines)
        self.assertTrue(lines[-1].startswith("TARGETED PASS tests=3"), lines[-1])
        self.assertFalse(any(l.startswith("GATE ") for l in lines), lines)

    def test_filtered_run_ignores_the_full_suite_floor(self):
        # a subset is smaller than the floor by definition; that is not a failure for a targeted run
        ok, lines = self.verdict(filtered=True, targeted_ref=True, min_full_tests=3800)
        self.assertTrue(ok, lines)
        self.assertTrue(lines[-1].startswith("TARGETED PASS"), lines[-1])

    def test_filtered_run_with_a_failure_prints_targeted_fail(self):
        ok, lines = self.verdict(filtered=True, targeted_ref=True,
                                 xml_paths=[self.file("a.xml", PASS_XML), self.file("b.xml", FAIL_XML)])
        self.assertFalse(ok)
        self.assertTrue(lines[-1].startswith("TARGETED FAIL tests=5 failures=1"), lines[-1])
        self.assertFalse(any(l.startswith("GATE ") for l in lines), lines)

    def test_filter_on_a_full_gate_ref_is_a_hard_fail(self):
        # control: .ci/test-filter.txt on a ref that is not a -t ref can never be TARGETED PASS
        ok, lines = self.verdict(filtered=True, targeted_ref=False)
        self.assertFalse(ok)
        self.assertTrue(lines[-1].startswith("GATE FAIL"), lines[-1])
        self.assertTrue(any("filtered run on a full-gate branch" in l for l in lines), lines)
        self.assertFalse(any(l.startswith("TARGETED ") for l in lines), lines)

    def test_default_targeted_ref_is_fail_closed(self):
        # a caller that forgets the ref gets GATE semantics, not a silent targeted subset
        ok, lines = self.verdict(filtered=True)
        self.assertFalse(ok)
        self.assertTrue(lines[-1].startswith("GATE FAIL"), lines[-1])

    def test_main_binds_targeted_mode_to_shard_filtered(self):
        # end-to-end through main(): SHARD_FILTERED=0 + a filter file must FAIL as a full gate
        import contextlib
        import io
        import os
        cwd = os.getcwd()
        tmp = self.dir.name
        d = os.path.join(tmp, "app", "build", "test-results", "testDebugUnitTest")
        os.makedirs(d)
        with open(os.path.join(d, "TEST-a.xml"), "w") as fh:
            fh.write('<testsuite name="com.x.ATest" tests="3900" skipped="0" failures="0" errors="0"/>')
        os.makedirs(os.path.join(tmp, ".ci"))
        with open(os.path.join(tmp, ".ci", "test-filter.txt"), "w") as fh:
            fh.write("com.x.ATest\n")
        env = {k: os.environ.get(k) for k in ("MIN_FULL_TESTS", "TESTS_OUTCOME", "SHARD_FILTERED")}
        os.environ["TESTS_OUTCOME"] = "success"
        os.environ["MIN_FULL_TESTS"] = "3800"
        os.environ["SHARD_FILTERED"] = "0"
        try:
            os.chdir(tmp)
            with contextlib.redirect_stdout(io.StringIO()):
                code = gv.main(["gate_verdict.py", "test"])
            self.assertEqual(code, 1)
            txt = open("gate-result.txt", encoding="utf-8").read()
            self.assertIn("filtered run on a full-gate branch", txt)
            self.assertFalse(any(l.startswith("TARGETED PASS") for l in txt.splitlines()))
        finally:
            os.chdir(cwd)
            for k, v in env.items():
                if v is None:
                    os.environ.pop(k, None)
                else:
                    os.environ[k] = v

    def test_default_floor_is_3800(self):
        # control for the main() default: 2000 passing tests must NOT pass without MIN_FULL_TESTS
        import contextlib
        import io
        import os
        cwd = os.getcwd()
        tmp = self.dir.name
        os.makedirs(os.path.join(tmp, "app", "build", "test-results", "testDebugUnitTest"))
        with open(os.path.join(tmp, "app", "build", "test-results", "testDebugUnitTest", "TEST-a.xml"), "w") as fh:
            fh.write('<testsuite name="com.x.ATest" tests="2000" skipped="0" failures="0" errors="0"/>')
        saved = {k: os.environ.pop(k, None) for k in ("MIN_FULL_TESTS", "TESTS_OUTCOME")}
        os.environ["TESTS_OUTCOME"] = "success"
        try:
            os.chdir(tmp)
            with contextlib.redirect_stdout(io.StringIO()):
                code = gv.main(["gate_verdict.py", "test"])
            self.assertEqual(code, 1, "2000 tests must be below the 3800 default floor")
            txt = open("gate-result.txt", encoding="utf-8").read()
            self.assertIn("< floor 3800", txt)
        finally:
            os.chdir(cwd)
            for k, v in saved.items():
                if v is not None:
                    os.environ[k] = v
                else:
                    os.environ.pop(k, None)


class TestRelease(Base):
    def outputs(self):
        return [self.file("app-release.apk", "x")], [self.file("app-release.aab", "y")]

    def test_clean_release(self):
        apks, aabs = self.outputs()
        ok, lines = gv.release_verdict("success", "BUILD SUCCESSFUL", "", apks, aabs)
        self.assertTrue(ok, lines)
        self.assertEqual(lines[-1], "RELEASE PASS")

    def test_gradle_failed_but_outputs_exist(self):
        apks, aabs = self.outputs()
        ok, lines = gv.release_verdict("failure", "BUILD FAILED", "", apks, aabs)
        self.assertFalse(ok)
        self.assertEqual(lines[-1], "RELEASE FAIL")

    def test_missing_aab(self):
        apks, _ = self.outputs()
        ok, _ = gv.release_verdict("success", "BUILD SUCCESSFUL", "", apks, [])
        self.assertFalse(ok)

    def test_missing_rules(self):
        apks, aabs = self.outputs()
        ok, _ = gv.release_verdict("success", "BUILD SUCCESSFUL", "-dontwarn com.foo.Bar\n", apks, aabs)
        self.assertFalse(ok)

    def test_r8_error_line(self):
        apks, aabs = self.outputs()
        ok, _ = gv.release_verdict("success", "ERROR: R8: Missing class com.foo.Bar", "", apks, aabs)
        self.assertFalse(ok)

    def test_no_log(self):
        apks, aabs = self.outputs()
        ok, _ = gv.release_verdict("success", "", "", apks, aabs)
        self.assertFalse(ok)


if __name__ == "__main__":
    unittest.main()
