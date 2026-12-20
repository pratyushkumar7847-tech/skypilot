"""Tests for Stardive v1.5.0 Speed Monster features:
- Multi-Action Batching (batch_actions) with Coach Mode & safety guards
- Zero-LLM Action Flow Recorder, Replay & AI Auto-Repair (FlowRecorder)
- Dual-Brain Smart Vision Auto-Escalation (VisionEscalator)
- Version 1.5.0 / versionCode 17 consistency
"""

import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
MAIN = ROOT / "app" / "src" / "main"
JAVA = MAIN / "java" / "com" / "freefall" / "mobile"


def read(path: Path) -> str:
    return path.read_text(encoding="utf-8")


class V150SpeedMonsterTests(unittest.TestCase):
    def test_multi_action_batching_wired_and_safe(self):
        agent = read(JAVA / "ScreenAgentService.java")
        for token in (
            'case "batch_actions":',
            "MAX_BATCH_STEPS = 5",
            "BATCH_ALLOWED_ACTIONS",
            "handleBatchActions(JSONObject req)",
            "Prefs.isCoachMode(this)",
            'subResp.optBoolean("needs_confirmation", false)',
            'subResp.optBoolean("blocked", false)',
            'subResp.optBoolean("hand_to_user", false)',
        ):
            self.assertIn(token, agent)
        # Nested batch_actions must never be allowed inside BATCH_ALLOWED_ACTIONS
        batch_block = agent[agent.index("BATCH_ALLOWED_ACTIONS"):agent.index("private JSONObject handleBatchActions")]
        self.assertNotIn('"batch_actions"', batch_block)

        runner = read(JAVA / "AgentRunner.java")
        self.assertIn('"batch_actions"', runner)
        gemini = read(JAVA / "GeminiClient.java")
        self.assertIn('"batch_actions"', gemini)

    def test_zero_llm_flow_recorder_and_auto_repair(self):
        fr = read(JAVA / "FlowRecorder.java")
        for token in (
            "public static void startRun(",
            "public static void recordStep(",
            "public static boolean saveLastFlow(",
            "public static ReplayResult replayFlow(",
            "Prefs.isCoachMode(context)",
            "buildRepairGoal(",
            "stardive_flows_v150.json",
        ):
            self.assertIn(token, fr)

        runner = read(JAVA / "AgentRunner.java")
        self.assertIn("FlowRecorder.startRun(goal);", runner)
        self.assertIn("FlowRecorder.recordStep(goal, req, resp);", runner)

        ic = read(JAVA / "InstantCommands.java")
        for token in ("save_flow", "run_flow", "delete_flow", "list_flows"):
            self.assertIn(token, ic)

        overlay = read(JAVA / "OverlayService.java")
        for token in (
            'if ("save_flow".equals(action))',
            'if ("run_flow".equals(action))',
            "FlowRecorder.replayFlow(",
            "startAgent(res.repairGoal);",
        ):
            self.assertIn(token, overlay)

    def test_dual_brain_vision_auto_escalation(self):
        ve = read(JAVA / "VisionEscalator.java")
        for token in (
            "MIN_READABLE_NODES = 3",
            "countReadableNodes(",
            "shouldEscalateVision(",
            '"tree_fast_path"',
            '"low_accessibility_nodes"',
            '"stall_recovery"',
        ):
            self.assertIn(token, ve)

        runner = read(JAVA / "AgentRunner.java")
        self.assertIn("VisionEscalator.shouldEscalateVision(", runner)
        self.assertIn("consecutiveStalls++", runner)

    def test_v150_version_metadata(self):
        manifest = read(MAIN / "AndroidManifest.xml")
        self.assertIn('android:versionCode="19"', manifest)
        self.assertIn('android:versionName="1.7.0"', manifest)
        gradle = read(ROOT / "app" / "build.gradle")
        self.assertIn("versionCode 19", gradle)
        self.assertIn('versionName "1.7.0"', gradle)
        strings = read(MAIN / "res" / "values" / "strings.xml")
        self.assertIn('<string name="app_version">v1.7.0</string>', strings)


if __name__ == "__main__":
    unittest.main()
