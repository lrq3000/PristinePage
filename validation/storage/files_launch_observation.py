"""Observe the API 28 Files launch independently of instrumentation accessibility."""

from concurrent.futures import ThreadPoolExecutor
import re
import subprocess


# Project only display state and the foreground class. The guest does not return
# unrelated activity names, chooser paths, or other applications' windows.
WINDOW_SAMPLES = """
for sample in 1 2 3 4 5 6; do
    printf 'sample %s %s\\n' "$sample" "$(cat /proc/uptime | cut -d' ' -f1)"
    dumpsys power | grep -E '^  m(Wakefulness|Interactive)='
    dumpsys window windows | awk '
        /mCurrentFocus=/ || /mFocusedApp=/ {
            subject = /mCurrentFocus=/ ? "window" : "app"
            if ($0 ~ /com[.]android[.]documentsui\\//) state = "files"
            else if ($0 ~ /app[.]pristinepage[.]debug\\//) state = "host"
            else if ($0 ~ /=null/) state = "none"
            else state = "other"
            print subject "=" state
        }'
    sleep 1
done
"""

ACTIVITY_EVENTS = (
    "set -o pipefail; logcat -b events -d -t 300 -v epoch -s "
    "am_create_activity:I am_resume_activity:I am_new_intent:I am_finish_activity:I am_pause_activity:I "
    "| grep -E 'com[.]android[.]documentsui/|app[.]pristinepage[.]debug/'"
)
EVENT_ROW = re.compile(
    r"^\s*(\d+\.\d+)\s+\d+\s+\d+\s+I\s+(am_[a-z_]+):\s+\[([^\]\r\n]*)\]$"
)


def activity_timeline(output, started_at):
    events = []
    for row in output.splitlines():
        match = EVENT_ROW.fullmatch(row)
        if not match or float(match[1]) < started_at:
            continue
        fields = match[3].split(",")
        component = next((item for item in fields if item.startswith(
            ("app.pristinepage.debug/", "com.android.documentsui/"))), None)
        if component is None:
            continue
        package = "host" if component.startswith("app.") else "files"
        events.append({"epoch": match[1], "event": match[2], "package": package,
                       "openDocumentTree": "android.intent.action.OPEN_DOCUMENT_TREE" in fields})
    return events


def observe_dispatch(adb_executable, serial, run, adb, dispatch):
    """Wrap one already-admitted instrumentation dispatch, with one bounded read-only observer."""
    # Use the same checked ADB transport but keep the concurrent observer out of
    # the synchronous runner's shared transcript and command numbering.
    if re.fullmatch(r"emulator-[1-9][0-9]{3,5}", serial) is None:
        raise ValueError("The Files observer requires the verified emulator serial")
    started_at = int(adb("shell", "date", "+%s", timeout=8).strip())
    command = [str(adb_executable), "-s", serial, "shell", WINDOW_SAMPLES]
    with ThreadPoolExecutor(max_workers=1) as pool:
        observation = pool.submit(subprocess.run, command, capture_output=True, timeout=18)
        try:
            return dispatch()
        finally:
            # A failed read-only probe must not discard a terminal instrumentation
            # result or change whether its process can be reconciled.
            report = {}
            try:
                samples = observation.result()
                report["windowProbeExit"] = samples.returncode
                report["windowSamples"] = samples.stdout.decode("ascii", errors="replace").splitlines()[:40]
            except (OSError, subprocess.TimeoutExpired) as failure:
                report["windowProbeFailure"] = type(failure).__name__
            try:
                result = subprocess.run([str(adb_executable), "-s", serial, "shell", ACTIVITY_EVENTS],
                                        capture_output=True, timeout=12)
                report["activityProbeExit"] = result.returncode
                report["activityEvents"] = activity_timeline(result.stdout.decode("utf8", errors="replace"), started_at)
            except (OSError, subprocess.TimeoutExpired) as failure:
                report["activityProbeFailure"] = type(failure).__name__
            run.save(run.path("picker-platform-observation.json"), report, durable=True)
