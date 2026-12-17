# xs phone cat — blue cat for Isaac's Android (Galaxy S9)

Floating blue cat on your phone, same xs as the PC. **Voice only — no buttons,
no chat panel.** Just the cat, floating with a smooth Siri-like blue glow:
tap him and talk, tap again to stop, drag to move, long-press for settings.
Wake word **"xs"** if a listen mode is on (tap-only by default).

## What he does
- Floating overlay cat (poses: idle, wave, happy, think, sleep, angry sprite set)
- **Tap = listen** (glowing rings + waveform bars react to your voice),
  tap again = stop. **Long-press = settings** (key, voice, permissions).
- Smooth animation: breathing idle, pulsing glow while listening/speaking,
  shimmer while thinking, dim when asleep — states ease into each other.
- A small caption under the cat shows what he heard/said, then fades away.
- Greeting on start: "Welcome back, Isaac. How is your day? Want to watch anime, or play ARC Raiders?"
  - Say **"watch anime"** → browser search for animenana.
  - Say **"ARC Raiders"** → he says honestly it's a PC game and opens its Steam page.
- Brain: Gemini with **your own free key**, entered in the app, stored only on the phone.
- Memory: say `remember ...`, he saves it on the phone and uses it in answers. Say `my notes` to hear them.
- Sleep pose after 5 minutes idle. Wake him with a tap.
- Listening for "xs" — pick in settings, **tap-only by default**:
  - **Tap only** (recommended): zero idle battery, tap him to talk.
  - **Low-battery always listen**: offline recognizer preferred (no internet
    wake-ups), partial results off, screen-on only, pauses at 25% battery
    unless charging (resumes by itself), waits 5-60 seconds between listens
    after silence/errors, caption/animation only once "xs" is heard.
    Trade-off: "xs" can take a few seconds to catch; tap is still instant.
    For it to really stay offline, download the English offline voice data
    in Google Speech Services — otherwise Android may fall back online.
  - **Always listen**: fastest reaction, most battery (3-30s between listens).
  In both listen modes Android shows a mic indicator/beeps each time the mic
  reopens (see below), just much less often in low-battery mode.
- Voice: he auto-picks the best English voice on the phone (network /
  high-quality male preferred over the robotic compact voices), deep and
  calm (pitch 0.85, rate 0.95). Change it anytime in the app under
  **3) His voice** — pick from the list, tap **Test voice**, your choice is
  saved. He never reads markdown, emoji or links out loud, and long replies
  are spoken sentence by sentence.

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
5. Optional: pick how he listens for "xs" — tap only (default), low-battery always listen, or always listen.
6. **His voice**: the best English voice is already picked — tap **Test voice**
   to hear him, or choose another from the list. Your pick is saved.
7. **Start floating cat** → he appears and greets you. Tap him and talk; long-press him to come back here.

## If his voice still sounds bad
The voice quality comes from the phone's text-to-speech engine, not the app.
For the best voice:

1. Install/update **Google Speech Services** from the Play Store.
2. Phone **Settings → Text-to-speech output** (search "text-to-speech" in
   Settings) → choose **Google** as the preferred engine.
3. Tap the gear next to it → **Install voice data** → download
   **English (United States)** (the high-quality/network voices).
4. Open xs again → **3) His voice** → pick the new voice → **Test voice**.

Network voices need internet to speak; if you are offline a lot, pick a
downloaded high-quality voice instead of a network one.

Stop him anytime: open the app → **Stop floating cat**.

## Honest limits
- Debug APK (not Play Store signed) — fine for your own phone.
- Wake word uses Android's speech recognizer in a loop when a listen mode is
  on: it costs battery and needs the mic permission; tap-to-talk is the cheap
  way. Honest note: there is no free magic wake word like "Hey Google" — that
  uses a special chip normal apps cannot use. Low-battery mode (offline,
  screen-on only, 25% battery gate, 5-60s duty cycle) is the cheap version,
  not a zero-cost one, and reaction is slower.
- **Mic beep / green dot over and over?** That is Android's privacy indicator —
  it appears (and some phones beep) every time any app opens the microphone.
  Any listen mode must reopen the mic in a loop to hear "xs", so the
  indicator keeps coming back. Mitigations in this build: tap-only is the
  default; when listening, he waits at least 3 seconds between listens
  (5 seconds in low-battery mode), backing off to 30s/60s after
  errors/no-match, and pauses while speaking, thinking, after opening an app,
  while the screen is off, and (low-battery) at 25% battery unplugged.
  Tap-to-talk opens the mic once, only on tap.
- ARC Raiders cannot run on the phone; saying its name opens Steam news only.
- Without a Gemini key he still greets, opens anime/Steam, and saves notes,
  but smart chat needs the key.
- Samsung may kill background apps to save battery: if xs disappears, set
  Settings → Apps → xs phone cat → Battery → **Unrestricted**.

## Build it yourself (optional)
Android Studio: open this folder, Run ▶. Or command line with JDK 17 + Android SDK 34:
`gradle assembleDebug` → `app/build/outputs/apk/debug/app-debug.apk`.

Project: Kotlin, single module, minSdk 26 (Android 8+), no third-party libraries.
