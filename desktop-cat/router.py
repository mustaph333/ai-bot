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

# Screen helper (v3.0): error/code on screen -> screenshot +
# Gemini explain/fix. Read-only; click only if he asks click.
_SCREEN_HELP = (
    "what is this error", "what's this error", "explain this error",
    "explain the error", "fix this error", "fix the error",
    "what does this error mean", "explain this code",
    "fix this code", "what is wrong with my code",
    "what's wrong with my code", "explain this screen",
    "help me with this", "what do i do here",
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

    # --- Nova icon install (Desktop + Start Menu + boot) ---
    if low in ("install desktop icon", "make a desktop icon",
               "make desktop icon", "add desktop shortcut",
               "put yourself on my desktop", "install nova",
               "install yourself", "create desktop icon"):
        return {"action": {"name": "startup_install_all"},
                "reply": "I'll put my Nova icon on your "
                         "Desktop and Start Menu and start "
                         "myself at login -"}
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

    # --- screen helper: error / code explain (v3.0) ---
    if any(p in low for p in _SCREEN_HELP):
        return {"action": {"name": "describe_screen",
                           "question": (
                               "Screen helper: read the error/code "
                               "on screen exactly, explain it in "
                               "one plain line, then the safest "
                               "fix step by step. Never repeat "
                               "passwords/keys/codes visible. "
                               "Isaac asked: " + raw)},
                "reply": "Looking at it..."}

    # --- game coach + driver watch (v3.0, local) ---
    m = re.match(r"(?:fps settings|best settings|graphics settings|"
                 r"settings) for (.+)", low)
    if m or low in ("game coach", "fps coach", "fps settings",
                    "best fps settings"):
        game = m.group(1).strip() if m else ""
        return {"action": {"name": "game_coach", "game": game},
                "reply": "Checking settings..."}
    if low in ("check my driver", "driver check", "check drivers",
               "check my drivers", "driver update"):
        return {"action": {"name": "driver_check"},
                "reply": "Driver check..."}
    if low in ("open driver page", "open nvidia driver page",
               "open drivers page"):
        return {"action": {"name": "open_website",
                           "url": "https://www.nvidia.com/en-us/drivers/"},
                "reply": "Official NVIDIA driver page only."}

    # --- file brain: find / open / summarise (v3.0) ---
    m = re.match(r"(?:find|search for) (?:my |the )?file (.+)", raw, re.I) \
        or re.match(r"find (?:my )?(.+?) file$", raw, re.I)
    if m:
        return {"action": {"name": "find_file",
                           "query": m.group(1).strip()},
                "reply": "Searching your folders..."}
    m = re.match(r"open (?:the )?file (.+)", raw, re.I)
    if m:
        return {"action": {"name": "open_file",
                           "query": m.group(1).strip()},
                "reply": "Opening that file - plan first."}
    m = re.match(r"(?:summarise|summarize|summary of) "
                 r"(?:the )?(?:file )?(.+)", raw, re.I)
    if m:
        return {"action": {"name": "summarise_file",
                           "query": m.group(1).strip()},
                "reply": "Reading it..."}

    # --- phone link (v3.0) ---
    if low in ("phone link", "phone link status", "phone status"):
        return {"action": {"name": "phone_status"},
                "reply": "Checking phone link..."}
    m = re.match(r"(?:send to phone|tell my phone|queue for phone)"
                 r"[:\s]+(.+)", raw, re.I)
    if m:
        return {"action": {"name": "send_to_phone",
                           "text": m.group(1).strip()},
                "reply": "Queueing for your phone..."}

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

    # --- scroll / shortcuts (v3.1, dangerous gate asks) ---
    m = re.match(r"scroll (down|up)(?: (\d+))?$", low)
    if m:
        return {"action": {"name": "scroll",
                           "direction": m.group(1),
                           "amount": int(m.group(2) or 5)},
                "reply": "Scrolling after your Yes."}
    m = re.match(r"(?:press|shortcut)[:\s]+(.+)$", low)
    if m:
        import dive as dive_module
        keys = dive_module.SHORTCUTS.get(m.group(1).strip()) \
            or dive_module.parse_keys(m.group(1))
        if keys:
            return {"action": {"name": "press_keys", "keys": keys},
                    "reply": "Keys after your Yes."}

    # --- typing (dangerous: dry-run gate will ask) ---
    m = re.match(r"type[:\s]+(.+)", raw, re.I)
    if m:
        return {"action": {"name": "type_text",
                           "text": m.group(1).strip()},
                "reply": "I'll type that after your Yes."}

    return None
