# ============================================================
#  tray.py - system tray icon, OPTIONAL (v3.0)
#
#  Right-click the blue cat in the Windows tray: Talk, Type,
#  Settings, Start with Windows, Close. Needs pystray +
#  Pillow (Pillow is already core):
#      pip install pystray
#  Not installed = quietly off; the floating cat and its
#  right-click menu still do everything. No cmd window is
#  needed either way: run with pythonw (see README), and
#  start-with-Windows already launches pythonw.
# ============================================================

import os
import threading

HERE = os.path.dirname(os.path.abspath(__file__))


def tray_available():
    try:
        import pystray  # noqa: F401
        from PIL import Image  # noqa: F401
        return True
    except Exception:
        return False


def _icon_image():
    """Nova head icon (assets/nova.png) if present, else
    the idle sprite, else a blue disc."""
    from PIL import Image, ImageDraw
    for name in ("nova.png", "pose-idle.png"):
        sprite = os.path.join(HERE, "assets", name)
        try:
            return (Image.open(sprite).convert("RGBA")
                    .resize((64, 64)))
        except Exception:
            continue
    try:
        raise FileNotFoundError("no sprite")
    except Exception:
        img = Image.new("RGBA", (64, 64), (0, 0, 0, 0))
        draw = ImageDraw.Draw(img)
        draw.ellipse((6, 6, 58, 58), fill=(30, 144, 255, 255))
        draw.ellipse((20, 24, 28, 34), fill=(10, 30, 60, 255))
        draw.ellipse((36, 24, 44, 34), fill=(10, 30, 60, 255))
        return img


class TrayIcon:
    """actions: dict name -> callable (talk/type/settings/
    start_with_windows/stop_starting_with_windows/close).
    Callbacks run on the tray thread; main.py marshals them
    onto the tkinter thread with root.after."""

    def __init__(self, actions=None, enabled=True):
        self.actions = actions or {}
        self.enabled = bool(enabled)
        self._icon = None
        self._thread = None

    @property
    def running(self):
        return self._icon is not None

    def start(self):
        """Returns (ok, message). Never raises."""
        if not self.enabled:
            return False, "Tray off in config."
        if self.running:
            return True, "Tray already on."
        if not tray_available():
            return False, ("Tray needs: pip install pystray "
                           "(optional - cat menu still works).")
        try:
            import pystray

            def item(label, key):
                fn = self.actions.get(key)
                if not fn:
                    return None
                return pystray.MenuItem(
                    label, lambda icon, _item, f=fn: f())

            items = [i for i in (
                item("Talk to Nova (xs)", "talk"),
                item("Type instead...", "type"),
                item("Settings (config.py)", "settings"),
                item("Install desktop icon + autostart",
                     "install_icon"),
                item("Start with Windows", "start_with_windows"),
                item("Stop starting with Windows",
                     "stop_starting_with_windows"),
                item("Close xs", "close"),
            ) if i is not None]
            self._icon = pystray.Icon(
                "desktop-cat", _icon_image(),
                "Nova - say 'Nova, ...'", pystray.Menu(*items))
            self._thread = threading.Thread(
                target=self._icon.run, daemon=True)
            self._thread.start()
            return True, "Tray icon on."
        except Exception as exc:
            self._icon = None
            return False, f"Tray couldn't start: {exc}"

    def stop(self):
        if self._icon:
            try:
                self._icon.stop()
            except Exception:
                pass
            self._icon = None
