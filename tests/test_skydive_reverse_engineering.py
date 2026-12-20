import os
import unittest

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
JAVA_DIR = os.path.join(ROOT, "app", "src", "main", "java", "com", "freefall", "mobile")


def read_java(name):
    with open(os.path.join(JAVA_DIR, name), "r", encoding="utf-8") as f:
        return f.read()


class SkydiveReverseEngineeringTests(unittest.TestCase):
    def test_local_target_engine_uses_live_cx_cy_and_hindi_commands(self):
        src = read_java("LocalTargetEngine.java")
        self.assertIn("tryLocalAction(", src)
        self.assertIn("NUMBER_TAP_PATTERN", src)
        self.assertIn("DIRECT_TAP_HI", src)
        self.assertIn("agla reel", src)
        self.assertIn("local_fast_path", src)
        self.assertIn("findBestClickableElement(", src)
        self.assertIn('"tap_xy"', src)

    def test_line_action_parser_zero_dead_code_and_fully_wired(self):
        src = read_java("LineActionParser.java")
        self.assertIn("parseLine(", src)
        self.assertIn("snapCoordinates(", src)
        self.assertIn("SNAP_RADIUS_PX = 64", src)
        self.assertNotIn("extractActionBatch(", src)
        gc = read_java("GeminiClient.java")
        self.assertIn("LineActionParser.parseLine(", gc)
        ar = read_java("AgentRunner.java")
        self.assertIn("LineActionParser.snapCoordinates(", ar)
        ov = read_java("OverlayService.java")
        self.assertIn("LineActionParser.snapCoordinates(", ov)

    def test_six_clocks_profiler_logs_all_six_clocks(self):
        src = read_java("SixClocksProfiler.java")
        for key in (
            "observation_ms",
            "transport_ms",
            "inference_ms",
            "dispatch_ms",
            "app_response_ms",
            "feedback_ms",
            "stardive_clocks.jsonl",
        ):
            self.assertIn(key, src)

    def test_github_auto_updater_wired_without_buildconfig(self):
        upd = read_java("GitHubAutoUpdater.java")
        self.assertIn("pratyushkumar7847-tech/skypilot", upd)
        self.assertIn("checkLatestReleaseAsync(", upd)
        self.assertIn("openUpdateDownload(", upd)
        ma = read_java("MainActivity.java")
        self.assertIn("GitHubAutoUpdater.checkLatestReleaseAsync(", ma)
        self.assertIn('"App update"', ma)
        self.assertNotIn("BuildConfig", ma)

    def test_live_mode_upgraded_to_gemini_live_1_with_16_full_phone_tools(self):
        live = read_java("LiveAudioSocketClient.java")
        self.assertIn('MODEL = "models/gemini-live-1"', live)
        self.assertIn('realtime.put("audio", audioBlob)', live)
        self.assertIn('realtime.put("video", videoBlob)', live)
        self.assertNotIn('"mediaChunks"', live)
        for tool in (
            '"open_app"',
            '"open_deep_link"',
            '"tap_text"',
            '"press_enter"',
            '"back"',
            '"home"',
            '"read_screen"',
        ):
            self.assertIn(tool, live, f"Missing Live declaration {tool}")
        ov = read_java("OverlayService.java")
        for tool in (
            '"open_app"',
            '"open_deep_link"',
            '"tap_text"',
            '"press_enter"',
            '"back"',
            '"home"',
            '"read_screen"',
        ):
            self.assertIn(tool, ov, f"Missing OverlayService Live handler {tool}")
        self.assertIn('result.put("screen_elements"', ov)

    def test_agent_runner_wires_local_target_snap_and_six_clocks(self):
        ar = read_java("AgentRunner.java")
        self.assertIn("LocalTargetEngine.tryLocalAction(", ar)
        self.assertIn("SixClocksProfiler.recordStep(", ar)
        self.assertIn("LineActionParser.snapCoordinates(", ar)



    def test_silent_persistent_mic_aec_ns_and_normalized_coords(self):
        prefs = read_java("Prefs.java")
        self.assertIn(".getBoolean(KEY_LIVE_VOICE_MODE, true)", prefs)
        live = read_java("LiveAudioSocketClient.java")
        self.assertIn("MediaRecorder.AudioSource.VOICE_COMMUNICATION", live)
        self.assertIn("AcousticEchoCanceler.create(", live)
        self.assertIn("NoiseSuppressor.create(", live)
        self.assertIn("silently reconnecting", live)
        self.assertIn("0..1000 normalized", live)
        ov = read_java("OverlayService.java")
        self.assertIn("ScreenPixelMapper.normalizedToPhysical(", ov)
        self.assertIn("ScreenPixelMapper.getRealScreenSize(", ov)



    def test_skydive_turbo_burst_and_immediate_frame_push(self):
        live = read_java("LiveAudioSocketClient.java")
        self.assertIn("FAST_BURST_FRAME_INTERVAL_MS = 350L", live)
        self.assertIn("pushImmediateScreenFrame()", live)
        self.assertIn('"run_actions"', live)
        ov = read_java("OverlayService.java")
        self.assertIn('"run_actions".equals(name)', ov)
        self.assertIn("activeClient.pushImmediateScreenFrame()", ov)



    def test_instant_response_tcp_nodelay_220ms_vad_and_early_speech_reflex(self):
        live = read_java("LiveAudioSocketClient.java")
        self.assertIn("ssl.setTcpNoDelay(true);", live)
        self.assertIn('"silenceDurationMs", 220', live)
        self.assertIn('"END_SENSITIVITY_HIGH"', live)
        self.assertIn('"contextWindowCompression"', live)
        self.assertIn("tryEarlySpeechReflex(", live)
        self.assertIn("stardive-init-frame", live)



    def test_ultra_minimal_five_item_home_ui(self):
        ma = read_java("MainActivity.java")
        self.assertIn("showQuickChatDialog()", ma)
        self.assertIn("showQuickPermissionsDialog()", ma)
        self.assertIn("showQuickApiKeyDialog()", ma)
        self.assertIn("Prefs.setLiveVoiceMode(this, true);", ma)
        self.assertNotIn('"Advanced", "Hidden"', ma)

    def test_quick_chat_run_command_wired(self):
        ov = read_java("OverlayService.java")
        ma = read_java("MainActivity.java")
        self.assertIn("ACTION_RUN_COMMAND", ov)
        self.assertIn("ACTION_RUN_COMMAND.equals(intent.getAction())", ov)
        self.assertIn("startAgent(trimmedCmd)", ov)
        self.assertIn("OverlayService.ACTION_RUN_COMMAND", ma)
        self.assertIn("OverlayService.EXTRA_COMMAND", ma)


if __name__ == "__main__":
    unittest.main()
