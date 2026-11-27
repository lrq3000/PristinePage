"""Temporarily isolate the unrelated test-only DocumentsUI fixture provider."""
from contextlib import contextmanager
import re

from run_library_folder_picker_ldplayer import TEST, need


PROVIDER = "app.pristinepage.testing.SyntheticDocumentsProvider"
COMPONENT = f"{TEST}/{PROVIDER}"


def component_setting(raw):
    error = "The test fixture provider's user-0 component setting is uncertain"
    headers = list(re.finditer(r"(?m)^  Package \[([^\]\n]+)\] \([^\n]+\):\n", raw))
    need(len(raw) <= 512 * 1024 and [h[1] for h in headers] == [TEST], error)
    detail = re.split(r"(?m)^[^ \n]\S*[^\n]*:$", raw[headers[0].end():], maxsplit=1)[0]
    users = list(re.finditer(r"(?m)^    User ([0-9]+): (.+)$", detail))
    primary = [i for i, row in enumerate(users) if row[1] == "0"]
    need(len(primary) == 1, error)
    index = primary[0]
    need({"installed=true", "hidden=false", "suspended=false", "enabled=0"} <= set(users[index][2].split()), error)
    end = users[index + 1].start() if index + 1 < len(users) else len(detail)
    found, seen, section = [], set(), None
    for line in detail[users[index].end():end].splitlines():
        match = re.fullmatch(r"      (enabled|disabled)Components:", line)
        if match:
            section = match[1]
            need(section not in seen, error)
            seen.add(section)
        elif re.fullmatch(r"        [^\s]+", line):
            if line.strip() == PROVIDER:
                need(section is not None, error)
                found.append(section)
        elif line.strip():
            section = None
    need(len(found) <= 1, error)
    return found[0] if found else "default"


@contextmanager
def fixture_provider_disabled(adb, require_target, require_quiet, checkpoint):
    """Do not change process admission; remove only the independently identified source of the stray process."""
    def current():
        return component_setting(adb("shell", "dumpsys", "-t", "10", "package", TEST))

    def change(verb, expected):
        adb("shell", "cmd", "package", verb, "--user", "0", COMPONENT, timeout=15)
        need(current() == expected, f"Could not independently confirm the fixture provider's {expected} state")

    require_target()
    require_quiet()
    need(current() == "default", "Do not replace a preexisting override for the fixture provider")
    checkpoint("original-default")
    primary, disabled = None, False
    try:
        checkpoint("disable-unconfirmed")
        change("disable", "disabled")
        disabled = True
        checkpoint("disabled")
        require_target()
        require_quiet()
        yield
    except BaseException as failure:
        primary = failure
        raise
    finally:
        try:
            require_target()
            observed = current()
            if observed == "disabled":
                checkpoint("restore-unconfirmed")
                change("default-state", "default")
            else:
                need(observed == "default" and disabled, "The fixture component override changed or its first command may still be landing")
            checkpoint("restored-default")
        except Exception as restoration:
            checkpoint("restore-unverified")
            if primary is None:
                raise
            primary.add_note(f"Fixture provider restoration unverified: {restoration}")
