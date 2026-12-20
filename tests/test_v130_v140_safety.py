"""Safety regression guards and v1.3.0/v1.4.0 feature tests for Stardive."""

import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
MAIN = ROOT / "app" / "src" / "main"
JAVA = MAIN / "java" / "com" / "freefall" / "mobile"


def read(path: Path) -> str:
    return path.read_text(encoding="utf-8")


class Android16SafetyFixTests(unittest.TestCase):
    def test_fgs_special_use_permission_and_fallback(self):
        manifest = read(MAIN / "AndroidManifest.xml")
        self.assertIn(
            'android:name="android.permission.FOREGROUND_SERVICE_SPECIAL_USE"',
            manifest,
        )
        overlay = read(JAVA / "OverlayService.java")
        self.assertIn("Manifest.permission.RECORD_AUDIO", overlay)
        self.assertIn("ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE", overlay)

        tile = read(JAVA / "StardiveTileService.java")
        self.assertIn("Settings.canDrawOverlays(", tile)
        widget = read(JAVA / "SkyPilotWidgetProvider.java")
        self.assertIn("Settings.canDrawOverlays(", widget)

    def test_fullscreen_overlays_set_safe_window_alpha(self):
        # Android 12-16 drops passthrough touches through untrusted overlays with
        # WindowManager.LayoutParams.alpha > 0.8f. Every MATCH_PARENT overlay must
        # explicitly set lp.alpha <= 0.78f.
        for name in ("NumberOverlay.java", "PointerOverlay.java"):
            src = read(JAVA / name)
            self.assertIn("WindowManager.LayoutParams.MATCH_PARENT", src)
            m = re.search(r"lp\.alpha\s*=\s*([0-9.]+)f\s*;", src)
            self.assertIsNotNone(m, f"{name} must set lp.alpha <= 0.78f")
            alpha_val = float(m.group(1))
            self.assertGreater(alpha_val, 0.0)
            self.assertLessEqual(alpha_val, 0.78, f"{name} lp.alpha={alpha_val} exceeds safe cap")

    def test_no_main_thread_screenshot_deadlock(self):
        agent = read(JAVA / "ScreenAgentService.java")
        fn_start = agent.index("private static String captureScreenshotBase64Internal()")
        latch_idx = agent.index("latch.await(", fn_start)
        guard_slice = agent[fn_start:latch_idx]
        self.assertIn("Looper.myLooper() == Looper.getMainLooper()", guard_slice)
        self.assertIn("return LiveScreenCache.getLatestFrameBase64();", guard_slice)

        overlay = read(JAVA / "OverlayService.java")
        stream_start = overlay.index("startStreamingByokReply(")
        thread_idx = overlay.index("new Thread(() -> {", stream_start)
        # takeScreenshot() must NOT be called before spawning the worker thread
        self.assertNotIn("ScreenAgentService.takeScreenshot()", overlay[stream_start:thread_idx])
        self.assertIn("ScreenAgentService.takeScreenshot()", overlay[thread_idx:thread_idx + 900])


class V130AndV140FeatureTests(unittest.TestCase):
    def test_v130_quick_write_and_coach_mode_exist(self):
        qw = read(JAVA / "QuickWriteController.java")
        self.assertIn("ACTION_SET_TEXT", qw)
        self.assertIn("isBlockedPackage", qw)
        self.assertIn("isSensitiveInputNode", qw)
        coach = read(JAVA / "CoachModeController.java")
        self.assertIn("CoachModeController", coach)

    def test_v140_visual_memory_store(self):
        vm = read(JAVA / "VisualMemoryStore.java")
        for token in (
            "public static boolean pin(",
            "public static String getPinnedImageBase64(",
            "public static void clear(",
            "stardive_visual_memory.jpg",
        ):
            self.assertIn(token, vm)

    def test_v140_code_injector_3_tier_and_safety(self):
        ci = read(JAVA / "CodeInjector.java")
        for token in (
            "public static String stripCodeFences(",
            "ACTION_PASTE",
            "ACTION_SET_TEXT",
            "Code Ready (Paste)",
            "Prefs.isCoachMode",
            "QuickWriteController.isBlockedPackage",
            "QuickWriteController.isSensitiveInputNode",
        ):
            self.assertIn(token, ci)
        # Never auto-press Send/Enter
        self.assertNotIn("KEYCODE_ENTER", ci)
        self.assertNotIn("ACTION_CLICK", ci)

    def test_v140_live_voice_chatstore_auto_save(self):
        live = read(JAVA / "LiveAudioSocketClient.java")
        for token in (
            "inputAudioTranscription",
            "outputAudioTranscription",
            "onTranscript(String role, String text)",
            "pin_visual_memory",
            "clear_visual_memory",
            "inject_code",
        ):
            self.assertIn(token, live)
        overlay = read(JAVA / "OverlayService.java")
        self.assertIn("public void onTranscript(final String role, final String text)", overlay)
        self.assertIn("ChatStore.logUser(OverlayService.this, text.trim())", overlay)
        self.assertIn("ChatStore.logReply(OverlayService.this, text.trim())", overlay)

    def test_v140_instant_commands_and_zero_third_party_deps(self):
        ic = read(JAVA / "InstantCommands.java")
        for token in ("pin_visual_memory", "clear_visual_memory", "inject_code"):
            self.assertIn(token, ic)

        forbidden_imports = ("androidx.", "okhttp3.", "retrofit2.", "com.google.gson.", "kotlin.")
        for java_file in JAVA.glob("*.java"):
            src = read(java_file)
            for bad in forbidden_imports:
                self.assertNotIn(f"import {bad}", src, f"Forbidden import {bad} in {java_file.name}")


if __name__ == "__main__":
    unittest.main()
