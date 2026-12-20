# ============================================================
#  tests.py - check the cat without GUI / Gemini / internet
#  Run:  python tests.py        (all should pass)
# ============================================================

import json
import os
import tempfile
import unittest

import actions
import brain
import cat_ui
import briefing
import dive
import filebrain
import gamecoach
import phonelink
import tray as tray_module
import gamemode
import memory as memory_module
import router
import streamvision
import startup
import skills as skills_module
import updater
import watch
import vision
import voice
import wake


class FakeConfig:
    APPS = {"chrome": "chrome.exe"}
    FOLDERS = {"downloads": "."}


class TestClassification(unittest.TestCase):
    def test_safe(self):
        self.assertEqual(actions.classify_action(
            {"name": "open_app", "app": "chrome"}), actions.SAFE)
        self.assertEqual(actions.classify_action(
            {"name": "describe_screen"}), actions.SAFE)

    def test_dangerous(self):
        for name in ("type_text", "press_keys", "click_at",
                     "clipboard_get"):
            self.assertEqual(actions.classify_action({"name": name}),
                             actions.DANGEROUS, name)

    def test_refused(self):
        for name in ("delete_file", "send_email", "pay", "run_shell",
                     "enter_password", "whatever_unknown"):
            self.assertEqual(actions.classify_action({"name": name}),
                             actions.REFUSED, name)
        self.assertEqual(actions.classify_action("junk"),
                         actions.REFUSED)
        self.assertEqual(actions.classify_action(None), actions.REFUSED)

    def test_password_escalation(self):
        self.assertEqual(actions.classify_action(
            {"name": "clipboard_set", "text": "my password is x"}),
            actions.DANGEROUS)


class TestDryRun(unittest.TestCase):
    def test_dry_run_asks_for_everything(self):
        self.assertTrue(actions.needs_confirmation(
            {"name": "open_app", "app": "chrome"}, dry_run=True))

    def test_no_dry_run_safe_runs_dangerous_asks(self):
        self.assertFalse(actions.needs_confirmation(
            {"name": "open_app", "app": "chrome"}, dry_run=False))
        self.assertTrue(actions.needs_confirmation(
            {"name": "type_text", "text": "hi"}, dry_run=False))
        self.assertTrue(actions.needs_confirmation(
            {"name": "click_at", "x": 1, "y": 2}, dry_run=False))

    def test_unconfirmed_dangerous_does_not_run(self):
        result = actions.run_action(
            {"name": "type_text", "text": "hello"}, FakeConfig,
            confirmed=False, dry_run=False)
        self.assertFalse(result.ok)
        self.assertTrue(result.needs_confirmation)

    def test_refused_never_runs_even_confirmed(self):
        result = actions.run_action(
            {"name": "delete_file", "path": "x"}, FakeConfig,
            confirmed=True, dry_run=False)
        self.assertFalse(result.ok)
        self.assertEqual(result.risk, actions.REFUSED)

    def test_plan_text(self):
        plan = actions.build_plan({"name": "open_app", "app": "chrome"})
        self.assertIn("Plan", plan)
        self.assertIn("chrome", plan)
        self.assertIn("Do it?", plan)

    def test_safe_action_runs_when_confirmed(self):
        result = actions.run_action({"name": "system_info"}, FakeConfig,
                                    confirmed=True)
        self.assertTrue(result.ok)
        self.assertIn("It is", result.message)


class TestMemory(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.mem = memory_module.Memory(
            md_path=os.path.join(self.dir, "memory.md"),
            json_path=os.path.join(self.dir, "memory.json"))

    def test_fact_preference_note_roundtrip(self):
        self.assertTrue(self.mem.add_fact("Isaac likes tea"))
        self.assertFalse(self.mem.add_fact("Isaac likes tea"))  # dupe
        self.assertTrue(self.mem.add_preference("short answers"))
        self.assertTrue(self.mem.add_note("buy cables"))
        fresh = memory_module.Memory(md_path=self.mem.md_path,
                                     json_path=self.mem.json_path)
        self.assertIn("Isaac likes tea", fresh.facts)
        self.assertIn("short answers", fresh.preferences)
        self.assertIn("buy cables", fresh.notes)

    def test_context_reads_md_edits(self):
        self.mem.add_fact("fact one")
        with open(self.mem.md_path, "a", encoding="utf-8") as f:
            f.write("- hand-edited by Isaac\n")
        self.assertIn("hand-edited by Isaac", self.mem.context_text())
        self.assertIn("fact one", self.mem.context_text())

    def test_learned_command(self):
        self.mem.learn_command("open my work",
                               {"name": "open_folder", "folder": "x"})
        self.assertEqual(self.mem.find_command("please open my work now"),
                         {"name": "open_folder", "folder": "x"})
        self.assertIsNone(self.mem.find_command("unrelated"))

    def test_reminders(self):
        self.mem.add_reminder(600, "drink water")
        self.assertEqual(len(self.mem.upcoming_reminders()), 1)
        self.assertEqual(self.mem.due_reminders(), [])
        self.mem.add_reminder(-5, "already due")
        self.assertEqual(self.mem.due_reminders(), ["already due"])

    def test_history_capped(self):
        for i in range(30):
            self.mem.add_history("Isaac", f"msg {i}")
        self.assertEqual(len(self.mem.history), memory_module.MAX_HISTORY)


class TestRouter(unittest.TestCase):
    def test_local_commands(self):
        self.assertEqual(router.parse_local("what time is it")
                         ["action"]["name"], "system_info")
        self.assertEqual(router.parse_local(
            "remind me in 10 minutes to drink water")
            ["action"]["minutes"], 10)
        self.assertEqual(router.parse_local(
            "remind me in 2 hours to study")["action"]["minutes"], 120)
        self.assertEqual(router.parse_local("note: buy cables")
                         ["action"]["name"], "take_note")
        self.assertEqual(router.parse_local("what is on my screen?")
                         ["action"]["name"], "describe_screen")
        self.assertEqual(router.parse_local("click the save button")
                         ["action"]["name"], "describe_screen")
        self.assertEqual(router.parse_local("open chrome", apps=["chrome"])
                         ["action"]["name"], "open_app")
        self.assertEqual(router.parse_local("remember that I like tea")
                         ["remember"], "I like tea")

    def test_unclear_goes_to_brain(self):
        self.assertIsNone(router.parse_local("tell me a joke"))
        self.assertIsNone(router.parse_local(""))


class TestBrainParsing(unittest.TestCase):
    def test_json_with_fences(self):
        out = brain.parse_brain_output(
            '```json\n{"reply": "hi", "action": null, '
            '"remember": "x", "preference": null, '
            '"learn_command": null, "suggestion": "do y"}\n```')
        self.assertEqual(out["reply"], "hi")
        self.assertEqual(out["remember"], "x")
        self.assertEqual(out["suggestion"], "do y")

    def test_broken_json_is_just_a_reply(self):
        out = brain.parse_brain_output("just talking")
        self.assertEqual(out["reply"], "just talking")
        self.assertIsNone(out["action"])

    def test_vision_click_clamped(self):
        out = brain.parse_vision_output(
            '{"reply": "found it", "click": '
            '{"x": 1500, "y": -5, "label": "Save"}}')
        self.assertEqual(out["click"], {"x": 1000, "y": 0,
                                        "label": "Save"})

    def test_vision_no_click(self):
        out = brain.parse_vision_output('{"reply": "a browser"}')
        self.assertIsNone(out["click"])


class TestVisionMath(unittest.TestCase):
    def test_to_pixels(self):
        self.assertEqual(vision.to_pixels(500, 500, (1920, 1080)),
                         (960, 540))
        self.assertEqual(vision.to_pixels(0, 0, (1920, 1080)), (0, 0))
        x, y = vision.to_pixels(1000, 1000, (1920, 1080))
        self.assertLess(x, 1920)
        self.assertLess(y, 1080)


class TestUpdater(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()
        for name, text in [("main.py", "# old main\n"),
                           ("version.py", 'VERSION = "2.0.0"\n'),
                           ("config.py", "GEMINI_API_KEY = 'secret'\n"),
                           ("memory.md", "my facts\n")]:
            with open(os.path.join(self.dir, name), "w") as f:
                f.write(text)

    def _fetch_factory(self, manifest, files):
        def fetch(url):
            if url.endswith("version.json"):
                return json.dumps(manifest).encode()
            name = url.rsplit("/", 1)[-1]
            if name in files:
                return files[name]
            raise OSError("404")
        return fetch

    def test_parse_version(self):
        self.assertGreater(updater.parse_version("2.1.0"),
                           updater.parse_version("2.0.9"))
        self.assertEqual(updater.parse_version("junk"), (0,))

    def test_up_to_date(self):
        fetch = self._fetch_factory(
            {"version": "2.0.0", "files": ["main.py"]}, {})
        out = updater.check_and_update(
            base_dir=self.dir, fetch=fetch, local_version="2.0.0")
        self.assertEqual(out["status"], "up_to_date")

    def test_update_replaces_code_only_and_backs_up(self):
        manifest = {"version": "2.1.0", "files": [
            "main.py", "version.py", "config.py", "memory.md",
            "../evil.py"]}
        files = {"main.py": b"# new main\n",
                 "version.py": b'VERSION = "2.1.0"\n',
                 "config.py": b"HACKED\n", "memory.md": b"HACKED\n"}
        out = updater.check_and_update(
            base_dir=self.dir,
            fetch=self._fetch_factory(manifest, files),
            local_version="2.0.0")
        self.assertEqual(out["status"], "updated")
        self.assertEqual(sorted(out["files_changed"]),
                         ["main.py", "version.py"])
        read = lambda n: open(os.path.join(self.dir, n)).read()
        self.assertEqual(read("main.py"), "# new main\n")
        self.assertEqual(read("main.py.bak"), "# old main\n")
        self.assertIn("secret", read("config.py"))     # untouched
        self.assertEqual(read("memory.md"), "my facts\n")

    def test_broken_code_aborts_everything(self):
        manifest = {"version": "9.9.9", "files": ["main.py"]}
        files = {"main.py": b"def broken(:\n"}
        out = updater.check_and_update(
            base_dir=self.dir,
            fetch=self._fetch_factory(manifest, files),
            local_version="2.0.0")
        self.assertNotEqual(out["status"], "updated")
        self.assertEqual(
            open(os.path.join(self.dir, "main.py")).read(),
            "# old main\n")

    def test_offline_is_silent(self):
        def fetch(url):
            raise OSError("no internet")
        out = updater.check_and_update(
            base_dir=self.dir, fetch=fetch, local_version="2.0.0")
        self.assertEqual(out["status"], "offline")
        self.assertEqual(out["files_changed"], [])


class TestSkills(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.sdir = os.path.join(self.dir, "skills")
        os.makedirs(self.sdir)
        with open(os.path.join(self.sdir, "money-guard.md"),
                  "w", encoding="utf-8") as f:
            f.write("# money-guard - protect his money\n"
                    "keywords: money, pay, scam\n\nCheck totals.\n")
        with open(os.path.join(self.sdir, "gaming-coach.md"),
                  "w", encoding="utf-8") as f:
            f.write("# gaming-coach - FPS friendly\n"
                    "keywords: fps, game\n\nStay quiet.\n")
        with open(os.path.join(self.sdir, "Bad Name.md"), "w") as f:
            f.write("# junk\n")

    def test_list_and_get(self):
        names = [s["name"] for s in
                 skills_module.list_skills(self.sdir)]
        self.assertEqual(names, ["gaming-coach", "money-guard"])
        skill = skills_module.get_skill("money guard", self.sdir)
        self.assertIn("protect his money", skill["title"])
        self.assertIn("pay", skill["keywords"])
        self.assertIsNone(skills_module.get_skill("nope", self.sdir))

    def test_relevant_text_all_when_small(self):
        text = skills_module.relevant_skills_text(
            "hello", skills_dir=self.sdir)
        self.assertIn("Check totals.", text)
        self.assertIn("Stay quiet.", text)

    def test_relevant_text_keyword_match_when_many(self):
        big = "# big - filler\nkeywords: zzz\n\n" + "x" * 13000
        with open(os.path.join(self.sdir, "big.md"),
                  "w", encoding="utf-8") as f:
            f.write(big)
        text = skills_module.relevant_skills_text(
            "should I pay for this?", skills_dir=self.sdir)
        self.assertIn("Check totals.", text)
        self.assertNotIn("Stay quiet.", text)
        self.assertIn("gaming-coach", text)  # index line

    def test_listing_and_router(self):
        self.assertIn("money-guard",
                      skills_module.skills_listing(self.sdir))
        self.assertIn("My skills", router.parse_local("skills")
                      ["reply"])
        self.assertIn("money-guard",
                      router.parse_local("skill: money-guard")
                      ["reply"])

    def test_starter_skills_ship(self):
        names = [s["name"] for s in skills_module.list_skills()]
        for expected in ("money-guard", "gaming-coach",
                         "study-coach", "video-helper", "pc-helper",
                         "driver-watch", "anime-watch"):
            self.assertIn(expected, names)
        for skill in skills_module.list_skills():
            self.assertTrue(skill["keywords"], skill["name"])


class TestUpdaterSkills(unittest.TestCase):
    def test_skill_paths_safe_and_traversal_refused(self):
        self.assertTrue(updater._is_safe_name("skills/money-guard.md"))
        for bad in ("skills/../config.py", "skills/evil.py",
                    "skills/sub/x.md", "../skills/x.md",
                    "skills/UPPER.md", "skills/.md", "config.py"):
            self.assertFalse(updater._is_safe_name(bad), bad)

    def test_update_delivers_new_skill(self):
        base = tempfile.mkdtemp()
        manifest = {"version": "2.2.0",
                    "files": ["skills/money-guard.md",
                              "skills/../config.py"]}
        def fetch(url):
            if url.endswith("version.json"):
                return json.dumps(manifest).encode()
            if url.endswith("skills/money-guard.md"):
                return b"# money-guard\nkeywords: money\n\nRules.\n"
            raise OSError("404 " + url)
        out = updater.check_and_update(
            base_dir=base, fetch=fetch, local_version="2.1.0")
        self.assertEqual(out["status"], "updated")
        self.assertEqual(out["files_changed"],
                         ["skills/money-guard.md"])
        path = os.path.join(base, "skills", "money-guard.md")
        self.assertIn("Rules.", open(path).read())
        self.assertFalse(os.path.exists(
            os.path.join(base, "config.py")))


class TestWatchReminders(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.mkdtemp()
        self.mem = memory_module.Memory(
            md_path=os.path.join(self.tmp, "memory.md"),
            json_path=os.path.join(self.tmp, "memory.json"))

    def test_next_occurrence(self):
        from datetime import datetime
        # Wed 2026-12-16 09:00 -> Black Clover Sat 16:30 same week
        now = datetime(2026, 12, 16, 9, 0)
        due = datetime.fromtimestamp(
            watch.next_occurrence(5, 16, 30, now=now))
        self.assertEqual((due.weekday(), due.hour, due.minute),
                         (5, 16, 30))
        self.assertEqual(due.day, 19)
        # Same day but time passed -> next week
        late = datetime(2026, 12, 19, 17, 0)
        due2 = datetime.fromtimestamp(
            watch.next_occurrence(5, 16, 30, now=late))
        self.assertEqual(due2.day, 26)

    def test_seed_once_no_duplicates(self):
        added = watch.ensure_default_reminders(self.mem)
        self.assertEqual(len(added), 4)
        self.assertEqual(watch.ensure_default_reminders(self.mem), [])
        tags = [r.get("tag") for r in self.mem.reminders]
        self.assertEqual(len(tags), len(set(tags)))
        for r in self.mem.reminders:
            self.assertEqual(r["repeat_days"], 7)

    def test_repeat_rolls_forward_not_popped(self):
        import time as _t
        self.mem.add_reminder_at(_t.time() - 10, "driver check",
                                 tag="watch:drivers", repeat_days=7)
        self.assertEqual(self.mem.due_reminders(), ["driver check"])
        self.assertEqual(len(self.mem.reminders), 1)
        self.assertGreater(self.mem.reminders[0]["due"], _t.time())
        # reschedule_repeat also advances a due tag
        self.mem.reminders[0]["due"] = _t.time() - 5
        due = self.mem.reschedule_repeat("watch:drivers", 7)
        self.assertGreater(due, _t.time())


class TestStartupGreeting(unittest.TestCase):
    def test_greeting_text_exact(self):
        self.assertEqual(
            startup.GREETING_TEXT,
            "Welcome back, Isaac. How is your day? "
            "Want to watch anime, or play ARC Raiders?")

    def test_greeted_flag_once_per_session(self):
        env = {}
        self.assertFalse(startup.already_greeted(env))
        startup.mark_greeted(env)
        self.assertTrue(startup.already_greeted(env))

    def test_anime_searches_by_default_no_invented_url(self):
        url = startup.anime_url("animenana", "")
        self.assertIn("google.com/search", url)
        self.assertIn("animenana", url)
        self.assertNotIn("animenana.com", url)

    def test_anime_uses_configured_url(self):
        self.assertEqual(
            startup.anime_url("animenana", "example.com/anime"),
            "https://example.com/anime")
        opened = []
        msg = startup.open_anime("animenana", "",
                                 opener=opened.append)
        self.assertIn("animenana", opened[0])
        self.assertIn("Searching", msg)

    def test_arc_raiders_steam_launch(self):
        opened = []
        msg = startup.launch_arc_raiders(
            opener=opened.append, platform="linux")
        self.assertEqual(opened, ["steam://rungameid/1808500"])
        self.assertIn("ARC Raiders", msg)
        started = []
        startup.launch_arc_raiders(platform="win32",
                                   startfile=started.append)
        self.assertEqual(started, ["steam://rungameid/1808500"])

    def test_start_with_windows_install_and_remove(self):
        tmp = tempfile.mkdtemp()
        env = {"APPDATA": tmp}
        ok, _ = startup.install_startup(
            base_dir=tmp, env=env, platform="win32",
            pythonw=r"C:\Python\pythonw.exe")
        self.assertTrue(ok)
        bat = startup.startup_bat_path(env=env, platform="win32")
        self.assertTrue(bat.endswith(
            os.path.join("Programs", "Startup", "DesktopCat.bat")))
        content = open(bat).read()
        self.assertIn("pythonw.exe", content)
        self.assertIn("main.py", content)
        ok, _ = startup.remove_startup(env=env, platform="win32")
        self.assertTrue(ok)
        self.assertFalse(os.path.exists(bat))
        # Removing again is fine, not an error.
        ok, msg = startup.remove_startup(env=env, platform="win32")
        self.assertTrue(ok)
        self.assertIn("wasn't set", msg)

    def test_start_with_windows_graceful_off_windows(self):
        ok, msg = startup.install_startup(platform="linux")
        self.assertFalse(ok)
        self.assertIn("only works on Windows", msg)
        ok, msg = startup.remove_startup(platform="darwin")
        self.assertFalse(ok)
        self.assertIsNone(startup.startup_folder(platform="linux"))

    def test_router_and_classification(self):
        self.assertEqual(router.parse_local("start with windows")
                         ["action"]["name"], "startup_install")
        self.assertEqual(
            router.parse_local("stop starting with windows")
            ["action"]["name"], "startup_remove")
        for name in ("startup_install", "startup_remove"):
            self.assertEqual(actions.classify_action({"name": name}),
                             actions.CAUTION)
            # Dry-run gate asks first.
            self.assertTrue(actions.needs_confirmation(
                {"name": name}, dry_run=True))

    def test_updater_delivers_startup_module(self):
        self.assertTrue(updater._is_safe_name("startup.py"))


class TestWakeWord(unittest.TestCase):
    def test_variants_match(self):
        for phrase in ("xs", "ex es", "x s", "excess", "hey xs",
                       "XS!"):
            heard, command = wake.match_wake(phrase)
            self.assertTrue(heard, phrase)
            self.assertIsNone(command, phrase)

    def test_command_in_same_breath(self):
        heard, command = wake.match_wake("xs open chrome")
        self.assertTrue(heard)
        self.assertEqual(command, "open chrome")
        heard, command = wake.match_wake("ex es what time is it")
        self.assertEqual(command, "what time is it")

    def test_no_false_wake(self):
        for phrase in ("boxes are heavy", "excessive heat",
                       "the access code is secret", "", None,
                       "open chrome"):
            heard, _ = wake.match_wake(phrase)
            self.assertFalse(heard, phrase)

    def test_listener_routes_command(self):
        routed, woke = [], []
        listener = wake.WakeListener(
            on_command=routed.append,
            on_wake=lambda: woke.append(1),
            listen_fn=lambda t, p: "open chrome")
        # Wake word alone -> listens again for the command.
        self.assertEqual(listener.handle_phrase("xs"),
                         "open chrome")
        self.assertEqual(routed, ["open chrome"])
        self.assertEqual(woke, [1])
        # Same-breath command routes without second listen.
        self.assertEqual(
            listener.handle_phrase("xs what time is it"),
            "what time is it")
        # No wake word -> nothing routed.
        self.assertIsNone(listener.handle_phrase("hello cat"))
        self.assertEqual(len(routed), 2)

    def test_listener_disabled_and_paused(self):
        listener = wake.WakeListener(
            on_command=lambda c: None, enabled=False,
            listen_fn=lambda t, p: "xs")
        ok, _ = listener.start()
        self.assertFalse(ok)
        self.assertFalse(listener.running)


class TestGameMode(unittest.TestCase):
    def test_process_detection(self):
        self.assertTrue(gamemode.game_running(
            process_names=["chrome.exe", "PioneerGame.exe"]))
        self.assertTrue(gamemode.game_running(
            process_names=["ARC Raiders.exe"]))
        self.assertFalse(gamemode.game_running(
            process_names=["chrome.exe", "Code.exe"]))
        self.assertFalse(gamemode.game_running(
            process_names=[], platform="linux"))

    def test_tasklist_parsing(self):
        class Out:
            stdout = ('"PioneerGame.exe","1234","Console"\n'
                      '"chrome.exe","99","Console"\n')
        self.assertTrue(gamemode.game_running(
            platform="win32", runner=lambda *a, **k: Out()))

    def test_hold_and_summary_on_exit(self):
        state = {"running": False}
        exited = []
        game = gamemode.GameMode(
            detector=lambda: state["running"],
            on_exit=exited.append)
        self.assertFalse(game.hold("early"))  # not gaming yet
        state["running"] = True
        self.assertTrue(game.poll_once())
        self.assertTrue(game.hold("Reminder: stretch"))
        self.assertTrue(game.hold("Tip: water"))
        state["running"] = False
        self.assertFalse(game.poll_once())
        self.assertEqual(exited,
                         [["Reminder: stretch", "Tip: water"]])
        self.assertEqual(game.drain(), [])  # queue cleared

    def test_manual_override_and_router(self):
        game = gamemode.GameMode(detector=lambda: False)
        game.set_manual(True)
        self.assertTrue(game.active)
        self.assertTrue(game.hold("held"))
        game.set_manual(False)
        self.assertFalse(game.active)
        self.assertEqual(router.parse_local("game mode on"),
                         {"game_mode": True})
        self.assertEqual(router.parse_local("game mode off"),
                         {"game_mode": False})
        self.assertEqual(router.parse_local("game mode auto"),
                         {"game_mode": None})

    def test_disabled_never_active(self):
        game = gamemode.GameMode(enabled=False,
                                 detector=lambda: True)
        game.poll_once()
        game.set_manual(True)
        self.assertFalse(game.active)
        self.assertFalse(game.hold("x"))


class TestBriefing(unittest.TestCase):
    def test_friday_anime_and_german(self):
        from datetime import datetime
        friday = datetime(2026, 12, 18, 9, 0)  # a Friday
        self.assertEqual(friday.weekday(), 4)
        text = briefing.build_briefing(now=friday, reminders=[])
        self.assertIn("Tokyo Revengers", text)
        self.assertIn("German phrase:", text)
        self.assertNotIn("Black Clover", text)
        self.assertNotIn("Driver check", text)

    def test_monday_driver_saturday_clover(self):
        from datetime import datetime
        monday = datetime(2026, 12, 21, 9, 0)
        self.assertEqual(monday.weekday(), 0)
        self.assertIn("Driver check",
                      briefing.build_briefing(now=monday))
        saturday = datetime(2026, 12, 19, 9, 0)
        self.assertEqual(saturday.weekday(), 5)
        self.assertIn("Black Clover",
                      briefing.build_briefing(now=saturday))

    def test_todays_reminders_only(self):
        from datetime import datetime, timedelta
        now = datetime(2026, 12, 18, 9, 0)
        reminders = [
            {"due": now.timestamp() + 3600, "text": "call bank"},
            {"due": (now + timedelta(days=1)).timestamp(),
             "text": "tomorrow thing"},
            {"due": now.timestamp() + 60, "text": "watch thing",
             "tag": "watch:drivers"},
        ]
        text = briefing.build_briefing(now=now,
                                       reminders=reminders)
        self.assertIn("call bank", text)
        self.assertNotIn("tomorrow thing", text)
        self.assertNotIn("watch thing", text)

    def test_once_per_day_via_memory(self):
        from datetime import datetime
        tmp = tempfile.mkdtemp()
        mem = memory_module.Memory(
            md_path=os.path.join(tmp, "memory.md"),
            json_path=os.path.join(tmp, "memory.json"))
        today = datetime.now().date().isoformat()
        self.assertTrue(briefing.briefing_due(mem.last_briefing))
        self.assertFalse(mem.briefing_done(today))
        mem.mark_briefing(today)
        self.assertTrue(mem.briefing_done(today))
        self.assertFalse(briefing.briefing_due(mem.last_briefing))
        # Survives reload (restart same day = no repeat).
        fresh = memory_module.Memory(md_path=mem.md_path,
                                     json_path=mem.json_path)
        self.assertTrue(fresh.briefing_done(today))
        self.assertEqual(router.parse_local("briefing"),
                         {"briefing": True})

    def test_updater_delivers_new_modules(self):
        for name in ("wake.py", "gamemode.py", "briefing.py"):
            self.assertTrue(updater._is_safe_name(name), name)



class FakeCanvas:
    """Records draw calls; no GUI needed."""
    def __init__(self):
        self.calls = []

    def __getattr__(self, name):
        def record(*args, **kwargs):
            self.calls.append((name, args, kwargs))
        return record


class TestCharacters(unittest.TestCase):
    def _ui(self, character="blackhole", sleeping_fn=None):
        ui = object.__new__(cat_ui.CatUI)  # skip tk window
        ui.character = character
        ui.sleeping_fn = sleeping_fn
        ui.bob = 10
        ui.blink = 0
        ui._sleeping = False
        ui._speaking_until = 0.0
        ui.note_activity()
        ui.canvas = FakeCanvas()
        return ui

    def test_moods(self):
        ui = self._ui()
        self.assertEqual(ui._mood(False), "normal")
        self.assertEqual(ui._mood(True), "blink")
        ui.set_speaking(5)
        self.assertEqual(ui._mood(False), "happy")
        ui.set_sleeping(True)
        self.assertEqual(ui._mood(False), "sleep")
        ui.note_activity()  # click wakes him
        self.assertEqual(ui._mood(False), "happy")

    def test_game_mode_and_idle_sleep(self):
        ui = self._ui(sleeping_fn=lambda: True)
        self.assertEqual(ui._mood(False), "sleep")
        ui = self._ui()
        ui._last_activity -= cat_ui.SLEEP_AFTER + 1
        self.assertEqual(ui._mood(False), "sleep")

    def test_blackhole_draws_disk_stars_face(self):
        ui = self._ui()
        ui._draw(0, False)
        kinds = [name for name, _, _ in ui.canvas.calls]
        self.assertGreaterEqual(kinds.count("create_arc"), 10)
        self.assertGreaterEqual(kinds.count("create_oval"), 15)
        starts = [kw.get("start") for name, _, kw in ui.canvas.calls
                  if name == "create_arc"]
        self.assertTrue(any(s is not None and s < 90 for s in starts),
                        "back disk arc")
        self.assertTrue(any(s is not None and s > 180 for s in starts),
                        "front disk arc")

    def test_sleep_pose_has_zs_and_cat_still_draws(self):
        ui = self._ui(sleeping_fn=lambda: True)
        ui._draw(0, False)
        texts = [kw.get("text") for name, _, kw in ui.canvas.calls
                 if name == "create_text"]
        self.assertIn("z", texts)
        cat = self._ui(character="cat")
        cat._draw(0, False)
        kinds = [name for name, _, _ in cat.canvas.calls]
        self.assertIn("create_polygon", kinds)  # ears/nose

    def test_bluecat_is_default_and_draws_blue(self):
        self.assertEqual(cat_ui._normalise_character(None), "bluecat")
        self.assertEqual(cat_ui._normalise_character(""), "bluecat")
        self.assertEqual(cat_ui._normalise_character("Blue-Cat"), "bluecat")
        self.assertEqual(cat_ui._normalise_character("blackhole"),
                         "blackhole")
        self.assertEqual(cat_ui._normalise_character("cat"), "cat")
        self.assertEqual(cat_ui._normalise_character("dragon"), "bluecat")
        ui = self._ui(character="bluecat")
        ui._draw(0, False)
        fills = [kw.get("fill") for _, _, kw in ui.canvas.calls]
        self.assertIn("#1e90ff", fills)   # electric-blue fur
        self.assertIn("#dff3ff", fills)   # pale belly/muzzle
        self.assertIn("#ff9eb5", fills)   # pink ears/nose
        kinds = [name for name, _, _ in ui.canvas.calls]
        self.assertIn("create_polygon", kinds)  # ears/nose
        self.assertGreaterEqual(kinds.count("create_line"), 5)  # tail/whiskers

    def test_bluecat_moods_and_orange_cat(self):
        ui = self._ui(character="bluecat", sleeping_fn=lambda: True)
        ui._draw(0, False)
        texts = [kw.get("text") for name, _, kw in ui.canvas.calls
                 if name == "create_text"]
        self.assertIn("z", texts)  # sleep pose
        ui = self._ui(character="bluecat")
        ui.set_speaking(5)
        ui._draw(0, False)
        styles = [kw.get("style") for _, _, kw in ui.canvas.calls]
        self.assertIn("pieslice", styles)  # happy open smile
        cat = self._ui(character="cat")
        cat._draw(0, False)
        fills = [kw.get("fill") for _, _, kw in cat.canvas.calls]
        self.assertIn("#f5a13d", fills)  # orange fur option
        self.assertNotIn("#1e90ff", fills)

    def test_sprite_poses_switch(self):
        ui = self._ui(character="bluecat")
        ui._sprites = {pose: object() for pose in cat_ui.POSES}
        ui._thinking = False
        ui._pose_override = None
        ui._pose_until = 0.0
        self.assertEqual(ui._current_pose(), "idle")
        ui.set_pose("wave", seconds=30)      # greeting
        self.assertEqual(ui._current_pose(), "wave")
        ui._pose_until = 0.0                 # override expired
        ui.set_thinking(True)                # waiting on Gemini
        self.assertEqual(ui._current_pose(), "think")
        ui.set_thinking(False)
        ui.set_speaking(5)                   # reply bubble up
        self.assertEqual(ui._current_pose(), "happy")
        ui.set_sleeping(True)
        self.assertEqual(ui._current_pose(), "sleep")
        # Sprite path draws an image, not shapes.
        ui2 = self._ui(character="bluecat")
        ui2._sprites = {pose: object() for pose in cat_ui.POSES}
        ui2._thinking = False
        ui2._pose_override = None
        ui2._pose_until = 0.0
        ui2._draw(0, False)
        kinds = [name for name, _, _ in ui2.canvas.calls]
        self.assertIn("create_image", kinds)
        # Missing assets -> drawn fallback still draws shapes.
        ui3 = self._ui(character="bluecat")
        ui3._sprites = {}
        ui3._draw(0, False)
        kinds = [name for name, _, _ in ui3.canvas.calls]
        self.assertIn("create_polygon", kinds)

    def test_living_animation_overlays(self):
        ui = self._ui(character="bluecat")
        ui._sprites = {pose: object() for pose in cat_ui.POSES}
        ui._thinking = False; ui._pose_override = None
        ui._pose_until = 0.0
        ui._anim(); ui._anim_t = 5.0
        ui._blink_amt = 0.9; ui._twitch_amt = 0.8
        ui.celebrate()
        hop, squash = ui._bounce()
        self.assertGreaterEqual(hop, 0)
        ui._anim_t = 5.25
        self.assertGreater(ui._bounce()[0], 1)  # mid-hop
        ui.set_speaking(5)
        ui._draw(0, False)
        kinds = [n for n, _, _ in ui.canvas.calls]
        self.assertIn("create_image", kinds)     # exact sprite
        self.assertIn("create_polygon", kinds)   # ear twitch
        self.assertGreaterEqual(kinds.count("create_oval"), 4)
        # Sleep: rising Zzz texts.
        ui2 = self._ui(character="bluecat", sleeping_fn=lambda: True)
        ui2._sprites = {pose: object() for pose in cat_ui.POSES}
        ui2._thinking = False; ui2._pose_override = None
        ui2._pose_until = 0.0
        ui2._draw(0, False)
        texts = [kw.get("text") for n, _, kw in ui2.canvas.calls
                 if n == "create_text"]
        self.assertIn("Z", texts)
        self.assertIn("z", texts)

    def test_sprite_assets_are_transparent_pngs(self):
        import os
        for pose in cat_ui.POSES:
            path = os.path.join(cat_ui.ASSETS_DIR,
                                f"pose-{pose}.png")
            with open(path, "rb") as f:
                self.assertEqual(f.read(8),
                                 b"\x89PNG\r\n\x1a\n", pose)
            from PIL import Image
            img = Image.open(path)
            self.assertEqual(img.mode, "RGBA", pose)
            alpha = img.getchannel("A")
            self.assertEqual(alpha.getextrema()[0], 0, pose)
            self.assertEqual(alpha.getextrema()[1], 255, pose)

    def test_updater_sprite_assets_b64_only(self):
        for pose in cat_ui.POSES:
            self.assertTrue(updater._is_safe_name(
                f"assets/pose-{pose}.png.b64"))
            # Raw binary .png in a manifest is refused now:
            # the GitHub push path only carries UTF-8 text.
            self.assertFalse(updater._is_safe_name(
                f"assets/pose-{pose}.png"))
        for bad in ("assets/../config.py", "assets/evil.py",
                    "assets/pose-idle.png.b64.exe",
                    "assets/sub/pose-idle.png.b64",
                    "assets/pose-Idle.PNG.b64",
                    "assets/pose-idle.b64"):
            self.assertFalse(updater._is_safe_name(bad), bad)
        self.assertEqual(
            updater._local_name("assets/pose-idle.png.b64"),
            "assets/pose-idle.png")

    def test_updater_delivers_b64_sprite_as_png(self):
        import base64
        png = b"\x89PNG\r\n\x1a\n" + b"fake-sprite-bytes"
        manifest = {"version": "2.8.1", "files": [
            "assets/pose-idle.png.b64",
            "assets/../config.py"]}
        def fetch(url):
            if url.endswith("version.json"):
                return json.dumps(manifest).encode()
            if url.endswith("assets/pose-idle.png.b64"):
                return base64.encodebytes(png)  # 76-char wrap
            raise OSError("404 " + url)
        base = tempfile.mkdtemp()
        out = updater.check_and_update(
            base_dir=base, fetch=fetch, local_version="2.8.0")
        self.assertEqual(out["status"], "updated")
        self.assertEqual(out["files_changed"],
                         ["assets/pose-idle.png"])
        with open(os.path.join(
                base, "assets", "pose-idle.png"), "rb") as f:
            self.assertEqual(f.read(), png)
        self.assertFalse(os.path.exists(
            os.path.join(base, "config.py")))

    def test_updater_rejects_fake_b64_sprite(self):
        import base64
        manifest = {"version": "2.8.1", "files": [
            "main.py", "assets/pose-idle.png.b64"]}
        for payload in (b"not!base64!!",
                        base64.b64encode(b"not a png at all")):
            def fetch(url, payload=payload):
                if url.endswith("version.json"):
                    return json.dumps(manifest).encode()
                if url.endswith("main.py"):
                    return b"# new main\n"
                return payload
            base = tempfile.mkdtemp()
            with open(os.path.join(base, "main.py"), "w") as f:
                f.write("# old main\n")
            out = updater.check_and_update(
                base_dir=base, fetch=fetch,
                local_version="2.8.0")
            self.assertNotEqual(out["status"], "updated")
            # Abort-all: code untouched, no sprite written.
            self.assertEqual(open(os.path.join(
                base, "main.py")).read(), "# old main\n")
            self.assertFalse(os.path.exists(os.path.join(
                base, "assets", "pose-idle.png")))


class TestSiriVoiceOnly(unittest.TestCase):
    def _ui(self):
        ui = object.__new__(cat_ui.CatUI)
        ui.character = "bluecat"
        ui.sleeping_fn = None
        ui.bob = 20
        ui.blink = 0
        ui._sleeping = False
        ui._speaking_until = 0.0
        ui._thinking = False
        ui._listening = False
        ui._mic_level = 0.0
        ui._mic_level_at = 0.0
        ui._sprites = {}
        ui._choices = []
        ui.note_activity()
        ui.canvas = FakeCanvas()
        return ui

    def test_siri_states(self):
        ui = self._ui()
        self.assertEqual(ui.siri_state(), "idle")
        ui.set_listening(True)
        self.assertEqual(ui.siri_state(), "listening")
        ui.set_listening(False)
        ui.set_thinking(True)
        self.assertEqual(ui.siri_state(), "thinking")
        ui.set_thinking(False)
        ui.set_speaking(5)
        self.assertEqual(ui.siri_state(), "speaking")
        ui.set_sleeping(True)
        self.assertEqual(ui.siri_state(), "sleep")

    def test_glow_rings_and_waveform_draw(self):
        ui = self._ui()
        ui.set_listening(True)
        ui.set_mic_level(0.9)
        ui._draw(0, False)
        kinds = [n for n, _, _ in ui.canvas.calls]
        self.assertGreaterEqual(kinds.count("create_oval"), 4)
        # waveform bars are thick round-capped lines
        bars = [kw for n, _, kw in ui.canvas.calls
                if n == "create_line" and kw.get("width") == 5]
        self.assertEqual(len(bars), 7)
        ui2 = self._ui()  # thinking shimmer = arcs
        ui2.set_thinking(True)
        ui2._draw(0, False)
        kinds2 = [n for n, _, _ in ui2.canvas.calls]
        self.assertGreaterEqual(kinds2.count("create_arc"), 6)

    def test_no_visible_buttons_except_yes_no(self):
        src = open(os.path.join(os.path.dirname(
            os.path.abspath(__file__)), "cat_ui.py")).read()
        self.assertEqual(src.count("tk.Button"), 2)  # Yes/No only
        self.assertIn("Yes, do it", src)
        self.assertNotIn("🎤", src)

    def test_voice_choices_greeting(self):
        ui = self._ui()
        picked = []
        ui._choices = [("Anime", lambda: picked.append("anime")),
                       ("ARC Raiders",
                        lambda: picked.append("arc")),
                       ("Neither",
                        lambda: picked.append("neither"))]
        self.assertFalse(ui.handle_choice_text("open chrome"))
        self.assertTrue(ui.handle_choice_text("anime please"))
        self.assertEqual(picked, ["anime"])
        self.assertEqual(ui._choices, [])
        ui._choices = [("ARC Raiders",
                        lambda: picked.append("arc"))]
        self.assertTrue(ui.handle_choice_text("play the game"))
        self.assertEqual(picked[-1], "arc")

    def test_wake_low_resource_defaults(self):
        listener = wake.WakeListener(on_command=lambda c: None)
        self.assertTrue(listener.low_resource)
        # v3.0 faster hearing, silence still backs off.
        self.assertEqual(listener.chunk_timeout, 2.5)
        self.assertEqual(listener.chunk_pause, 0.5)
        self.assertEqual(listener.max_pause, 4.0)
        fast = wake.WakeListener(on_command=lambda c: None,
                                 low_resource=False)
        self.assertEqual(fast.chunk_timeout, 1.5)
        self.assertEqual(fast.chunk_pause, 0.25)


class TestMicRecording(unittest.TestCase):
    """v2.9.1: sounddevice raw-bytes mic (no pyaudio/numpy)."""

    def _block(self, value, frames=1024):
        import array
        return array.array("h", [value] * frames).tobytes()

    def _feeder(self, blocks):
        """get_block + fake clock: each call advances 64 ms."""
        state = {"t": 0.0, "i": 0}

        def now():
            return state["t"]

        def get_block(wait):
            state["t"] += 0.064
            if state["i"] < len(blocks):
                block = blocks[state["i"]]
                state["i"] += 1
                return block
            return None

        return get_block, now

    def test_block_rms(self):
        self.assertEqual(voice._block_rms(self._block(0)), 0.0)
        self.assertAlmostEqual(
            voice._block_rms(self._block(1000)), 1000.0)
        self.assertEqual(voice._block_rms(b""), 0.0)

    def test_silence_times_out_to_none(self):
        get_block, now = self._feeder([self._block(0)] * 200)
        raw = voice._collect_phrase(
            get_block, timeout=1, phrase_limit=4,
            sample_rate=16000, now=now)
        self.assertIsNone(raw)

    def test_speech_then_silence_returns_phrase(self):
        blocks = ([self._block(10)] * 3 +      # room tone
                  [self._block(5000)] * 10 +   # speech
                  [self._block(0)] * 30)       # trailing silence
        get_block, now = self._feeder(blocks)
        raw = voice._collect_phrase(
            get_block, timeout=4, phrase_limit=5,
            sample_rate=16000, now=now)
        self.assertIsNotNone(raw)
        # Pre-roll + speech + ~0.8 s silence, int16 bytes.
        self.assertEqual(len(raw) % 2, 0)
        self.assertGreaterEqual(len(raw), 10 * 2048)
        self.assertLess(len(raw), 30 * 2048)

    def test_phrase_limit_caps_recording(self):
        get_block, now = self._feeder([self._block(5000)] * 500)
        raw = voice._collect_phrase(
            get_block, timeout=4, phrase_limit=1,
            sample_rate=16000, now=now)
        self.assertIsNotNone(raw)
        # ~1 s of 16 kHz int16 = 32000 bytes, plus one block.
        self.assertLessEqual(len(raw), 32000 + 2048)

    def test_no_mic_libraries_degrades_gracefully(self):
        # This VM has no SpeechRecognition/sounddevice: the
        # cat must say so quietly, never crash.
        if voice.voice_input_available():
            self.skipTest("mic libraries installed here")
        self.assertIsNone(voice.record_audio(timeout=0.1))
        self.assertIsNone(voice.listen(timeout=0.1))
        self.assertFalse(wake.wake_available())

    def test_no_pyaudio_install_instruction_left(self):
        here = os.path.dirname(os.path.abspath(__file__))
        for name in ("voice.py", "wake.py", "main.py",
                     "config.example.py", "requirements.txt",
                     "README.md"):
            with open(os.path.join(here, name),
                      encoding="utf-8") as fh:
                text = fh.read()
            self.assertNotIn(
                "pip install SpeechRecognition pyaudio", text,
                name)
            self.assertNotIn("SpeechRecognition + pyaudio",
                             text, name)


class TestNovaWake(unittest.TestCase):
    """v3.2.1: Nova wake name, Siri/xs aliases kept."""

    def test_nova_variants(self):
        self.assertEqual(wake.match_wake("Nova, open chrome"),
                         (True, "open chrome"))
        self.assertEqual(wake.match_wake("hey Nova weather"),
                         (True, "weather"))
        self.assertEqual(wake.match_wake("ok Nova"), (True, None))
        self.assertEqual(wake.match_wake("nova"), (True, None))
        # Old config WAKE_WORD="siri" must still wake on Nova.
        self.assertEqual(
            wake.match_wake("Nova, weather", wake_word="siri"),
            (True, "weather"))

    def test_siri_xs_aliases(self):
        self.assertEqual(wake.match_wake("Siri, open chrome"),
                         (True, "open chrome"))
        self.assertEqual(wake.match_wake("hey Siri weather"),
                         (True, "weather"))
        self.assertEqual(wake.match_wake("ok Siri"), (True, None))
        self.assertEqual(wake.match_wake("siri"), (True, None))
        self.assertEqual(wake.match_wake("xs open chrome"),
                         (True, "open chrome"))

    def test_mishearings_contextual(self):
        self.assertEqual(wake.match_wake("series"),
                         (True, None))
        self.assertEqual(wake.match_wake("sorry, open whatsapp"),
                         (True, "open whatsapp"))
        self.assertEqual(wake.match_wake("sorry I am late"),
                         (False, None))
        self.assertEqual(wake.match_wake("the series finale"),
                         (False, None))


class TestScreenHelperGameCoach(unittest.TestCase):
    def test_router_screen_help(self):
        got = router.parse_local("what is this error")
        self.assertEqual(got["action"]["name"], "describe_screen")
        self.assertIn("Screen helper", got["action"]["question"])
        got = router.parse_local("fix this code")
        self.assertEqual(got["action"]["name"], "describe_screen")

    def test_game_coach_and_driver(self):
        self.assertIn("ARC Raiders",
                      gamecoach.fps_advice("arc raiders"))
        self.assertIn("RTX 2060", gamecoach.fps_advice("unknown"))
        self.assertIn("nvidia.com", gamecoach.driver_advice())
        got = router.parse_local("fps settings for valorant")
        self.assertEqual(got["action"],
                         {"name": "game_coach", "game": "valorant"})
        got = router.parse_local("driver check")
        self.assertEqual(got["action"]["name"], "driver_check")
        self.assertEqual(actions.classify_action(
            {"name": "game_coach"}), actions.SAFE)


class TestFileBrain(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        root = self.tmp.name
        for name, body in (
                ("my-cv.txt", "Mustapha Rais python django\n" * 3),
                ("report.md", "# Report\nmoney money shops\n"),
                ("config.py", "GEMINI_API_KEY='secret'"),
                ("passwords.txt", "hunter2"),
                ("setup.exe", "MZ"),
                (".env", "TOKEN=x")):
            with open(os.path.join(root, name), "w") as f:
                f.write(body)
        self.roots = [root]

    def tearDown(self):
        self.tmp.cleanup()

    def test_find_and_summarise(self):
        matches = filebrain.find_files("cv", roots=self.roots)
        self.assertTrue(matches[0].endswith("my-cv.txt"))
        name, text = filebrain.read_text("cv", roots=self.roots)
        self.assertEqual(name, "my-cv.txt")
        self.assertIn("themes", filebrain.local_summary(name, text))

    def test_secrets_invisible_and_programs_refused(self):
        self.assertEqual(filebrain.find_files(
            "config", roots=self.roots), [])
        self.assertEqual(filebrain.find_files(
            "passwords", roots=self.roots), [])
        ok, msg = filebrain.open_file("setup", roots=self.roots)
        self.assertFalse(ok)
        self.assertIn("never open", msg)
        opened = []
        ok, _msg = filebrain.open_file(
            "report", roots=self.roots, opener=opened.append)
        self.assertTrue(ok)
        self.assertTrue(opened[0].endswith("report.md"))

    def test_router_and_risk(self):
        got = router.parse_local("open file report")
        self.assertEqual(got["action"]["name"], "open_file")
        self.assertEqual(actions.classify_action(
            {"name": "open_file"}), actions.CAUTION)
        self.assertEqual(actions.classify_action(
            {"name": "find_file"}), actions.SAFE)


class TestPhoneLink(unittest.TestCase):
    def test_off_and_token_wall(self):
        link = phonelink.PhoneLink(on_command=lambda c: None)
        ok, msg = link.start()
        self.assertFalse(ok)
        self.assertIn("off", msg)
        link = phonelink.PhoneLink(on_command=lambda c: None,
                                   enabled=True, token="short")
        ok, msg = link.start()
        self.assertFalse(ok)
        self.assertIn("16+", msg)

    def test_queue_roundtrip(self):
        with tempfile.TemporaryDirectory() as tmp:
            q = os.path.join(tmp, "phone_queue.jsonl")
            self.assertEqual(
                phonelink.queue_to_phone("hello phone", q), 1)
            self.assertEqual(
                phonelink.read_queue(q)[0]["text"], "hello phone")
            phonelink.clear_queue(q)
            self.assertEqual(phonelink.read_queue(q), [])

    def test_http_command_needs_token(self):
        import urllib.error
        import urllib.request
        got = []
        link = phonelink.PhoneLink(
            on_command=got.append, enabled=True,
            token="test-token-1234567890", port=0)
        # Port 0 = OS picks; read it back from the server.
        ok, _msg = link.start()
        self.assertTrue(ok)
        try:
            port = link._server.server_address[1]
            url = f"http://127.0.0.1:{port}/command"
            bad = urllib.request.Request(
                url, data=b'{"command": "weather"}',
                headers={"Content-Type": "application/json"})
            with self.assertRaises(urllib.error.HTTPError) as ctx:
                urllib.request.urlopen(bad, timeout=5)
            self.assertEqual(ctx.exception.code, 401)
            good = urllib.request.Request(
                url, data=b'{"command": "weather"}',
                headers={"Content-Type": "application/json",
                         "X-XS-Token": "test-token-1234567890"})
            with urllib.request.urlopen(good, timeout=5) as resp:
                self.assertEqual(resp.status, 200)
            import time as _time
            for _ in range(50):
                if got:
                    break
                _time.sleep(0.05)
            self.assertEqual(got, ["weather"])
        finally:
            link.stop()


class TestTray(unittest.TestCase):
    def test_tray_degrades_without_pystray(self):
        tray = tray_module.TrayIcon(actions={}, enabled=False)
        ok, msg = tray.start()
        self.assertFalse(ok)
        self.assertIn("off", msg)
        if not tray_module.tray_available():
            tray = tray_module.TrayIcon(actions={}, enabled=True)
            ok, msg = tray.start()
            self.assertFalse(ok)
            self.assertIn("pystray", msg)



class TestNovaIconInstall(unittest.TestCase):
    """v3.3: Nova.ico + Desktop/Start Menu/Startup icons."""

    def _env(self, tmp):
        return {"APPDATA": os.path.join(tmp, "AppData"),
                "USERPROFILE": tmp}

    def _fake_runner(self, scripts, fail=False):
        class Result:
            returncode = 1 if fail else 0
            stderr = "boom" if fail else ""
        def runner(script):
            scripts.append(script)
            if not fail:
                # Simulate WScript.Shell writing the .lnk:
                # path is the first quoted string in script.
                import re
                m = re.search(r"CreateShortcut\('([^']+)'\)",
                              script)
                if m:
                    os.makedirs(os.path.dirname(m.group(1)),
                                exist_ok=True)
                    with open(m.group(1), "wb") as f:
                        f.write(b"LNK")
            return Result()
        return runner

    def test_icon_file_is_real_ico(self):
        ico = startup.icon_path()
        self.assertTrue(os.path.exists(ico))
        with open(ico, "rb") as f:
            self.assertEqual(f.read(4), b"\x00\x00\x01\x00")
        try:
            from PIL import Image
            sizes = Image.open(ico).info.get("sizes", set())
            self.assertIn((16, 16), sizes)
            self.assertIn((256, 256), sizes)
        except ImportError:
            pass

    def test_ensure_icon_regenerates_from_sprite(self):
        tmp = tempfile.mkdtemp()
        os.makedirs(os.path.join(tmp, "assets"))
        import shutil
        shutil.copy(os.path.join("assets", "pose-idle.png"),
                    os.path.join(tmp, "assets", "pose-idle.png"))
        ico = startup.ensure_icon(tmp)
        self.assertTrue(ico and os.path.exists(ico))
        self.assertTrue(os.path.exists(
            os.path.join(tmp, "assets", "nova.png")))

    def test_shortcut_paths_and_script(self):
        tmp = tempfile.mkdtemp()
        paths = startup.shortcut_paths(self._env(tmp), "win32")
        self.assertTrue(paths["desktop"].endswith(
            os.path.join("Desktop", "Nova.lnk")))
        self.assertTrue(paths["start_menu"].endswith(
            os.path.join("Programs", "Nova.lnk")))
        self.assertTrue(paths["startup"].endswith(
            os.path.join("Programs", "Startup", "Nova.lnk")))
        script = startup.shortcut_script(
            paths["desktop"], base_dir=r"C:\Isaac's Cat",
            pythonw=r"C:\Python\pythonw.exe",
            icon=r"C:\Isaac's Cat\assets\nova.ico")
        self.assertIn("WScript.Shell", script)
        self.assertIn("pythonw.exe", script)
        self.assertIn("main.py", script)
        self.assertIn("nova.ico,0", script)
        self.assertIn("Isaac''s Cat", script)  # PS escaping

    def test_install_all_creates_three_shortcuts(self):
        tmp = tempfile.mkdtemp()
        env = self._env(tmp)
        scripts = []
        ok, msg = startup.install_all(
            base_dir=tmp, env=env, platform="win32",
            pythonw=r"C:\Python\pythonw.exe",
            runner=self._fake_runner(scripts))
        self.assertTrue(ok, msg)
        self.assertIn("Desktop icon", msg)
        self.assertIn("autostart", msg)
        for path in startup.shortcut_paths(env, "win32").values():
            self.assertTrue(os.path.exists(path), path)
        self.assertTrue(startup.autostart_enabled(env, "win32"))
        self.assertEqual(len(scripts), 3)

    def test_install_startup_shortcut_removes_legacy_bat(self):
        tmp = tempfile.mkdtemp()
        env = self._env(tmp)
        bat = startup.startup_bat_path(env=env, platform="win32")
        os.makedirs(os.path.dirname(bat), exist_ok=True)
        open(bat, "w").write("old")
        ok, _ = startup.install_startup(
            base_dir=tmp, env=env, platform="win32",
            pythonw=r"C:\Python\pythonw.exe",
            runner=self._fake_runner([]))
        self.assertTrue(ok)
        self.assertFalse(os.path.exists(bat))  # no double launch
        self.assertTrue(os.path.exists(
            startup.startup_shortcut_path(env, "win32")))

    def test_install_startup_bat_fallback(self):
        tmp = tempfile.mkdtemp()
        env = self._env(tmp)
        ok, msg = startup.install_startup(
            base_dir=tmp, env=env, platform="win32",
            pythonw=r"C:\Python\pythonw.exe",
            runner=self._fake_runner([], fail=True))
        self.assertTrue(ok, msg)
        bat = startup.startup_bat_path(env=env, platform="win32")
        self.assertIn("pythonw.exe", open(bat).read())

    def test_remove_startup_keeps_desktop_icon(self):
        tmp = tempfile.mkdtemp()
        env = self._env(tmp)
        startup.install_all(
            base_dir=tmp, env=env, platform="win32",
            pythonw=r"C:\Python\pythonw.exe",
            runner=self._fake_runner([]))
        ok, _ = startup.remove_startup(env=env, platform="win32")
        self.assertTrue(ok)
        self.assertFalse(startup.autostart_enabled(env, "win32"))
        paths = startup.shortcut_paths(env, "win32")
        self.assertTrue(os.path.exists(paths["desktop"]))
        ok, msg = startup.uninstall_shortcuts(
            env=env, platform="win32")
        self.assertTrue(ok)
        self.assertFalse(os.path.exists(paths["desktop"]))

    def test_first_run_install_once_marker(self):
        tmp = tempfile.mkdtemp()
        env = self._env(tmp)
        scripts = []
        did, _ = startup.first_run_install(
            base_dir=tmp, env=env, platform="win32",
            pythonw=r"C:\Python\pythonw.exe",
            runner=self._fake_runner(scripts))
        self.assertTrue(did)
        self.assertTrue(os.path.exists(
            startup.installed_marker_path(tmp)))
        did, _ = startup.first_run_install(
            base_dir=tmp, env=env, platform="win32",
            pythonw=r"C:\Python\pythonw.exe",
            runner=self._fake_runner(scripts))
        self.assertFalse(did)  # deleted icon stays deleted
        self.assertEqual(len(scripts), 3)

    def test_install_graceful_off_windows(self):
        ok, msg = startup.install_all(platform="linux")
        self.assertFalse(ok)
        self.assertIn("only works on Windows", msg)
        self.assertTrue(
            startup.acquire_single_instance(platform="linux"))

    def test_router_and_updater_wiring(self):
        parsed = router.parse_local("install desktop icon")
        self.assertEqual(parsed["action"]["name"],
                         "startup_install_all")
        self.assertEqual(actions.classify_action(
            {"name": "startup_install_all"}), actions.CAUTION)
        self.assertTrue(actions.needs_confirmation(
            {"name": "startup_install_all"}, dry_run=True))
        for name in ("install_nova.py", "Install Nova.bat",
                     "assets/nova.ico.b64",
                     "assets/nova.png.b64"):
            self.assertTrue(updater._is_safe_name(name), name)
        for name in ("assets/evil.ico.b64", ".nova_installed",
                     "assets/nova.exe.b64"):
            self.assertFalse(updater._is_safe_name(name), name)


class TestUpdaterV3(unittest.TestCase):
    def test_new_modules_deliverable_protected_stay(self):
        for name in ("filebrain.py", "gamecoach.py",
                     "phonelink.py", "tray.py"):
            self.assertTrue(updater._is_safe_name(name), name)
        for name in ("config.py", "phone_queue.jsonl",
                     "../evil.py", "filebrain.py/../config.py"):
            self.assertFalse(updater._is_safe_name(name), name)


class TestDiveParse(unittest.TestCase):
    APPS = {"chrome": "chrome.exe", "vscode": "code.exe"}

    def test_multistep_agent(self):
        cmd = dive.parse_command(
            "open chrome then search cats and scroll down",
            apps=self.APPS)
        self.assertEqual(cmd["kind"], "agent")
        steps = dive.plan_steps(cmd["task"], apps=self.APPS)
        self.assertEqual([s["action"]["name"] for s in steps],
                         ["open_app", "web_search", "scroll"])

    def test_watch_fast_circle_input_modes(self):
        self.assertEqual(dive.parse_command(
            "watch my screen")["kind"], "watch_on")
        self.assertEqual(dive.parse_command(
            "stop watching")["kind"], "watch_off")
        self.assertEqual(dive.parse_command(
            "fast mode")["kind"], "fast_on")
        self.assertEqual(dive.parse_command(
            "draw circle")["kind"], "teach_circle")
        self.assertEqual(dive.parse_command(
            "type mode")["mode"], "type")
        self.assertEqual(dive.parse_command(
            "voice mode")["mode"], "voice")

    def test_stop_and_correction(self):
        self.assertTrue(dive.is_stop("stop"))
        self.assertTrue(dive.is_stop("escape"))
        cmd = dive.parse_command("no, click settings instead")
        self.assertEqual(cmd["kind"], "correction")
        self.assertEqual(cmd["task"], "click settings")
        self.assertEqual(dive.parse_correction(
            "actually search cats"), "search cats")
        self.assertIsNone(dive.parse_correction("hello there"))

    def test_email_draft_and_find_frame(self):
        cmd = dive.parse_command(
            "draft email to Ahmed about rent saying "
            "I will pay Friday")
        self.assertEqual(cmd["kind"], "email_draft")
        self.assertEqual(cmd["draft"]["to"], "Ahmed")
        draft = dive.local_email_draft(cmd["draft"])
        self.assertIn("Subject: rent", draft)
        self.assertIn("I will pay Friday.", draft)
        cmd = dive.parse_command(
            "find frame where the goal happens and pause")
        self.assertEqual(cmd["kind"], "find_frame")
        self.assertTrue(cmd["pause"])
        self.assertIn("goal", cmd["what"])

    def test_routines_and_shortcuts(self):
        self.assertEqual(dive.parse_command(
            "create routine called gym do open chrome "
            "then search workout")["kind"], "routine_create")
        self.assertEqual(dive.parse_command(
            "run routine morning")["name"], "morning")
        self.assertEqual(dive.step_to_action("press ctrl+s"),
                         {"name": "press_keys",
                          "keys": ["ctrl", "s"]})
        self.assertEqual(dive.step_to_action("scroll down 9"),
                         {"name": "scroll", "direction": "down",
                          "amount": 9})
        self.assertIsNone(dive.parse_keys("ctrl+banana"))

    def test_partial_safe_only(self):
        found = dive.partial_safe_step(
            "Siri open chrome and search cats", apps=self.APPS)
        self.assertEqual(found[0], "open chrome")
        # Prefix of an app name never starts early.
        self.assertIsNone(dive.partial_safe_step(
            "open chr", apps=self.APPS))
        # Click/type/send partials never start.
        self.assertIsNone(dive.partial_safe_step(
            "click send", apps=self.APPS))
        self.assertIsNone(dive.partial_safe_step(
            "type hello", apps=self.APPS))


class TestDiveSafety(unittest.TestCase):
    def test_send_delete_extra_confirm(self):
        for label in ("Send", "Delete message", "Remove"):
            risk, extra, _ = dive.classify_step(
                {"name": "click_at", "x": 1, "y": 2,
                 "label": label})
            self.assertEqual(risk, actions.DANGEROUS)
            self.assertTrue(extra, label)

    def test_pay_password_secret_refused(self):
        risk, _, _ = dive.classify_step(
            {"name": "click_at", "x": 1, "y": 2,
             "label": "password field"})
        self.assertEqual(risk, actions.REFUSED)
        risk, _, _ = dive.classify_step(
            {"name": "type_text", "text": "my password is x"})
        self.assertEqual(risk, actions.REFUSED)
        self.assertTrue(dive.looks_secret("api_key abc"))
        self.assertFalse(dive.looks_secret("hello Isaac"))

    def test_scroll_move_classified_dangerous(self):
        for name in ("scroll", "move_mouse"):
            self.assertEqual(actions.classify_action(
                {"name": name}), actions.DANGEROUS)
            self.assertTrue(actions.needs_confirmation(
                {"name": name}, dry_run=False))

    def test_agent_action_sanitised(self):
        action = dive.agent_action_to_action(
            {"type": "click", "x": 500, "y": 250,
             "label": "Save"}, (1920, 1080))
        self.assertEqual((action["x"], action["y"]), (960, 270))
        self.assertIsNone(dive.agent_action_to_action(
            {"type": "type", "text": "password hunter2"},
            (800, 600)))
        self.assertIsNone(dive.agent_action_to_action(
            {"type": "shell", "text": "rm"}, (800, 600)))
        parsed = brain.parse_agent_output(
            '{"type":"click","x":1,"y":2,"label":"Send"}')
        self.assertEqual(parsed["label"], "Send")
        self.assertEqual(brain.parse_agent_output(
            '{"type":"shell"}')["type"], "ask")


class TestDiveDiffTakeover(unittest.TestCase):
    def test_diff_ratio_and_cells(self):
        a = bytes([100] * (32 * 18))
        b = bytearray(a)
        b[0] = 255
        self.assertEqual(dive.diff_ratio(a, a), 0.0)
        self.assertGreater(dive.diff_ratio(a, bytes(b)), 0)
        count, bbox = dive.changed_cells(a, bytes(b))
        self.assertEqual(count, 1)
        self.assertEqual(bbox[0], 0)
        self.assertEqual(dive.diff_ratio(a, b"short"), 1.0)

    def test_takeover_detector(self):
        clock = [100.0]
        det = dive.TakeoverDetector(
            threshold_px=100, grace_seconds=1.0,
            now=lambda: clock[0])
        det.start((500, 500))
        clock[0] += 0.5
        self.assertFalse(det.feed((900, 900)))  # grace
        clock[0] += 1.0
        self.assertFalse(det.feed((520, 510)))  # small move
        self.assertTrue(det.feed((800, 500)))   # grabbed it
        self.assertTrue(det.feed((500, 500)))   # stays tripped

    def test_agent_moved_resets_expected(self):
        clock = [0.0]
        det = dive.TakeoverDetector(
            threshold_px=100, grace_seconds=0.5,
            now=lambda: clock[0])
        det.start((0, 0))
        clock[0] = 5.0
        det.agent_moved((1000, 500))
        clock[0] = 6.0
        self.assertFalse(det.feed((1010, 505)))


class TestDiveRunner(unittest.TestCase):
    def _runner(self, executed, confirms, brain_steps=None,
                stopped=lambda: False):
        shots = iter([
            ("img1", (1000, 1000), bytes([10] * 576)),
            ("img2", (1000, 1000), bytes([200] * 576)),
            ("img3", (1000, 1000), bytes([90] * 576)),
            ("img4", (1000, 1000), bytes([30] * 576)),
        ])
        steps = iter(brain_steps or [])
        return dive.AgentRunner(
            execute=lambda a: (executed.append(a)
                               or (True, "ok")),
            confirm=lambda t: confirms.append(t) or True,
            say=lambda t: None,
            screenshot=lambda: next(shots),
            brain_step=lambda t, i, h: next(steps),
            stopped=stopped, step_delay=0,
            sleep=lambda s: None)

    def test_deterministic_steps_run(self):
        executed, confirms = [], []
        runner = self._runner(executed, confirms)
        steps = dive.plan_steps(
            "open chrome then scroll down",
            apps={"chrome": "chrome.exe"})
        ok, msg = runner.run_steps("task", steps)
        self.assertTrue(ok)
        self.assertEqual([a["name"] for a in executed],
                         ["open_app", "scroll"])

    def test_send_click_asks_extra_yes(self):
        executed, confirms = [], []
        runner = self._runner(
            executed, confirms,
            brain_steps=[
                {"type": "click", "x": 900, "y": 900,
                 "label": "Send"},
                {"type": "done", "reply": "Sent after Yes."}])
        ok, _ = runner.run_vision_loop("send it")
        self.assertTrue(ok)
        self.assertEqual(len(confirms), 1)
        self.assertIn("Send", confirms[0])

    def test_extra_no_skips_send(self):
        executed = []
        runner = dive.AgentRunner(
            execute=lambda a: (executed.append(a) or (True, "ok")),
            confirm=lambda t: False,
            say=lambda t: None,
            screenshot=lambda: ("i", (100, 100),
                                bytes([1] * 576)),
            brain_step=lambda t, i, h: {
                "type": "click", "x": 1, "y": 1,
                "label": "Delete"},
            step_delay=0, sleep=lambda s: None)
        ok, msg = runner.run_vision_loop("delete it")
        self.assertFalse(ok)
        self.assertEqual(executed, [])
        self.assertIn("Skipped", msg)

    def test_stopped_runner_does_nothing(self):
        executed, confirms = [], []
        runner = self._runner(executed, confirms,
                              stopped=lambda: True)
        ok, msg = runner.run_steps(
            "task", dive.plan_steps("open chrome",
                                    apps={"chrome": "x"}))
        self.assertFalse(ok)
        self.assertEqual(executed, [])


class TestDiveRoutinesUi(unittest.TestCase):
    def test_routine_store_roundtrip_and_secret_refused(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = os.path.join(tmp, "routines.json")
            store = dive.RoutineStore(path)
            ok, _ = store.create("gym", "open chrome then "
                                         "search workout")
            self.assertTrue(ok)
            self.assertIn("workout",
                          dive.RoutineStore(path).get("gym"))
            ok, _ = store.create(
                "bad", "type my password is hunter2")
            self.assertFalse(ok)
            ok, _ = store.delete("morning")  # builtin stays
            self.assertFalse(ok)
            ok, _ = store.delete("gym")
            self.assertTrue(ok)

    def test_circle_bbox_and_updater_dive(self):
        self.assertEqual(cat_ui.normalize_bbox(100, 80, 20, 10),
                         (20, 10, 100, 80))
        self.assertIsNone(cat_ui.normalize_bbox(10, 10, 20, 20))
        self.assertTrue(updater._is_safe_name("dive.py"))
        self.assertFalse(updater._is_safe_name("routines.json"))

    def test_voice_partial_snapshots(self):
        # _collect_phrase snapshots audio while speaking.
        import array as _array
        loud = _array.array("h", [8000] * 512).tobytes()
        quiet = _array.array("h", [0] * 512).tobytes()
        blocks = [loud] * 80 + [quiet] * 40
        clock = [0.0]

        def get_block(wait):
            clock[0] += 0.032
            return blocks.pop(0) if blocks else None

        snaps = []
        raw = voice._collect_phrase(
            get_block, timeout=6, phrase_limit=12,
            sample_rate=16000, now=lambda: clock[0],
            on_snapshot=lambda raw, rate: snaps.append(len(raw)),
            snapshot_interval=0.5)
        self.assertTrue(raw)
        self.assertTrue(snaps)


class TestStreamParse(unittest.TestCase):
    def test_on_off_pause_resume_status(self):
        self.assertEqual(streamvision.parse_stream_command(
            "streaming vision")["kind"], "stream_on")
        self.assertEqual(streamvision.parse_stream_command(
            "stop streaming")["kind"], "stream_off")
        self.assertEqual(streamvision.parse_stream_command(
            "privacy pause")["kind"], "stream_pause")
        self.assertEqual(streamvision.parse_stream_command(
            "eyes off")["kind"], "stream_pause")
        self.assertEqual(streamvision.parse_stream_command(
            "resume streaming")["kind"], "stream_resume")
        self.assertEqual(streamvision.parse_stream_command(
            "stream status")["kind"], "stream_status")

    def test_task_form_and_chat_stays_chat(self):
        cmd = streamvision.parse_stream_command(
            "stream and find the save button")
        self.assertEqual(cmd["kind"], "stream_on")
        self.assertEqual(cmd["task"], "find the save button")
        self.assertEqual(streamvision.parse_stream_command(
            "stream my screen")["task"], "")
        self.assertIsNone(streamvision.parse_stream_command(
            "i was streaming on twitch yesterday"))
        self.assertIsNone(streamvision.parse_stream_command(
            "what is streaming vision"))


class TestStreamGateQuota(unittest.TestCase):
    def test_gate_first_changed_heartbeat_unchanged(self):
        gate = streamvision.FrameGate(
            threshold=0.02, heartbeat_seconds=15,
            min_interval=1.0)
        fp_a = bytes([100] * 576)
        fp_b = bytes([200] * 576)
        self.assertTrue(gate.should_send(fp_a, now=0)[0])
        self.assertFalse(gate.should_send(fp_b, now=0.5)[0])
        self.assertFalse(gate.should_send(fp_a, now=2)[0])
        self.assertTrue(gate.should_send(fp_b, now=3)[0])
        self.assertTrue(gate.should_send(fp_b, now=20)[0])
        self.assertEqual(gate.sent, 3)

    def test_quota_caps(self):
        clock = [0.0]
        quota = streamvision.QuotaGuard(
            frames_per_min=2, max_calls=3, max_minutes=1,
            now_fn=lambda: clock[0])
        self.assertTrue(quota.check()[0])
        quota.record(); quota.record()
        ok, why = quota.check()
        self.assertFalse(ok)
        self.assertIn("frame cap", why)
        clock[0] = 61.0
        quota.record()
        ok, why = quota.check()
        self.assertFalse(ok)  # session minutes cap
        self.assertIn("session cap", why)
        self.assertGreater(quota.tokens_estimate(), 0)


class TestStreamActionParse(unittest.TestCase):
    def test_action_line_and_secret_refused(self):
        step = streamvision.parse_action_from_transcript(
            'Clicking save. ACTION: {"type":"click","x":500,'
            '"y":600,"label":"Save"} done')
        self.assertEqual(step["type"], "click")
        self.assertEqual(step["label"], "Save")
        self.assertIsNone(
            streamvision.parse_action_from_transcript(
                'ACTION: {"type":"type","text":'
                '"my password is x"}'))
        self.assertIsNone(
            streamvision.parse_action_from_transcript(
                "just talking, no action"))
        self.assertEqual(
            streamvision.strip_action_line(
                'Hi. ACTION: {"type":"done"}'), "Hi.")

    def test_live_available_and_updater(self):
        ok, why = streamvision.live_available("")
        self.assertFalse(ok)
        self.assertIn("key", why)
        self.assertTrue(updater._is_safe_name(
            "streamvision.py"))
        state = streamvision.StreamState()
        self.assertIn("off", state.status_text())
        state.mode = "paused"
        self.assertIn("privacy pause", state.status_text())


if __name__ == "__main__":
    unittest.main(verbosity=2)
