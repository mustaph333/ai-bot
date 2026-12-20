# Desktop Cat 💙 v3.3.0 — Nova on your PC, your own free AI agent, like bro

A small blue cat on your Windows desktop that works like bro:
**memory read before every reply → plan first (dry-run) →
your Yes → act → report → remember.** Short, warm, direct,
a little attitude. Built by bro for Isaac. Cost: **0 DH**.

```
No buttons. Click the cat → talk. Or just say "Nova, ...".
Drag it anywhere. Right-click it (or the tray icon) for the menu.
```

## What's new in v3.3.0 — Nova icon + autostart 🖥️

Isaac asked: *"make him icon in pc so if i start up pc
works automatically."* Done:

- **Real Nova icon:** `assets/nova.ico` (blue-cat head,
  16–256px) + `assets/nova.png`. Tray icon uses it too.
- **First run installs everything once:** Desktop icon,
  Start Menu entry, and autostart at Windows login
  (`Nova.lnk` in your Startup folder → `pythonw main.py`,
  no console window). A marker file (`.nova_installed`)
  means an icon you delete stays deleted.
- **One-click reinstall:** double-click **`Install Nova.bat`**
  in this folder (installs + starts Nova). Options:
  `python install_nova.py --no-autostart` / `--uninstall`.
- **Voice/menu:** say **"install desktop icon"** (plan +
  your Yes), or right-click Nova / his tray icon →
  *Install desktop icon + autostart*.
- **Settings toggle:** `START_WITH_WINDOWS = True` in
  config.py (default) keeps autostart on; `False` = never
  autostart. "stop starting with windows" removes
  autostart only — the Desktop icon stays.
- **No double cats:** a Windows mutex means double-clicking
  the icon while Nova already runs does nothing.
- Shortcut creation uses PowerShell + WScript.Shell (built
  into Windows); if that ever fails, autostart falls back
  to the old `DesktopCat.bat`.

## What's new in v3.2.1 — Nova wake name 💙

Isaac named him **Nova** (2026-12-20, phone + PC): say
**"Nova, open chrome"**, **"hey Nova, weather"**, or bare
**"Nova"** → "Yes, Isaac?" then your command. **Siri/x/xs
still wake him** as aliases, and an old config with
`WAKE_WORD = "siri"` still wakes on Nova. Menu/tray/brain
identity are Nova, xs the blue cat.

## What's new in v3.2.0 — streaming vision 👁

Isaac asked for true streaming. **"streaming vision"** and
he watches your screen as a live frame stream:

- **Gemini Live first:** one WebSocket to `gemini-4-live`
  (free tier), screen JPEGs up to 1 fps, proactive video
  (speaks when something important changes), mic streamed
  so you can **talk over him to interrupt** (barge-in).
  Needs `pip install google-genai`. Live video sessions
  rotate ~every 2 min upstream — he reconnects quietly.
- **Fast frame-loop fallback:** no SDK / Live fails = he
  captures ~2x/sec locally and calls Gemini only when the
  screen **changed** (fingerprint diff + 15s heartbeat).
  Seconds per step, honest gap vs Skydive, zero installs.
- **Agent while watching:** "stream and find the save
  button" — your upfront Yes, then he acts step by step
  from the stream. Send/Delete clicks ask **again**;
  pay/password/shell refused, typing secrets refused.
- **Privacy pause:** say "privacy pause" / "eyes off" (or
  right-click menu) — capture + mic stop at once, Live
  session closes. Game mode auto-pauses. "resume
  streaming" / "stop streaming" / "stream status".
  Voice interrupt: partial "stop" kills it mid-sentence;
  Esc too. Off until you ask, bubble shows he's watching.
- **Quota guard:** max 30 frames/min, 180 calls, 10 min
  per session (config `STREAM_*`). Diff-gating means real
  sends are far fewer; hitting a cap pauses and says why.

Honest limits: Live is 1 fps max, not video-rate; free
tier may use data to improve Google products (don't
stream banking/passwords — he never repeats secrets, but
frames still go to Google); mic streaming needs
sounddevice + headphones help (speakers can self-interrupt).

## What's new in v3.1.0 — dive mode, Skydive-like ⚡

Fast computer-agent mode, free Gemini version. Safety first:
overall plan + your Yes before a task, **extra Yes before
any Send/Delete click**, pay/password/shell refused, typing
secrets refused. **Esc stops. Grabbing the mouse stops.**
Saying "no, do X instead" corrects him mid-task.

- **Multi-step agent:** "open chrome then search cats then
  scroll down" / "agent: find the settings button" —
  screenshot → Gemini step → click/type/scroll/open, with
  screenshot-diff verify (unchanged twice = he stops honest).
  Click/type/scroll need `pip install pyautogui`.
- **Fast loop:** smaller screenshots + Gemini LOW thinking
  (`FAST_MODE`, say "fast mode" / "normal speed").
- **Start while speaking:** partial transcripts (~1s in)
  start a SAFE first step early — opening a known app —
  while you keep talking. Never click/type/send partial.
- **Live screen watch:** "watch my screen" — diff-checked
  every few seconds, Gemini only when it changed, one-line
  heads-up, auto-off in 10 min, never repeats passwords.
  "stop watching" ends it. Off by default.
- **Draw circle to teach:** right-click → "Draw circle to
  teach..." or say "draw circle", drag round the thing.
  He identifies it; tell him what to do, or "remember this
  as save button" and "click save button" works after.
- **Voice/type switch:** "type mode" / "voice mode",
  Ctrl+Alt+T / Ctrl+Alt+V, or right-click menu. Click
  follows the mode. Ctrl+Space still types.
- **Email draft dictation:** "draft email to Ahmed about
  rent saying I will pay Friday" — polished draft, saved
  to notes, copy after your Yes. He **never sends** email.
- **Find video frame:** "find frame where the goal happens
  and pause" — watches diff-gated frames, shouts when
  found, Space-pause only after your upfront Yes. 5 min max.
- **Shortcuts/routines:** "press ctrl+s", "shortcut copy",
  "scroll down"; "create routine called gym do open chrome
  then search workout", "run routine gym", "my routines".
  Built-ins: morning / study / video / game.
- **Game help:** "help me in this game" — screenshot coach:
  next move + FPS tip. Game mode silence still wins
  unless you ask directly.

Honest limits: partials are chunked Google recognition
(~1s lag), not true streaming; Gemini free quota applies
to agent/watch steps (diff-gating saves most calls);
vision clicks can miss — that's why plans, markers, extra
Yes, Esc and mouse-takeover exist. Watch/agent screenshots
go to Gemini only when you asked him to look.


## What's new in v3.0.1 — living-cat animation ✨

Exact blue-cat sprite untouched, overlays on top: blinking,
ear twitches, wagging tail, mouth opening with his voice,
head tilt following your mouse, happy bounce when a task
finishes, rising Zzz in sleep. ~30fps eased canvas, low CPU.

## What's new in v3.0.0 — Siri wake, screen helper, file brain, phone link 🎙️

Isaac renamed him **Siri** (2026-12-20): say **"Siri, open
chrome"**, **"hey Siri, weather"**, or bare **"Siri"** →
"Yes, Isaac?" then your command. **"xs" still wakes him**
too. Mishearings series/sorry only wake bare or before a
command ("sorry I am late" never does). He is xs the blue
cat, not Apple's Siri. Hearing is faster: shorter chunks,
shorter end-of-phrase pause, silence still backs off.

- **Screen helper:** "what is this error" / "explain this
  code" / "fix this code" — screenshot → Gemini quotes the
  error, explains in one plain line, safest fix step by
  step. Passwords/keys on screen are never repeated.
  Clicking still needs your Yes, always.
- **Game coach:** "fps settings for ARC Raiders" — local
  RTX 2060 1080p settings per game. "driver check" — safe
  advice only, "open driver page" opens official
  nvidia.com/drivers after your Yes. He never installs
  drivers, never runs shell commands.
- **File brain:** "find my cv file", "open file report",
  "summarise notes" — searches ONLY `FILE_ROOTS`
  (Documents/Downloads/Desktop/Pictures by default).
  Secret-looking files (config.py, .env, password/key/token
  names) are invisible; programs/scripts (.exe/.bat/.ps1…)
  are never opened by voice. Summaries are local first,
  Gemini-polished when a key exists. No delete/move/rename.
- **Phone link:** phone Nova → this PC over Wi-Fi. OFF by
  default: set `PHONE_LINK_ENABLED = True` and invent a
  long `PHONE_LINK_TOKEN` (16+ chars) in config.py, put the
  same token + this PC's Wi-Fi address in phone xs settings
  (PC link, port 8765). Token required, LAN only, commands
  go through the same dry-run Yes gate — dangerous still
  asks on the PC, delete/send/pay/password/shell refused.
  "send to phone ..." queues a line phone xs can collect;
  "phone link status" reports. Never share the token.
- **Tray + no cmd window:** optional tray icon by the clock
  (`pip install pystray`; quiet without it) with Talk /
  Type / Settings / Start with Windows / Close. Run
  `pythonw main.py` for no console; start-with-Windows
  already launches pythonw, so closing cmd never kills him
  when he starts that way.

## What's new in v2.9.3 — Gemini 4 Hydrogen brain

Brain upgraded to `gemini-4-hydrogen` first (free tier only), thinking MEDIUM, no temperature (Gemini 4 ignores it); falls back `gemini-3.8-flash` → `gemini-3.5-flash-lite` → `gemini-3.6-flash` on 400/403/404/410/429/503. Vision uses the same chain. Old config.py pinning 3.8 still gets Hydrogen first.

## What's new in v2.9.2 — Gemini model fix

`gemini-2.5-flash` 404s on new projects, so xs now tries `gemini-3.8-flash` → `gemini-3.5-flash-lite` → `gemini-3.6-flash` and sticks with the one that works. Exact Google error shown if all fail.

## What's new in v2.9.1 — mic fix for Python 3.15 🎤

Isaac's PC has Python 3.15 and `pyaudio` has **no wheel**
for it (wheels stop at 3.13), so pip tried to build it and
failed asking for Microsoft Visual C++. Fixed: the mic now
uses **sounddevice** (prebuilt Windows wheel, raw bytes, no
numpy needed). Install his ears with exactly:

```
pip install SpeechRecognition sounddevice
```

Click-to-talk and the "xs" wake word both record through
sounddevice now (16 kHz mono, falls back to 44.1/48 kHz if
the device refuses), wait for speech, stop after a short
pause. No mic libraries = typing still works, as always.
Old Pythons with pyaudio already installed still work as a
fallback, but never install pyaudio on 3.14/3.15.

## What's new in v2.9 — Siri-style, voice only ✨

Same as phone xs now: **no visible buttons**. Click the
cat to talk, or say **"xs, ..."** hands-free. The greeting
asks anime / ARC Raiders / neither and you **answer by
voice**. Right-click him for the hidden menu: Talk, Type
instead, Start with Windows, Settings (config.py), Close.

**Smooth Siri animation:** glowing blue rings pulse around
the blue cat — gentle breathing idle, expanding rings +
waveform bars while listening, brighter pulse while
speaking, rotating shimmer while thinking, dim ring in
sleep. Animation runs at a smooth ~20fps.

**Low-resource always-listen:** wake word now uses longer
chunks, longer pauses and backoff while nobody talks
(`WAKE_LOW_RESOURCE = True` default), so it costs far
less mic/CPU/network. Still pauses in game mode.

The dry-run **Yes/No safety popup stays** — that's not a
main button, that's your call before he acts.

## What's new in v2.8 — exactly the blue cat sheet 💙

Isaac said "like this exactly", so he IS the character
sheet now: transparent sprite cut-outs in `assets/`
(`pose-idle/wave/sleep/think/happy/angry.png`), not drawn
shapes. He **waves** on the startup greeting, goes
**happy** while speaking, **think** pose while waiting on
Gemini, **sleep** pose when idle 5 minutes or in game
mode, **angry** on a refusal/cancel, and bobs gently in
**idle**. Sprites arrive by auto-update too: they travel as
base64 text (`assets/pose-*.png.b64`, since the GitHub
push path only carries UTF-8), get decoded and
PNG-checked, then land as real `pose-*.png` files. If `assets/` is ever missing, he falls back
to the drawn blue cat — he never disappears.

## What's new in v2.7 — blue cat, final character 💙

Isaac's final pick: he's a **cute blue cat** — electric-blue
fur, pale blue/white belly and muzzle, pink inner ears, nose
and cheeks, big blinking eyes, wagging striped tail, gentle
bobbing. **Happy ^ ^ eyes while speaking**, **sleep pose**
(eyes closed, floating z's) when idle for 5 minutes or while
game mode holds him silent. Click/drag wakes him.

Other looks still there: `CHARACTER = "blackhole"` (black
hole in the universe, blue disk) or `CHARACTER = "cat"`
(orange cat) in config.py. Default: `CHARACTER = "bluecat"`.
Behaviour is identical for all three.

## What's new in v2.6 — black hole character 🕳️

Isaac's pick: he's not a cat any more, he's a **cute black
hole in the universe** — black sphere, glowing electric-blue
accretion disk shimmering around him, tiny twinkling stars,
pink cheeks, gentle floating bob. He blinks, gets **happy
^ ^ eyes while speaking**, and falls into a **sleep pose**
(eyes closed, floating z's) when idle for 5 minutes or
while game mode holds him silent mid-match. Click/drag
wakes him. Everything else — bubble, buttons, plan popup,
voice, safety — is identical.

Other looks: `CHARACTER = "cat"` (orange) in config.py.
(v2.7 default is now `"bluecat"`.)

## What's new in v2.5 — wake word "xs", game mode, briefing 🎙️

**Wake word:** say **"xs"**, then your command — hands free,
no clicking. *"xs, open chrome"* in one breath works too.
Speech-to-text hears the short word many ways (ex es,
excess...), the cat matches them all. Needs the optional
mic install: `pip install SpeechRecognition sounddevice` —
without it the wake word is quietly off and typing still
works. Short listen chunks, low CPU. Off switch:
`WAKE_ENABLED = False`. Change the word: `WAKE_WORD`.

**Game mode:** when ARC Raiders is running, the cat goes
silent + light — reminders, tips and greeting voice are
held in a queue, the wake listener pauses (zero FPS/mic
cost), direct replies are bubble-only. Exit the game and
you get one summary: *"While you played: ..."*. Detection
uses psutil if installed, else Windows `tasklist`. Force
it any time: `game mode on` / `game mode off` /
`game mode auto`. Off switch: `GAME_MODE = False`.

**Morning briefing:** first start of the day, after the
greeting, one short spoken briefing — today's anime drops
(Fri Tokyo Revengers, Sat Black Clover), Monday driver
check, today's reminders, one German B1 phrase. Once per
day only (date stored in memory.json). Say `briefing` any
time to hear it again. Off switch: `BRIEFING = False`.

Safety unchanged: wake-word commands go through the same
dry-run plan + your Yes, dangerous actions always ask,
delete/send/pay/password are refused outright.

## What's new in v2.4 — welcome greeting 👋

When the cat starts (PC open), bubble + voice say exactly:
*"Welcome back, Isaac. How is your day? Want to watch
anime, or play ARC Raiders?"* — with three buttons:

- **Anime** → confirm popup, then opens your anime site.
  By default it searches the web for `animenana` (the cat
  never invents a URL). Paste the real address into
  `ANIME_SITE_URL` in config.py to open it directly.
- **ARC Raiders** → confirm popup, then launches the game
  through Steam (`steam://rungameid/1808500`).
- **Neither** → "All good, Isaac." and quiet.

Once per start only — an auto-update restart won't greet
twice. Off switch: `GREETING = False` in config.py.

**Start with Windows:** since v3.3 Nova installs his
Desktop/Start Menu icons + autostart on first run (see
top). Tell the cat `start with windows` / `install
desktop icon` (plan first, your Yes) any time;
`stop starting with windows` removes autostart only.
Toggle: `START_WITH_WINDOWS` in config.py (default True).

## What's new in v2.3 — gaming, drivers, anime 🎮

Isaac picked the skills: **gaming-coach** (FPS first,
RTX 2060 settings per game type, quiet mid-match),
**driver-watch** (weekly driver check reminder Mon 19:00;
nvidia-smi + nvidia.com only, never third-party driver
sites, clean install only when fixing a problem), and
**anime-watch** (Mushoku Tensei, Re:Zero, Black Clover,
One Piece, Tokyo Revengers — zero spoilers, ever).

Weekly watch reminders seed themselves once and repeat:
drivers Mon 19:00, Tokyo Revengers Fri 19:30, Black
Clover Sat 16:30, anime check Sun 20:00. No duplicates
on restart/upgrade. Off switch in config.py:
`WATCH_REMINDERS = False`.

## What's new in v2.2 — skills 🧠

Bro gives the cat new skills from his side, like Gemini
API skills: short markdown playbooks in the `skills/`
folder. The cat reads the relevant one before answering
(all of them while they're few, keyword-matched as they
grow), and auto-update delivers new/edited skills — you
do nothing.

Starter skills: **money-guard** (check before paying,
scams, CIH retries, never share keys), **gaming-coach**
(FPS-friendly, game mode), **study-coach** (Python /
Django / German B1), **video-helper** (Triple Hook,
Dopamine Loop, keywords, covers for JINX XS),
**pc-helper** (safe fixes, never delete system files).

Say **`skills`** to list them, **`skill: money-guard`**
to read one.

## What's new in v2.1 — auto-update 🔄

Bro upgrades the cat from his side; you only restart.
On startup the cat quietly checks GitHub
(`mustaph333/ai-bot`, folder `desktop-cat/`) for a newer
version and, if there is one, downloads the new **code
files only**, verifies each one compiles, keeps a `.bak`
backup of every replaced file, then bubbles
*"Updated to vX — restart me."*

- **Never touched:** your `config.py` (your key),
  `memory.json`, `memory.md`, `notes.md`.
- **Offline or broken download:** nothing changes, cat
  runs as before. No error popups.
- **Off switch:** `AUTO_UPDATE = False` in `config.py`.
- **Hands-free:** `AUTO_RESTART = True` and the cat
  restarts itself into the new version after updating.

## What's new in v2

- **Dry-run plans**: before ANY action the cat shows its plan
  ("Plan: 1. Open app: chrome — Risk: safe — Do it?") and waits
  for your Yes/No. Turn off in `config.py` (`DRY_RUN = False`)
  and safe actions run directly — dangerous ones still ask.
- **Dangerous-action wall**: typing, clicking, key presses and
  reading your clipboard ALWAYS need your Yes. Delete / send /
  pay / password / shell are refused outright, even if the AI
  is tricked. Classification lives in `actions.py`, not the AI.
- **Screen vision 👀**: say `what is on my screen?` — the cat
  screenshots (Pillow), Gemini describes it. Say
  `click the save button` — it finds it, shows you the click
  plan, and clicks only after your Yes (needs `pyautogui`).
  It will not plan clicks on Pay / Send / Delete / passwords.
- **Stronger memory**: facts + preferences + notes + learned
  commands + reminders + recent chat, in `memory.md` /
  `memory.json`, re-read from disk before every reply — edit
  `memory.md` by hand and it knows immediately.
- **Bro personality**: verdict first, remembers you, one
  next-step suggestion when useful, gentle proactive nudges
  every ~45 min (off: `PROACTIVE_SUGGESTIONS = False`).
- **More hands**: notes (`note: ...`, `read my notes`),
  clipboard (`copy: ...`, `what's in my clipboard`),
  reminders that survive restart, `my reminders`.
- **Voice**: speaks replies in a nice free neural voice (deep male English); 🎤 talk to it optional.
- **Fast reflexes**: time, notes, reminders, open/search,
  screen questions work instantly — even with no key/internet.

## Setup (Windows, ~5 minutes, copy-paste)

1. **Install Python**: https://www.python.org/downloads/
   ⚠️ Tick **"Add python.exe to PATH"** on the first screen.
2. **Terminal in this folder**: open the folder, click the
   address bar, type `cmd`, press Enter.
3. **Install the two required libraries:**
   ```
   pip install -r requirements.txt
   ```
4. **Free brain key**: https://aistudio.google.com/apikey →
   **Create API key** → copy it. Free tier, no card.
5. **Give the key to the cat**: copy `config.example.py`,
   rename the copy to `config.py`, paste your key between
   the quotes. Never share it. (Already have `config.py`
   from v1? It still works — new settings have safe defaults.)
6. **Run it:**
   ```
   python main.py
   ```

### Optional extras (each is independent, skip any)

```
pip install pyautogui                    :: click / type / keys (after your Yes)
pip install pyttsx3                      :: offline voice fallback (no internet)
pip install SpeechRecognition sounddevice :: talk to the cat / wake word "xs"
```

### Voice (nice + free, on by default)

The cat speaks replies out loud using **edge-tts** — free
Microsoft neural voices, no API key (included in
`requirements.txt`, needs internet). One voice for every
reply: `en-US-ChristopherNeural` (deep male English).

Install / repair it any time with:

```
pip install edge-tts
```

No internet or edge-tts missing? It falls back to pyttsx3
offline if installed, else replies stay in the bubble.
Settings in `config.py`: `VOICE_ENABLED = False` mutes it;
`VOICE_NAME = "..."` forces any edge-tts voice name.

The cat runs fine with only `requests` + `Pillow`. Missing
optional libraries never crash it — that feature just says so.

## Talk to it

| Say this | Cat does |
|---|---|
| `what is on my screen?` | Screenshots + describes (read-only) |
| `click the save button` | Finds it, shows click plan, waits for Yes |
| `open chrome` / `open downloads` / `open youtube.com` | Opens it (plan first) |
| `search django tutorial` / `play lofi on youtube` | Search pages |
| `remind me in 10 minutes to drink water` | Reminder, survives restart |
| `my reminders` | Lists waiting reminders |
| `note: buy cables` / `read my notes` | Notes in `notes.md` |
| `copy: hello` / `what's in my clipboard` | Clipboard (read asks first) |
| `type hello world` | Types it — only after your Yes |
| `open chrome then search cats then scroll down` | Agent task, plan + Yes, Esc/mouse stops |
| `agent: click the settings button` | Vision agent loop, Send/Delete ask again |
| `watch my screen` / `stop watching` | Live watch, diff-gated, auto-off 10 min |
| `streaming vision` / `stop streaming` | Live frame stream (Gemini Live / frame loop) |
| `stream and find the save button` | Stream + agent acts, Yes first |
| `privacy pause` / `resume streaming` | Eyes+mic closed / reopen |
| `draw circle` | Circle a thing to teach him |
| `draft email to Ahmed saying ...` | Draft only, never sends |
| `find frame where ... and pause` | Video-frame hunt |
| `run routine morning` / `my routines` | Routines |
| `type mode` / `voice mode` | Voice/type switch |
| `no, do X instead` / `stop` / Esc | Correct / stop mid-task |
| `install desktop icon` | Desktop + Start Menu icons + autostart |
| `start with windows` / `stop starting with windows` | Cat opens itself at login, or stops |
| `remember that I study German at 21:00` | Learns a fact |
| `I prefer short answers` | Learns a preference |
| `when I say study time, open vscode` | Learns a command |
| anything else | Chats like bro. English or Arabic. |

## Safety (read once)

- **Plan before action.** Nothing happens silently.
- Allowlist only (`actions.py`). No delete, no sending, no
  paying, no passwords, no shell — refused in code, not just
  by the AI's good mood.
- Only opens apps **you** listed in `config.py`.
- Screenshots go to Google's Gemini API when you ask it to
  look. Don't ask it to look at passwords/banking.
- Every action is logged in `cat.log`. Your key stays in
  `config.py` on your PC; messages + memory go to Gemini
  to think. Don't tell it secrets.

## Files

| File | What it is |
|---|---|
| `main.py` | Start: `python main.py` — wires it all, dry-run gate |
| `cat_ui.py` | Floating blue cat + Siri rings + bubble + plan popup (tkinter) |
| `brain.py` | Gemini brain + bro personality + vision prompts |
| `actions.py` | Safe hands, risk classification, dry-run plans |
| `memory.py` | Learning: facts/preferences/notes/commands/reminders |
| `vision.py` | Screenshot (Pillow) + click-coordinate math |
| `router.py` | Instant local commands, no brain needed |
| `voice.py` | Ears (SpeechRecognition + sounddevice, optional) + mouth (edge-tts neural voice, pyttsx3 fallback) |
| `skills.py` + `skills/` | Bro's playbooks: loaded into the brain prompt, delivered by auto-update |
| `startup.py` | Welcome greeting (voice answer) + start-with-Windows |
| `dive.py` | Skydive-like agent: steps, diff, takeover, routines |
| `streamvision.py` | Streaming vision: Live API, frame gate, quota guard |
| `tests.py` | `python tests.py` — 122 checks, no GUI/Gemini needed |
| `config.example.py` | Copy to `config.py`, paste your key |
| `memory.md` / `memory.json` / `notes.md` / `cat.log` | Notebook, notes, audit log |

## Honest limits

- Vision click accuracy depends on Gemini; that's why you
  approve the plan and see the label before it clicks.
- Free Gemini has daily limits; if it stops answering, wait
  or make a second key. Later: Groq (fast) or local Ollama
  on your RTX 2060 — the brain is swappable.
- Ctrl+Space (type) works only while the cat is focused;
  clicking to talk always works. Wake word needs the mic
  install above.
- MCP server mode (Claude/Codex driving the cat) is the
  next step, after dry-run + vision prove themselves.
