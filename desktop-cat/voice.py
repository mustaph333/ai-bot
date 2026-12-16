# ============================================================
#  voice.py - ears + mouth, both OPTIONAL (v2)
#
#  Talk to the cat:  pip install SpeechRecognition pyaudio
#  Cat talks back:   pip install edge-tts   (nice free neural
#                    voice, no key, needs internet) - PRIMARY
#                    pip install pyttsx3    (offline fallback)
#  Nothing installed? Everything degrades gracefully:
#  typing still works, replies stay in the bubble.
# ============================================================

import os
import threading

HERE = os.path.dirname(os.path.abspath(__file__))

# Free Microsoft neural voice (edge-tts, no API key).
# Isaac's choice: English deep male only, no language switching.
VOICE_ENGLISH = "en-US-ChristopherNeural"   # deep male


def pick_voice(text=None, override=None):
    """Voice for every reply: config override wins, else deep male."""
    return override or VOICE_ENGLISH


def voice_input_available():
    try:
        import speech_recognition  # noqa: F401
        return True
    except ImportError:
        return False


def listen(timeout=6, phrase_limit=12):
    """Listen once, return text or None. Never raises."""
    try:
        import speech_recognition as sr
    except ImportError:
        return None
    try:
        recognizer = sr.Recognizer()
        with sr.Microphone() as source:
            recognizer.adjust_for_ambient_noise(source, duration=0.4)
            audio = recognizer.listen(
                source, timeout=timeout, phrase_time_limit=phrase_limit)
        # Free Google speech API, no key. Arabic + English friendly:
        # try English first, fall back to Arabic.
        try:
            return recognizer.recognize_google(audio, language="en-US")
        except Exception:
            return recognizer.recognize_google(audio, language="ar")
    except Exception:
        return None


def _play_mp3(path):
    """Play an mp3 quietly on Windows (no player window if possible)."""
    if os.name == "nt":
        try:
            import ctypes
            mci = ctypes.windll.winmm.mciSendStringW
            mci(f'open "{path}" type mpegvideo alias catvoice', None, 0, None)
            mci("play catvoice wait", None, 0, None)
            mci("close catvoice", None, 0, None)
            return
        except Exception:
            pass
        os.startfile(path)  # fallback: default player


def speak(text, enabled=True, voice_name=None):
    """Speak in a thread. edge-tts first, pyttsx3 offline fallback."""
    if not enabled or not text:
        return

    def _talk():
        # 1) edge-tts: nice free neural voice, needs internet.
        try:
            import asyncio
            import edge_tts
            audio = os.path.join(HERE, "_voice.mp3")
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
            pass  # no voice: bubble already said it

    threading.Thread(target=_talk, daemon=True).start()
