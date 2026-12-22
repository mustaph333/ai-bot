# ============================================================
#  router.py - Bro core: fast local, natural commands
#
#  Obvious jobs work instantly, even with no Gemini key:
#  open/close apps, YouTube/web search, email DRAFTS (never
#  sent), Google Calendar add/move drafts, dictation/edit,
#  notes/reminders/memory, screen look, startup/install.
#  Anything unclear returns None and the brain handles it.
#
#  Returns one of:
#    {"action": {...}, "reply": "..."}  -> dry-run/safety gate
#    {"remember"/"preference"/"profile": ..., "reply": "..."}
#    {"reply": "..."}                   -> just say it
#    None                               -> ask the brain
# ============================================================

import re
from datetime import datetime, timedelta

_SCREEN_PHRASES = (
    "what is on my screen", "what's on my screen", "look at my screen",
    "see my screen", "describe my screen", "what do you see",
    "ماذا ترى", "ما الذي على الشاشة",
)
_SCREEN_HELP = (
    "what is this error", "what's this error", "explain this error",
    "explain the error", "fix this error", "fix the error",
    "what does this error mean", "explain this code",
    "fix this code", "what is wrong with my code",
    "what's wrong with my code", "explain this screen",
    "help me with this", "what do i do here",
)

# Spoken name -> canonical app key (only used if that key is
# in the user's config/detected apps - the allowlist rules).
APP_ALIASES = {
    "google chrome": "chrome", "browser": "chrome",
    "microsoft edge": "edge", "ms edge": "edge",
    "visual studio code": "vscode", "vs code": "vscode",
    "code": "vscode", "file explorer": "explorer",
    "windows explorer": "explorer", "files": "explorer",
    "microsoft word": "word", "microsoft excel": "excel",
    "microsoft powerpoint": "powerpoint",
    "microsoft outlook": "outlook", "microsoft teams": "teams",
    "google drive": "drive", "calc": "calculator",
    "paint 3d": "paint", "obs studio": "obs",
    "vlc media player": "vlc",
}

# Well-known sites anyone may ask for by name. Bro never
# invents a URL for anything else.
KNOWN_SITES = {
    "youtube": "https://www.youtube.com",
    "gmail": "https://mail.google.com",
    "google calendar": "https://calendar.google.com",
    "calendar": "https://calendar.google.com",
    "google drive": "https://drive.google.com",
    "drive": "https://drive.google.com",
    "github": "https://github.com",
    "google": "https://www.google.com",
    "whatsapp web": "https://web.whatsapp.com",
    "google docs": "https://docs.google.com",
    "google maps": "https://maps.google.com",
    "maps": "https://maps.google.com",
}

HELP_TEXT = (
    "I'm Bro, your voice assistant. Say things like: "
    "'open Chrome', 'close Spotify', 'open YouTube and search "
    "lofi', 'draft an email to Sam saying I'll be late' "
    "(I draft, never send), 'add dentist tomorrow at 3pm', "
    "'move my meeting to Friday 11am', 'dictate: ...', "
    "'make this shorter: ...', 'remind me in 10 minutes', "
    "'what's on my screen', or just ask me a question. "
    "Send/delete/pay/post always need your Yes first."
)


def _clean(text):
    return re.sub(r"\s+", " ", str(text or "")).strip()


def _strip_polite(raw):
    """'Can you open Chrome please?' -> 'open Chrome'."""
    text = _clean(raw).strip(" .!?")
    text = re.sub(r"^(?:hey |ok |okay |yes )?(?:bro)[,: ]+",
                  "", text, flags=re.I)
    text = re.sub(
        r"^(?:can|could|would) you (?:please )?", "", text,
        flags=re.I)
    text = re.sub(r"^please[ ,]+", "", text, flags=re.I)
    text = re.sub(r"[ ,]+please$", "", text, flags=re.I)
    return text.strip(" .!?")


def on_it_text(name=""):
    name = _clean(name)
    return f"On it, {name}." if name else "On it."


def intro_text(name="", detected=()):
    """First-run introduction. Pure text; main asks/stores."""
    hello = f"Hi {name}, I'm Bro." if _clean(name) else \
        "Hi, I'm Bro."
    lines = [
        hello + " I'm a small voice assistant who lives on "
        "your desktop.",
        "I can open and close apps, search YouTube and the "
        "web, draft emails (I never send them), add or move "
        "calendar events in Google Calendar, take dictation, "
        "edit text, set reminders, remember what you teach "
        "me, look at your screen when you ask, and do "
        "multi-step tasks on screen - always showing you a "
        "plan first for anything risky.",
    ]
    found = [str(a) for a in (detected or [])][:8]
    if found:
        lines.append("I can see these apps on this PC: "
                     + ", ".join(found) + ".")
    if not _clean(name):
        lines.append("First: what should I call you? "
                     "Say 'my name is ...' or just your name.")
    else:
        lines.append("Which apps do you use most? Say e.g. "
                     "'Chrome, Spotify and VS Code', or 'skip'.")
    return "\n".join(lines)


def parse_name_answer(text):
    """'my name is Sam' / 'call me Sam' / bare 'Sam' -> name."""
    raw = _strip_polite(text)
    m = re.match(r"(?:my name is|call me|i am|i'm|im)\s+"
                 r"([A-Za-z][A-Za-z' -]{0,39})$", raw, re.I)
    if m:
        return m.group(1).strip().title()
    if re.fullmatch(r"[A-Za-z][A-Za-z'-]{1,29}", raw):
        if raw.lower() not in ("skip", "yes", "no", "ok",
                               "okay", "later", "none"):
            return raw.title()
    return ""


def parse_favourite_apps(text, apps=()):
    """'I use Chrome, Spotify and VS Code' -> [keys found]."""
    raw = _strip_polite(text)
    raw = re.sub(
        r"^(?:my (?:favourite|favorite) apps are|"
        r"i (?:mostly )?use|i like|favourites?|favorites?)"
        r"[: ]+", "", raw, flags=re.I)
    known = {str(a).lower() for a in apps}
    found = []
    for part in re.split(r",|\band\b|\+", raw, flags=re.I):
        key = resolve_app(part.strip(), apps) or \
            APP_ALIASES.get(part.strip().lower(), "")
        if key and (not known or key in known) \
                and key not in found:
            found.append(key)
        elif part.strip() and not known:
            # No allowlist supplied (intro): keep the spoken
            # name so it can be matched against detected apps.
            spoken = part.strip().lower()
            if spoken and spoken not in ("skip", "none") \
                    and spoken not in found:
                found.append(APP_ALIASES.get(spoken, spoken))
    return found[:10]


def resolve_app(target, apps=()):
    """Spoken target -> allowlisted app key, or ''."""
    target = _clean(target).lower().strip(" .!?")
    target = re.sub(r"^(?:the|my)\s+", "", target)
    known = [str(a).lower() for a in apps]
    if target in known:
        return target
    alias = APP_ALIASES.get(target, "")
    if alias and alias in known:
        return alias
    # 'chrome browser' / 'spotify app' style tails.
    for suffix in (" app", " browser", " program"):
        if target.endswith(suffix):
            return resolve_app(target[:-len(suffix)], apps)
    return ""


# ------------------------------------------------------------
# Email drafts (draft only - Bro never sends email)
# ------------------------------------------------------------

def _email_subject(body, given=""):
    if given:
        return given.strip()
    low = body.lower()
    if re.search(r"\bsick\b|unwell|ill\b|fever", low):
        return "Sick day"
    if "late" in low:
        return "Running late"
    if "meeting" in low:
        return "Meeting"
    if "thank" in low:
        return "Thank you"
    words = [w for w in re.findall(r"[A-Za-z']+", body)
             if w.lower() not in ("i", "i'm", "im", "will",
                                  "the", "a", "to", "please")]
    return " ".join(words[:5]).capitalize() or "Hello"


def parse_email(text):
    """Natural email ask -> {to, subject, body} or None.

    'draft an email to Sam about lunch saying ...',
    'email Sam that I'll be late',
    'can you let my boss know I'm sick tomorrow',
    'write to Ana: ...'  (draft only, always)."""
    raw = _strip_polite(text)
    # Explicitly sending is refused by the safety wall; a
    # draft is the safe alternative Bro offers instead.
    m = re.match(
        r"(?:draft|write|compose|dictate)(?: an?)? email"
        r"(?: to ([^,;:]+?))?(?: about ([^,;:]+?))?"
        r"(?: saying| that says| that|:)[: ]+(.+)$", raw, re.I)
    if m:
        body = m.group(3).strip()
        return {"to": (m.group(1) or "").strip(),
                "subject": _email_subject(body, m.group(2) or ""),
                "body": body}
    m = re.match(
        r"(?:draft|write|compose)(?: an?)? email"
        r"(?: to ([^,;:]+?))?(?: about (.+))?$", raw, re.I)
    if m and (m.group(1) or m.group(2)):
        body = (m.group(2) or "").strip()
        return {"to": (m.group(1) or "").strip(),
                "subject": _email_subject(body),
                "body": body}
    m = re.match(
        r"(?:send|write)? ?(?:an? )?email (?:to )?([^,;:]+?)"
        r"(?: about ([^,;:]+?))?"
        r"(?: saying| that|:)[: ]+(.+)$", raw, re.I)
    if m:
        body = m.group(3).strip()
        return {"to": m.group(1).strip(),
                "subject": _email_subject(body, m.group(2) or ""),
                "body": body}
    m = re.match(
        r"(?:let|tell) (my [a-z ]+?|[A-Z][a-z]+) know "
        r"(?:that )?(.+)$", raw, re.I)
    if m:
        body = m.group(2).strip()
        if body.lower().startswith("i'm"):
            body = "I am" + body[3:]
        return {"to": m.group(1).strip(),
                "subject": _email_subject(body),
                "body": body[0].upper() + body[1:] if body else body}
    m = re.match(r"write to ([^,;:]+?)[: ]+(.+)$", raw, re.I)
    if m:
        body = m.group(2).strip()
        return {"to": m.group(1).strip(),
                "subject": _email_subject(body), "body": body}
    return None


# ------------------------------------------------------------
# Calendar add / move (Google Calendar editor/draft)
# ------------------------------------------------------------

_WEEKDAYS = {"monday": 0, "tuesday": 1, "wednesday": 2,
             "thursday": 3, "friday": 4, "saturday": 5,
             "sunday": 6}
_MONTHS = {name: i + 1 for i, name in enumerate(
    ("january", "february", "march", "april", "may", "june",
     "july", "august", "september", "october", "november",
     "december"))}
_MONTHS.update({k[:3]: v for k, v in list(_MONTHS.items())})


def _parse_when(text, now=None):
    """Extract (start datetime, rest-of-text). Default: today
    09:00, or tomorrow 09:00 if that already passed."""
    now = now or datetime.now()
    low = " " + _clean(text).lower() + " "
    day = None
    if " tomorrow " in low:
        day = now.date() + timedelta(days=1)
        low = low.replace(" tomorrow ", " ")
    elif " today " in low:
        day = now.date()
        low = low.replace(" today ", " ")
    else:
        for name, weekday in _WEEKDAYS.items():
            if f" {name} " in low or f" on {name} " in low:
                delta = (weekday - now.weekday()) % 7
                day = now.date() + timedelta(days=delta)
                low = low.replace(f" on {name} ", " ") \
                         .replace(f" {name} ", " ")
                break
    if day is None:
        m = re.search(r"\b(\d{4})-(\d{1,2})-(\d{1,2})\b", low)
        if m:
            try:
                day = datetime(int(m.group(1)), int(m.group(2)),
                               int(m.group(3))).date()
                low = low[:m.start()] + " " + low[m.end():]
            except ValueError:
                pass
    if day is None:
        m = re.search(
            r"\b(january|february|march|april|may|june|july|"
            r"august|september|october|november|december|"
            r"jan|feb|mar|apr|jun|jul|aug|sep|oct|nov|dec)"
            r"\s+(\d{1,2})(?:st|nd|rd|th)?\b", low)
        if m:
            try:
                day = datetime(now.year, _MONTHS[m.group(1)],
                               int(m.group(2))).date()
                if day < now.date():
                    day = day.replace(year=now.year + 1)
                low = low[:m.start()] + " " + low[m.end():]
            except ValueError:
                pass
    hour, minute, had_time = 9, 0, False
    m = re.search(
        r"\b(?:at )?(\d{1,2})(?::(\d{2}))?\s*(am|pm)\b", low) \
        or re.search(r"\bat (\d{1,2}):(\d{2})\b", low) \
        or re.search(r"\bat (\d{1,2})\b", low)
    if m:
        hour = int(m.group(1))
        minute = int(m.group(2) or 0)
        ampm = m.group(3) if m.lastindex and m.lastindex >= 3 \
            else None
        if ampm == "pm" and hour < 12:
            hour += 12
        if ampm == "am" and hour == 12:
            hour = 0
        had_time = 0 <= hour <= 23 and 0 <= minute <= 59
        if had_time:
            low = low[:m.start()] + " " + low[m.end():]
    if day is None:
        day = now.date()
        start = datetime.combine(day, datetime.min.time()) \
            .replace(hour=hour, minute=minute)
        if start <= now:
            day = day + timedelta(days=1)
    start = datetime.combine(day, datetime.min.time()) \
        .replace(hour=hour, minute=minute)
    rest = _clean(low).strip(" .,")
    rest = re.sub(r"\s+(?:on|at)$", "", rest)
    return start, rest


def parse_calendar(text, now=None):
    """Natural calendar ask -> action dict or None.

    Add: opens a Google Calendar TEMPLATE draft to review
    and save. Move: opens Calendar search for the event so
    the user opens it, changes the time and saves - Bro
    has no account access and never edits silently."""
    raw = _strip_polite(text)
    low = raw.lower()
    mode = None
    title = ""
    m = re.match(
        r"(?:move|reschedule|shift|change) (?:my |the )?"
        r"(.+?) (?:to|for) (.+)$", raw, re.I)
    if m and not re.search(r"\bfile|folder|window\b", low):
        mode, title, when_text = "move", m.group(1), m.group(2)
    else:
        m = re.match(
            r"(?:add|create|schedule|book|put)(?: an?| the)?"
            r"(?: event| meeting| appointment)?[: ]+(.+)$",
            raw, re.I)
        if m and ("calendar" in low or "event" in low
                  or "meeting" in low or "appointment" in low
                  or re.search(r"\b(tomorrow|today|monday|"
                               r"tuesday|wednesday|thursday|"
                               r"friday|saturday|sunday|at \d)",
                               low)):
            mode = "add"
            rest = re.sub(r"\s+(?:to|on|in) (?:my )?"
                          r"(?:google )?calendar$", "",
                          m.group(1).strip(), flags=re.I)
            start, title = _parse_when(rest, now)
            when_text = None
    if not mode:
        return None
    if mode == "move":
        start, leftover = _parse_when(when_text, now)
        title = _clean(title).strip(" .,")
        if leftover and leftover not in ("am", "pm"):
            # e.g. 'move lunch to Friday at noon with Sam'
            pass
    duration = 60
    dm = re.search(r"for (\d+(?:\.\d+)?)\s*(hours?|hrs?|"
                   r"minutes?|mins?)\b", title, re.I)
    if dm:
        amount = float(dm.group(1))
        duration = int(amount * 60 if dm.group(2).startswith(
            ("h",)) else amount)
        title = _clean(title[:dm.start()] + title[dm.end():])
    title = re.sub(r"^(?:event|meeting|appointment)[: ]+", "",
                   title.strip(" .,"), flags=re.I)
    if not title:
        return None
    return {"name": "calendar_event", "mode": mode,
            "title": title[0].upper() + title[1:],
            "start": start.isoformat(timespec="minutes"),
            "duration_minutes": max(5, min(24 * 60, duration))}


# ------------------------------------------------------------
# Dictation / edit
# ------------------------------------------------------------

def clean_dictation(text):
    """Light clean-up only: spacing, capital, final stop.
    Meaning is never changed locally."""
    out = _clean(text)
    out = re.sub(r"\s+([,.!?;:])", r"\1", out)
    if out:
        out = out[0].upper() + out[1:]
    if out and out[-1] not in ".!?":
        out += "."
    return out


# ------------------------------------------------------------
# Main local parser
# ------------------------------------------------------------

def parse_local(text, apps=(), folders=(), now=None):
    raw = _strip_polite(text)
    low = raw.lower()
    if not low:
        return None

    if low in ("help", "what can you do", "what do you do",
               "introduce yourself", "who are you"):
        return {"reply": HELP_TEXT}

    # --- profile: name + favourite apps ---
    m = re.match(r"(?:my name is|call me)\s+(.+)$", raw, re.I)
    if m:
        name = parse_name_answer(raw)
        if name:
            return {"profile": {"name": name},
                    "reply": f"Nice to meet you, {name}. "
                             "I'll remember that."}
    if re.match(r"(?:my (?:favourite|favorite) apps are|"
                r"i (?:mostly )?use)\b", low):
        favourites = parse_favourite_apps(raw, apps)
        if favourites:
            return {"profile": {"favourite_apps": favourites},
                    "reply": "Saved your favourite apps: "
                             + ", ".join(favourites) + "."}

    # --- install / startup / updates (minimal) ---
    if low in ("install desktop icon", "make a desktop icon",
               "make desktop icon", "add desktop shortcut",
               "put yourself on my desktop", "install bro",
               "install nova",
               "install yourself", "create desktop icon"):
        return {"action": {"name": "startup_install_all"},
                "reply": "I'll put my Bro icon on your "
                         "Desktop and Start Menu and start "
                         "myself at login -"}
    if low in ("start with windows", "start when windows starts",
               "open when my pc opens", "start on boot",
               "add to startup"):
        return {"action": {"name": "startup_install"},
                "reply": "I'll add myself to Windows startup - "
                         "plan first, your Yes decides."}
    if low in ("stop starting with windows",
               "don't start with windows",
               "do not start with windows",
               "remove from startup", "stop on boot"):
        return {"action": {"name": "startup_remove"},
                "reply": "I'll take myself out of Windows "
                         "startup - plan first, your Yes decides."}
    if low in ("check for updates", "check updates",
               "any updates", "update check"):
        return {"action": {"name": "update_check"},
                "reply": "Checking for a newer Bro..."}
    if low in ("update yourself", "update bro",
               "install update", "apply update"):
        return {"action": {"name": "update_apply"},
                "reply": "Updating replaces my code files "
                         "only - never your config or memory."}

    # --- email draft / calendar (natural, before open) ---
    draft = parse_email(raw)
    if draft:
        return {"action": {"name": "email_draft", **draft},
                "reply": "Draft ready - not sent. "
                         "Review it, then your Yes opens it "
                         "in Gmail to edit/send yourself."}
    calendar = parse_calendar(raw, now=now)
    if calendar:
        when = calendar["start"].replace("T", " ")
        if calendar["mode"] == "move":
            reply = (f"I'll open Google Calendar search for "
                     f"'{calendar['title']}' - open it, move "
                     f"it to {when}, and save. I won't "
                     "change it silently.")
        else:
            reply = (f"Calendar draft: {calendar['title']} "
                     f"at {when}. Your Yes opens it in "
                     "Google Calendar to review and save.")
        return {"action": calendar, "reply": reply}

    # --- dictation / edit ---
    m = re.match(r"(?:dictate|take dictation|write this down|"
                 r"dictation)[: ]+(.+)$", raw, re.I)
    if m:
        cleaned = clean_dictation(m.group(1))
        return {"action": {"name": "dictate", "text": cleaned},
                "reply": f"Dictated: {cleaned}"}
    m = re.match(
        r"(?:make (?:this|it) (shorter|longer|politer|"
        r"more polite|formal|clearer)|"
        r"(fix (?:the )?grammar(?: of this)?|"
        r"rewrite this|edit this|polish this|"
        r"shorten this))[: ]+(.+)$", raw, re.I)
    if m:
        instruction = m.group(1) or m.group(2)
        return {"action": {"name": "edit_text",
                           "instruction": instruction,
                           "text": m.group(3).strip()},
                "reply": "Editing that - plan first."}
    m = re.match(
        r"(?:make (?:my )?clipboard (shorter|politer|"
        r"more polite|formal|clearer)|"
        r"edit (?:my )?clipboard|fix (?:my )?clipboard)"
        r"(?: to be (.+))?$", raw, re.I)
    if m:
        return {"action": {"name": "edit_text",
                           "instruction": m.group(1)
                           or m.group(2) or "polish",
                           "source": "clipboard"},
                "reply": "Clipboard is private, so confirm "
                         "first, then I'll edit it."}

    # --- memory / notes / reminders ---
    m = re.match(r"(?:remember(?: that)?|احفظ|تذكر)\s+(.+)",
                 raw, re.I)
    if m:
        return {"remember": m.group(1).strip(),
                "reply": "Saved. I read my memory before "
                         "every reply, so I won't forget."}
    m = re.match(r"(?:i prefer|i always|i never|always|never)"
                 r"\s+(.+)", raw, re.I)
    if m and len(raw.split()) >= 3:
        return {"preference": raw,
                "reply": "Noted. That's a rule now."}
    m = re.match(r"(?:note|take a note)[: ]+(.+)", raw, re.I)
    if m:
        return {"action": {"name": "take_note",
                           "note": m.group(1).strip()},
                "reply": "Noting it."}
    if low in ("read my notes", "show my notes", "my notes"):
        return {"action": {"name": "read_notes"},
                "reply": "Your notes:"}
    m = re.search(r"remind me in (\d+(?:\.\d+)?)\s*"
                  r"(min|minute|hour|h)(?:s)?(?:\s+to)?\s*(.*)",
                  low)
    if m:
        amount = float(m.group(1))
        minutes = amount * 60 if m.group(2).startswith("h") \
            else amount
        what = m.group(3).strip() or "Reminder!"
        return {"action": {"name": "set_reminder",
                           "minutes": minutes, "text": what},
                "reply": f"Reminder set: {what}"}
    if low in ("my reminders", "list reminders",
               "show reminders"):
        return {"action": {"name": "list_reminders"},
                "reply": "Checking."}

    # --- screen (read-only; click becomes a plan) ---
    if any(p in low for p in _SCREEN_HELP):
        return {"action": {"name": "describe_screen",
                           "question": (
                               "Screen helper: read the "
                               "error/code on screen exactly, "
                               "explain it in one plain line, "
                               "then the safest fix step by "
                               "step. Never repeat passwords/"
                               "keys/codes visible. The user "
                               "asked: " + raw)},
                "reply": "Looking at it..."}
    if any(p in low for p in _SCREEN_PHRASES):
        return {"action": {"name": "describe_screen",
                           "question": raw},
                "reply": "Looking..."}
    m = re.match(r"click (?:on )?(.+)", raw, re.I)
    if m:
        return {"action": {"name": "describe_screen",
                           "question": "Find and plan a click "
                                       "on: "
                                       + m.group(1).strip()},
                "reply": "Looking for it. I'll show you the "
                         "plan first."}

    # --- clipboard / time ---
    if low in ("what is in my clipboard",
               "what's in my clipboard", "read my clipboard",
               "show clipboard"):
        return {"action": {"name": "clipboard_get"},
                "reply": "Clipboard is private, so confirm first."}
    m = re.match(r"copy[: ]+(.+)", raw, re.I)
    if m:
        return {"action": {"name": "clipboard_set",
                           "text": m.group(1).strip()},
                "reply": "Copying that."}
    if low in ("what time is it", "time", "what is the time",
               "what day is it", "كم الساعة"):
        return {"action": {"name": "system_info"}, "reply": ""}

    # --- YouTube (natural shapes first) ---
    m = re.match(
        r"(?:open(?: up)? (?:a )?youtube(?: search)?"
        r"(?: for)?|search youtube for|youtube search|"
        r"youtube|watch|play)\s+(.+?)(?: on youtube)?$",
        raw, re.I)
    if m and (low.startswith(("open", "search youtube",
                               "youtube"))
              or low.endswith("on youtube")
              or low.startswith(("play ", "watch "))):
        query = m.group(1).strip(" .,")
        if query and query.lower() not in ("youtube",):
            return {"action": {"name": "play_youtube_search",
                               "query": query},
                    "reply": f"YouTube search: {query}."}
    if low in ("open youtube", "youtube"):
        return {"action": {"name": "open_website",
                           "url": KNOWN_SITES["youtube"]},
                "reply": "Opening YouTube."}

    # --- open / close apps, folders, known sites ---
    m = re.match(r"(?:open|launch|start|run) (.+)", low)
    if m:
        target = m.group(1).strip().rstrip(".")
        app = resolve_app(target, apps)
        if app:
            return {"action": {"name": "open_app", "app": app},
                    "reply": f"Opening {app}."}
        if target in [str(f).lower() for f in folders]:
            return {"action": {"name": "open_folder",
                               "folder": target},
                    "reply": f"Opening {target}."}
        if target in KNOWN_SITES:
            return {"action": {"name": "open_website",
                               "url": KNOWN_SITES[target]},
                    "reply": f"Opening {target}."}
        if "." in target and " " not in target:
            return {"action": {"name": "open_website",
                               "url": target},
                    "reply": f"Opening {target}."}
        return {"reply": f"I don't know an app called "
                         f"'{target}' yet. Tell me your "
                         "favourite apps, or add it to APPS "
                         "in config.py, and I'll open it."}
    m = re.match(r"(?:close|quit|exit) (.+)", low)
    if m:
        target = m.group(1).strip().rstrip(".")
        if target in ("tab", "this tab", "the tab"):
            return {"action": {"name": "press_keys",
                               "keys": ["ctrl", "w"]},
                    "reply": "Close this tab - your Yes first."}
        if target in ("window", "this window", "the window"):
            return {"action": {"name": "press_keys",
                               "keys": ["alt", "f4"]},
                    "reply": "Close this window - your Yes "
                             "first (unsaved work may ask)."}
        app = resolve_app(target, apps)
        if app:
            return {"action": {"name": "close_app", "app": app},
                    "reply": f"Close {app}? Unsaved work in "
                             "it may be lost - your Yes first."}
        return {"reply": f"I don't know an app called "
                         f"'{target}', so I won't close "
                         "anything by guessing."}

    # --- web search ---
    m = re.match(r"(?:search(?: for)?|google|look up) (.+)",
                 raw, re.I)
    if m:
        return {"action": {"name": "web_search",
                           "query": m.group(1).strip()},
                "reply": "Searching."}

    # --- scroll / shortcuts / typing (dangerous gate) ---
    m = re.match(r"scroll (down|up)(?: (\d+))?$", low)
    if m:
        return {"action": {"name": "scroll",
                           "direction": m.group(1),
                           "amount": int(m.group(2) or 5)},
                "reply": "Scrolling after your Yes."}
    m = re.match(r"(?:press|shortcut)[: ]+(.+)$", low)
    if m:
        import dive as dive_module
        keys = dive_module.SHORTCUTS.get(m.group(1).strip()) \
            or dive_module.parse_keys(m.group(1))
        if keys:
            return {"action": {"name": "press_keys",
                               "keys": keys},
                    "reply": "Keys after your Yes."}
    m = re.match(r"type[: ]+(.+)", raw, re.I)
    if m:
        return {"action": {"name": "type_text",
                           "text": m.group(1).strip()},
                "reply": "I'll type that after your Yes."}

    return None
