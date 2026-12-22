# ============================================================
#  memory.py - Bro memory (core, generic)
#
#  Bro WRITES THINGS DOWN and reads them
#  before every reply. The cat does the same:
#    memory.md    - human-readable notebook (edit it freely;
#                   Bro re-reads it before EVERY reply,
#                   so your edits count immediately)
#    memory.json  - facts, preferences, notes, learned
#                   commands, reminders, recent history
#
#  Teach it:
#    "remember that my work folder is D:\\work"
#    "I prefer short answers"          -> preference
#    "when I say open my work, open the folder D:\\work"
# ============================================================

import json
import os
import time
from datetime import date

HERE = os.path.dirname(os.path.abspath(__file__))
MEMORY_MD = os.path.join(HERE, "memory.md")
MEMORY_JSON = os.path.join(HERE, "memory.json")
MAX_HISTORY = 20


class Memory:
    """Facts + preferences + notes + commands + reminders."""

    def __init__(self, md_path=MEMORY_MD, json_path=MEMORY_JSON):
        self.md_path = md_path
        self.json_path = json_path
        self.facts = []
        self.preferences = []
        self.notes = []
        self.commands = {}     # phrase -> action dict
        self.reminders = []    # [{due: epoch, text: str}]
        self.history = []      # [{role, text}] recent chat
        self.last_briefing = ""  # legacy field, preserved
        # First-run profile: {name, favourite_apps, intro_done}
        self.profile = {}
        self.load()

    # ---------- loading / saving ----------

    def load(self):
        """Read memory.json. Never crash on bad data."""
        if os.path.exists(self.json_path):
            try:
                with open(self.json_path, encoding="utf-8") as f:
                    data = json.load(f)
                self.facts = list(data.get("facts", []))
                self.preferences = list(data.get("preferences", []))
                self.notes = list(data.get("notes", []))
                self.commands = dict(data.get("commands", {}))
                self.reminders = list(data.get("reminders", []))
                self.history = list(data.get("history", []))[-MAX_HISTORY:]
                self.last_briefing = str(data.get("last_briefing", "") or "")
                profile = data.get("profile", {})
                self.profile = dict(profile) if isinstance(
                    profile, dict) else {}
            except (json.JSONDecodeError, OSError, AttributeError):
                pass  # broken file: keep what we have, don't crash

    def save(self):
        data = {"facts": self.facts, "preferences": self.preferences,
                "notes": self.notes, "commands": self.commands,
                "reminders": self.reminders, "history": self.history,
                "last_briefing": self.last_briefing,
                "profile": self.profile}
        with open(self.json_path, "w", encoding="utf-8") as f:
            json.dump(data, f, ensure_ascii=False, indent=2)
        lines = ["# Bro Memory", "",
                 "Everything Bro has learned. Edit this file and",
                 "Bro reads your edits before its next reply.", "",
                 "## Facts"]
        lines += [f"- {x}" for x in self.facts] or ["- (nothing yet)"]
        lines += ["", "## Preferences"]
        lines += [f"- {x}" for x in self.preferences] or ["- (nothing yet)"]
        lines += ["", "## Notes"]
        lines += [f"- {x}" for x in self.notes[-20:]] or ["- (nothing yet)"]
        lines += ["", "## Learned commands"]
        if self.commands:
            lines += [f'- "{p}" -> {a}' for p, a in self.commands.items()]
        else:
            lines.append('- (nothing yet - teach me: "when I say '
                         'open my work, open the downloads folder")')
        with open(self.md_path, "w", encoding="utf-8") as f:
            f.write("\n".join(lines) + "\n")

    # ---------- learning ----------

    def _add(self, bucket, item):
        item = (item or "").strip()
        if not item or item in bucket:
            return False
        bucket.append(item)
        self.save()
        return True

    def add_fact(self, fact):
        return self._add(self.facts, fact)

    def add_preference(self, pref):
        return self._add(self.preferences, pref)

    def add_note(self, note):
        return self._add(self.notes, note)

    def learn_command(self, phrase, action):
        phrase = (phrase or "").strip().lower()
        if not phrase or not isinstance(action, dict):
            return False
        self.commands[phrase] = action
        self.save()
        return True

    def find_command(self, text):
        text = (text or "").strip().lower()
        for phrase, action in self.commands.items():
            if phrase in text:
                return action
        return None

    # ---------- first-run profile ----------

    def set_profile(self, **fields):
        """Store name / favourite_apps / intro_done. Existing
        facts, notes and history are never touched."""
        self.load()
        for key, value in fields.items():
            if value is not None:
                self.profile[key] = value
        self.save()
        return dict(self.profile)

    @property
    def user_name(self):
        return str(self.profile.get("name", "") or "").strip()

    @property
    def favourite_apps(self):
        apps = self.profile.get("favourite_apps", [])
        return list(apps) if isinstance(apps, list) else []

    @property
    def intro_done(self):
        return bool(self.profile.get("intro_done"))

    # ---------- reminders (survive restart) ----------

    def add_reminder(self, seconds, text):
        self.reminders.append({"due": time.time() + seconds,
                                "text": text})
        self.save()

    def add_reminder_at(self, due, text, tag=None, repeat_days=None):
        """Add a reminder for an epoch time. Tagged reminders
        are added once only - returns False if the tag exists
        (watch reminders never duplicate)."""
        if tag and any(r.get("tag") == tag for r in self.reminders):
            return False
        entry = {"due": float(due), "text": text}
        if tag:
            entry["tag"] = tag
        if repeat_days:
            entry["repeat_days"] = repeat_days
        self.reminders.append(entry)
        self.save()
        return True

    def reschedule_repeat(self, tag, repeat_days):
        """Move a repeating reminder to its next cycle.
        Returns the new due epoch, or None if not found."""
        now = time.time()
        for r in self.reminders:
            if r.get("tag") == tag:
                step = max(1, int(repeat_days)) * 86400
                due = r.get("due", now)
                while due <= now:
                    due += step
                r["due"] = due
                self.save()
                return due
        return None

    def due_reminders(self):
        """Pop reminders whose time has come; return their texts.
        Repeating reminders roll to their next cycle instead."""
        now = time.time()
        due = [r for r in self.reminders if r.get("due", 0) <= now]
        if due:
            keep = []
            for r in self.reminders:
                if r.get("due", 0) > now:
                    keep.append(r)
                elif r.get("repeat_days"):
                    step = max(1, int(r["repeat_days"])) * 86400
                    while r["due"] <= now:
                        r["due"] += step
                    keep.append(r)
            self.reminders = keep
            self.save()
        return [r["text"] for r in due]

    def upcoming_reminders(self):
        out = []
        for r in sorted(self.reminders, key=lambda x: x.get("due", 0)):
            mins = max(0, round((r["due"] - time.time()) / 60))
            out.append(f"in {mins} min: {r['text']}")
        return out

    # ---------- conversation history ----------

    def add_history(self, role, text):
        if text:
            self.history.append({"role": role, "text": str(text)[:500]})
            self.history = self.history[-MAX_HISTORY:]
            self.save()

    def history_text(self):
        if not self.history:
            return ""
        lines = ["Recent conversation (oldest first):"]
        lines += [f"{h['role']}: {h['text']}" for h in self.history]
        return "\n".join(lines)

    # ---------- feeding the brain ----------

    def context_text(self):
        """Read memory FRESH before every reply.

        Re-loads memory.json and reads memory.md from disk, so
        hand edits are known immediately.
        """
        self.load()
        parts = [f"Today is {date.today().isoformat()}."]
        if self.user_name:
            parts.append(f"User's name: {self.user_name}.")
        if self.favourite_apps:
            parts.append("Favourite apps: "
                         + ", ".join(self.favourite_apps))
        if self.facts:
            parts.append("Facts you remember about the user:")
            parts += [f"- {x}" for x in self.facts]
        if self.preferences:
            parts.append("Their preferences (follow these):")
            parts += [f"- {x}" for x in self.preferences]
        if self.notes:
            parts.append("Their recent notes:")
            parts += [f"- {x}" for x in self.notes[-10:]]
        if self.commands:
            parts.append("Commands they taught you (phrase -> action):")
            parts += [f'- "{p}" -> {a}' for p, a in self.commands.items()]
        upcoming = self.upcoming_reminders()
        if upcoming:
            parts.append("Waiting reminders: " + "; ".join(upcoming))
        # The notebook itself may have been hand-edited.
        try:
            with open(self.md_path, encoding="utf-8") as f:
                md = f.read().strip()
            if md:
                parts.append("Your notebook (memory.md, as it is now):\n"
                             + md[:3000])
        except OSError:
            pass
        hist = self.history_text()
        if hist:
            parts.append(hist)
        return "\n".join(parts)


