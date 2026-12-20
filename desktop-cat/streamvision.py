# ============================================================
#  streamvision.py - streaming vision (v3.2)
#
#  Isaac: "i want streaming vision". Two engines, one face:
#
#  1) Gemini Live API (preferred when it works): one stateful
#     WebSocket, screen JPEG frames at up to 1 fps, mic audio
#     16 kHz PCM in, voice 24 kHz PCM out, proactive video
#     (model speaks when the scene changes), native barge-in
#     (talk over him and he stops). Model gemini-4-live,
#     fallback gemini-3.8-live. Free tier covers the Live
#     endpoint (65k tokens/min); a frame is ~264 tokens at
#     low media resolution, so diff-gating keeps us far
#     under it. Needs the optional google-genai SDK:
#         pip install google-genai
#     Video sessions cap ~2 min per connection upstream, so
#     the streamer reconnects quietly inside the quota.
#
#  2) Fast frame loop (fallback, always available): capture
#     ~2x/sec locally, fingerprint-diff, and only call the
#     normal Gemini vision/agent API when the screen really
#     changed (plus a slow heartbeat). Seconds per step, not
#     real-time - honest Skydive gap, zero extra installs.
#
#  Safety/privacy walls (both engines):
#  - OFF until Isaac says "streaming vision" (or menu).
#  - Privacy pause: "privacy pause" / "eyes off" stops all
#    capture + mic at once and closes the Live session.
#    Game mode auto-pauses. Bubble always shows streaming.
#  - Quota guard: frames/min, calls/session and session
#    minutes caps; hitting one pauses and says why.
#  - Agent acts only with an upfront Yes for the task, and
#    Send/Delete-style clicks still need their extra Yes
#    (dive.classify_step in main). Pay/password/shell
#    refused. Esc / "stop" / correction interrupts at once.
#  - Never repeat passwords/codes visible on screen.
#  Pure logic (gate/quota/parse) lives here for tests.
# ============================================================

import base64
import json
import re
import threading
import time

LIVE_MODELS = ("gemini-4-live", "gemini-3.8-live")
FRAME_TOKENS_EST = 264        # low media resolution, per frame
FREE_TPM = 65000              # free-tier Live tokens/minute

STREAM_ON = {
    "streaming vision", "stream vision", "live vision",
    "stream my screen", "start streaming", "stream on",
    "streaming on", "live stream my screen",
    "watch live", "streaming",
}
STREAM_OFF = {
    "stop streaming", "stream off", "streaming off",
    "stop stream", "live vision off", "streaming vision off",
}
STREAM_PAUSE = {
    "privacy pause", "pause streaming", "pause stream",
    "eyes off", "dont look", "don't look", "stop looking",
    "privacy mode", "pause vision",
}
STREAM_RESUME = {
    "resume streaming", "resume stream", "eyes on",
    "look again", "privacy off", "unpause streaming",
}
STREAM_STATUS = {
    "streaming status", "stream status", "vision status",
    "are you watching", "are you streaming",
}


def _clean(text):
    return re.sub(r"\s+", " ", str(text or "")).strip()


def _low(text):
    return _clean(text).lower().strip(" .,!?")


def parse_stream_command(text):
    """Streaming-vision phrases -> dict or None.

    "streaming vision" / "stream and find the save button" /
    "privacy pause" / "resume streaming" / "stream status".
    Plain chat about streaming stays chat (exact phrases or
    the explicit "stream and ..." task form only)."""
    raw = _clean(text)
    low = _low(raw)
    if not low:
        return None
    if low in STREAM_ON:
        return {"kind": "stream_on", "task": ""}
    if low in STREAM_OFF:
        return {"kind": "stream_off"}
    if low in STREAM_PAUSE:
        return {"kind": "stream_pause"}
    if low in STREAM_RESUME:
        return {"kind": "stream_resume"}
    if low in STREAM_STATUS:
        return {"kind": "stream_status"}
    m = re.match(
        r"(?:streaming vision|stream|live vision)"
        r"(?: and| to)?[:\s]+(.+)$", raw, re.I)
    if m:
        task = m.group(1).strip(" .,")
        # "stream on/off/pause..." already handled above;
        # a one-word tail is not a task.
        if len(task.split()) >= 2 and _low(task) not in (
                "my screen", "the screen", "vision"):
            return {"kind": "stream_on", "task": task}
        if _low(task) in ("my screen", "the screen"):
            return {"kind": "stream_on", "task": ""}
    return None


def diff_ratio(prev, cur):
    """Fraction of fingerprint bytes that changed (0..1)."""
    if not prev or not cur or len(prev) != len(cur):
        return 1.0
    changed = sum(1 for a, b in zip(prev, cur)
                  if abs(a - b) > 12)
    return changed / len(prev)


class FrameGate:
    """Decides which captured frames are worth sending.

    Send on: first frame, real change (>= threshold), or a
    slow heartbeat (so the model never stares at a stale
    screen). Never send faster than min_interval (Live caps
    at 1 fps). Everything else is skipped locally - that is
    the quota saver."""

    def __init__(self, threshold=0.02, heartbeat_seconds=15.0,
                 min_interval=1.0):
        self.threshold = max(0.001, float(threshold))
        self.heartbeat = max(2.0, float(heartbeat_seconds))
        self.min_interval = max(0.2, float(min_interval))
        self._last_fp = None
        self._last_sent_at = None
        self.sent = 0
        self.skipped = 0

    def should_send(self, fingerprint, now=None):
        """-> (send: bool, reason: str)"""
        now = time.monotonic() if now is None else now
        if fingerprint is None:
            self.skipped += 1
            return False, "no frame"
        if self._last_sent_at is not None and \
                now - self._last_sent_at < self.min_interval:
            self.skipped += 1
            return False, "too soon"
        if self._last_fp is None:
            return self._send(fingerprint, now, "first frame")
        ratio = diff_ratio(self._last_fp, fingerprint)
        if ratio >= self.threshold:
            return self._send(fingerprint, now,
                              f"changed {ratio:.0%}")
        if now - self._last_sent_at >= self.heartbeat:
            return self._send(fingerprint, now, "heartbeat")
        self.skipped += 1
        return False, "unchanged"

    def _send(self, fingerprint, now, reason):
        self._last_fp = fingerprint
        self._last_sent_at = now
        self.sent += 1
        return True, reason


class QuotaGuard:
    """Hard caps so streaming can never eat the free quota.

    frames_per_min: rolling 60s window of sent frames.
    max_calls: vision/agent API calls per session (loop mode;
               Live frames count as calls too, same budget).
    max_minutes: whole-session wall clock cap.
    check() -> (ok, reason); record() after each send/call.
    """

    def __init__(self, frames_per_min=30, max_calls=180,
                 max_minutes=10.0, now_fn=time.monotonic):
        self.frames_per_min = max(1, int(frames_per_min))
        self.max_calls = max(1, int(max_calls))
        self.max_minutes = max(0.5, float(max_minutes))
        self._now = now_fn
        self._started = self._now()
        self._send_times = []
        self.calls = 0

    def check(self):
        now = self._now()
        if now - self._started > self.max_minutes * 60:
            return False, (f"session cap {self.max_minutes:g} "
                           "min reached")
        if self.calls >= self.max_calls:
            return False, f"call cap {self.max_calls} reached"
        self._send_times = [t for t in self._send_times
                            if now - t < 60]
        if len(self._send_times) >= self.frames_per_min:
            return False, (f"frame cap {self.frames_per_min}/"
                           "min reached - slowing down")
        return True, ""

    def record(self):
        self._send_times.append(self._now())
        self.calls += 1

    def tokens_estimate(self):
        return self.calls * FRAME_TOKENS_EST

    def status(self):
        mins = (self._now() - self._started) / 60
        return (f"{self.calls} frames/calls, "
                f"~{self.tokens_estimate()} frame tokens, "
                f"{mins:.1f}/{self.max_minutes:g} min")


class StreamState:
    """What main shows in the bubble / status answer."""

    def __init__(self):
        self.mode = "off"      # off | live | loop | paused
        self.task = ""
        self.detail = ""
        self.started_at = None

    def status_text(self, quota=None, gate=None):
        if self.mode == "off":
            return ("Streaming vision is off. Say 'streaming "
                    "vision' and I'll watch live.")
        bits = [f"Streaming vision: {self.mode}"]
        if self.task:
            bits.append(f"task: {self.task}")
        if self.detail:
            bits.append(self.detail)
        if gate is not None:
            bits.append(f"{gate.sent} frames sent, "
                        f"{gate.skipped} skipped unchanged")
        if quota is not None:
            bits.append(quota.status())
        bits.append("Say 'privacy pause' or 'stop streaming'.")
        return ". ".join(bits)


# ------------------------------------------------------------
# Live transcript -> agent action (pure, tested)
# ------------------------------------------------------------

_ACTION_RE = re.compile(r"ACTION:\s*(\{.*\})", re.S)


def parse_action_from_transcript(text):
    """Model transcript may end with ACTION: {json step}.
    Returns the step dict (brain.agent_step shape) or None.
    Secret-typing steps are dropped here too."""
    if not text:
        return None
    m = _ACTION_RE.search(str(text))
    if not m:
        return None
    blob = m.group(1)
    # Trim to the balanced first JSON object.
    depth = 0
    end = None
    for i, ch in enumerate(blob):
        if ch == "{":
            depth += 1
        elif ch == "}":
            depth -= 1
            if depth == 0:
                end = i + 1
                break
    if end is None:
        return None
    try:
        data = json.loads(blob[:end])
    except (json.JSONDecodeError, ValueError):
        return None
    if not isinstance(data, dict):
        return None
    kind = str(data.get("type", "")).lower()
    if kind not in ("click", "move", "type", "scroll",
                    "press", "open_app", "search", "wait",
                    "done", "ask"):
        return None
    if kind == "type" and re.search(
            r"password|api[_ -]?key|secret|token",
            str(data.get("text", "")), re.I):
        return None
    data["type"] = kind
    return data


def strip_action_line(text):
    """Transcript without the ACTION payload (for bubble)."""
    return _ACTION_RE.sub("", str(text or "")).strip()


def live_system_instruction(user_name, task=""):
    base = (
        f"You are Nova, {user_name}'s blue cat (xs), watching "
        "his PC screen as a live frame stream. Speak short, "
        "warm, direct, like bro. Only speak when something "
        "important changed or he talks to you; silence is "
        "fine. Never repeat passwords, codes, keys or card "
        "numbers visible on screen - say [hidden]. "
        "He can interrupt you any time; stop and listen.")
    if task:
        base += (
            f" TASK: {task}. Work it step by step while "
            "watching. After each short spoken line, end with "
            "exactly one machine line: ACTION: {\"type\":"
            "\"click\",\"x\":0-1000,\"y\":0-1000,\"label\":"
            "\"exact button text\"} - or type/scroll/press/"
            "open_app/search/wait/done/ask with the same "
            "fields. One ACTION per turn, only for things "
            "clearly visible. Never ACTION Pay, password "
            "fields, or typing secrets. Send/Delete labels "
            "must be honest - he confirms those himself. "
            "When finished: ACTION: {\"type\":\"done\","
            "\"reply\":\"what finished\"}.")
    return base


def live_available(api_key):
    """(ok, reason): can we even try the Live API?"""
    if not api_key:
        return False, "no Gemini key in config.py"
    try:
        import google.genai  # noqa: F401
    except Exception:
        return False, ("google-genai not installed "
                       "(pip install google-genai)")
    return True, ""


# ------------------------------------------------------------
# Gemini Live streamer (optional SDK; main falls back to
# the fast frame loop on any failure here)
# ------------------------------------------------------------

class SessionRotate(Exception):
    """Upstream session cap hit: reconnect, same model."""


class LiveStreamer:
    """Blocking Live session loop; run in a thread.

    Callbacks (all injected, main owns safety):
      grab_frame() -> (jpeg_bytes, size, fingerprint)|None
      on_text(text)          transcript line for the bubble
      on_action(step, size)  parsed ACTION step to execute
      should_stop() -> bool  Esc/stop/privacy/game pause
      log(text)
    Mic in + voice out use sounddevice when available;
    without it the session is frames+text only and Isaac
    interrupts by voice through the normal wake listener.
    """

    def __init__(self, api_key, user_name, task="",
                 grab_frame=None, on_text=None, on_action=None,
                 should_stop=None, log=None, gate=None,
                 quota=None, mic=True, fps=1.0):
        self.api_key = api_key
        self.user_name = user_name
        self.task = task
        self.grab_frame = grab_frame
        self.on_text = on_text or (lambda t: None)
        self.on_action = on_action or (lambda s, size: None)
        self.should_stop = should_stop or (lambda: False)
        self.log = log or (lambda t: None)
        self.gate = gate or FrameGate(min_interval=1.0)
        self.quota = quota or QuotaGuard()
        self.mic = bool(mic)
        self.fps = max(0.2, min(1.0, float(fps)))  # Live cap
        self._audio_out = None
        self._play_queue = []
        self._play_lock = threading.Lock()

    # -- audio out: 24 kHz PCM via sounddevice, barge-in
    #    clears the queue the moment he talks over xs.
    def _play_pcm(self, data):
        try:
            import sounddevice as sd
        except Exception:
            return
        with self._play_lock:
            self._play_queue.append(data)
            if self._audio_out is not None:
                return
            stream = sd.RawOutputStream(
                samplerate=24000, channels=1, dtype="int16")
            stream.start()
            self._audio_out = stream

        def _drain():
            while True:
                with self._play_lock:
                    if not self._play_queue:
                        stream, self._audio_out = \
                            self._audio_out, None
                        break
                    chunk = self._play_queue.pop(0)
                try:
                    stream.write(chunk)
                except Exception:
                    break
            try:
                stream.stop()
                stream.close()
            except Exception:
                pass

        threading.Thread(target=_drain, daemon=True).start()

    def _barge_in(self):
        with self._play_lock:
            self._play_queue = []

    def run(self):
        """-> (ok, message). ok=False = caller falls back."""
        ok, reason = live_available(self.api_key)
        if not ok:
            return False, reason
        try:
            import asyncio
            return asyncio.run(self._run_async())
        except Exception as exc:
            return False, f"Live session failed: {exc}"

    async def _run_async(self):
        import asyncio

        from google import genai
        from google.genai import types

        client = genai.Client(
            api_key=self.api_key,
            http_options={"api_version": "v1beta"})
        last_error = "no Live model answered"
        for model in LIVE_MODELS:
            if self.should_stop():
                return True, "Streaming stopped."
            try:
                await self._session(client, types, model)
                return True, "Streaming stopped."
            except SessionRotate:
                return True, "rotate"
            except Exception as exc:
                last_error = f"{model}: {exc}"
                self.log(f"stream live {last_error}")
                continue
        return False, last_error

    async def _session(self, client, types, model):
        import asyncio

        config_kwargs = {
            "response_modalities": ["AUDIO"],
            "system_instruction": live_system_instruction(
                self.user_name, self.task),
            "input_audio_transcription":
                types.AudioTranscriptionConfig(),
            "output_audio_transcription":
                types.AudioTranscriptionConfig(),
        }
        # Proactive video: model speaks when scene changes.
        # Older SDKs/models reject it - retry without.
        try:
            config = types.LiveConnectConfig(
                proactivity=types.ProactivityConfig(
                    proactive_video=True),
                **config_kwargs)
        except Exception:
            config = types.LiveConnectConfig(**config_kwargs)

        async with client.aio.live.connect(
                model=model, config=config) as session:
            self.log(f"stream live connected {model}")
            if self.task:
                await session.send_realtime_input(
                    text=f"Start the task now: {self.task}")
            senders = [asyncio.create_task(
                self._send_frames(session, types))]
            if self.mic:
                senders.append(asyncio.create_task(
                    self._send_mic(session, types)))
            try:
                await self._receive(session)
            finally:
                for task in senders:
                    task.cancel()

    async def _send_frames(self, session, types):
        import asyncio

        interval = 1.0 / self.fps
        while not self.should_stop():
            ok, _reason = self.quota.check()
            if not ok:
                return
            frame = self.grab_frame() if self.grab_frame \
                else None
            if frame:
                jpeg, _size, fp = frame
                send, _why = self.gate.should_send(fp)
                if send and jpeg:
                    self.quota.record()
                    blob = types.Blob(
                        data=jpeg, mime_type="image/jpeg")
                    try:
                        await session.send_realtime_input(
                            media=blob)
                    except TypeError:
                        await session.send_realtime_input(
                            video=blob)
            await asyncio.sleep(interval)

    async def _send_mic(self, session, types):
        import asyncio

        try:
            import sounddevice as sd
        except Exception:
            return
        loop = asyncio.get_event_loop()
        queue = asyncio.Queue()

        def _callback(indata, frames, time_info, status):
            loop.call_soon_threadsafe(
                queue.put_nowait, bytes(indata))

        try:
            stream = sd.RawInputStream(
                samplerate=16000, channels=1, dtype="int16",
                blocksize=1600, callback=_callback)
            stream.start()
        except Exception:
            return
        try:
            while not self.should_stop():
                try:
                    chunk = await asyncio.wait_for(
                        queue.get(), timeout=0.5)
                except asyncio.TimeoutError:
                    continue
                await session.send_realtime_input(
                    audio=types.Blob(
                        data=chunk,
                        mime_type="audio/pcm;rate=16000"))
        finally:
            try:
                stream.stop()
                stream.close()
            except Exception:
                pass

    async def _receive(self, session):
        import asyncio

        transcript = ""
        async for msg in session.receive():
            if self.should_stop():
                return
            ok, reason = self.quota.check()
            if not ok:
                self.on_text(f"Streaming paused: {reason}.")
                return
            sc = getattr(msg, "server_content", None)
            if not sc:
                continue
            if getattr(sc, "interrupted", False):
                self._barge_in()   # he talked over xs
                transcript = ""
                continue
            turn = getattr(sc, "model_turn", None)
            if turn:
                for part in getattr(turn, "parts", []) or []:
                    inline = getattr(part, "inline_data", None)
                    data = getattr(inline, "data", None)
                    if data:
                        if isinstance(data, str):
                            data = base64.b64decode(data)
                        self._play_pcm(data)
            out = getattr(sc, "output_transcription", None)
            if out and getattr(out, "text", None):
                transcript += out.text
            if getattr(sc, "turn_complete", False) and \
                    transcript.strip():
                text = transcript.strip()
                transcript = ""
                step = parse_action_from_transcript(text)
                spoken = strip_action_line(text)
                if spoken:
                    self.on_text(spoken)
                if step:
                    frame = self.grab_frame() \
                        if self.grab_frame else None
                    size = frame[1] if frame else None
                    self.on_action(step, size)
            # Session caps upstream (~2 min video): the
            # caller reconnects while quota allows.
            if getattr(msg, "go_away", None):
                raise SessionRotate()
