"""Zero-dependency Python smoke tests for SkyPilot/MCP instant commands.

Run with: python3 -m unittest discover -s tests -v
"""
import os
import sys
import unittest

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
if ROOT not in sys.path:
    sys.path.insert(0, ROOT)

import android_mcp  # noqa: E402
import brain_bridge  # noqa: E402


class InstantCommandSmokeTest(unittest.TestCase):
    def test_existing_instant_commands(self):
        self.assertEqual(android_mcp.instant_parse("scroll down")["action"], "scroll_down")
        self.assertEqual(android_mcp.instant_parse("go back")["action"], "back")
        got = android_mcp.instant_parse("tap Settings")
        self.assertEqual(got["action"], "tap_text")
        self.assertEqual(got["params"]["text"], "Settings")
        self.assertIsNone(android_mcp.instant_parse("tell me a joke"))

    def test_hinglish_and_phonetic_aliases(self):
        cases = [
            ("tab Settings", "tap_text", {"text": "Settings"}),
            ("top Subscribe", "tap_text", {"text": "Subscribe"}),
            ("clik Settings", "tap_text", {"text": "Settings"}),
            ("dabao Settings", "tap_text", {"text": "Settings"}),
            ("टैप Settings", "tap_text", {"text": "Settings"}),
            ("niche", "scroll_down", {}),
            ("neeche", "scroll_down", {}),
            ("स्क्रॉल डाउन", "scroll_down", {}),
            ("upar", "scroll_up", {}),
            ("oopar", "scroll_up", {}),
            ("ऊपर", "scroll_up", {}),
            ("wapas", "back", {}),
            ("vapas", "back", {}),
            ("बैक", "back", {}),
            ("hom", "home", {}),
            ("ohm", "home", {}),
            ("होम", "home", {}),
            ("recent", "recents", {}),
            ("रीसेंट", "recents", {}),
            ("reed screen", "read_screen", {}),
            ("screen padho", "read_screen", {}),
            ("रीड स्क्रीन", "read_screen", {}),
            ("likho hello", "type_text", {"text": "hello"}),
            ("taip hello", "type_text", {"text": "hello"}),
            ("टाइप hello", "type_text", {"text": "hello"}),
        ]
        for phrase, action, params in cases:
            with self.subTest(phrase=phrase):
                got = android_mcp.instant_parse(phrase)
                self.assertIsNotNone(got, f"did not parse: {phrase!r}")
                self.assertEqual(got["action"], action)
                self.assertEqual(got["params"], params)

    def test_screenshot_instant_aliases(self):
        for phrase in (
            "screenshot",
            "Screenshot",
            "take screenshot",
            "take a screenshot",
            "screenshot maro",
            "screenshot maaro",
            "screenshot lo",
            "स्क्रीनशॉट",
            "please screenshot",
        ):
            with self.subTest(phrase=phrase):
                got = android_mcp.instant_parse(phrase)
                self.assertIsNotNone(got, f"did not parse: {phrase!r}")
                self.assertEqual(got["action"], "screenshot")
                self.assertEqual(got["params"], {})

    def test_open_app_instant_commands(self):
        cases = [
            ("open Chrome", "Chrome"),
            ("launch Settings", "Settings"),
            ("Open the app Maps", "Maps"),
            ("YouTube kholo", "YouTube"),
            ("Spotify open karo", "Spotify"),
            ("Settings khol do", "Settings"),
            ("पेमेंट खोलो", "पेमेंट"),
        ]
        for phrase, app in cases:
            with self.subTest(phrase=phrase):
                got = android_mcp.instant_parse(phrase)
                self.assertIsNotNone(got, f"did not parse: {phrase!r}")
                self.assertEqual(got["action"], "open_app")
                self.assertEqual(got["params"], {"app": app})
        # Existing special case must still win over open_app.
        self.assertEqual(android_mcp.instant_parse("open recents")["action"], "recents")

    def test_dictation_start_stop_and_append_parsing(self):
        for phrase in ("type", "start typing", "likho", "taip", "टाइप"):
            with self.subTest(phrase=phrase):
                self.assertTrue(android_mcp.dictation_start(phrase))
                parsed = android_mcp.instant_parse(phrase)
                self.assertIsNotNone(parsed)
                self.assertEqual(parsed["action"], "start_dictation")
                self.assertEqual(parsed["params"], {})
        # Words after the trigger still type immediately and enter sticky mode.
        cases = [
            ("type hello world", "hello world"),
            ("start typing hi there", "hi there"),
            ("likho नमस्ते दोस्त", "नमस्ते दोस्त"),
        ]
        for phrase, text in cases:
            with self.subTest(phrase=phrase):
                self.assertTrue(android_mcp.dictation_start(phrase))
                parsed = android_mcp.instant_parse(phrase)
                self.assertIsNotNone(parsed)
                self.assertEqual(parsed["action"], "type_text")
                self.assertEqual(parsed["params"], {"text": text})
        # Subsequent raw dictation must not be mistaken for an instant command
        # unless it is the explicit stop phrase.
        self.assertIsNone(android_mcp.instant_parse("meeting moved to five"))
        for phrase in ("stop typing", "band karo", "typing band karo", "बंद करो"):
            with self.subTest(phrase=phrase):
                self.assertTrue(android_mcp.dictation_stop(phrase))
                self.assertFalse(android_mcp.dictation_start(phrase))
                parsed = android_mcp.instant_parse(phrase)
                self.assertIsNotNone(parsed)
                self.assertEqual(parsed["action"], "stop_dictation")
                self.assertEqual(parsed["params"], {})
        self.assertFalse(android_mcp.dictation_start("scroll down"))
        self.assertFalse(android_mcp.dictation_stop("hello"))

    def test_brain_bridge_open_app_and_dictation_execute(self):
        class FakePhone:
            def __init__(self):
                self.calls = []

            def command(self, body):
                self.calls.append(body)
                return {"ok": True, "action": body.get("action")}

        phone = FakePhone()
        out = brain_bridge.execute(phone, {"action": "open_app", "params": {"app": "Chrome"}})
        self.assertTrue(out["ok"])
        self.assertEqual(phone.calls[-1]["action"], "open_app")
        self.assertEqual(phone.calls[-1]["app"], "Chrome")

        before = len(phone.calls)
        out = brain_bridge.execute(phone, {"action": "start_dictation", "params": {}})
        self.assertTrue(out["ok"])
        self.assertEqual(out["mode"], "dictation")
        self.assertEqual(len(phone.calls), before)

    def test_new_actions_wait_press_enter_long_press(self):
        class FakePhone:
            def __init__(self):
                self.calls = []

            def command(self, body):
                self.calls.append(body)
                return {"ok": True, "action": body.get("action")}

        phone = FakePhone()
        out = brain_bridge.execute(phone, {"action": "wait", "params": {"ms": 99999}})
        self.assertTrue(out["ok"])
        self.assertEqual(phone.calls[-1]["ms"], 4000)
        out = brain_bridge.execute(phone, {"action": "press_enter", "params": {}})
        self.assertTrue(out["ok"])
        self.assertEqual(phone.calls[-1]["action"], "press_enter")
        out = brain_bridge.execute(phone, {"action": "long_press", "params": {"x": 10, "y": 20}})
        self.assertTrue(out["ok"])
        self.assertEqual(phone.calls[-1]["action"], "long_press")
        self.assertEqual(phone.calls[-1]["x"], 10)
        self.assertIn("press_enter", android_mcp.ACTIONS)
        self.assertIn("wait", android_mcp.ACTIONS)

    def test_risky_hinglish_tap_still_gated(self):
        got = android_mcp.instant_parse("tab pay")
        self.assertIsNotNone(got)
        self.assertEqual(got["action"], "tap_text")
        self.assertEqual(got["params"]["text"], "pay")
        self.assertIsNotNone(brain_bridge.risk_reason(got["action"], got["params"]["text"]))

    def test_safety_gate_rules_unchanged(self):
        self.assertIsNotNone(brain_bridge.risk_reason("tap_text", "Delete account"))
        self.assertIsNotNone(brain_bridge.risk_reason("tap_text", "Pay now"))
        self.assertIsNotNone(brain_bridge.risk_reason("type_text", "my password"))
        self.assertIsNone(brain_bridge.risk_reason("tap_text", "Settings"))
        self.assertIsNone(brain_bridge.risk_reason("read_screen", "password"))


    def test_number_overlay_instant_commands(self):
        cases = [
            ("show numbers", "show_numbers", {}),
            ("number dikhao", "show_numbers", {}),
            ("numbers dikhao", "show_numbers", {}),
            ("hide numbers", "hide_numbers", {}),
            ("numbers hatao", "hide_numbers", {}),
            ("tap 5", "tap_number", {"number": 5}),
            ("click 3", "tap_number", {"number": 3}),
            ("5 dabao", "tap_number", {"number": 5}),
            ("#12 dabao", "tap_number", {"number": 12}),
        ]
        for phrase, action, params in cases:
            with self.subTest(phrase=phrase):
                got = android_mcp.instant_parse(phrase)
                self.assertIsNotNone(got, f"did not parse: {phrase!r}")
                self.assertEqual(got["action"], action)
                self.assertEqual(got["params"], params)

    def test_device_control_instant_commands(self):
        cases = [
            ("volume up", "volume_up", {}),
            ("volume down", "volume_down", {}),
            ("mute", "mute", {}),
            ("flashlight on", "flashlight_on", {}),
            ("torch off", "flashlight_off", {}),
            ("notifications", "notifications", {}),
            ("open notifications", "notifications", {}),
            ("scroll until find Settings", "scroll_until_found", {"text": "Settings"}),
            ("find Settings scrolling", "scroll_until_found", {"text": "Settings"}),
            ("Settings tak scroll karo", "scroll_until_found", {"text": "Settings"}),
        ]
        for phrase, action, params in cases:
            with self.subTest(phrase=phrase):
                got = android_mcp.instant_parse(phrase)
                self.assertIsNotNone(got, f"did not parse: {phrase!r}")
                self.assertEqual(got["action"], action)
                self.assertEqual(got["params"], params)
        for action in (
            "tap_number", "scroll_until_found", "show_numbers", "hide_numbers",
            "notifications", "volume_up", "volume_down", "mute",
            "flashlight_on", "flashlight_off",
        ):
            self.assertIn(action, android_mcp.ACTIONS)

    def test_new_actions_execute_and_validate(self):
        class FakePhone:
            def __init__(self):
                self.calls = []

            def command(self, body):
                self.calls.append(body)
                return {"ok": True, "action": body.get("action")}

        phone = FakePhone()
        out = brain_bridge.execute(phone, {"action": "tap_number", "params": {"number": 4}})
        self.assertTrue(out["ok"])
        self.assertEqual(phone.calls[-1]["number"], 4)
        out = brain_bridge.execute(phone, {"action": "scroll_until_found",
                                           "params": {"text": "Settings"}})
        self.assertTrue(out["ok"])
        self.assertEqual(phone.calls[-1]["text"], "Settings")
        out = brain_bridge.execute(phone, {"action": "tap_number", "params": {"number": 0}})
        self.assertFalse(out["ok"])
        out = brain_bridge.execute(phone, {"action": "scroll_until_found", "params": {"text": ""}})
        self.assertFalse(out["ok"])
        for action in ("volume_up", "mute", "flashlight_on"):
            out = brain_bridge.execute(phone, {"action": action, "params": {}})
            self.assertTrue(out["ok"])
            self.assertEqual(phone.calls[-1]["action"], action)

    def test_hinglish_risky_terms(self):
        for text in ("paise", "bhugtan", "Pay now", "transfer", "OTP", "PIN",
                     "delete", "hatao", "bhejo"):
            with self.subTest(text=text):
                self.assertIsNotNone(brain_bridge.risk_reason("tap_text", text))

    def test_version_080(self):
        self.assertEqual(android_mcp.VERSION, "0.8.0")
        self.assertEqual(brain_bridge.VERSION, "0.8.0")


if __name__ == "__main__":
    unittest.main()
