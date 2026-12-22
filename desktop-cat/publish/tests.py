# tests.py - Bro core tests, headless (no GUI/mic/internet)
# Run:  python tests.py
import json
import os
import tempfile
import unittest
from datetime import datetime

import actions
import brain
import dive
import main as bro_main
import memory as memory_module
import router
import startup
import tray as tray_module
import ui
import updater
import vision
import voice
import wake


class FakeConfig:
    APPS = {"chrome": "chrome.exe", "spotify": "spotify.exe"}
    FOLDERS = {"downloads": "."}


NOW = datetime(2026, 12, 22, 10, 0)  # a Tuesday


class TestSafety(unittest.TestCase):
    def test_safe_and_dangerous(self):
        self.assertEqual(actions.classify_action(
            {"name": "open_app", "app": "chrome"}), actions.SAFE)
        for name in ("close_app", "email_draft", "calendar_event",
                     "dictate", "edit_text", "type_text",
                     "click_at", "clipboard_get", "update_apply"):
            self.assertEqual(actions.classify_action({"name": name}),
                             actions.DANGEROUS, name)

    def test_refused(self):
        for name in ("delete_file", "send_email", "pay", "run_shell",
                     "enter_password", "post_message", "unknown"):
            self.assertEqual(actions.classify_action({"name": name}),
                             actions.REFUSED, name)
        self.assertEqual(actions.classify_action("junk"),
                         actions.REFUSED)

    def test_dry_run_and_always_ask(self):
        self.assertTrue(actions.needs_confirmation(
            {"name": "open_app", "app": "chrome"}, dry_run=True))
        self.assertFalse(actions.needs_confirmation(
            {"name": "open_app", "app": "chrome"}, dry_run=False))
        for name in ("close_app", "email_draft", "calendar_event"):
            self.assertTrue(actions.needs_confirmation(
                {"name": name}, dry_run=False), name)

    def test_unconfirmed_dangerous_and_refused_never_run(self):
        result = actions.run_action(
            {"name": "close_app", "app": "chrome"}, FakeConfig,
            confirmed=False, dry_run=False)
        self.assertTrue(result.needs_confirmation)
        result = actions.run_action(
            {"name": "send_email"}, FakeConfig, confirmed=True)
        self.assertEqual(result.risk, actions.REFUSED)

    def test_plan_shows_draft_and_not_sent(self):
        plan = actions.build_plan(
            {"name": "email_draft", "to": "Sam",
             "subject": "Hi", "body": "Hello there"})
        self.assertIn("NOT sent", plan)
        self.assertIn("Sam", plan)

    def test_gmail_and_calendar_urls(self):
        url = actions.gmail_draft_url(
            {"to": "sam@example.com", "subject": "Hi there",
             "body": "Hello"})
        self.assertIn("mail.google.com", url)
        self.assertIn("su=Hi+there", url)
        add = actions.calendar_url(
            {"mode": "add", "title": "Dentist",
             "start": "2026-12-23T15:00", "duration_minutes": 60})
        self.assertIn("action=TEMPLATE", add)
        self.assertIn("20261223T150000%2F20261223T160000", add)
        move = actions.calendar_url(
            {"mode": "move", "title": "Movie",
             "start": "2026-12-25T11:00"})
        self.assertIn("/r/search?q=Movie", move)

    def test_detect_apps_and_close_unknown(self):
        found = actions.detect_installed_apps(
            {"chrome": "chrome.exe"},
            exists=lambda p: "Spotify" in p,
            which=lambda p: p == "notepad.exe")
        self.assertIn("spotify", found)
        self.assertIn("notepad", found)
        self.assertEqual(found["chrome"], "chrome.exe")
        result = actions.run_action(
            {"name": "close_app", "app": "nope"}, FakeConfig,
            confirmed=True, dry_run=False)
        self.assertFalse(result.ok)


class TestRouterNatural(unittest.TestCase):
    apps = ["chrome", "spotify", "vscode"]

    def parse(self, text):
        return router.parse_local(text, apps=self.apps,
                                  folders=["downloads"], now=NOW)

    def test_open_close_apps(self):
        self.assertEqual(self.parse("Bro, open Chrome")["action"],
                         {"name": "open_app", "app": "chrome"})
        self.assertEqual(
            self.parse("can you launch VS Code please")["action"],
            {"name": "open_app", "app": "vscode"})
        self.assertEqual(self.parse("close Spotify")["action"],
                         {"name": "close_app", "app": "spotify"})
        self.assertIn("don't know",
                      self.parse("open blorp")["reply"])

    def test_youtube_shapes(self):
        for text, query in (
                ("open up a YouTube mukbang", "mukbang"),
                ("play lofi beats on youtube", "lofi beats"),
                ("search youtube for cats", "cats"),
                ("watch funny dogs on youtube", "funny dogs")):
            action = self.parse(text)["action"]
            self.assertEqual(action["name"], "play_youtube_search")
            self.assertEqual(action["query"], query, text)

    def test_email_natural_draft_only(self):
        action = self.parse(
            "can you let my boss know I'm sick tomorrow")["action"]
        self.assertEqual(action["name"], "email_draft")
        self.assertEqual(action["to"], "my boss")
        self.assertEqual(action["subject"], "Sick day")
        action = self.parse(
            "draft an email to Sam about lunch saying see you at 1"
        )["action"]
        self.assertEqual((action["to"], action["subject"]),
                         ("Sam", "lunch"))
        # Even "send email..." becomes a draft, never a send.
        self.assertEqual(self.parse(
            "send email to Sam saying hi")["action"]["name"],
            "email_draft")

    def test_calendar_add_and_move(self):
        action = self.parse("add dentist tomorrow at 3pm")["action"]
        self.assertEqual(action["mode"], "add")
        self.assertEqual(action["title"], "Dentist")
        self.assertEqual(action["start"], "2026-12-23T15:00")
        action = self.parse("move my movie to Friday 11am")["action"]
        self.assertEqual(action["mode"], "move")
        self.assertEqual(action["title"], "Movie")
        self.assertEqual(action["start"], "2026-12-25T11:00")
        action = self.parse(
            "schedule team meeting Friday at 14:30 for 2 hours"
        )["action"]
        self.assertEqual(action["duration_minutes"], 120)

    def test_dictation_and_edit(self):
        action = self.parse("dictate: hello   world")["action"]
        self.assertEqual(action, {"name": "dictate",
                                  "text": "Hello world."})
        action = self.parse("make this shorter: a very long text"
                            )["action"]
        self.assertEqual(action["name"], "edit_text")
        action = self.parse("edit my clipboard")["action"]
        self.assertEqual(action["source"], "clipboard")

    def test_profile_and_intro(self):
        self.assertEqual(self.parse("my name is Sam")["profile"],
                         {"name": "Sam"})
        self.assertEqual(router.parse_name_answer("Sam"), "Sam")
        self.assertEqual(
            router.parse_favourite_apps(
                "Chrome, Spotify and VS Code", apps=self.apps),
            ["chrome", "spotify", "vscode"])
        intro = router.intro_text("", ["chrome"])
        self.assertIn("Hi, I'm Bro.", intro)
        self.assertIn("never send", intro)
        self.assertEqual(router.on_it_text("Sam"), "On it, Sam.")
        self.assertEqual(router.on_it_text(""), "On it.")

    def test_core_local_and_brain_fallback(self):
        self.assertEqual(self.parse("what time is it")["action"],
                         {"name": "system_info"})
        self.assertEqual(self.parse("note: buy cables")["action"]
                         ["name"], "take_note")
        self.assertEqual(self.parse("check for updates")["action"],
                         {"name": "update_check"})
        self.assertIsNone(self.parse("tell me a joke"))
        self.assertIsNone(self.parse(""))


class TestMemoryProfile(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.mem = memory_module.Memory(
            md_path=os.path.join(self.dir, "memory.md"),
            json_path=os.path.join(self.dir, "memory.json"))

    def test_profile_preserves_existing_data(self):
        self.mem.add_fact("Likes tea")
        self.mem.set_profile(name="Sam",
                             favourite_apps=["chrome"],
                             intro_done=True)
        fresh = memory_module.Memory(md_path=self.mem.md_path,
                                     json_path=self.mem.json_path)
        self.assertEqual(fresh.user_name, "Sam")
        self.assertEqual(fresh.favourite_apps, ["chrome"])
        self.assertTrue(fresh.intro_done)
        self.assertIn("Likes tea", fresh.facts)
        self.assertIn("Sam", fresh.context_text())

    def test_legacy_json_loads(self):
        with open(self.mem.json_path, "w", encoding="utf-8") as f:
            json.dump({"commands": {}, "facts": ["Old fact"],
                       "last_briefing": "2026-01-01"}, f)
        fresh = memory_module.Memory(md_path=self.mem.md_path,
                                     json_path=self.mem.json_path)
        self.assertIn("Old fact", fresh.facts)
        fresh.set_profile(name="Sam")
        with open(self.mem.json_path, encoding="utf-8") as f:
            data = json.load(f)
        self.assertEqual(data["last_briefing"], "2026-01-01")
        self.assertEqual(data["profile"]["name"], "Sam")

    def test_reminders_and_history(self):
        self.mem.add_reminder(600, "stretch")
        self.assertTrue(self.mem.upcoming_reminders())
        for i in range(30):
            self.mem.add_history("User", f"msg {i}")
        self.assertLessEqual(len(self.mem.history), 20)


class TestBrainParsing(unittest.TestCase):
    def test_json_and_fallback(self):
        out = brain.parse_brain_output(
            '```json\n{"reply": "Hi", "action": null}\n```')
        self.assertEqual(out["reply"], "Hi")
        out = brain.parse_brain_output("plain text")
        self.assertEqual(out["reply"], "plain text")

    def test_vision_click_clamped(self):
        out = brain.parse_vision_output(
            '{"reply": "there", "click": {"x": 2000, "y": -5,'
            ' "label": "Save"}}')
        self.assertEqual(out["click"]["x"], 1000)
        self.assertEqual(out["click"]["y"], 0)

    def test_agent_secret_refused(self):
        out = brain.parse_agent_output(
            '{"type": "type", "text": "my password is x"}')
        self.assertEqual(out["type"], "ask")

    def test_no_key_local_message(self):
        bro_brain = brain.GeminiBrain("", "model", "")
        out = bro_brain.think("hello", "", {}, {})
        self.assertIn("Local commands", out["reply"])
        self.assertNotIn("Isaac", out["reply"])


class TestWakeBro(unittest.TestCase):
    def test_bro_variants(self):
        self.assertEqual(wake.match_wake("Bro, open chrome"),
                         (True, "open chrome"))
        self.assertEqual(wake.match_wake("hey bro"), (True, None))
        self.assertEqual(wake.match_wake("bro"), (True, None))

    def test_nova_hidden_alias_and_legacy_config(self):
        self.assertEqual(wake.match_wake("Nova, open chrome"),
                         (True, "open chrome"))
        self.assertEqual(
            wake.match_wake("Bro, open chrome", wake_word="nova"),
            (True, "open chrome"))

    def test_no_false_wake(self):
        self.assertEqual(wake.match_wake("my bro is here"),
                         (False, None))
        self.assertEqual(wake.match_wake("sorry I am late"),
                         (False, None))
        self.assertEqual(wake.match_wake("siri open chrome"),
                         (False, None))

    def test_listener_routes(self):
        heard = []
        listener = wake.WakeListener(
            on_command=heard.append, enabled=True,
            listen_fn=lambda t, p: "open chrome")
        self.assertEqual(listener.handle_phrase("Bro"),
                         "open chrome")
        self.assertEqual(heard, ["open chrome"])


class TestUIStatus(unittest.TestCase):
    def test_statuses(self):
        for state in ("idle", "listening", "thinking",
                      "speaking", "acting"):
            label, colour = ui.status_style(state)
            self.assertTrue(label and colour.startswith("#"))
        self.assertEqual(ui.status_style("junk"),
                         ui.status_style("idle"))

    def test_main_is_bro(self):
        self.assertEqual(bro_main.WAKE_WORD, "bro")
        self.assertTrue(hasattr(bro_main, "BroApp"))


class TestStartupBro(unittest.TestCase):
    def fake_env(self, tmp):
        env = {"APPDATA": os.path.join(tmp, "AppData"),
               "USERPROFILE": tmp}
        for folder in (startup.desktop_folder(env, "win32"),
                       startup.start_menu_folder(env, "win32"),
                       startup.startup_folder(env, "win32")):
            os.makedirs(folder, exist_ok=True)
        return env

    def test_bro_shortcut_paths_and_icon(self):
        tmp = tempfile.mkdtemp()
        env = self.fake_env(tmp)
        paths = startup.shortcut_paths(env, "win32")
        for path in paths.values():
            self.assertTrue(path.endswith("Bro.lnk"), path)
        icon = startup.ensure_icon(tmp)
        self.assertTrue(icon.endswith(os.path.join("assets",
                                                   "bro.ico")))
        self.assertTrue(os.path.exists(
            os.path.join(tmp, "assets", "bro.png")))

    def test_install_migrates_legacy_nova_shortcuts(self):
        tmp = tempfile.mkdtemp()
        env = self.fake_env(tmp)
        for path in startup.legacy_shortcut_paths(
                env, "win32").values():
            with open(path, "w") as f:
                f.write("old")
        ok, msg = startup.install_all(
            base_dir=tmp, env=env, platform="win32",
            runner=lambda script: type("R", (), {
                "returncode": 0, "stderr": ""})())
        self.assertTrue(ok, msg)
        for path in startup.legacy_shortcut_paths(
                env, "win32").values():
            self.assertFalse(os.path.exists(path), path)

    def test_graceful_off_windows(self):
        ok, _msg = startup.install_startup(platform="linux")
        self.assertFalse(ok)
        self.assertTrue(startup.acquire_single_instance(
            platform="linux"))


class TestUpdater(unittest.TestCase):
    def test_parse_and_check_only(self):
        self.assertEqual(updater.parse_version("3.4.0"), (3, 4, 0))
        result = updater.check_for_update(
            fetch=lambda url: json.dumps(
                {"version": "9.0.0", "files": []}).encode(),
            local_version="3.4.0")
        self.assertEqual(result["status"], "update_available")

    def test_allowlist_core_only(self):
        for name in ("main.py", "ui.py", "install_bro.py",
                     "Install Bro.bat", "assets/bro.png.b64",
                     "assets/bro.ico.b64"):
            self.assertTrue(updater._is_safe_name(name), name)
        for name in ("cat_ui.py", "skills.py", "gamemode.py",
                     "config.py", "memory.json",
                     "assets/pose-idle.png.b64", "../evil.py"):
            self.assertFalse(updater._is_safe_name(name), name)

    def test_update_replaces_code_only(self):
        tmp = tempfile.mkdtemp()
        with open(os.path.join(tmp, "config.py"), "w") as f:
            f.write("KEY = 'mine'\n")
        manifest = {"version": "9.0.0",
                    "files": ["router.py", "config.py"]}
        def fetch(url):
            if url.endswith("version.json"):
                return json.dumps(manifest).encode()
            return b"# new router\n"
        result = updater.check_and_update(
            base_dir=tmp, fetch=fetch, local_version="3.4.0")
        self.assertEqual(result["status"], "updated")
        with open(os.path.join(tmp, "config.py")) as f:
            self.assertIn("mine", f.read())


class TestDive(unittest.TestCase):
    def test_parse_agent_stop_correction(self):
        self.assertEqual(
            dive.parse_command("open chrome then search cats",
                               apps=["chrome"])["kind"], "agent")
        self.assertEqual(dive.parse_command("stop")["kind"],
                         "stop")
        self.assertEqual(
            dive.parse_command("no, open downloads instead")
            ["kind"], "correction")
        self.assertIsNone(dive.parse_command("Bro, open chrome",
                                             apps=["chrome"]))
        self.assertIsNone(dive.parse_command("watch my screen"))
        self.assertIsNone(dive.parse_command("run routine morning"))

    def test_email_and_partial_safe(self):
        cmd = dive.parse_command("draft email to Sam saying hi")
        self.assertEqual(cmd["kind"], "email_draft")
        self.assertIn("Best regards",
                      dive.local_email_draft(cmd["draft"]))
        found = dive.partial_safe_step("Bro open chrome and",
                                       apps=["chrome"])
        self.assertEqual(found[1]["name"], "open_app")
        self.assertIsNone(dive.partial_safe_step(
            "Bro click send", apps=["chrome"]))

    def test_safety_extra_confirm_and_refused(self):
        risk, extra, _ = dive.classify_step(
            {"name": "click_at", "x": 1, "y": 2, "label": "Send"})
        self.assertTrue(extra)
        risk, _extra, _ = dive.classify_step(
            {"name": "click_at", "x": 1, "y": 2,
             "label": "Pay now"})
        self.assertEqual(risk, actions.REFUSED)
        self.assertTrue(dive.looks_secret("api_key abc"))
        self.assertFalse(dive.looks_secret("hello Sam"))

    def test_runner_deterministic_and_send_gate(self):
        done = []
        runner = dive.AgentRunner(
            execute=lambda a: (done.append(a["name"]) or True,
                               "ok"),
            confirm=lambda text: False,
            say=lambda text: None, step_delay=0)
        steps = dive.plan_steps("open chrome then search cats",
                                apps=["chrome"])
        ok, _msg = runner.run_steps("task", steps)
        self.assertTrue(ok)
        self.assertEqual(done, ["open_app", "web_search"])
        # Send click with No: skipped, nothing executed.
        done.clear()
        ok, msg = runner.run_steps("task", [{
            "text": "click send",
            "action": {"name": "click_at", "x": 1, "y": 2,
                       "label": "Send"},
            "risk": actions.DANGEROUS, "extra_confirm": True,
            "reason": ""}])
        self.assertFalse(ok)
        self.assertEqual(done, [])

    def test_takeover_and_diff(self):
        self.assertEqual(dive.diff_ratio(b"\x00" * 10,
                                         b"\x00" * 10), 0.0)
        detector = dive.TakeoverDetector(
            threshold_px=50, grace_seconds=0,
            now=lambda: 100.0)
        detector.start((0, 0))
        self.assertFalse(detector.feed((10, 0)))
        self.assertTrue(detector.feed((100, 0)))


class TestVoiceVisionTray(unittest.TestCase):
    def test_mic_helpers(self):
        self.assertEqual(voice._block_rms(b""), 0)
        self.assertGreater(voice._block_rms(b"\xff\x7f" * 100), 0)

    def test_vision_math(self):
        self.assertEqual(vision.to_pixels(500, 500, (1920, 1080)),
                         (960, 540))

    def test_tray_degrades(self):
        tray = tray_module.TrayIcon(enabled=False)
        ok, _msg = tray.start()
        self.assertFalse(ok)


class TestGenericShipped(unittest.TestCase):
    def test_config_example_generic(self):
        here = os.path.dirname(os.path.abspath(__file__))
        with open(os.path.join(here, "config.example.py"),
                  encoding="utf-8") as f:
            text = f.read()
        self.assertIn('USER_NAME = ""', text)
        self.assertIn('WAKE_WORD = "bro"', text)
        self.assertIn("AUTO_UPDATE = False", text)
        for bad in ("Isaac", "Tangier", "anime", "ARC Raiders"):
            self.assertNotIn(bad, text)

    def test_readme_and_version(self):
        here = os.path.dirname(os.path.abspath(__file__))
        with open(os.path.join(here, "README.md"),
                  encoding="utf-8") as f:
            self.assertTrue(f.read().startswith("# Bro v3.4.0"))
        with open(os.path.join(here, "version.json"),
                  encoding="utf-8") as f:
            manifest = json.load(f)
        self.assertEqual(manifest["version"], "3.4.0")
        self.assertIn("ui.py", manifest["files"])
        self.assertIn("install_bro.py", manifest["files"])
        for bad in ("cat_ui.py", "skills.py", "gamemode.py",
                    "streamvision.py", "briefing.py"):
            self.assertNotIn(bad, manifest["files"])


if __name__ == "__main__":
    unittest.main(verbosity=2)
