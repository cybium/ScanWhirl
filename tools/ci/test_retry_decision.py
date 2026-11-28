"""Control cases for tools/ci/retry_decision.py: the 429 retry must never mask a test result.

Run: python3 tools/ci/test_retry_decision.py
"""
import os
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import retry_decision as rd  # noqa: E402

RESOLUTION_429 = """\
> Task :app:testDebugUnitTest FAILED

FAILURE: Build failed with an exception.

* What went wrong:
Execution failed for task ':app:testDebugUnitTest'.
> Could not resolve all files for configuration ':app:debugUnitTestRuntimeClasspath'.
   > Failed to transform nativeruntime-dist-compat-1.0.16.jar
      > Could not download nativeruntime-dist-compat-1.0.16.jar
         > Could not GET 'https://repo.maven.apache.org/maven2/x/nativeruntime-dist-compat-1.0.16.jar'.
            > Received status code 429 from server: Too Many Requests
"""

TEST_FAILURE_429 = """\
AuthenticationTest > loginLockedOut FAILED
    java.lang.AssertionError: expected status 429 Too Many Requests but was 200
        at com.scanwhirl.app.net.AuthenticationTest.loginLockedOut(AuthenticationTest.kt:41)

FAILURE: Build failed with an exception.
"""

COMPILE_ERROR = """\
e: file:///src/Foo.kt:3:1 unresolved reference: bar
FAILURE: Build failed with an exception.
"""


class Base(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.addCleanup(self.dir.cleanup)
        self.xml_dir = os.path.join(self.dir.name, "results")
        os.makedirs(self.xml_dir)

    def with_results(self, n=1):
        for i in range(n):
            with open(os.path.join(self.xml_dir, "TEST-com.x.C%dTest.xml" % i), "w") as fh:
                fh.write('<testsuite name="com.x.C%dTest" tests="1" failures="0" errors="0"/>' % i)

    def decide(self, log, no_retry=False):
        return rd.decide(log, self.xml_dir, no_retry)


class TestRetryDecision(Base):
    def test_pre_test_resolution_429_is_retried(self):
        retry, reason = self.decide(RESOLUTION_429)
        self.assertTrue(retry, reason)
        self.assertIn("throttled", reason)

    def test_test_failure_mentioning_too_many_requests_is_not_retried(self):
        # the test produced an XML, so the phase gate alone must stop the retry
        self.with_results(1)
        retry, reason = self.decide(TEST_FAILURE_429)
        self.assertFalse(retry, reason)
        self.assertIn("test result XML", reason)

    def test_resolution_429_after_some_tests_ran_is_not_retried(self):
        self.with_results(3)
        retry, reason = self.decide(RESOLUTION_429)
        self.assertFalse(retry, reason)
        self.assertIn("test result XML", reason)

    def test_no_gradle_banner_is_not_retried(self):
        # a test's own stdout could contain the phrase; without Gradle's failure banner it is not a
        # dependency resolution failure
        retry, reason = self.decide("Could not GET 'x' 429 Too Many Requests\n")
        self.assertFalse(retry, reason)
        self.assertIn("banner", reason)

    def test_no_retry_flag_wins(self):
        retry, reason = self.decide(RESOLUTION_429, no_retry=True)
        self.assertFalse(retry, reason)
        self.assertIn("no-retry", reason)

    def test_compile_error_is_not_retried(self):
        retry, reason = self.decide(COMPILE_ERROR)
        self.assertFalse(retry, reason)

    def test_resolution_failure_without_throttle_is_not_retried(self):
        text = RESOLUTION_429.replace("429", "500").replace("Too Many Requests", "Internal Server Error")
        retry, reason = self.decide(text)
        self.assertFalse(retry, reason)

    def test_cli_exit_codes(self):
        log = os.path.join(self.dir.name, "tests.log")
        with open(log, "w") as fh:
            fh.write(RESOLUTION_429)
        self.assertEqual(rd.main(["--log", log, "--xml-dir", self.xml_dir,
                                  "--no-retry-flag", os.path.join(self.dir.name, "absent")]), 0)
        self.with_results(1)
        self.assertEqual(rd.main(["--log", log, "--xml-dir", self.xml_dir,
                                  "--no-retry-flag", os.path.join(self.dir.name, "absent")]), 1)


if __name__ == "__main__":
    unittest.main()
