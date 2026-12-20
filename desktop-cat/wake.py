# ============================================================
#  wake.py - wake name "Nova" + Siri/xs aliases (v3.2.1)
#
#  Isaac named him Nova (2026-12-20): "Nova, open chrome",
#  "hey Nova, weather", bare "Nova" -> "Yes, Isaac?" then he
#  listens. Siri/x/xs variants still wake him too. He is
#  Nova, xs the blue cat, not Apple's Siri.
#  Mishearings series/sorry/seeri wake ONLY bare or before a
#  command starter - "sorry I am late" never wakes him.
#
#  OPTIONAL: needs SpeechRecognition + sounddevice.
#      pip install SpeechRecognition sounddevice
#  (NOT pyaudio: no Python 3.14/3.15 wheel, build fails.)
#  Not installed = wake word quietly off, typing/mic button
#  still work. Config: WAKE_WORD = "nova", WAKE_ENABLED.
#
#  Low-resource (default, WAKE_LOW_RESOURCE): longer listen
#  chunks, longer pauses, exponential backoff when nobody
#  is talking (pause grows to ~8s), so the mic/CPU/network
#  wake up far less often. Listener still sleeps while
#  game mode is on (no FPS cost mid-match).
#  Privacy: audio only goes to the free Google speech API
#  in short chunks, same as the mic button. WAKE_ENABLED
#  = False turns it fully off.
# ============================================================

import re
import threading
import time

# How speech-to-text commonly writes "xs".
WAKE_VARIANTS = (
    "xs", "ex es", "x s", "ex-es", "excess", "exs", "ex ass",
    "access",  # very common mis-hearing of "xs" said fast
)

# Words that may follow the wake word and are not command:
_FILLER = ("hey", "ok", "okay", "please", "cat", "bro")

# Nova is always the wake name (plus Siri/xs aliases),
# whatever WAKE_WORD says - an old config with "siri" still
# wakes on Nova, so renaming can't break it.
NOVA_VARIANTS = ("nova", "hey nova", "ok nova", "okay nova",
                 "yes nova")
SIRI_VARIANTS = ("siri", "hey siri", "ok siri", "okay siri",
                 "yes siri")
# Contextual mishearings: wake only bare or before a command.
SIRI_MISHEARINGS = ("series", "sorry", "seeri", "siry", "ciri")
_COMMAND_STARTERS = (
    "open", "close", "weather", "time", "remind", "search",
    "play", "note", "type", "click", "find", "summarise",
    "summarize", "briefing", "what", "how", "why", "when",
    "tell", "show", "read", "copy", "game", "fps", "driver",
    "phone", "send", "start", "stop", "skills")


def _variants_for(wake_word):
    word = (wake_word or "nova").strip().lower()
    variants = (list(WAKE_VARIANTS) + list(NOVA_VARIANTS)
                + list(SIRI_VARIANTS))
    if word not in variants:
        variants.insert(0, word)
    # Longest first so "hey nova"/"ex es" win over partials.
    return sorted(set(variants), key=len, reverse=True)


def match_wake(text, wake_word="nova"):
    """Check one heard phrase for the wake word.

    Returns (heard, command):
      (False, None)  - no wake word, ignore the phrase
      (True, None)   - wake word only: listen for the command
      (True, "open chrome") - command came in the same breath
    The wake word must be its own word(s), so "excessive"
    or "boxes" never trigger it... except the exact variant
    "excess"/"access" which speech-to-text produces for "xs".
    """
    raw = (text or "").strip()
    if not raw:
        return False, None
    low = raw.lower().strip(" .,!?")
    for variant in _variants_for(wake_word):
        pattern = r"(?:^|\b)" + re.escape(variant) + r"\b"
        m = re.search(pattern, low)
        if not m:
            continue
        # Only wake at/near the start, or after a filler word -
        # "the access code is..." mid-sentence is not a wake.
        before = low[:m.start()].strip(" .,!?")
        if before and before not in _FILLER:
            continue
        command = low[m.end():].strip(" .,!?")
        for filler in _FILLER:
            if command == filler:
                command = ""
            elif command.startswith(filler + " "):
                command = command[len(filler):].strip(" .,!?")
        return True, (command or None)
    # Contextual Siri mishearings: bare, or command follows.
    for variant in SIRI_MISHEARINGS:
        m = re.match(re.escape(variant) + r"\b[ .,!?]*(.*)$", low)
        if not m:
            continue
        command = m.group(1).strip(" .,!?")
        if not command:
            return True, None
        if command.split()[0] in _COMMAND_STARTERS:
            return True, command
    return False, None


def wake_available():
    """True if SpeechRecognition + a mic backend (sounddevice,
    or legacy pyaudio on old Pythons) are installed."""
    try:
        import voice
        return voice.voice_input_available()
    except Exception:
        return False


def _listen_chunk(timeout=2, phrase_limit=4):
    """One short listen. Returns text or None. Never raises.
    Recording lives in voice.py (sounddevice raw bytes)."""
    try:
        import voice
        return voice.listen(timeout=timeout,
                            phrase_limit=phrase_limit,
                            languages=("en-US",))
    except Exception:
        return None


class WakeListener:
    """Background thread: hear "xs" -> hear command -> route it.

    listen_fn(timeout, phrase_limit) -> text|None is injectable
    for tests. paused_fn() -> True sleeps the listener (game
    mode). on_command(text) routes like typed input - the
    dry-run / dangerous-action gates still apply downstream.
    """

    def __init__(self, on_command, on_wake=None, wake_word="nova",
                 enabled=True, listen_fn=None, paused_fn=None,
                 chunk_pause=None, command_timeout=6,
                 low_resource=True, on_partial=None):
        self.on_command = on_command
        self.on_wake = on_wake
        self.wake_word = wake_word or "nova"
        self.enabled = enabled
        self.listen_fn = listen_fn or _listen_chunk
        self.paused_fn = paused_fn or (lambda: False)
        self.low_resource = bool(low_resource)
        # Faster hearing (v3.0): low-resource 2.5s chunks +
        # 0.5s pause, backoff to 4s while silent; classic
        # 1.5s chunks + 0.25s pause. Commands land sooner,
        # silence still backs off so cost stays low.
        self.chunk_timeout = 2.5 if self.low_resource else 1.5
        self.phrase_limit = 4 if self.low_resource else 4
        self.base_pause = (0.5 if self.low_resource else 0.25)
        self.chunk_pause = (self.base_pause if chunk_pause is None
                            else chunk_pause)
        self.max_pause = 4.0 if self.low_resource else self.chunk_pause
        self._pause = self.chunk_pause
        self.command_timeout = command_timeout
        # v3.1 partials: only while listening for the command
        # after a wake (not every wake chunk - saves calls).
        self.on_partial = on_partial
        self._stop = threading.Event()
        self._thread = None
        self._cooldown_until = 0

    @property
    def running(self):
        return bool(self._thread and self._thread.is_alive())

    def start(self):
        """Start listening. Returns (ok, message)."""
        if not self.enabled:
            return False, "Wake word off in config."
        if self.listen_fn is _listen_chunk and not wake_available():
            return False, ("Wake word needs: pip install "
                           "SpeechRecognition sounddevice")
        if self.running:
            return True, "Already listening."
        self._stop.clear()
        self._thread = threading.Thread(target=self._loop,
                                        daemon=True)
        self._thread.start()
        return True, "Listening for 'Nova' (Siri/xs work too)."

    def stop(self):
        self._stop.set()

    def handle_phrase(self, text):
        """One heard phrase. Returns the command routed, or
        None. Split out of the loop so tests can drive it."""
        heard, command = match_wake(text, self.wake_word)
        if not heard:
            return None
        if self.on_wake:
            try:
                self.on_wake()
            except Exception:
                pass
        if command is None:
            # Bare "Nova" (or alias): listen once more.
            if self.on_partial and self.listen_fn is _listen_chunk:
                try:
                    import voice
                    command = voice.listen_with_partials(
                        on_partial=self.on_partial,
                        timeout=self.command_timeout,
                        phrase_limit=12, languages=("en-US",))
                except Exception:
                    command = self.listen_fn(
                        self.command_timeout, 12)
            else:
                command = self.listen_fn(self.command_timeout, 12)
            command = (command or "").strip() or None
            if command:
                # He may repeat the wake word; strip it.
                again, inner = match_wake(command, self.wake_word)
                if again and inner:
                    command = inner
        if command:
            self._cooldown_until = time.time() + 2
            self.on_command(command)
            return command
        return None

    def _loop(self):
        while not self._stop.is_set():
            if self.paused_fn():
                # Game mode: sleep, zero mic/CPU cost.
                self._stop.wait(2)
                continue
            if time.time() < self._cooldown_until:
                self._stop.wait(0.5)
                continue
            try:
                text = self.listen_fn(self.chunk_timeout,
                                      self.phrase_limit)
            except Exception:
                text = None
            if text:
                self._pause = self.chunk_pause  # someone's there
                try:
                    self.handle_phrase(text)
                except Exception:
                    pass  # listener must never kill the cat
            elif self.low_resource:
                # Silence: back off, mic opens less and less.
                self._pause = min(self.max_pause,
                                  max(self.chunk_pause,
                                      self._pause * 2))
            if self._pause:
                self._stop.wait(self._pause)
