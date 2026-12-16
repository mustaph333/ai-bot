# ============================================================
#  main.py - start the cat:   python main.py        (v2)
#
#  Wires it together, bro-style:
#    memory read before every reply -> plan first (dry-run)
#    -> Isaac's Yes -> act -> verify/report -> remember.
#
#    cat_ui  = floating cat    brain  = Gemini + personality
#    actions = safe hands      memory = notebook that learns
#    vision  = screenshot eyes router = instant local commands
#    voice   = optional ears/mouth
# ============================================================

import os
import threading
import time
from datetime import datetime

import actions
import brain as brain_module
import memory as memory_module
import router
import startup
import updater
import watch
import vision
import voice
from cat_ui import CatUI

try:
    import config
except ImportError:
    import importlib.util
    _spec = importlib.util.spec_from_file_location(
        "config", os.path.join(os.path.dirname(__file__),
                               "config.example.py"))
    config = importlib.util.module_from_spec(_spec)
    _spec.loader.exec_module(config)

API_KEY = (os.environ.get("GEMINI_API_KEY")
           or getattr(config, "GEMINI_API_KEY", ""))
DRY_RUN = getattr(config, "DRY_RUN", True)
VOICE_OUT = getattr(config, "VOICE_ENABLED", True)
VOICE_NAME = getattr(config, "VOICE_NAME", "") or None
PROACTIVE = getattr(config, "PROACTIVE_SUGGESTIONS", True)
AUTO_UPDATE = getattr(config, "AUTO_UPDATE", True)
AUTO_RESTART = getattr(config, "AUTO_RESTART", False)
WATCH_REMINDERS = getattr(config, "WATCH_REMINDERS", True)
GREETING = getattr(config, "GREETING", True)
ANIME_SITE = getattr(config, "ANIME_SITE", "animenana")
ANIME_SITE_URL = getattr(config, "ANIME_SITE_URL", "")
START_WITH_WINDOWS = getattr(config, "START_WITH_WINDOWS", False)


class DesktopCat:
    def __init__(self):
        self.memory = memory_module.Memory()
        self.brain = brain_module.GeminiBrain(
            api_key=API_KEY,
            model=getattr(config, "GEMINI_MODEL", "gemini-2.5-flash"),
            user_name=getattr(config, "USER_NAME", "Isaac"),
        )
        self.ui = CatUI(on_message=self.handle_message,
                        on_voice=self.handle_voice)
        self.callbacks = {
            "set_reminder": self.schedule_reminder,
            "list_reminders": self.memory.upcoming_reminders,
            "take_note": self.memory.add_note,
            "clipboard_get": self._clipboard_get,
            "clipboard_set": self._clipboard_set,
            "describe_screen": self.describe_screen,
        }
        if WATCH_REMINDERS:
            watch.ensure_default_reminders(self.memory)
        self._restore_reminders()

    # ---------- clipboard (via tkinter, thread-safe enough) ----------

    def _clipboard_get(self):
        box = {}
        done = threading.Event()

        def grab():
            try:
                box["text"] = self.ui.root.clipboard_get()
            except Exception:
                box["text"] = ""
            done.set()
        self.ui.root.after(0, grab)
        done.wait(timeout=3)
        return box.get("text", "")

    def _clipboard_set(self, text):
        def put():
            self.ui.root.clipboard_clear()
            self.ui.root.clipboard_append(text)
            self.ui.root.update()
        self.ui.root.after(0, put)

    # ---------- reminders (persist in memory.json) ----------

    def schedule_reminder(self, seconds, text):
        self.memory.add_reminder(seconds, text)
        self._arm_timer(seconds, {"text": text})

    def _arm_timer(self, seconds, reminder):
        timer = threading.Timer(seconds, self._fire_reminder,
                                args=(reminder,))
        timer.daemon = True
        timer.start()

    def _fire_reminder(self, reminder):
        text = reminder.get("text", "Reminder!")
        if reminder.get("tag") and reminder.get("repeat_days"):
            # Weekly watch reminder: roll to next week, re-arm.
            due = self.memory.reschedule_repeat(
                reminder["tag"], reminder["repeat_days"])
            if due:
                self._arm_timer(max(1, due - time.time()), reminder)
        else:
            self.memory.due_reminders()  # clean the stored copy
        self.ui.show_reply(f"⏰ {text}", seconds=25)
        voice.speak(f"Reminder: {text}", enabled=VOICE_OUT, voice_name=VOICE_NAME)

    def _restore_reminders(self):
        for r in list(self.memory.reminders):
            wait = r.get("due", 0) - time.time()
            if wait > 0:
                self._arm_timer(wait, r)
            elif r.get("tag") and r.get("repeat_days"):
                # Missed while asleep: fire once, then weekly.
                self._arm_timer(2, r)
            else:
                late = dict(r, text=r["text"] + " (was due while I slept)")
                self._arm_timer(2, late)

    # ---------- screen vision ----------

    def describe_screen(self, question):
        """Screenshot -> Gemini. Returns ActionResult; a click
        in the answer becomes a dry-run plan, never auto-click."""
        image_b64, size = vision.take_screenshot()
        if not image_b64:
            return actions.ActionResult(
                False, "I can't grab the screen. Is Pillow installed? "
                       "pip install Pillow")
        result = self.brain.think_with_image(
            question, image_b64, self.memory.context_text())
        click = result.get("click")
        if click and size:
            x, y = vision.to_pixels(click["x"], click["y"], size)
            plan_action = {"name": "click_at", "x": x, "y": y,
                           "label": click["label"]}
            # Hand the click back as a pending plan for Isaac.
            threading.Thread(
                target=self._offer_plan,
                args=(plan_action, result["reply"]), daemon=True).start()
            return actions.ActionResult(
                True, result["reply"] + " Plan shown - your Yes decides.")
        return actions.ActionResult(True, result["reply"])

    # ---------- conversation ----------

    def handle_message(self, text):
        threading.Thread(target=self._think, args=(text,),
                         daemon=True).start()

    def handle_voice(self):
        def listen_and_think():
            text = voice.listen()
            if text:
                self.ui.show_reply(f"You said: {text}", seconds=6)
                self._think(text)
            else:
                self.ui.show_reply(
                    "Heard nothing. Mic on? SpeechRecognition + "
                    "pyaudio installed? Typing still works.")
        threading.Thread(target=listen_and_think, daemon=True).start()

    def _think(self, text):
        self.memory.add_history("Isaac", text)

        # 1) Learned command? Instant, still through the plan gate.
        learned = self.memory.find_command(text)
        if learned:
            self._offer_plan(learned, "On it. You taught me that one.")
            return

        # 2) Fast local reflexes (work even without a brain key).
        local = router.parse_local(text, apps=config.APPS,
                                   folders=config.FOLDERS)
        if local:
            self._apply_learning(local)
            if local.get("action"):
                self._offer_plan(local["action"], local.get("reply", ""))
            else:
                self._say(local.get("reply", "Done."))
            return

        # 3) Brain, with memory read fresh before the reply.
        result = self.brain.think(
            user_text=text,
            memory_text=self.memory.context_text(),
            apps=config.APPS, folders=config.FOLDERS)
        self._apply_learning(result)
        reply = result["reply"]
        if result.get("suggestion"):
            reply += f"\n💡 {result['suggestion']}"
        if result.get("action"):
            self._offer_plan(result["action"], reply)
        else:
            self._say(reply)

    def _apply_learning(self, result):
        if result.get("remember"):
            if self.memory.add_fact(result["remember"]):
                actions.log(f"learned fact: {result['remember']}")
        if result.get("preference"):
            if self.memory.add_preference(result["preference"]):
                actions.log(f"learned preference: {result['preference']}")
        learn = result.get("learn_command")
        if isinstance(learn, dict):
            if self.memory.learn_command(learn.get("phrase"),
                                         learn.get("action")):
                actions.log(f"learned command: {learn}")

    # ---------- dry-run gate: plan -> Yes -> act ----------

    def _offer_plan(self, action, reply):
        risk = actions.classify_action(action)
        if risk == actions.REFUSED:
            self._say(actions.run_action(action, config).message)
            return
        if actions.needs_confirmation(action, dry_run=DRY_RUN):
            plan = actions.build_plan(action, dry_run=DRY_RUN)
            if reply:
                self.ui.show_reply(reply, seconds=12)
            self.ui.root.after(0, lambda: self.ui.ask_confirmation(
                plan,
                on_yes=lambda: threading.Thread(
                    target=self._execute, args=(action, reply),
                    daemon=True).start(),
                on_no=lambda: self._say(
                    "Cancelled. Nothing done. Your call, always.")))
            return
        self._execute(action, reply)

    def _execute(self, action, reply):
        result = actions.run_action(
            action, config, confirmed=True, callbacks=self.callbacks,
            dry_run=DRY_RUN)
        # describe_screen already includes its own report.
        if action.get("name") == "describe_screen":
            self._say(result.message)
        else:
            self._say(reply if result.ok and reply else result.message)

    def _say(self, text):
        if not text:
            return
        self.memory.add_history("Cat", text)
        self.ui.show_reply(text, seconds=14)
        voice.speak(text, enabled=VOICE_OUT, voice_name=VOICE_NAME)

    # ---------- proactive, bro-style (gentle) ----------

    def _proactive_loop(self):
        suggestions = [
            "Stretch. Water. Then back to building, Isaac.",
            "One small win today beats ten plans. What's the win?",
            "German B1 won't learn itself. 10 minutes?",
            "Commit something. Future Isaac says thanks.",
        ]
        i = 0
        while True:
            time.sleep(45 * 60)
            if PROACTIVE:
                self.ui.show_reply("💡 " + suggestions[i % len(suggestions)],
                                   seconds=15)
                i += 1

    # ---------- auto-update: bro upgrades, Isaac restarts ----------

    def _start_updater(self):
        def landed(result):
            msg = (f"Updated to v{result['version']}, "
                   f"{len(result['files_changed'])} files. ")
            if AUTO_RESTART:
                self.ui.root.after(0, lambda: self.ui.show_reply(
                    msg + "Restarting me now...", seconds=8))
                self.ui.root.after(2500, self._restart)
            else:
                self.ui.root.after(0, lambda: self.ui.show_reply(
                    msg + "Restart me to use it.", seconds=25))
        updater.check_in_background(on_updated=landed,
                                    enabled=AUTO_UPDATE)

    def _restart(self):
        import sys
        os.execv(sys.executable, [sys.executable] + sys.argv)

    # ---------- startup greeting (v2.4) ----------

    def _greet(self):
        """Bubble + voice, exactly Isaac's words, 3 buttons.
        Once per session: an auto-update restart inherits the
        env flag and stays quiet."""
        if startup.already_greeted():
            return
        startup.mark_greeted()
        self.memory.add_history("Cat", startup.GREETING_TEXT)
        self.ui.show_choices(startup.GREETING_TEXT, [
            ("Anime", self._greeting_anime),
            ("ARC Raiders", self._greeting_arc),
            ("Neither", self._greeting_neither),
        ])
        voice.speak(startup.GREETING_TEXT, enabled=VOICE_OUT,
                    voice_name=VOICE_NAME)

    def _greeting_anime(self):
        target = ANIME_SITE_URL.strip() or f"search: {ANIME_SITE}"
        self.ui.ask_confirmation(
            f"Plan (nothing done yet):\n"
            f"  1. Open anime ({target}) in your browser\n"
            f"Do it?",
            on_yes=lambda: self._say(startup.open_anime(
                ANIME_SITE, ANIME_SITE_URL)),
            on_no=lambda: self._say(
                "Cancelled. Nothing opened."))

    def _greeting_arc(self):
        self.ui.ask_confirmation(
            "Plan (nothing done yet):\n"
            "  1. Launch ARC Raiders through Steam\n"
            "Do it?",
            on_yes=lambda: self._say(
                startup.launch_arc_raiders()),
            on_no=lambda: self._say(
                "Cancelled. Nothing launched."))

    def _greeting_neither(self):
        self._say(startup.NEITHER_REPLY)

    def run(self):
        if START_WITH_WINDOWS:
            startup.install_startup()  # quiet; no-op off Windows
        if GREETING:
            self.ui.root.after(600, self._greet)
        elif not API_KEY:
            name = getattr(config, "USER_NAME", "Isaac")
            msg = (f"{name}, I need a brain: copy "
                   "config.example.py to config.py, paste your free "
                   "Gemini key, restart me. Local tricks work now.")
            self.ui.root.after(
                600, lambda: self.ui.show_reply(msg, seconds=16))
        self._start_updater()
        if PROACTIVE:
            threading.Thread(target=self._proactive_loop,
                             daemon=True).start()
        self.ui.run()

if __name__ == "__main__":
    DesktopCat().run()
