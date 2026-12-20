"""Unit/static tests for Stardive v1.2.0 features.

Covers:
  (a) WindMouse curved path generation + safe-box Gaussian jitter clamping
  (b) Fast-VAD / SSE / First-Clause TTS streaming splitter
  (c) 0-1000 normalized GUI coordinate parser + GUI-grounding presets
  (d) zero MediaProjection / InkOverlay / floating-orb regression guard
  (e) v1.2.0 version, Quick Settings tile and Section 5 integration guards

The Java algorithms are pure and deterministic, so the tests include exact
Python mirrors of the pure helper functions plus source-level guards that keep
the Java implementation constants and call sites aligned.
"""
import math
import random
import re
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
MAIN = ROOT / "app" / "src" / "main"
JAVA = MAIN / "java" / "com" / "freefall" / "mobile"


def read(path: Path) -> str:
    return path.read_text(encoding="utf-8")


# ---------------------------------------------------------------- (a) WindMouse

def windmouse_points(start_x, start_y, dest_x, dest_y, rng):
    """Python mirror of HumanGestureEngine.windMousePoints."""
    gravity, wind = 9.0, 3.0
    max_step, damped_distance = 15.0, 12.0
    sqrt3, sqrt5 = math.sqrt(3.0), math.sqrt(5.0)
    points = [(start_x, start_y)]
    x, y = float(start_x), float(start_y)
    vx = vy = wx = wy = 0.0
    for _ in range(1200):
        dist = math.hypot(dest_x - x, dest_y - y)
        if dist < 1.0:
            break
        wind_current = min(wind, dist)
        if dist >= damped_distance:
            wx = wx / sqrt3 + (2.0 * rng.random() - 1.0) * wind_current / sqrt5
            wy = wy / sqrt3 + (2.0 * rng.random() - 1.0) * wind_current / sqrt5
        else:
            wx /= sqrt3
            wy /= sqrt3
            if max_step < 3.0:
                max_step = rng.random() * 3.0 + 3.0
            else:
                max_step /= sqrt5
        vx += wx + gravity * (dest_x - x) / dist
        vy += wy + gravity * (dest_y - y) / dist
        velocity = math.hypot(vx, vy)
        if velocity > max_step:
            clip = max_step / 2.0 + rng.random() * max_step / 2.0
            vx = (vx / velocity) * clip
            vy = (vy / velocity) * clip
        prev_x, prev_y = x, y
        x += vx
        y += vy
        move_x = int(math.floor(x + 0.5)) if x >= 0 else int(math.ceil(x - 0.5))
        move_y = int(math.floor(y + 0.5)) if y >= 0 else int(math.ceil(y - 0.5))
        prev_mx = int(math.floor(prev_x + 0.5)) if prev_x >= 0 else int(math.ceil(prev_x - 0.5))
        prev_my = int(math.floor(prev_y + 0.5)) if prev_y >= 0 else int(math.ceil(prev_y - 0.5))
        if prev_mx != move_x or prev_my != move_y:
            points.append((move_x, move_y))
    last_x, last_y = points[-1]
    if math.hypot(last_x - dest_x, last_y - dest_y) > 0.5:
        points.append((dest_x, dest_y))
    return points


def jitter_in_safe_box(x, y, left, top, right, bottom, density, rng, sigma_dp=4.0):
    """Python mirror of HumanGestureEngine.jitterPointInSafeBox."""
    sigma = sigma_dp * (1.0 if density <= 0.0 else density)
    jx = x + rng.gauss(0.0, 1.0) * sigma
    jy = y + rng.gauss(0.0, 1.0) * sigma
    if right < left:
        left, right = right, left
    if bottom < top:
        top, bottom = bottom, top
    if right - left > 0.02:
        jx = max(left + 0.01, min(right - 0.01, jx))
    else:
        jx = left
    if bottom - top > 0.02:
        jy = max(top + 0.01, min(bottom - 0.01, jy))
    else:
        jy = top
    return jx, jy


class WindMouseGestureTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.src = read(JAVA / "HumanGestureEngine.java")

    def test_windmouse_constants_and_path_builders(self):
        for token in (
            'MODE_STRAIGHT = "straight"',
            'MODE_HUMAN_CURVE = "human_curve"',
            'MODE_ORBIT_ARC = "orbit_arc"',
            "GRAVITY = 9f",
            "WIND = 3f",
            "MAX_STEP = 15f",
            "DAMPED_DISTANCE = 12f",
            "JITTER_SIGMA_DP = 4f",
            "STRAIGHT_TAP_MS = 90L",
            "HUMAN_TAP_MIN_MS = 55L",
            "HUMAN_TAP_MAX_MS = 115L",
            "windMousePoints(",
            "cubicTo(",
            "path.arcTo(",
            "GestureDescription.StrokeDescription",
            "nextGaussian()",
            "Math.max(left + 0.01f, Math.min(right - 0.01f, jx))",
            "Math.max(top + 0.01f, Math.min(bottom - 0.01f, jy))",
            "tapDurationMs(",
            "planTap(",
            "planSwipe(",
        ):
            self.assertIn(token, self.src, f"missing gesture token {token!r}")

    def test_windmouse_curved_path_is_not_straight_and_reaches_target(self):
        points = windmouse_points(100, 100, 800, 1200, random.Random(42))
        self.assertGreater(len(points), 8, "WindMouse should emit a multi-point path")
        self.assertEqual(points[0], (100, 100))
        self.assertLess(math.hypot(points[-1][0] - 800, points[-1][1] - 1200), 2.0)
        # Intermediate points should not all lie on the straight line.
        x1, y1 = 100, 100
        x2, y2 = 800, 1200
        line_len = math.hypot(x2 - x1, y2 - y1)
        max_deviation = 0.0
        for px, py in points[1:-1]:
            dev = abs((y2 - y1) * px - (x2 - x1) * py + x2 * y1 - y2 * x1) / line_len
            max_deviation = max(max_deviation, dev)
        self.assertGreater(max_deviation, 0.5, "path should be visibly curved")
        # Consecutive distinct rounded waypoints are preserved.
        self.assertTrue(any(points[i] != points[i - 1] for i in range(1, len(points))))

    def test_safe_box_jitter_is_clamped_strictly_inside_target(self):
        left, top, right, bottom = 100.0, 200.0, 140.0, 240.0
        cx, cy = 120.0, 220.0
        rng = random.Random(7)
        moved = False
        for _ in range(500):
            jx, jy = jitter_in_safe_box(cx, cy, left, top, right, bottom, 2.75, rng)
            self.assertGreaterEqual(jx, left + 0.01)
            self.assertLessEqual(jx, right - 0.01)
            self.assertGreaterEqual(jy, top + 0.01)
            self.assertLessEqual(jy, bottom - 0.01)
            if abs(jx - cx) > 0.001 or abs(jy - cy) > 0.001:
                moved = True
        self.assertTrue(moved, "Gaussian jitter should not collapse to the center")
        # Degenerate safe box collapses to the edge coordinate.
        jx, jy = jitter_in_safe_box(cx, cy, 50.0, 60.0, 50.0, 60.0, 1.0, rng)
        self.assertEqual((jx, jy), (50.0, 60.0))


# ------------------------------------------------- (b) First-Clause streaming TTS

def split_first_clause(text):
    """Python mirror of FastVadStreamingVoice.splitFirstClause."""
    raw = text or ""
    trimmed = raw.lstrip()
    if not trimmed:
        return "", "", False
    punct = -1
    for i, c in enumerate(trimmed):
        if c in ".!?,":
            punct = i
            break
    if punct >= 0:
        clause = trimmed[:punct + 1].strip()
        rest = trimmed[punct + 1:].strip()
        if clause:
            return clause, rest, True
    words = 0
    end = -1
    in_word = False
    for i, c in enumerate(trimmed):
        if c.isspace():
            if in_word:
                in_word = False
                if words >= 5 and end < 0:
                    end = i
                    break
        else:
            if not in_word:
                in_word = True
                words += 1
    if end < 0 and in_word and words >= 5:
        end = len(trimmed)
    if end > 0:
        clause = trimmed[:end].strip()
        rest = trimmed[end:].strip()
        if clause:
            return clause, rest, True
    return "", trimmed, False


class StreamingTtsBuffer:
    """Python mirror of FastVadStreamingVoice.StreamingTtsBuffer."""

    def __init__(self):
        self.buffer = ""
        self.first_emitted = False

    def append(self, delta):
        ready = []
        if delta:
            self.buffer += delta
        if not self.first_emitted:
            clause, rest, complete = split_first_clause(self.buffer)
            if complete:
                ready.append(clause)
                self.buffer = rest
                self.first_emitted = True
        if self.first_emitted:
            ready.extend(self._drain())
        return ready

    def _drain(self):
        ready = []
        while True:
            cut = -1
            for i, c in enumerate(self.buffer):
                if c in ".!?,":
                    cut = i
                    break
            if cut < 0:
                break
            clause = self.buffer[:cut + 1].strip()
            if clause:
                ready.append(clause)
            self.buffer = self.buffer[cut + 1:].strip()
        return ready

    def flush(self):
        rest = self.buffer.strip()
        self.buffer = ""
        return [rest] if rest else []


class FirstClauseStreamingTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.src = read(JAVA / "FastVadStreamingVoice.java")

    def test_fast_vad_sse_and_first_clause_constants(self):
        for token in (
            "VAD_SILENCE_MIN_MS = 350L",
            "VAD_SILENCE_MAX_MS = 450L",
            "VAD_SILENCE_MS = 400L",
            "FIRST_CLAUSE_MIN_WORDS = 4",
            "FIRST_CLAUSE_MAX_WORDS = 6",
            "FIRST_CLAUSE_WORDS = 5",
            'CLAUSE_PUNCTUATION = ".!?,"',
            'SSE_DATA_PREFIX = "data:"',
            'SSE_DONE = "[DONE]"',
            "splitFirstClause(",
            "splitClauses(",
            "StreamingTtsBuffer",
            "SseParser",
            "extractDelta(",
        ):
            self.assertIn(token, self.src, f"missing streaming token {token!r}")

    def test_first_clause_splits_on_punctuation_or_five_words(self):
        self.assertEqual(split_first_clause("Hi there, how are you?"),
                         ("Hi there,", "how are you?", True))
        self.assertEqual(split_first_clause("Hello!"), ("Hello!", "", True))
        self.assertEqual(split_first_clause("one two three four five six"),
                         ("one two three four five", "six", True))
        self.assertEqual(split_first_clause("one two three four"),
                         ("", "one two three four", False))
        self.assertEqual(split_first_clause("   "), ("", "", False))

    def test_incremental_stream_emits_first_clause_before_rest_arrives(self):
        buf = StreamingTtsBuffer()
        self.assertEqual(buf.append("Hello there"), [])
        self.assertEqual(buf.append(" my"), [])
        self.assertEqual(buf.append(" friend"), [])
        # Fifth word arrives -> first clause emitted immediately mid-stream.
        self.assertEqual(buf.append(" how"), ["Hello there my friend how"])
        # Later punctuation emits the next sentence as soon as '?' arrives.
        self.assertEqual(buf.append(" are you? nice to meet"),
                         ["are you?"])
        self.assertEqual(buf.flush(), ["nice to meet"])
        self.assertEqual(buf.flush(), [])

    def test_complete_reply_sentence_splitting(self):
        self.assertEqual(split_first_clause("Sure, I can help you now"),
                         ("Sure,", "I can help you now", True))
        # Verify Java OverlayService uses streaming sessions and ProviderEngine SSE.
        overlay = read(JAVA / "OverlayService.java")
        for token in ("startStreamingByokReply", "streamOpenAi",
                      "StreamingTtsBuffer", "FastVadStreamingVoice.splitClauses",
                      "startStreaming(", "enqueueClause(", "VAD_SILENCE_MS"):
            self.assertIn(token, overlay, f"missing overlay streaming token {token!r}")
        provider = read(JAVA / "ProviderEngine.java")
        for token in ("streamOpenAi(", "FastVadStreamingVoice.SseParser.extractDelta",
                      "FastVadStreamingVoice.SseParser.isDone"):
            self.assertIn(token, provider, f"missing provider SSE token {token!r}")


# ---------------------------------------------- (c) 0-1000 GUI coordinate parser

def parse_pair(raw):
    if not raw or not raw.strip():
        return None
    values = [float(v) for v in re.findall(r"-?\d+(?:\.\d+)?", raw)[:2]]
    return values if len(values) == 2 else None


def normalized_to_pixels(nx, ny, screen_w, screen_h):
    w = max(1, screen_w)
    h = max(1, screen_h)
    cx = max(0.0, min(1000.0, nx))
    cy = max(0.0, min(1000.0, ny))
    px = int(math.floor(cx / 1000.0 * w + 0.5))
    py = int(math.floor(cy / 1000.0 * h + 0.5))
    px = max(0, min(w - 1, px))
    py = max(0, min(h - 1, py))
    return px, py


class GuiCoordinateParserTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.src = read(JAVA / "GuiCoordinateParser.java")

    def test_parser_constants_and_retry_wiring(self):
        self.assertRegex(self.src, r"NORMALIZED_MAX\s*=\s*1000\.0")
        self.assertRegex(self.src, r"CHECK_THEN_ACT_MS\s*=\s*400L")
        self.assertRegex(self.src, r"ZOOM_FACTOR\s*=\s*2")
        self.assertRegex(self.src, r"ZOOM_RETRY_LIMIT\s*=\s*2")
        for token in ("parsePair(", "normalizedToPixels(", "parsePoint(",
                      "normalizeDecision(", "visual_fallback", "normalized_1000",
                      "zoomRegionForPoint(", "shouldRetryWithZoom("):
            self.assertIn(token, self.src, f"missing coordinate parser token {token!r}")
        runner = read(JAVA / "AgentRunner.java")
        for token in ("shouldRetryWithZoom", "zoom_region", "ZOOM_RETRY_LIMIT",
                      "normalized_1000", "visual_fallback"):
            self.assertIn(token, runner, f"missing AgentRunner retry token {token!r}")
        provider = read(JAVA / "ProviderEngine.java")
        for token in ("PRESET_GUI_OWL", "PRESET_UI_TARS", "PRESET_AUTOGLM",
                      "GUI-Owl-1.5", "UI-TARS-1.5", "Open-AutoGLM",
                      "autoglm-phone", "gui-owl-1.5", "ui-tars-1.5"):
            self.assertIn(token, provider, f"missing GUI grounding token {token!r}")

    def test_parse_pair_and_normalized_mapping(self):
        self.assertEqual(parse_pair("(500, 250)"), [500.0, 250.0])
        self.assertEqual(parse_pair("x=750 y=1000"), [750.0, 1000.0])
        self.assertIsNone(parse_pair("nope"))
        self.assertEqual(normalized_to_pixels(0, 0, 1080, 2400), (0, 0))
        self.assertEqual(normalized_to_pixels(500, 250, 1080, 2400), (540, 600))
        self.assertEqual(normalized_to_pixels(500, 500, 1080, 2400), (540, 1200))
        # Right/bottom edge clamps to the last valid pixel.
        self.assertEqual(normalized_to_pixels(1000, 1000, 1080, 2400), (1079, 2399))
        # Out-of-grid values are clamped to 0..1000 before scaling.
        self.assertEqual(normalized_to_pixels(-50, 1200, 1080, 2400), (0, 2399))
        # 0-1000 grid on a 720x1600 display.
        self.assertEqual(normalized_to_pixels(250, 750, 720, 1600), (180, 1200))


# ------------------------- (d) zero MediaProjection / InkOverlay / orb guard

class V120RegressionGuardTest(unittest.TestCase):
    def test_zero_media_projection_ink_overlay_or_floating_orb(self):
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
            "TYPE_APPLICATION_OVERLAY_ORB",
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
        # No Kotlin or third-party reference code copied into the Android app.
        self.assertEqual(list((MAIN / "java").rglob("*.kt")), [])
        # No floating orb classes or drawables remain.
        self.assertEqual(list(JAVA.glob("*Orb*")), [])
        self.assertEqual(list(JAVA.glob("*orb*")), [])
        for res in (MAIN / "res").rglob("*"):
            self.assertNotIn("orb", res.name.lower(), f"orb resource still present: {res}")

    def test_only_stardive_pill_and_v120_components_wired(self):
        pill = read(JAVA / "StatusBarIslandOverlay.java")
        for token in ("132f", "32f", "0xFF000000", '"Stardive"'):
            self.assertIn(token, pill, f"missing pill token {token!r}")
        overlay = read(JAVA / "OverlayService.java")
        for token in ("new StatusBarIslandOverlay(this)",
                      "LiveAudioSocketClient",
                      "startLiveAudioMode(",
                      "stopLiveAudioMode(",
                      "executeLiveTool(",
                      "startStreamingByokReply(",
                      "StardiveTileService.class",
                      "FLAG_NOT_FOCUSABLE",
                      "FLAG_LAYOUT_IN_SCREEN"):
            self.assertIn(token, overlay, f"missing OverlayService token {token!r}")

        live = read(JAVA / "LiveAudioSocketClient.java")
        for token in ("BidiGenerateContent", "INPUT_SAMPLE_RATE = 16000",
                      "OUTPUT_SAMPLE_RATE = 24000", "AudioRecord", "AudioTrack",
                      "SCREEN_FRAME_MIN_INTERVAL_MS = 1200L", "flushAudioTrack",
                      "functionDeclarations", "functionResponses",
                      '"tap_id"', '"human_tap"', '"human_swipe"',
                      '"type_text"', '"scroll"', '"open_adfree_browser"'):
            self.assertIn(token, live, f"missing LiveAudioSocketClient token {token!r}")

        cache = read(JAVA / "LiveScreenCache.java")
        for token in ("MAX_FRAME_DIMENSION = 540", "JPEG_QUALITY = 58",
                      "MIN_CAPTURE_INTERVAL_MS = 1100L", "takeScreenshot",
                      "TYPE_WINDOW_STATE_CHANGED", "TYPE_WINDOW_CONTENT_CHANGED",
                      "onAccessibilityEvent", "getFreshFrameBase64",
                      "getScreenHash", "isProtectedScreenActive"):
            self.assertIn(token, cache, f"missing LiveScreenCache token {token!r}")

        tile = read(JAVA / "StardiveTileService.java")
        for token in ("extends TileService", "onClick()", "OverlayService.isRunning()",
                      'running ? "Stardive ON" : "Stardive"'):
            self.assertIn(token, tile, f"missing StardiveTileService token {token!r}")

    def test_version_manifest_sections_and_xml(self):
        strings = read(MAIN / "res" / "values" / "strings.xml")
        self.assertIn('<string name="app_version">v1.7.0</string>', strings)
        manifest = read(MAIN / "AndroidManifest.xml")
        self.assertIn('android:versionCode="19"', manifest)
        self.assertIn('android:versionName="1.7.0"', manifest)
        self.assertIn(".StardiveTileService", manifest)
        self.assertIn("BIND_QUICK_SETTINGS_TILE", manifest)
        self.assertNotIn(".SkyPilotTileService", manifest)
        self.assertNotIn("MEDIA_PROJECTION", manifest)
        gradle = read(ROOT / "app" / "build.gradle")
        self.assertIn("versionCode 19", gradle)
        self.assertIn('versionName "1.7.0"', gradle)

        main = read(JAVA / "MainActivity.java")
        for label in (
            'addSectionLabel(root, "1. Permissions")',
            'addSectionLabel(root, "2. Floating status pill")',
            'addSectionLabel(root, "3. Safety")',
            'addSectionLabel(root, "4. Local agent endpoint")',
            'addSectionLabel(root, "5. API Keys & Continuous Mic")',
        ):
            self.assertIn(label, main)
        section5 = main.index('addSectionLabel(root, "5. API Keys & Continuous Mic")')
        section4 = main.index('addSectionLabel(root, "4. Local agent endpoint")')
        self.assertLess(section4, section5)
        for label in (
            "GUI Grounding: GUI-Owl-1.5",
            "GUI Grounding: UI-TARS-1.5",
            "GUI Grounding: Open-AutoGLM (autoglm-phone)",
            "Gesture: Straight (~90ms)",
            "Gesture: Human Curve (default)",
            "Gesture: Orbit Arc (circular / joystick)",
            "Mode A: Gemini Live audio-to-audio voice",
            "Mode B: First-Clause streaming TTS",
            "0ms pre-cached live screen vision",
        ):
            self.assertIn(label, main)
        for path in (MAIN).rglob("*.xml"):
            ET.parse(path)


if __name__ == "__main__":
    unittest.main()
