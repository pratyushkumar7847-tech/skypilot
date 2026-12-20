"""Zero-dependency Python smoke tests for Stardive/MCP instant commands.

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

    def test_v1_clean_search_query_extractor(self):
        cases = [
            ("YouTube mein jaakar search karo cricket score dikhao", "cricket score"),
            ("Google par weather today search karo", "weather today"),
            ("search karo opencv tutorial", "opencv tutorial"),
            ("kholo python notes dikhao", "python notes"),
            ("google par best laptops dikhao please", "best laptops"),
        ]
        for raw, expected in cases:
            with self.subTest(raw=raw):
                self.assertEqual(android_mcp.clean_search_query(raw), expected)
                self.assertEqual(android_mcp.extract_search_query(raw), expected)
        parsed = android_mcp.instant_parse(
            "type YouTube mein jaakar search karo cricket score dikhao")
        self.assertEqual(parsed["action"], "type_text")
        self.assertEqual(parsed["params"], {"text": "cricket score"})

        class FakePhone:
            def __init__(self):
                self.calls = []

            def command(self, body):
                self.calls.append(body)
                return {"ok": True, "action": body.get("action")}

        phone = FakePhone()
        out = brain_bridge.execute(phone, {
            "action": "type_text",
            "params": {"text": "YouTube mein jaakar search karo cricket score dikhao"},
        })
        self.assertTrue(out["ok"])
        self.assertEqual(phone.calls[-1]["text"], "cricket score")

    def test_v1_macros_study_deeplink_and_handoff(self):
        self.assertEqual(
            android_mcp.instant_parse("save macro morning open youtube search news"),
            {"action": "define_macro",
             "params": {"name": "morning", "goal": "open youtube search news"}},
        )
        colon = android_mcp.instant_parse("macro banao evening: open spotify")
        self.assertEqual(colon["action"], "define_macro")
        self.assertEqual(colon["params"]["name"], "evening")
        self.assertEqual(colon["params"]["goal"], "open spotify")
        self.assertEqual(
            android_mcp.instant_parse("macro morning chalao"),
            {"action": "run_macro", "params": {"name": "morning"}},
        )
        self.assertEqual(
            android_mcp.instant_parse("delete macro morning"),
            {"action": "delete_macro", "params": {"name": "morning"}},
        )
        self.assertEqual(android_mcp.instant_parse("study mode on")["action"], "study_mode_on")
        self.assertEqual(android_mcp.instant_parse("study mode off")["action"], "study_mode_off")
        note = android_mcp.instant_parse("note chapter 1 thermodynamics")
        self.assertEqual(note["action"], "study_note")
        self.assertEqual(note["params"]["text"], "chapter 1 thermodynamics")
        deep = android_mcp.instant_parse("open link https://example.com/a?b=1")
        self.assertEqual(deep, {"action": "open_deep_link",
                                "params": {"uri": "https://example.com/a?b=1"}})
        self.assertEqual(android_mcp.instant_parse("hand over to user")["action"], "hand_to_user")
        self.assertEqual(android_mcp.instant_parse("mujhe de do")["action"], "hand_to_user")

        class FakePhone:
            def __init__(self):
                self.calls = []

            def command(self, body):
                self.calls.append(body)
                return {"ok": True, "action": body.get("action")}

        phone = FakePhone()
        for phrase in (
            "save macro morning open youtube search news",
            "run macro morning",
            "delete macro morning",
            "study note chapter 1",
            "study mode on",
            "study mode off",
        ):
            decision = android_mcp.instant_parse(phrase)
            out = brain_bridge.execute(phone, decision)
            self.assertTrue(out["ok"], phrase)
            self.assertEqual(out["mode"], "local-voice", phrase)
        self.assertEqual(phone.calls, [])
        out = brain_bridge.execute(phone, deep)
        self.assertTrue(out["ok"])
        self.assertEqual(phone.calls[-1]["action"], "open_deep_link")
        self.assertEqual(phone.calls[-1]["uri"], "https://example.com/a?b=1")
        out = brain_bridge.execute(phone, android_mcp.instant_parse("hand over to user"))
        self.assertTrue(out["ok"])
        self.assertEqual(phone.calls[-1]["action"], "hand_to_user")

    def test_v1_agent_actions_validate_and_execute(self):
        class FakePhone:
            def __init__(self):
                self.calls = []

            def command(self, body):
                self.calls.append(body)
                return {"ok": True, "action": body.get("action")}

        phone = FakePhone()
        for action in ("tap_id", "update_plan", "zoom_region", "open_deep_link", "hand_to_user"):
            self.assertIn(action, android_mcp.ACTIONS)
        out = brain_bridge.execute(phone, {"action": "tap_id", "params": {"id": 3}})
        self.assertTrue(out["ok"])
        self.assertEqual(phone.calls[-1]["id"], 3)
        out = brain_bridge.execute(phone, {"action": "tap_id", "params": {"id": 0}})
        self.assertFalse(out["ok"])
        steps = [f"step {i}" for i in range(1, 5)]
        out = brain_bridge.execute(phone, {
            "action": "update_plan",
            "params": {"steps": steps, "current_step": 99},
        })
        self.assertTrue(out["ok"])
        self.assertEqual(phone.calls[-1]["steps"], steps)
        self.assertEqual(phone.calls[-1]["current_step"], 4)
        too_many = [f"step {i}" for i in range(1, 32)]
        out = brain_bridge.execute(phone, {"action": "update_plan",
                                           "params": {"steps": too_many}})
        self.assertFalse(out["ok"])
        out = brain_bridge.execute(phone, {
            "action": "zoom_region",
            "params": {"x1": 10, "y1": 20, "x2": 110, "y2": 220},
        })
        self.assertTrue(out["ok"])
        self.assertEqual(phone.calls[-1]["x1"], 10)
        self.assertEqual(phone.calls[-1]["y2"], 220)
        out = brain_bridge.execute(phone, {
            "action": "zoom_region",
            "params": {"x1": 10, "y1": 20, "x2": 12, "y2": 22},
        })
        self.assertFalse(out["ok"])
        for uri in ("file:///etc/passwd", "javascript:alert(1)", "not a url"):
            out = brain_bridge.execute(phone, {"action": "open_deep_link",
                                               "params": {"uri": uri}})
            self.assertFalse(out["ok"], uri)
        out = brain_bridge.execute(phone, {"action": "open_deep_link",
                                           "params": {"uri": "mailto:test@example.com"}})
        self.assertTrue(out["ok"])
        self.assertEqual(phone.calls[-1]["uri"], "mailto:test@example.com")

    def test_v1_tainted_and_send_post_delete_safety(self):
        for text in ("Post", "Post comment", "Publish", "Share", "Send message",
                     "Delete account"):
            with self.subTest(text=text):
                self.assertIsNotNone(brain_bridge.risk_reason("tap_text", text))
                self.assertTrue(brain_bridge.is_send_post_delete("tap_text", text))
        self.assertTrue(brain_bridge.is_send_post_delete("type_text", "send message"))
        self.assertFalse(brain_bridge.is_send_post_delete("tap_text", "Settings"))
        self.assertTrue(brain_bridge.is_sensitive_label("Enter OTP"))
        self.assertTrue(brain_bridge.is_sensitive_label("Bank password"))
        self.assertFalse(brain_bridge.is_sensitive_label("Search"))
        self.assertIn("hand_to_user", android_mcp.ACTIONS)
        self.assertIn("open_deep_link", android_mcp.ACTIONS)
        self.assertIn("zoom_region", android_mcp.ACTIONS)
        self.assertIn("update_plan", android_mcp.ACTIONS)

        class FakePhone:
            def __init__(self):
                self.calls = []

            def command(self, body):
                self.calls.append(body)
                return {"ok": True, "action": body.get("action")}

        phone = FakePhone()
        out = brain_bridge.execute(
            phone,
            {"action": "type_text", "params": {"text": "hello"}, "tainted": True},
            assume_yes=True,
        )
        self.assertTrue(out["ok"])
        self.assertTrue(phone.calls[-1].get("tainted"))
        out = brain_bridge.execute(
            phone,
            {"action": "tap_text", "params": {"text": "Post comment"}},
            assume_yes=False,
            input_fn=lambda _: "n",
        )
        self.assertFalse(out["ok"])
        self.assertTrue(out.get("cancelled"))

    def test_v11_browser_actions(self):
        for action in ("open_adfree_browser", "extract_web_elements",
                       "click_web_id", "type_web_id"):
            self.assertIn(action, android_mcp.ACTIONS)
            self.assertIn(action, brain_bridge.ACTIONS)

        class FakePhone:
            def __init__(self):
                self.calls = []

            def command(self, body):
                self.calls.append(body)
                return {"ok": True, "action": body.get("action")}

        phone = FakePhone()
        out = brain_bridge.execute(phone, {"action": "open_adfree_browser",
                                           "params": {"url": "example.com"}})
        self.assertTrue(out["ok"])
        self.assertEqual(phone.calls[-1]["action"], "open_adfree_browser")
        self.assertEqual(phone.calls[-1]["url"], "https://example.com")
        out = brain_bridge.execute(phone, {"action": "extract_web_elements", "params": {}})
        self.assertTrue(out["ok"])
        self.assertEqual(phone.calls[-1]["action"], "extract_web_elements")
        out = brain_bridge.execute(phone, {"action": "click_web_id", "params": {"id": 7}})
        self.assertTrue(out["ok"])
        self.assertEqual(phone.calls[-1]["id"], 7)
        out = brain_bridge.execute(phone, {"action": "click_web_id", "params": {"id": 0}})
        self.assertFalse(out["ok"])
        out = brain_bridge.execute(phone, {"action": "type_web_id",
                                           "params": {"id": 3, "text": "hello"}})
        self.assertTrue(out["ok"])
        self.assertEqual(phone.calls[-1]["id"], 3)
        self.assertEqual(phone.calls[-1]["text"], "hello")
        out = brain_bridge.execute(phone, {"action": "type_web_id",
                                           "params": {"id": 3, "text": ""}})
        self.assertFalse(out["ok"])
        out = brain_bridge.execute(phone, {"action": "open_adfree_browser", "params": {}})
        self.assertFalse(out["ok"])

    def test_version_120(self):
        self.assertEqual(android_mcp.VERSION, "1.7.0")
        self.assertEqual(brain_bridge.VERSION, "1.7.0")
        self.assertEqual(android_mcp.SERVER_INFO["name"], "stardive")
        root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
        with open(os.path.join(root, ".github", "workflows", "build_apk.yml"),
                  encoding="utf-8") as fh:
            workflow = fh.read()
        self.assertIn("tag_name: v1.7.0", workflow)
        self.assertIn("stardive-v1.7.0-", workflow)
        self.assertIn("ANDROID_KEYSTORE_BASE64", workflow)
        self.assertIn("assembleRelease", workflow)
        self.assertIn("assembleDebug", workflow)

    def test_v12_gesture_live_commands_and_actions(self):
        cases = [
            ("straight mode", "set_gesture_mode", {"mode": "straight"}),
            ("gesture mode straight", "set_gesture_mode", {"mode": "straight"}),
            ("human curve", "set_gesture_mode", {"mode": "human_curve"}),
            ("human curve mode", "set_gesture_mode", {"mode": "human_curve"}),
            ("use human gesture", "set_gesture_mode", {"mode": "human_curve"}),
            ("orbit arc", "set_gesture_mode", {"mode": "orbit_arc"}),
            ("orbit arc mode", "set_gesture_mode", {"mode": "orbit_arc"}),
            ("joystick mode", "set_gesture_mode", {"mode": "orbit_arc"}),
            ("live mode on", "set_live_mode", {"enabled": True}),
            ("turn on live voice", "set_live_mode", {"enabled": True}),
            ("live audio on", "set_live_mode", {"enabled": True}),
            ("live mode off", "set_live_mode", {"enabled": False}),
            ("live voice off", "set_live_mode", {"enabled": False}),
            ("disable live mode", "set_live_mode", {"enabled": False}),
        ]
        for phrase, action, params in cases:
            with self.subTest(phrase=phrase):
                got = android_mcp.instant_parse(phrase)
                self.assertIsNotNone(got, f"did not parse: {phrase!r}")
                self.assertEqual(got, {"action": action, "params": params})

        for action in ("human_tap", "human_swipe", "scroll"):
            self.assertIn(action, android_mcp.ACTIONS)
        for action in ("set_gesture_mode", "set_live_mode"):
            self.assertIn(action, android_mcp.LOCAL_VOICE_ACTIONS)

        class FakePhone:
            def __init__(self):
                self.calls = []

            def command(self, body):
                self.calls.append(body)
                return {"ok": True, "action": body.get("action")}

        phone = FakePhone()
        for phrase in ("human curve", "orbit arc", "live mode on", "live mode off"):
            out = brain_bridge.execute(phone, android_mcp.instant_parse(phrase))
            self.assertTrue(out["ok"], phrase)
            self.assertEqual(out["mode"], "local-voice", phrase)
        self.assertEqual(phone.calls, [])

        out = brain_bridge.execute(phone, {"action": "human_tap",
                                           "params": {"x": 120, "y": 340,
                                                      "mode": "human_curve"}})
        self.assertTrue(out["ok"])
        self.assertEqual(phone.calls[-1]["action"], "human_tap")
        self.assertEqual(phone.calls[-1]["x"], 120)
        self.assertEqual(phone.calls[-1]["mode"], "human_curve")
        out = brain_bridge.execute(phone, {"action": "human_swipe",
                                           "params": {"x1": 10, "y1": 20,
                                                      "x2": 30, "y2": 40,
                                                      "duration_ms": 99999}})
        self.assertTrue(out["ok"])
        self.assertEqual(phone.calls[-1]["duration_ms"], 2000)
        out = brain_bridge.execute(phone, {"action": "scroll",
                                           "params": {"direction": "up"}})
        self.assertTrue(out["ok"])
        self.assertEqual(phone.calls[-1]["direction"], "up")
        out = brain_bridge.execute(phone, {"action": "human_tap",
                                           "params": {"x": -1, "y": 10}})
        self.assertFalse(out["ok"])
        out = brain_bridge.execute(phone, {"action": "human_swipe",
                                           "params": {"x1": 0, "y1": 0,
                                                      "x2": -5, "y2": 10}})
        self.assertFalse(out["ok"])


if __name__ == "__main__":
    unittest.main()
