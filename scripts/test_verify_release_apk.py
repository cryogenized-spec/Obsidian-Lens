"""Executable regression tests for release gates; no Android hardware required."""
import tempfile
import unittest
import zipfile
from pathlib import Path
from unittest.mock import patch
from contextlib import redirect_stdout, redirect_stderr
import io
import verify_release_apk as verifier


class ReleaseGateTests(unittest.TestCase):
    def test_ordinary_zip_is_not_apk(self):
        with tempfile.TemporaryDirectory() as tmp:
            file = Path(tmp) / "not_an_apk.zip"
            with zipfile.ZipFile(file, "w") as archive:
                archive.writestr("readme.txt", "ordinary archive")
            with patch.object(verifier, "find_sdk_tool", return_value=None):
                with redirect_stdout(io.StringIO()), redirect_stderr(io.StringIO()):
                    self.assertEqual(verifier.verify_apk(str(file), "libre", 12, None), 1)

    def test_missing_sdk_tools_fail_closed(self):
        failures = []
        with patch.object(verifier, "find_sdk_tool", return_value=None):
            verifier.run_apkanalyzer_and_apksigner("unused.apk", "libre", failures)
        self.assertTrue(any("APKANALYZER REQUIRED" in f for f in failures))
        self.assertTrue(any("APKSIGNER REQUIRED" in f for f in failures))


if __name__ == "__main__":
    unittest.main()
