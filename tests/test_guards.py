"""Static guard tests for Stardive v1.2.0 safety, rebrand, ad-blocker and BYOK.

Zero-dependency Python tests that inspect the Java/XML sources directly so the
guards run in CI even without an Android SDK or emulator.
"""
import os
import re
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
MAIN = ROOT / "app" / "src" / "main"
JAVA = MAIN / "java" / "com" / "freefall" / "mobile"


def read(path: Path) -> str:
    return path.read_text(encoding="utf-8")


class RemovalGuardsTest(unittest.TestCase):
    def test_no_media_projection_or_ink_overlay_refs(self):
        banned = (
            "MediaProjection",
            "FOREGROUND_SERVICE_MEDIA_PROJECTION",
            "VirtualDisplay",
            "ImageReader",
            "ScreenStreamCapturer",
            "ScreenCaptureService",
            "GeminiLiveEngine",
            "LiveWebSocketClient",
            "InkOverlay",
            "JellyOrbView",
            "mediaProjection",
            "Live Video Mode",
            "live_video_mode",
        )
        for path in MAIN.rglob("*"):
            if not path.is_file():
                continue
            text = read(path)
            for term in banned:
                self.assertNotIn(term, text, f"{term!r} still referenced in {path}")
        for deleted in (
            "GeminiLiveEngine.java",
            "LiveWebSocketClient.java",
            "ScreenStreamCapturer.java",
            "InkOverlay.java",
            "JellyOrbView.java",
        ):
            self.assertFalse((JAVA / deleted).exists(), f"{deleted} should be deleted")

    def test_match_parent_overlays_are_non_touchable(self):
        checked = 0
        for path in JAVA.glob("*.java"):
            text = read(path)
            for match in re.finditer(r"new\s+WindowManager\.LayoutParams\s*\(", text):
                start = match.start()
                end = text.find(");", match.end())
                if end == -1:
                    continue
                block = text[start:end + 2]
                checked += 1
                if "MATCH_PARENT" in block:
                    for flag in (
                        "FLAG_NOT_TOUCHABLE",
                        "FLAG_NOT_FOCUSABLE",
                        "FLAG_LAYOUT_IN_SCREEN",
                    ):
                        self.assertIn(flag, block,
                                      f"{path.name}: MATCH_PARENT overlay missing {flag}")
        self.assertGreaterEqual(checked, 4, "expected overlay LayoutParams to be audited")

    def test_hardware_kill_switch_and_notification_stop_all(self):
        agent = read(JAVA / "ScreenAgentService.java")
        self.assertIn("protected boolean onKeyEvent(KeyEvent event)", agent)
        self.assertIn("KeyEvent.KEYCODE_VOLUME_DOWN", agent)
        self.assertIn("KILL_WINDOW_MS = 1500L", agent)
        self.assertIn("volumeDownStreak >= 3", agent)
        self.assertIn("OverlayService.emergencyStopAll()", agent)
        self.assertIn("NumberOverlay.hideNow()", agent)
        self.assertIn("PointerOverlay.hideNow()", agent)
        overlay = read(JAVA / "OverlayService.java")
        self.assertIn("STOP ALL OVERLAYS", overlay)
        self.assertIn("ACTION_STOP_ALL_OVERLAYS", overlay)
        self.assertIn("emergencyStopAllOverlays", overlay)


class PillSpecTest(unittest.TestCase):
    def test_status_bar_pill_exact_geometry_and_colors(self):
        pill = read(JAVA / "StatusBarIslandOverlay.java")
        for token in (
            "132f", "32f", "280f", "60f", "16f", "30f",
            "11.75f", "10.5f", "16.875f", "15.95f", "-0.45f",
            "0xFF000000", "0xFF23252B", "0xFFFF3B30",
            '"Stardive"', "12.5f", "setIncludeFontPadding(false)",
            "sans-serif-medium", "Listening...", "Working...",
            "setSingleLine(true)", "OvershootInterpolator",
            "ACTION_OUTSIDE", "onMicMuteTapped", "onStopTapped",
        ):
            self.assertIn(token, pill, f"missing pill spec token {token!r}")

        overlay = read(JAVA / "OverlayService.java")
        for token in (
            "new StatusBarIslandOverlay(this)",
            "WindowManager.LayoutParams.WRAP_CONTENT",
            "FLAG_NOT_FOCUSABLE",
            "FLAG_LAYOUT_IN_SCREEN",
            "FLAG_LAYOUT_NO_LIMITS",
            "FLAG_WATCH_OUTSIDE_TOUCH",
            "Gravity.TOP | Gravity.CENTER_HORIZONTAL",
            "pillParams.y = dp(4)",
            "LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS",
        ):
            self.assertIn(token, overlay, f"missing overlay pill token {token!r}")

    def test_voice_wave_icon_exact_three_paths(self):
        icon = read(JAVA / "VoiceWaveIconView.java")
        for token in (
            "paint.setStrokeWidth(14f)",
            "Paint.Cap.ROUND", "Paint.Join.ROUND",
            "canvas.scale(w / 270f, h / 255f)",
            "canvas.translate(-340f, -200f)",
            "0.35f",
            "447f, 215f", "490f, 255f", "497f, 262f", "499f, 270f",
            "494f, 277f", "462f, 298f", "457f, 303f", "460f, 310f",
            "455f, 316f", "432f, 336f", "420f, 345f", "414f, 352f",
            "424f, 362f", "436f, 374f", "442f, 384f", "440f, 396f",
            "438f, 410f", "432f, 420f", "424f, 426f", "416f, 432f",
            "404f, 434f", "394f, 432f", "355f, 422f",
            "520f, 318f", "546f, 330f", "552f, 372f", "520f, 402f",
            "548f, 283f", "600f, 305f", "606f, 400f", "550f, 440f",
        ):
            self.assertIn(token, icon, f"missing icon spec token {token!r}")
        self.assertEqual(icon.count("new Path()"), 3)
        self.assertNotIn("JellyOrbView", icon)


class AdBlockerTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        src = read(JAVA / "AdBlocker.java")
        cls.domains = re.findall(r'"([^"]+)"', re.search(
            r"BLOCKED_DOMAINS\s*=\s*new\s+String\[\]\s*\{(.*?)\};", src, re.S).group(1))
        cls.patterns = re.findall(r'"([^"]+)"', re.search(
            r"BLOCKED_PATTERNS\s*=\s*new\s+String\[\]\s*\{(.*?)\};", src, re.S).group(1))

    def is_blocked(self, url: str) -> bool:
        if url is None:
            return False
        lower = url.strip().lower()
        if not lower or lower.startswith(("data:", "blob:", "about:")):
            return False
        for domain in self.domains:
            if (("://" + domain) in lower or ("." + domain) in lower
                    or lower.startswith(domain) or ("/" + domain) in lower):
                return True
        return any(pattern in lower for pattern in self.patterns)

    def test_blocked_ad_tracker_and_video_ad_urls(self):
        blocked = [
            "https://securepubads.g.doubleclick.net/tag/js/gpt.js",
            "https://pagead2.googlesyndication.com/pagead/js/adsbygoogle.js",
            "https://www.googleadservices.com/pagead/conversion.js",
            "https://adservice.google.com/adsid/integrator.js",
            "https://cdn.taboola.com/libtrc/loader.js",
            "https://widgets.outbrain.com/outbrain.js",
            "https://ads.pubmatic.com/AdServer/js/pwt.js",
            "https://ads.rubiconproject.com/prebid.js",
            "https://us-u.openx.net/w/1.0/pd",
            "https://static.criteo.net/js/ld/publishertag.js",
            "https://ib.adnxs.com/prebid",
            "https://match.adsrvr.org/track/evnt",
            "https://cdn.applovin.com/applovin.js",
            "https://cdn.vungle.com/sdk.js",
            "https://sdk.inmobi.com/js/imsdk.js",
            "https://cdn.ironsrc.com/ironsource.js",
            "https://live.chartboost.com/cb.js",
            "https://cdn.moatads.com/moat.js",
            "https://sb.scorecardresearch.com/beacon.js",
            "https://c.amazon-adsystem.com/aax2/apstag.js",
            "https://www.facebook.net/tr?id=123",
            "https://example.com/pagead/adview",
            "https://example.com/ads/banner.js",
            "https://video.example.com/vast/preroll.xml",
            "https://video.example.com/vmap/schedule.xml",
            "https://imasdk.googleapis.com/js/sdkloader/ima3.js",
        ]
        for url in blocked:
            with self.subTest(url=url):
                self.assertTrue(self.is_blocked(url), url)

    def test_allowed_regular_urls(self):
        allowed = [
            "https://example.com/",
            "https://en.wikipedia.org/wiki/Android_(operating_system)",
            "https://github.com/openai/openai-python",
            "https://www.google.com/search?q=stardive",
            "https://developer.android.com/guide",
            "http://127.0.0.1:8080/v1/chat/completions",
            "data:text/plain,ads",
            "about:blank",
            "blob:https://example.com/1234",
        ]
        for url in allowed:
            with self.subTest(url=url):
                self.assertFalse(self.is_blocked(url), url)

    def test_browser_activity_two_layer_blocking_and_ai_bridge(self):
        browser = read(JAVA / "AdFreeAiBrowserActivity.java")
        for token in (
            "shouldInterceptRequest(WebView view, WebResourceRequest request)",
            "AdBlocker.isBlockedUrl(url)",
            'new WebResourceResponse("text/plain", "utf-8"',
            "setStatusCodeAndReasonPhrase(200",
            "onPageFinished(WebView view, String url)",
            "evaluateJavascript(AD_BLOCK_JS",
            "MutationObserver",
            "display: none !important",
            "StardiveBridge",
            "@JavascriptInterface",
            "openAdFreeBrowser",
            "extractWebElements",
            "clickWebId",
            "typeWebId",
            'blockedPill.setText("Blocked: " + count)',
        ):
            self.assertIn(token, browser, f"missing browser token {token!r}")
        self.assertIn("Blocked: 0", browser)


class ProviderEngineTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.src = read(JAVA / "ProviderEngine.java")

    def constant(self, name: str) -> str:
        match = re.search(rf'{name}\s*=\s*"([^"]*)"', self.src)
        self.assertIsNotNone(match, f"missing ProviderEngine.{name}")
        return match.group(1)

    @staticmethod
    def trim(value: str) -> str:
        return (value or "").strip().rstrip("/")

    def build_gemini_url(self, base: str, model: str, key: str) -> str:
        base = self.trim(base) or self.constant("GEMINI_BASE_URL")
        model = (model or "").strip() or self.constant("GEMINI_DEFAULT_MODEL")
        from urllib.parse import quote_plus
        enc = lambda s: quote_plus(s, safe="")  # mirrors URLEncoder.encode(UTF-8)
        if ":generateContent" in base:
            url = base
        elif base.endswith("/models"):
            url = f"{base}/{enc(model)}:generateContent"
        else:
            url = f"{base}/models/{enc(model)}:generateContent"
        key = (key or "").strip()
        if key:
            url += ("&" if "?" in url else "?") + "key=" + enc(key)
        return url

    def build_openai_url(self, base: str) -> str:
        base = self.trim(base) or self.constant("OPENAI_BASE_URL")
        if base.endswith("/chat/completions"):
            return base
        return base + "/chat/completions"

    def test_presets_and_base_urls(self):
        self.assertEqual(self.constant("GEMINI_BASE_URL"),
                         "https://generativelanguage.googleapis.com/v1beta")
        self.assertEqual(self.constant("OPENROUTER_BASE_URL"), "https://openrouter.ai/api/v1")
        self.assertEqual(self.constant("DEEPSEEK_BASE_URL"), "https://api.deepseek.com/v1")
        self.assertEqual(self.constant("OPENAI_BASE_URL"), "https://api.openai.com/v1")
        self.assertEqual(self.constant("LOCAL_BASE_URL"), "http://127.0.0.1:8080/v1")
        for label in (
            "Gemini REST", "OpenRouter", "DeepSeek", "OpenAI",
            "Claude (OpenRouter)", "Local Server",
        ):
            self.assertIn(label, self.src)
        self.assertIn("HttpURLConnection", self.src)
        self.assertIn("SecureVault.saveKey(context, SecureVault.PROVIDER_API_KEY", self.src)
        self.assertNotIn("Log.", self.src)
        self.assertNotIn("System.out", self.src)

    def test_url_builders(self):
        g = self.build_gemini_url("", "gemini-3.5-flash-lite", "test-key")
        self.assertEqual(
            g,
            "https://generativelanguage.googleapis.com/v1beta/models/"
            "gemini-3.5-flash-lite:generateContent?key=test-key")
        g2 = self.build_gemini_url("https://proxy.example/v1beta/", "custom model", "a+b")
        self.assertEqual(
            g2,
            "https://proxy.example/v1beta/models/custom+model:generateContent?key=a%2Bb")
        g3 = self.build_gemini_url("https://proxy.example/models", "m1", "")
        self.assertEqual(g3, "https://proxy.example/models/m1:generateContent")
        self.assertEqual(self.build_openai_url("http://127.0.0.1:8080/v1"),
                         "http://127.0.0.1:8080/v1/chat/completions")
        self.assertEqual(self.build_openai_url("https://api.deepseek.com/v1/"),
                         "https://api.deepseek.com/v1/chat/completions")
        self.assertEqual(self.build_openai_url("https://openrouter.ai/api/v1/chat/completions"),
                         "https://openrouter.ai/api/v1/chat/completions")
        self.assertEqual(self.build_openai_url(""), "https://api.openai.com/v1/chat/completions")

    def test_keys_encrypted_and_never_hardcoded(self):
        vault = read(JAVA / "SecureVault.java")
        self.assertIn("PROVIDER_API_KEY", vault)
        self.assertIn("enc_provider_api_key", vault)
        self.assertIn("AES/GCM/NoPadding", vault)
        self.assertIn("AndroidKeyStore", vault)
        secret_literal = re.compile(r'"(?:AIza[0-9A-Za-z_-]{20,}|sk-[A-Za-z0-9_-]{20,})"')
        for path in MAIN.rglob("*.java"):
            self.assertIsNone(secret_literal.search(read(path)),
                              f"possible hardcoded API key in {path}")


class RebrandAndVersionTest(unittest.TestCase):
    def test_version_and_rebrand(self):
        strings = read(MAIN / "res" / "values" / "strings.xml")
        self.assertIn('<string name="app_name">Stardive</string>', strings)
        self.assertIn('<string name="app_version">v1.2.0</string>', strings)
        self.assertIn("Stardive Screen Agent", strings)
        self.assertNotIn("SkyPilot", strings)
        manifest = read(MAIN / "AndroidManifest.xml")
        self.assertIn('android:versionCode="14"', manifest)
        self.assertIn('android:versionName="1.2.0"', manifest)
        self.assertIn(".AdFreeAiBrowserActivity", manifest)
        self.assertIn(".StardiveTileService", manifest)
        self.assertNotIn(".SkyPilotTileService", manifest)
        self.assertNotIn("MEDIA_PROJECTION", manifest)
        gradle = read(ROOT / "app" / "build.gradle")
        self.assertIn("versionCode 14", gradle)
        self.assertIn('versionName "1.2.0"', gradle)
        notes = read(JAVA / "StudyNotes.java")
        self.assertIn("/sdcard/Download/Stardive_Notes.md", notes)
        widget = read(MAIN / "res" / "layout" / "skypilot_widget.xml")
        self.assertIn('android:text="Stardive"', widget)
        main = read(JAVA / "MainActivity.java")
        for label in (
            'addSectionLabel(root, "1. Permissions")',
            'addSectionLabel(root, "2. Floating status pill")',
            'addSectionLabel(root, "3. Safety")',
            'addSectionLabel(root, "4. Local agent endpoint")',
            'addSectionLabel(root, "5. API Keys & Continuous Mic")',
            "Open Ad-Free Browser",
            "Save Provider Config",
            "Test Provider",
            "v1.2.0: Instant Voice, 0ms Live Screen Vision & Human Gestures",
            "GUI Grounding: GUI-Owl-1.5",
            "GUI Grounding: UI-TARS-1.5",
            "GUI Grounding: Open-AutoGLM (autoglm-phone)",
            "Gesture: Straight (~90ms)",
            "Gesture: Human Curve (default)",
            "Gesture: Orbit Arc (circular / joystick)",
            "Mode A: Gemini Live audio-to-audio voice (no popup, WebSocket)",
            "Mode B: First-Clause streaming TTS (fast VAD ~400ms + SSE)",
            "0ms pre-cached live screen vision (540p JPEG in RAM)",
        ):
            self.assertIn(label, main)
        self.assertLess(main.index('addSectionLabel(root, "5. API Keys & Continuous Mic")'),
                        main.index("Open Ad-Free Browser"))

    def test_all_xml_well_formed(self):
        for path in (ROOT / "app" / "src" / "main").rglob("*.xml"):
            ET.parse(path)

    def test_workflow_release_is_stardive_v120(self):
        workflow = read(ROOT / ".github" / "workflows" / "build_apk.yml")
        for token in (
            "tag_name: v1.2.0",
            "name: Stardive v1.2.0",
            "stardive-v1.2.0-$KIND.apk",
            "stardive-v1.2.0-${{ steps.apk.outputs.kind }}-apk",
        ):
            self.assertIn(token, workflow)
        self.assertNotIn("skypilot-v1.0.0", workflow)
        self.assertNotIn("SkyPilot", workflow)


if __name__ == "__main__":
    unittest.main()
