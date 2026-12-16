# ============================================================
#  gamemode.py - silent + light while ARC Raiders runs (v2.5)
#
#  Isaac's rule: no FPS cost, no talking over a match.
#  When ARC Raiders is running the cat:
#    - holds reminders / proactive tips / greeting voice
#      in a queue instead of speaking them
#    - pauses the wake-word listener (mic + CPU free)
#    - answers direct messages bubble-only, no voice
#  When the game exits, one short summary of what was held.
#
#  Detection: psutil if installed, else `tasklist` on
#  Windows. Neither = manual only ("game mode on/off").
#  Config: GAME_MODE = True/False.
# ============================================================

import os
import subprocess
import sys
import threading

# Process names ARC Raiders shows up as (lowercase).
# PioneerGame.exe is the actual game binary; the others are
# launcher/store variants. Matched as substrings so versioned
# names still count.
GAME_PROCESS_HINTS = ("arcraiders", "arc raiders", "pioneergame")


def is_game_process(name):
    low = (name or "").strip().lower()
    return any(hint in low for hint in GAME_PROCESS_HINTS)


def _process_names_psutil():
    import psutil
    names = []
    for proc in psutil.process_iter(["name"]):
        try:
            names.append(proc.info.get("name") or "")
        except Exception:
            continue
    return names


def _process_names_tasklist(runner=None):
    runner = runner or subprocess.run
    out = runner(["tasklist", "/FO", "CSV", "/NH"],
                 capture_output=True, text=True, timeout=10)
    names = []
    for line in (out.stdout or "").splitlines():
        # "Image Name","PID",...
        first = line.split('","')[0].strip('" ')
        if first:
            names.append(first)
    return names


def game_running(process_names=None, platform=None, runner=None):
    """True if ARC Raiders looks like it is running.

    process_names injectable for tests. Never raises: any
    detection failure reads as "not running" so the cat
    never goes silent by accident.
    """
    try:
        if process_names is None:
            try:
                process_names = _process_names_psutil()
            except ImportError:
                platform = sys.platform if platform is None else platform
                if not platform.startswith("win"):
                    return False
                process_names = _process_names_tasklist(runner=runner)
        return any(is_game_process(n) for n in process_names)
    except Exception:
        return False


class GameMode:
    """Tracks game state + the held-messages queue.

    detector() -> bool injectable for tests. on_enter() /
    on_exit(held_messages) callbacks fire on transitions.
    Manual override beats detection until set back to auto:
      set_manual(True)  - "game mode on"
      set_manual(False) - "game mode off"
      set_manual(None)  - back to auto-detect
    """

    def __init__(self, enabled=True, detector=None,
                 on_enter=None, on_exit=None, poll_seconds=10):
        self.enabled = enabled
        self.detector = detector or game_running
        self.on_enter = on_enter
        self.on_exit = on_exit
        self.poll_seconds = poll_seconds
        self.manual = None        # None=auto, True/False=forced
        self._detected = False
        self._queue = []
        self._lock = threading.Lock()
        self._stop = threading.Event()
        self._thread = None

    @property
    def active(self):
        if not self.enabled:
            return False
        if self.manual is not None:
            return self.manual
        return self._detected

    # ---------- held messages ----------

    def hold(self, message):
        """Queue a message instead of speaking it.
        Returns True if held (game mode on), False if the
        caller should deliver it now."""
        if not self.active or not message:
            return False
        with self._lock:
            self._queue.append(str(message))
        return True

    def drain(self):
        """Take all held messages (oldest first), clear queue."""
        with self._lock:
            held, self._queue = self._queue, []
        return held

    def summary(self):
        """One short post-game summary, or '' if nothing held."""
        held = self.drain()
        if not held:
            return ""
        if len(held) == 1:
            return f"While you played: {held[0]}"
        lines = [f"While you played, {len(held)} things waited:"]
        lines += [f"- {m}" for m in held]
        return "\n".join(lines)

    # ---------- state changes ----------

    def _transition(self, was_active):
        now_active = self.active
        if now_active and not was_active and self.on_enter:
            try:
                self.on_enter()
            except Exception:
                pass
        elif was_active and not now_active and self.on_exit:
            try:
                self.on_exit(self.drain())
            except Exception:
                pass

    def set_manual(self, value):
        """Force on/off, or None for auto. Returns a reply."""
        was = self.active
        self.manual = value
        self._transition(was)
        if value is True:
            return ("Game mode on. I'll stay silent and hold "
                    "everything until you say 'game mode off'.")
        if value is False:
            return "Game mode off. Back to normal, Isaac."
        return "Game mode auto: I watch for ARC Raiders myself."

    def poll_once(self):
        """One detection check. Returns active state."""
        was = self.active
        try:
            self._detected = bool(self.detector())
        except Exception:
            self._detected = False
        self._transition(was)
        return self.active

    def start(self):
        if not self.enabled or (self._thread
                                and self._thread.is_alive()):
            return
        self._stop.clear()
        self._thread = threading.Thread(target=self._loop,
                                        daemon=True)
        self._thread.start()

    def stop(self):
        self._stop.set()

    def _loop(self):
        while not self._stop.is_set():
            self.poll_once()
            self._stop.wait(self.poll_seconds)
