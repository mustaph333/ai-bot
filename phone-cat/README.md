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

Consent is one clear Allow: tap Start session, tap Allow
in the dialog, then Android's overlay/microphone Allow
screens run in order and the session starts by itself.
The settings checkbox only shows/revokes that consent.
Outside the app only a small circular animated orb
floats — no bar, text or buttons. Drag it anywhere; it
snaps to the nearest edge and remembers its place.
Tap = pause/resume, double-tap = stop session,
long-press = settings. It shows only while a session
is on and only over other apps — never idle, never
doubled over Bro's own home/settings.
Read-screen stays on the phone; agent tasks may send masked
screen labels (never passwords) to Gemini with your key.

Version **2026.12.22.12** (code 54). Updating over an older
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

---

## Legacy history below — removed features, not current

Everything below this line documents older versions. It is
kept as history only; none of it describes the current
core-only Bro build above.

# xs phone cat — blue cat for Isaac's Android (Galaxy S9)

Floating blue cat on your phone, same xs as the PC. **Voice only — no buttons,
no chat panel.** Just the cat, floating with a smooth Siri-like blue glow:
tap him to pause/resume, drag to move, long-press for settings.
**Nova works immediately, no download** (2026-12-21, version
2026.12.21.2): screen on, say **"Nova"**, **"Nova, open WhatsApp"**
or just the command — always-hear fallback, English wake pinned,
Nova mishearings (Noah/Nora/no va) count. Optional one-time setup:
settings → **How he listens** → **Download Nova wake model**
(~41 MB, Wi-Fi) only adds offline screen-off Bixby ears + lower
battery. **Voice: Edge Andrew only** — Gemini cloud voice removed;
phone voice emergency only if Edge fails. He is Nova, xs your
blue cat. PC cat is Nova too. Mic beep muted.

## What he does
## Animation (2026-12-20, version 2026.12.20.1)

The exact blue-cat sprite is untouched; living-cat overlays
draw on top at ~60fps with eased motion: blinking, ear
twitches, a wagging tail, mouth opening with his voice,
head tilt following your touch, a happy bounce when a task
finishes, and rising Zzz while asleep.

## Companion (2026-12-20, version 2026.12.20.5)

Settings → **Companion** — every part has its own switch.

- **Unlock talk:** unlock the phone and xs greets you (varied,
  mood-toned), adds one useful thing he knows — today's
  reminder, your usual app now, low battery, heavy scroll
  day, anime drop, German, focus offer — asks "Instagram,
  WhatsApp, or what do you want to do?" and listens. Answer
  with any command, "yes" for the offer, or "nothing".
  Cooldown: every unlock / 30 min (default) / 2 hours /
  morning only. Nights quiet. Morning first unlock keeps
  the briefing and asks your **3 goals** if none are set.
- **Unlock message check:** if WhatsApp messages or Instagram
  reels queued while the phone was locked, unlock greets
  with those first — counts + senders only, never message
  text (codes stay masked) — "You have 3 new messages in
  WhatsApp from … Want to check?" Say **yes** and he opens
  the exact chat/reel; **no** ignores that app and asks the
  other one, then the normal Instagram/WhatsApp greeting
  follows. Naming the other app switches to it; "reply …"
  uses the usual spoken-yes reply confirm. Each message is
  asked once only (no duplicates across unlocks), held up
  to 2 hours while locked, nothing is read aloud on the
  lock screen, nights stay quiet, and genuinely new
  messages are not hidden by the greeting cooldown (the
  check itself resets it). Switch: settings → Companion →
  "On unlock, tell new WhatsApp/Instagram first". Needs
  **xs messages** notification access (4c).
- **Scroll guard:** continuous Instagram/TikTok/YouTube
  (plus Facebook/X/Snapchat/Reddit) check-ins at **15 / 30 /
  45 minutes** (10 / 20 / 30 during focus), escalating but
  kind, offering break / German / video idea / snooze /
  keep scrolling. Daily totals on-phone: say **"scroll
  report"**; heavy days get an evening report. Needs usage
  access for true continuous time; without it, phone
  control's foreground app still tracks stretches.
- **Daily plan:** "my goals are …" (3 goals), "daily plan",
  "goal one done", **evening check** 20:00–22:00 (which
  finished + mood), **night recap** 21:00–23:00 with goals,
  scroll, weekly spend, mood, journal and tomorrow's
  first step.
- **Learn-before-scroll:** opening a scroll app gives one
  German phrase or Django quiz bite first (max 4/day,
  90-min cooldown). He cannot block the app — the bite is
  a pause, not a lock.
- **Money guard + shop helper:** opening Temu/AliExpress/
  Amazon/Jumia/Avito/SHEIN/eBay speaks your weekly spend
  (4h cooldown). "compare prices for …" gives Avito/Jumia-
  first advice + verdict and opens a Morocco price search;
  "should I buy …" already existed. No live price is invented.
- **Reel coach:** "save reel idea …", "my reel ideas",
  "reel coach", "reel hook for …", "caption for reel …" —
  Fusha hooks/captions saved to notes.
- **Family:** birthdays today/this week in the morning
  greeting + "family today" with call reminder and saved
  gift idea ("gift ideas for …" already existed).
- **Health:** step counting (allow activity permission in
  Companion settings), "i slept 7 hours", "health status",
  workout plans already existed. Water 2h + posture 1h
  nudges daytime, prayer heads-up 10 min before (cached
  Tangier times).
- **Security:** "scam check …" scans a link/message locally
  (short links, scam words, fake brand sites) and incoming
  message announcements warn when scam signs appear;
  "security status" reports phone-control / message-alert /
  usage-access state. He never opens the link for you.

- **Alive + quiet genius (2026.12.20.4):** xs has moods and
  energy from time of day, how much you talked, logged
  mood/sleep, scroll and battery — playful mornings, calm
  evenings, **gentle when you seem tired** (late night,
  little sleep, long scroll, low battery: shorter, kinder,
  no lectures). He jokes (own pack, rotated), celebrates
  wins with a bounce + praise (goal done, focus done,
  agent/multi-task done, lead done, promise kept),
  remembers **yesterday** (daily snapshot: goals, scroll,
  swap, wins, mood, journal — first greeting of the day
  says it once; "yesterday recap" anytime). **One-button
  day:** morning unlock offers the prepared day — goals
  left, reminder, family, money lead, swap target,
  battery — say **yes** or **"day plan"**. **Scroll swap:**
  "log german 10 minutes" / "log code 20" / "log video 15"
  against scroll minutes, **streak** of days with 10+
  swap minutes ("scroll swap"); focus sessions credit
  automatically. **Money maker:** one Tangier shop lead
  per day (rotating shop types) with a ready pitch —
  "money lead", "money pitch", "lead done"; local only,
  he never contacts anyone, you approve and send.
  **People/promises/prices memory:** "remember promise …",
  "my promises", "promise done", "price of … is … dirham",
  "what price was …", "note about <name> …",
  "people memory" (secrets refused). **Quiet genius:**
  proactive lines are value-scored (birthday today, dying
  battery, tired+late, long scroll, promise due, goals
  open, streak at risk, money lead) and only a **golden
  moment (score 70+)** speaks — max 3/day, 90-minute
  cooldown, same moment never twice a day, nights silent
  except battery/tired. Everything else stays silent.
  Switches: settings → Companion → **Alive** / **Quiet
  genius** / **Money maker** / **Scroll swap**; voice
  "alive status", "quiet genius on/off", "alive mode
  on/off". Brain prompt carries his mood/energy too.

- **Max automation (2026.12.20.5):** xs does the steps,
  Isaac says yes only on **send / post / pay / delete**.
  **Routines:** "create routine called morning do weather
  then briefing then open whatsapp", "run routine
  morning", "my routines", "delete routine morning"
  (delete asks yes; max 8 steps, 20 routines).
  **Research:** "research on youtube black holes" /
  "research on instagram anime edits" — he opens the app,
  taps search, types, taps the first result, scrolls
  reading screen text (secret-masked, password screens
  stop him), summarises with Gemini and saves the idea
  to reel ideas + notes. Needs phone control on; apps
  that hide text get an honest "could not read".
  **Auto-reply drafts:** new WhatsApp/Instagram messages
  get a drafted reply in Isaac's voice — "Draft reply to
  X: … Say yes to send" — yes sends, no drops it, "reply
  …" uses his own words. The code-masked message text
  goes to his own Gemini key for the draft; scam-looking
  messages never get a draft. **Post reminders:**
  "schedule post reel tomorrow at 6 pm", "my posts" —
  he reminds at the time; posting still needs his yes.
  **Daily queue:** "add to queue …", "my queue", "run my
  queue" — tasks run in order captioned, dangerous
  send/post/pay/delete steps ask one yes up front and
  confirm again in their own flow. Switches: settings →
  Companion → **Automation** (master + routines / drafts
  / research / post reminders / queue, all default on);
  voice "automation status".

## Improvements (2026-12-20, version 2026.12.20)
- **Wake name Nova (version 2026.12.20.6):**
  "Nova / hey Nova / ok Nova" + anything after = command;
  bare "Nova" → "Yes, Isaac?" + listen. Siri/x/xs remain
  wake aliases on phone and PC. An old
  saved phone name "Siri" migrates to Nova once. Mishearings
  "series"/"sorry" wake him only bare or before a command starter
  ("sorry, open WhatsApp"), never in chat ("sorry I am late").
  Name is editable in settings → **Nova — wake name, hearing,
  health** (default Nova). Caption shows the name.
- **Hearing:** faster partials (shorter silence tolerance, one-word
  commands like "Nova, weather" trigger on the partial), noise
  gate ignores near-silent room/TV strays (toggle), offline
  recognizer toggle — **only tick it after downloading offline
  English** (settings button opens voice-input settings; without
  the pack, prefer-offline kills hearing, so it defaults off).
- **Speed:** filler "Hmm…" at 800ms, common easy answers served
  instantly from the on-phone cache (no quota; hard/grounded/
  free-talk follow-ups always fresh), grounding fetch runs in
  parallel with memory/history prep, sentence-by-sentence TTS
  with next-sentence prefetch (already).
- **Brain/memory:** web-search grounding prompt (current facts
  only from live data or a live search — Avito/Jumia first for
  Morocco prices, never invented), weekly long-memory summary
  (say **"weekly memory"**; totals also folded into the prompt),
  self-check on hard questions (already, quota-capped).
- **Voice/animation:** smoother rings, speaking waveform follows
  estimated voice energy of the spoken text; voice chain
  Edge Andrew only -> phone emergency.
- **Reliability:** settings top shows **Version 2026.12.20** and
  the **last crash/error line** (screenshot both for bro), health
  status + **Share health log** (no key/secrets), **Check for
  update** opens GitHub builds (install newest green over old;
  key/settings stay).

- Floating overlay cat (poses: idle, wave, happy, think, sleep, angry sprite set)
- **Screen on = listening** (glowing rings pulse + waveform bars react to
  your voice). **Tap = pause listening, tap again = resume** (tap-only mode:
  tap = talk, tap again = stop). **Long-press = settings**.
- Smooth animation: breathing idle, pulsing glow while listening/speaking,
  shimmer while thinking, dim when asleep — states ease into each other.
- A small caption under the cat shows what he heard/said, then fades away.
- Greeting: "Welcome back, Isaac. How is your day? Want to watch anime, or play ARC Raiders?"
  — **once per start and max once per 6 hours** (persisted), so service
  restarts never re-greet. Anti-spam: identical speech is deduped for
  30 seconds, new speech cancels the previous (single queue), and the
  wake loop ignores his own voice.
  - Say **"watch anime"** → browser search for animenana.
  - Say **"ARC Raiders"** → he says honestly it's a PC game and opens its Steam page.
- Brain: Gemini with **your own free key**, entered in the app, stored only on the phone. Model chain `gemini-4-hydrogen` first (free tier only; thinking LOW fast / MEDIUM balanced / HIGH max-smart and hard questions, no temperature — Gemini 4 ignores sampling controls) → `gemini-3.8-flash` → `gemini-3.5-flash-lite` → `gemini-3.6-flash` on 400/403/404/410/429/503. Vision/eyes use the same chain. Exact Google error shown if all fail. Hearing: "x"-centred variants (x/ex/eggs/axis/hey x… plus xs), top-3 recognition alternatives, longer silence tolerance.
- Memory: say `remember ...`, he saves it on the phone and uses it in answers. Say `my notes` to hear them.
- **Learning (Siri-like, on by default):** after each chat he extracts
  durable facts, preferences, routines and corrections (local rules +
  a Gemini pass when a key is present) and saves them **on this phone
  only**. Relevant memories go into his brain prompt, so answers use
  what he learned. He also learns command aliases from corrections
  ("no, open X" teaches him what the last phrase meant; or teach
  directly: "when I say <phrase>, open <app>") and your favourite
  apps / usual times from use. **Secrets are never stored** —
  passwords, keys, card numbers, codes are refused at every layer.
  Say `what do you remember`, `forget that`, `forget everything`,
  `stop learning` / `start learning`. Settings → **Learning** has the
  on/off toggle, **View learned memory** and **Clear learned memory**.
- **Bro brain:** his Gemini prompt carries bro's personality (warm
  big-bro, short plain answers, verdict first, honest split, never
  invent, one question when stuck, proactive one-line suggestions),
  Isaac's profile (Tangier, developer-in-Europe goal, JINX XS videos,
  anime favourites, ARC Raiders, German B1) and skills knowledge
  (money guard, video hooks, RTX 2060 gaming, anime schedule).
  Recent conversation is kept for follow-ups ("and tomorrow?",
  "what about him?"). **Honest limit: he is Gemini + memory/skills,
  not literally bro** — no access to bro's chats, accounts, files or
  tools. Phone control + message alerts (below) work only if you
  switch those Android permissions on, and only on your voice
  commands / new-message announcements — still not system-wide
  Siri control.
- **Free-talk human mode (default for chat/questions):** talk to
  him like a person — natural replies of 2-5 sentences with light
  humour and emotion, opinions said plainly, small talk, stories
  told properly, advice like bro (honest split + one next step),
  and a follow-up question sometimes. No robotic lists unless you
  ask for one. He remembers the topic (last 12 exchanges in chat
  focus) and refers back to it. Say **"let's talk"** or
  **"free talk"** to enter chat focus — conversation first, even
  greetings and loose phrases become chat instead of canned lines
  or "unknown command"; say **"command mode"** to go back. Clear
  commands (open, tap, type, timer, weather…) still work inside
  free talk and always get **short confirmations** — only brain
  chat gets human-length replies. Settings → **Free talk** →
  reply style **Human** (default) / **Short** (quick 1-3 sentence
  answers). Streaming feel: every voice already speaks sentence
  by sentence (next sentence fetched while one plays), and if
  Gemini takes over ~2 seconds in Human style he says a short
  "Hmm…" first so the silence does not feel dead. Honest limits:
  still a second or two of thinking delay, free Gemini quota can
  run out for the day, and hearing your accent is still learning.
- **Nova abilities, no key/quota:** time/date, battery %, Tangier
  weather (Open-Meteo, free, no key; "weather", "weather tomorrow"),
  timers ("timer 5 minutes"), reminders ("remind me in 10 minutes
  to …", "my reminders", "cancel timer") with notification + voice,
  alarms via the system clock app ("set an alarm for 7 am" — you tap
  save there), calculations ("what is 12 times 8", "15 percent of
  200"), unit conversion ("10 kilometers in miles", "30 celsius in
  fahrenheit"). **"stop" interrupts him mid-speech.**

- **Eyes — camera + screen vision (Jarvis):** say **"what is
  this"**, **"look at this"** (add "and tell me the price" for a
  specific question), **"read this"** (OCR — reads the text in
  the photo out loud) or **"translate this"** / "translate this
  to french" and the **system camera** opens — you frame and tap
  the shutter (no camera permission for xs), Gemini vision (your
  key, same model chain) looks and he answers out loud. The
  photo lives in app-private cache only, is sent once, then
  **deleted** — never gallery, never learned. Say **"explain
  this screen"** / "what is on my screen" and he explains the
  current screen: masked accessibility text plus, on **Android
  11+**, an in-memory screenshot (never a file). Isaac's S9 on
  Android 10 has no accessibility screenshot, so there it is
  **text-only** and he says so when unclear. Password fields are
  never read, and if one is on screen **no screenshot is taken
  at all**; codes/keys/long numbers are masked before anything
  is sent, and the prompt forbids repeating a visible secret.
  "Read screen" is unchanged: local only, nothing sent. Settings
  → **Eyes** has camera/screen/screenshot toggles (all on by
  default, command-only) and **Test eyes — take a photo**.
- **Comprehension (no random replies):** every heard phrase goes
  through an intent router before the brain — open app, call,
  search, weather, timer, reminder, alarm, battery, time, date,
  memory/notes, sleep, stop, greeting, maths — and only true
  questions/chat reach Gemini (with the heard text + last 8
  exchanges; prompt orders: answer exactly what was asked, ask
  one short question if unclear, no random topic jumps).
  A mishearing dictionary fixes accent/recognizer slips
  ("whats app" → WhatsApp, "ark readers" → ARC Raiders,
  "whether" → weather, "remind her" → remind me…), and
  corrections you confirm ("did you mean…? yes", "no, open X")
  are learned into it on the phone. Recognition alternatives
  (top 5) + confidence scores are checked hard (2026-12-21):
  unclear pronunciation/spelling ALWAYS gets **"I heard X —
  did you mean Y? Say yes or no"** — rival intents, low/medium
  confidence chat/questions, garbled phrases, unknown commands
  and near-miss command words ("wether tomorow") all ask with
  his best-guess candidate, never a random answer, never
  silent ignore (a stray near-miss word gets the question as a
  caption + pending yes/no). **Yes** = do it + learn
  heard → meant. **No** = "what did you mean?" — say the
  correct phrase, he learns heard → correction and does it.
  Repeating the correct phrase instead of yes/no also teaches
  him. Nothing usable at all = "what did you mean?" + learn.
  A command-looking phrase is never answered with chat. Caption always shows
  **Heard: "…" → understood: "…"** then the action/answer.
- **Accent learning — he masters YOUR accent:** every
  correction ("did you mean…? yes", "no, open X",
  "no I said X"), every training repeat and every fuzzy
  command that works is stored on the phone as
  heard → meant with a count, applied before routing and
  stronger each repeat. Say **"train my accent"**: he
  prompts 10 common commands one by one, you repeat, he
  learns recognizer-output vs target and scores you %.
  **"accent progress"** reports phrases learned + best/last
  training score. Settings → **Hearing** shows the count,
  **View accent memory** lists heard → meant (xN),
  **Clear accent memory** wipes it. Secrets never stored.
  Mishearing dictionary covers Moroccan-accent English
  (obin/oppin → open, wether → weather, watsap → WhatsApp,
  taimer, brefing, clothes/claus instagram → close…),
  edit-distance fuzzy matching fixes near-miss command
  verbs/apps (unique match only — ambiguous = he asks),
  and basic Darija/Arabic commands work: "aftah whatsapp",
  "chno l jaw" (weather), "sedd instagram" (close),
  "افتح واتساب", "شنو الجو", "ذكرني".
- **Listening language:** settings → Hearing, or say
  **"listen in arabic / french / english"**. Auto (default)
  starts English (US) and rotates English (UK) → Arabic
  (Morocco) → French only when a session clearly heard
  speech but matched nothing — silent cycles never rotate,
  so always-hear stays stable. English (UK), Arabic and
  French can be pinned.
- **Smart brain — reasoning budget (default Balanced):**
  hard questions are detected automatically (why/how, plans,
  compare, code, maths, money, multi-part) and get deeper
  Hydrogen thinking (MEDIUM, HIGH when very hard or in
  **Max smart**) plus a **critic self-check pass** — a second
  Gemini call that checks the draft for wrong facts, maths,
  money/code mistakes and invented numbers, and only the
  corrected answer is spoken. **Fast** = LOW thinking, quick
  answers, no critic (hard questions still think deeper).
  Quota guard: self-checks are hard-questions-only, capped
  per day in settings (default 20/day, switchable off), so
  they cannot eat the free quota. Voice: `fast mode` /
  `balanced mode` / `max smart mode`. **Grounding:** news,
  scores and weather questions fetch live data (BBC /
  TheSportsDB / Open-Meteo) into the prompt first; price and
  latest-fact asks open a web search instead of inventing a
  number or date, and the brain is ordered to state
  uncertainty. The caption shows **confidence** (high /
  medium / low + why) and whether he self-checked.
  **Feedback learning:** say `good answer`, `bad answer`
  (add "because too long" etc.) or `wrong` after an answer —
  he saves a style/topic lesson on the phone and obeys it
  later (settings → **Smart brain** shows lesson count,
  clear button). **Memory retrieval** ranks learned facts by
  relevance + type + freshness, contradictions replace the
  old value ("actually I live in Agadir now"), and only the
  relevant notes/history exchanges join the prompt.
  **Ambiguous questions** ("what about him?" cold, "compare
  X" with no second side) get one clarifying question
  instead of a guess. Filler "hmm…" after ~1.2s, weather
  cached 30 minutes, local commands instant, TTS speaks
  sentence-by-sentence with next-sentence prefetch.
  "Let's talk" free talk always stays human. All free —
  same Gemini key, no paid anything.
- **Do anything — agent mode:** an unknown command is no
  longer "I don't know": Gemini plans max 8 steps using
  only open app / tap text / type / scroll / back / home /
  recents / search / wait / read screen / close app / say,
  and xs executes them one by one through phone control,
  captioning each step. **Every step is verified** against
  the screen afterwards (did it actually change? did the
  typed text land?): a failed or no-change step triggers
  **one replan** from the current screen — completed steps
  are never repeated — and a second failure stops honestly
  saying where. Dangerous taps (send/delete/pay/
  install/uninstall/allow) always ask your spoken **yes**
  first and are never replanned around, **"stop"** cancels
  anytime. Needs phone control on + Gemini key; switch in
  settings → **Do anything**. Screen texts sent to the
  planner are masked (codes hidden), passwords never
  planned or typed.
- **Proactive, light:** morning first unlock (5:00–12:00) he greets
  once a day with Tangier weather + today's reminders + anime drop
  (Black Clover Sat 16:30, Tokyo Revengers Fri 19:30) + your usual
  app if he has really learned one. Low battery (20/15/10%) he warns
  by voice once per level per day, unplugged only. No other nagging.
- No idle sleep: while the screen is on he keeps listening and the
  rings keep pulsing. Sleep pose only after you say "sleep".
- **Bixby-like "Nova" wake (default, 2026.12.20.7)** — Isaac:
  "i want him to hear like bixby". Honest split: Bixby uses a
  Samsung low-power wake chip normal apps cannot touch, so Nova
  uses the closest free route: an **offline keyword spotter**
  (Vosk small English model, grammar restricted to "nova" /
  "hey nova" / "ok nova" + [unk], Apache-2.0, no account/key)
  that hears only his name, chimes, then opens the normal
  recognizer for the command. Setup once: settings → **How he
  listens** → **Download Nova wake model** (~41 MB download,
  71 MB on phone, SHA-256 verified, app-private; delete button
  frees it). **No download is needed to use Nova:** until
  downloaded — or if the ear ever fails — he falls back to
  always-hear while the screen is on (English wake pinned,
  no language rotation away from English; Noah/Nora/no va
  count as Nova), so "Nova", "Nova, open WhatsApp" and plain
  commands work immediately. The model only adds offline
  screen-off ears + lower battery. **Low battery:** mic stays open (mic dot shows) but the
  decoder only runs while there is sound (energy gate +
  adaptive noise floor + 0.6s pre-roll), so silence is cheap;
  speech/TV wakes the decoder and can false-trigger (sensitivity
  **Low/Normal/High** in settings). **Screen off:** toggle on by
  default like Bixby (microphone foreground service + partial
  wake lock only in the dark); pauses at **20% battery or less
  unplugged** screen-off (10% screen-on), tap-pause, spoken
  "sleep", while he speaks/thinks, and during voice enrollment.
  Wake audio never leaves the phone and is never saved.
  Researched alternatives: openWakeWord is smaller (~2.8 MB
  models, "Nova" models exist) but downloads need a sign-in on
  openwakeword.com (personal/non-commercial), so Nova cannot
  fetch one himself — a future upgrade if Isaac downloads a
  model; Porcupine custom keywords need Picovoice's paid tier.
  Samsung battery tip still applies: if the ear dies screen-off,
  set xs Battery → **Unrestricted**.
- **Always hear** — Isaac's orders 2026-12-18 ("just make
  it x and always hear", then "when he is idle not listening i want
  him to listen as long my screen is on"): continuous listening
  loop for the whole screen-on time, mic restarts 0.8s after each
  phrase, error or no-match (no backoff growth), plus a **5-second
  watchdog** that restarts the recognizer if no session is active
  and he is not speaking/thinking. Screen-on/unlock resumes
  instantly with a "Listening…" caption. ONLINE recognizer, beep
  muted. **Only stops:** screen off, tap him (pause; tap again to
  resume), say "sleep" (5 minutes, tap wakes sooner), while he is
  speaking, voice enrollment holding the mic, or battery **10% or
  less** unplugged (charging / above 10% resumes by itself).
  Opening another app does not pause him.
  Every clear phrase (2+ words, or sleep/notes/anime) is treated
  as a command/question with no wake word; a leading "x"/"xs" is
  stripped, bare "x" gets "Yes, Isaac?", single stray words and
  his own TTS echo are ignored, and the caption shows what he
  heard (live partials too). On start he shows "Always hearing
  you — just talk". Settings: **Bixby-like "Nova" wake /
  Always hear / Wake word "x" / Tap only** — an explicit pick sticks across updates; the
  one-time default only overrides older choices.
  - **Wake word "x"**: he still listens whenever the screen is on,
    but only phrases starting with x/ex/eggs/axis/hey x (xs
    variants kept) count. Same stops and restart.
  - **Tap only**: zero idle battery, mic opens only on tap.
  **No beep:** around every mic start/end xs mutes the system +
  notification streams for 1 second and restores their exact prior
  mute states (a stream you muted yourself stays muted; overlapping
  starts extend the window). The ringtone stream is never touched, so
  calls still ring. Best-effort: an OEM recognizer beeping on some
  other stream cannot be silenced this way, and Android's green mic
  dot always shows while he listens.
- **Voice recognition — "Teach xs my voice" (enrollment only):**
  settings records 3 short samples (overlay recognition paused, so
  only one mic user at a time) and stores a simple voiceprint
  (pitch + spectral bands) **only on this phone**. The live
  **Only my voice gate is paused/disabled**: parallel AudioRecord
  capture beside SpeechRecognizer conflicts on Isaac's Galaxy S9
  and broke hearing/answering. No parallel capture runs and no
  "voice check unavailable" caption appears; xs answers any clear
  voice for now. **Forget my voice** deletes the saved print.
- **Test hearing:** settings button starts one listen session in
  any listen mode, caption **Say: open WhatsApp**, then reports
  **Heard: "…"** and executes the command.
- Voice (2026-12-21): **Edge Andrew only** (Microsoft neural
  Andrew, free, **no key and no quota**, just internet —
  unofficial Edge Read Aloud service, Microsoft may change it;
  new host first, IPv4-first connect; **Test Edge Andrew voice**
  in **3) His voice**). **Gemini cloud voice removed** (crash/
  quota path gone, no voice picker). **Phone voice emergency
  only** if Edge fails; exact Edge failure reason shows once.
- **Sentry mode + multi-task (Jarvis reel ideas):** say
  **"sentry mode on"**, lock the phone and put it down. While
  armed and the screen is off/locked, sustained motion
  (someone picks it up and moves) triggers a loud alarm
  (switchable, 30s), a **front-camera photo saved on the
  phone** (needs **Allow camera** in settings → Sentry;
  without it he alarms/logs with no photo), coarse location
  in a local alert log, and a high-priority notification.
  10-second grace after arming/locking, 8-second entry delay (unlock in time and nothing fires), one alert per 5 minutes.
  Disarm: **"sentry off"**, tap the cat, settings switch, or
  unlock the phone. **"sentry status"** reports state.
  Alerts stay **on the phone** unless you type your **own**
  Telegram bot token + chat id into settings (stored only
  on the phone, never hardcoded/logged; leave empty =
  local only) — then the photo + location go to your
  Telegram. Settings also has **Share last sentry photo**.
  **Multi-task:** several commands in one breath —
  "remind me to call Jack at 4, add milk to shopping list,
  flashlight on and what is 20 percent of 140" — split on
  commas/"then"/"and", run in order, captioned Task 1/4…,
  dangerous steps still ask your yes (queue waits), "stop"
  cancels the rest. Every segment must be a real command or
  nothing splits, so chat/free text ("remember milk and
  eggs") and single flows ("open whatsapp and tap chats")
  are never chopped. Switch in settings → Sentry.
- **Usage patterns — your usual apps:** xs watches which
  app is in front (package name only, via phone control;
  dialogs/keyboards debounced out) and learns opens by
  hour/weekday, average session length, and A→B sequences
  ("after WhatsApp he usually opens Instagram"). Allowing
  **usage access** backfills the last 7 days once; older
  "apps xs opened" counts import too. Say **"my usual
  apps"**, **"what do i normally open now"** or **"open my
  usual app"**. At the usual time, on the home screen, he
  suggests the predicted app (spoken or caption-only,
  switchable; once per app per hour, max 3/day) and opens
  it **only after your yes** — unless you explicitly switch
  **Auto-open my usual app** on in settings (off by
  default). **Banking, wallet, password and authenticator
  apps are never watched, suggested or auto-opened.**
  Everything stays on the phone, never sent to Gemini;
  settings → **Usage patterns** has status, switches and
  **Clear usage memory** (voice: "clear usage memory"
  asks your yes first).
- **Offline-first (2026-12-19):** local commands never need
  internet — time/date/battery, flashlight, volume/brightness,
  open/close apps, timers/reminders, notes, shopping, money
  diary, calculator/convert, spell any word, **define** from a
  built-in dictionary, **joke/fact/coin/dice/random number**
  packs, German phrase/drill, **cached prayer times**, **cached
  weather** (says how old), music controls, phone control,
  sentry, multi-task, usual apps, memory recall, accent
  training. Internet is only for **research + learning**: hard
  questions, fresh news/prices/scores, unknown translations,
  eyes, agent planning. Offline — forced with **"offline mode
  on"** or auto-detected no-network — research questions are
  **queued** (spoken confirmation, caption shows offline + why)
  and answered automatically when internet returns; recent
  brain answers are **cached on-phone** (cap 100, secrets
  refused) and reused for exact/similar questions. Say
  **"offline status"**, **"research queue"**, **"what works
  offline"**. Settings → **Offline-first** has status, the
  offline command list, toggles and clear buttons. Honest:
  hearing your voice uses Google's recognizer — download
  offline English in phone speech settings for full offline
  hearing; Gemini/Edge voices need internet and fall back
  to phone voice emergency only.
- Phone voice (emergency only): he auto-picks the best English
  voice on the phone (network / high-quality male preferred over the
  robotic compact voices), deep and calm (pitch 0.85, rate 0.95). Pick
  It speaks only when Gemini and Edge both fail.
  specific phone voice and tap **Test phone voice**. Either way he never
  reads markdown, emoji or links out loud.

## Voice commands (hands-free)
Say **"Nova"**, hear the chime, say the command (Bixby wake default). Or just talk (always-hear), say **"x"** then the command (wake-x mode), or tap the cat and speak. Voice only — there is no typing.

| Say | He does |
|---|---|
| `open WhatsApp` | Opens the app. Works for WhatsApp, Instagram, TikTok, YouTube, Telegram, Chrome, Gmail, Maps, Spotify, Facebook, Messenger, Camera, Settings, Play Store, Netflix, Discord, X/Twitter, Snapchat, Gallery/Photos, Clock, Calculator — and any other installed app, matched by its home-screen name. Not installed = he says so. App-open commands win over chat: `x open WhatsApp`, `open the WhatsApp app` and mishearings like `open whats app` all open it, and the caption shows what he heard. Questions (`how do I open WhatsApp?`) still go to the brain. |
| `open anime` | Browser search for animenana. |
| `call <name or number>` | Opens the **dialer only** (number pre-filled if you said one). He never places the call — you tap call yourself. |
| `search <thing>` | Web search in the browser. |
| `remember <thing>` | Saves a note on the phone. `my notes` reads them back. |
| `what do you remember` | Reads back what he learned about you. `forget that` drops the last item. |
| `what time is it` / `what day is it` | Time / date, no key needed. |
| `weather` / `weather tomorrow` | Tangier weather (Open-Meteo, free). |
| `battery` | Battery percent + charging state. |
| `timer 5 minutes` | Timer; notification + voice when done. |
| `remind me in 10 minutes to <thing>` | Reminder; notification + voice. `my reminders`, `cancel timer`. |
| `set an alarm for 7 am` | Opens the clock app with the alarm ready — you tap save. |
| `what is 12 times 8` | Calculator. Also percent-of, plus/minus/divided by. |
| `10 kilometers in miles` | Unit conversion (length, weight, volume, temperature). |
| `tap <words on screen>` | **Phone control** (turn on once, below): taps that button/text. `click`/`press` work too. Dangerous taps — send, delete, pay, buy, install… — always ask your spoken **yes** first. |
| `type <text>` | Types into the current text box. Never into a password field, and never secret-looking text. Then say `send it` — he asks before tapping send. |
| `scroll down` / `scroll up` | Scrolls the screen. |
| `back` / `home` / `recent apps` | Phone navigation buttons by voice. |
| `read screen` | Reads visible screen text out loud, **locally** — screen text stays on the phone and is not sent to Gemini. Password fields are never read. |
| `what is this` / `look at this` | **Eyes:** opens the system camera; you take the photo, Gemini vision (your key) describes it out loud, temp photo deleted. `look at this and tell me the price` answers your exact question. |
| `read this` | **Eyes OCR:** camera photo, reads the text in it out loud. Codes/cards/passwords in the photo are never spoken. |
| `translate this` / `translate this to french` | **Eyes:** camera photo, translates the text and speaks it (English by default). |
| `explain this screen` / `what is on my screen` | **Screen eyes** (needs phone control on): explains the current screen from masked text + in-memory screenshot on Android 11+ (S9/Android 10: text-only). No screenshot when a password field is showing; codes/long numbers masked before sending. |
| `open WhatsApp and tap Chats` | Opens the app, waits, then taps. |
| `send WhatsApp to <name> saying <message>` | Opens WhatsApp, finds the chat (list or search), types the message, then **asks your yes before sending**. Any failed step stops honestly — nothing is sent blind. `stop`/`no` cancels. |
| `turn on phone control` | Opens Android Accessibility settings with the steps. |
| *(new message arrives)* | **Message alerts** (turn on once, below): he announces "New WhatsApp from …: … What do you want to do? Reply, open, or ignore?" Instagram reels too ("New Instagram reel from … Open it, or ignore?"). Answer `reply` then your words, or `reply <words>` — he asks your yes before sending (inline notification reply first, phone-control typing as fallback). `open` opens that chat/post, `ignore` drops it, `snooze` quiets alerts 30 minutes. Quiet while he is speaking, on a call, or screen off; duplicates and summaries are not announced. |
| `briefing` / `i am awake` | **Jarvis briefing:** date/time, Tangier weather, today's reminders, anime drop today, battery, tracked subscriptions, German phrase of the day, top headline. First unlock of the morning says it once a day by itself. |
| `good night` / `good night wake me at 7 am` | **Routine:** tomorrow's reminders, asks alarm time (or uses the one you said, clock app — you tap save), then sleeps listening until morning. Tap wakes him. |
| `game mode on` / `game mode off` | **Routine:** quiet while you play — no message announcements held back until you switch it off. Commands still work. |
| `translate hello to french` | **Translation:** speaks only the translation (French/German/Arabic/English/Spanish/Darija…). `translate mode german` = everything you say comes back in German until `stop translating`. Needs Gemini key. |
| `german phrase` / `german drill` | **German tutor:** B1 phrase of the day with meaning; drill says it and waits for you to repeat, then scores the attempt (recognizer hears English, so be forgiving — caption shows exact spelling). |
| `should I buy shoes for 300 dirham` | **Money guard:** honest buy/wait/skip verdict for Morocco prices, checks tracked subscriptions, warns about delivery/subscription traps. Never tells you to pay blindly. |
| `add subscription netflix 45 dirham` | Tracks a subscription on the phone. `my subscriptions` lists them, `remove subscription netflix` drops one. He names them in the briefing and before buy advice. |
| `price check headphones` | Opens a Morocco price search (Avito/Jumia first). |
| *(phone rings)* | **Call helper:** announces "Call from X — answer, or reject?" (needs message alerts on for the caller name + **Allow answering calls** in settings). Say `answer` / `reject`. Missed calls are announced; `call back` asks your yes, then opens the dialer — he never places the call himself. |
| `remind me when I get home to <thing>` | **Location reminder** (coarse area only, checked on the phone, never uploaded): needs **Allow location** in settings + say `set home here` once at home. `remind me when I leave home to ...` works too. Without permission/home he says so honestly instead of pretending. |
| `video hook for <topic>` | **Video helper (JINX XS):** triple-hook opening in Modern Standard Arabic. Also `video idea for ...`, `title for ...`, `keywords for ...` — answers are saved to notes. Needs Gemini key. |
| `pc open chrome` | **PC link:** sends the command to desktop xs on your home Wi-Fi (`POST http://<pc-ip>:8765/command`). Type the PC address in settings → Jarvis. If the PC does not answer, the command **queues on the phone** and sends next time — he never fakes it. `pc queue` lists waiting commands. |
| `news` / `anime news` / `madrid score` | Free headlines (BBC world RSS / Anime News Network RSS) and Real Madrid last result + next match (TheSportsDB free API). If a feed is down he says so; football falls back to web search — never an invented score. |
| `prayer times` / `next prayer` / `when is maghrib` | **Prayer (wave 2):** Tangier times from the free Aladhan API (Morocco method), cached for the day. He announces at prayer time when the screen is on (switch in settings). Offline with no cache he says so. |
| `focus` / `focus 45 minutes` | **Focus Pomodoro:** timer with spoken finish + break nudge. `focus status`, `stop focus`. Anti-scroll: 30+ minutes in Instagram/TikTok/YouTube/etc (15 during focus) earns one nudge per hour — needs usage access. |
| `scroll report` / `snooze scroll` | **Scroll guard:** today's Instagram/TikTok/YouTube totals + current stretch; snooze nudges 30 min. Unlock greeting + frequency in settings → Companion. |
| `my goals are …` / `daily plan` / `goal one done` | **Daily plan:** 3 goals, evening check, night recap + tomorrow step. |
| `save reel idea …` / `reel coach` | **Reel coach:** idea bank, Fusha hook/caption by voice. |
| `compare prices for …` | **Shop helper:** Avito/Jumia-first compare + verdict + Morocco price search. |
| `family today` / `health status` / `i slept 7 hours` | Birthdays + call reminders; steps/sleep/mood; sleep log. |
| `scam check …` / `security status` | Local scam-link scan + permission state. Never opens the link. |
| `create routine called morning do weather then briefing` / `run routine morning` | **Routines:** saved step lists he runs in order. `my routines`, `delete routine …` (asks yes). |
| `research on youtube black holes` / `research on instagram anime edits` | **Research:** opens app, searches, taps, scrolls, reads screen (masked), summarises, saves idea. Needs phone control. |
| *(new message)* / `draft a reply` | **Auto-reply draft:** he writes the reply, your **yes** sends, no drops it. Scam messages get no draft. |
| `schedule post reel tomorrow at 6 pm` / `my posts` | **Post reminders:** reminded at the time; posting needs your yes. |
| `add to queue …` / `my queue` / `run my queue` | **Daily queue:** tasks run in order; send/post/pay/delete ask yes first. |
| `screen time` | Today's app usage + top apps (needs **Allow usage access** in settings → Jarvis wave 2; without it he guides you instead of inventing numbers). |
| `I spent 50 dirham on food` | **Money diary:** logs it on the phone. `money diary` = weekly total + recent entries, `undo spending` removes the last one. |
| `add milk to shopping list` | **Shopping list:** `shopping list` reads it, `remove milk from shopping list`, `clear shopping list` (asks your yes). |
| `cook chicken tagine` / `next step` | **Cooking helper:** one step at a time, hands-free, Morocco ingredients. `stop cooking` ends. Needs Gemini key. |
| `health reminders on` | Water every 2 hours + posture every hour, daytime, screen on only (off by default). `I drank water` resets the water timer. |
| `workout` / `workout legs` | **Workout coach:** no-equipment plans — arms, legs, core, cardio, stretch. |
| `mood check` / `I feel tired` | **Mood log:** he asks, you answer, he saves it locally with a kind word. `my mood` = this week. |
| `quiz me` / `django quiz` | **Code tutor:** one Python/Django question, you answer by voice, he marks it and teaches the answer. `teach me django models` explains simply. |
| `interview practice` | **Mock interview** for Europe developer jobs: feedback + next question each answer, until `stop interview`. Needs Gemini key. |
| `journal today was good` | **Journal:** saved on the phone by day. `my journal` reads today, `journal summary` = warm weekly summary (Gemini). |
| `Ahmed birthday is 12 march` | **People memory:** `birthdays` lists them, `gift idea for Ahmed is a book` saves, `gift ideas for Ahmed` suggests 3 cheap Morocco-findable ideas. |
| `flashlight on` / `brightness up` / `next song` | **System control:** torch, screen brightness (needs **Allow brightness control** once), music play/pause/next/previous + volume via media keys. |
| `find my phone` | Rings loud on the alarm stream + vibrates for 60 seconds max. `stop ringing` / `found it` stops and restores volume. |
| `sos` | **Emergency:** asks your yes, then opens the dialer with your saved SOS number (settings → Jarvis wave 2) — you tap call; he never auto-calls. Morocco: 19 police, 15 ambulance. |
| `what should I wear` | **Outfit weather:** Tangier temperature/rain/wind turned into jacket-or-t-shirt advice. |
| `suggestion` | One proactive idea from reminders/shopping/birthdays/spending/mood/German. He also offers one by himself each morning and evening (switch in settings). |
| `close Instagram` / `close this app` | Closes it from the screen (back, then home). Honest: it may still run in background — he says so, never claims force-closed. Mishearings `clothes/claus instagram` work. |
| `force close TikTok` | Asks your **yes**, then app settings → Force stop → OK. If the button is not found he opens recents and guides the swipe. |
| `train my accent` / `accent progress` | **Accent training:** repeat 10 commands after him; he learns your accent per phrase and scores %. Progress = phrases learned + best/last score. |
| `listen in arabic` / `french` / `english` | Switch recognizer language by voice (Auto rotates on failure — see Hearing above). |
| `what can you do` | Command categories spoken + captioned. |
| `lock screen` / `screenshot` | Phone-control global actions (Android 9+). |
| `volume up/down/mute` | Media volume with on-screen slider. |
| `wifi on` / `bluetooth off` / `airplane mode` / `do not disturb` / `auto rotate` | Opens that settings page; on/off asks your **yes** first, then you tap the switch (Android does not let apps flip these directly). |
| `copy` / `paste` / `select all` / `share` | Clipboard in the focused text box (password fields refused); share opens the share sheet. |
| `directions to <place>` | Maps directions intent. |
| `100 dollars in dirham` | Live currency conversion (free rate API, no key). |
| `define <word>` / `spell <word>` | Simple meaning + example (Gemini) / letters spelled out locally. |
| `add event <title>` | Calendar insert screen, title filled — you set time and save. |
| `email <name> about <subject>` | Email draft intent — you write and send yourself. |
| `record note <text>` | Saves a note on the phone (`my notes` reads back). |
| `play <song>` | YouTube search for the song — tap to play. |
| `set wallpaper` | Wallpaper picker guidance/chooser. |
| `uninstall <app>` | Asks your **yes**, then Android's uninstall screen — you tap OK last. Never uninstalls xs. |
| `clear notifications` | Opens shade, taps Clear all if found. |
| `split screen` | Split-screen toggle, or recents guidance to long-press an app card. |
| *(any other command)* | **Agent mode:** Gemini plans ≤8 tool steps, xs executes + captions + **verifies** each step on screen, one replan on failure, dangerous steps ask your yes, `stop` cancels, honest fail. |
| `good answer` / `bad answer because too long` / `wrong` | **Feedback learning:** judges his last brain answer, saves a style/topic lesson on the phone, obeys it in later answers. |
| `fast mode` / `balanced mode` / `max smart mode` | **Reasoning budget:** Fast = LOW thinking, quick; Balanced (default) = MEDIUM + self-check on hard questions; Max smart = HIGH thinking + self-check, slowest/most quota. |
| *(hard question)* | Why/how, plan, compare, code, maths, money: deeper thinking + critic self-check before speaking (quota-capped), uncertainty stated, confidence captioned. |
| *(price / latest fact)* | Opens a live web search instead of inventing a price/date; news/score/weather answers are grounded in live feeds first. |
| `sentry mode on` / `sentry off` / `sentry status` | **Sentry guard:** armed + locked + sustained motion = alarm (switchable), front photo saved locally (needs camera permission in settings), coarse location logged, notification; Telegram photo/alert only if you saved your own bot token + chat id in settings (empty = local only). Disarm by voice, tap, settings, or unlocking. |
| `Nova, <anything>` / `weekly memory` | **Wake name + memory:** anything after Nova is the command; bare Nova → "Yes, Isaac?" then listens. Siri/x/xs aliases still work on phone. `weekly memory` = what he learned this week. |
| `offline status` / `research queue` / `offline mode on/off` | **Offline-first:** local commands work with no internet; research/hard questions queue offline and answer automatically when internet returns; cached answers reused. `tell me a joke`, `fact`, `define algorithm`, `spell ...`, `flip a coin` are built-in offline packs. |
| *(several commands, one breath)* | **Multi-task:** "flashlight on, add milk to shopping list and what is 20 percent of 140" runs in order, captioned Task 1/3…, dangerous steps ask your yes, `stop` cancels the rest. All segments must be commands or nothing splits. |
| `my usual apps` / `what do i normally open now` / `open my usual app` | **Usage patterns:** learned app routines (hour/weekday opens, session length, A→B sequences), local only, banking/password apps excluded. Prediction needs repeated evidence — never invented. Proactive suggestion at the usual time asks your yes; auto-open only if you switched it on in settings → Usage patterns. |
| `let's talk` / `free talk` | Chat focus: human conversation, topic kept alive, follow-up questions. Clear commands still work. |
| `command mode` | Back to command-first behaviour. |
| `stop` | Cuts him off mid-speech; also cancels phone-control confirmations/flows. |
| `go to sleep` | Sleep pose + listening paused 5 minutes (tap wakes sooner). |

Anything else you say: command-looking phrases go to **agent mode** (planned + executed, above); true questions/chat go to his Gemini brain — **Balanced** reasoning by default (hard questions think deeper + self-check), **Human** free-talk in chat focus (settings → Smart brain / Free talk).

## Get the APK (no PC needed)
The APK is built by GitHub Actions, free:

1. This project must be pushed to a GitHub repo (bro does this with your approval tap).
2. On your phone open GitHub → the repo → **Actions** tab → latest green run
   "Build xs phone cat APK" → **Artifacts** → download **xs-phone-cat-apk**.
3. Unzip it on the phone, tap `app-debug.apk` to install.
4. Android will warn about installing from the browser/files app — allow
   "Install unknown apps" for that app, then install. This is normal for
   apps outside the Play Store; only install the APK from your own repo.

## First run on the phone
1. Open **xs phone cat**.
2. Paste your free Gemini key (get one at https://aistudio.google.com/apikey) → **Save key**.
   The key stays in the app's private storage on your phone. Never send it in chat.
3. **Allow floating cat** → turn on "Allow display over other apps" for xs phone cat.
4. **Allow microphone** (for voice) and notifications if asked.
4b. **Phone control** (optional, for tap/type inside apps): tap **Turn on phone control** → find **xs phone control** in the Accessibility list (under Installed apps/services) → tap it → switch on → **Allow** → come back; status should say **ON**. This is a powerful Android permission — it can see screen text and tap/type — so xs only acts on your voice commands, captions every action, asks your yes before send/delete/pay/install, refuses passwords, and keeps `read screen` on the phone (only "explain this screen" sends masked text to Gemini — see Eyes). Turn it off anytime in the same Accessibility list.
4c. **Message alerts** (optional, for WhatsApp/Instagram announcements): tap **Turn on message alerts** → find **xs messages** in the notification-access list → switch on → **Allow** → come back; status should say **ON**. WhatsApp + Instagram are announced by default; tick Messenger/Telegram in settings if you want those too, or untick **Say it out loud** for caption-only. Notification access is a powerful permission — Android lets xs see notification text — so he only watches those apps, keeps text on the phone (never sent to Gemini, never learned), masks OTP/password codes so he never speaks one, and asks your yes before any reply sends. Turn it off anytime in the same notification-access list.
4d. **Eyes** (optional, on by default): nothing to allow for the camera — he opens the system camera app and you tap the shutter; he just needs your Gemini key (step 1). Screen eyes need **phone control** (4b) on. Settings → **Eyes** → untick camera/screen/screenshot to switch any eye off, or tap **Test eyes — take a photo** to try it. Photos are deleted after looking; screen screenshots (Android 11+) stay in memory only and are never taken over a password field.
4e. **Jarvis pack** (on by default, each part has a switch in settings → **Jarvis**): briefing/routines, translation + German tutor, money guard, call helper, location reminders, video helper, PC link, news/football. Two parts need a tap: **Allow location** (coarse only, for home reminders — then say `set home here` at home) and **Allow answering calls by voice** (for `answer`/`reject`; caller names come from message alerts, 4c). For the PC link, type your PC's home-Wi-Fi address (PC: `ipconfig`, the 192.168.x.x one) and tap **Save PC address**; desktop xs must run a small listener on port 8765 that accepts `POST /command` with JSON `{"command":"open chrome"}` and answers 200 — until that listener exists on the PC, `pc ...` commands queue honestly on the phone.
4f. **Jarvis wave 2** (each part has a switch in settings → **Jarvis wave 2**): prayer times, focus/anti-scroll/screen-time, money diary, shopping list, cooking, health reminders (off by default), workout, mood, code tutor + interview, journal, people memory, system control, proactive suggestions. Two optional taps: **Allow usage access** (screen time + anti-scroll; Android lists it under Special access — only app-usage totals are read, on the phone) and **Allow brightness control** (modify system settings). Save an **SOS number** if you want `sos` to prefill the dialer after your yes. Diary/journal/mood/people data never leaves the phone except the journal text you ask him to summarise and cooking/interview/tutor prompts to Gemini with your key.
4g. **Sentry + multi-task** (settings → **Sentry mode +
   multi-task**): tap **Allow camera** if you want the
   front photo on a sentry trigger (without it: alarm +
   log + notification, no photo). Optional Telegram alert:
   type your **own** bot token + chat id and **Save
   Telegram alert settings** — stored on this phone only,
   used only when sentry fires; leave both empty for
   local-only alerts. Never paste a token in chat. Test:
   say `sentry mode on`, lock the phone, wait 10 seconds,
   pick it up and walk, wait 8 more — alarm + photo + notification;
   unlock to stand down. Multi-task test: "flashlight on,
   weather and battery".
4h. **Usage patterns** (settings → **Usage patterns**):
   watching is on by default but needs **phone control**
   (4b) to see which app is in front; tap **Allow usage
   access** there too and he learns the last 7 days at
   once. Suggestions ask your yes; **auto-open is off**
   unless you switch it on. Banking/password apps are
   never watched. Test after a day of normal use: say
   `my usual apps`, then `open my usual app`.
4j. **Companion** (settings → **Companion**, each part switchable): unlock talk + scroll guard + daily plan are on by default. For true scroll minutes allow **usage access** (4f); for steps tap **Allow activity permission**. Test: lock and unlock (he greets + asks), scroll Instagram 15 minutes (kind check-in), say `scroll report`, `my goals are learn german and make a video`, `save reel idea black holes`, `scam check bit.ly free money`. **Automation** switches are in the same section; test `create routine called test do weather then battery`, `run routine test`, `research on youtube black holes`, `add to queue weather`, `run my queue`.
4i. **Offline-first** (settings → **Offline-first**): nothing
   to allow. Test: turn on airplane mode, say `tell me a
   joke`, `weather`, `define algorithm`, then ask a hard
   question — he queues it; turn airplane mode off and he
   answers it by himself. For full offline hearing, download
   offline English in phone speech settings.
5. **Nova now, Bixby ears optional:** say **"Nova, open
   WhatsApp"** screen on — works with no download. Optional:
   settings → **How he listens** → **Download Nova wake model**
   (~41 MB, Wi-Fi) for offline screen-off ears.
   Optional: pick another listening mode (Always hear /
   Wake word "x" / Tap only); your pick sticks. Optional: **Teach xs my voice** (saves a voiceprint). **Only my voice is paused** on the Galaxy S9: checking a second mic capture beside speech recognition conflicts and breaks hearing, so he answers any clear voice for now. Use **Test hearing** in settings: caption says **Say: open WhatsApp**, then reports **Heard: "…"** and opens it.
6. **His voice**: Edge Andrew only, nothing to download or
   pick. Phone voice emergency only. Tap **Test Edge Andrew
   voice** to hear him.
7. **Start floating cat** → he appears and greets you. Tap him and talk; long-press him to come back here.

## If his voice still sounds bad
Tap **Test Edge Andrew voice** in **3) His voice** —
Edge Andrew needs no phone voice data, just internet. If the Test
button shows an error toast, that exact reason is the problem
(offline, or Microsoft changed the unofficial Edge service). The steps below only
improve the fallback **phone voice**, whose quality comes from the phone's
text-to-speech engine, not the app:

1. Install/update **Google Speech Services** from the Play Store.
2. Phone **Settings → Text-to-speech output** (search "text-to-speech" in
   Settings) → choose **Google** as the preferred engine.
3. Tap the gear next to it → **Install voice data** → download
   **English (United States)** (the high-quality/network voices).
4. Open xs again → **3) His voice** → pick the new phone voice → **Test phone voice**.

Network voices need internet to speak; if you are offline a lot, pick a
downloaded high-quality voice instead of a network one.

Stop him anytime: open the app → **Stop floating cat**.

## Honest limits
- Debug APK (not Play Store signed) — fine for your own phone.
- **Jarvis limits, honestly:** translation/video/money advice need
  your Gemini key and quota. The German drill scores what an
  English recognizer heard, so it is practice, not an exam.
  Call answer/reject needs the Android permission and some
  phones still block it — he says so and you tap instead.
  Location reminders use coarse area (about 250 m) checked
  about once a minute while he runs; no GPS tracking, nothing
  leaves the phone. The PC link only works on the same Wi-Fi
  with the desktop listener running; otherwise commands queue.
  News/football are free public feeds — if they are down or
  stale, he says so instead of inventing.
- **Jarvis wave 2 limits, honestly:** prayer times come from
  the free Aladhan API (Morocco calculation) and are cached
  for the day — check against your mosque if minutes matter;
  the prayer announce only fires while xs runs with the
  screen on. Screen time / anti-scroll need Android usage
  access and are approximate. Brightness needs the
  modify-system-settings switch. Cooking/interview/tutor/
  journal-summary/gift ideas use your Gemini key and quota;
  quiz, workout, diary, shopping, mood and people memory
  are local. Health reminders are nudges, not medical advice.
  SOS never auto-calls — dialer opens after your yes, you
  tap call. Find-my-phone rings only while xs is running.

- **Sentry limits, honestly:** the cat service must be
  running (Samsung battery killing can stop it — set
  Battery → Unrestricted), motion needs sustained movement
  while locked (a gentle lift may not trigger; a bumped
  table should not), the front photo needs camera
  permission and can fail in the dark/pocket (alert still
  logs), coarse location may be stale or missing, and the
  alarm is 30 seconds max. It is a guard dog, not a
  tracker: if the phone is taken offline, Telegram cannot
  send until it is back online. Multi-task only splits
  clean command lists (max 5); anything ambiguous runs as
  one normal phrase instead of guessing.
- **Usage-pattern limits, honestly:** predictions need
  repeated evidence (3+ opens at that hour, a repeated
  A→B sequence, or similar) so the first day he may say
  "still learning" — that is honesty, not a bug. Watching
  needs phone control on (or usage access for the 7-day
  backfill); with both off he only learns apps he opens
  himself. Suggestions only appear on the home screen so
  he never interrupts an app you are using, max 3 a day.
  Excluded banking/password apps are matched by name —
  an obscurely named finance app could slip through;
  switch watching off or clear usage memory any time.
- **Nova, not real Siri, not literally bro.** The brain is Gemini (your free
  key/quota) + learned memory + a bro-style prompt. No access to
  bro's chats/accounts/files. Phone control (Accessibility, only if
  you switch it on) lets him tap/type/scroll/read the screen on your
  voice command — powerful permission, so: every action captioned,
  your spoken yes required before send/delete/pay/buy/install,
  passwords never read or typed, `read screen` answered locally
  and **not sent to Gemini**; only his own "explain this
  screen" eyes command sends masked screen text (Android 11+:
  in-memory screenshot, never over a password field), and only
  his camera commands send a photo, deleted right after.
  `stop` cancels flows. He still
  cannot do everything: some apps hide their buttons from
  accessibility, banking/password screens stay yours, and a failed
  WhatsApp step stops instead of guessing. Message alerts
  (notification access, only if you switch it on) announce new
  WhatsApp/Instagram (toggle: Messenger/Telegram) messages and ask
  reply/open/ignore — text stays on the phone, codes are masked
  and never spoken, replies need your spoken yes, and he stays
  quiet while speaking, on a call, or screen off. If an app hides
  message text in its notifications ("New message"), that is all
  he can announce. Learning
  extraction can occasionally save something wrong — "forget that"
  and settings → Clear learned memory are the fix. Each brain chat
  plus learning pass spends a little free Gemini quota; a
  hard question's critic self-check is one extra call,
  capped per day in settings (quota guard); local
  abilities (time, weather, timers, calc…) spend none.
  Self-checking reduces mistakes, it does not make him
  infallible — confidence captions say how sure he is, and
  live prices/dates still need the search he opens.
- Timers/reminders: exact timing on Android 12+ needs Settings →
  **Allow exact timers/reminders** for xs; without it they can land
  a few minutes late in deep sleep. The notification always lands;
  the voice part needs the cat service reachable — if Android blocks
  starting it from the background, you get the notification only.
  Weather needs internet (Open-Meteo). Always-hear remains the
  biggest battery cost; learning itself is tiny.
- Always-hear/wake-x use Android's speech recognizer in a loop: it
  costs battery (always-hear most), needs mic permission + internet
  (online recognizer), and may react to TV/other people. The
  "Only my voice" live gate is paused: parallel AudioRecord capture
  beside SpeechRecognizer fights for the Galaxy S9 microphone and
  stopped reliable hearing/answering, so no parallel capture or
  voice-check caption runs. Enrollment still saves a voiceprint
  (recognition is paused while recording samples), but it does not
  filter voices yet. Tap-to-talk is the cheap way. Bixby wake is
  the middle ground: offline keyword spotting with an energy
  gate, cheaper than always-hear, dearer than Bixby's special
  chip (normal apps cannot use it) — screen-off all night
  unplugged will cost real battery, hence the 20% floor.
- **Mic beep / green dot over and over?** That is Android's privacy indicator —
  it appears (and some phones beep) every time any app opens the microphone.
  Always-hear/wake-x must reopen the mic in a loop, so the
  indicator keeps coming back; it cannot be hidden. The beep is handled:
  xs mutes the system + notification streams for 1s around each
  recognizer start/end (including natural results/errors and cancels)
  and restores their exact prior mute states — ringtone never touched,
  a stream you muted yourself stays muted, overlapping windows extend
  instead of restoring early. Bixby-like "Nova" wake is the
  default after this update (offline ear, screen on or off,
  5s watchdog behind it); always-hear/wake-x restart the mic
  0.8s after each listen/error while the screen is on. Pick
  tap-only in settings if you want the mic to open only on tap; your
  explicit pick sticks across updates.
- ARC Raiders cannot run on the phone; saying its name opens Steam news only.
- Without a Gemini key he still greets, opens anime/Steam, saves notes,
  and speaks in the free Edge Andrew voice (phone voice
  emergency only if Edge is unreachable); smart chat needs the
  key, his Edge Andrew voice does not. Edge voice is an **unofficial** Microsoft service (the
  Edge Read Aloud endpoint, same approach as edge-tts): no key/quota
  today, but Microsoft may change, throttle or block it — the fallback
  chain + exact error caption keep him talking and tell you why.
- Samsung may kill background apps to save battery: if xs disappears, set
  Settings → Apps → xs phone cat → Battery → **Unrestricted**.

## Build it yourself (optional)
Android Studio: open this folder, Run ▶. Or command line with JDK 17 + Android SDK 34:
`gradle assembleDebug` → `app/build/outputs/apk/debug/app-debug.apk`.

Project: Kotlin, single module, minSdk 26 (Android 8+). One third-party library: Vosk Android 0.3.75 (Apache-2.0) for the offline Nova wake ear; its model downloads in-app, not bundled.
