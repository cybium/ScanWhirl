"""Control cases for tools/ci/resolve_retry.py: only network/resolution failures are retried.

Run: python3 tools/ci/test_resolve_retry.py
"""
import os
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import resolve_retry as rr  # noqa: E402

RESOLUTION_429 = """\
FAILURE: Build failed with an exception.

* What went wrong:
Execution failed for task ':app:ciResolveTestDeps'.
> Could not resolve all files for configuration ':app:debugUnitTestRuntimeClasspath'.
   > Could not GET 'https://repo.maven.apache.org/maven2/x.jar'. Received status code 429 from server: Too Many Requests
"""

RESOLUTION_503 = """\
* What went wrong:
> Could not resolve all files for configuration ':app:debugUnitTestRuntimeClasspath'.
   > Could not download foo-1.0.jar: Received status code 503 from server
"""

TIMEOUT = """\
* What went wrong:
> Could not resolve all files for configuration ':app:debugUnitTestRuntimeClasspath'.
   > Read timed out
"""

COMPILE_ERROR = """\
e: file:///src/app/Foo.kt:3:1 Unresolved reference: bar
FAILURE: Build failed with an exception.
"""

CONFIG_ERROR = """\
FAILURE: Build failed with an exception.

* What went wrong:
A problem occurred evaluating root project 'ScanWhirl'.
> Cannot add task 'ciResolveTestDeps' as a task with that name already exists.
"""

COMPILE_PLUS_NETWORK_WORD = """\
e: file:///src/app/Net.kt:7:9 Unresolved reference: tooManyRequests
// the fixture mentions Could not GET for realism
"""

JAVA_COMPILE_429 = """\
> Task :app:compileDebugJavaWithJavac FAILED
error: cannot find symbol
  symbol:   class TooManyRequests
  // source line: if (status == 429) throw new IOException("Could not resolve retry");
FAILURE: Build failed with an exception.
"""

CONFIG_PORT_429 = """\
FAILURE: Build failed with an exception.

* What went wrong:
A problem occurred configuring project ':app'.
> Could not create task ':app:ciResolveTestDeps' (port 429 in use by the Gradle daemon)
"""

PLUGIN_CLASSPATH_429 = """\
FAILURE: Build failed with an exception.

* What went wrong:
A problem occurred configuring root project 'ScanWhirl'.
> Could not resolve all files for configuration ':classpath'.
   > Could not resolve com.android.tools.build:gradle:8.11.1.
      > Could not GET 'https://repo.maven.apache.org/maven2/com/android/tools/build/gradle/8.11.1/gradle-8.11.1.pom'.
         > Received status code 429 from server: Too Many Requests
"""

VERSION_PATH_429 = """\
* What went wrong:
Execution failed for task ':app:ciResolveTestDeps'.
> Could not resolve all files for configuration ':app:debugUnitTestRuntimeClasspath'.
   > Could not GET 'https://example.invalid/maven2/org/foo/1.429/foo-1.429.pom'.
      > Received status code 404 from server
"""

JAVA_COMPILE_NO_NETWORK = """\
> Task :app:compileDebugJavaWithJavac FAILED
error: cannot find symbol
1 error
FAILURE: Build failed with an exception.
"""


class TestResolveRetry(unittest.TestCase):
    def test_resolution_429_is_retried(self):
        retry, reason = rr.decide(RESOLUTION_429)
        self.assertTrue(retry, reason)

    def test_resolution_503_is_retried(self):
        retry, reason = rr.decide(RESOLUTION_503)
        self.assertTrue(retry, reason)

    def test_timeout_is_retried(self):
        retry, reason = rr.decide(TIMEOUT)
        self.assertTrue(retry, reason)

    def test_compile_error_is_not_retried(self):
        retry, reason = rr.decide(COMPILE_ERROR)
        self.assertFalse(retry, reason)
        self.assertIn("compile", reason)

    def test_configuration_error_is_not_retried(self):
        retry, reason = rr.decide(CONFIG_ERROR)
        self.assertFalse(retry, reason)

    def test_compile_error_wins_over_a_network_phrase(self):
        retry, reason = rr.decide(COMPILE_PLUS_NETWORK_WORD)
        self.assertFalse(retry, reason)

    def test_java_compile_error_with_429_and_could_not_resolve_in_a_source_line(self):
        retry, reason = rr.decide(JAVA_COMPILE_429)
        self.assertFalse(retry, reason)
        self.assertIn("compile", reason)

    def test_java_compile_error_without_network_words(self):
        retry, reason = rr.decide(JAVA_COMPILE_NO_NETWORK)
        self.assertFalse(retry, reason)

    def test_configuration_message_with_port_429_is_not_retried(self):
        retry, reason = rr.decide(CONFIG_PORT_429)
        self.assertFalse(retry, reason)

    def test_bare_429_without_a_resolution_line_is_not_retried(self):
        retry, reason = rr.decide("FAILURE: Build failed with an exception.\n\n> daemon port 429 busy\n")
        self.assertFalse(retry, reason)
        self.assertIn("no dependency-resolution", reason)

    def test_plugin_classpath_429_at_configuration_is_retried(self):
        # Gradle wraps a plugin/classpath throttle in "A problem occurred configuring ..."; it is a
        # network failure, not a configuration error, and must be retried.
        retry, reason = rr.decide(PLUGIN_CLASSPATH_429)
        self.assertTrue(retry, reason)

    def test_version_path_with_429_is_not_retried(self):
        # "/1.429/" is a version, not a throttle; the real status is 404
        retry, reason = rr.decide(VERSION_PATH_429)
        self.assertFalse(retry, reason)

    def test_empty_output_is_not_retried(self):
        retry, reason = rr.decide("")
        self.assertFalse(retry, reason)

    def test_cli_exit_codes(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        log = os.path.join(tmp.name, "resolve.log")
        with open(log, "w") as fh:
            fh.write(RESOLUTION_429)
        self.assertEqual(rr.main(["--log", log]), 0)
        with open(log, "w") as fh:
            fh.write(COMPILE_ERROR)
        self.assertEqual(rr.main(["--log", log]), 1)


if __name__ == "__main__":
    unittest.main()
