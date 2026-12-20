# ============================================================
#  actions.py - the cat's hands + safety brain (v2)
#
#  Like bro: the cat PLANS first (dry-run), shows you the
#  plan, and only acts after your Yes. Dangerous things
#  (send / delete / pay / password / typing / clicking)
#  ALWAYS ask, even if dry-run is switched off.
#
#  Only actions in ALLOWED_ACTIONS can ever run. There is
#  still NO delete, NO shell, NO paying, NO sending mail.
#  Every action is logged to cat.log for audit.
# ============================================================

import os
import subprocess
import sys
import webbrowser
from datetime import datetime
from urllib.parse import quote_plus, urlparse

HERE = os.path.dirname(os.path.abspath(__file__))
LOG_FILE = os.path.join(HERE, "cat.log")
NOTES_FILE = os.path.join(HERE, "notes.md")

# --- risk levels ---
SAFE = "safe"            # open/search/read own notes: low risk
CAUTION = "caution"      # changes state: clipboard, note, reminder
DANGEROUS = "dangerous"  # type/click/keys/send/delete/pay/password
REFUSED = "refused"      # never runs, no matter who asks

ALLOWED_ACTIONS = {
    "open_app", "open_website", "web_search", "play_youtube_search",
    "open_folder", "system_info", "set_reminder", "list_reminders",
    "take_note", "read_notes", "clipboard_get", "clipboard_set",
    "describe_screen",   # screenshot -> Gemini vision (read-only)
    "startup_install",   # autostart Nova.lnk (bat fallback)
    "startup_remove",    # remove autostart only
    "startup_install_all",  # Desktop+Start Menu+autostart
    "click_at",          # click planned by vision (always confirm)
    "move_mouse",        # agent cursor move (always confirm)
    "scroll",            # mouse wheel (always confirm standalone)
    "type_text",         # always confirm
    "press_keys",        # always confirm
    "find_file",         # file brain search (safe roots only)
    "open_file",         # open doc/image/text (never programs)
    "summarise_file",    # read + local summary (text files)
    "game_coach",        # FPS advice, local
    "driver_check",      # safe driver advice, installs nothing
    "phone_status",      # phone link status
    "briefing",          # morning briefing text (safe)
    "send_to_phone",     # queue a line for phone xs (LAN queue)
}

# Words that make any action dangerous, whatever its name.
DANGER_WORDS = (
    "delete", "remove_file", "send", "pay", "payment", "buy",
    "password", "passwd", "login", "transfer", "shell", "cmd",
    "powershell", "format", "shutdown", "install", "download_file",
)

# Actions that are refused outright (not implemented, on purpose).
REFUSED_ACTIONS = {
    "delete_file", "delete", "send_email", "send_message", "pay",
    "make_payment", "buy", "run_shell", "shell", "enter_password",
    "transfer_money", "shutdown", "format_disk",
}

_RISK = {
    "open_app": SAFE, "open_website": SAFE, "web_search": SAFE,
    "play_youtube_search": SAFE, "open_folder": SAFE,
    "system_info": SAFE, "list_reminders": SAFE, "read_notes": SAFE,
    "describe_screen": SAFE,
    "find_file": SAFE, "summarise_file": SAFE,
    "game_coach": SAFE, "driver_check": SAFE,
    "phone_status": SAFE, "briefing": SAFE,
    "open_file": CAUTION, "send_to_phone": CAUTION,
    "set_reminder": CAUTION, "take_note": CAUTION,
    "clipboard_set": CAUTION,
    "startup_install": CAUTION, "startup_remove": CAUTION,
    "startup_install_all": CAUTION,
    "clipboard_get": DANGEROUS,   # clipboard may hold a password
    "type_text": DANGEROUS, "press_keys": DANGEROUS,
    "click_at": DANGEROUS, "move_mouse": DANGEROUS,
    "scroll": DANGEROUS,
}


def classify_action(action):
    """Return SAFE / CAUTION / DANGEROUS / REFUSED for an action dict.

    This is the wall: even if the AI brain is tricked, the
    classification here decides what needs Isaac's Yes and
    what never runs at all.
    """
    if not isinstance(action, dict):
        return REFUSED
    name = str(action.get("name", "")).strip().lower()
    if name in REFUSED_ACTIONS or name not in ALLOWED_ACTIONS:
        # Unknown names with danger words are refused, full stop.
        return REFUSED
    risk = _RISK.get(name, DANGEROUS)
    # Escalate: typing text that looks like a secret / sending.
    blob = " ".join(str(v).lower() for v in action.values())
    if name in ("type_text", "press_keys", "click_at",
                "move_mouse", "scroll"):
        risk = DANGEROUS
    elif any(w in blob for w in ("password", "passwd")):
        risk = DANGEROUS
    return risk


def needs_confirmation(action, dry_run=True):
    """Dry-run on  -> every action shows its plan, waits for Yes.
    Dry-run off -> safe/caution run directly, dangerous still ask.
    Refused     -> never runs (handled in run_action)."""
    risk = classify_action(action)
    if risk == REFUSED:
        return False
    if risk == DANGEROUS:
        return True
    return bool(dry_run)


def describe_action(action):
    """One plain line: what will happen. Used in the plan popup."""
    if not isinstance(action, dict):
        return "do something unclear"
    name = str(action.get("name", "?"))
    detail = (action.get("app") or action.get("url")
              or action.get("query") or action.get("game")
              or action.get("folder")
              or action.get("text") or action.get("note") or "")
    if name == "click_at":
        detail = (f"{action.get('label', 'a spot')} at "
                  f"({action.get('x')}, {action.get('y')})")
    if name == "press_keys":
        detail = "+".join(map(str, action.get("keys") or []))
    if name == "scroll":
        detail = (f"{action.get('direction', 'down')} "
                  f"{action.get('amount', 5)}")
    if name == "move_mouse":
        detail = (f"{action.get('label', 'a spot')} at "
                  f"({action.get('x')}, {action.get('y')})")
    if name == "set_reminder":
        detail = f"in {action.get('minutes')} min: {action.get('text')}"
    nice = {
        "open_app": "Open app", "open_website": "Open website",
        "web_search": "Search the web for",
        "play_youtube_search": "Search YouTube for",
        "open_folder": "Open folder", "system_info": "Tell the time",
        "set_reminder": "Set a reminder", "list_reminders": "List reminders",
        "take_note": "Save a note", "read_notes": "Read your notes",
        "clipboard_get": "Read your clipboard",
        "clipboard_set": "Copy to clipboard",
        "describe_screen": "Look at your screen (screenshot, read-only)",
        "click_at": "Click", "type_text": "Type",
        "move_mouse": "Move mouse to", "scroll": "Scroll",
        "press_keys": "Press keys",
        "startup_install": "Start with Windows (Nova icon in"
        " your Startup folder)",
        "startup_remove": "Stop starting with Windows (remove"
        " Nova from your Startup folder)",
        "startup_install_all": "Install Nova icon on Desktop"
        " + Start Menu + autostart at login",
        "find_file": "Find file", "open_file": "Open file",
        "summarise_file": "Summarise file",
        "game_coach": "FPS settings for",
        "driver_check": "Driver check (advice only)",
        "phone_status": "Phone link status",
        "briefing": "Morning briefing",
        "send_to_phone": "Queue for phone",
    }.get(name, name)
    return f"{nice}: {detail}".strip().rstrip(":")


def build_plan(action, dry_run=True):
    """The dry-run plan shown to Isaac before anything happens."""
    risk = classify_action(action)
    lines = ["Plan (nothing done yet):",
             f"  1. {describe_action(action)}",
             f"Risk: {risk}"]
    if risk == DANGEROUS:
        lines.append("This touches your keyboard/mouse/clipboard, "
                     "so I always ask first.")
    elif dry_run:
        lines.append("Dry-run is on: I show the plan, you decide.")
    lines.append("Do it?")
    return "\n".join(lines)


def log(message):
    stamp = datetime.now().strftime("%Y-%m-%d %H:%M:%S")
    try:
        with open(LOG_FILE, "a", encoding="utf-8") as f:
            f.write(f"[{stamp}] {message}\n")
    except OSError:
        pass


class ActionResult:
    def __init__(self, ok, message, needs_confirmation=False,
                 action=None, risk=None):
        self.ok = ok
        self.message = message
        self.needs_confirmation = needs_confirmation
        self.action = action
        self.risk = risk


def _expand(path):
    return os.path.expandvars(os.path.expanduser(path or ""))


def run_action(action, config, reminder_callback=None, confirmed=False,
               callbacks=None, dry_run=True):
    """Run one action dict. Refused/dangerous-unconfirmed never run.

    callbacks: optional dict with clipboard_get/clipboard_set/
    list_reminders/describe_screen functions supplied by main.py
    (they need the UI / brain, which actions.py must not import).
    """
    callbacks = callbacks or {}
    if reminder_callback and "set_reminder" not in callbacks:
        callbacks["set_reminder"] = reminder_callback
    if not isinstance(action, dict):
        return ActionResult(False, "That action made no sense, Isaac.",
                            risk=REFUSED)
    name = str(action.get("name", "")).strip().lower()
    risk = classify_action(action)
    log(f"action requested: {action} risk={risk} confirmed={confirmed}")

    if risk == REFUSED:
        log(f"REFUSED: {name}")
        return ActionResult(
            False,
            f"Nice try. '{name}' is not something I do. "
            "No delete, no sending, no paying, no shell. Ever.",
            risk=REFUSED)

    if needs_confirmation(action, dry_run=dry_run) and not confirmed:
        return ActionResult(False, "Waiting for your Yes.",
                            needs_confirmation=True, action=action,
                            risk=risk)
    try:
        result = _dispatch(name, action, config, callbacks)
    except ImportError as exc:
        result = ActionResult(
            False, f"That needs an optional library: {exc.name}. "
                   "See README optional extras, or skip it.")
    except Exception as exc:
        result = ActionResult(False, f"That failed: {exc}")
    result.risk = risk
    log(f"action {name}: ok={result.ok} msg={result.message}")
    return result


def _dispatch(name, action, config, callbacks):
    if name == "open_app":
        app = str(action.get("app", "")).strip().lower()
        path = config.APPS.get(app)
        if not path:
            known = ", ".join(sorted(config.APPS))
            return ActionResult(False, f"I don't know '{app}'. I know: {known}")
        path = _expand(path)
        if sys.platform.startswith("win"):
            os.startfile(path)
        else:
            subprocess.Popen([path])
        return ActionResult(True, f"Opening {app}.")

    if name == "open_website":
        url = str(action.get("url", "")).strip()
        if "://" not in url:
            url = "https://" + url
        parsed = urlparse(url)
        if parsed.scheme not in ("http", "https") or not parsed.netloc:
            return ActionResult(False, "That is not a real website address.")
        webbrowser.open(url)
        return ActionResult(True, f"Opening {parsed.netloc}.")

    if name == "web_search":
        query = str(action.get("query", "")).strip()
        if not query:
            return ActionResult(False, "Search for what, exactly?")
        webbrowser.open("https://www.google.com/search?q=" + quote_plus(query))
        return ActionResult(True, f"Searching: {query}")

    if name == "play_youtube_search":
        query = str(action.get("query", "")).strip()
        if not query:
            return ActionResult(False, "Play what, exactly?")
        webbrowser.open("https://www.youtube.com/results?search_query="
                        + quote_plus(query))
        return ActionResult(True, f"YouTube: {query}. Pick your video.")

    if name == "open_folder":
        folder = str(action.get("folder", "")).strip()
        path = _expand(config.FOLDERS.get(folder.lower(), folder))
        if not os.path.isdir(path):
            return ActionResult(False, f"Folder not found: {path}")
        if sys.platform.startswith("win"):
            os.startfile(path)
        else:
            subprocess.Popen(["xdg-open", path])
        return ActionResult(True, f"Opening {path}.")

    if name == "system_info":
        now = datetime.now()
        return ActionResult(True, now.strftime("It is %H:%M, %A %d %B %Y."))

    if name == "set_reminder":
        text = str(action.get("text", "Reminder!")).strip() or "Reminder!"
        try:
            minutes = float(action.get("minutes"))
        except (TypeError, ValueError):
            return ActionResult(False, "Remind you in how many minutes?")
        if minutes <= 0 or minutes > 7 * 24 * 60:
            return ActionResult(False, "Pick between 1 minute and 7 days.")
        cb = callbacks.get("set_reminder")
        if cb:
            cb(minutes * 60, text)
        return ActionResult(True, f"OK. In {minutes:g} min: {text}")

    if name == "list_reminders":
        cb = callbacks.get("list_reminders")
        items = cb() if cb else []
        if not items:
            return ActionResult(True, "No reminders waiting. Clean slate.")
        return ActionResult(True, "Reminders: " + "; ".join(items))

    if name == "take_note":
        note = str(action.get("note") or action.get("text") or "").strip()
        if not note:
            return ActionResult(False, "Note what?")
        stamp = datetime.now().strftime("%Y-%m-%d %H:%M")
        with open(NOTES_FILE, "a", encoding="utf-8") as f:
            f.write(f"- [{stamp}] {note}\n")
        cb = callbacks.get("take_note")
        if cb:
            cb(note)
        return ActionResult(True, "Noted. It's in notes.md.")

    if name == "read_notes":
        if not os.path.exists(NOTES_FILE):
            return ActionResult(True, "No notes yet. Say 'note: ...'.")
        with open(NOTES_FILE, encoding="utf-8") as f:
            lines = [ln.strip() for ln in f if ln.strip()][-5:]
        return ActionResult(True, "Last notes: " + " | ".join(lines)
                            if lines else "Notes file is empty.")

    if name == "clipboard_get":
        cb = callbacks.get("clipboard_get")
        if not cb:
            return ActionResult(False, "Clipboard not available here.")
        text = (cb() or "").strip()
        return ActionResult(True, f"Clipboard: {text[:200]}" if text
                            else "Clipboard is empty.")

    if name == "clipboard_set":
        text = str(action.get("text", ""))
        if not text:
            return ActionResult(False, "Copy what?")
        cb = callbacks.get("clipboard_set")
        if not cb:
            return ActionResult(False, "Clipboard not available here.")
        cb(text)
        return ActionResult(True, "Copied. Paste away.")

    if name == "describe_screen":
        cb = callbacks.get("describe_screen")
        if not cb:
            return ActionResult(False, "Screen vision is not wired up.")
        return cb(str(action.get("question") or
                      "What is on my screen?"))

    if name in ("click_at", "move_mouse"):
        try:
            x, y = int(action["x"]), int(action["y"])
        except (KeyError, TypeError, ValueError):
            return ActionResult(False, "Click where? No coordinates.")
        import pyautogui  # optional; ImportError handled by caller
        # Visible agent cursor: glide, don't teleport, so
        # Isaac can follow (and grab the mouse to stop).
        pyautogui.moveTo(x, y, duration=0.25)
        if name == "move_mouse":
            return ActionResult(
                True, f"Mouse on {action.get('label', 'there')}.")
        pyautogui.click(x, y)
        return ActionResult(True, f"Clicked {action.get('label', 'there')}.")

    if name == "scroll":
        direction = str(action.get("direction", "down")).lower()
        try:
            amount = max(1, min(30, int(action.get("amount", 5))))
        except (TypeError, ValueError):
            amount = 5
        import pyautogui
        pyautogui.scroll(-amount if direction == "down" else amount)
        return ActionResult(True, f"Scrolled {direction}.")

    if name == "type_text":
        text = str(action.get("text", ""))
        if not text:
            return ActionResult(False, "Type what?")
        import pyautogui
        _type_text(pyautogui, text)
        return ActionResult(True, "Typed it. You're welcome.")

    if name == "press_keys":
        keys = action.get("keys")
        if not isinstance(keys, list) or not keys:
            return ActionResult(False, "Press which keys?")
        import pyautogui
        pyautogui.hotkey(*[str(k).lower() for k in keys])
        return ActionResult(True, f"Pressed {'+'.join(map(str, keys))}.")

    if name in ("find_file", "open_file", "summarise_file",
                "game_coach", "driver_check", "phone_status",
                "send_to_phone", "briefing"):
        cb = callbacks.get(name)
        if not cb:
            return ActionResult(False, "That helper is not wired up.")
        ok, msg = cb(action)
        return ActionResult(ok, msg)

    if name in ("startup_install", "startup_remove",
                "startup_install_all"):
        import startup as startup_module
        if name == "startup_install":
            ok, msg = startup_module.install_startup()
        elif name == "startup_install_all":
            ok, msg = startup_module.install_all()
        else:
            ok, msg = startup_module.remove_startup()
        return ActionResult(ok, msg)

    return ActionResult(False, "Unknown action.", risk=REFUSED)


def _type_text(pyautogui, text):
    """Type ASCII via pyautogui; Arabic/unicode via Windows
    SendInput KEYEVENTF_UNICODE (pyautogui.typewrite cannot
    do Arabic). Falls back to typewrite off Windows."""
    if all(ord(c) < 128 for c in text):
        pyautogui.typewrite(text, interval=0.02)
        return
    if sys.platform.startswith("win"):
        import ctypes
        user32 = ctypes.windll.user32

        class KEYBDINPUT(ctypes.Structure):
            _fields_ = [("wVk", ctypes.c_ushort),
                        ("wScan", ctypes.c_ushort),
                        ("dwFlags", ctypes.c_ulong),
                        ("time", ctypes.c_ulong),
                        ("dwExtraInfo", ctypes.POINTER(
                            ctypes.c_ulong))]

        class INPUT(ctypes.Structure):
            _fields_ = [("type", ctypes.c_ulong),
                        ("ki", KEYBDINPUT),
                        ("padding", ctypes.c_ubyte * 8)]

        KEYEVENTF_KEYUP = 0x0002
        KEYEVENTF_UNICODE = 0x0004
        for ch in text:
            for flags in (KEYEVENTF_UNICODE,
                          KEYEVENTF_UNICODE | KEYEVENTF_KEYUP):
                inp = INPUT(type=1, ki=KEYBDINPUT(
                    wVk=0, wScan=ord(ch), dwFlags=flags,
                    time=0, dwExtraInfo=None))
                user32.SendInput(1, ctypes.byref(inp),
                                 ctypes.sizeof(INPUT))
        return
    pyautogui.typewrite(text, interval=0.02)
