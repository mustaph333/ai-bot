# ============================================================
#  watch.py - default weekly watch reminders (v2.3)
#
#  Isaac asked the cat to watch: driver updates + new anime
#  episodes. These are plain weekly reminders seeded ONCE
#  (tagged, so restarts/upgrades never duplicate them) into
#  the existing reminders system. Turn off in config.py:
#      WATCH_REMINDERS = False
#  Deleting one by hand: it stays deleted only if
#  WATCH_REMINDERS is False - otherwise the cat re-seeds a
#  missing tag on next start (that is the point of a watch).
# ============================================================

from datetime import datetime, timedelta

# weekday: Monday=0 ... Sunday=6 (local time)
DEFAULT_WATCH = [
    {"tag": "watch:drivers", "weekday": 0, "hour": 19, "minute": 0,
     "text": "Driver check: nvidia-smi for your RTX 2060 version, "
             "compare on nvidia.com/drivers only. Windows Update "
             "too. Update only if there's a reason."},
    {"tag": "watch:tokyo-revengers", "weekday": 4, "hour": 19,
     "minute": 30,
     "text": "Tokyo Revengers day - new episode may be out. "
             "No spoilers from me."},
    {"tag": "watch:black-clover", "weekday": 5, "hour": 16,
     "minute": 30,
     "text": "Black Clover day - new episode may be out. "
             "No spoilers from me."},
    {"tag": "watch:anime-weekly", "weekday": 6, "hour": 20,
     "minute": 0,
     "text": "Anime check: Mushoku Tensei, Re:Zero, One Piece - "
             "any new episode or season news? Ask me, no spoilers."},
]


def next_occurrence(weekday, hour, minute, now=None):
    """Epoch of the next local weekday/hour/minute strictly
    after now (today counts if the time is still ahead)."""
    now = now or datetime.now()
    candidate = now.replace(hour=hour, minute=minute,
                            second=0, microsecond=0)
    days = (weekday - now.weekday()) % 7
    candidate += timedelta(days=days)
    if candidate <= now:
        candidate += timedelta(days=7)
    return candidate.timestamp()


def default_reminders(now=None):
    """The watch reminders as memory-ready dicts."""
    out = []
    for spec in DEFAULT_WATCH:
        out.append({
            "tag": spec["tag"],
            "text": spec["text"],
            "due": next_occurrence(spec["weekday"], spec["hour"],
                                   spec["minute"], now=now),
            "repeat_days": 7,
        })
    return out


def ensure_default_reminders(memory, now=None):
    """Seed missing watch reminders into memory (by tag).

    Returns the list actually added. Existing tags are left
    exactly as they are - no duplicates, no time resets.
    """
    added = []
    for reminder in default_reminders(now=now):
        if memory.add_reminder_at(
                reminder["due"], reminder["text"],
                tag=reminder["tag"],
                repeat_days=reminder["repeat_days"]):
            added.append(reminder)
    return added
