from pathlib import Path
import subprocess
import unittest
from unittest.mock import Mock, patch

from files_launch_observation import ACTIVITY_EVENTS, WINDOW_SAMPLES, activity_timeline, observe_dispatch


class FilesLaunchObservationTest(unittest.TestCase):
    def test_timeline_omits_prior_and_unrelated_events_and_does_not_expose_uris(self):
        console = """
1700000000.028  100  200 I am_resume_activity: [0,41,9,com.android.documentsui/.files.FilesActivity]
1700000001.028  100  200 I am_create_activity: [0,42,9,other.Host/.Activity,android.intent.action.MAIN]
1700000001.039  100  200 I am_create_activity: [0,43,9,com.android.documentsui/.picker.PickActivity,android.intent.action.OPEN_DOCUMENT_TREE,content://synthetic/fixture]
1700000001.040  100  200 I am_resume_activity: [0,43,9,com.android.documentsui/.picker.PickActivity]
1700000002.029  100  200 I am_resume_activity: [0,44,9,app.pristinepage.debug/.ResultHost]
"""
        self.assertEqual([
            {"epoch": "1700000001.039", "event": "am_create_activity", "package": "files", "openDocumentTree": True},
            {"epoch": "1700000001.040", "event": "am_resume_activity", "package": "files", "openDocumentTree": False},
            {"epoch": "1700000002.029", "event": "am_resume_activity", "package": "host", "openDocumentTree": False},
        ], activity_timeline(console, 1700000001))

    def test_window_timeout_preserves_the_dispatch_result_and_reads_activity_events(self):
        def command(args, *, capture_output, timeout):
            self.assertEqual(args[:4], ["adb", "-s", "emulator-5556", "shell"])
            self.assertTrue(capture_output)
            if args[-1] == WINDOW_SAMPLES:
                raise subprocess.TimeoutExpired(args, timeout)
            self.assertEqual(args[-1], ACTIVITY_EVENTS)
            return subprocess.CompletedProcess(args, 0, b"", b"")

        run = Mock()
        run.path.return_value = Path("picker-platform-observation.json")
        with patch("files_launch_observation.subprocess.run", side_effect=command):
            result = observe_dispatch("adb", "emulator-5556", run, Mock(return_value="1700000001\n"),
                                      lambda: "terminal result")
        self.assertEqual("terminal result", result)
        run.save.assert_called_once_with(run.path.return_value, {
            "windowProbeFailure": "TimeoutExpired", "activityProbeExit": 0, "activityEvents": [],
        }, durable=True)
