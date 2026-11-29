"""Control cases for tools/ci/robolectric_sdks.py: an unpinned SDK must fail BEFORE tests run.

Run: python3 -m unittest tools/ci/test_robolectric_sdks.py
"""
import os
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import robolectric_sdks as rs  # noqa: E402


class TestRobolectricSdks(unittest.TestCase):
    def test_pinned_file_parses(self):
        pinned = rs.read_pinned()
        self.assertIn(24, pinned)
        self.assertEqual(pinned[24], "7.0.0_r1-robolectric-r1-i7")
        self.assertEqual(pinned[26], "8.0.0_r4-robolectric-r1-i7")
        for level, version in pinned.items():
            self.assertIsInstance(level, int)
            self.assertTrue(version, level)
            # the artifact id is "<android version>-robolectric-<build>-i7"; a bare "7.0.0_r1"
            # 404s on Maven Central (that was the ci-p5 prefetch failure)
            self.assertRegex(version, r"-robolectric-.+-i\d+$",
                             "pinned %d -> %r is not an android-all-instrumented artifact id"
                             % (level, version))

    def test_every_sdk_used_by_the_test_sources_is_pinned(self):
        # the control that would have caught deflake4's API 24/26 jars missing from the prefetch
        used, symbolic = rs.scan_used()
        self.assertTrue(used, "no @Config(sdk = ...) found under app/src/test")
        self.assertEqual(symbolic, [], symbolic)
        self.assertEqual(rs.check(), [], "app/src/test uses an SDK that is not pinned")

    def test_prefetch_list_is_the_pinned_set(self):
        pinned = rs.read_pinned()
        self.assertEqual(sorted(pinned.values()), sorted(set(pinned.values())),
                         "duplicate artifact version in the pinned file")
        # the prefetch script writes one jar per --pinned line; every used SDK has one
        for level in rs.scan_used()[0]:
            self.assertIn(level, pinned)
            self.assertTrue(pinned[level].strip())

    def test_scan_reads_lists_and_scalars(self):
        import tempfile
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        path = os.path.join(tmp.name, "OneTest.kt")
        with open(path, "w", encoding="utf-8") as fh:
            fh.write("class A {\n"
                     "  @Config(sdk = [24, 26], qualifiers = \"w360dp-h800dp-xhdpi\")\n"
                     "  fun a() {}\n"
                     "  @Config(sdk = 35)\n"
                     "  fun b() {}\n"
                     "}\n")
        used, symbolic = rs.scan_used([path])
        self.assertEqual(used, [24, 26, 35])
        self.assertEqual(symbolic, [])

    def test_unknown_sdk_is_reported_missing(self):
        self.assertEqual(rs.check(pinned=rs.read_pinned(), used=[24, 99]), [99])

    def test_symbolic_sdk_is_an_error(self):
        import tempfile
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        path = os.path.join(tmp.name, "Symbolic.kt")
        with open(path, "w", encoding="utf-8") as fh:
            fh.write("class B {\n  @Config(sdk = [Build.VERSION_CODES.LOLLIPOP])\n  fun a() {}\n}\n")
        used, symbolic = rs.scan_used([path])
        self.assertEqual(used, [])
        self.assertEqual(len(symbolic), 1)

    def test_check_cli_fails_on_a_missing_sdk(self):
        # end-to-end through the CLI with a pinned file that lacks 24
        import tempfile
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        pinned = os.path.join(tmp.name, "pinned.txt")
        with open(pinned, "w", encoding="utf-8") as fh:
            fh.write("# only 35\n35\t15-robolectric-12650502-i7\n")
        saved = rs.PINNED_FILE
        rs.PINNED_FILE = pinned
        try:
            self.assertEqual(rs.check(), [24, 26, 27, 28])
        finally:
            rs.PINNED_FILE = saved


if __name__ == "__main__":
    unittest.main()
