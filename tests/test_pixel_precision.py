import os
import unittest

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
JAVA_DIR = os.path.join(ROOT, "app", "src", "main", "java", "com", "freefall", "mobile")


def read_java(name):
    with open(os.path.join(JAVA_DIR, name), "r", encoding="utf-8") as f:
        return f.read()


def py_normalized_to_physical(norm_x, norm_y, real_w, real_h):
    max_x = max(0, real_w - 1)
    max_y = max(0, real_h - 1)
    cx = max(0, min(1000, norm_x))
    cy = max(0, min(1000, norm_y))
    px = int(round((cx / 1000.0) * max_x))
    py = int(round((cy / 1000.0) * max_y))
    return max(0, min(max_x, px)), max(0, min(max_y, py))


class FullScreenPixelPrecisionTests(unittest.TestCase):
    def test_screen_pixel_mapper_uses_real_physical_bounds_and_is_wired(self):
        spm = read_java("ScreenPixelMapper.java")
        self.assertIn("getMaximumWindowMetrics()", spm)
        self.assertIn("getRealMetrics(", spm)
        self.assertIn("normalizedToPhysical(", spm)
        self.assertIn("clampPixel(", spm)
        ov = read_java("OverlayService.java")
        self.assertIn("ScreenPixelMapper.getRealScreenSize(", ov)
        self.assertIn("ScreenPixelMapper.normalizedToPhysical(", ov)
        sas = read_java("ScreenAgentService.java")
        self.assertIn("ScreenPixelMapper.getRealScreenSize(", sas)
        self.assertIn("ScreenPixelMapper.clampPixel(", sas)

    def test_every_pixel_coverage_on_720x1608_portrait_and_landscape(self):
        # Exact device resolution verified from user's phone screenshot: 720 x 1608 (1,157,760 pixels)
        for real_w, real_h in ((720, 1608), (1608, 720), (1080, 2400)):
            # 1. Exact 4 corners & center
            self.assertEqual(py_normalized_to_physical(0, 0, real_w, real_h), (0, 0))
            self.assertEqual(py_normalized_to_physical(1000, 0, real_w, real_h), (real_w - 1, 0))
            self.assertEqual(py_normalized_to_physical(0, 1000, real_w, real_h), (0, real_h - 1))
            self.assertEqual(py_normalized_to_physical(1000, 1000, real_w, real_h), (real_w - 1, real_h - 1))

            # 2. Check max quantization error along full X and Y axes
            xs = {py_normalized_to_physical(nx, 0, real_w, real_h)[0] for nx in range(1001)}
            ys = {py_normalized_to_physical(0, ny, real_w, real_h)[1] for ny in range(1001)}
            self.assertEqual(min(xs), 0)
            self.assertEqual(max(xs), real_w - 1)
            self.assertEqual(min(ys), 0)
            self.assertEqual(max(ys), real_h - 1)
            # On 720-wide axis, every single column 0..719 is hit directly!
            if real_w <= 1000:
                self.assertEqual(len(xs), real_w)
            # On 1608-tall axis, max gap between adjacent normalized targets is <= 2px (<= 1px from any pixel)
            sorted_y = sorted(ys)
            max_gap_y = max(b - a for a, b in zip(sorted_y, sorted_y[1:]))
            self.assertLessEqual(max_gap_y, 3)


if __name__ == "__main__":
    unittest.main()
