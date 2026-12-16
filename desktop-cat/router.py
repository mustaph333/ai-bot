# ============================================================
#  router.py - fast local commands, no brain needed (v2)
#
#  Like bro's reflexes: obvious things happen instantly,
#  even with no Gemini key / no internet. Anything unclear
#  returns None and the brain handles it.
#
#  Returns one of:
#    {"action": {...}, "reply": "..."}   -> run via dry-run gate
#    {"remember": "...", "reply": "..."} -> save fact
#    {"preference": "...", "reply": "..."}
#    None                                -> ask the brain
# ============================================================

import re

import skills as skills_module

_SCREEN_PHRASES = (
    "what is on my screen", "what's on my screen", "look at my screen",
    "see my screen", "describe my screen", "what do you see",
    "ماذا ترى", "ما الذي على الشاشة",
)


def parse_local(text, apps=(), folders=()):
    raw = (text or "").strip()
    low = raw.lower()
    if not low:
        return None

    # --- skills (bro's playbooks) ---
    if low in ("skills", "my skills", "list skills", "show skills",
               "what skills do you have"):
        return {"reply": skills_module.skills_listing()}
    m = re.match(r"skill[:\s]+(.+)", raw, re.I)
    if m:
        skill = skills_module.get_skill(m.group(1))
        if skill:
            body = skill["body"]
            if len(body) > 900:
                body = body[:900].rsplit("\n", 1)[0] + "\n..."
            return {"reply": body}
        return {"reply": "No skill by that name. Say 'skills' "
                         "to see mine."}

    # --- game mode (v2.5): silent + light while gaming ---
    if low in ("game mode on", "game mode", "gaming mode on",
               "be quiet i'm gaming", "be quiet im gaming"):
        return {"game_mode": True}
    if low in ("game mode off", "gaming mode off",
               "game mode auto"):
        return {"game_mode": False if low.endswith("off") else None}
    if low in ("briefing", "morning briefing", "my briefing",
               "daily briefing"):
        return {"briefing": True}

    # --- start with Windows ---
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
                "reply": "I'll take myself out of Windows startup "
                         "- plan first, your Yes decides."}

    # --- memory ---
    m = re.match(r"(?:remember(?: that)?|احفظ|تذكر)\s+(.+)", raw, re.I)
    if m:
        return {"remember": m.group(1).strip(),
                "reply": "Saved. I read my memory before every reply, "
                         "so I won't forget."}
    m = re.match(r"(?:i prefer|i always|i never|always|never)\s+(.+)",
                 raw, re.I)
    if m and len(raw.split()) >= 3:
        return {"preference": raw, "reply": "Noted. That's a rule now."}

    # --- notes ---
    m = re.match(r"(?:note|take a note)[:\s]+(.+)", raw, re.I)
    if m:
        return {"action": {"name": "take_note", "note": m.group(1).strip()},
                "reply": "Noting it."}
    if low in ("read my notes", "show my notes", "my notes"):
        return {"action": {"name": "read_notes"}, "reply": "Your notes:"}

    # --- reminders ---
    m = re.search(r"remind me in (\d+(?:\.\d+)?)\s*(min|minute|hour|h)"
                  r"(?:s)?(?:\s+to)?\s*(.*)", low)
    if m:
        amount = float(m.group(1))
        minutes = amount * 60 if m.group(2).startswith("h") else amount
        what = m.group(3).strip() or "Reminder!"
        return {"action": {"name": "set_reminder", "minutes": minutes,
                           "text": what},
                "reply": f"Reminder set: {what}"}
    if low in ("my reminders", "list reminders", "show reminders"):
        return {"action": {"name": "list_reminders"}, "reply": "Checking."}

    # --- screen vision ---
    if any(p in low for p in _SCREEN_PHRASES):
        return {"action": {"name": "describe_screen", "question": raw},
                "reply": "Looking..."}
    m = re.match(r"click (?:on )?(.+)", raw, re.I)
    if m:
        return {"action": {"name": "describe_screen",
                           "question": f"Find and plan a click on: "
                                       f"{m.group(1).strip()}"},
                "reply": "Looking for it. I'll show you the plan first."}

    # --- clipboard ---
    if low in ("what is in my clipboard", "what's in my clipboard",
               "read my clipboard", "show clipboard"):
        return {"action": {"name": "clipboard_get"},
                "reply": "Clipboard is private, so confirm first."}
    m = re.match(r"copy[:\s]+(.+)", raw, re.I)
    if m:
        return {"action": {"name": "clipboard_set",
                           "text": m.group(1).strip()},
                "reply": "Copying that."}

    # --- time ---
    if low in ("what time is it", "time", "what is the time",
               "what day is it", "كم الساعة"):
        return {"action": {"name": "system_info"}, "reply": ""}

    # --- open app / folder / site / search ---
    m = re.match(r"open (.+)", low)
    if m:
        target = m.group(1).strip().rstrip(".")
        if target in [a.lower() for a in apps]:
            return {"action": {"name": "open_app", "app": target},
                    "reply": f"Opening {target}."}
        if target in [f.lower() for f in folders]:
            return {"action": {"name": "open_folder", "folder": target},
                    "reply": f"Opening {target}."}
        if "." in target and " " not in target:
            return {"action": {"name": "open_website", "url": target},
                    "reply": f"Opening {target}."}
        return None  # unknown: brain may know / teach it
    m = re.match(r"search (?:for )?(.+)", raw, re.I)
    if m:
        return {"action": {"name": "web_search",
                           "query": m.group(1).strip()},
                "reply": "Searching."}
    m = re.match(r"play (.+?)(?: on youtube)?$", raw, re.I)
    if m:
        return {"action": {"name": "play_youtube_search",
                           "query": m.group(1).strip()},
                "reply": "YouTube it is."}

    # --- typing (dangerous: dry-run gate will ask) ---
    m = re.match(r"type[:\s]+(.+)", raw, re.I)
    if m:
        return {"action": {"name": "type_text",
                           "text": m.group(1).strip()},
                "reply": "I'll type that after your Yes."}

    return None
