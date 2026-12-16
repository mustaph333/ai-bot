# ============================================================
#  vision.py - the cat's eyes (v2)
#
#  Screenshot with Pillow ImageGrab (Pillow is already a
#  required library), shrunk to save bandwidth, sent to
#  Gemini vision by brain.py. Read-only: looking never
#  clicks. A click is only a plan Isaac approves (dry-run),
#  and clicking itself needs optional pyautogui.
# ============================================================

import base64
import io

MAX_WIDTH = 1280  # enough for Gemini to read text, small to send


def take_screenshot():
    """Return (jpeg_base64, (width, height)) or (None, None).

    Width/height are the REAL screen size, needed to turn the
    model's 0-1000 click coordinates into real pixels.
    """
    try:
        from PIL import ImageGrab
    except ImportError:
        return None, None
    try:
        img = ImageGrab.grab()
    except Exception:
        return None, None
    if img is None:
        return None, None
    real_size = img.size
    if img.width > MAX_WIDTH:
        ratio = MAX_WIDTH / img.width
        img = img.resize((MAX_WIDTH, int(img.height * ratio)))
    buf = io.BytesIO()
    img.convert("RGB").save(buf, format="JPEG", quality=80)
    return base64.b64encode(buf.getvalue()).decode("ascii"), real_size


def to_pixels(x1000, y1000, screen_size):
    """Model coordinates (0-1000) -> real screen pixels."""
    width, height = screen_size
    x = int(max(0, min(1000, x1000)) / 1000 * width)
    y = int(max(0, min(1000, y1000)) / 1000 * height)
    # Keep inside the screen even at the far edge.
    return min(x, width - 1), min(y, height - 1)
