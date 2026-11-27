import unittest

from settings_move_fixture_provider import COMPONENT, PROVIDER, TEST, component_setting, fixture_provider_disabled


def dump(primary="", secondary="", *, package=TEST, user=0, state=0):
    return (f"Packages:\n  Package [{package}] (abc):\n    userId=10061\n"
            f"    User {user}: installed=true hidden=false suspended=false enabled={state}\n"
            f"{primary}    User 10: installed=true enabled=0\n{secondary}\nQueries:\n")


class SettingsMoveFixtureProviderTest(unittest.TestCase):
    disabled = f"      disabledComponents:\n        {PROVIDER}\n"
    enabled = f"      enabledComponents:\n        {PROVIDER}\n"

    def test_exact_package_user_component_not_other_hidden_settings(self):
        self.assertEqual("default", component_setting(dump(secondary=self.disabled)))
        self.assertEqual("disabled", component_setting(dump(self.disabled)))
        self.assertEqual("enabled", component_setting(dump(self.enabled)))
        for raw in ("", dump(package="app.pristinepage.debug"), dump(state=2), dump(user=1), dump() + dump(),
                    dump(self.disabled + self.enabled), dump().replace("installed=true", "installed=false")):
            with self.subTest(raw=raw), self.assertRaises(RuntimeError):
                component_setting(raw)

    def test_body_failure_restores_only_the_exact_override(self):
        state, commands, checkpoints = ["default"], [], []

        def adb(*words, **_):
            if words == ("shell", "dumpsys", "-t", "10", "package", TEST):
                return dump("" if state[0] == "default" else self.disabled)
            commands.append(words)
            self.assertEqual(("shell", "cmd", "package"), words[:3])
            self.assertEqual(("--user", "0", COMPONENT), words[4:])
            state[0] = {"disable": "disabled", "default-state": "default"}[words[3]]

        with self.assertRaisesRegex(ValueError, "expected refusal"):
            with fixture_provider_disabled(adb, lambda: None, lambda: None, checkpoints.append):
                self.assertEqual(["disabled"], state)
                raise ValueError("expected refusal")
        self.assertEqual(["default"], state)
        self.assertEqual(["disable", "default-state"], [command[3] for command in commands])
        self.assertEqual(["original-default", "disable-unconfirmed", "disabled", "restore-unconfirmed", "restored-default"], checkpoints)

    def test_timed_out_override_may_still_land(self):
        checkpoints = []

        def adb(*words, **_):
            if words[:3] == ("shell", "cmd", "package"):
                self.assertEqual("disable", words[3])
                raise TimeoutError("No Package Manager response")
            return dump()

        with self.assertRaises(TimeoutError) as caught:
            with fixture_provider_disabled(adb, lambda: None, lambda: None, checkpoints.append):
                self.fail("Do not run a diagnostic or writer with uncertain isolation")
        self.assertEqual(["original-default", "disable-unconfirmed", "restore-unverified"], checkpoints)
        self.assertIn("restoration unverified", caught.exception.__notes__[0])
