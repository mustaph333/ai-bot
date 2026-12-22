# ============================================================
#  main.py - Bro, professional desktop voice assistant
#  Start:  python main.py   (or the Bro desktop icon)
#  Core only: natural commands, memory, wake word "Bro",
#  voice, trimmed screen agent, safety confirmations,
#  install/autostart, manual updates. First run: Bro
#  introduces himself, learns your name + favourite apps.
# ============================================================
import os
import threading
import time
from types import SimpleNamespace

import actions
import brain as brain_module
import dive
import memory as memory_module
import router
import startup
import tray as tray_module
import updater
import vision
import voice
import wake
from ui import BroUI

try:
    import config
except ImportError:
    import importlib.util
    _spec = importlib.util.spec_from_file_location(
        "config", os.path.join(os.path.dirname(__file__),
                               "config.example.py"))
    config = importlib.util.module_from_spec(_spec)
    _spec.loader.exec_module(config)

# Legacy config.py keys still read where they apply, ignored
# where the feature was removed; config file never rewritten.
API_KEY = (os.environ.get("GEMINI_API_KEY", "")
           or getattr(config, "GEMINI_API_KEY", ""))
DRY_RUN = getattr(config, "DRY_RUN", True)
VOICE_OUT = getattr(config, "VOICE_ENABLED", True)
VOICE_NAME = getattr(config, "VOICE_NAME", "") or None
INTRO_ENABLED = getattr(config, "INTRO_ENABLED",
                        getattr(config, "GREETING", True))
START_WITH_WINDOWS = getattr(config, "START_WITH_WINDOWS", True)
_wake = str(getattr(config, "WAKE_WORD", "bro") or "bro").lower()
WAKE_WORD = "bro" if _wake in ("nova", "siri", "xs", "x") else _wake
WAKE_ENABLED = getattr(config, "WAKE_ENABLED", True)
WAKE_LOW_RESOURCE = getattr(config, "WAKE_LOW_RESOURCE", True)
TRAY_ENABLED = getattr(config, "TRAY_ENABLED", True)
DIVE_ENABLED = getattr(config, "DIVE_ENABLED", True)
FAST_MODE = getattr(config, "FAST_MODE", True)
PARTIAL_START = getattr(config, "PARTIAL_START", True)
TAKEOVER_STOP = getattr(config, "TAKEOVER_STOP", True)
AGENT_MAX_STEPS = getattr(config, "AGENT_MAX_STEPS", 12)
AUTO_UPDATE = getattr(config, "AUTO_UPDATE", False)
AUTO_RESTART = getattr(config, "AUTO_RESTART", False)
_COMMAND_HINTS = ("open ", "close ", "launch ", "draft ",
                  "email ", "add ", "move ", "reschedule ",
                  "schedule ", "search ", "play ", "watch ",
                  "dictate", "type ", "click ", "remind ",
                  "let my ", "tell my ", "agent", "youtube",
                  "calendar", "update")


class BroApp:
    def __init__(self):
        self.memory = memory_module.Memory()
        self.detected_apps = actions.detect_installed_apps(
            getattr(config, "APPS", {}))
        self.runtime_config = SimpleNamespace(
            APPS=self.detected_apps,
            FOLDERS=getattr(config, "FOLDERS", {}))
        self.brain = brain_module.GeminiBrain(
            api_key=API_KEY,
            model=getattr(config, "GEMINI_MODEL",
                          "gemini-4-hydrogen"),
            user_name=self.user_name())
        self.ui = BroUI(
            on_message=self.handle_message,
            on_voice=self.handle_voice,
            menu_actions={
                "install_icon": self._menu_install_icon,
                "start_with_windows": lambda: self._menu_startup(True),
                "stop_starting_with_windows": lambda: self._menu_startup(False),
                "settings": self._open_settings,
                "check_updates": lambda: self.handle_message("check for updates"),
            },
            on_stop=lambda: self._stop_task("Esc"))
        self.callbacks = {
            "set_reminder": self.schedule_reminder,
            "list_reminders": self.memory.upcoming_reminders,
            "take_note": self.memory.add_note,
            "clipboard_get": self._clipboard_get,
            "clipboard_set": self._clipboard_set,
            "describe_screen": self.describe_screen,
            "email_draft": self._email_draft,
            "dictate": self._dictate,
            "edit_text": self._edit_text,
            "update_check": self._update_check,
            "update_apply": self._update_apply,
        }
        self.fast_mode = bool(FAST_MODE)
        self._agent_gen = 0
        self._agent_active = False
        self._agent_task = ""
        self._takeover = dive.TakeoverDetector()
        self._partial_armed = False
        self._partial_started = None
        self._intro_step = None
        self.wake_listener = wake.WakeListener(
            on_command=self.handle_message, on_wake=self._woke,
            wake_word=WAKE_WORD, enabled=WAKE_ENABLED,
            low_resource=WAKE_LOW_RESOURCE,
            on_partial=self._on_partial)
        self.tray = tray_module.TrayIcon(
            enabled=TRAY_ENABLED,
            actions={
                "talk": lambda: self.ui.root.after(0, self.ui.talk),
                "type": lambda: self.ui.root.after(0, self.ui.open_input),
                "settings": lambda: self.ui.root.after(0, self._open_settings),
                "install_icon": lambda: self.ui.root.after(0, self._menu_install_icon),
                "start_with_windows": lambda: self.ui.root.after(0, lambda: self._menu_startup(True)),
                "stop_starting_with_windows": lambda: self.ui.root.after(0, lambda: self._menu_startup(False)),
                "close": lambda: self.ui.root.after(0, self.ui.root.destroy),
            })
        self._restore_reminders()

    def user_name(self):
        return (str(getattr(config, "USER_NAME", "") or "").strip()
                or self.memory.user_name)

    def _ack(self):
        text = router.on_it_text(self.user_name())
        self.ui.show_reply(text, seconds=8, status="acting")
        voice.speak(text, enabled=VOICE_OUT, voice_name=VOICE_NAME)

    def _say(self, text, status="speaking"):
        if not text:
            return
        self.memory.add_history("Bro", text)
        self.ui.show_reply(text, seconds=16, status=status)
        voice.speak(text, enabled=VOICE_OUT, voice_name=VOICE_NAME)

    # ---------- first-run intro ----------
    def _intro_or_greet(self):
        if startup.already_greeted():
            return
        startup.mark_greeted()
        name = self.user_name()
        if INTRO_ENABLED and not self.memory.intro_done:
            text = router.intro_text(name, sorted(self.detected_apps))
            if not API_KEY:
                text += ("\nTip: add a free Gemini key in config.py "
                         "for chat/screen help; local commands work without it.")
            self._intro_step = "apps" if name else "name"
            self._say(text)
            if voice.voice_input_available():
                threading.Timer(7, self._listen_intro).start()
            return
        greeting = (f"Hi {name}, Bro here." if name else "Hi, Bro here.")
        greeting += " Say “Bro, …” or click Talk."
        if not API_KEY:
            greeting += " Add a free Gemini key in config.py for chat; local commands work now."
        self.ui.show_reply(greeting, seconds=12, status="idle")

    def _listen_intro(self):
        if not self._intro_step:
            return
        self.ui.set_listening(True)
        try:
            text = voice.listen(timeout=8, phrase_limit=8)
        finally:
            self.ui.set_listening(False)
        if text:
            self._think_wrapped(text)

    def _finish_intro(self, message):
        self._intro_step = None
        self.memory.set_profile(intro_done=True)
        self._say(message)

    def _handle_intro(self, text):
        if not self._intro_step:
            return False
        low = text.strip().lower().strip(" .!?")
        if low in ("skip", "later", "no", "none", "not now"):
            name = self.user_name()
            self._finish_intro("No problem" + (f", {name}" if name else "")
                               + ". Try: “open Chrome”, “draft an email…”, or ask “what can you do?”")
            return True
        local = router.parse_local(text, apps=self.runtime_config.APPS,
                                   folders=self.runtime_config.FOLDERS)
        if local and local.get("action"):
            self._intro_step = None
            self.memory.set_profile(intro_done=True)
            return False
        if self._intro_step == "name":
            name = router.parse_name_answer(text)
            if name:
                self.memory.set_profile(name=name)
                self.brain.user_name = name
                self._intro_step = "apps"
                detected = ", ".join(sorted(self.detected_apps)[:8])
                self._say(f"Nice to meet you, {name}. "
                          + (f"I found: {detected}. " if detected else "")
                          + "Which apps do you use most? Say e.g. “Chrome, Spotify and VS Code”, or “skip”.")
                if voice.voice_input_available():
                    threading.Timer(5, self._listen_intro).start()
                return True
            self._say("What should I call you? Say “my name is …”, or “skip”.")
            return True
        if self._intro_step == "apps":
            favourites = router.parse_favourite_apps(text, apps=self.runtime_config.APPS)
            if favourites:
                self.memory.set_profile(favourite_apps=favourites)
                name = self.user_name()
                self._finish_intro(f"All set{', ' + name if name else ''}. Saved: "
                                   + ", ".join(favourites)
                                   + f". Try “open {favourites[0]}”, “draft an email to …”, or “move my meeting to Friday 11am”.")
                return True
            self._say("Name a few apps, or say “skip”.")
            return True
        return False

    # ---------- menu / settings / install ----------
    def _woke(self):
        self._partial_armed = True
        name = self.user_name()
        self.ui.show_reply(f"Yes, {name}?" if name else "Yes?",
                           seconds=5, status="listening")

    def _menu_startup(self, install):
        fn = startup.install_startup if install else startup.remove_startup
        _ok, msg = fn()
        if not install and START_WITH_WINDOWS:
            msg += " (config.py START_WITH_WINDOWS = True re-adds it - set False to keep it off.)"
        self._say(msg)

    def _menu_install_icon(self):
        def work():
            _ok, msg = startup.install_all()
            self.ui.root.after(0, lambda: self._say(msg))
        threading.Thread(target=work, daemon=True).start()
        self.ui.show_reply("Installing Bro icon + autostart…", seconds=6, status="acting")

    def _ensure_icons_autostart(self):
        try:
            did, msg = startup.first_run_install()
            if did:
                actions.log(f"bro install: {msg}")
                self.ui.root.after(0, lambda: self.ui.show_reply(
                    "Bro icon is on your Desktop, and I'll start with Windows.", seconds=12))
                return
            if START_WITH_WINDOWS and not startup.autostart_enabled():
                ok, msg = startup.install_startup()
                actions.log(f"autostart ensure: {ok} {msg}")
        except Exception as exc:
            actions.log(f"bro install failed: {exc}")

    def _open_settings(self):
        import subprocess, sys
        here = os.path.dirname(os.path.abspath(__file__))
        target = os.path.join(here, "config.py")
        if not os.path.exists(target):
            target = os.path.join(here, "config.example.py")
        try:
            if sys.platform.startswith("win"):
                os.startfile(target)
            else:
                subprocess.Popen(["xdg-open", target])
            self.ui.show_reply("Settings open. Edit, save, restart Bro.", seconds=10)
        except Exception:
            self.ui.show_reply(f"Settings file: {target}", seconds=15)

    # ---------- clipboard / reminders ----------
    def _clipboard_get(self):
        box, done = {}, threading.Event()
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

    def schedule_reminder(self, seconds, text):
        self.memory.add_reminder(seconds, text)
        self._arm_timer(seconds, {"text": text})

    def _arm_timer(self, seconds, reminder):
        timer = threading.Timer(seconds, self._fire_reminder, args=(reminder,))
        timer.daemon = True
        timer.start()

    def _fire_reminder(self, reminder):
        text = reminder.get("text", "Reminder!")
        if reminder.get("tag") and reminder.get("repeat_days"):
            due = self.memory.reschedule_repeat(reminder["tag"], reminder["repeat_days"])
            if due:
                self._arm_timer(max(1, due - time.time()), reminder)
        else:
            self.memory.due_reminders()
        self._say(f"Reminder: {text}")

    def _restore_reminders(self):
        for r in list(self.memory.reminders):
            wait = r.get("due", 0) - time.time()
            if wait > 0:
                self._arm_timer(wait, r)
            elif r.get("tag") and r.get("repeat_days"):
                self._arm_timer(2, r)
            else:
                self._arm_timer(2, dict(r, text=r["text"] + " (was due while I was away)"))

    # ---------- core callbacks ----------
    def describe_screen(self, question):
        image_b64, size = vision.take_screenshot()
        if not image_b64:
            return actions.ActionResult(False, "I can't grab the screen. Is Pillow installed? pip install Pillow")
        result = self.brain.think_with_image(question, image_b64,
                                             self.memory.context_text(), fast=self.fast_mode)
        click = result.get("click")
        if click and size:
            x, y = vision.to_pixels(click["x"], click["y"], size)
            plan = {"name": "click_at", "x": x, "y": y, "label": click["label"]}
            threading.Thread(target=self._offer_plan, args=(plan, result["reply"]), daemon=True).start()
            return actions.ActionResult(True, result["reply"] + " Plan shown - your Yes decides.")
        return actions.ActionResult(True, result["reply"])

    def _email_draft(self, action):
        if dive.looks_secret(action.get("body", "")):
            return actions.ActionResult(False, "That draft looks like a secret. I won't write or store it.")
        text = dive.local_email_draft(action, self.user_name())
        polished = self.brain.polish_email(text)
        if polished:
            text = polished
        self.memory.add_note("Email draft: " + text[:300])
        self.ui.show_reply(text, seconds=45, status="acting")
        import webbrowser
        webbrowser.open(actions.gmail_draft_url(action))
        return actions.ActionResult(True, "Draft opened in Gmail - not sent. Review it and send it yourself if you want.")

    def _dictate(self, action):
        text = router.clean_dictation(action.get("text", ""))
        if dive.looks_secret(text):
            return actions.ActionResult(False, "That looks like a secret, so I won't copy or store it.")
        self._clipboard_set(text)
        self.ui.show_reply(text, seconds=30, status="acting")
        return actions.ActionResult(True, "Dictation copied to your clipboard. Paste it where you need it.")

    def _edit_text(self, action):
        text = action.get("text", "")
        if action.get("source") == "clipboard":
            text = self._clipboard_get()
        if not (text or "").strip():
            return actions.ActionResult(False, "There's no text to edit.")
        if dive.looks_secret(text):
            return actions.ActionResult(False, "That text looks like a secret, so I won't edit or copy it.")
        edited = self.brain.edit_text(action.get("instruction", "polish"), text) or router.clean_dictation(text)
        self.ui.show_reply(edited, seconds=45, status="acting")
        self.ui.ask_confirmation(
            "Copy this edited text to your clipboard?\n\n" + edited[:600],
            on_yes=lambda: (self._clipboard_set(edited), self._say("Copied.")),
            on_no=lambda: self._say("Kept your original."))
        return actions.ActionResult(True, "Edited text shown - confirm to copy it.")

    def _update_check(self, action):
        result = updater.check_for_update()
        if result["status"] == "update_available":
            return actions.ActionResult(True, f"Bro {result['remote_version']} is available (you have {result['version']}). Say “update yourself” to install it.")
        if result["status"] == "up_to_date":
            return actions.ActionResult(True, f"Bro is up to date (v{result['version']}).")
        return actions.ActionResult(False, "Couldn't check for updates (offline?).")

    def _update_apply(self, action):
        result = updater.check_and_update()
        if result["status"] == "updated":
            return actions.ActionResult(True, f"Updated to v{result['version']}. Restart Bro to use it.")
        if result["status"] == "up_to_date":
            return actions.ActionResult(True, "Already up to date.")
        return actions.ActionResult(False, "Update didn't land; nothing was changed.")

    # ---------- conversation ----------
    def handle_message(self, text):
        threading.Thread(target=self._think_wrapped, args=(text,), daemon=True).start()

    def _think_wrapped(self, text):
        self.ui.set_thinking(True)
        try:
            self._think(text)
        finally:
            if not self._agent_active:
                self.ui.set_status("idle")

    def handle_voice(self):
        def listen_and_think():
            self._partial_armed = True
            self.ui.set_listening(True)
            try:
                text = voice.listen_with_partials(on_partial=self._on_partial)
            finally:
                self._partial_armed = False
                self.ui.set_listening(False)
            if text:
                self.ui.show_transcript(text)
                self._think_wrapped(text)
            else:
                self._say("Heard nothing. Mic on? SpeechRecognition + sounddevice installed? Type instead if easier.")
        threading.Thread(target=listen_and_think, daemon=True).start()

    def _think(self, text):
        text = (text or "").strip()
        if not text:
            return
        self.ui.set_listening(False)
        self._partial_armed = False
        self.memory.add_history("User", text)
        text = self._strip_partial_started(text)
        if text is None:
            return
        if DIVE_ENABLED and self._handle_dive(text):
            return
        if self._handle_intro(text):
            return
        learned = self.memory.find_command(text)
        if learned:
            self._ack()
            self._offer_plan(learned, "You taught me that one.")
            return
        local = router.parse_local(text, apps=self.runtime_config.APPS,
                                   folders=self.runtime_config.FOLDERS)
        if local:
            self._apply_learning(local)
            if local.get("action"):
                self._ack()
                self._offer_plan(local["action"], local.get("reply", ""))
            else:
                self._say(local.get("reply", "Done."))
            return
        if text.lower().startswith(_COMMAND_HINTS):
            self._ack()
        result = self.brain.think(user_text=text, memory_text=self.memory.context_text(),
                                  apps=self.runtime_config.APPS, folders=self.runtime_config.FOLDERS)
        self._apply_learning(result)
        reply = result["reply"]
        if result.get("suggestion"):
            reply += f"\nTip: {result['suggestion']}"
        if result.get("action"):
            self._offer_plan(result["action"], reply)
        else:
            self._say(reply)

    def _apply_learning(self, result):
        profile = result.get("profile")
        if isinstance(profile, dict) and profile:
            self.memory.set_profile(**profile)
            if profile.get("name"):
                self.brain.user_name = profile["name"]
        if result.get("remember"):
            self.memory.add_fact(result["remember"])
        if result.get("preference"):
            self.memory.add_preference(result["preference"])
        learn = result.get("learn_command")
        if isinstance(learn, dict):
            self.memory.learn_command(learn.get("phrase"), learn.get("action"))

    # ---------- safety gate ----------
    def _offer_plan(self, action, reply):
        if actions.classify_action(action) == actions.REFUSED:
            self._say(actions.run_action(action, self.runtime_config).message)
            return
        if actions.needs_confirmation(action, dry_run=DRY_RUN):
            if reply:
                self.ui.show_reply(reply, seconds=20, status="confirm")
            self.ui.ask_confirmation(
                actions.build_plan(action, dry_run=DRY_RUN),
                on_yes=lambda: threading.Thread(target=self._execute, args=(action, reply), daemon=True).start(),
                on_no=lambda: self._say("Cancelled. Nothing done."))
            return
        self._execute(action, reply)

    def _execute(self, action, reply):
        self.ui.set_acting(True)
        result = actions.run_action(action, self.runtime_config, confirmed=True,
                                    callbacks=self.callbacks, dry_run=DRY_RUN)
        self.ui.set_acting(False)
        self._say(result.message)

    # ---------- screen agent ----------
    def _on_partial(self, text):
        self.ui.show_partial(text)
        if dive.is_stop(text) and self._agent_active:
            self._stop_task("you interrupted")
            return
        if not (DIVE_ENABLED and PARTIAL_START and self._partial_armed):
            return
        found = dive.partial_safe_step(text, apps=self.runtime_config.APPS,
                                       folders=self.runtime_config.FOLDERS)
        if not found:
            return
        step_text, action = found
        if self._partial_started and self._partial_started[0] == step_text and time.time() - self._partial_started[1] < 30:
            return
        self._partial_started = (step_text, time.time())
        self.ui.show_reply(f"Starting: {step_text}…", seconds=8, status="acting")
        threading.Thread(target=lambda: actions.run_action(
            action, self.runtime_config, confirmed=True,
            callbacks=self.callbacks, dry_run=False), daemon=True).start()

    def _strip_partial_started(self, text):
        if not self._partial_started:
            return text
        step_text, at = self._partial_started
        if time.time() - at > 60:
            self._partial_started = None
            return text
        low = dive.re.sub(r"^(?:hey |ok |okay |yes )?(?:bro|nova)[,:\s]+", "", text.lower().strip())
        if not low.startswith(step_text):
            return text
        rest = dive.re.sub(r"^(?:and then|then|and)\s+", "", low[len(step_text):].strip(" .,"))
        self._partial_started = None
        if not rest:
            self._say(f"Already on it: {step_text}.")
            return None
        return rest

    def _handle_dive(self, text):
        cmd = dive.parse_command(text, apps=self.runtime_config.APPS,
                                 folders=self.runtime_config.FOLDERS)
        if not cmd:
            if self._agent_active and not dive.is_stop(text):
                self._say(f"Busy: {self._agent_task}. Say stop, or “no, do X instead”.")
                return True
            return False
        kind = cmd["kind"]
        if kind == "stop":
            self._stop_task("you said stop")
        elif kind == "correction":
            self._agent_gen += 1
            self._agent_active = False
            self._say(f"Got it, changing: {cmd['task']}")
            self._think(cmd["task"])
        elif kind == "fast_on":
            self.fast_mode = True
            self._say("Fast mode on.")
        elif kind == "fast_off":
            self.fast_mode = False
            self._say("Normal speed.")
        elif kind == "input_mode":
            self.ui.set_input_mode(cmd["mode"])
        elif kind == "email_draft":
            self._ack()
            self._offer_plan({"name": "email_draft", **cmd["draft"]}, "Draft ready - not sent.")
        elif kind == "agent":
            self._ack()
            self._start_agent(cmd["task"])
        else:
            return False
        return True

    def _start_agent(self, task):
        steps = dive.plan_steps(task, apps=self.runtime_config.APPS,
                                folders=self.runtime_config.FOLDERS)
        if not steps:
            self._say("Do what, exactly?")
            return
        refused = [s for s in steps if s["risk"] == actions.REFUSED]
        if refused:
            self._say("Refused: " + refused[0]["reason"] + ". No delete/send/pay/password/shell by agent. Ever.")
            return
        self._agent_gen += 1
        gen, self._agent_task = self._agent_gen, task
        needs_yes = DRY_RUN or any(s["risk"] != actions.SAFE or s["action"] is None for s in steps)
        if needs_yes:
            self.ui.ask_confirmation(
                dive.build_plan_text(task, steps),
                on_yes=lambda: self._run_agent(gen, task, steps),
                on_no=lambda: self._say("Cancelled. Nothing done."))
        else:
            self._run_agent(gen, task, steps)

    def _run_agent(self, gen, task, steps):
        if gen != self._agent_gen:
            return
        self._agent_active = True
        self.ui.show_reply(f"On it: {task}", seconds=10, status="acting")
        threading.Thread(target=self._agent_thread, args=(gen, task, steps), daemon=True).start()
        if TAKEOVER_STOP:
            threading.Thread(target=self._takeover_monitor, args=(gen,), daemon=True).start()

    def _agent_thread(self, gen, task, steps):
        runner = dive.AgentRunner(
            execute=self._agent_execute, confirm=self._confirm_blocking,
            say=lambda t: self.ui.show_reply(t, seconds=12, status="acting"),
            screenshot=lambda: vision.screenshot_with_fingerprint(
                vision.FAST_WIDTH if self.fast_mode else vision.MAX_WIDTH),
            brain_step=lambda t, img, hist: self.brain.agent_step(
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
            self.ui.show_marker(action.get("x", 0), action.get("y", 0), action.get("label", ""))
        result = actions.run_action(action, self.runtime_config, confirmed=True,
                                    callbacks=self.callbacks, dry_run=False)
        return result.ok, result.message

    def _confirm_blocking(self, text):
        box, done = {}, threading.Event()
        def yes():
            box["ok"] = True; done.set()
        def no():
            box["ok"] = False; done.set()
        self.ui.ask_confirmation(text, yes, no)
        done.wait(timeout=180)
        return bool(box.get("ok"))

    def _takeover_monitor(self, gen):
        try:
            import pyautogui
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
        self.ui.set_status("idle")
        if was_active:
            self._say(f"Stopped - {reason}. Your PC, your call.")

    def _start_updater(self):
        if not AUTO_UPDATE:
            return
        def landed(result):
            msg = f"Updated to v{result['version']}. Restart Bro to use it."
            self.ui.root.after(0, lambda: self.ui.show_reply(msg, seconds=25))
            if AUTO_RESTART:
                import sys
                self.ui.root.after(2500, lambda: os.execv(sys.executable, [sys.executable] + sys.argv))
        updater.check_in_background(on_updated=landed, enabled=True)

    def run(self):
        wait = 5 if startup.already_greeted() else 0
        if not startup.acquire_single_instance(wait_seconds=wait):
            return
        threading.Thread(target=self._ensure_icons_autostart, daemon=True).start()
        self.ui.root.after(600, self._intro_or_greet)
        if WAKE_ENABLED:
            self.wake_listener.start()
        if TRAY_ENABLED:
            self.tray.start()
        self._start_updater()
        self.ui.run()


if __name__ == "__main__":
    BroApp().run()
