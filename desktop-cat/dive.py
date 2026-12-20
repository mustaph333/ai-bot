# ============================================================
#  dive.py - Skydive-like fast agent mode (v3.1)
#
#  Isaac asked for the fast computer-agent feel: live screen
#  watch, start while he is still speaking, draw a circle to
#  teach, corrections mid-task, mouse-takeover stop, Esc
#  stop, multi-step click/type/scroll/app tasks, email draft
#  dictation, find-a-video-frame, shortcuts/routines.
#
#  Free version: Gemini (his own free key) + Pillow
#  screenshots + optional pyautogui hands. Safety walls stay:
#  overall plan + Yes before a task, EXTRA Yes before any
#  Send/Delete-style click, pay/password/shell refused,
#  typing secrets refused, Esc / mouse takeover stops at
#  once. Pure logic lives here so tests need no GUI/mic.
# ============================================================

import json
import os
import re
import threading
import time

import actions

HERE = os.path.dirname(os.path.abspath(__file__))
ROUTINES_FILE = os.path.join(HERE, "routines.json")

STOP_PHRASES = {
    "stop", "stop it", "stop task", "cancel", "cancel task",
    "abort", "halt", "esc", "escape", "never mind",
    "nevermind", "forget it", "توقف", "قف",
}

# Click labels that always need their own extra Yes, even
# inside an approved agent task (Skydive-style confirm).
CONFIRM_LABEL_WORDS = (
    "send", "delete", "remove", "trash", "discard", "pay",
    "buy", "checkout", "purchase", "install", "uninstall",
    "transfer", "allow", "subscribe", "confirm payment",
    "place order", "empty trash",
)
# Labels the agent never clicks at all.
REFUSED_LABEL_WORDS = (
    "password", "pay now", "enter password", "card number",
    "cvv", "seed phrase", "private key",
)

_SECRET_RE = re.compile(
    r"(password|passwd|api[_ -]?key|secret|token|seed phrase|"
    r"private key|card number|cvv)\b", re.I)
_LONG_TOKEN_RE = re.compile(r"\b[A-Za-z0-9_\-]{32,}\b")


def looks_secret(text):
    """True for secret-looking text the agent must not type,
    store in a routine, or put in an email draft."""
    text = str(text or "")
    return bool(_SECRET_RE.search(text)
                or _LONG_TOKEN_RE.search(text))


def _clean(text):
    return re.sub(r"\s+", " ", str(text or "")).strip()


def _low(text):
    return _clean(text).lower().strip(" .,!?")


def is_stop(text):
    return _low(text) in STOP_PHRASES


def parse_correction(text):
    """Mid-task correction -> new instruction or None.

    "no, click settings instead" / "actually search cats" /
    "wait, open downloads" / "change it to ..." all count.
    Plain "no" is a stop, handled by is_stop callers first.
    """
    raw = _clean(text)
    m = re.match(
        r"(?:no|wait|actually|correction|change(?: it)? to|"
        r"instead)[,:\s]+(.+)", raw, re.I)
    if m:
        rest = m.group(1).strip()
        rest = re.sub(r"\s+instead$", "", rest, flags=re.I)
        if rest and _low(rest) not in STOP_PHRASES:
            return rest
    m = re.match(r"(.+?)\s+instead$", raw, re.I)
    if m and len(raw.split()) >= 3:
        return m.group(1).strip()
    return None


# ------------------------------------------------------------
# Step splitting + deterministic step -> action
# ------------------------------------------------------------

_STEP_SPLIT = re.compile(
    r"\s*(?:,?\s+and then\s+|,?\s+then\s+|;\s*|"
    r",\s+(?=(?:open|search|click|type|scroll|press|play|"
    r"copy|wait)\b)|\s+and\s+(?=(?:open|search|click|type|"
    r"scroll|press|play|copy|wait)\b))", re.I)


def split_steps(text):
    """'open chrome then search cats and scroll down' ->
    ['open chrome', 'search cats', 'scroll down']. A plain
    sentence with no step verbs stays one step."""
    raw = _clean(text)
    if not raw:
        return []
    parts = [p.strip(" .,") for p in _STEP_SPLIT.split(raw)]
    return [p for p in parts if p][:12]


SHORTCUTS = {
    "copy": ["ctrl", "c"], "paste": ["ctrl", "v"],
    "cut": ["ctrl", "x"], "undo": ["ctrl", "z"],
    "redo": ["ctrl", "y"], "save": ["ctrl", "s"],
    "find": ["ctrl", "f"], "select all": ["ctrl", "a"],
    "alt tab": ["alt", "tab"], "switch window": ["alt", "tab"],
    "show desktop": ["win", "d"], "task view": ["win", "tab"],
    "screenshot": ["win", "shift", "s"],
    "close tab": ["ctrl", "w"], "new tab": ["ctrl", "t"],
    "refresh": ["f5"], "full screen": ["f11"],
    "fullscreen": ["f11"],
}

_KEY_ALIASES = {"control": "ctrl", "windows": "win",
                "command": "win", "escape": "esc",
                "return": "enter", "spacebar": "space"}


def parse_keys(text):
    """'ctrl+shift+s' / 'control s' -> ['ctrl','shift','s']."""
    raw = _low(text).replace("+", " ")
    keys = [_KEY_ALIASES.get(k, k) for k in raw.split() if k]
    allowed = set("abcdefghijklmnopqrstuvwxyz0123456789") | {
        "ctrl", "alt", "shift", "win", "tab", "enter", "esc",
        "space", "backspace", "delete", "home", "end",
        "pageup", "pagedown", "up", "down", "left", "right",
        "f1", "f2", "f3", "f4", "f5", "f6", "f7", "f8", "f9",
        "f10", "f11", "f12"}
    if keys and all(k in allowed for k in keys) and len(keys) <= 4:
        return keys
    return None


def step_to_action(step, apps=(), folders=()):
    """One deterministic step -> action dict, or None when
    the step needs eyes (vision agent loop) to figure out."""
    raw = _clean(step)
    low = _low(raw)
    app_names = [str(a).lower() for a in apps]
    folder_names = [str(f).lower() for f in folders]

    m = re.match(r"open (.+)", low)
    if m:
        target = m.group(1).strip()
        if target in app_names:
            return {"name": "open_app", "app": target}
        if target in folder_names:
            return {"name": "open_folder", "folder": target}
        if "." in target and " " not in target:
            return {"name": "open_website", "url": target}
        return None
    m = re.match(r"search (?:for )?(.+)", raw, re.I)
    if m:
        return {"name": "web_search", "query": m.group(1).strip()}
    m = re.match(r"play (.+?)(?: on youtube)?$", raw, re.I)
    if m:
        return {"name": "play_youtube_search",
                "query": m.group(1).strip()}
    m = re.match(r"scroll (down|up)(?: (\d+))?", low)
    if m:
        amount = int(m.group(2) or 5)
        return {"name": "scroll", "direction": m.group(1),
                "amount": max(1, min(30, amount))}
    if low in ("scroll", "scroll down"):
        return {"name": "scroll", "direction": "down", "amount": 5}
    m = re.match(r"type[:\s]+(.+)", raw, re.I)
    if m:
        return {"name": "type_text", "text": m.group(1).strip()}
    m = re.match(r"(?:press|shortcut)[:\s]+(.+)", low)
    if m:
        keys = SHORTCUTS.get(m.group(1).strip()) \
            or parse_keys(m.group(1))
        if keys:
            return {"name": "press_keys", "keys": keys}
        return None
    if low in SHORTCUTS:
        return {"name": "press_keys", "keys": SHORTCUTS[low]}
    m = re.match(r"copy[:\s]+(.+)", raw, re.I)
    if m:
        return {"name": "clipboard_set", "text": m.group(1).strip()}
    m = re.match(r"wait (\d+(?:\.\d+)?) ?(?:seconds?|s)?$", low)
    if m:
        return {"name": "wait",
                "seconds": max(0.2, min(30.0, float(m.group(1))))}
    if low in ("what time is it", "time"):
        return {"name": "system_info"}
    if low in ("briefing", "morning briefing"):
        return {"name": "briefing"}
    m = re.match(r"(?:fps settings|best settings) for (.+)", low)
    if m:
        return {"name": "game_coach", "game": m.group(1).strip()}
    return None


def classify_step(action):
    """(risk, extra_confirm, reason) for one agent step.

    Send/Delete-style click labels need an extra Yes even
    inside an approved task. Pay/password labels and typing
    secrets are refused outright.
    """
    if not isinstance(action, dict):
        return actions.REFUSED, False, "unclear step"
    name = str(action.get("name", "")).lower()
    label = _low(action.get("label", ""))
    if name == "wait":
        return actions.SAFE, False, ""
    if name == "type_text" and looks_secret(action.get("text")):
        return actions.REFUSED, False, "typing secrets is refused"
    if label and any(w in label for w in REFUSED_LABEL_WORDS):
        return actions.REFUSED, False, f"never click '{label}'"
    risk = actions.classify_action(action)
    extra = bool(label and any(
        w in label for w in CONFIRM_LABEL_WORDS))
    reason = (f"'{label}' needs its own Yes" if extra else "")
    return risk, extra, reason


def plan_steps(task, apps=(), folders=()):
    """Task text -> [{text, action|None, risk, extra}]."""
    steps = []
    for text in split_steps(task):
        action = step_to_action(text, apps, folders)
        if action is None:
            steps.append({"text": text, "action": None,
                          "risk": actions.DANGEROUS,
                          "extra_confirm": False,
                          "reason": "needs eyes on screen"})
        else:
            risk, extra, reason = classify_step(action)
            steps.append({"text": text, "action": action,
                          "risk": risk, "extra_confirm": extra,
                          "reason": reason})
    return steps


def build_plan_text(task, steps):
    lines = [f"Agent plan: {task}", "Nothing done yet:"]
    for i, step in enumerate(steps, 1):
        if step["action"]:
            what = actions.describe_action(step["action"])
        else:
            what = f"Look at screen, then: {step['text']}"
        mark = " (extra Yes)" if step.get("extra_confirm") else ""
        lines.append(f"  {i}. {what}{mark}")
    lines.append("Esc or grabbing the mouse stops me anytime.")
    lines.append("Do it?")
    return "\n".join(lines)


def partial_safe_step(text, apps=(), folders=()):
    """Start-while-speaking: only a SAFE, reversible first
    step may start from a partial transcript - opening a
    known app/folder/site. Never click/type/send/delete.
    Returns (step_text, action) or None."""
    low = _low(text)
    # Strip a wake prefix if present.
    low = re.sub(r"^(?:hey |ok |okay |yes )?(?:nova|siri|xs|x)[,:\s]+",
                 "", low)
    m = re.match(r"open ([a-z0-9 ._-]+?)(?: and\b.*)?$", low)
    if not m:
        return None
    target = m.group(1).strip()
    # Partial must name the whole app, not a prefix of it:
    # "open chr" must not launch Chrome early.
    action = step_to_action(f"open {target}", apps, folders)
    if action and actions.classify_action(action) == actions.SAFE:
        return f"open {target}", action
    return None


# ------------------------------------------------------------
# Screenshot diff (fast loop: only call Gemini on change)
# ------------------------------------------------------------

def diff_ratio(prev, cur):
    """0.0 identical .. 1.0 totally different, on equal-size
    grayscale fingerprint bytes. Length mismatch = changed."""
    if not prev or not cur:
        return 1.0
    if len(prev) != len(cur):
        return 1.0
    total = 0
    for a, b in zip(prev, cur):
        total += abs(a - b)
    return total / (len(prev) * 255.0)


def changed_cells(prev, cur, cols=32, rows=18, threshold=28):
    """Grid cells that changed -> (count, bbox in 0-1000)."""
    if not prev or not cur or len(prev) != len(cur):
        return cols * rows, (0, 0, 1000, 1000)
    changed = []
    for i, (a, b) in enumerate(zip(prev, cur)):
        if abs(a - b) >= threshold:
            changed.append((i % cols, i // cols))
    if not changed:
        return 0, None
    xs = [c[0] for c in changed]
    ys = [c[1] for c in changed]
    bbox = (int(min(xs) / cols * 1000), int(min(ys) / rows * 1000),
            int((max(xs) + 1) / cols * 1000),
            int((max(ys) + 1) / rows * 1000))
    return len(changed), bbox


# ------------------------------------------------------------
# Mouse takeover detection
# ------------------------------------------------------------

class TakeoverDetector:
    """User grabs the mouse mid-task -> stop.

    Feed real mouse positions; tell it where the AGENT moved
    the mouse (expected). Movement far from expected, after
    a short grace window, is a takeover. Pure logic: the
    caller polls pyautogui.position() if available.
    """

    def __init__(self, threshold_px=110, grace_seconds=1.2,
                 now=time.monotonic):
        self.threshold = threshold_px
        self.grace = grace_seconds
        self.now = now
        self.expected = None
        self._agent_moved_at = 0.0
        self._started_at = None
        self.tripped = False

    def start(self, pos=None):
        self.expected = pos
        self._started_at = self.now()
        self._agent_moved_at = self._started_at
        self.tripped = False

    def agent_moved(self, pos):
        self.expected = pos
        self._agent_moved_at = self.now()

    def feed(self, pos):
        """True when the user has taken over."""
        if self.tripped:
            return True
        if pos is None or self._started_at is None:
            return False
        if self.now() - self._agent_moved_at < self.grace:
            # Agent just moved/clicked; user hand settling.
            self.expected = self.expected or pos
            return False
        if self.expected is None:
            self.expected = pos
            return False
        dx = pos[0] - self.expected[0]
        dy = pos[1] - self.expected[1]
        if (dx * dx + dy * dy) ** 0.5 >= self.threshold:
            self.tripped = True
            return True
        return False


# ------------------------------------------------------------
# Email draft dictation (draft only - never sends)
# ------------------------------------------------------------

def parse_email_draft(text):
    """'draft email to Ahmed saying ...' ->
    {to, subject, body} or None."""
    raw = _clean(text)
    m = re.match(
        r"(?:draft|write|dictate)(?: an?)? email"
        r"(?: to ([^,;:]+?))?"
        r"(?: about ([^,;:]+?))?"
        r"(?: saying| that says|:)\s*(.+)$", raw, re.I)
    if not m:
        m = re.match(
            r"email draft(?: to ([^,;:]+?))?[:\s]+(.+)$",
            raw, re.I)
        if m:
            return {"to": (m.group(1) or "").strip(),
                    "subject": "", "body": m.group(2).strip()}
        return None
    return {"to": (m.group(1) or "").strip(),
            "subject": (m.group(2) or "").strip(),
            "body": m.group(3).strip()}


def local_email_draft(draft, user_name="Isaac"):
    """Plain local draft when no brain key / brain fails."""
    to = draft.get("to") or "there"
    subject = draft.get("subject") or "Hello"
    body = draft.get("body", "").strip()
    if body and body[0].islower():
        body = body[0].upper() + body[1:]
    if body and body[-1] not in ".!?":
        body += "."
    return (f"Subject: {subject}\n\nHello {to},\n\n{body}\n\n"
            f"Best regards,\n{user_name}")


# ------------------------------------------------------------
# Routines / shortcuts store
# ------------------------------------------------------------

BUILTIN_ROUTINES = {
    "morning": "briefing then open chrome",
    "study": "open vscode then search django tutorial",
    "video": "open chrome then search youtube studio",
    "game": "fps settings for arc raiders",
}


class RoutineStore:
    """Named step lists in routines.json (local only).
    Secret-looking routines are refused, never stored."""

    def __init__(self, path=None):
        self.path = path or ROUTINES_FILE
        self.routines = dict(BUILTIN_ROUTINES)
        self._load()

    def _load(self):
        try:
            with open(self.path, encoding="utf-8") as f:
                data = json.load(f)
            if isinstance(data, dict):
                for name, steps in data.items():
                    if isinstance(steps, str) and steps.strip():
                        self.routines[str(name).lower()] = steps
        except Exception:
            pass

    def _save(self):
        custom = {k: v for k, v in self.routines.items()
                  if BUILTIN_ROUTINES.get(k) != v}
        try:
            with open(self.path, "w", encoding="utf-8") as f:
                json.dump(custom, f, ensure_ascii=False, indent=1)
            return True
        except OSError:
            return False

    def create(self, name, steps_text):
        name = _low(name)
        steps_text = _clean(steps_text)
        if not name or not steps_text:
            return False, "Name it and give me the steps."
        if looks_secret(steps_text):
            return False, "No secrets in routines. Refused."
        if len(split_steps(steps_text)) > 12:
            return False, "Max 12 steps in a routine."
        self.routines[name] = steps_text
        self._save()
        return True, f"Routine '{name}' saved: {steps_text}"

    def get(self, name):
        return self.routines.get(_low(name))

    def delete(self, name):
        name = _low(name)
        if name in BUILTIN_ROUTINES and \
                self.routines.get(name) == BUILTIN_ROUTINES[name]:
            return False, "That one is built in, it stays."
        if name not in self.routines:
            return False, f"No routine called '{name}'."
        del self.routines[name]
        self._save()
        return True, f"Routine '{name}' deleted."

    def listing(self):
        names = ", ".join(sorted(self.routines))
        return f"Routines: {names}. Say 'run routine morning'."


# ------------------------------------------------------------
# Top-level dive command parsing
# ------------------------------------------------------------

def parse_command(text, apps=(), folders=()):
    """Skydive-style commands -> dict or None (brain/local)."""
    raw = _clean(text)
    low = _low(raw)
    if not low:
        return None
    if is_stop(low):
        return {"kind": "stop"}
    correction = parse_correction(raw)
    if correction and low.split()[0].strip(",") in (
            "no", "wait", "actually", "correction", "change",
            "instead"):
        return {"kind": "correction", "task": correction}

    if low in ("watch my screen", "watch screen",
               "live watch", "start watching",
               "watch the screen", "screen watch on"):
        return {"kind": "watch_on"}
    if low in ("stop watching", "watch off", "screen watch off",
               "stop watch"):
        return {"kind": "watch_off"}
    if low in ("fast mode", "fast mode on", "go fast",
               "speed mode"):
        return {"kind": "fast_on"}
    if low in ("fast mode off", "normal speed", "slow mode"):
        return {"kind": "fast_off"}
    if low in ("draw circle", "circle this", "teach circle",
               "let me circle", "i will circle it",
               "draw a circle"):
        return {"kind": "teach_circle"}
    if low in ("type mode", "switch to typing",
               "typing mode", "i will type"):
        return {"kind": "input_mode", "mode": "type"}
    if low in ("voice mode", "switch to voice",
               "talk mode", "i will talk"):
        return {"kind": "input_mode", "mode": "voice"}

    draft = parse_email_draft(raw)
    if draft:
        return {"kind": "email_draft", "draft": draft}

    m = re.match(
        r"(?:find|watch for)(?: the)? (?:video )?frame"
        r"(?: where| when| with)?\s+(.+)", raw, re.I)
    if m or low.startswith("find the moment"):
        what = m.group(1).strip() if m else raw
        pause = bool(re.search(r"\bpause\b", low))
        what = re.sub(r"\band pause\b|\bpause\b", "", what,
                      flags=re.I).strip(" .,")
        return {"kind": "find_frame", "what": what,
                "pause": pause}

    m = re.match(
        r"(?:create|save|make) routine (?:called )?(.+?)"
        r"(?: do| to|:)\s*(.+)$", raw, re.I)
    if m:
        return {"kind": "routine_create",
                "name": m.group(1).strip(),
                "steps": m.group(2).strip()}
    m = re.match(r"run routine (.+)$", low)
    if m:
        return {"kind": "routine_run", "name": m.group(1).strip()}
    m = re.match(r"delete routine (.+)$", low)
    if m:
        return {"kind": "routine_delete",
                "name": m.group(1).strip()}
    if low in ("my routines", "list routines", "routines"):
        return {"kind": "routine_list"}
    m = re.match(r"routine (.+)$", low)
    if m:
        return {"kind": "routine_run", "name": m.group(1).strip()}

    if low in ("help me in this game", "game help",
               "what do i do in this game",
               "help me play", "how do i play this"):
        return {"kind": "game_help"}

    m = re.match(
        r"(?:agent|do this|do it on screen|on screen)[:\s]+(.+)$",
        raw, re.I)
    if m:
        return {"kind": "agent", "task": m.group(1).strip()}

    # Multi-step: 2+ deterministic/eye steps joined by then/and.
    steps = split_steps(raw)
    if len(steps) >= 2 and any(
            step_to_action(s, apps, folders) for s in steps):
        return {"kind": "agent", "task": raw}

    # Shortcut / scroll / press-keys single steps.
    action = step_to_action(raw, apps, folders)
    if action and action["name"] in ("scroll", "press_keys"):
        return {"kind": "agent", "task": raw}
    m = re.match(r"click (?:on )?(.+)$", raw, re.I)
    if m:
        return {"kind": "agent", "task": raw}
    return None


# ------------------------------------------------------------
# Agent runner (deterministic steps + vision loop)
# ------------------------------------------------------------

class AgentRunner:
    """Runs an approved task. All side effects injected:

    execute(action) -> (ok, message)
    confirm(text) -> bool          (blocking Yes/No)
    say(text)                      (bubble/voice progress)
    screenshot() -> (b64, size, fingerprint)
    brain_step(task, b64, history) -> agent action dict
    stopped() -> bool              (Esc/takeover/correction)
    agent_moved(pos)               (takeover detector feed)
    """

    def __init__(self, execute, confirm, say, screenshot=None,
                 brain_step=None, stopped=None,
                 agent_moved=None, max_steps=12,
                 step_delay=0.4, sleep=time.sleep):
        self.execute = execute
        self.confirm = confirm
        self.say = say
        self.screenshot = screenshot
        self.brain_step = brain_step
        self.stopped = stopped or (lambda: False)
        self.agent_moved = agent_moved or (lambda pos: None)
        self.max_steps = max(1, min(20, int(max_steps)))
        self.step_delay = max(0.0, float(step_delay))
        self.sleep = sleep
        self.history = []

    def _run_action(self, action, approved_plan=True):
        """One action with the extra-Yes wall. Returns
        (ok, message)."""
        risk, extra, reason = classify_step(action)
        if risk == actions.REFUSED:
            return False, f"Refused: {reason or 'not allowed'}."
        if extra:
            label = action.get("label", "that")
            if not self.confirm(
                    f"Extra check: click '{label}'?\n"
                    "This can send/delete. Your Yes only."):
                return False, f"Skipped '{label}'. Nothing sent."
        if action.get("name") == "wait":
            self.sleep(action.get("seconds", 1))
            return True, "Waited."
        if action.get("name") in ("click_at", "move_mouse"):
            self.agent_moved((action.get("x"), action.get("y")))
        ok, msg = self.execute(action)
        self.history.append(
            f"{actions.describe_action(action)} -> {msg}")
        return ok, msg

    def run_steps(self, task, steps):
        """Deterministic steps; eye steps drop into the
        vision loop for that step's text."""
        done = 0
        for i, step in enumerate(steps, 1):
            if self.stopped():
                return False, "Stopped. Your call, always."
            self.say(f"Step {i}/{len(steps)}: {step['text']}")
            if step["action"] is None:
                ok, msg = self.run_vision_loop(step["text"])
            else:
                ok, msg = self._run_action(step["action"])
            if not ok:
                return False, msg
            done += 1
            if self.step_delay:
                self.sleep(self.step_delay)
        return True, f"Done. {done} step(s) finished."

    def run_vision_loop(self, task):
        """Screenshot -> Gemini step -> act -> diff-verify.
        Fast loop: small screenshots (caller), LOW thinking
        (brain), unchanged screen twice = stuck, stop honest."""
        if not self.screenshot or not self.brain_step:
            return False, ("I need eyes + brain for that: "
                           "Pillow + Gemini key in config.py.")
        last_fp = None
        stuck = 0
        for step_no in range(1, self.max_steps + 1):
            if self.stopped():
                return False, "Stopped. Your call, always."
            b64, size, fp = self.screenshot()
            if not b64:
                return False, "I can't grab the screen. Pillow?"
            if last_fp is not None and diff_ratio(last_fp, fp) < 0.004:
                stuck += 1
                if stuck >= 2:
                    return False, ("Screen didn't change twice. "
                                   "I stopped - tell me the "
                                   "next move or circle it.")
            else:
                stuck = 0
            last_fp = fp
            decision = self.brain_step(task, b64, self.history)
            if self.stopped():
                return False, "Stopped. Your call, always."
            kind = str(decision.get("type", "")).lower()
            reply = str(decision.get("reply") or "").strip()
            if kind == "done":
                return True, reply or "Done."
            if kind == "ask":
                return False, reply or "I need your call here."
            action = agent_action_to_action(decision, size)
            if action is None:
                return False, (reply or
                               "I couldn't plan a safe step.")
            if reply:
                self.say(reply)
            ok, msg = self._run_action(action)
            if not ok:
                return False, msg
            if self.step_delay:
                self.sleep(self.step_delay)
        return False, (f"Hit my {self.max_steps}-step limit. "
                       "Say 'continue' or circle the spot.")


def agent_action_to_action(decision, screen_size):
    """Brain agent JSON -> actions.py dict (sanitised).
    Coordinates arrive 0-1000, leave as real pixels."""
    if not isinstance(decision, dict):
        return None
    kind = str(decision.get("type", "")).lower()
    label = _clean(decision.get("label", ""))[:80]
    if kind in ("click", "move"):
        try:
            x1000 = max(0, min(1000, int(decision["x"])))
            y1000 = max(0, min(1000, int(decision["y"])))
        except (KeyError, TypeError, ValueError):
            return None
        if screen_size:
            w, h = screen_size
            x = min(int(x1000 / 1000 * w), w - 1)
            y = min(int(y1000 / 1000 * h), h - 1)
        else:
            x, y = x1000, y1000
        name = "click_at" if kind == "click" else "move_mouse"
        return {"name": name, "x": x, "y": y,
                "label": label or "that spot"}
    if kind == "type":
        text = str(decision.get("text", ""))[:2000]
        if not text or looks_secret(text):
            return None
        return {"name": "type_text", "text": text}
    if kind == "scroll":
        direction = ("up" if str(decision.get(
            "direction", "down")).lower() == "up" else "down")
        try:
            amount = int(decision.get("amount", 5))
        except (TypeError, ValueError):
            amount = 5
        return {"name": "scroll", "direction": direction,
                "amount": max(1, min(30, amount))}
    if kind == "press":
        keys = decision.get("keys")
        if isinstance(keys, str):
            keys = parse_keys(keys)
        if isinstance(keys, list):
            keys = parse_keys(" ".join(map(str, keys)))
        if keys:
            return {"name": "press_keys", "keys": keys}
        return None
    if kind == "open_app":
        app = _low(decision.get("app", ""))
        if app:
            return {"name": "open_app", "app": app}
        return None
    if kind == "search":
        query = _clean(decision.get("query", ""))
        if query:
            return {"name": "web_search", "query": query}
        return None
    if kind == "wait":
        try:
            seconds = float(decision.get("seconds", 1))
        except (TypeError, ValueError):
            seconds = 1.0
        return {"name": "wait",
                "seconds": max(0.2, min(10.0, seconds))}
    return None
