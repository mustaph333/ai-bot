# ============================================================
#  actions.py - Bro's hands + safety brain (core)
#
#  Bro PLANS first (dry-run), shows you the
#  plan, and only acts after your Yes. Dangerous things
#  (send / delete / pay / password / typing / clicking)
#  ALWAYS ask, even if dry-run is switched off.
#
#  Only actions in ALLOWED_ACTIONS can ever run. There is
#  still NO delete, NO shell, NO paying, NO sending mail.
#  Every action is logged to bro.log for audit.
# ============================================================

import os
import shutil
import subprocess
import sys
import webbrowser
from datetime import datetime, timedelta
from urllib.parse import quote_plus, urlencode, urlparse

HERE = os.path.dirname(os.path.abspath(__file__))
LOG_FILE = os.path.join(HERE, "bro.log")
NOTES_FILE = os.path.join(HERE, "notes.md")

# --- risk levels ---
SAFE = "safe"            # open/search/read own notes: low risk
CAUTION = "caution"      # changes state: clipboard, note, reminder
DANGEROUS = "dangerous"  # type/click/keys/send/delete/pay/password
REFUSED = "refused"      # never runs, no matter who asks

ALLOWED_ACTIONS = {
    "open_app", "close_app", "open_website", "web_search",
    "play_youtube_search", "open_folder", "system_info",
    "set_reminder", "list_reminders", "take_note", "read_notes",
    "clipboard_get", "clipboard_set",
    "describe_screen",   # screenshot -> vision (read-only)
    "email_draft",       # open Gmail compose draft, NEVER send
    "calendar_event",    # Google Calendar editor/draft only
    "dictate",           # cleaned dictation -> clipboard (confirm)
    "edit_text",         # edit inline/clipboard text (confirm)
    "startup_install", "startup_remove", "startup_install_all",
    "update_check", "update_apply",
    "click_at", "move_mouse", "scroll", "type_text", "press_keys",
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
    "system_info": SAFE, "list_reminders": SAFE,
    "read_notes": SAFE, "describe_screen": SAFE,
    "update_check": SAFE,
    "set_reminder": CAUTION, "take_note": CAUTION,
    "clipboard_set": CAUTION,
    "startup_install": CAUTION, "startup_remove": CAUTION,
    "startup_install_all": CAUTION,
    # Always ask, even with dry-run off: closing can lose
    # unsaved work; drafts open pre-filled compose/editor
    # windows; dictation/edit touch clipboard/text; update
    # replaces code files.
    "close_app": DANGEROUS, "email_draft": DANGEROUS,
    "calendar_event": DANGEROUS, "dictate": DANGEROUS,
    "edit_text": DANGEROUS, "update_apply": DANGEROUS,
    "clipboard_get": DANGEROUS,
    "type_text": DANGEROUS, "press_keys": DANGEROUS,
    "click_at": DANGEROUS, "move_mouse": DANGEROUS,
    "scroll": DANGEROUS,
}


def classify_action(action):
    """Return SAFE / CAUTION / DANGEROUS / REFUSED for an action dict.

    This is the wall: even if the AI brain is tricked, the
    classification here decides what needs the user's Yes and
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
              or action.get("query") or action.get("title")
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
    if name == "email_draft":
        detail = (f"to {action.get('to') or '(no recipient)'}"
                  f"\nSubject: {action.get('subject', '')}"
                  f"\n{action.get('body', '')}"
                  "\nOpens as a Gmail draft - NOT sent.")
    if name == "calendar_event":
        detail = (f"{action.get('title', '')} at "
                  f"{str(action.get('start', '')).replace('T', ' ')}"
                  + (" (opens Calendar search to move it; "
                     "nothing changes until you save)"
                     if action.get("mode") == "move" else
                     " (opens a Calendar draft to review/save)"))
    if name in ("dictate", "edit_text"):
        detail = str(action.get("text") or
                     "your clipboard text")[:300]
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
        "startup_install": "Start with Windows (Bro icon in"
        " your Startup folder)",
        "startup_remove": "Stop starting with Windows (remove"
        " Bro from your Startup folder)",
        "startup_install_all": "Install Bro icon on Desktop"
        " + Start Menu + autostart at login",
        "close_app": "Close app",
        "email_draft": "Email draft",
        "calendar_event": "Calendar",
        "dictate": "Copy dictated text to clipboard",
        "edit_text": "Edit text",
        "update_check": "Check for Bro updates",
        "update_apply": "Update Bro code files",
    }.get(name, name)
    return f"{nice}: {detail}".strip().rstrip(":")


def build_plan(action, dry_run=True):
    """The dry-run plan shown before anything happens."""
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
        return ActionResult(False, "That action made no sense.",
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


def gmail_draft_url(action):
    """Gmail compose URL pre-filled as a DRAFT. Opening it
    sends nothing; the user reviews and decides."""
    params = {"view": "cm", "fs": "1",
              "to": str(action.get("to", "")),
              "su": str(action.get("subject", "")),
              "body": str(action.get("body", ""))}
    return ("https://mail.google.com/mail/?"
            + urlencode({k: v for k, v in params.items() if v}))


def calendar_url(action):
    """Add -> TEMPLATE draft. Move -> search for the event
    (no account/API access, so Bro never edits silently)."""
    title = str(action.get("title", "")).strip()
    if action.get("mode") == "move":
        return ("https://calendar.google.com/calendar/u/0/r/"
                "search?q=" + quote_plus(title))
    try:
        start = datetime.fromisoformat(str(action.get("start")))
    except ValueError:
        start = datetime.now() + timedelta(hours=1)
    try:
        minutes = int(action.get("duration_minutes", 60))
    except (TypeError, ValueError):
        minutes = 60
    end = start + timedelta(minutes=max(5, min(24 * 60, minutes)))
    fmt = "%Y%m%dT%H%M%S"
    params = {"action": "TEMPLATE", "text": title,
              "dates": f"{start.strftime(fmt)}/{end.strftime(fmt)}",
              "details": "Draft created by Bro - review "
                         "before saving."}
    return ("https://calendar.google.com/calendar/render?"
            + urlencode(params))


# Common Windows apps Bro can detect for the first-run
# intro / runtime allowlist. Detection only checks that a
# known path exists - it never scans the whole disk.
COMMON_APPS = {
    "chrome": [r"C:\Program Files\Google\Chrome\Application\chrome.exe",
               r"C:\Program Files (x86)\Google\Chrome\Application\chrome.exe"],
    "edge": [r"C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe",
             r"C:\Program Files\Microsoft\Edge\Application\msedge.exe"],
    "firefox": [r"C:\Program Files\Mozilla Firefox\firefox.exe"],
    "vscode": [r"C:\Users\%USERNAME%\AppData\Local\Programs\Microsoft VS Code\Code.exe"],
    "spotify": [r"C:\Users\%USERNAME%\AppData\Roaming\Spotify\Spotify.exe"],
    "discord": [r"C:\Users\%USERNAME%\AppData\Local\Discord\Update.exe"],
    "telegram": [r"C:\Users\%USERNAME%\AppData\Roaming\Telegram Desktop\Telegram.exe"],
    "notepad": ["notepad.exe"],
    "calculator": ["calc.exe"],
    "explorer": ["explorer.exe"],
    "paint": ["mspaint.exe"],
    "word": [r"C:\Program Files\Microsoft Office\root\Office16\WINWORD.EXE"],
    "excel": [r"C:\Program Files\Microsoft Office\root\Office16\EXCEL.EXE"],
    "powerpoint": [r"C:\Program Files\Microsoft Office\root\Office16\POWERPNT.EXE"],
    "outlook": [r"C:\Program Files\Microsoft Office\root\Office16\OUTLOOK.EXE"],
    "teams": [r"C:\Users\%USERNAME%\AppData\Local\Microsoft\Teams\Update.exe"],
    "zoom": [r"C:\Users\%USERNAME%\AppData\Roaming\Zoom\bin\Zoom.exe"],
    "slack": [r"C:\Users\%USERNAME%\AppData\Local\slack\slack.exe"],
    "obs": [r"C:\Program Files\obs-studio\bin\64bit\obs64.exe"],
    "vlc": [r"C:\Program Files\VideoLAN\VLC\vlc.exe"],
}


def detect_installed_apps(configured=None, exists=None,
                          which=None):
    """{app_key: path} for configured + common apps that
    actually exist. Injectable exists/which for tests.
    Configured entries win; nothing is written to disk."""
    exists = exists or os.path.exists
    which = which or shutil.which
    found = {}
    for key, paths in COMMON_APPS.items():
        for path in paths:
            expanded = _expand(path)
            if "\\" in expanded or "/" in expanded:
                if exists(expanded):
                    found[key] = expanded
                    break
            elif which(expanded):
                found[key] = expanded
                break
    for key, path in (configured or {}).items():
        found[str(key).lower()] = path
    return found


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

    if name == "close_app":
        app = str(action.get("app", "")).strip().lower()
        path = config.APPS.get(app)
        if not path:
            return ActionResult(
                False, f"I don't know '{app}', so I won't "
                       "close anything by guessing.")
        exe = os.path.basename(_expand(path))
        if not exe.lower().endswith(".exe"):
            exe += ".exe"
        if sys.platform.startswith("win"):
            # No /F: ask the app to close, never force-kill.
            done = subprocess.run(
                ["taskkill", "/IM", exe],
                capture_output=True, text=True, timeout=15)
            if done.returncode != 0:
                return ActionResult(
                    False, f"{app} does not look open "
                           f"({exe} not running).")
        else:
            done = subprocess.run(
                ["pkill", "-x", exe[:-4]],
                capture_output=True, text=True, timeout=15)
            if done.returncode != 0:
                return ActionResult(False, f"{app} does not "
                                           "look open.")
        return ActionResult(True, f"Closing {app}.")

    if name == "email_draft":
        cb = callbacks.get("email_draft")
        if cb:
            return cb(action)
        url = gmail_draft_url(action)
        webbrowser.open(url)
        return ActionResult(
            True, "Draft opened in Gmail - not sent. "
                  "Review it and send it yourself if you want.")

    if name == "calendar_event":
        url = calendar_url(action)
        webbrowser.open(url)
        if action.get("mode") == "move":
            return ActionResult(
                True, "Calendar search opened. Open the "
                      "event, move it, and save - I changed "
                      "nothing myself.")
        return ActionResult(
            True, "Calendar draft opened - review and "
                  "save it yourself.")

    if name in ("dictate", "edit_text", "update_check",
                "update_apply"):
        cb = callbacks.get(name)
        if not cb:
            return ActionResult(False, "That helper is not "
                                       "wired up.")
        result = cb(action)
        if isinstance(result, ActionResult):
            return result
        ok, msg = result
        return ActionResult(ok, msg)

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
        # the user can follow (and grab the mouse to stop).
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
