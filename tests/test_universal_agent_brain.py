import pathlib
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]
JAVA = ROOT / "app" / "src" / "main" / "java" / "com" / "freefall" / "mobile"


def read(p):
    return p.read_text(encoding="utf-8")


class UniversalAgentBrainTests(unittest.TestCase):
    def test_post_settle_digest_and_stall_escalation(self):
        ar = read(JAVA / "AgentRunner.java")
        settle_idx = ar.index("if (!settleAfterAction(settleBaseline))")
        digest_idx = ar.index('appendHistory(stepHistory, "Screen: "')
        self.assertLess(settle_idx, digest_idx, "Screen digest must be logged AFTER settleAfterAction")
        no_eff_idx = ar.index("beforeSignature.equals(afterSignature)")
        no_eff_slice = ar[no_eff_idx:no_eff_idx + 400]
        self.assertIn("consecutiveStalls++", no_eff_slice, "No-effect tap must increment consecutiveStalls")
        self.assertIn("[LOOP_BLOCKED]", ar)

    def test_type_text_prevents_duplication(self):
        sas = read(JAVA / "ScreenAgentService.java")
        self.assertIn("ALREADY_PRESENT", sas)
        self.assertIn("existing.trim().equalsIgnoreCase(text.trim())", sas)

    def test_universal_vision_escalation(self):
        ve = read(JAVA / "VisionEscalator.java")
        self.assertIn("rich_app_visual", ve)
        self.assertIn("periodic_visual_check", ve)

    def test_screen_context_preserves_full_labels(self):
        gc = read(JAVA / "GeminiClient.java")
        self.assertIn("label.length() > 180", gc)
        self.assertIn("Foreground app:", gc)


if __name__ == "__main__":
    unittest.main()
