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
import memory as memory_module
import router
import updater
import vision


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


if __name__ == "__main__":
    unittest.main(verbosity=2)
