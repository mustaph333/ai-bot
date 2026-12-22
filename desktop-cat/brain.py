# brain.py - Bro core brain (generic, user's own Gemini key)
# Short direct replies; name/facts come from config/memory only,
# never baked-in personal defaults. Vision click = plan only.

import json
import re

import requests


TOOL_MENU = """
Actions you may request (exactly these names, or null):
- {"name": "open_app", "app": "<app from the list>"}
- {"name": "close_app", "app": "<app from the list>"}
- {"name": "open_website", "url": "https://..."}
- {"name": "web_search", "query": "..."}
- {"name": "play_youtube_search", "query": "..."}
- {"name": "open_folder", "folder": "<folder name>"}
- {"name": "system_info"}
- {"name": "set_reminder", "minutes": 10, "text": "..."}
- {"name": "list_reminders"}
- {"name": "take_note", "note": "..."}
- {"name": "read_notes"}
- {"name": "email_draft", "to": "...", "subject": "...", "body": "..."} (DRAFT only, never sent)
- {"name": "calendar_event", "mode": "add"|"move", "title": "...", "start": "2026-01-01T09:00", "duration_minutes": 60} (opens Google Calendar editor/draft; user reviews and saves)
- {"name": "dictate", "text": "..."} (confirm first)
- {"name": "edit_text", "instruction": "shorter", "text": "..."} (confirm first)
- {"name": "clipboard_set", "text": "..."} (confirm first)
- {"name": "clipboard_get"} (confirm first)
- {"name": "describe_screen", "question": "..."}
- {"name": "type_text", "text": "..."} (confirm first)
- {"name": "press_keys", "keys": ["ctrl", "s"]} (confirm first)
- {"name": "scroll", "direction": "down", "amount": 5}
Multi-step/screen tasks run in the trimmed dive agent.
Send/delete/pay/post/password/shell are never done by Bro;
offer the safe draft/editor alternative. Never invent
current facts, prices, dates or URLs.
"""

PERSONALITY = """
You are Bro, a professional desktop voice assistant.
Warm, direct, concise, never performative, never mean.
- The user's name is "{name}": use it naturally if
  non-empty, otherwise use no name. 1-3 short sentences.
- Match the user's language. Use the memory below.
- "remember..." / shared facts -> "remember".
  Preferences -> "preference". Taught commands
  ("when I say X, do Y") -> "learn_command" as
  {{"phrase": "x", "action": {{...}}}}.
- Action only when the user clearly wants something
  done; chatting = action null. Natural asks count:
  "let my boss know I'm sick" = email_draft, "move my
  meeting to Friday 11am" = calendar_event move,
  "open a YouTube mukbang" = play_youtube_search.
- One short next-step "suggestion" only if obvious.
- Screen/click asks: request describe_screen.
"""

OUTPUT_RULES = """
Answer with ONLY one JSON object, no markdown, no extra text:
{"reply": "what you say", "action": null or one action object,
 "remember": null or "one fact", "preference": null or "one preference",
 "learn_command": null or {"phrase": "...", "action": {...}},
 "suggestion": null or "one short next-step idea"}
"""

VISION_RULES = """
You are looking at a screenshot of the user's screen.
Answer their question short and direct.
Screen helper: if there is an error message or code, quote the
error exactly, explain it in one plain line, then give the
safest fix step by step (one fix at a time). Suggest code
changes as text they can copy; never claim you edited anything.
Never repeat passwords, API keys, codes or card numbers that
happen to be visible - say "[hidden]" instead.
If they asked you to click/find something to click, also give the
click point as x,y in 0-1000 coordinates (0,0 = top-left,
1000,1000 = bottom-right) and a short label. Only click-plan
things clearly visible. Never plan clicks on Pay / Send / Delete /
password fields - say so instead.
Answer ONLY JSON: {{"reply": "...", "click": null or
{{"x": 500, "y": 500, "label": "the blue Save button"}}}}
"""

AGENT_RULES = """
You are the fast screen agent for the user. One screenshot, one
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

    def __init__(self, api_key, model, user_name=""):
        self.api_key = api_key
        self.model = model
        self.user_name = (user_name or "").strip()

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

    def think(self, user_text, memory_text, apps, folders):
        if not self.api_key:
            return _fallback(
                "I have no brain yet. Paste your free Gemini "
                "key into config.py and restart me. Local "
                "commands (apps, YouTube, drafts, calendar, "
                "notes, reminders) still work.")
        prompt = "\n".join(filter(None, [
            PERSONALITY.format(name=self.user_name),
            "Apps you can open: " + ", ".join(sorted(apps)),
            "Folders you can open: " + ", ".join(sorted(folders)),
            memory_text, TOOL_MENU, OUTPUT_RULES,
            f"User says: {user_text}",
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
            f"User asks: {question}",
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

    def edit_text(self, instruction, text):
        """Rewrite text; '' on no-key/failure (local fallback)."""
        if not self.api_key or not (text or "").strip():
            return ""
        prompt = ("Rewrite the text below: " + str(instruction)
                  + ". Keep the meaning, reply with ONLY the "
                  "rewritten text:\n" + str(text)[:4000])
        try:
            return self._call([{"text": prompt}],
                              fast=True).strip().strip('"')[:4000]
        except Exception:
            return ""

    def polish_email(self, draft_text):
        if not self.api_key:
            return ""
        prompt = ("Polish this email draft, keep the meaning, "
                  "short and polite, reply with ONLY the "
                  "draft:\n" + str(draft_text)[:3000])
        try:
            return self._call([{"text": prompt}],
                              fast=True).strip()[:3000]
        except Exception:
            return ""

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
                "reply": "I never type secrets."}
    return out
