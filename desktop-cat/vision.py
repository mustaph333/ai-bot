# ============================================================
#  vision.py - the cat's eyes (v3.1 fast loop)
#
#  Screenshot with Pillow ImageGrab (Pillow is already a
#  required library), shrunk to save bandwidth, sent to
#  Gemini vision by brain.py. Read-only: looking never
#  clicks. A click is only a plan Isaac approves (dry-run),
#  and clicking itself needs optional pyautogui.
#
#  v3.1: fast screenshots (smaller), grayscale fingerprints
#  for screenshot-diff (Gemini is only called when the
#  screen actually changed), and circle-crop for the
#  draw-a-circle teach mode.
# ============================================================

import base64
import io

MAX_WIDTH = 1280       # enough for Gemini to read text
FAST_WIDTH = 960       # fast agent loop: smaller = quicker
FINGERPRINT_SIZE = (32, 18)


def grab_image():
    """Full-screen PIL image or None. Never raises."""
    try:
        from PIL import ImageGrab
    except ImportError:
        return None
    try:
        return ImageGrab.grab()
    except Exception:
        return None


def _jpeg_bytes(img, max_width, quality=80):
    if img.width > max_width:
        ratio = max_width / img.width
        img = img.resize((max_width, int(img.height * ratio)))
    buf = io.BytesIO()
    img.convert("RGB").save(buf, format="JPEG", quality=quality)
    return buf.getvalue()


def _encode(img, max_width):
    return base64.b64encode(
        _jpeg_bytes(img, max_width)).decode("ascii")


def fingerprint_image(img):
    """32x18 grayscale bytes: cheap screen-change detector."""
    if img is None:
        return None
    try:
        small = img.convert("L").resize(FINGERPRINT_SIZE)
        return small.tobytes()
    except Exception:
        return None


def take_screenshot(max_width=MAX_WIDTH):
    """Return (jpeg_base64, (width, height)) or (None, None).

    Width/height are the REAL screen size, needed to turn the
    model's 0-1000 click coordinates into real pixels.
    """
    img = grab_image()
    if img is None:
        return None, None
    return _encode(img, max_width), img.size


def screenshot_with_fingerprint(max_width=FAST_WIDTH):
    """(jpeg_base64, real_size, fingerprint) for the fast
    agent loop / live watch. One grab, three uses."""
    img = grab_image()
    if img is None:
        return None, None, None
    return _encode(img, max_width), img.size, \
        fingerprint_image(img)


def frame_with_fingerprint(max_width=FAST_WIDTH, quality=75):
    """(jpeg_bytes, real_size, fingerprint) for streaming
    vision: Live API wants raw JPEG bytes, the frame-loop
    fallback base64s them. One grab, three uses."""
    img = grab_image()
    if img is None:
        return None, None, None
    return (_jpeg_bytes(img, max_width, quality), img.size,
            fingerprint_image(img))


def crop_bbox(bbox, max_width=1000, pad=24):
    """Screenshot cropped to a circled region (real pixels).
    Returns (jpeg_base64, crop_size) or (None, None)."""
    img = grab_image()
    if img is None or not bbox:
        return None, None
    x0, y0, x1, y1 = [int(v) for v in bbox]
    left = max(0, min(x0, x1) - pad)
    top = max(0, min(y0, y1) - pad)
    right = min(img.width, max(x0, x1) + pad)
    bottom = min(img.height, max(y0, y1) + pad)
    if right - left < 8 or bottom - top < 8:
        return None, None
    crop = img.crop((left, top, right, bottom))
    return _encode(crop, max_width), crop.size


def to_pixels(x1000, y1000, screen_size):
    """Model coordinates (0-1000) -> real screen pixels."""
    width, height = screen_size
    x = int(max(0, min(1000, x1000)) / 1000 * width)
    y = int(max(0, min(1000, y1000)) / 1000 * height)
    # Keep inside the screen even at the far edge.
    return min(x, width - 1), min(y, height - 1)
