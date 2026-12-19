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
