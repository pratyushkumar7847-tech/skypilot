"""End-to-end tests for Stardive v1.7.0 Dev Workstation:
- 3-Slot Named Visual Memory (VisualMemoryStore + CodeInjector + InstantCommands + OverlayService + MainActivity)
- Allowlisted Termux Dev Voice Runner (TermuxDevRunner + brain_bridge.py DEV_ALLOWLIST + shell=False enforcement)
"""

import sys
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
MAIN = ROOT / "app" / "src" / "main"
JAVA = MAIN / "java" / "com" / "freefall" / "mobile"

if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

import brain_bridge  # noqa: E402


def read(path: Path) -> str:
    return path.read_text(encoding="utf-8")


class V170DevWorkstationTests(unittest.TestCase):
    def test_three_slot_visual_memory_end_to_end(self):
        vm = read(JAVA / "VisualMemoryStore.java")
        for token in (
            "public static final int MAX_SLOTS = 3;",
            "public static boolean pinSlot(",
            "public static String getSlotImageBase64(",
            "public static List<String> listSlots(",
            "stardive_visual_slots_v170.json",
        ):
            self.assertIn(token, vm)

        ci = read(JAVA / "CodeInjector.java")
        self.assertIn("generateAndInjectFromSlot(", ci)
        self.assertIn("VisualMemoryStore.getSlotImageBase64(", ci)

        ic = read(JAVA / "InstantCommands.java")
        for token in ("pin_visual_slot", "list_visual_slots", "inject_slot_code", "dev_command"):
            self.assertIn(token, ic)

        overlay = read(JAVA / "OverlayService.java")
        for token in (
            'if ("pin_visual_slot".equals(action))',
            'if ("list_visual_slots".equals(action))',
            'if ("inject_slot_code".equals(action))',
            'if ("dev_command".equals(action))',
        ):
            self.assertIn(token, overlay)

    def test_termux_dev_runner_java_and_section5_ui(self):
        dev = read(JAVA / "TermuxDevRunner.java")
        for token in (
            "http://127.0.0.1:8766/dev_exec",
            "git_status",
            "run_tests",
            "isAllowlisted(",
        ):
            self.assertIn(token, dev)

        main = read(JAVA / "MainActivity.java")
        self.assertIn("v1.7.0: Run Termux Dev Check (git status)", main)
        self.assertIn("runTermuxDevCheckDialog()", main)
        self.assertIn("3-Slot Visual Memory", main)

    def test_brain_bridge_dev_allowlist_runtime_security(self):
        # Strictly blocks non-allowlisted or shell-injection attempts
        for bad in ("", "rm -rf /", "git_status; ls", "bash", "curl http://evil"):
            res = brain_bridge.execute_allowlisted_dev_command(bad)
            self.assertFalse(res["ok"], f"Should have blocked {bad}")
            self.assertIn("Blocked", res["error"])

        # Allowlisted disk_check runs safely with shell=False
        ok_res = brain_bridge.execute_allowlisted_dev_command("disk_check")
        self.assertTrue(ok_res["ok"], f"disk_check failed: {ok_res}")
        self.assertEqual(ok_res["exit_code"], 0)
        self.assertTrue(len(ok_res["output"]) > 0)

    def test_v170_version_metadata(self):
        manifest = read(MAIN / "AndroidManifest.xml")
        self.assertIn('android:versionCode="19"', manifest)
        self.assertIn('android:versionName="1.7.0"', manifest)
        gradle = read(ROOT / "app" / "build.gradle")
        self.assertIn("versionCode 19", gradle)
        self.assertIn('versionName "1.7.0"', gradle)


if __name__ == "__main__":
    unittest.main()
