# ============================================================
#  Bro - your settings
#  Copy this file to config.py, paste your free Gemini key.
#  Get a free key: https://aistudio.google.com/apikey
#  Upgrading from an older version? Keep your config.py -
#  Bro reads the keys he still uses and ignores the rest.
#  Your key, name, apps and memory are never overwritten.
# ============================================================

GEMINI_API_KEY = ""
GEMINI_MODEL = "gemini-4-hydrogen"

# What Bro calls you. "" = he asks on first run and
# remembers your answer in memory (not in this file).
USER_NAME = ""

# Apps Bro may open/close. Left = what you say,
# right = program file. This list is the safety wall;
# Bro also detects common installed apps (Chrome, Edge,
# VS Code, Spotify...) and can open those by name.
APPS = {
    "chrome": r"C:\Program Files\Google\Chrome\Application\chrome.exe",
    "edge": r"C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe",
    "notepad": "notepad.exe",
    "calculator": "calc.exe",
    "paint": "mspaint.exe",
    "explorer": "explorer.exe",
    "vscode": r"C:\Users\%USERNAME%\AppData\Local\Programs\Microsoft VS Code\Code.exe",
    "spotify": r"C:\Users\%USERNAME%\AppData\Roaming\Spotify\Spotify.exe",
    "discord": r"C:\Users\%USERNAME%\AppData\Local\Discord\Update.exe",
}

# Folders Bro may open by name.
FOLDERS = {
    "documents": r"C:\Users\%USERNAME%\Documents",
    "downloads": r"C:\Users\%USERNAME%\Downloads",
    "desktop": r"C:\Users\%USERNAME%\Desktop",
    "pictures": r"C:\Users\%USERNAME%\Pictures",
}

# Voice out (edge-tts free neural voice; pyttsx3 fallback).
VOICE_ENABLED = True
VOICE_NAME = ""          # "" = en-US-ChristopherNeural

# Dry-run: True = Bro shows his plan and waits for your
# Yes before ANY action. False = safe actions run directly;
# dangerous ones (close/type/click/keys/clipboard/drafts/
# calendar/update) ALWAYS ask either way.
DRY_RUN = True

# First-run intro: Bro introduces himself, learns your
# name and favourite apps. False = skip it.
INTRO_ENABLED = True

# Start with Windows + first-run Desktop/Start Menu icon.
START_WITH_WINDOWS = True

# Wake word: say "Bro, ..." then your command, or bare
# "Bro" and then talk. Needs SpeechRecognition +
# sounddevice; not installed = quietly off, Talk/Type work.
WAKE_ENABLED = True
WAKE_WORD = "bro"
WAKE_LOW_RESOURCE = True

# Screen agent ("agent: ...", multi-step tasks): plan +
# Yes first, Send/Delete clicks ask again, pay/password/
# shell refused, Esc or grabbing the mouse stops it.
# Click/type/scroll need pyautogui.
DIVE_ENABLED = True
FAST_MODE = True
PARTIAL_START = True     # safe first step while you talk
TAKEOVER_STOP = True     # mouse grab stops the agent
AGENT_MAX_STEPS = 12

# System tray icon (optional pystray).
TRAY_ENABLED = True

# Updates are manual by default: say "check for updates",
# then "update yourself" (confirm first). True = also
# check quietly on startup. Code files only, never your
# config.py or memory.
AUTO_UPDATE = False
AUTO_RESTART = False
