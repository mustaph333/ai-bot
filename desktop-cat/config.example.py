# ============================================================
#  Desktop Cat - your settings
#  HOW TO USE: copy this file, rename the copy to  config.py
#  then paste your free Gemini API key below.
#  Get a free key here: https://aistudio.google.com/apikey
# ============================================================

# Paste your key between the quotes. Keep it secret, never share it.
GEMINI_API_KEY = ""

# The brain model. Free tier. You can change it later if Google
# releases a newer free model.
GEMINI_MODEL = "gemini-4-hydrogen"

# What the cat calls you.
USER_NAME = "Isaac"

# Apps the cat is allowed to open.
# Left side  = the name you say ("open chrome")
# Right side = the program file on your PC.
# Add your own apps here. This list is the safety wall:
# the cat can ONLY open apps written in this list.
APPS = {
    "chrome": r"C:\Program Files\Google\Chrome\Application\chrome.exe",
    "notepad": "notepad.exe",
    "calculator": "calc.exe",
    "paint": "mspaint.exe",
    "explorer": "explorer.exe",
    "vscode": r"C:\Users\%USERNAME%\AppData\Local\Programs\Microsoft VS Code\Code.exe",
    "spotify": r"C:\Users\%USERNAME%\AppData\Roaming\Spotify\Spotify.exe",
    "discord": r"C:\Users\%USERNAME%\AppData\Local\Discord\Update.exe",
}

# Folders the cat is allowed to open by name.
FOLDERS = {
    "documents": r"C:\Users\%USERNAME%\Documents",
    "downloads": r"C:\Users\%USERNAME%\Downloads",
    "desktop": r"C:\Users\%USERNAME%\Desktop",
    "pictures": r"C:\Users\%USERNAME%\Pictures",
}

# Voice: True = cat speaks replies out loud with a nice free
# neural voice (edge-tts, no key, needs internet; pyttsx3 is
# the offline fallback). False = text bubble only.
VOICE_ENABLED = True

# Voice name override. "" = deep male English voice
# (en-US-ChristopherNeural) for every reply. Put any
# edge-tts voice name here to force a different one.
VOICE_NAME = ""

# --- v2 settings ---
# Dry-run: True = cat shows its plan and waits for your Yes
# before ANY action (like bro). False = safe actions run
# directly; dangerous ones (type/click/keys/clipboard-read)
# ALWAYS ask either way.
DRY_RUN = True

# Gentle proactive suggestions every ~45 min (bubble only).
PROACTIVE_SUGGESTIONS = True

# Auto-update: True = on startup the cat quietly checks GitHub
# for bro's newest version and upgrades its own CODE files.
# Your config.py, memory and notes are NEVER touched.
# False = never check (manual upgrades only).
AUTO_UPDATE = True

# After an update lands: False = bubble "restart me" and wait
# for you. True = cat restarts itself into the new version.
AUTO_RESTART = False

# Watch reminders: True = cat seeds weekly reminders once -
# driver check (Mon 19:00), Tokyo Revengers (Fri 19:30),
# Black Clover (Sat 16:30), anime check (Sun 20:00).
# They repeat weekly and never duplicate. False = none.
WATCH_REMINDERS = True

# --- v2.4 settings ---
# Startup greeting: True = when the cat starts it says
# "Welcome back, Isaac. How is your day? Want to watch
# anime, or play ARC Raiders?" (bubble + voice) with
# Answer by voice: "anime" / "ARC Raiders" / "neither"
# (no buttons since v2.9). False = quiet.
GREETING = True

# Your anime site name. Saying "anime" searches the web
# for this name - the cat never invents a URL.
ANIME_SITE = "animenana"

# Optional: paste the real site address here (copy it from
# your browser) and saying "anime" opens it directly.
# "" = search for ANIME_SITE instead.
ANIME_SITE_URL = ""

# Start with Windows: True (default) = Nova opens himself
# at login, and the first run puts his blue-cat icon on
# your Desktop + Start Menu. False = never autostart.
# Any time: say "install desktop icon" / "start with
# windows" / "stop starting with windows", right-click
# Nova (or his tray icon), or double-click
# "Install Nova.bat" in this folder.
START_WITH_WINDOWS = True

# --- v2.5 settings ---
# Wake name: say "Nova, ..." then your command - hands free
# (Isaac named him Nova; "hey Nova" / bare "Nova" work, and
# Siri/x/xs still wake him as aliases). He is Nova, xs the
# blue cat, not Apple's Siri.
# Needs: pip install SpeechRecognition sounddevice
# Not installed = quietly off. False = never listen.
# The listener pauses itself while game mode is on.
WAKE_ENABLED = True
WAKE_WORD = "nova"

# Low-resource wake (v2.9): longer listen chunks + pauses
# and backoff while nobody talks, so always-listening
# costs far less mic/CPU/network. Still pauses in game
# mode. False = classic fast 2s chunks.
WAKE_LOW_RESOURCE = True

# Game mode: True = cat detects ARC Raiders running and
# goes silent + light: reminders/tips/greeting are held
# and summarised after you exit, wake listener pauses,
# replies are bubble-only. Say "game mode on/off" to
# force it, "game mode auto" to hand control back.
# Detection: psutil if installed, else Windows tasklist.
GAME_MODE = True

# Morning briefing: True = first start of the day, after
# the greeting, one short spoken briefing: today's anime
# drops, Monday driver check, today's reminders, one
# German B1 phrase. Once per day. Say "briefing" any
# time to hear it again.
BRIEFING = True

# --- v2.7/v2.8 settings ---
# Character: "bluecat" = the exact blue-cat character-sheet
# sprites in assets/ (idle/wave/sleep/think/happy/angry),
# Isaac's final pick. Drawn blue cat if assets are missing.
# "blackhole" = black hole in the universe.
# "cat" = orange cat. Behaviour is identical for all three.
CHARACTER = "bluecat"

# --- v2.9 settings ---
# Siri-style, voice only: no visible buttons. Click the
# cat to talk, say "xs ..." hands-free, right-click for
# the menu (talk / type / start with Windows / settings /
# close). Glowing blue rings pulse around him (waveform
# listening, pulse speaking, shimmer thinking, dim sleep).
# The dry-run Yes/No safety popup always stays.

# --- v3.0 settings ---
# File brain: folders "find my cv" / "open file report" /
# "summarise notes" may search. ONLY these folders, secret-
# looking files invisible, programs/scripts never opened.
FILE_ROOTS = [
    r"C:\Users\%USERNAME%\Documents",
    r"C:\Users\%USERNAME%\Downloads",
    r"C:\Users\%USERNAME%\Desktop",
    r"C:\Users\%USERNAME%\Pictures",
]

# Phone link: phone Nova commands this PC over your Wi-Fi
# (POST /command on port 8765, same dry-run Yes gate).
# OFF until you turn it on AND invent a long token (16+
# characters, letters+numbers). Put the SAME token + this
# PC's Wi-Fi address in phone xs settings. Never share it.
PHONE_LINK_ENABLED = False
PHONE_LINK_TOKEN = ""
PHONE_LINK_PORT = 8765

# System tray icon (right-click menu by the clock).
# Needs: pip install pystray   (optional; cat menu works
# without it). No cmd window: run "pythonw main.py", and
# start-with-Windows already launches pythonw.
TRAY_ENABLED = True

# --- v3.1 settings: Skydive-like dive mode ---
# Agent tasks: "agent: ...", "open chrome then search cats
# then scroll down", "click the save button". Overall plan
# + your Yes first; Send/Delete clicks ask AGAIN; pay /
# password / shell refused. Esc or grabbing the mouse
# stops the task at once. Click/type/scroll need pyautogui.
DIVE_ENABLED = True

# Fast mode: smaller screenshots + Gemini LOW thinking in
# the agent loop / live watch. Same safety, quicker steps.
# Say "fast mode" / "normal speed" to switch live.
FAST_MODE = True

# Start while speaking: a SAFE first step (open a known
# app) starts from the partial transcript, ~1s in, while
# you keep talking. Never click/type/send from a partial.
PARTIAL_START = True

# Mouse takeover: if you grab/move the mouse mid-task,
# the agent stops and gives you back control.
TAKEOVER_STOP = True

# Max vision-agent steps per task before he stops honest.
AGENT_MAX_STEPS = 12

# Live screen watch ("watch my screen"): screenshot-diff
# every few seconds, Gemini only when the screen changed.
# Off by default, auto-off after these minutes.
WATCH_INTERVAL = 4
WATCH_AUTO_OFF_MINUTES = 10

# --- v3.2 settings: streaming vision ---
# "streaming vision" = he watches your screen as a live
# frame stream. Gemini Live API first (gemini-4-live, free
# tier, up to 1 frame/sec, proactive video, talk over him
# to interrupt) - needs:  pip install google-genai
# No SDK / Live fails = fast frame loop fallback (capture
# locally, Gemini only when the screen changed). OFF until
# you ask. "privacy pause" closes eyes+mic at once, game
# mode auto-pauses, "stop streaming" ends it. Agent task
# form: "stream and find the save button" (your Yes first,
# Send/Delete ask again).
STREAMING_VISION = True

# auto = Live if possible else frame loop. live / loop force.
STREAM_MODE = "auto"

# Frames per second sent (Live caps at 1). Diff-gating
# skips unchanged frames, so real sends are far fewer.
STREAM_FPS = 1.0

# Live mic: stream your voice to Gemini Live so you can
# talk/interrupt naturally (wake listener pauses meanwhile).
# False = frames only, interrupt via "Nova, stop".
STREAM_MIC = True

# Quota guard: hard caps per streaming session. Hitting
# one privacy-pauses him and says why; resume = fresh cap.
STREAM_MAX_MINUTES = 10
STREAM_MAX_FRAMES_PER_MIN = 30
STREAM_MAX_CALLS = 180

# Even on an unchanged screen, send one frame this often
# (seconds) so he never stares at a stale picture.
STREAM_HEARTBEAT_SECONDS = 15
