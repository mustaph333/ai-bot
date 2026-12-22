# ============================================================
#  voice.py - ears + mouth, both OPTIONAL (v2)
#
#  Talk to Bro:  pip install SpeechRecognition sounddevice
#  (sounddevice, NOT pyaudio: pyaudio has no Python 3.14/3.15
#  wheel and fails building without MSVC. sounddevice ships
#  a prebuilt Windows wheel and needs no numpy - raw bytes.)
#  Bro talks back:   pip install edge-tts   (nice free neural
#                    voice, no key, needs internet) - PRIMARY
#                    pip install pyttsx3    (offline fallback)
#  Nothing installed? Everything degrades gracefully:
#  typing still works, replies stay in the bubble.
# ============================================================

import array
import collections
import math
import os
import queue
import threading
import time

HERE = os.path.dirname(os.path.abspath(__file__))

# Free Microsoft neural voice (edge-tts, no API key).
# Default: English deep male; config VOICE_NAME overrides.
VOICE_ENGLISH = "en-US-ChristopherNeural"   # deep male


def pick_voice(text=None, override=None):
    """Voice for every reply: config override wins, else deep male."""
    return override or VOICE_ENGLISH


def _mic_backend_available():
    """sounddevice (preferred) or legacy pyaudio present?"""
    for name in ("sounddevice", "pyaudio"):
        try:
            __import__(name)
            return True
        except Exception:
            continue
    return False


def voice_input_available():
    try:
        import speech_recognition  # noqa: F401
    except ImportError:
        return False
    return _mic_backend_available()


# ---- microphone recording (sounddevice, raw bytes, no numpy) ----
# 16 kHz mono int16 is what Google speech likes. Some devices
# refuse 16 kHz in shared mode, so fall back to common rates;
# AudioData carries the real rate either way.
_SAMPLE_RATES = (16000, 44100, 48000)
_BLOCK_SECONDS = 0.032        # ~32 ms blocks: faster reaction
_SILENCE_SECONDS = 0.55       # pause that ends a phrase (v3.0 faster)
_PREROLL_BLOCKS = 10          # ~0.3 s kept before speech starts
_MIN_SPEECH_RMS = 300         # int16 RMS floor (quiet room)
_MAX_PHRASE_FALLBACK = 12


def _block_rms(block):
    """RMS level of one int16 mono block. Stdlib only."""
    samples = array.array("h")
    samples.frombytes(block[:len(block) - (len(block) % 2)])
    if not samples:
        return 0.0
    return math.sqrt(sum(v * v for v in samples) / len(samples))


def _collect_phrase(get_block, timeout=6, phrase_limit=12,
                    sample_rate=16000, now=time.monotonic,
                    on_snapshot=None, snapshot_interval=1.1):
    """Pull blocks until a phrase is heard; return raw int16
    bytes or None. get_block(wait_seconds) -> bytes|None
    (None = tick, no audio yet). Split out for tests: no mic,
    no sounddevice, no numpy needed to verify the logic.

    Waits up to `timeout` for speech to start, then records
    until ~0.55 s of silence or `phrase_limit` seconds.
    Threshold adapts to the room's noise floor while waiting.
    """
    timeout = max(0.1, float(timeout or 6))
    phrase_limit = max(0.5, float(phrase_limit or
                                  _MAX_PHRASE_FALLBACK))
    start = now()
    deadline = start + timeout
    noise_rms = 80.0
    preroll = collections.deque(maxlen=_PREROLL_BLOCKS)
    frames = []
    speech_started = None
    silence_seconds = 0.0
    block_seconds = _BLOCK_SECONDS
    last_snapshot = 0.0

    while True:
        remaining = (deadline if speech_started is None
                     else speech_started + phrase_limit) - now()
        if remaining <= 0:
            break
        block = get_block(min(0.1, remaining))
        if not block:
            continue
        block_seconds = (len(block) / 2) / float(sample_rate)
        rms = _block_rms(block)
        if speech_started is None:
            threshold = max(_MIN_SPEECH_RMS, noise_rms * 2.5)
            if rms <= threshold:
                # Still waiting: learn the room, keep pre-roll.
                noise_rms = 0.9 * noise_rms + 0.1 * rms
                preroll.append(block)
                continue
            speech_started = now()
            frames.extend(preroll)
            frames.append(block)
            continue
        frames.append(block)
        # Partial transcripts (v3.1): hand a snapshot of the
        # audio so far to the caller every ~1.1s so a safe
        # first step can start while the user still talks.
        if on_snapshot and now() - last_snapshot >= snapshot_interval:
            last_snapshot = now()
            try:
                on_snapshot(b"".join(frames), sample_rate)
            except Exception:
                pass
        silence_threshold = max(250.0, noise_rms * 1.8)
        if rms <= silence_threshold:
            silence_seconds += block_seconds
            if silence_seconds >= _SILENCE_SECONDS:
                break
        else:
            silence_seconds = 0.0
    if speech_started is None or not frames:
        return None
    raw = b"".join(frames)
    max_bytes = int(phrase_limit * sample_rate) * 2
    return raw[:max_bytes]


def _record_with_sounddevice(sr, timeout, phrase_limit,
                             on_snapshot=None):
    """Record one phrase via sounddevice -> sr.AudioData|None.
    RawInputStream callback hands us raw int16 bytes (a cffi
    buffer); bytes() copies them. No numpy anywhere."""
    import sounddevice as sd

    for sample_rate in _SAMPLE_RATES:
        blocks = queue.Queue()

        def _callback(indata, frames, time_info, status):
            blocks.put(bytes(indata))

        def _get_block(wait):
            try:
                return blocks.get(timeout=max(0.01, wait))
            except queue.Empty:
                return None

        try:
            with sd.RawInputStream(
                    samplerate=sample_rate, channels=1,
                    dtype="int16",
                    blocksize=int(sample_rate * _BLOCK_SECONDS),
                    callback=_callback):
                raw = _collect_phrase(
                    _get_block, timeout=timeout,
                    phrase_limit=phrase_limit,
                    sample_rate=sample_rate,
                    on_snapshot=on_snapshot)
        except Exception:
            continue  # rate refused / no device: try next rate
        if raw:
            return sr.AudioData(raw, sample_rate, 2)
        return None  # mic worked, nobody spoke
    return None


def _record_with_pyaudio(sr, timeout, phrase_limit):
    """Legacy fallback for old Pythons that still have pyaudio
    but no sounddevice. Never required on 3.14/3.15."""
    recognizer = sr.Recognizer()
    with sr.Microphone() as source:
        recognizer.adjust_for_ambient_noise(source, duration=0.4)
        return recognizer.listen(
            source, timeout=timeout,
            phrase_time_limit=phrase_limit)


def record_audio(timeout=6, phrase_limit=12,
                 on_snapshot=None):
    """Record one spoken phrase -> sr.AudioData or None.
    Never raises; missing libraries/mic = None."""
    try:
        import speech_recognition as sr
    except ImportError:
        return None
    try:
        import sounddevice  # noqa: F401
        return _record_with_sounddevice(
            sr, timeout, phrase_limit, on_snapshot=on_snapshot)
    except ImportError:
        pass
    except Exception:
        return None
    try:
        import pyaudio  # noqa: F401
        return _record_with_pyaudio(sr, timeout, phrase_limit)
    except Exception:
        return None


def listen(timeout=6, phrase_limit=12,
           languages=("en-US", "ar")):
    """Listen once, return text or None. Never raises."""
    try:
        import speech_recognition as sr
    except ImportError:
        return None
    audio = record_audio(timeout=timeout,
                         phrase_limit=phrase_limit)
    if audio is None:
        return None
    recognizer = sr.Recognizer()
    # Free Google speech API, no key. English first, Arabic
    # fallback for click-to-talk; wake word passes en-US only.
    for language in languages:
        try:
            return recognizer.recognize_google(
                audio, language=language)
        except Exception:
            continue
    return None


def listen_with_partials(on_partial=None, timeout=6,
                         phrase_limit=12,
                         languages=("en-US", "ar")):
    """Listen once, emitting partial transcripts while he
    talks (v3.1 start-while-speaking).

    Honest mechanics: no streaming STT here - snapshots of
    the recording go to the free Google recogniser every
    ~1.1s in a side thread (latest wins, busy = skip), so
    partials lag about a second. Final text is recognised
    from the full phrase as usual. Never raises.
    """
    try:
        import speech_recognition as sr
    except ImportError:
        return None
    recognizer = sr.Recognizer()
    state = {"busy": False, "last": ""}

    def _snapshot(raw, sample_rate):
        if not on_partial or state["busy"] or len(raw) < 16000:
            return
        state["busy"] = True

        def _recognise():
            try:
                audio = sr.AudioData(raw, sample_rate, 2)
                text = recognizer.recognize_google(
                    audio, language=languages[0])
                if text and text != state["last"]:
                    state["last"] = text
                    on_partial(text)
            except Exception:
                pass
            finally:
                state["busy"] = False

        threading.Thread(target=_recognise, daemon=True).start()

    audio = record_audio(timeout=timeout,
                         phrase_limit=phrase_limit,
                         on_snapshot=_snapshot if on_partial
                         else None)
    if audio is None:
        return None
    for language in languages:
        try:
            return recognizer.recognize_google(
                audio, language=language)
        except Exception:
            continue
    return None


def _play_mp3(path):
    """Play an mp3 quietly on Windows (no player window if possible)."""
    if os.name == "nt":
        try:
            import ctypes
            mci = ctypes.windll.winmm.mciSendStringW
            mci(f'open "{path}" type mpegvideo alias brovoice', None, 0, None)
            mci("play brovoice wait", None, 0, None)
            mci("close brovoice", None, 0, None)
            return
        except Exception:
            pass
        os.startfile(path)  # fallback: default player


_SPEAK_LOCK = threading.Lock()


def speak(text, enabled=True, voice_name=None):
    """Speak in a thread, serialized: instant "On it" and
    the later confirmation queue instead of overlapping.
    edge-tts first, pyttsx3 offline fallback."""
    if not enabled or not text:
        return

    def _talk():
        with _SPEAK_LOCK:
            # 1) edge-tts: nice free neural voice, needs internet.
            try:
                import asyncio
                import edge_tts
                audio = os.path.join(HERE, "_bro_voice.mp3")
                asyncio.run(edge_tts.Communicate(
                    text, pick_voice(text, voice_name)).save(audio))
                _play_mp3(audio)
                return
            except Exception:
                pass
            # 2) pyttsx3: offline fallback, robot-ish but always works.
            try:
                import pyttsx3
                engine = pyttsx3.init()
                engine.say(text)
                engine.runAndWait()
            except Exception:
                pass  # no voice: overlay already said it

    threading.Thread(target=_talk, daemon=True).start()
