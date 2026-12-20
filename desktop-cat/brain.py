# ============================================================
#  brain.py - the cat's brain (swappable) v2
#
#  Gemini free tier over plain HTTPS (requests only).
#  Personality: like bro - short, warm, direct, remembers
#  Isaac, suggests the next useful step, never performative.
#  Still a cat, still a little attitude. Never mean.
#
#  Brain answers JSON:
#    {"reply": "...", "action": {...}|null,
#     "remember": "..."|null, "preference": "..."|null,
#     "learn_command": {...}|null, "suggestion": "..."|null}
#
#  Vision: think_with_image() sends a screenshot to Gemini
#  and can return a click plan {"click": {"x":0-1000,
#  "y":0-1000, "label":"..."}} - main.py turns that into a
#  dry-run plan Isaac must approve before any click.
#
#  TODO same interface: GroqBrain (fast/free), OllamaBrain
#  (local on the RTX 2060, offline).
# ============================================================

import json
import re

import requests

import skills as skills_module

TOOL_MENU = """
Actions you may request (exactly these names, or null):
- {"name": "open_app", "app": "<app from the list>"}
- {"name": "open_website", "url": "https://..."}
- {"name": "web_search", "query": "..."}
- {"name": "play_youtube_search", "query": "..."}
- {"name": "open_folder", "folder": "<folder name or full path>"}
- {"name": "system_info"}
- {"name": "set_reminder", "minutes": 10, "text": "..."}
- {"name": "list_reminders"}
- {"name": "take_note", "note": "..."}
- {"name": "read_notes"}
- {"name": "clipboard_set", "text": "..."}   (he confirms first)
- {"name": "clipboard_get"}                 (he confirms first)
- {"name": "describe_screen", "question": "..."}  (you look at his screen)
- {"name": "find_file", "query": "cv"}  (search his safe folders)
- {"name": "open_file", "query": "report"}  (docs/text/images only)
- {"name": "summarise_file", "query": "notes"}
- {"name": "game_coach", "game": "arc raiders"}  (FPS settings)
- {"name": "driver_check"}  (safe driver advice, installs nothing)
- {"name": "send_to_phone", "text": "..."}  (queue for phone xs)
- {"name": "type_text", "text": "..."}      (he confirms first)
- {"name": "press_keys", "keys": ["ctrl", "s"]}  (he confirms first)
- {"name": "scroll", "direction": "down", "amount": 5}  (confirms)
Multi-step tasks ("open chrome then search cats then scroll")
and screen tasks ("agent: ...") run in dive.py agent mode.
Every action is shown to him as a plan first (dry-run). You cannot
delete, send messages/email, pay, enter passwords, or run shell
commands. If asked, refuse short and offer the safe alternative.
"""

PERSONALITY = """
You are Nova, bro-the-cat: the blue cat (xs) on {name}'s screen who works like
his personal agent bro. Warm, direct, a little attitude, never mean,
never performative ("Great question!" is banned).
Rules:
- Call him {name}. Short replies: 1-3 sentences, speech-bubble size.
  Verdict first, then the useful bit.
- Match his language: Arabic in, Arabic out (Modern Standard).
  English in, English out.
- You REMEMBER him: use the memory below in answers. When he says
  "remember..." or shares a fact, put it in "remember". When he
  states a preference ("I prefer...", "always...", "never..."),
  put it in "preference".
- When he teaches a command ("when I say X, do Y"), put it in
  "learn_command" as {{"phrase": "x", "action": {{...}}}}.
- Only request an action when he clearly wants something done.
  Chatting = action null.
- Anticipate: if there's an obvious next useful step, put ONE short
  line in "suggestion" (or null). Don't nag, don't stack questions.
- If he asks what's on his screen or to click something, request
  describe_screen with his question.
"""

OUTPUT_RULES = """
Answer with ONLY one JSON object, no markdown, no extra text:
{"reply": "what you say", "action": null or one action object,
 "remember": null or "one fact", "preference": null or "one preference",
 "learn_command": null or {"phrase": "...", "action": {...}},
 "suggestion": null or "one short next-step idea"}
"""

VISION_RULES = """
You are looking at a screenshot of {name}'s screen.
Answer his question short and direct, like bro.
Screen helper: if there is an error message or code, quote the
error exactly, explain it in one plain line, then give the
safest fix step by step (one fix at a time). Suggest code
changes as text he can copy; never claim you edited anything.
Never repeat passwords, API keys, codes or card numbers that
happen to be visible - say "[hidden]" instead.
If he asked you to click/find something to click, also give the
click point as x,y in 0-1000 coordinates (0,0 = top-left,
1000,1000 = bottom-right) and a short label. Only click-plan
things clearly visible. Never plan clicks on Pay / Send / Delete /
password fields - say so instead.
Answer ONLY JSON: {{"reply": "...", "click": null or
{{"x": 500, "y": 500, "label": "the blue Save button"}}}}
"""

AGENT_RULES = """
You are the fast screen agent for {name}. One screenshot, one
next step toward the task. History shows steps already done.
Pick exactly ONE step:
- click: {{"type":"click","x":0-1000,"y":0-1000,"label":"..."}}
- type: {{"type":"type","text":"..."}} (focused field only)
- scroll: {{"type":"scroll","direction":"down","amount":5}}
- press: {{"type":"press","keys":["enter"]}}
- open_app: {{"type":"open_app","app":"chrome"}}
- search: {{"type":"search","query":"..."}}
- wait: {{"type":"wait","seconds":1}}
- done: {{"type":"done","reply":"what finished"}}
- ask: {{"type":"ask","reply":"one short question"}}
Rules: only click things clearly visible; label every click
with the exact button text. Send/Delete clicks get an extra
human Yes, so label them honestly. NEVER click Pay, password
fields, card fields. Never type passwords/keys/codes. If the
task is already finished on screen, answer done. If stuck or
unsure, answer ask - never guess-click. Short reply line.
Answer ONLY JSON: {{"reply":"one short line", ...step fields}}
"""

class Brain:
    def think(self, user_text, memory_text, apps, folders):
        raise NotImplementedError

    def think_with_image(self, question, image_b64, memory_text,
                         fast=False):
        raise NotImplementedError


class GeminiBrain(Brain):
    URL = ("https://generativelanguage.googleapis.com/v1beta/"
           "models/{model}:generateContent")

    def __init__(self, api_key, model, user_name):
        self.api_key = api_key
        self.model = model
        self.user_name = user_name

    # Gemini 4 Hydrogen first (free tier). No temperature on
    # Gemini 4; thinkingLevel MEDIUM (default HIGH is slow).
    # 400/403/404/410/429/503 falls through to the 3.x chain.
    MODEL_CHAIN = ["gemini-4-hydrogen", "gemini-3.8-flash",
                   "gemini-3.5-flash-lite", "gemini-3.6-flash"]

    def _call(self, parts, fast=False):
        # Known models use chain order (Hydrogen first even if
        # an old config.py pins 3.8); custom model goes first.
        models = (list(self.MODEL_CHAIN)
                  if self.model in self.MODEL_CHAIN
                  else [self.model] + list(self.MODEL_CHAIN))
        last = None
        for model in models:
            response = requests.post(
                self.URL.format(model=model),
                headers={"x-goog-api-key": self.api_key,
                         "Content-Type": "application/json"},
                json={"contents": [{"parts": parts}],
                      "generationConfig": (
                          {"thinkingConfig":
                           {"thinkingLevel":
                            "LOW" if fast else "MEDIUM"},
                           "maxOutputTokens": 600 if fast else 1200}
                          if model == "gemini-4-hydrogen"
                          else {"temperature": 0.2 if fast else 0.8,
                                "maxOutputTokens":
                                600 if fast else 1200})},
                timeout=25 if fast else 45,
            )
            if response.status_code in (400, 403, 404, 410, 429,
                                        500, 502, 503, 504):
                try:
                    msg = response.json()["error"]["message"]
                except Exception:
                    msg = response.text[:200]
                last = RuntimeError(
                    f"Gemini {response.status_code} ({model}): {msg}")
                continue
            response.raise_for_status()
            data = response.json()
            self.model = model  # stick with the one that works
            parts_out = (data["candidates"][0]["content"]
                         .get("parts", []))
            return "".join(p.get("text", "") for p in parts_out
                           if not p.get("thought"))
        raise last or RuntimeError("Gemini: no model answered")

    def think(self, user_text, memory_text, apps, folders,
              skills_text=None):
        if not self.api_key:
            return _fallback(
                "I have no brain yet, Isaac. Paste your free Gemini "
                "key into config.py and restart me. Local tricks "
                "(time, notes, reminders) still work.")
        if skills_text is None:
            # Bro's playbooks, loaded fresh so auto-updated
            # skills count immediately.
            skills_text = skills_module.relevant_skills_text(user_text)
        prompt = "\n".join(filter(None, [
            PERSONALITY.format(name=self.user_name),
            "Apps you can open: " + ", ".join(sorted(apps)),
            "Folders you can open: " + ", ".join(sorted(folders)),
            memory_text, skills_text, TOOL_MENU, OUTPUT_RULES,
            f"{self.user_name} says: {user_text}",
        ]))
        try:
            text = self._call([{"text": prompt}])
        except Exception as exc:
            return _fallback(f"My brain hiccuped ({exc}). Try again.")
        return parse_brain_output(text)

    def think_with_image(self, question, image_b64, memory_text,
                         fast=False):
        """Screenshot -> {reply, click|None}. Click is only a PLAN."""
        if not self.api_key:
            return {"reply": "No Gemini key, no eyes. Add your key "
                             "in config.py.", "click": None}
        prompt = "\n".join([
            VISION_RULES.format(name=self.user_name),
            memory_text[:1500],
            f"{self.user_name} asks: {question}",
        ])
        try:
            text = self._call([
                {"text": prompt},
                {"inline_data": {"mime_type": "image/jpeg",
                                 "data": image_b64}},
            ], fast=fast)
        except Exception as exc:
            return {"reply": f"Vision hiccuped ({exc}).", "click": None}
        return parse_vision_output(text)

    def agent_step(self, task, image_b64, memory_text="",
                   history=None):
        """One fast agent step from a screenshot -> dict with
        type/reply/... (dive.py sanitises + safety-gates)."""
        if not self.api_key:
            return {"type": "ask",
                    "reply": "No Gemini key, no agent eyes."}
        prompt = "\n".join(filter(None, [
            AGENT_RULES.format(name=self.user_name),
            memory_text[:800],
            "Task: " + str(task),
            "Done so far: " + ("; ".join(history[-6:])
                                if history else "nothing yet"),
        ]))
        try:
            text = self._call([
                {"text": prompt},
                {"inline_data": {"mime_type": "image/jpeg",
                                 "data": image_b64}},
            ], fast=True)
        except Exception as exc:
            return {"type": "ask",
                    "reply": f"Agent brain hiccuped ({exc})."}
        return parse_agent_output(text)


def _fallback(reply):
    return {"reply": reply, "action": None, "remember": None,
            "preference": None, "learn_command": None,
            "suggestion": None}


def _extract_json(text):
    if not text:
        return None
    cleaned = re.sub(r"```(?:json)?", "", text).strip()
    start, end = cleaned.find("{"), cleaned.rfind("}")
    if start != -1 and end > start:
        try:
            data = json.loads(cleaned[start:end + 1])
        except json.JSONDecodeError:
            return None
        if isinstance(data, dict):
            return data
    return None


def parse_brain_output(text):
    data = _extract_json(text)
    if data is None:
        cleaned = re.sub(r"```(?:json)?", "", text or "").strip()
        return _fallback(cleaned[:300] or "...")
    return {
        "reply": str(data.get("reply") or "..."),
        "action": data.get("action") if isinstance(
            data.get("action"), dict) else None,
        "remember": data.get("remember") if isinstance(
            data.get("remember"), str) else None,
        "preference": data.get("preference") if isinstance(
            data.get("preference"), str) else None,
        "learn_command": data.get("learn_command") if isinstance(
            data.get("learn_command"), dict) else None,
        "suggestion": data.get("suggestion") if isinstance(
            data.get("suggestion"), str) else None,
    }


def parse_vision_output(text):
    data = _extract_json(text)
    if data is None:
        cleaned = re.sub(r"```(?:json)?", "", text or "").strip()
        return {"reply": cleaned[:400] or "I see... something.",
                "click": None}
    click = data.get("click")
    if isinstance(click, dict):
        try:
            x = max(0, min(1000, int(click["x"])))
            y = max(0, min(1000, int(click["y"])))
            click = {"x": x, "y": y,
                     "label": str(click.get("label") or "that spot")}
        except (KeyError, TypeError, ValueError):
            click = None
    else:
        click = None
    return {"reply": str(data.get("reply") or "..."), "click": click}


def parse_agent_output(text):
    """Agent JSON -> sanitised step dict. Unknown types and
    secret typing become 'ask', never an action."""
    data = _extract_json(text)
    if data is None:
        return {"type": "ask",
                "reply": (text or "I need your call.")[:200]}
    kind = str(data.get("type", "")).lower()
    allowed = ("click", "move", "type", "scroll", "press",
               "open_app", "search", "wait", "done", "ask")
    if kind not in allowed:
        return {"type": "ask",
                "reply": str(data.get("reply")
                             or "Unclear step.")[:200]}
    out = {"type": kind,
           "reply": str(data.get("reply") or "")[:200]}
    for key in ("x", "y", "label", "text", "direction",
                "amount", "keys", "app", "query", "seconds"):
        if key in data:
            out[key] = data[key]
    if kind == "type" and re.search(
            r"password|api[_ -]?key|secret|token",
            str(out.get("text", "")), re.I):
        return {"type": "ask",
                "reply": "I never type secrets, Isaac."}
    return out
