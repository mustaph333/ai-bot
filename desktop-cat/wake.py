# ============================================================
#  wake.py - wake word "xs" (v2.5)
#
#  Isaac says "xs", then his command - hands free, no click.
#  Speech-to-text hears the short word many ways, so we match
#  the variants: xs / ex es / x s / ex-es / excess / exs.
#
#  OPTIONAL: needs SpeechRecognition + pyaudio.
#      pip install SpeechRecognition pyaudio
#  Not installed = wake word quietly off, typing/mic button
#  still work. Config: WAKE_WORD = "xs", WAKE_ENABLED.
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


def _variants_for(wake_word):
    word = (wake_word or "xs").strip().lower()
    variants = list(WAKE_VARIANTS) if word == "xs" else [word]
    if word not in variants:
        variants.insert(0, word)
    # Longest first so "ex es" wins over "exs" style partials.
    return sorted(set(variants), key=len, reverse=True)


def match_wake(text, wake_word="xs"):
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
    return False, None


def wake_available():
    """True if SpeechRecognition + pyaudio are installed."""
    try:
        import speech_recognition  # noqa: F401
        import pyaudio  # noqa: F401
        return True
    except ImportError:
        return False


def _listen_chunk(timeout=2, phrase_limit=4):
    """One short listen. Returns text or None. Never raises."""
    try:
        import speech_recognition as sr
    except ImportError:
        return None
    try:
        recognizer = sr.Recognizer()
        with sr.Microphone() as source:
            audio = recognizer.listen(
                source, timeout=timeout,
                phrase_time_limit=phrase_limit)
        return recognizer.recognize_google(audio, language="en-US")
    except Exception:
        return None


class WakeListener:
    """Background thread: hear "xs" -> hear command -> route it.

    listen_fn(timeout, phrase_limit) -> text|None is injectable
    for tests. paused_fn() -> True sleeps the listener (game
    mode). on_command(text) routes like typed input - the
    dry-run / dangerous-action gates still apply downstream.
    """

    def __init__(self, on_command, on_wake=None, wake_word="xs",
                 enabled=True, listen_fn=None, paused_fn=None,
                 chunk_pause=None, command_timeout=6,
                 low_resource=True):
        self.on_command = on_command
        self.on_wake = on_wake
        self.wake_word = wake_word or "xs"
        self.enabled = enabled
        self.listen_fn = listen_fn or _listen_chunk
        self.paused_fn = paused_fn or (lambda: False)
        self.low_resource = bool(low_resource)
        # Low-resource: 4s chunks + 1.2s pause, backoff to 8s.
        # Classic: 2s chunks + 0.4s pause, no backoff.
        self.chunk_timeout = 4 if self.low_resource else 2
        self.phrase_limit = 5 if self.low_resource else 4
        self.base_pause = (1.2 if self.low_resource else 0.4)
        self.chunk_pause = (self.base_pause if chunk_pause is None
                            else chunk_pause)
        self.max_pause = 8.0 if self.low_resource else self.chunk_pause
        self._pause = self.chunk_pause
        self.command_timeout = command_timeout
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
                           "SpeechRecognition pyaudio")
        if self.running:
            return True, "Already listening."
        self._stop.clear()
        self._thread = threading.Thread(target=self._loop,
                                        daemon=True)
        self._thread.start()
        return True, f"Listening for '{self.wake_word}'."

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
            # "xs" alone: listen once more for the command.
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
