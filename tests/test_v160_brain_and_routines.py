"""End-to-end wiring and safety tests for Stardive v1.6.0:
- Per-App Correction Memory (AppMemoryStore) wired into AgentRunner + GeminiClient + OverlayService + MainActivity
- Read-Only Notification Brain (StardiveNotificationService) registered in Manifest + OTP/Banking filter + Section 5 UI
- On-Device Scheduled Routines (RoutineScheduler + RoutineReceiver) registered in Manifest + AlarmManager + OverlayService
"""

import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
MAIN = ROOT / "app" / "src" / "main"
JAVA = MAIN / "java" / "com" / "freefall" / "mobile"


def read(path: Path) -> str:
    return path.read_text(encoding="utf-8")


class V160BrainAndRoutinesTests(unittest.TestCase):
    def test_per_app_correction_memory_end_to_end(self):
        mem = read(JAVA / "AppMemoryStore.java")
        for token in (
            "public static boolean addRule(",
            "public static void recordCorrection(",
            "public static String promptBlockForPackage(",
            "stardive_app_memory_v160.json",
        ):
            self.assertIn(token, mem)

        runner = read(JAVA / "AgentRunner.java")
        self.assertIn("AppMemoryStore.recordCorrection(", runner)

        gemini = read(JAVA / "GeminiClient.java")
        self.assertIn("AppMemoryStore.promptBlockForPackage(", gemini)
        # VisionEscalator fast path must not be bypassed by hardcoded stepIndex <= 0
        self.assertNotIn("boolean attachScreenshot = stepIndex <= 0 ||", gemini)

        ic = read(JAVA / "InstantCommands.java")
        for token in ("remember_rule", "list_rules", "clear_rules"):
            self.assertIn(token, ic)

        overlay = read(JAVA / "OverlayService.java")
        self.assertIn('if ("remember_rule".equals(action))', overlay)

    def test_read_only_notification_brain_end_to_end(self):
        manifest = read(MAIN / "AndroidManifest.xml")
        self.assertIn('android:name=".StardiveNotificationService"', manifest)
        self.assertIn("BIND_NOTIFICATION_LISTENER_SERVICE", manifest)
        self.assertIn("NotificationListenerService", manifest)

        notif = read(JAVA / "StardiveNotificationService.java")
        for token in (
            "extends NotificationListenerService",
            "QuickWriteController.isBlockedPackage(pkg)",
            "isSensitiveNotification(",
            "summarizeRecent(",
            "isListenerEnabled(",
        ):
            self.assertIn(token, notif)
        # Strictly read-only: never invokes RemoteInput or PendingIntent replies
        self.assertNotIn("RemoteInput", notif)
        self.assertNotIn("actionIntent.send(", notif)

        overlay = read(JAVA / "OverlayService.java")
        self.assertIn('if ("read_notifications".equals(action))', overlay)
        self.assertIn("StardiveNotificationService.summarizeRecent(", overlay)

    def test_on_device_routines_end_to_end(self):
        manifest = read(MAIN / "AndroidManifest.xml")
        self.assertIn('android:name=".RoutineReceiver"', manifest)

        sched = read(JAVA / "RoutineScheduler.java")
        for token in (
            "AlarmManager.RTC_WAKEUP",
            "setInexactRepeating(",
            "stardive_routines_v160.json",
            "scheduleDaily(",
            "clearAll(",
        ):
            self.assertIn(token, sched)

        recv = read(JAVA / "RoutineReceiver.java")
        self.assertIn("extends BroadcastReceiver", recv)
        self.assertIn("OverlayService.ACTION_RUN_ROUTINE", recv)

        overlay = read(JAVA / "OverlayService.java")
        self.assertIn("ACTION_RUN_ROUTINE", overlay)
        self.assertIn('if ("schedule_routine".equals(action))', overlay)

    def test_main_activity_section5_live_controls(self):
        main = read(JAVA / "MainActivity.java")
        for token in (
            "v1.6.0: Notification Brain, Per-App Rules, Flows & Routines",
            "ACTION_NOTIFICATION_LISTENER_SETTINGS",
            "View Saved Flows, App Rules & Routines",
            "showBrainDashboardDialog()",
        ):
            self.assertIn(token, main)
        # Must stay strictly below Section 5 label (Sections 1-4 untouched)
        self.assertLess(
            main.index('addSectionLabel(root, "5. API Keys & Continuous Mic")'),
            main.index("v1.6.0: Notification Brain, Per-App Rules, Flows & Routines"),
        )


if __name__ == "__main__":
    unittest.main()
