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


if __name__ == "__main__":
    unittest.main()
