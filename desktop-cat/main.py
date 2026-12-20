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
import dive
import briefing as briefing_module
import filebrain
import gamecoach
import gamemode
import phonelink
import tray as tray_module
import memory as memory_module
import router
import streamvision
import startup
import updater
import watch
import vision
import voice
import wake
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
# Settings toggle: True (default) = Nova autostarts at
# login + first run installs Desktop/Start Menu icons.
START_WITH_WINDOWS = getattr(config, "START_WITH_WINDOWS", True)
WAKE_WORD = getattr(config, "WAKE_WORD", "nova") or "nova"
WAKE_ENABLED = getattr(config, "WAKE_ENABLED", True)
WAKE_LOW_RESOURCE = getattr(config, "WAKE_LOW_RESOURCE", True)
GAME_MODE = getattr(config, "GAME_MODE", True)
BRIEFING = getattr(config, "BRIEFING", True)
CHARACTER = getattr(config, "CHARACTER", "bluecat") or "bluecat"
FILE_ROOTS = getattr(config, "FILE_ROOTS", None)
PHONE_LINK_ENABLED = getattr(config, "PHONE_LINK_ENABLED", False)
PHONE_LINK_TOKEN = getattr(config, "PHONE_LINK_TOKEN", "") or ""
PHONE_LINK_PORT = getattr(config, "PHONE_LINK_PORT", 8765)
TRAY_ENABLED = getattr(config, "TRAY_ENABLED", True)
# v3.1 Skydive-like dive mode
DIVE_ENABLED = getattr(config, "DIVE_ENABLED", True)
FAST_MODE = getattr(config, "FAST_MODE", True)
PARTIAL_START = getattr(config, "PARTIAL_START", True)
TAKEOVER_STOP = getattr(config, "TAKEOVER_STOP", True)
AGENT_MAX_STEPS = getattr(config, "AGENT_MAX_STEPS", 12)
WATCH_INTERVAL = getattr(config, "WATCH_INTERVAL", 4)
WATCH_AUTO_OFF_MINUTES = getattr(
    config, "WATCH_AUTO_OFF_MINUTES", 10)
# v3.2 streaming vision (Gemini Live + fast frame loop)
STREAMING_VISION = getattr(config, "STREAMING_VISION", True)
STREAM_MODE = getattr(config, "STREAM_MODE", "auto") or "auto"
STREAM_FPS = getattr(config, "STREAM_FPS", 1.0)
STREAM_MIC = getattr(config, "STREAM_MIC", True)
STREAM_MAX_MINUTES = getattr(config, "STREAM_MAX_MINUTES", 10)
STREAM_MAX_FRAMES_PER_MIN = getattr(
    config, "STREAM_MAX_FRAMES_PER_MIN", 30)
STREAM_MAX_CALLS = getattr(config, "STREAM_MAX_CALLS", 180)
STREAM_HEARTBEAT_SECONDS = getattr(
    config, "STREAM_HEARTBEAT_SECONDS", 15)


class DesktopCat:
    def __init__(self):
        self.memory = memory_module.Memory()
        self.brain = brain_module.GeminiBrain(
            api_key=API_KEY,
            model=getattr(config, "GEMINI_MODEL", "gemini-4-hydrogen"),
            user_name=getattr(config, "USER_NAME", "Isaac"),
        )
        self.ui = CatUI(
            on_message=self.handle_message,
            on_voice=self.handle_voice,
            character=CHARACTER,
            # Sleep pose while game mode holds him silent.
            sleeping_fn=lambda: bool(
                getattr(getattr(self, "game", None), "active", False)),
            menu_actions={
                "install_icon": self._menu_install_icon,
                "start_with_windows": lambda: self._menu_startup(True),
                "stop_starting_with_windows":
                    lambda: self._menu_startup(False),
                "settings": self._open_settings,
                "watch_toggle": self._toggle_watch,
                "stream_toggle": self._toggle_stream,
            },
            on_stop=lambda: self._stop_task("Esc"),
            on_teach_circle=self._teach_circle)
        self.callbacks = {
            "set_reminder": self.schedule_reminder,
            "list_reminders": self.memory.upcoming_reminders,
            "take_note": self.memory.add_note,
            "clipboard_get": self._clipboard_get,
            "clipboard_set": self._clipboard_set,
            "describe_screen": self.describe_screen,
            "find_file": self._find_file,
            "open_file": self._open_file,
            "summarise_file": self._summarise_file,
            "game_coach": lambda a: (True, gamecoach.fps_advice(
                a.get("game", ""))),
            "driver_check": lambda a: (True,
                                       gamecoach.driver_advice()),
            "phone_status": lambda a: (True,
                                       self.phone_link.status()),
            "send_to_phone": self._send_to_phone,
            "briefing": lambda a: (True, self._briefing_text()),
        }
        # --- v3.1 dive state ---
        self.fast_mode = bool(FAST_MODE)
        self.routines = dive.RoutineStore()
        self._agent_gen = 0
        self._agent_active = False
        self._agent_task = ""
        self._takeover = dive.TakeoverDetector()
        self._watch_gen = 0
        self._watching = False
        self._find_gen = 0
        self._pending_circle = None
        self._partial_armed = False
        # --- v3.2 streaming vision state ---
        self._stream_gen = 0
        self._stream_state = streamvision.StreamState()
        self._stream_quota = None
        self._stream_gate = None
        self._stream_live_mic = False
        self._partial_started = None  # (step_text, at)
        if WATCH_REMINDERS:
            watch.ensure_default_reminders(self.memory)
        self.game = gamemode.GameMode(
            enabled=GAME_MODE, on_exit=self._game_exited)
        self.wake_listener = wake.WakeListener(
            on_command=self.handle_message,
            on_wake=self._woke,
            wake_word=WAKE_WORD, enabled=WAKE_ENABLED,
            low_resource=WAKE_LOW_RESOURCE,
            paused_fn=lambda: self.game.active or getattr(
                self, "_stream_live_mic", False),
            on_partial=self._on_partial)
        self.phone_link = phonelink.PhoneLink(
            on_command=self.handle_message,
            token=PHONE_LINK_TOKEN, port=PHONE_LINK_PORT,
            enabled=PHONE_LINK_ENABLED, log=actions.log)
        self.tray = tray_module.TrayIcon(
            enabled=TRAY_ENABLED,
            actions={
                "talk": lambda: self.ui.root.after(0, self.ui.talk),
                "type": lambda: self.ui.root.after(
                    0, self.ui.open_input),
                "settings": lambda: self.ui.root.after(
                    0, self._open_settings),
                "install_icon": lambda: self.ui.root.after(
                    0, self._menu_install_icon),
                "start_with_windows": lambda: self.ui.root.after(
                    0, lambda: self._menu_startup(True)),
                "stop_starting_with_windows":
                    lambda: self.ui.root.after(
                        0, lambda: self._menu_startup(False)),
                "close": lambda: self.ui.root.after(
                    0, self.ui.root.destroy),
            })
        self._restore_reminders()

    # ---------- right-click menu / wake state ----------

    def _woke(self):
        self._partial_armed = True
        self.ui.set_listening(True)
        self.ui.show_reply("Yes, Isaac?", seconds=5)

    def _menu_startup(self, install):
        fn = (startup.install_startup if install
              else startup.remove_startup)
        _ok, msg = fn()
        if not install and START_WITH_WINDOWS:
            msg += (" (config.py START_WITH_WINDOWS = True "
                    "re-adds it - set False to keep it off.)")
        self._say(msg)

    def _menu_install_icon(self):
        def work():
            _ok, msg = startup.install_all()
            self.ui.root.after(0, lambda: self._say(msg))
        threading.Thread(target=work, daemon=True).start()
        self.ui.show_reply("Installing my Nova icon...",
                           seconds=6)

    def _ensure_icons_autostart(self):
        """Background: first v3.3+ run installs Desktop +
        Start Menu icons + autostart once (marker file);
        after that the START_WITH_WINDOWS toggle just keeps
        autostart present. Quiet; log only."""
        try:
            did, msg = startup.first_run_install()
            if did:
                actions.log(f"nova install: {msg}")
                self.ui.root.after(0, lambda: self.ui.show_reply(
                    "Nova icon is on your Desktop now, and "
                    "I'll start myself when Windows starts.",
                    seconds=14))
                return
            if (START_WITH_WINDOWS
                    and not startup.autostart_enabled()):
                ok, msg = startup.install_startup()
                actions.log(f"autostart ensure: {ok} {msg}")
        except Exception as exc:
            actions.log(f"nova install failed: {exc}")

    def _open_settings(self):
        import subprocess
        import sys
        here = os.path.dirname(os.path.abspath(__file__))
        target = os.path.join(here, "config.py")
        if not os.path.exists(target):
            target = os.path.join(here, "config.example.py")
        try:
            if sys.platform.startswith("win"):
                os.startfile(target)  # noqa: S606 - his own config
            else:
                subprocess.Popen(["xdg-open", target])
            self.ui.show_reply(
                "Settings open. Edit, save, restart me.",
                seconds=10)
        except Exception:
            self.ui.show_reply(
                f"Settings file: {target}", seconds=15)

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
        if self.game.hold(f"Reminder: {text}"):
            return  # silent mid-match; summary after game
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
            question, image_b64, self.memory.context_text(),
            fast=self.fast_mode)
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

    # ---------- file brain / phone link (v3.0) ----------

    def _find_file(self, action):
        return filebrain.describe_matches(
            action.get("query", ""), roots=FILE_ROOTS)

    def _open_file(self, action):
        return filebrain.open_file(
            action.get("query", ""), roots=FILE_ROOTS)

    def _summarise_file(self, action):
        name, text = filebrain.read_text(
            action.get("query", ""), roots=FILE_ROOTS)
        if not name:
            return False, text
        summary = filebrain.local_summary(name, text)
        # Gemini polish when a key exists; local summary is
        # the honest offline fallback, file text capped.
        if API_KEY:
            result = self.brain.think(
                user_text=("Summarise this file in 3 short "
                           "lines, verdict first. File "
                           f"{name}:\n{text[:6000]}"),
                memory_text="", apps={}, folders={})
            reply = (result.get("reply") or "").strip()
            if reply and "hiccup" not in reply:
                return True, f"{name}: {reply}"
        return True, summary

    def _send_to_phone(self, action):
        count = phonelink.queue_to_phone(action.get("text", ""))
        if not count:
            return False, "Queue what for your phone?"
        return True, (f"Queued for your phone ({count} waiting). "
                      "Phone xs picks it up on your Wi-Fi.")

    # ---------- conversation ----------

    def handle_message(self, text):
        threading.Thread(target=self._think_wrapped, args=(text,),
                         daemon=True).start()

    def _think_wrapped(self, text):
        # Think pose while waiting (local reflexes finish fast,
        # Gemini takes a moment); reply clears it via show_reply.
        self.ui.set_thinking(True)
        try:
            self._think(text)
        finally:
            self.ui.set_thinking(False)

    def handle_voice(self):
        def listen_and_think():
            self._partial_armed = True
            try:
                text = voice.listen_with_partials(
                    on_partial=self._on_partial)
            finally:
                self._partial_armed = False
                self.ui.set_listening(False)
            if text:
                self.ui.show_reply(f"You said: {text}", seconds=6)
                self._think_wrapped(text)
            else:
                self.ui.show_reply(
                    "Heard nothing. Mic on? SpeechRecognition + "
                    "sounddevice installed? Right-click me to type.")
        threading.Thread(target=listen_and_think, daemon=True).start()

    def _think(self, text):
        self.ui.set_listening(False)
        self._partial_armed = False
        self.memory.add_history("Isaac", text)
        # Partial-start dedupe: a safe first step already
        # started while he talked - don't do it twice.
        text = self._strip_partial_started(text)
        if text is None:
            return
        # v3.2 streaming commands first (privacy pause!),
        # then dive stop/corrections mid-task.
        if self._handle_stream(text):
            return
        if DIVE_ENABLED and self._handle_dive(text):
            return
        # Greeting answer by voice ("anime"/"ARC Raiders"/
        # "neither") - no buttons since v2.9.
        if self.ui.handle_choice_text(text):
            return

        # 1) Learned command? Instant, still through the plan gate.
        learned = self.memory.find_command(text)
        if learned:
            self._offer_plan(learned, "On it. You taught me that one.")
            return

        # 2) Fast local reflexes (work even without a brain key).
        local = router.parse_local(text, apps=config.APPS,
                                   folders=config.FOLDERS)
        if local:
            if "game_mode" in local:
                reply = self.game.set_manual(local["game_mode"])
                # Turning off drains held messages via on_exit;
                # still confirm in the bubble (no voice needed
                # if he just turned it on).
                self.memory.add_history("Cat", reply)
                self.ui.show_reply(reply, seconds=12)
                if not self.game.active:
                    voice.speak(reply, enabled=VOICE_OUT,
                                voice_name=VOICE_NAME)
                return
            if local.get("briefing"):
                self._say(self._briefing_text())
                return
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

    # ---------- v3.1 dive: Skydive-like agent mode ----------

    def _on_partial(self, text):
        """Partial transcript while he talks: show it, and
        start a SAFE first step early (open known app only).
        Voice interrupt: a partial stop/privacy phrase kills
        streaming/agent at once, mid-sentence."""
        self.ui.show_partial(text)
        low = streamvision._low(text)
        if low in streamvision.STREAM_PAUSE:
            self._pause_stream()
            return
        if dive.is_stop(low) and (
                self._stream_state.mode != "off"
                or self._agent_active):
            self._stop_task("you interrupted")
            return
        if not (DIVE_ENABLED and PARTIAL_START
                and self._partial_armed):
            return
        found = dive.partial_safe_step(
            text, apps=config.APPS, folders=config.FOLDERS)
        if not found:
            return
        step_text, action = found
        if self._partial_started and \
                self._partial_started[0] == step_text and \
                time.time() - self._partial_started[1] < 30:
            return
        self._partial_started = (step_text, time.time())
        actions.log(f"partial-start: {step_text}")
        self.ui.show_reply(
            f"Starting: {step_text}… keep talking.", seconds=8)
        threading.Thread(
            target=lambda: actions.run_action(
                action, config, confirmed=True,
                callbacks=self.callbacks, dry_run=False),
            daemon=True).start()

    def _strip_partial_started(self, text):
        """Remove an already-started partial step from the
        final transcript. None = nothing left to do."""
        if not self._partial_started:
            return text
        step_text, at = self._partial_started
        if time.time() - at > 60:
            self._partial_started = None
            return text
        low = text.lower().strip()
        # Wake prefix may still be on the final transcript.
        low = dive.re.sub(
            r"^(?:hey |ok |okay |yes )?(?:nova|siri|xs|x)[,:\s]+",
            "", low)
        if not low.startswith(step_text):
            return text
        rest = low[len(step_text):].strip(" .,")
        rest = dive.re.sub(r"^(?:and then|then|and)\s+", "",
                           rest)
        self._partial_started = None
        if not rest:
            self._say(f"Already on it: {step_text}.")
            return None
        return rest

    def _handle_dive(self, text):
        """Dive commands. True = handled here."""
        # Pending circle teach: next message is the lesson.
        if self._pending_circle:
            return self._circle_lesson(text)
        cmd = dive.parse_command(
            text, apps=config.APPS, folders=config.FOLDERS)
        if not cmd:
            # Bare new command mid-task: don't fight the task.
            if self._agent_active and not dive.is_stop(text):
                self._say(
                    f"Busy: {self._agent_task}. Say stop, or "
                    "correct me: 'no, do X instead'.")
                return True
            return False
        kind = cmd["kind"]
        if kind == "stop":
            self._stop_task("you said stop")
            return True
        if kind == "correction":
            was = self._agent_task
            self._agent_gen += 1
            self._agent_active = False
            task = cmd["task"]
            sub = dive.parse_command(
                task, apps=config.APPS, folders=config.FOLDERS)
            if sub and sub["kind"] == "agent":
                self._say(f"Got it, changing: {task}")
                self._start_agent(task)
            elif dive.step_to_action(
                    task, config.APPS, config.FOLDERS) or \
                    task.lower().startswith("click"):
                self._say(f"Got it, changing: {task}")
                self._start_agent(task)
            else:
                if was:
                    self._say("Stopped that. New plan:")
                self._think(task)
            return True
        if kind == "watch_on":
            self._start_watch()
            return True
        if kind == "watch_off":
            self._stop_watch()
            self._say("Screen watch off.")
            return True
        if kind == "fast_on":
            self.fast_mode = True
            self._say("Fast mode on. Smaller screenshots, "
                      "quicker brain, same safety.")
            return True
        if kind == "fast_off":
            self.fast_mode = False
            self._say("Normal speed. Bigger screenshots, "
                      "deeper thinking.")
            return True
        if kind == "teach_circle":
            self._teach_circle()
            return True
        if kind == "input_mode":
            self.ui.set_input_mode(cmd["mode"])
            if cmd["mode"] == "voice":
                self._say("Voice mode. Click me and talk.")
            return True
        if kind == "email_draft":
            self._email_draft(cmd["draft"])
            return True
        if kind == "find_frame":
            self._start_find_frame(cmd["what"], cmd["pause"])
            return True
        if kind == "routine_create":
            ok, msg = self.routines.create(
                cmd["name"], cmd["steps"])
            self._say(msg)
            return True
        if kind == "routine_list":
            self._say(self.routines.listing())
            return True
        if kind == "routine_delete":
            name = cmd["name"]
            self.ui.root.after(0, lambda: self.ui.ask_confirmation(
                f"Delete routine '{name}'?",
                on_yes=lambda: self._say(
                    self.routines.delete(name)[1]),
                on_no=lambda: self._say("Kept it.")))
            return True
        if kind == "routine_run":
            steps_text = self.routines.get(cmd["name"])
            if not steps_text:
                self._say(f"No routine '{cmd['name']}'. "
                          + self.routines.listing())
                return True
            self._start_agent(steps_text)
            return True
        if kind == "game_help":
            result = self.describe_screen(
                "Game help: what game/state is this, what "
                "should Isaac do next, one clear move, plus "
                "one FPS/settings tip if relevant. Short.")
            self._say(result.message)
            return True
        if kind == "agent":
            self._start_agent(cmd["task"])
            return True
        return False

    # ----- agent task lifecycle -----

    def _start_agent(self, task):
        steps = dive.plan_steps(
            task, apps=config.APPS, folders=config.FOLDERS)
        if not steps:
            self._say("Do what, exactly?")
            return
        refused = [s for s in steps
                   if s["risk"] == actions.REFUSED]
        if refused:
            self._say("Refused: " + refused[0]["reason"]
                      + ". No delete/send/pay/password/shell "
                      "by agent. Ever.")
            return
        self._agent_gen += 1
        gen = self._agent_gen
        self._agent_task = task
        needs_yes = DRY_RUN or any(
            s["risk"] != actions.SAFE or s["action"] is None
            for s in steps)
        if needs_yes:
            plan = dive.build_plan_text(task, steps)
            self.ui.root.after(0, lambda: self.ui.ask_confirmation(
                plan,
                on_yes=lambda: self._run_agent(gen, task, steps),
                on_no=lambda: self._say(
                    "Cancelled. Nothing done.")))
        else:
            self._run_agent(gen, task, steps)

    def _run_agent(self, gen, task, steps):
        if gen != self._agent_gen:
            return
        self._agent_active = True
        self.ui.show_reply(f"On it: {task}", seconds=10)
        threading.Thread(
            target=self._agent_thread, args=(gen, task, steps),
            daemon=True).start()
        if TAKEOVER_STOP:
            threading.Thread(
                target=self._takeover_monitor, args=(gen,),
                daemon=True).start()

    def _agent_thread(self, gen, task, steps):
        runner = dive.AgentRunner(
            execute=self._agent_execute,
            confirm=self._confirm_blocking,
            say=lambda t: self.ui.show_reply(t, seconds=12),
            screenshot=lambda: vision.screenshot_with_fingerprint(
                vision.FAST_WIDTH if self.fast_mode
                else vision.MAX_WIDTH),
            brain_step=lambda t, img, hist:
                self.brain.agent_step(
                    t, img, self.memory.context_text(), hist),
            stopped=lambda: gen != self._agent_gen,
            agent_moved=self._takeover.agent_moved,
            max_steps=AGENT_MAX_STEPS,
            step_delay=0.25 if self.fast_mode else 0.6)
        try:
            ok, msg = runner.run_steps(task, steps)
        except Exception as exc:
            ok, msg = False, f"Agent stopped: {exc}"
        if gen == self._agent_gen:
            self._agent_active = False
            self._say(msg)
            if ok:
                self.ui.celebrate()

    def _agent_execute(self, action):
        if action.get("name") in ("click_at", "move_mouse"):
            self.ui.show_marker(action.get("x", 0),
                                action.get("y", 0),
                                action.get("label", ""))
        result = actions.run_action(
            action, config, confirmed=True,
            callbacks=self.callbacks, dry_run=False)
        return result.ok, result.message

    def _confirm_blocking(self, text):
        """Yes/No popup that blocks the agent thread."""
        box = {}
        done = threading.Event()

        def yes():
            box["ok"] = True
            done.set()

        def no():
            box["ok"] = False
            done.set()

        self.ui.root.after(
            0, lambda: self.ui.ask_confirmation(text, yes, no))
        done.wait(timeout=180)
        return bool(box.get("ok"))

    def _takeover_monitor(self, gen):
        try:
            import pyautogui
        except ImportError:
            return
        try:
            self._takeover.start(pyautogui.position())
        except Exception:
            return
        while gen == self._agent_gen and self._agent_active:
            time.sleep(0.2)
            try:
                pos = pyautogui.position()
            except Exception:
                return
            if self._takeover.feed(pos):
                self._stop_task("you grabbed the mouse")
                return

    def _stop_task(self, reason):
        was_active = self._agent_active
        self._agent_gen += 1
        self._agent_active = False
        self._find_gen += 1
        was_streaming = self._stream_state.mode != "off"
        self._stop_stream(silent=True)
        if was_active or was_streaming:
            self._say(f"Stopped - {reason}. Your PC, your call.")


    # ----- v3.2 streaming vision (Live + frame loop) -----

    def _handle_stream(self, text):
        """Streaming commands. True = handled here."""
        cmd = streamvision.parse_stream_command(text)
        if not cmd:
            return False
        kind = cmd["kind"]
        if kind == "stream_status":
            self._say(self._stream_state.status_text(
                self._stream_quota, self._stream_gate))
            return True
        if kind == "stream_off":
            self._stop_stream()
            self._say("Streaming vision off. Eyes closed.")
            return True
        if kind == "stream_pause":
            self._pause_stream()
            return True
        if kind == "stream_resume":
            if self._stream_state.mode == "paused":
                self._start_stream(self._stream_state.task)
            else:
                self._say("Not paused. Say 'streaming vision'.")
            return True
        if kind == "stream_on":
            if not STREAMING_VISION:
                self._say("Streaming vision is off in "
                          "config.py (STREAMING_VISION).")
                return True
            task = cmd.get("task", "")
            if task:
                # Agent acts while watching: upfront Yes.
                self.ui.root.after(
                    0, lambda: self.ui.ask_confirmation(
                        "Stream my screen AND work this task?\n"
                        f"{task}\nSend/Delete clicks still ask "
                        "again. Esc / stop / privacy pause "
                        "interrupts at once.",
                        on_yes=lambda: self._start_stream(task),
                        on_no=lambda: self._say(
                            "Cancelled. Nothing streamed.")))
            else:
                self._start_stream("")
            return True
        return False

    def _toggle_stream(self):
        if self._stream_state.mode in ("live", "loop"):
            self._pause_stream()
        elif self._stream_state.mode == "paused":
            self._start_stream(self._stream_state.task)
        else:
            self._start_stream("")

    def _start_stream(self, task):
        self._stop_watch()
        self._stream_gen += 1
        gen = self._stream_gen
        self._stream_quota = streamvision.QuotaGuard(
            frames_per_min=STREAM_MAX_FRAMES_PER_MIN,
            max_calls=STREAM_MAX_CALLS,
            max_minutes=STREAM_MAX_MINUTES)
        self._stream_gate = streamvision.FrameGate(
            heartbeat_seconds=STREAM_HEARTBEAT_SECONDS,
            min_interval=1.0 / max(0.2, min(1.0, STREAM_FPS)))
        self._stream_state.mode = "loop"
        self._stream_state.task = task
        self._stream_state.detail = "starting"
        self._stream_state.started_at = time.time()
        self._say(
            "Streaming vision on"
            + (f", task: {task}" if task else "")
            + ". I only send changed frames, never repeat "
            "passwords/codes. 'Privacy pause' closes my eyes, "
            "'stop streaming' ends it.")
        threading.Thread(target=self._stream_thread,
                         args=(gen, task), daemon=True).start()

    def _pause_stream(self):
        if self._stream_state.mode == "off":
            self._say("Eyes already closed.")
            return
        self._stream_gen += 1
        self._stream_live_mic = False
        self._stream_state.mode = "paused"
        self._stream_state.detail = "privacy pause"
        self._say("Privacy pause. Eyes closed, mic closed, "
                  "nothing sent. Say 'resume streaming'.")

    def _stop_stream(self, silent=False):
        self._stream_gen += 1
        self._stream_live_mic = False
        self._stream_state.mode = "off"
        self._stream_state.task = ""
        self._stream_state.detail = ""

    def _stream_stopped(self, gen):
        return gen != self._stream_gen or \
            self._stream_state.mode in ("off", "paused")

    def _stream_thread(self, gen, task):
        mode = str(STREAM_MODE).lower()
        if mode in ("auto", "live"):
            ok, reason = streamvision.live_available(API_KEY)
            if ok:
                self._stream_state.mode = "live"
                self._stream_state.detail = "Gemini Live"
                self._stream_live_mic = bool(STREAM_MIC)
                streamer = streamvision.LiveStreamer(
                    api_key=API_KEY,
                    user_name=getattr(config, "USER_NAME",
                                      "Isaac"),
                    task=task,
                    grab_frame=lambda: vision
                    .frame_with_fingerprint(vision.FAST_WIDTH),
                    on_text=lambda t: self.ui.show_reply(
                        "👁 " + t, seconds=16),
                    on_action=lambda step, size:
                    self._stream_action(gen, step, size),
                    should_stop=lambda: self._stream_stopped(gen)
                    or self.game.active,
                    log=actions.log,
                    gate=self._stream_gate,
                    quota=self._stream_quota,
                    mic=STREAM_MIC, fps=STREAM_FPS)
                # Live video sessions rotate ~2 min upstream;
                # reconnect inside the same quota until stop.
                while not self._stream_stopped(gen):
                    ok, msg = streamer.run()
                    if self._stream_stopped(gen):
                        return
                    quota_ok, why = self._stream_quota.check()
                    if not quota_ok:
                        self._pause_stream()
                        self.ui.show_reply(
                            f"Streaming paused: {why}.",
                            seconds=16)
                        return
                    if not ok:
                        self.ui.show_reply(
                            "Gemini Live unavailable ("
                            + msg[:120] + ") - fast frame "
                            "loop instead.", seconds=16)
                        break
                    # clean rotation: reconnect quietly
                else:
                    return
                if self._stream_stopped(gen):
                    return
            elif mode == "live":
                self.ui.show_reply(
                    f"Live unavailable: {reason}. Frame loop "
                    "instead - pip install google-genai for "
                    "true streaming.", seconds=16)
        self._stream_live_mic = False
        if not self._stream_stopped(gen):
            self._stream_loop(gen, task)

    def _stream_loop(self, gen, task):
        """Fast frame-loop fallback: capture ~2x/sec, call
        Gemini only on changed frames (gate + quota)."""
        self._stream_state.mode = "loop"
        self._stream_state.detail = "fast frame loop"
        history = []
        steps_done = 0
        last_summary = 0.0
        while not self._stream_stopped(gen):
            if self.game.active:
                self._pause_stream()
                self.ui.show_reply(
                    "Streaming privacy-paused for game mode.",
                    seconds=12)
                return
            quota_ok, why = self._stream_quota.check()
            if not quota_ok:
                self._pause_stream()
                self.ui.show_reply(
                    f"Streaming paused: {why}. Say 'resume "
                    "streaming' for a fresh budget.",
                    seconds=16)
                return
            jpeg, size, fp = vision.frame_with_fingerprint(
                vision.FAST_WIDTH if self.fast_mode
                else vision.MAX_WIDTH)
            if jpeg and fp:
                send, _why = self._stream_gate.should_send(fp)
                if send:
                    import base64 as _b64
                    b64 = _b64.b64encode(jpeg).decode("ascii")
                    self._stream_quota.record()
                    if task:
                        decision = self.brain.agent_step(
                            task, b64,
                            self.memory.context_text(), history)
                        if self._stream_stopped(gen):
                            return
                        kind = str(decision.get(
                            "type", "")).lower()
                        reply = str(decision.get(
                            "reply") or "").strip()
                        if kind == "done":
                            self._stop_stream(silent=True)
                            self._say(reply or "Done.")
                            self.ui.celebrate()
                            return
                        if kind == "ask":
                            self._pause_stream()
                            self._say(reply or
                                      "I need your call here.")
                            return
                        if reply:
                            self.ui.show_reply(
                                "👁 " + reply, seconds=12)
                        if self._stream_action(
                                gen, decision, size):
                            steps_done += 1
                            history.append(
                                f"{kind} {decision.get('label','')}")
                            if steps_done >= AGENT_MAX_STEPS:
                                self._pause_stream()
                                self._say(
                                    "Hit my step limit while "
                                    "streaming. Say 'resume "
                                    "streaming' to continue.")
                                return
                    elif time.time() - last_summary >= 20:
                        last_summary = time.time()
                        result = self.brain.think_with_image(
                            "Streaming vision: in ONE short "
                            "line, what changed / what needs "
                            "Isaac? If nothing important, "
                            "reply exactly: nothing important. "
                            "Never repeat passwords/codes.",
                            b64, "", fast=True)
                        reply = (result.get("reply")
                                 or "").strip()
                        if reply and "nothing important" not in \
                                reply.lower():
                            self.ui.show_reply(
                                "👁 " + reply, seconds=16)
            time.sleep(0.5)

    def _stream_action(self, gen, step, size):
        """One streamed agent step through the safety walls.
        Returns True if it ran."""
        if self._stream_stopped(gen):
            return False
        action = dive.agent_action_to_action(step, size)
        if action is None:
            return False
        risk, extra, reason = dive.classify_step(action)
        if risk == actions.REFUSED:
            self.ui.show_reply(
                f"Refused while streaming: {reason}.",
                seconds=12)
            return False
        if extra and not self._confirm_blocking(
                "Extra check: click '"
                + str(action.get("label", "that"))
                + "'? This can send/delete. Your Yes only."):
            self.ui.show_reply("Skipped. Nothing sent.",
                               seconds=10)
            return False
        if action.get("name") == "wait":
            time.sleep(action.get("seconds", 1))
            return True
        if action.get("name") in ("click_at", "move_mouse"):
            self._takeover.agent_moved(
                (action.get("x"), action.get("y")))
        ok, _msg = self._agent_execute(action)
        return ok

    # ----- live screen watch / find video frame -----

    def _toggle_watch(self):
        if self._watching:
            self._stop_watch()
            self._say("Screen watch off.")
        else:
            self._start_watch()

    def _start_watch(self):
        if self._watching:
            self._say("Already watching. Say 'stop watching'.")
            return
        self._watch_gen += 1
        gen = self._watch_gen
        self._watching = True
        self._say(
            "Watching your screen. I only look closer when "
            "it changes, and I never repeat passwords/codes. "
            f"Auto-off in {WATCH_AUTO_OFF_MINUTES} min. "
            "Say 'stop watching'.")
        threading.Thread(target=self._watch_thread,
                         args=(gen,), daemon=True).start()

    def _stop_watch(self):
        self._watch_gen += 1
        self._watching = False

    def _watch_thread(self, gen):
        started = time.time()
        last_fp = None
        last_summary = 0.0
        interval = 1.5 if self.fast_mode else max(
            2.0, float(WATCH_INTERVAL))
        while gen == self._watch_gen and self._watching:
            if time.time() - started > \
                    WATCH_AUTO_OFF_MINUTES * 60:
                self._stop_watch()
                self.ui.show_reply(
                    "Screen watch auto-off. Say 'watch my "
                    "screen' to restart.", seconds=12)
                return
            if self.game.active:
                time.sleep(3)
                continue
            b64, _size, fp = vision.screenshot_with_fingerprint(
                vision.FAST_WIDTH)
            if b64 and fp:
                changed = last_fp is None or \
                    dive.diff_ratio(last_fp, fp) >= 0.03
                last_fp = fp
                if changed and \
                        time.time() - last_summary >= 25:
                    last_summary = time.time()
                    result = self.brain.think_with_image(
                        "Live watch: in ONE short line, what "
                        "changed / what needs Isaac? If "
                        "nothing important, reply exactly: "
                        "nothing important. Never repeat "
                        "passwords/codes.",
                        b64, "", fast=True)
                    reply = (result.get("reply") or "").strip()
                    if reply and "nothing important" not in \
                            reply.lower():
                        self.ui.show_reply(
                            "👀 " + reply, seconds=16)
            time.sleep(interval)

    def _start_find_frame(self, what, pause):
        self._find_gen += 1
        gen = self._find_gen

        def run():
            self._say(f"Watching for: {what}. Esc stops me.")
            started = time.time()
            last_fp = None
            while gen == self._find_gen:
                if time.time() - started > 300:
                    self._say("Five minutes, no frame found. "
                              "Stopped watching.")
                    return
                b64, _size, fp = \
                    vision.screenshot_with_fingerprint(
                        vision.FAST_WIDTH)
                if b64 and fp and (last_fp is None or
                                   dive.diff_ratio(
                                       last_fp, fp) >= 0.015):
                    last_fp = fp
                    result = self.brain.think_with_image(
                        f"Video frame hunt: is this frame "
                        f"showing: {what}? Reply first word "
                        "FOUND or NOT, then 5 words why. "
                        "Never repeat passwords/codes.",
                        b64, "", fast=True)
                    reply = (result.get("reply") or "").strip()
                    if reply.upper().startswith("FOUND"):
                        self._say(f"Found it: {what}. {reply}")
                        self.ui.celebrate()
                        if pause:
                            actions.run_action(
                                {"name": "press_keys",
                                 "keys": ["space"]},
                                config, confirmed=True,
                                callbacks=self.callbacks,
                                dry_run=False)
                        return
                time.sleep(1.2)

        if pause:
            self.ui.root.after(0, lambda: self.ui.ask_confirmation(
                f"Watch for '{what}' and press Space "
                "(pause) when found?",
                on_yes=lambda: threading.Thread(
                    target=run, daemon=True).start(),
                on_no=lambda: self._say("Cancelled.")))
        else:
            threading.Thread(target=run, daemon=True).start()

    # ----- draw-a-circle teach -----

    def _teach_circle(self):
        self.ui.show_reply(
            "Draw a circle round it. Esc cancels.", seconds=10)
        self.ui.draw_circle_teach(self._circle_done)

    def _circle_done(self, bbox):
        if not bbox:
            self._say("Circle cancelled or too small. "
                      "Draw a bigger one.")
            return

        def look():
            b64, _size = vision.crop_bbox(bbox)
            description = "that circled thing"
            if b64:
                result = self.brain.think_with_image(
                    "Isaac circled this region. In one short "
                    "line: what is it? Never repeat "
                    "passwords/codes.",
                    b64, "", fast=self.fast_mode)
                description = (result.get("reply")
                               or description).strip()
            self._pending_circle = {
                "bbox": bbox, "description": description}
            self._say(
                f"I see: {description} Tell me what to do "
                "with it, or say 'remember this as save "
                "button'.")

        threading.Thread(target=look, daemon=True).start()

    def _circle_lesson(self, text):
        pending = self._pending_circle
        self._pending_circle = None
        bbox = pending["bbox"]
        center = {"name": "click_at",
                  "x": (bbox[0] + bbox[2]) // 2,
                  "y": (bbox[1] + bbox[3]) // 2,
                  "label": pending["description"][:60]}
        m = dive.re.match(r"remember this as (.+)$",
                          text.strip(), dive.re.I)
        if m:
            name = m.group(1).strip().lower()
            self.memory.add_fact(
                f"Circled '{name}' = {pending['description']}")
            self.memory.learn_command(f"click {name}", center)
            self._say(
                f"Learned. Say 'click {name}' and I'll plan "
                "that click - your Yes still decides.")
            return True
        if dive.is_stop(text):
            self._say("Circle lesson cancelled.")
            return True
        low = text.lower()
        if any(w in low for w in ("click", "press", "open it",
                                  "open that", "tap")):
            self._agent_gen += 1
            gen = self._agent_gen
            self._agent_task = text
            steps = [{"text": text, "action": center,
                      "risk": actions.DANGEROUS,
                      "extra_confirm": bool(any(
                          w in low for w in
                          dive.CONFIRM_LABEL_WORDS)),
                      "reason": ""}]
            plan = dive.build_plan_text(text, steps)
            self.ui.root.after(0, lambda: self.ui.ask_confirmation(
                plan,
                on_yes=lambda: self._run_agent(gen, text, steps),
                on_no=lambda: self._say("Cancelled.")))
            return True
        self._start_agent(
            f"{text} (circled region: "
            f"{pending['description']})")
        return True

    # ----- email draft dictation (never sends) -----

    def _email_draft(self, draft):
        if dive.looks_secret(draft.get("body", "")):
            self._say("That draft smells like a secret. "
                      "I won't write or store it.")
            return

        def build():
            text = dive.local_email_draft(
                draft, getattr(config, "USER_NAME", "Isaac"))
            if API_KEY:
                result = self.brain.think(
                    user_text=(
                        "Polish this email draft, keep his "
                        "meaning, short and polite, reply "
                        "with ONLY the draft:\n" + text),
                    memory_text="", apps={}, folders={})
                reply = (result.get("reply") or "").strip()
                if reply and "hiccup" not in reply:
                    text = reply
            self.memory.add_note("Email draft: " + text[:300])
            self.ui.show_reply(text, seconds=45)
            self._say("Draft ready - I never send email. "
                      "Copy it?")
            self.ui.root.after(0, lambda: self.ui.ask_confirmation(
                "Copy this draft to your clipboard?\n\n"
                + text[:500],
                on_yes=lambda: self._clipboard_set(text),
                on_no=lambda: self._say(
                    "Draft stays in your notes.")))

        threading.Thread(target=build, daemon=True).start()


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
        if self.game.active:
            return  # bubble only mid-match, no voice over game
        voice.speak(text, enabled=VOICE_OUT, voice_name=VOICE_NAME)

    # ---------- game mode exit: held summary ----------

    def _game_exited(self, held):
        if not held:
            return
        if len(held) == 1:
            text = f"While you played: {held[0]}"
        else:
            text = (f"While you played, {len(held)} things "
                    "waited:\n" + "\n".join(
                        f"- {m}" for m in held))
        self.memory.add_history("Cat", text)
        self.ui.show_reply(text, seconds=30)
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
                tip = suggestions[i % len(suggestions)]
                if not self.game.hold("Tip: " + tip):
                    self.ui.show_reply("💡 " + tip, seconds=15)
                i += 1

    # ---------- auto-update: bro upgrades, Isaac restarts ----------

    def _start_updater(self):
        def landed(result):
            msg = (f"Updated to v{result['version']}, "
                   f"{len(result['files_changed'])} files. ")
            if self.game.hold(msg + "Restart me to use it."):
                return  # never restart/talk mid-match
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
        """Bubble + voice, exactly Isaac's words, no buttons.
        Isaac answers by voice; choices stay pending for the
        wake word too.
        Once per session: an auto-update restart inherits the
        env flag and stays quiet."""
        if startup.already_greeted():
            return
        startup.mark_greeted()
        if self.game.active:
            self.game.hold(startup.GREETING_TEXT)
            return
        self.memory.add_history("Cat", startup.GREETING_TEXT)
        self.ui.show_choices(startup.GREETING_TEXT, [
            ("Anime", self._greeting_anime),
            ("ARC Raiders", self._greeting_arc),
            ("Neither", self._greeting_neither),
        ])
        voice.speak(startup.GREETING_TEXT, enabled=VOICE_OUT,
                    voice_name=VOICE_NAME)
        # Listen once for the spoken answer (if mic exists).
        if voice.voice_input_available():
            threading.Timer(4.5, self._listen_greeting_answer).start()

    def _listen_greeting_answer(self):
        if not self.ui._choices or self.game.active:
            return
        self.ui.set_listening(True)
        try:
            text = voice.listen(timeout=8, phrase_limit=6)
        finally:
            self.ui.set_listening(False)
        if text and not self.ui.handle_choice_text(text):
            self._think_wrapped(text)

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

    # ---------- morning briefing (v2.5, once per day) ----------

    def _briefing_text(self):
        return briefing_module.build_briefing(
            reminders=self.memory.reminders,
            user_name=getattr(config, "USER_NAME", "Isaac"))

    def _morning_briefing(self):
        if not BRIEFING:
            return
        today = datetime.now().date().isoformat()
        if self.memory.briefing_done(today):
            return
        self.memory.mark_briefing(today)
        text = self._briefing_text()
        if self.game.hold(text):
            return  # delivered in post-game summary
        self.memory.add_history("Cat", text)
        self.ui.show_reply(text, seconds=30)
        voice.speak(text, enabled=VOICE_OUT, voice_name=VOICE_NAME)

    def run(self):
        # Icon + autostart double-clicks must not open a
        # second cat. Auto-update restart waits a few sec
        # for the old process to release the mutex.
        wait = 5 if startup.already_greeted() else 0
        if not startup.acquire_single_instance(
                wait_seconds=wait):
            return  # Nova already running
        if GAME_MODE:
            self.game.poll_once()  # know before greeting speaks
        threading.Thread(target=self._ensure_icons_autostart,
                         daemon=True).start()
        if GREETING:
            self.ui.root.after(600, self._greet)
        elif not API_KEY:
            name = getattr(config, "USER_NAME", "Isaac")
            msg = (f"{name}, I need a brain: copy "
                   "config.example.py to config.py, paste your free "
                   "Gemini key, restart me. Local tricks work now.")
            self.ui.root.after(
                600, lambda: self.ui.show_reply(msg, seconds=16))
        # Briefing after the greeting, first start of the day.
        self.ui.root.after(15000 if GREETING else 2000,
                           self._morning_briefing)
        self.game.start()
        if WAKE_ENABLED:
            ok, _msg = self.wake_listener.start()
            # Not installed = quietly off; typing still works.
        if PHONE_LINK_ENABLED:
            ok, msg = self.phone_link.start()
            actions.log(f"phone link: {msg}")
            if not ok:
                self.ui.root.after(1200, lambda: self.ui.show_reply(
                    msg, seconds=16))
        if TRAY_ENABLED:
            self.tray.start()  # optional pystray; quiet if absent
        self._start_updater()
        if PROACTIVE:
            threading.Thread(target=self._proactive_loop,
                             daemon=True).start()
        self.ui.run()

if __name__ == "__main__":
    DesktopCat().run()
