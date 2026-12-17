# xs phone cat — blue cat for Isaac's Android (Galaxy S9)

Floating blue cat on your phone, same xs as the PC. **Voice only — no buttons,
no chat panel.** Just the cat, floating with a smooth Siri-like blue glow:
tap him and talk, tap again to stop, drag to move, long-press for settings.
Wake word **"xs"** — low-battery always-listen is on by default, with the mic beep muted.

## What he does
- Floating overlay cat (poses: idle, wave, happy, think, sleep, angry sprite set)
- **Tap = listen** (glowing rings + waveform bars react to your voice),
  tap again = stop. **Long-press = settings** (key, voice, permissions).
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
- Brain: Gemini with **your own free key**, entered in the app, stored only on the phone. Model chain `gemini-3.8-flash` → `gemini-3.5-flash-lite` → `gemini-3.6-flash` (2.5-flash 404s on new projects); exact Google error shown if all fail. Wake: wider "xs" variants (ex/exes/iks/yes xs…), top-3 recognition alternatives, longer silence tolerance.
- Memory: say `remember ...`, he saves it on the phone and uses it in answers. Say `my notes` to hear them.
- Sleep pose after 5 minutes idle. Wake him with a tap.
- Listening for "xs" — **low-battery always-listen by default** after
  this update (Isaac wants him always open, just no beep). A caption
  explains it once. Whatever Isaac picks in settings AFTER this fix sticks — the
  one-time default only overrides older saved choices so wake works
  out of the box after the update.
  - **Low-battery always listen** (default): ONLINE recognizer (the old
    offline preference silently broke wake when no offline English model
    was downloaded, while tap-to-talk worked — fixed 2026-12-17),
    partial results ON (early "xs" trigger), screen-on only, pauses
    at 25% battery unless charging (resumes by itself), mic restarts
    0.8s after each listen (real errors back off to an 8s cap; silent
    cycles never grow the gap). On start he shows "Listening for xs…"
    briefly. Settings shows a wake status line (mode, last session,
    last "xs" heard, last error) and a **Test wake** button.
  - **Tap only**: zero idle battery, mic opens only when you tap him.
  - **Always listen**: same fast restart, no battery gate, most battery.
  **No beep:** around every mic start/end xs mutes the system +
  notification streams for 1 second and restores their exact prior
  mute states (a stream you muted yourself stays muted; overlapping
  starts extend the window). The ringtone stream is never touched, so
  calls still ring. Best-effort: an OEM recognizer beeping on some
  other stream cannot be silenced this way, and Android's green mic
  dot always shows while he listens.
- Voice: **Kokoro offline (Fenrir) by default** — Isaac's pick #2,
  a natural deep male voice that runs fully on the phone (no
  internet, key or quota). One-time download in **3) His voice** →
  **Download Fenrir voice** (~126 MB, use Wi-Fi; ~181 MB on disk,
  checksum-verified). On the Galaxy S9 he thinks about a second or
  two before each sentence — real neural voice, 2018 phone. Until
  downloaded (or if it ever fails) he falls back to Edge Andrew.
- Voice: **Edge voice (free)** — Microsoft neural voice
  **Andrew** (warm male, Isaac's pick), **no key and no quota**, just
  internet. **Christopher** (deep), **Eric** (warm), **Roger** (lively)
  and **Guy** (strong) are in **3) His voice** → **Test Edge voice**.
  This is the same unofficial Edge "Read Aloud" service the edge-tts
  project uses: Microsoft can change or break it at any time (it
  already moved hosts once, Oct 2026 — xs tries the new host
  `api.msedgeservices.com` first, then the old one, and the Chromium
  version constant in `EdgeTts.kt` is the one-line fix when it 403s
  everywhere). Connect tries every resolved address **IPv4 first**
  with a short timeout each (some networks hand out a dead IPv6
  address that used to hang him for 10s). If both Edge hosts fail he
  falls back to the **free Google voice** (Google Translate
  read-aloud, unofficial, one fixed English voice, chunked — not
  Andrew, but natural), then the phone voice, showing the **exact
  reason once** at each step.
- **Cloud voice (Gemini)** is still there — deep and natural, default
  voice **Charon** (deep male); **Fenrir** (strong) and **Puck**
  (lighter) in **3) His voice** → **Test cloud voice**. It uses Isaac's
  own free Gemini key/quota and needs internet, sentence by sentence.
  Models tried in order: `gemini-3.8-flash-tts` →
  `gemini-3.8-flash-lite-tts` → `gemini-2.5-flash-preview-tts`
  (retiring 18 Dec 2026; its HTTP 410 was the silent-fallback bug).
  **Fallback chain: Kokoro Fenrir → Edge Andrew → Google → phone voice** (Gemini mode: Gemini → Edge → Google → phone), so when the Gemini
  quota runs out (HTTP 429) he keeps the deep voice via Edge instead of
  going robotic. The exact failure reason shows once in the caption
  (e.g. `HTTP 401 …` bad key, `HTTP 429 …` quota, `HTTP 410 …` model
  gone — never the key itself); the Test buttons show it in a toast.
  Gemini playback is streamed (MODE_STREAM, 4x buffer, 20 ms chunks) at
  the sample rate parsed from the reply, with DC-offset removal, a soft
  limiter and 8 ms fades — fixes the crackling/static ("chach") voice
  from the old whole-buffer MODE_STATIC playback. Edge MP3 sentences
  play via MediaPlayer, next sentence prefetched while one plays.
- Phone voice (fallback / offline option): he auto-picks the best English
  voice on the phone (network / high-quality male preferred over the
  robotic compact voices), deep and calm (pitch 0.85, rate 0.95). Pick
  **Phone voice** in **3) His voice** to use it always, or choose a
  specific phone voice and tap **Test phone voice**. Either way he never
  reads markdown, emoji or links out loud.

## Voice commands (hands-free)
Say **"xs"** then the command (a listen mode on), or tap the cat and speak. Voice only — there is no typing.

| Say | He does |
|---|---|
| `xs open WhatsApp` | Opens the app. Works for WhatsApp, Instagram, TikTok, YouTube, Telegram, Chrome, Gmail, Maps, Spotify, Facebook, Messenger, Camera, Settings, Play Store, Netflix, Discord, X/Twitter, Snapchat, Gallery/Photos, Clock, Calculator — and any other installed app, matched by its home-screen name. Not installed = he says so. |
| `xs open anime` | Browser search for animenana. |
| `xs call <name or number>` | Opens the **dialer only** (number pre-filled if you said one). He never places the call — you tap call yourself. |
| `xs search <thing>` | Web search in the browser. |
| `xs remember <thing>` | Saves a note on the phone. `xs my notes` reads them back. |
| `xs go to sleep` | Sleep pose until you tap him. |

Anything else you say goes to his Gemini brain as chat.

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
5. Optional: pick how he listens for "xs" — low-battery always listen (default, beep muted), tap only, or always listen. Your pick sticks.
6. **His voice**: Kokoro Fenrir (offline) is selected — tap **Download Fenrir voice** on Wi-Fi once, then **Test Kokoro voice**. Until then Edge Andrew speaks. Or tap
   **Test Edge voice** to hear him; no key or
   quota, just internet. Prefer Gemini? Pick **Cloud voice** (uses your
   free Gemini quota, falls back to Edge when quota runs out). Prefer
   free offline? Pick **Phone voice** instead.
7. **Start floating cat** → he appears and greets you. Tap him and talk; long-press him to come back here.

## If his voice still sounds bad
First check **3) His voice** is set to **Edge voice (free)** and tap
**Test Edge voice** (or **Cloud voice (Gemini)** + **Test cloud voice**) —
those are the deep natural voices and need no phone voice data at all
(Edge: just internet; Gemini: your saved key + internet). If a Test
button shows an error toast, that exact reason is the problem (quota,
offline, or Microsoft changed the unofficial Edge service). The steps below only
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
- Wake word uses Android's speech recognizer in a loop when a listen mode is
  on: it costs battery and needs the mic permission; tap-to-talk is the cheap
  way. Honest note: there is no free magic wake word like "Hey Google" — that
  uses a special chip normal apps cannot use. Low-battery mode (online recognizer,
  screen-on only, 25% battery gate, 0.8s restart) is the cheap version,
  not a zero-cost one, and reaction is faster, battery a bit higher.
- **Mic beep / green dot over and over?** That is Android's privacy indicator —
  it appears (and some phones beep) every time any app opens the microphone.
  Any listen mode must reopen the mic in a loop to hear "xs", so the
  indicator keeps coming back; it cannot be hidden. The beep is handled:
  xs mutes the system + notification streams for 1s around each
  recognizer start/end (including natural results/errors and cancels)
  and restores their exact prior mute states — ringtone never touched,
  a stream you muted yourself stays muted, overlapping windows extend
  instead of restoring early. Low-battery always-listen is the default
  after this update, restarting the mic 0.8s after each listen
  (real errors back off to an 8s cap), and he
  pauses while speaking, thinking, after opening an app, while the
  screen is off, and (low-battery) at 25% battery unplugged. Pick
  tap-only in settings if you want the mic to open only on tap; your
  explicit pick sticks across updates.
- ARC Raiders cannot run on the phone; saying its name opens Steam news only.
- Without a Gemini key he still greets, opens anime/Steam, saves notes,
  and speaks in the free Edge voice (Google voice, then phone voice,
  if Edge is unreachable); smart chat and Gemini cloud voice
  need the key. Gemini voice spends a little free quota per reply (one
  request per sentence) and falls back to Edge, then Google, then
  phone voice, when
  quota runs out. Edge voice is an **unofficial** Microsoft service (the
  Edge Read Aloud endpoint, same approach as edge-tts): no key/quota
  today, but Microsoft may change, throttle or block it — the fallback
  chain + exact error caption keep him talking and tell you why.
- Samsung may kill background apps to save battery: if xs disappears, set
  Settings → Apps → xs phone cat → Battery → **Unrestricted**.

## Build it yourself (optional)
Android Studio: open this folder, Run ▶. Or command line with JDK 17 + Android SDK 34:
`gradle assembleDebug` → `app/build/outputs/apk/debug/app-debug.apk`.

Project: Kotlin, single module, minSdk 26 (Android 8+), no third-party libraries.
