# Bro — voice assistant for Android

**Bro** is a generic, core-only voice assistant anyone can
download. Clean professional overlay orb/bar (Idle /
Listening / Thinking / Speaking / Paused) with mic/screen
privacy indicators, Pause/Stop session controls and a
transcript caption — no character, no personal defaults.
Voice: **Edge Andrew only** (phone voice is emergency
fallback if Edge fails).

## Start session

Like a guided assistant session: open Bro, review the
mic/screen privacy consent, tick it, then tap **Start
session**. Bro says **"Listening. What would you like to
do?"** and listens continuously for plain commands — no wake
word needed inside the session.

- **Session OFF:** ● Mic OFF · ● Screen OFF. Bro does not
  listen and does not read or act on the screen.
- **Session ON:** ● Mic ON · ● Screen ON (screen only when
  phone control is enabled). Indicators stay on the
  overlay bar, session controls and notification.
- **Pause:** tap Pause, tap the orb, or say "pause
  session". Mic and screen actions pause until Resume.
  Screen off or low battery auto-pauses; Bro never
  auto-resumes.
- **Stop:** tap Stop or say **"stop"** / "stop session".
  The session ends, pending actions cancel, and the
  indicators go OFF. Tap the orb or Start session to begin
  again; long-press the orb for settings, drag to move it.

### Barge-in talk

While Bro speaks in an active session, the recognizer keeps
listening so you can cut in — say **"Bro, open WhatsApp"**
mid-answer and his voice stops and WhatsApp opens. Echo
guard, a 400 ms guard on his own voice onset, an RMS voice
gate and a command-starter / two-word rule stop TV, room
noise and his own echo cutting him off. **"Stop talking" /
"quiet"** interrupts speech only and keeps the session;
**"stop"** ends the session. The unfinished answer and your
interruption stay in conversation history, so "no, the other
one" has context and **"continue"** resumes from the cut
sentence. Expect about half a second to a second to cut in;
English barge-in is strongest, Arabic/French weaker.

**Free talk:** say "let's talk". Bro keeps one fixed generic
persona, replies in **1-2 sentences**, and ends with a short
follow-up question about half the time. Commands inside free
talk still get exact short confirmations. Say "command mode"
to leave.

Consent is explicit and separate from starting: ticking it
never starts the microphone or screen session by itself.
Read-screen stays on the phone; agent tasks may send masked
screen labels (never passwords) to Gemini with your key.

Start is one Allow flow (Start session -> Allow -> overlay/mic Allow -> session starts). Outside the app only a small circular animated orb floats — drag it anywhere, tap pause/resume, double-tap stop, long-press settings; only while a session is on and only over other apps, animation only while listening/speaking (low energy).

Version **2026.12.22.11** (code 53). Circular orb icon (transparent, no square tile), smooth vsync orb animation while listening/speaking only (static idle), preferred name pronounced correctly (Rais = rah-EES, never Rice). Updating over an older
install keeps your Gemini key, name, learned memory, accent
memory, favourite apps and settings — the package id is
unchanged on purpose.

## Updating (in-app Update button)

Settings → **Update Bro** → tap **Update**. One tap checks
GitHub (latest release of `mustaph333/ai-bot`, falling back
to `phone-cat/version.json`), downloads the newer APK,
verifies it is really a newer Bro (same package id, higher
version code), then opens Android's installer.

- **Never silent:** Android always asks you to confirm the
  install, and may first ask you to allow Bro to install
  unknown apps (Settings → Apps → Bro → Install unknown
  apps). Allow it, come back, and the installer opens.
- **Key/settings preserved:** the package id is unchanged
  and the update installs over the old version, so your
  Gemini key, name, learned/accent memory, favourite apps
  and settings stay. **Never uninstall first** —
  uninstalling deletes them.
- The new APK must be signed with the same key as the
  installed one or Android refuses it. If the check or
  download fails, Bro says why and nothing is installed.
- Publishing an update is automatic once the workflow in
  `.github/workflows/build-phone-cat.yml` carries the
  release step: every successful build publishes a GitHub
  Release tagged `bro-<version>` with asset `bro.apk` and
  `versionCode: <code>` in the notes, so
  `releases/latest/download/bro.apk` always answers.
  Actions artifacts alone are NOT downloadable in-app
  (they need a GitHub login/token) — that missing release
  was the old "Download failed (HTTP 404)". If no release
  exists yet, Bro now says "not published yet" in plain
  words and points to the manual Actions-artifact install
  instead of a bare 404.

## First run

Bro introduces himself, asks your name (skippable), then asks
which apps you use most — matched against your installed
launcher apps and saved as favourites. Change both anytime in
settings → **About you**, or replay the introduction there.
Existing installs: a name already in learned memory is kept,
so the introduction never re-asks it.

## Core commands (natural phrasing)

- **Navigate:** "go home", "open WhatsApp", "scroll
  down/up/left/right", "select the first result", "select
  Chats", "back", "recents", "close Instagram" (force-stop
  asks your yes first).
- **Bare apps:** "camera", "messages", "calculator",
  "browser" — or "open camera/messages/calculator/browser".
  "Search browser for …" opens a browser search.
- **Email draft — never sent:** "email my boss that I am sick
  tomorrow", "let my manager know I will be late". Bro opens
  a draft; you check and send it yourself.
- **Calendar:** "add a meeting tomorrow at 9am" opens the
  editor to confirm/save; "move my movie to Friday 11am"
  opens the calendar so you move it — Bro never edits an
  existing event silently.
- **YouTube:** "search YouTube for …", "open up a YouTube
  mukbang", "play lofi on YouTube".
- **Dictation/edit:** "start dictation" … "stop dictation"
  (typed into the focused field, else clipboard);
  "edit this: …", "rewrite my clipboard shorter" (result to
  clipboard, never sent/posted).
- **Phone control** (accessibility, opt-in): tap, type,
  scroll, back/home/recents, read screen (local only),
  WhatsApp send with spoken-yes confirm.
- **Local:** time, date, battery, weather search, timers,
  reminders, alarms, calculations, unit conversion, notes,
  memory ("what do you remember", "forget that").
- **Questions/chat:** Gemini with your own free key, learned
  memory, feedback lessons and a hard-question self-check.
  Current-fact questions open a live web search instead of
  inventing prices/dates/scores.

Every action gets an instant "On it" (with your name when
known) and a short confirmation, captioned under the
controls. After speaking, an active session returns to
"Listening — What would you like to do?"

## Safety

- Spoken **yes** required before sending, deleting, paying,
  posting, installing/uninstalling or granting.
- **Password fields are never read or typed into.**
  Dictation/edit refuse secrets and password screens.
- Secrets are never learned or stored. Read-screen text
  stays on the phone; agent screen labels are masked before
  Gemini. No microphone or screen session outside an
  active session.
- **"Stop" ends the session** and cancels pending actions.
  "Stop talking"/"quiet" only interrupts speech.
- Did-you-mean + accent learning: unclear speech gets
  "I heard X — did you mean Y?", and corrections are learned
  on the phone ("train my accent" for guided practice).

## Settings (core only)

Start/Pause/Resume/Stop session + consent · Gemini key ·
name/favourite apps/introduction replay · permissions ·
phone control · hearing behaviour/diagnostics (never starts
a session by itself) · learning/memory view/clear · reply style ·
accent/language · agent mode · reasoning budget/self-check ·
Edge Andrew test + phone emergency voice · assistant name ·
offline recognizer/noise gate · health/version · start/stop.

Removed in the core-only build: companion/alive behaviours,
notification announcing, camera/screen vision, usage-pattern
watching, sentry, automation routines, offline answer cache,
multi-task chaining, voiceprint, and all personal defaults.
Those files are parked outside the build, not shipped.

