# xs phone cat — blue cat for Isaac's Android (Galaxy S9)

Floating blue cat on your phone, same xs as the PC: drag him anywhere, tap to chat,
he talks back in a deep English voice, listens with the mic button, wake word **"xs"**.

## What he does
- Floating overlay cat (poses: idle, wave, happy, think, sleep, angry sprite set)
- Tap = chat bubble. Type or tap 🎤 and speak.
- Greeting on start: "Welcome back, Isaac. How is your day? Want to watch anime, or play ARC Raiders?"
  - **Watch anime** opens a browser search for animenana.
  - **ARC Raiders** is a PC game — the button opens its Steam page for news (he says so, honest).
- Brain: Gemini with **your own free key**, entered in the app, stored only on the phone.
- Memory: type `remember: ...` in chat, he saves it on the phone and uses it in answers.
- Sleep pose after 5 minutes idle. Wake him with a tap.
- Optional always-listen for "xs" (off by default — it uses more battery).
- Voice: he auto-picks the best English voice on the phone (network /
  high-quality male preferred over the robotic compact voices), deep and
  calm (pitch 0.85, rate 0.95). Change it anytime in the app under
  **3) His voice** — pick from the list, tap **Test voice**, your choice is
  saved. He never reads markdown, emoji or links out loud, and long replies
  are spoken sentence by sentence.

## Voice commands (hands-free)
Say **"xs"** then the command (always-listen on), or tap 🎤 and speak — no typing needed.
Typing the same words in the chat bubble works too.

| Say | He does |
|---|---|
| `xs open WhatsApp` | Opens the app. Works for WhatsApp, Instagram, TikTok, YouTube, Telegram, Chrome, Gmail, Maps, Spotify, Facebook, Messenger, Camera, Settings, Play Store, Netflix, Discord, X/Twitter, Snapchat, Gallery/Photos, Clock, Calculator — and any other installed app, matched by its home-screen name. Not installed = he says so. |
| `xs open anime` | Browser search for animenana. |
| `xs call <name or number>` | Opens the **dialer only** (number pre-filled if you said one). He never places the call — you tap call yourself. |
| `xs search <thing>` | Web search in the browser. |
| `xs remember: <thing>` | Saves a note on the phone. |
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
5. Optional: tick always-listen for "xs" (battery warning is real).
6. **His voice**: the best English voice is already picked — tap **Test voice**
   to hear him, or choose another from the list. Your pick is saved.
7. **Start floating cat** → he appears and greets you. Drag him, tap him, talk.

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
- Wake word uses Android's speech recognizer in a loop when always-listen is on:
  it costs battery and needs the mic permission; the 🎤 button is the cheap way.
- ARC Raiders cannot run on the phone; the button is news/Steam only.
- Without a Gemini key he still greets, opens anime/Steam, and saves notes,
  but smart chat needs the key.
- Samsung may kill background apps to save battery: if xs disappears, set
  Settings → Apps → xs phone cat → Battery → **Unrestricted**.

## Build it yourself (optional)
Android Studio: open this folder, Run ▶. Or command line with JDK 17 + Android SDK 34:
`gradle assembleDebug` → `app/build/outputs/apk/debug/app-debug.apk`.

Project: Kotlin, single module, minSdk 26 (Android 8+), no third-party libraries.
