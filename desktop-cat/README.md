# Bro v3.4.0 — professional voice assistant for your PC

Bro is a clean overlay assistant for Windows: an orb/bar with
live status (idle / listening / thinking / speaking / acting),
transcript, and inline Yes/No confirmations. Say **"Bro, …"**,
click **Talk**, or type. He answers "On it" instantly, does
the job, and confirms briefly.

Anyone can download and use Bro. There are no personal
defaults: on first run Bro introduces himself, asks what to
call you, asks which apps you use most (and detects common
installed apps), then gets to work.

## What Bro does

- **Apps:** "open Chrome", "launch Spotify", "close Discord"
  (closing always asks first — unsaved work).
- **YouTube / web:** "open up a YouTube mukbang",
  "play lofi on YouTube", "search for train times".
- **Email drafts:** "let my boss know I'm sick tomorrow",
  "draft an email to Sam about lunch saying…". Bro shows the
  draft, your Yes opens it in Gmail compose. **Bro never
  sends email** — you review and send it yourself.
- **Calendar:** "add dentist tomorrow at 3pm" opens a Google
  Calendar draft to review/save. "Move my meeting to Friday
  11am" opens Calendar search for that event so you open it,
  change the time, and save. Bro has no account access and
  never edits your calendar silently.
- **Dictation / edit:** "dictate: …" copies cleaned text to
  your clipboard after confirmation. "Make this shorter: …",
  "fix the grammar: …", "edit my clipboard" show the edit
  and ask before copying.
- **Memory:** "remember that…", "I prefer…", notes,
  reminders, taught commands ("when I say X, do Y").
  Memory lives in `memory.json` / `memory.md` on your PC.
- **Screen help / agent:** "what's on my screen?", "click
  the Save button", "agent: open Chrome then search cats
  then scroll down". Plan + Yes first; Send/Delete-style
  clicks ask again; **Esc or grabbing the mouse stops him**.
- **Chat:** with your own free Gemini key, ask anything.

## Safety

- Dry-run on by default: Bro shows his plan and waits for
  your Yes before any action.
- Send / delete / pay / post / password / shell are never
  done by Bro. Dangerous actions (close app, type, click,
  keys, clipboard read, drafts, calendar, update) always
  ask, even with dry-run off.
- Secrets are never typed, stored, or repeated.
- Only apps in your config (plus detected common apps) can
  be opened/closed — Bro never guesses a program to kill.

## Install (Windows)

1. Install Python 3.11+ from python.org (tick "Add to PATH").
2. In this folder: `pip install -r requirements.txt`
   Optional voice/agent extras:
   `pip install pyautogui pyttsx3 SpeechRecognition sounddevice pystray`
3. Copy `config.example.py` to `config.py` and paste your
   free Gemini key from https://aistudio.google.com/apikey
   (local commands work without a key).
4. Double-click **Install Bro.bat** — Desktop icon, Start
   Menu entry, and start-with-Windows, then Bro starts.
   Or just run `python main.py` (`pythonw main.py` for no
   console window).

Say "install desktop icon", "start with windows", or "stop
starting with windows" anytime. Right-click the bar or the
tray icon for Talk / Type / Settings / updates / Close.

## Settings & migration

Settings live in `config.py` (see `config.example.py`):
key, name, apps/folders, voice, dry-run, intro, wake word,
screen agent, tray, updates.

Upgrading from an older version? **Keep your `config.py`,
`memory.json`, and `memory.md`.** Bro reads the settings
that still apply, ignores removed ones, keeps your name,
facts, notes, reminders and learned commands, and migrates
old shortcuts/markers to Bro automatically. Updates never
touch your config or memory.

## Updates

Manual by default: say **"check for updates"**, then
**"update yourself"** (confirmation first). Only code files
are replaced, each verified before landing, with backups.
Set `AUTO_UPDATE = True` in config to check on startup.

## Privacy

- Your Gemini key stays in your `config.py` on your PC.
- Voice input uses the free Google speech API in short
  chunks (Talk and wake word). Set `WAKE_ENABLED = False`
  to turn wake listening fully off.
- Screenshots are taken only when you ask Bro to look at
  your screen or run a screen task, and sent to Gemini
  with your key. There is no screen watching/streaming.
- Actions are logged locally in `bro.log`.

## Files

`main.py` app · `ui.py` overlay bar · `router.py` natural
commands · `actions.py` safety gate/hands · `brain.py`
Gemini · `memory.py` profile/facts/notes/reminders ·
`voice.py` ears/mouth · `wake.py` "Bro" wake word ·
`dive.py` trimmed screen agent · `vision.py` screenshots ·
`startup.py`/`install_bro.py` icon/autostart ·
`tray.py` tray icon · `updater.py` manual updates ·
`tests.py` headless tests (`python tests.py`).
