# Learning Log

Day-by-day notes on what I am building and learning.

## 2026-10-03
- Set up a professional GitHub profile with a README
- Created the `ai-bot` repo with README, .gitignore and requirements.txt
- Roadmap: echo bot -> AI brain -> PC commands from Telegram
- Pushed the actual bot code (`chat_bot.py`) to `ai-bot` - it is live as @raisxs_bot on Telegram
- Scoped the bot to chat-only for now; PC commands and alerts moved to later ideas
- Kept my Darija/Tashelhit instructions in a local file only - the public code just lists English, German, Japanese and Arabic
- Taught the bot new Tashelhit words and checked its Tashelhit replies to my friends were correct
- The bot now replies to photos too (it was skipping messages with images attached)

## 2026-10-04
- Switched @raisxs_bot to all-human replies: every stranger message gets answered personally in Tashelhit, simple phrases reply instantly, and the 10-replies-per-week limit was removed
- Accepted a second Tashelhit teacher for the bot - words he teaches go into the phrasebook and the bot's language file, same as mine
- Taught the bot new Tashelhit words and rules (ama matgis, ork fhimgh, ma3 = why only, manik standalone, ma trit, gher = only, no-laughing rule) and purged words I never taught (tqim, kandhk)
- Translated 80 English words into Tashelhit in 8 batches of 10 for the phrasebook

## 2026-10-05
- Today's concept (AI): looked into Wan2GP for local AI video generation - needs an NVIDIA CUDA GPU with 6GB+ VRAM, 16GB+ RAM and plenty of disk space; my RTX 2060 meets the stated minimum. No setup started yet.

## 2026-10-06
- No coding or lessons today - the day went to automation orders (usage-limit pause, timezone pinning, German phrases replacing the learn nudges) and security checks.
- Today's concept: `try/except` - wrapping a risky call (like an API request) in `try/except` lets a program catch the error and keep running instead of crashing. My @raisxs_bot uses this idea when it retries the Gemini API up to 3 times with backoff on 429/503 errors.


## 2026-10-07
- No coding or lessons today - the day went to translating Tashelhit words from my WhatsApp chats (40+ words in 4 batches of 10), tuning the bot's voice ("answer like you are me"), and fixing its slow replies with instant answers.
- Today's concept: systemd services - a `.service` file tells Linux how to start a program, restart it automatically if it crashes, and launch it at boot. That is how my @raisxs_bot stays alive on my PC instead of only running while a terminal is open.

## 2026-10-08
- No code written today - the day went to keeping @raisxs_bot healthy (watchdogs, relay, usage guard all green). Researched the RTX 3080 upgrade: used 10GB models on Avito go for 4,000-5,000 dh, Ti/12GB around 6,000, so selling the RTX 2060 (about 2,000 dh) means roughly 2-3k dh out of pocket. Still deciding whether to start hunting now or after the 2060 sells.
- Today's concept (Python): web scraping basics - fetch a listing page with `requests`, parse the HTML with `BeautifulSoup`, and pull the price and title out of each listing element. The Avito price-tracker project would run that on a schedule and send a Telegram alert when a 3080 drops below my target price.

## 2026-10-09
- No code written today - the day went to keeping @raisxs_bot healthy (watchdogs, relay, usage guard all green), the reel watch, and Netflix payment/security follow-ups.
- Today's concept (Python): keep secrets out of code - a program should never hardcode API keys or bot tokens. Instead it reads them from environment variables (e.g. `os.environ.get("BOT_TOKEN")`) or from a file with 600 permissions. That is why my @raisxs_bot's token and Gemini key live in `~/.config/telegram-bot/`, never in the public `chat_bot.py` on GitHub.

## 2026-10-10
- Weekend project started: the RTX 3080 Avito price-tracker skeleton is up at `~/workspace/price-tracker/` - it fetches Avito listings and parses prices already.
- Two milestones left for me: write the CSS selectors (the README shows exactly how) and build the price history + Telegram alert.
- Real-world snag: Avito started showing a "verify you're human" checkbox from the server's end (probably blocking datacenter IPs), so the live test data for my selectors is on hold - either a one-time click-through or running the tracker from my home PC where Avito loads normally.
- Today's concept (HTML/CSS): CSS selectors are how a scraper points at the right HTML - `.price` means any element with class "price", `div.title` means a `<div>` with class "title". Writing good selectors is what makes a tracker grab exactly the prices and skip the junk around them.

## 2026-10-12
- No code written today - the day went to keeping @raisxs_bot healthy (watchdogs, relay, usage guard all green), a new batch of Tashelhit words from my WhatsApp chats sent off for translation, and a fresh Avito pull showing six RTX 3080 cards at or below my 4,500 dh target.
- Today's concept (automation): cron - the Linux scheduler behind my @raisxs_bot watchdogs, the 15-minute reel watch and the German phrase jobs. A line like `*/15 * * * * command` means "run every 15 minutes"; the five fields are minute, hour, day-of-month, month and day-of-week.

## 2026-10-13
- No code written today - the day went to keeping @raisxs_bot healthy (watchdogs, relay, usage guard all green), the reel watch, German phrases and anime checks. Instagram blocked DM reads server-side for a few hours (HTTP 403 gating from Meta, not a broken login); reads worked again later on their own.
- Today's concept (Python): virtual environments - a `venv` is a private folder holding the exact packages one project needs, so the bot's libraries never clash with the system Python. That is what `ai-bot`'s `requirements.txt` is for: inside its venv you run `pip install -r requirements.txt` and the project gets exactly the packages it was built with.

## 2026-10-14
- No code written today - the day went to keeping @raisxs_bot healthy (watchdogs, relay, usage guard all green), the reel watch, German phrases and anime checks.
- RTX 3080 market update: the 4,000 dh Founders Edition and the 4,400 dh ASUS TUF sold within days; a new Gigabyte Gaming OC 10GB appeared at exactly 4,500 dh in Meknès - cheap cards move in about two days, so a tracker alert has to fire the same day to be useful.
- Today's concept (Python): dictionaries - `seen = {"FEs": 4000}` maps a label to a value, and `seen["FEs"]` reads it back instantly. A price tracker keeps seen listings in a dict so it can alert only when a new card appears or a price actually changes.

## 2026-10-15
- No code written today - the day went to keeping @raisxs_bot healthy (watchdogs, relay, usage guard all green), the reel watch (two new comedy shares reacted and forwarded), German phrases, and a brief Instagram API outage that fixed itself. The 3080 market was re-checked morning and afternoon: the fresh cards at or under my 4,500 dh target are still the Meknès 4,500 dh Gigabyte Gaming OC and the Rabat 3,000 dh Gigabyte Gaming OC. tracker.py untouched since Oct 10, so the selector milestone is still open.
- Today's concept (Python): JSON - APIs speak JSON, a text format that looks like a Python dict. `json.loads(response.text)` turns an API response into a real dict, and you read values with keys like `data["items"][0]["price"]`. The @raisxs_bot reads Telegram's getUpdates answers this way, pulling each incoming message out of the JSON response.

## 2026-10-16
- No code written today - the day went to keeping @raisxs_bot healthy (watchdogs, relay, usage guard all green), the reel watch, and German phrases. The 3080 market was re-checked this morning: the Rabat 3,000 dh and the Meknès 4,500 dh Gigabyte Gaming OC cards are still live, but no new cheap cards appeared. tracker.py untouched since Oct 10, so the selector milestone is still open.
- Today's concept (Django): Django is the Python web framework behind my third project idea - a dashboard. It splits a site into Models (the database tables, e.g. `Listing(title, price)`), Views (Python functions that fetch data and decide what to show), and Templates (HTML pages filled with that data). One day the price tracker could be a Django app with a web dashboard instead of a script that prints to the terminal.

## 2026-10-17
- No code written today - the day went to keeping @raisxs_bot healthy (watchdogs, relay, usage guard all green), the reel watch, German phrases #20-22 and anime alerts. Non-coding threads: researched the European Solidarity Corps (found 6 live projects open to Morocco) and got an 11-page INDH food-truck dossier built for me. tracker.py untouched since Oct 10, so the selector milestone is still open.
- Today's concept (automation): work in UTC, display local time - servers and cron jobs should always run on timezone-less UTC; convert to the user's local time only when showing something to a human. That is why my bot's cron jobs are pinned to UTC: the scheduler's Africa/Casablanca data was stale (+01 instead of +00), and UTC pinning fixed it. In Python: `from datetime import datetime, timezone` and `datetime.now(timezone.utc)` gives the real "now" anywhere on Earth; for display, `astimezone(ZoneInfo("Africa/Casablanca"))` turns it into Morocco time.

## 2026-10-18
- No code written today - the day went to launching the natural-products selling venture: a new Avito seller account "Isaac Rais" was created (phone number WhatsApp-verified) and the combined listing was submitted, sitting "en moderation" (ad ref 78434053); the Facebook Marketplace amlou listing was published (under review). A twice-daily buyer-message watch for the listings was set up. tracker.py/README are untouched since Oct 10 - the CSS selectors and price-history + Telegram alert milestones are still open.
- Today's concept (automation): polling vs webhooks - my @raisxs_bot polls Telegram with getUpdates every few seconds (pulling for new messages); a webhook would have Telegram push updates to my server instead (less delay), but it needs a public URL and an always-on server, so polling is the right call for a bot running on my home PC.
## 2026-10-19
- No code written today - the day went to starting the B1 German Phase 1 drills (phrases #1 and #2 sent via @raisxs_bot from the rebuilt 231-phrase list), delivering the INDH platform-visit checklist (Castilla or El Mers, Wednesday morning recommended after the rain forecast check), and the twice-daily Marketplace buyer watch (no buyer messages yet). tracker.py untouched since Oct 10, so the CSS-selector and price-history + Telegram-alert milestones are still open.
- Today's concept (automation): at-least-once delivery and idempotency - on 2026-10-18 the bot answered my "aff025a" message twice because the reply path answered but never bumped the "seen" file, so the next run thought the message was still unhandled and answered again. The fix pattern: mark each message seen in the same step as replying, and make the handler idempotent (safe if it ever runs twice). Any queue or cron worker that retries jobs needs this, or people get double replies.

## 2026-10-20
- Big shipping day: my animated developer portfolio went live on GitHub Pages - new public repo `portfolio` with one self-contained index.html (particle hero, typewriter roles, animated skill bars, project cards), deployed from branch main. Live at https://mustaph333.github.io/portfolio/ ; branding and title switched to my real name, Mustapha Rais, for public/professional material.
- Built PyREA, a working mini version of the viral REA project in pure Python (stdlib only): an evidence-first analyzer for Python sources (ast), JavaScript (pattern matching) and binaries (magic bytes, entropy, strings with offsets) that labels every finding observation / derivation / inference / unknown. 4 unit tests pass, and the samples reproduce REA's famous Dino findings. Pushed as public repo `pyrea` (MIT) - my first real open-source release.
- Installed the GitHub app on my phone and signed in as mustaph333. Also learned what a commit hash is: just GitHub's receipt label for each save - nothing to paste anywhere.
- Today's concept (AI tooling): an MCP server is a standard plug that lets an AI coding agent (Claude Code, Codex, Cursor, Gemini CLI) call real tools - REA is exactly that: an MCP server wiring AI agents into Ghidra, JADX and APKTool so they can analyze software without the source code. PyREA's roadmap lists an MCP-server mode as a next step.

## 2026-10-21
- No code written today - the day went to planning and decisions: picked the COD order manager (for Instagram/WhatsApp sellers in Morocco) as the first app to build with my Python/Django stack, and settled my Europe-path questions (ALX account ready, no certificate needed for the remote jobs I am aiming at). The full step-by-step build plan for the COD app is waiting on my go.
- Today's concept (Django): forms - when a customer types their name, phone, city and product on the order page, a Django form takes that raw input, validates it (phone number looks right, nothing required is missing) and hands clean data to the view, which saves one `Order` row in the database. That is the whole path from "customer taps send" to an order sitting in the dashboard: HTML form -> Django form (validate) -> model.save() -> dashboard row.
## 2026-10-22
- Portfolio animation upgrade (built, push still landing): after a reel about GSAP, I had GSAP 3.15.0 (all plugins free now) and Lenis installed locally and wired into my portfolio - smooth wave scrolling plus scroll-triggered fade/rise reveals on every section below the hero (trailer, stats, about, skills, services, projects, journey, contact), all driven by one shared GSAP ticker so scrolling stays in sync. Verified it still works with the CDN blocked and respects prefers-reduced-motion; the GitHub Pages push had not landed at check time.
- B1 German drills continued - phrase #12 of 231 from the Phase 1 list, sent via @raisxs_bot.
- Today's concept (frontend JS): a scroll-animation library like GSAP's ScrollTrigger turns the page's scroll position into a progress number - 0 to 1 as a section slides into view - and maps that onto the animation, so opacity and position follow the scroll instead of a fixed timer. It replaces hand-written scroll listeners because every animation updates in one per-frame batch, which is what keeps it smooth.
## 2026-10-23
- Portfolio iteration day (built at my direction): three versions went live - the hero fixed for speed and feel after my report (the WebGL canvas was asking for the weak "low-power" GPU instead of my RTX 2060, so it now uses the default GPU; aurora render scale 0.5 at ~20fps, dots capped at ~30fps, preloader 600ms, and the mouse-following custom cursor removed entirely), the aurora cores re-coloured from near-white to mint-green (#4ade80) at my request, and a full rebuild in Relay's section rhythm using only my own content (hero -> TRAILER -> About -> stack -> Services -> Work -> live PyREA terminal -> metrics -> Journey -> contact footer).
- Published my own language levels and work email on the portfolio: French, English - Fluent, German - Learning, Japanese - Basic, Arabic - Native, plus mustaphaxswork@gmail.com as a visible contact link.
- Judged AI video generators myself on real output clips: Wan 2.1 was "bad clearly ai slop"; ranked Wan 2.2 5B best of the four (Kling 3.0, Veo 3.1, LTX-2.3, Wan 2.2 5B). Concept learned: hosted video APIs cost real credit - Pollinations' Wan 2.2 endpoint answered "payment required" on my account, so I chose the free Colab GPU route. A Wan 2.2 5B text-to-video notebook and a zero-shot Seed-VC voice-conversion notebook (Atlas target sample embedded) are ready in my clipforge repo; first runs still pending.
- B1 German drills continued - phrases #13, #14 and #15 of 231 from the Phase 1 list, sent via @raisxs_bot.
## 2026-10-24
- Portfolio recolor day (built at my direction): sampled Relay's real palette from the GetLayers reel and repainted my portfolio - warm black #0a0a08 background, chartreuse-lime #a3e635 accent replacing emerald #4ade80 everywhere, hero trails sweeping lime -> green -> mint -> cyan. Then fixed two readability bugs I spotted: the "Open to work" line was dim grey (now bright lime and bold) and a scroll fade was washing the whole hero column out to 45% opacity (fade removed, drift kept). Pushed and live-verified.
- Built two stick-figure explainer videos with the HyperFrames HTML-to-MP4 pipeline: "$1 in the 1900s" (46s, Atlas narration, burned subtitles) and "Why do we have to work?" (67s, Bud narration). I rejected the second video's animation ("animation is bad use another tool") and it was rebuilt with Manim (58s, hamster wheel spinning clean) - Manim is now the candidate tool for the whole series.
- B1 German drills continued - phrases #16, #17 and #18 of 231 from the Phase 1 list, sent via @raisxs_bot (morning, afternoon, evening).

## 2026-10-25
- Video-tool verdicts changed twice today: the polished Manim v3 of "Why do we have to work?" (58s, Bud narration, tag/subtitle overlap fixed) was delivered, but I ordered a switch to Higgsfield instead, so Manim is not the series tool after all. Higgsfield's free-tier sign-in is still blocked: Google sign-in works from my side, but its Cloudflare "Verify you are human" check keeps failing - no account created, nothing paid, no test clip yet.
- Proved a free alternative end to end: installed OpenMontage (open-source agentic video studio) and rendered a 60s vertical documentary, "How Bees Make Honey", from real stock footage with local narration and burned subtitles - $0, zero API keys, no payment. The narration is local piper-tts (clearly synthetic) and two stock clips' licences still need checking before any public use. My verdict on this style vs the stick-figure route is still open.
- B1 German drills continued - phrase #19 of 231 from the Phase 1 list, sent via @raisxs_bot.

## 2026-10-28
- Portfolio language switcher built at my direction and pushed to mustaph333/portfolio main (commit 2161caf154f70abfbc7dee7ada0abe4584cf7a63): EN/FR/ES/AR switcher in the header, 194 data-i18n keys, Arabic as full RTL, choice saved in localStorage. At last check GitHub Pages was still serving the old version - a propagation lag, not a build failure.
- Video-tool verdict: I ordered a free-tool rerender of the stolen-$10M stick-figure reel and chose Manim - a 69s vertical version was delivered - then rejected it ("only Higgsfield is good in animation") and chose the real Higgsfield route. Sign-in access is now available, but on HOLD: no test clip, payment, or plan change until I say go.
- B1 German drills resumed after the usage-guard pause lifted: evening phrase 24/231 sent via @raisxs_bot ("Er ist heute Morgen zu spät zur Arbeit gekommen." / "He arrived late for work this morning."); index now 25.
- Today's concept (Python): list comprehensions - `[p for p in prices if p <= 4500]` builds a new list in one line, keeping only the items that pass the test. It replaces a loop plus an `if` plus an `append`, and it is exactly how a price tracker would filter Avito listings down to the ones under a target price.

## 2026-10-29
- Orange cartoon explainer test: a 12s vertical Manim scene was built and delivered - pomelo + mandarin circles merge into one orange, Bud narration (voice verified, no Helio), burned-in subtitles. A subtitle defect (subs rendered at the top over the tag) was found on frame check and fixed before delivery. Told him straight that free tools cannot draw the reference reel's cute cartoon faces - verdict on the test still pending.
- 2D cartoon tool research delivered at his ask: ranked Animaker first (best DIY match; free tier watermarked; Arabic voiceover unverified), then Powtoon, Steve AI, Blender (free, steep learning curve), Vyond (best quality, from ~$58/mo). Offered to verify Animaker's Arabic voice before any payment - unanswered.
- B1 German drills: phrase #25 of 231 sent via @raisxs_bot ("Sie hat ein ganzes Brot allein gegessen." / "She ate a whole loaf of bread by herself."); index now 26.
- ESC France (Saint-Brieuc, closes Mon 2 Nov 17:00): sent the full 7-item ask (info only he can supply plus his own EU Login step); the motivation-letter draft is already with him. Unanswered.


## 2026-10-30
- Portfolio recolor day (built at my direction): from an @yacine.off.dev reel screenshot, I ordered the lime scheme swapped to noir-and-blue - near-black #0B0B0F background, bright blue #1E6BFF accents (buttons, links, badges, glows, "Open to work" line, blue light trails). Pushed to mustaph333/portfolio main and live-verified (the page went from 128,685 to 199,546 bytes, lime gone) - and the EN/FR/ES/AR language switcher (pushed 28 Oct) finally went live in the same rebuild after GitHub Pages lag. Concept learned: Pages only serves a push after a build + propagation delay - the first live check still showed the old page, four minutes later it showed the new one. Verify live, never re-push blindly. My verdict on the look is still pending.
- Video tooling facts learned: my Higgsfield account is live ("XS super YT" @raisxs, "Pro Plan", 610 credits, credits expire at cycle end with no rollover) but on HOLD until I say go. Cost math: Kling 4.0 720p at ~11.25 credits per 5 seconds means about 4 full 60-second videos from the balance; Seedance 2.5 720p (35 credits/5s) manages about 1. I chose "Go Higgsfield" over OpenHiggsfield (free studio, but every generation bills my own API key). Also verified from a promo reel: VoiceStudio is a real open-source voice tool, but its default weights are CC-BY-NC - audio made with them cannot be monetised.
- I proposed a new editing plan: bro supplies AI-painted images (vertical 1080x1920), I cut the video myself in DaVinci (zooms, pans, voiceover, music, text). My next move: pick the topic, scene count and style.
- B1 German drills continued - phrases #28, #29 and #30 of 231 from the Phase 1 list, sent via @raisxs_bot (morning, afternoon, evening).

## 2026-10-31
- Documentary remake project kicked off (my ask): "like the عبداللطيف+ 'الهنود الحمر' doc, but in my cartoon style, in Arabic and English". I ordered Canva access and signed in with my own account. I picked the format - one 60s reel - and delegated the editorial choices. Today: 8-scene script with AR + EN narration lines, 8 scene images (first 5 painted on my Canva account, last 3 via Pollinations after the Canva image quota ran out), and two narrated voiceovers (EN 49s, AR 61.4s). Assembly into "Red Indians 60s - EN" and "- AR" video designs in my Canva web editor is still in progress - nothing delivered to me yet.
- Tool check on the reel I sent (Stickman Video Director): real and free, but code-drawn stickman animation - the same family as the Manim versions I rejected - and it needs a coding agent plus a paid AI-model subscription to run. Conclusion: it will not pass my bar; my 610 Higgsfield credits stay the quality route (still on HOLD until I say go).
- Today's concept (auth): OAuth - a "Sign in with X" button never hands the app my password; it opens X's own login page and gives the app a limited token for exactly what I approved. That is how Canva got connected. Also learned: Canva's API builds designs but not video - the real video assembly happens in Canva's web editor, which is why that step runs through a signed-in browser session.

## 2026-11-01
- No code written today - the day went to keeping @raisxs_bot healthy (watchdogs, relay, usage guard all green), the reel watch (funny-share reactions only, no new reels from the three friends), and the evening German drill.
- B1 German drills continued: phrases #34, #35 and #36 of 231 from the Phase 1 list, sent via @raisxs_bot (morning, afternoon, evening) - index now 37.
- Today's concept (Python): JSON - my bot saves its memory in JSON files (reel watermarks, seen-line counts, usage-guard state). `json.dump()` turns a Python dict into a text file, and `json.load()` reads it back on the next run. That is how a script "remembers" what it already did after the computer restarts.

## 2026-11-02
- No code written today - the day went to keeping @raisxs_bot healthy (watchdogs, relay, usage guard all green) and flagging two fresh USAFIS immigration lures in my inbox.
- B1 German drill: phrase #39 of 231 sent via @raisxs_bot (evening) - index now 40.
- Today's concept (Python): `sorted()` - it returns a new sorted list without touching the original: `sorted(prices)` for numbers, `sorted(names, reverse=True)` for Z-to-A. Unlike `list.sort()` it never mutates in place, so it is safe to call on data you still need in the original order.

## 2026-11-03
- No code written today - @raisxs_bot ran healthy all day until the weekly usage limit hit 95% at 20:06 and the usage guard paused all automation (resume after the weekly reset). Answered my Dahua camera question (forgotten password -> factory-reset procedure) and flagged another USAFIS lure.
- B1 German drills: phrases #40 and #41 of 231 sent via @raisxs_bot (morning + afternoon) - index now 42; the evening drill was skipped after the pause.

## 2026-11-04
- No code written today - the day went to closing out my wallet question (what a "token code" can and can't do: 12/24 English words = seed phrase, a long letters-and-numbers string = private key - both are the login; a short SMS/email code is not, for Trust Wallet/MetaMask) and riding out the usage-limit pause, which lifted at 17:06 after the weekly reset - all automation back on.
- B1 German drill: phrases #42 and #43 of 231 sent via @raisxs_bot (afternoon + evening) - index now 44.
- Today's concept (Python): `dict.get()` - `config.get("token")` reads a key without crashing if it is missing (returns None instead of raising KeyError), and `config.get("retries", 3)` supplies a fallback default. It is the safe way to read optional settings - one unexpected field in Telegram's JSON reply can't take the whole bot down.

## 2026-11-05
- JINX XS launch day: my brand is now JINX XS (not RAIS XS), @jinx__xs on Instagram, switched to a public Creator account, bio rewritten and links to my YouTube, Facebook and TikTok added. The Red Indians v5 reel (47.8s) went live on all four platforms the same day - Instagram reel DfWfjWBj7LO, YouTube Short ty9khPevrcg, Facebook reel 1706623220797480, TikTok @jinx_xsss (118 views in the first hour).
- Built v5 at my direction with a real ffmpeg pipeline: 8 Higgsfield clips (Kling 4.0, 168.75 credits total, ~325 left) keyed over my own images with my explainer character big and centred. Concept learned: ffmpeg's `blend` filter has no "min" mode - `blend=all_mode=darken` IS the min, so wall and floor green were keyed in parallel branches and combined with darken (chained colorkeys do not compose, each one rewrites the alpha channel). Scene 4's green speckles needed colorkey similarity raised to 0.16.
- Long-form video started: a full 12-scene Arabic script for a ~10-minute Red Indians video was written and delivered, and the complete narration was recorded (Bud voice) - 8:00 of audio, not 10, because the script paces faster than planned. Format agreed: still images with slow zoom/pan plus voiceover, character only in 4 scenes (~45 credits) - a fully animated 10 minutes would cost ~1,350 credits.
- B1 German drills continued - phrases #44, #45 and #46 of 231 from the Phase 1 list, sent via @raisxs_bot (morning, afternoon, evening) - index now 47.

## 2026-11-06
- No code written today, but a big shipping day for the nuclear survival series: I generated all the images myself in Meta AI on my phone - 7 scenes for Part 1, then all 20 landscape scenes for the 10-minute YouTube version - and the full video was built and delivered (10:03, Magnus voice, verified Arabic end-to-end). I reviewed it and caught two places where the picture didn't match the words (scene 1: no tea, no children; scene 3: the shelter door still open) and sent replacement images for both.
- Voice lesson from today: the voice I picked (Magnus) was identified by measuring pitch - the TikTok reel voice sits at ~98.5 Hz, which matched Magnus, not Bud. I also learned a TTS voice can translate my Arabic text and speak English instead, and the only way to catch it is to transcribe the finished audio and check it.
- B1 German drills continued - phrases #47, #48 and #49 of 231 from the Phase 1 list, sent via @raisxs_bot - index now 50.
- Today's concept (AI tooling): Whisper transcription as a check - never trust that audio says what the script says. A speech-to-text model (faster-whisper) listens to the finished recording and reports the language it actually hears, so a voice that silently translated Arabic into English gets caught before the video goes out. Same idea as a unit test: don't trust the input, verify the output.

## 2026-11-07
- Big video day for the nuclear survival series: I generated 10 of the 11 missing images myself in Meta AI (scenes 1, 3, 9, 11, 15, 16) so every narration beat gets its own picture; one is still missing (scene 16c, the final detector check and first smile). A re-cut of the 10-minute video is in progress, splitting scenes at each narration beat with a new build script (build-10min-v2.py) that uses Whisper word timestamps to find the cut points.
- Started the English version for my second channel: full English script written, Magnus English narration recorded for all 20 scenes, 18 of 20 video parts built - then I stopped it and parked the build; nothing was uploaded.
- B1 German drills continued - phrases #50, #51 and #52 of 231 from the Phase 1 list, sent via @raisxs_bot (morning, afternoon, evening) - index now 53. Also confirmed my Trust Wallet logs in with a 12-word seed phrase (not 24) - the 12 words are the login, a short code is not.
- Fixed a real bug in my bot tooling: the send script (send.sh) still embedded a stale, invalid Telegram token, so phrase #52 never actually went out even though the script printed "sent". It now reads the working token from ~/.config/telegram-bot/token at runtime instead of hardcoding it. Today's concept (automation): a script printing "sent" is not proof of delivery - verify the real result (the API answering ok:true with a message_id) before trusting the output. Same idea as a unit test: check the outcome, not the log line.

## 2026-11-11
- No code written today - the day went to the weekly usage reset (automation paused since 8 Nov, back on after the 17:06 reset), a live GitHub audit of my own repos for the CV Bouchra is redoing, and a new standing rule: every video and reel gets a professional cover/thumbnail before it goes up.
- Live GitHub audit for my CV (checked today, not from memory): I have 5 public repos and 1 star total - ClipForge holds the star; the 4 main projects are the Telegram bot, ClipForge, PyREA and my portfolio. The old "6 repos / 2 stars" figure in yesterday's draft was wrong.
- B1 German drill: phrase #53 of 231 sent via @raisxs_bot (evening) - index now 54.
- Today's concept (Python): reading the GitHub API - `requests.get("https://api.github.com/users/mustaph333/repos")` returns a JSON list, one dict per repo, with fields like `name` and `stargazers_count`. That is how today's audit counted my repos and stars without opening the website: one HTTP call, `response.json()`, then `len(repos)` and `sum(r["stargazers_count"] for r in repos)`. Public data needs no token; private data does.

## 2026-11-12
- New project day: I decided to build the AI shop-camera service myself (from the Take One reel) and got v1 delivered - `count_people.py` counts people entering, measures counter wait, logs visits to CSV with a summary, and runs on my RTX 2060. It takes an IP camera, a Dahua/Hikvision DVR, a webcam or a video file, with an Arabic guide and RTSP formulas. Untested on my own cameras yet - webcam is the easiest first trial; cashier matching and a nightly WhatsApp report are phase 2.
- The internet-blackout video went live on all four platforms today: «ماذا لو انقطع الإنترنت عن العالم؟ — 30 يوماً بلا شبكة», 6:12 pro version with a title card, 126 burned-in Arabic subtitle lines, a JINX XS end card and loudnorm audio. I generated all 33 images myself in Meta AI and sent a new trucks image for scene 5 ("غير القديمة بالجديد"). YouTube m5U5p2Lnvhg, TikTok 7707199935543872774, Instagram Dfouu5UunIU, Facebook 1697292068662149. The vanished-geniuses reel v2 also went live overnight with my two fixes (new restaurant scene for Meyer's "they poisoned me" beat, Tesla redrawn to look like Tesla).
- New video started: my Arabic version of the "why are rich countries cold" reel - 12-scene script and 13 image prompts written, narration next; my character appears in only 2 of the 12 scenes, on my order.
- B1 German drills continued - phrases #54, #55 and #56 of 231 from the Phase 1 list, sent via @raisxs_bot (morning, afternoon, evening) - index now 57.

## 2026-11-13
- Rich-cold video finished and rebuilt twice at my direction: v2 fixed the colonization scenes with the market, town/flag and gold-workers images I sent, then v3 redrew all 15 images from scratch so the video carries no "Made on Muse" AI label - the label comes from an invisible watermark inside Meta AI pictures, which survives copying and re-encoding, so the only clean fix is remaking the images. Then I had the flat-style "arrival of the West" image added at the start of scene 9 and the simple America-arrival image at the start of scene 8. Publishing still waits on my call.
- B1 German drills continued - phrases #57, #58 and #59 of 231 from the Phase 1 list, sent via @raisxs_bot (morning, afternoon, evening) - index now 60.
- Today's concept (AI tooling): C2PA metadata vs invisible watermarks - a finished video file can be metadata-clean (ffprobe shows only standard encoder tags, no C2PA) and still get labelled by Instagram, because the label comes from a signal hidden inside the picture pixels themselves. Checking file metadata is not enough; the image source matters too.

## 2026-11-14
- Bitcoin video built and published on all four platforms: "لماذا البيتكوين غالٍ، ومن يملكه؟" - a 12-scene script written from live-verified facts (BTC ~$67k that day, all-time high $126,210 on 6 Oct 2025, Strategy 850,364 BTC, BlackRock ~795,921, Satoshi ~1.1M dormant, governments ~619k), 24 images (two per scene, swapped mid-scene on Whisper word timings), ElevenLabs Abdullah narration verified as Arabic with Whisper, voice from second 0, metadata clean, professional cover. Live Public: YouTube Shorts fgIfpA9E7Lw, Instagram reel DftvCsSOYkw, Facebook reel 1611849816879329, TikTok 7707937456800271668 - TikTok needed the saved vault login (I had forgotten the password) plus my own email verification code in the live browser.
- B1 German drills continued - phrases #60, #61 and #62 of 231 from the Phase 1 list, sent via @raisxs_bot (morning, afternoon, evening) - index now 63.
- Research: verified live that @zackdfilms is the biggest page making animated explainer shorts like mine - 11.5M followers, vs @kurzgesagt 1.6M and @things__explained (the page I remake) 495k.
- Today's concept (security): email verification codes (2FA) - when a site does not trust a sign-in, it sends a one-time code to the account owner's email and only lets you in after you type it back. That is why the TikTok upload needed me, not just the saved password: the code proves the person signing in also owns the email. Never paste a password or a code into a chat - type it only on the site's own sign-in page.
## 2026-11-18
- Heist video built and published on YouTube only, on my order: Arabic (Fusha) remake of the @saveo.house "$10M" Days 1-5 compilation - 8:42, 46 images in the new cinematic painterly style, PIL HUD overlays (suspicion meter only rising 35 to 94%, cash counter only falling, clocks), ElevenLabs Abdullah narration Whisper-verified as Arabic, voice from second 0, metadata clean, custom thumbnail, 14 tags. Live Public: https://youtu.be/pPtHjm1bpNM - it ends on the audience vote «خُذه» / «اقطعه», and Day 6 depends on the comments. (The first upload attempt failed because the 146 MB master was too big for the browser uploader; a lighter re-encode went up instead.)
- Studied 13 @saveo.house videos and wrote the imitation playbook - day-by-day escalation, hard numbers on screen, rules stated as laws, binary comment vote at the end. This cinematic style is now the standard for all my videos, replacing the Amazon flat look.
- Checked Anthropic's "Claude for Open Source" program from a reel: real (6 months free of the $200/mo Ultra plan), but it needs widely used open-source work - 500+ dependent repos, 100+ packages, or 200,000 monthly downloads, or 100+ accepted pull requests. With 5 public repos and 1 star I am not eligible yet, and the reel's "$200/mo in API credit" claim is false - it is a personal subscription only.
- Today's concept (Python/PIL): a font only covers the characters it was built with - NotoNaskhArabic-Bold has no dash or $ glyph, so those rendered as empty boxes in the video HUD. Mixed Arabic/Latin lines have to be drawn as separate pieces, each in a font that covers its characters.
- B1 German drills continued - phrases #63 and #64 of 231 from the Phase 1 list sent via @raisxs_bot (afternoon and evening).

## 2026-11-19
- Black hole video v2 built in Nat Geo documentary style: real NASA SVS footage plus real EHT photos of Sgr A* and M87*, photoreal CGI stills for the other beats, hero only at the opening and closing. Publish ordered per platform - YouTube in 4K, Instagram/Facebook/TikTok vertical; the 4K and vertical renders were still running when this log was written.
- Explored AI voice cloning for narration: VoiceStudio's default engine is CC-BY-NC (non-commercial) - unsafe for monetised videos. Cloning my own voice is rights-safe, and the Seed-VC route avoids the licence problem. Still need to record my 30-second voice sample.
- Looked into automating DaVinci Resolve with Python: Resolve's scripting API can import media, build a timeline scene by scene and set render settings. Bro offered to write an auto-assembly script for the Red Indians long video.
- Today's concept (Python/automation): a script driving another app through its API follows the same pattern as my Telegram bot - connect, send commands, handle the result. No new code written today. B1 German drills continued - phrases #66, #67 and #68 of 231 sent via @raisxs_bot.

## 2026-11-20
- No code written today - the day went to Instagram (asked about the new Content Protection tool for my reels; it is app-only and not showing in my dashboard yet, so activation is still unconfirmed) and the usual bot/reel watches, all green.
- B1 German drills continued - phrases #69, #70 and #71 of 231 sent via @raisxs_bot (morning, afternoon, evening).
- Today's concept (Python/automation): `subprocess.run` - Python can run an external program like ffmpeg with `subprocess.run(["ffmpeg", ...], check=True)`; `check=True` raises an error if the command fails, and `capture_output=True` keeps its stdout/stderr for logging instead of printing to the terminal. That is how a Python script can drive ffmpeg renders the way my video pipeline does.

## 2026-11-21
- No code written today - the day went to the lost-inventions video: v2 rebuilt with real moving footage (16 of 24 beats real, no space imagery), then the audio fix delivered - last-scene narration re-recorded slower with real pauses, visuals untouched, end card +0.5s. Still unpublished, awaiting my order; Instagram goes Trial Reel first when it does.
- B1 German drills continued - phrases #72 and #73 of 231 sent via @raisxs_bot (morning and afternoon); evening phrase #74 prepared.
- Today's concept (video/audio): a video file can claim one length but play faster if its audio track has gaps - v2's AAC audio claimed 186.5s but only held ~166.1s of real samples, so players skipped the gap and the voice suddenly sped up. The fix was a one-pass decode and re-encode with no speed filters, plus checking the audio envelope to confirm a steady pace throughout.

## 2026-11-22
- No code written today - the day went to the rare-diseases video («أمراض نادرة تمنح قدرات خارقة»): I ordered it published this evening, and the publish is in progress on all four platforms - YouTube as a regular video, Instagram as a Trial Reel first, Facebook and TikTok. Instagram is waiting on my login, and the live links are still to confirm.
- B1 German drills continued - phrases #75, #76 and #77 of 231 sent via @raisxs_bot (morning, afternoon, evening) - index now 78.
- Today's concept (Python): `pathlib` - the modern way to work with file paths. `Path("data/seen.json")` is a path object, not a plain string: `path.exists()` checks it is there, `path.read_text()` reads it, `path.write_text(data)` writes it, and `path / "subfolder"` joins paths without worrying about slashes. My bot's state files (reel watermarks, seen counts, usage-guard state) are all plain file paths like this, and `pathlib` would make that file code shorter and safer than building paths by string concatenation.

## 2026-11-25
- Butterfly genetics remake ("The Genetic Code Behind a Butterfly's Colors"): studied the original frame by frame (Whisper transcript with word timings), built the hook example v4 with a strong push-in (zoom 1.00->1.50, then macro wing scales), and prepared a Colab notebook to animate my own image with free Wan 2.2 image-to-video motion. I then flipped to Higgsfield and all 11 shots were generated (Kling 4.0, 720p, 5s each, vertical, silent) - shot 1 needed a vertical redo after the first came out square - 12 clips at 12.5 credits each, 150 credits spent, balance now 176.
- Learned two things about video tooling: Higgsfield output follows the start image's shape (a square start image gives a square clip, so vertical needs a vertical start image), and vertical Kling output is 720x1308, not 720x1280. Also, ASS subtitle alpha is inverted - 00 is opaque and FF is transparent, so &HFFF2E3B8 renders invisible.
- Reusable Python scripts left in ~/workspace/butterfly-video/work/: transcribe.py (faster-whisper with word timestamps), words.py (word-timing JSON dump), build_hook_ass.py (word-by-word glowing ASS subtitles built from Whisper timings, using the correct script words, not Whisper's spelling noise).
- B1 German drills continued - phrase #78 of 231 sent via @raisxs_bot ("Er wartet seit einer Stunde auf den Bus." / "He has been waiting for the bus for an hour.") - index now 79.

## 2026-11-26
- Butterfly genetics video finished and published: picked Mazen Lawand as my Arabic narration voice after comparing 17 voices (ElevenLabs, avocado TTS and Piper), then built the voiced version with ffmpeg scripts (assemble_voiced.py, assemble_voiced_nosub.py), removed the burned-in subtitles, added a big-title cover, and published it on YouTube, Instagram, Facebook and TikTok.
- Researched AI video tooling: the Google Flow MCP repo from a reel I sent was dead (404, the account does not exist). Found a real alternative instead - gflow-cli (PyPI, MIT licence, listed in the official MCP Registry, 29 MCP tools): it makes Veo 3.1/Omni video and Nano Banana/Imagen images, video bills my own Flow credits while images cost none, and it has a --no-spend mode. Still deciding whether I have Google Flow access at all.
- Checked a $399 "Lifetime unlimited" OmniRogue offer and decided against it: "unlimited" Seedance 2.5 means 480p 5-second clips only, Kling 4.0 is not in the unlimited-models list, and Trustpilot is 3.1/5 with complaints about limits and refunds. Also learned Real-ESRGAN (free, Video2X on my PC) can upscale 480p to 720p - it sharpens and rebuilds detail but is not true native 1080p.
- B1 German drills continued - phrases #79 and #80 of 231 sent via @raisxs_bot ("Ich helfe meiner Schwester bei den Hausaufgaben." / "Gib mir bitte das Salz, es steht neben dem Herd.") - index now 81.

## 2026-11-27
- Built the restaurant table-watch version of my smart shop-camera script (`table_watch.py`): table zones that go green/red, a 5-minute unattended-table alert, a dirty-table timer, and logging of every seating to CSV. It compiles clean and is ready to test with a webcam (`python table_watch.py --source 0`) or a recorded video file. Real setup still needs the venue (shop or cafe), the camera type and brand for the exact link, and one still photo from each camera showing the tables to set the zones.
- Sorted out the free AI-video picture: Seedance 2.5 is NOT free at any resolution - the 480p unlimited figure was OmniRogue's paid $399 Lifetime Pass. The only free route is Dreamina daily credits (about 120/day, varies by region): Seedance 2.5 at 720p costs 37 credits/sec (a free day is about 3 sec, below the 4-sec minimum clip), while Seedance Mini at 5 credits/sec gives about 24 sec/day. For upscaling on my PC, Video2X 6.4.0 with the Real-ESRGAN processor (720p/2x) on my RTX 2060.
- B1 German drills continued - phrases #82, #83 and #84 of 231 sent via @raisxs_bot ("Das Geschenk ist von meiner Tante aus Deutschland." / "Er interessiert sich für Autos und repariert sie gern selbst." / "Ich denke oft an meine Familie in Marokko.") - index now 85.

## 2026-11-28
- Today's concept (Python): virtual environments - a venv (`python3 -m venv .venv`) gives each project its own isolated packages, so installs never touch the system Python. System pip refuses installs outside a venv (PEP 668, "externally managed environment") - the fix is one venv per project, then `pip install` inside it.
- B1 German drills continued - phrases #85, #86 and #87 of 231 sent via @raisxs_bot ("Ich lerne Deutsch, weil ich in Deutschland eine Ausbildung machen möchte." / "Er spart jeden Monat Geld, weil er ein Auto kaufen will." / "Ich weiß, dass der Zug um neun Uhr abfährt.") - index now 88.

## 2026-11-29
- No coding today - the day went to video work (undersea-cable video build and publish), which stays out of this log by rule.
- Today's concept (Python): `argparse` - the standard-library module that turns command-line flags into variables, e.g. `python table_watch.py --source 0` picks the webcam while `--source video.mp4` picks a file. `parser.add_argument('--source', default=0)` defines the flag, `parser.parse_args()` reads it, and the value decides which video source OpenCV opens.
- B1 German drills continued - phrases #88, #89 and #90 of 231 sent via @raisxs_bot ("Sie sagt, dass sie morgen früher kommen kann." / "Wir bleiben heute zu Hause, weil es stark regnet." / "Er ist glücklich, weil er die Prüfung bestanden hat.") - index now 91.

## 2026-12-02
- No coding today - the day went to the usage-guard pause lifting after the weekly reset (automation back on, @raisxs_bot healthy again) and admin threads.
- Today's concept (Python): f-strings - `f"Price: {price} dh"` drops a variable's value straight into a string, much cleaner than joining pieces with `+`. My @raisxs_bot builds its Telegram replies this way, e.g. `f"Hello {name}"`.
- B1 German drills continued - phrase #91 of 231 sent via @raisxs_bot ("Ich glaube, dass Übung wirklich den Meister macht." / "I believe practice really makes perfect.") - index now 92.

## 2026-12-03
- No coding today - Isaac has been quiet since yesterday evening, and the day went to keeping @raisxs_bot healthy (watchdogs, relay, usage guard all green) and the reel watch.
- Today's concept (Python): the `json` module - `json.load()` reads a JSON file into a Python dict or list, and `json.dump()` writes one back. My @raisxs_bot stores its state this way (seen-message files, language-mode flags), so it remembers things between restarts.
- B1 German drills continued - phrases #92, #93 and #94 of 231 sent via @raisxs_bot ("Sie trinkt viel Wasser, weil das gesund ist." / "Ich habe gehört, dass du einen neuen Job suchst." / "Er kann nicht kommen, weil sein Auto kaputt ist.") - index now 95.

## 2026-12-04
- No coding today - the day went to admin threads (the Amendis bill, the amlou buyer draft, the Meta One Essential trial ending 5 Dec) and keeping @raisxs_bot healthy (watchdogs, relay, usage guard all green).
- Today's concept (Django): the ORM - instead of writing SQL by hand, you query the database with Python: `Order.objects.filter(city="Tanger")` returns every order from Tangier, and `.count()` tells you how many. That is how the COD order-manager dashboard would list and count orders without a single SQL string.
- B1 German drills continued - phrases #95, #96 and #97 of 231 sent via @raisxs_bot ("Wir freuen uns, dass du uns bald besuchst." / "Sie ist müde, weil sie die ganze Nacht gearbeitet hat." / "Ich denke, dass wir morgen mehr Zeit brauchen.") - index now 98.

## 2026-12-05
- No coding today - the day went to keeping @raisxs_bot healthy (watchdogs, relay, usage guard all green) and the reel watch.
- Today's concept (Python): `enumerate()` - looping with `for i, word in enumerate(words)` gives you both the index and the item, so you don't need a separate counter variable. My @raisxs_bot could use it when numbering the Tashelhit words it sends back in a list.
- B1 German drills continued - phrases #98, #99 and #100 of 231 sent via @raisxs_bot ("Er bleibt länger im Büro, weil er die Arbeit heute fertig machen muss." / "Alle sagen, dass dieses Restaurant sehr gut ist." / "Ich lerne jeden Tag, weil ich die Prüfung im Frühjahr bestehen will.") - index now 101.

## 2026-12-06
- No coding today - the day went to video work (king parable v2), which stays out of this log by rule.
- Today's concept (Python): the `logging` module - `import logging`, then `logging.basicConfig(level=logging.INFO)` and `logging.info("bot started")` writes timestamped log lines instead of bare `print()` calls. Levels go DEBUG, INFO, WARNING, ERROR, so you can silence the chatty stuff and keep the errors; with a file handler the messages land in a log file, so a crash leaves a trail to read afterwards. My @raisxs_bot could log each reply this way instead of printing to the terminal.
- B1 German drills continued - phrases #101, #102 and #103 of 231 sent via @raisxs_bot ("Sie ruft mich an, weil sie eine Frage hat." / "Er hat mir erklärt, dass der Ofen sehr heiß wird." / "Ich bin sicher, dass wir das zusammen schaffen.") - index now 104.

## 2026-12-07
- No coding today - the day went to keeping @raisxs_bot healthy (watchdogs, relay, usage guard all green) and the reel watch.
- Today's concept (Python): sets - a `set` only keeps unique items, so `processed = set()` plus `if msg_id not in processed` is the fast way to check whether something was already handled. Membership checks stay quick no matter how big the set gets, unlike scanning a list from the start each time. That is how my reel-react check keeps its 243 processed message IDs without ever reacting twice to the same share.
- B1 German drills continued - phrases #104 and #105 of 231 sent via @raisxs_bot ("Wir nehmen den Bus, weil das Taxi zu teuer ist." / "Sie lacht, weil der Witz so lustig war.") - index now 106.

## 2026-12-08
- No coding today - the day went to video work, which stays out of this log by rule, and keeping @raisxs_bot healthy (watchdogs, relay, usage guard all green).
- Today's concept (Python): `dict.get()` - `mode = lang_mode.get(chat_id, "tashelhit")` returns the stored value if the key exists, or the default instead of crashing with a `KeyError` the way `lang_mode[chat_id]` would. That is the safe way to read per-chat state in my @raisxs_bot, where a brand-new chat has no entry yet.
- B1 German drills continued - phrases #107, #108 and #109 of 231 sent via @raisxs_bot ("Obwohl er müde war, hat er noch lange gearbeitet." / "Es regnet stark, deshalb bleiben wir zu Hause." / "Sie ist krank, aber sie geht trotzdem zur Arbeit.") - index now 110 (#106, "Wenn ich Zeit habe, rufe ich dich an.", went out late on 2026-12-07).

## 2026-12-09
- No coding today, so this is a study note only - no completed work to log.
- Today's concept (Python/AI): `try` / `except` around an API call - wrap the risky call (for example asking an AI model for a reply) in `try:`, and put a fallback reply in `except Exception:` so one failed request does not crash the whole bot. Catching the error, logging it, and answering with a simple fallback keeps @raisxs_bot alive for the next message.
- B1 German drills continued - phrases #110, #111 and #112 of 231 sent via @raisxs_bot ("Wenn das Wetter gut ist, gehen wir ans Meer." / "Obwohl das Essen teuer war, hat es nicht gut geschmeckt." / "Er lernt jeden Tag, deshalb wird sein Deutsch immer besser.") - index now 113.

## 2026-12-10
- No coding today, so this is a study note only - no completed work to log.
- Today's concept (Python/automation): HTTP timeouts - `requests.get(url, timeout=10)` tells Python to give up after 10 seconds instead of waiting forever on a slow or dead server. Without a timeout, one hung API call can freeze a bot or a scheduled script indefinitely; with one, it raises an error you can catch, log, and retry on the next run. Every network call in @raisxs_bot should carry a timeout for exactly this reason.
- B1 German drills continued - phrases #113, #114 and #115 of 231 sent via @raisxs_bot ("Wenn ich in Deutschland bin, möchte ich viele Städte sehen." / "Obwohl ich wenig Geld habe, bin ich zufrieden mit meinem Leben." / "Der Zug war verspätet, deshalb bin ich zu spät gekommen.") - index now 116.

## 2026-12-11
- No coding today, so this is a study note only - no completed work to log.
- Today's concept (Python/automation): environment variables for secrets - `os.environ.get("API_KEY")` reads a key from the environment instead of hard-coding it in the source. That keeps tokens out of GitHub history (where anyone can find them forever) and lets the same code run locally and on a server with different keys. If the variable is missing, fail early with a clear message rather than crashing later on a confusing API error.
- B1 German drills continued - phrases #116, #117 and #118 of 231 sent via @raisxs_bot ("Wenn du Hilfe brauchst, sag mir einfach Bescheid." / "Er spricht langsam, aber ich verstehe trotzdem nicht alles." / "Wenn man gesund bleiben will, muss man Sport machen.") - index now 119.

## 2026-12-12
- No coding today, so this is a study note only - no completed work to log.
- Today's concept (Django): URL routing with path converters - `path("users/<int:id>/", views.user_detail)` matches only a whole number and passes it to the view as an `int`, so `/users/abc/` returns a 404 instead of crashing the view. Naming the route (`name="user-detail"`) lets templates and redirects build the URL with `reverse()` instead of hard-coding it, so changing the path later breaks nothing.
- B1 German drills continued - phrases #119, #120 and #121 of 231 sent via @raisxs_bot ("Obwohl sie weit weg wohnt, besucht sie uns oft." / "Ich war müde, deshalb bin ich früh ins Bett gegangen." / "Wenn der Ofen heiß ist, kommen die Brote hinein.") - index now 122.

## 2026-12-13
- Built Desktop Cat v1: a Python/tkinter floating, draggable, always-on-top desktop cat with a Gemini brain called over plain HTTPS, a witty-cat personality that matches English/Arabic, and memory in `memory.md`/`memory.json` read before replies.
- Today's concept (AI agents): an agent "learning" is mostly writing memory files and reading them before acting - learned commands and mistake notes persist, even though the underlying model itself does not get smarter. The cat also uses a hard action allowlist (open app/website, search, reminders; typing/keys only after confirmation; no delete, no arbitrary shell).
- B1 German drills continued - phrases #122, #123 and #124 of 231 sent via @raisxs_bot ("Obwohl der Test schwer war, habe ich ihn bestanden." / "Sie spart Geld, deshalb kauft sie nichts Unnötiges." / "Wenn ich mehr verdiene, schicke ich meiner Familie Geld.") - index now 125.

## 2026-12-14
- No coding today, so this is a study note only - no completed work to log.
- Today's concept (Django): `get_object_or_404` - in a detail view, `post = get_object_or_404(Post, id=id)` returns the object or a clean 404 page if it does not exist, instead of crashing with a `DoesNotExist` 500 error. It pairs with yesterday's URL routing: the route captures `<int:id>`, and the view safely turns that id into an object or a not-found response.
- B1 German drills continued - phrases #125, #126 and #127 of 231 sent via @raisxs_bot ("Obwohl es kalt war, sind wir spazieren gegangen." / "Der Bus ist ausgefallen, deshalb musste ich zu Fuß gehen." / "Ich muss morgen früh aufstehen, weil ich um sieben anfange.") - index now 128.

## 2026-12-15
- No coding today, so this is a study note only - no completed work to log.
- Today's concept (Django): QuerySet filtering - `Post.objects.filter(published=True).order_by("-created_at")` builds a database query step by step, but Django does not actually run it until the results are used (for example in a template loop). This lazy evaluation means chaining filters is cheap, and adding `[:5]` turns into a LIMIT so the database only returns the five rows needed instead of the whole table.
- B1 German drills continued - phrases #128, #129 and #130 of 231 sent via @raisxs_bot ("Er kann sehr gut kochen und will Koch werden." / "Wir dürfen hier nicht rauchen, das ist verboten." / "Sie wollte gestern anrufen, aber sie hatte keine Zeit.") - index now 131.

## 2026-12-16
- Desktop cat (my PC AI agent on my own Gemini key) went from v2 to v2.3.0 pushed to GitHub: dry-run plan popup with Yes/No before acting, a dangerous-action wall in code (typing/clicking/keys/clipboard-read always ask; delete/send/pay/password/shell refused), screen vision with click planning, memory re-read before every reply, and a free English voice (edge-tts, offline fallback). Auto-update added so code files only are downloaded from GitHub (hard allowlist, compile check, .bak rollback; config, memory and notes never touched), plus skills/*.md playbooks - gaming coach, driver-watch and anime-watch. v2.4.0 spoken greeting built and tested (46/46); its GitHub push is still pending my approval tap, and first run on my PC is not confirmed yet.
- Chose AI automation for local shops as my first money project and prepared the plan and demo kit: WhatsApp FAQ bot, shop-camera counting with a nightly report (no face recognition), founding pricing for the first 3 clients. The WhatsApp Business API connection and hosting still need to be built.
- B1 German drills continued - phrases #131, #132 and #133 of 231 sent via @raisxs_bot ("Er muss am Wochenende auch arbeiten, das ist normal im Hotel." / "Ich konnte nicht kommen, weil ich krank war." / "Er will mitkommen, weil wir auf den Markt gehen.") - index now 134.

## 2026-12-17
- PC xs (my desktop AI cat) is alive on my PC after I installed Python 3.15. Learned that closing the cmd window kills it, so `pythonw main.py` keeps it running without the black window. Mic fix v2.9.1 pushed live: pyaudio has no Python 3.15 wheel, so the ears now use `pip install SpeechRecognition sounddevice` instead.
- Phone xs got the Siri-style voice-only redesign pushed (no buttons, tap to talk, long-press for settings, Siri glow rings), plus always-listen with no beep and a low-battery mode. GitHub Actions builds for the phone APK succeeded through the day.
- Voice fallback lesson: Gemini cloud TTS hit its free daily quota (HTTP 429) and Edge TTS timed out on a dead IPv6 answer on my network, so I picked the offline Kokoro Fenrir deep male voice from exact samples. Chain is now Kokoro Fenrir -> Edge Andrew -> Google -> phone voice; Actions run 50017456520 succeeded, and my install plus the one-time Fenrir voice download verdict is still pending.
- B1 German drills continued - phrase #134 sent via @raisxs_bot ("Man soll jeden Tag genug Wasser trinken." / "You should drink enough water every day") - index now 135.

## 2026-12-18
- Phone xs (my AI cat) got the complete Jarvis update pushed today - GitHub Actions run 50382646232 green. It adds WhatsApp/Instagram notification announcements that ask reply/open/ignore (a reply is only sent after my spoken yes, and codes stay hidden), camera and screen eyes, morning briefing and routines, live translation and a German tutor, money guard and diary, call and location helpers, Tangier prayer times, focus/screen-time tools, shopping and cooking help, health tracking, a code tutor, journal, flashlight and find-my-phone.
- Earlier the same day the phone-control + free-talk build was pushed green too (Actions run 50233983354), then superseded by the Jarvis build. Lesson: Android notification access, Accessibility control and usage access cannot be granted by the app itself - I have to enable "xs messages", "xs phone control" and usage access once in settings. Install and on-phone tests ("briefing", "what is this", "prayer times", "flashlight on") are still pending, so it is built, not yet proven on my phone.
- B1 German drills continued via @raisxs_bot - the shared phrase index is now 140.

## 2026-12-19
- Phone xs accent-learning and all-commands build went green (GitHub Actions run 50445294882), then the Gemini Hydrogen brain upgrade on top went green too (run 50446568689) - fast thinking for quick answers, deeper thinking for smart mode, older Gemini models as backup. Install link delivered; on-phone tests are still unconfirmed, so it is built, not yet proven.
- More phone xs builds went green today: error-surfacing so a failed Gemini connection shows the exact error instead of just "no internet" (run 50456718926), sentry mode + multi-task commands (run 50463808477), and a smart-brain layer with deeper thinking for hard questions, a critic self-check, grounding for current facts and Fast/Balanced/Max-smart budgets (run 50467910965).
- Usage-pattern learning and offline-first for phone xs: first builds failed (Maven Central 429 rate-limiting, then an Offline.kt compile error), and after I approved the push the combined build went green (run 50532828746) with the install link sent in the evening. Usage learning stays local with banking/password apps excluded and auto-open off by default; offline mode covers local commands, cached answers and a research queue that answers when internet returns. Install and tests still pending.
- Set a free-only rule for xs and my builds: no subscriptions, paid phone numbers or paid installers - free tiers with my own keys, or a one-time payment I own forever after checking the lifetime terms.

## 2026-12-20
- Phone xs companion/alive/max-automation stack compiled green as Version 2026.12.20.5 (GitHub Actions run 50599867598): unlock check for new WhatsApp messages / Instagram reels, alive "quiet genius" mode that speaks only at useful moments, routines, YouTube/Instagram research summaries, auto-reply drafts and a daily queue - sending/posting/paying still needs my spoken yes. I removed the offline Fenrir and Google voices; the chain is now Gemini cloud voice -> Edge Andrew -> phone voice as emergency only. Kotlin lesson: never name a top-level object `Companion` inside a class that has its own companion object - it gets shadowed and the build fails with unresolved references; renamed to `XsCompanion`. Install and on-phone tests are still unconfirmed.
- Renamed the wake word to Nova on both phone and PC xs (Siri/x/xs kept as aliases): phone Version 2026.12.20.6 compiled green (run 50604917335), and PC xs got streaming vision (v3.2.0, diff-gated screen frames with a fast frame-loop fallback, talk-over interrupt, privacy pause) plus v3.3.0 with a Desktop icon and Windows autostart, pushed for auto-update on next start. I rejected the paid Gemini Live route as too expensive - free only. PC restart and live tests still pending.
- Started Bixby-like hearing for phone Nova: offline Vosk keyword spotting for the wake word (about 41 MB model downloadable in settings, screen-off hearing, energy gate) pushed as Version 2026.12.20.7, but the Actions build failed on a clobbered comment line in Prefs.kt, not the wake ear itself. Fix v2026.12.20.8 is prepared and compile-checked locally, not pushed yet - I batch GitHub pushes to avoid repeated approval cards.
- B1 German drills continued via @raisxs_bot - the shared phrase index is now 146.

## 2026-12-21
- Phone Nova fix v2026.12.20.8 was pushed and compiled green (GitHub Actions run 50738663422, commit 0a326ef) with Bixby-like Vosk offline wake-word hearing, but install and on-phone tests were unconfirmed. When I tested by saying "Nova" repeatedly it did not respond: diagnosis was that without the Vosk wake model it fell back to a wake-only recogniser whose AUTO language rotation (en-US to en-GB to ar-MA to fr-FR) made each attempt harder, and mishearings did not count as wake.
- Phone Nova v2026.12.21.1 was built with a wake fix (always-hear while the screen is on when the Vosk model is missing, ambient wake pinned to en-US, Noah/Nora/no-va-type mishearings counting contextually) and Edge Andrew as the only voice, removing the crashing Gemini cloud voice locally. It was reported pushed and compiling, but no green build, install or on-phone test was shown yet, so it is not proven working.
- Asked how to make Nova smarter and reviewed the gaps: it already has hard-question thinking, a critic double-check, feedback lessons and did-you-mean, but live price/current-fact checks, natural memory learning and recall are still weak; a free plan for those was prepared and my choice is pending. A comprehension fix v2026.12.21.2 was also built locally (top-5 speech alternatives, unclear commands ask "did you mean?", yes/no answers teach heard-to-meant corrections) but not pushed yet - approval pending, compile/install/test unconfirmed.
- B1 German drills continued via @raisxs_bot - the shared phrase index is now 149.

## 2026-12-22
- Researched Skydive/VoiceOS-style computer-use AI and how to make my agent feel realtime: screenshot-and-click loops are seconds per step, not instant, so the plan is natural commands, an instant acknowledgement, and doing the task in the background. Also checked an NVIDIA key and PersonaPlex - free Gemini stays the brain (vision, voice and agent work in one), full PersonaPlex is English-only and officially needs 24 GB VRAM, so only its barge-in/interrupt idea is worth copying small.
- Pivoted Nova to Bro, core only: removed the cat and all companion bloat, made it a generic app anyone can download with nothing personal about me in it, a professional Skydive-like session/UI, first-open self-introduction, and learning which apps the user uses so it can open them and do tasks. Phone Bro v2026.12.22.4 (session-only Start/Stop for battery, floating orb/bar outside the app, wake by saying "Bro", in-app Settings update button that keeps the key and settings) and PC Bro v3.4.0 were built core-only with Edge Andrew as the only voice, did-you-mean for unclear speech, and a spoken yes before sending, posting or paying. I approved the UI.
- The batched GitHub push for Bro landed in the evening: build #50 failed on a missing binary icon and dead bloat, then a vector `bro_orb.xml` plus stubs fix (commit 7bdbd1f) made run #51 succeed, producing the phone APK artifact. Lesson: binary assets that cannot go through the push need a vector/text replacement the build can compile. Install and on-phone/PC tests are still unconfirmed, so Bro is built and green, not yet proven working on my devices.
- B1 German drills continued via @raisxs_bot - the shared phrase index is now 152.

## 2026-12-23
- Tested Bro on my phone and found real problems: the floating bar covered the bottom of the screen, "Instagram" was misheard as "signal", scroll and open-after-close often failed while Bro falsely said done, and it said my name as "Rice". Ordered hearing/understanding first, no fake "done", and closest-installed-app suggestions when I say open something.
- Iterated Bro through .7/.9/.11: orb-only outside the app (draggable, animation only while listening/speaking to save energy), Instagram aliases plus did-you-mean that learns on yes, verified open/scroll before claiming success, Rais pronounced rah-EES, a circle icon and smoother orb animation. The .11 build went green; install over the old app (key/settings stay) and the on-phone test are still unconfirmed.
- Learned why in-app Update/download fails: no GitHub Release exists yet, so the updater 404s and Actions artifacts need login. A one-time workflow paste in GitHub's web UI is needed so builds publish a Release bro.apk, with manual install meanwhile.
- B1 German drills continued via @raisxs_bot - evening phrase #152, index now 153.

## 2026-12-24
- Explored Python scripting inside Blender: a `scene.py` script builds and animates a 3D scene programmatically instead of clicking everything by hand, with the source and .blend kept for reuse. Lesson: rendering is the bottleneck - about 4 minutes for 5 seconds at low resolution on a weak VM, so code can generate a scene fast but frames still cost real compute.
- Learned the remote-automation setup for my own PC: Tailscale puts the PC on a private network and SSH lets me run programs on it remotely, but both must be on - the PC was not appearing on Tailscale yet, so it needs Tailscale Connected plus SSH enabled before any remote Blender work can run on its RTX 2060. Readiness still unconfirmed.
- B1 German drills continued via @raisxs_bot - phrases #153 to #155 sent today, index now 156.

## 2026-12-25
- Bro .12 was pushed and the GitHub build went green, then I phone-tested it: the fluid orb looked right and Instagram opened fast, but scroll still failed and hearing was still not right. Honest test result recorded instead of calling it done.
- Bro .13 was pushed green with a hearing root-cause fix (clear commands are no longer blocked by did-you-mean when the speech recogniser returns no confidence), parser/flow/speech fixes, a scroll fallback chain, a big Start/Pause/Stop easy UI, a daily silent update check, and the orb capped at about 30fps only while active to save battery. Install over the old app and the phone test are still unconfirmed, so .13 is built, not yet proven working.
- Explored the open-source open-skydive project (MIT, not installed) for ideas worth stealing for Bro: change-gated screenshots, a fast reflex layer, check-steps verification so the app never falsely says done, and element-by-number actions. Its "no API key" claim is half-true - it still needs a paid plan, a local model, or an API key.
- SSH key login to my own Windows PC over Tailscale finally worked after fixing the authorized_keys encoding and permissions, so programs can run on the PC in the background with no remote-desktop mouse on screen. Lesson: SSH failures are often file encoding/permissions, not the network.

## 2026-12-26
- Debugged my Telegram bot's systemd service: it crash-loops with `407 Proxy Authentication Required` on getMe even with a fresh proxy config file, while the same file works from an interactive shell. Root cause: the egress proxy credentials are bound to the session that created them, so a systemd service cannot authenticate with them. Lesson: when the same config works in one process and fails in another, check what identity/session each process runs under, not just the file contents. A direct launch is the workaround for now; polling is still unverified, so the bot is not confirmed up.
- Remote PC access lesson continued: the PC was on, but SSH over Tailscale got no reply and the tunnel was closed. Both Tailscale showing Connected and the OpenSSH Server service running are needed after boot before any remote command can reach the PC - check those first instead of retrying blindly.
- B1 German drills continued via @raisxs_bot - the shared phrase index is now 162.

## 2026-12-27
- Set up Google Antigravity, an AI coding agent, on my own PC (app plus the agy CLI, with Node, Python and FFmpeg) and signed in myself. Lesson: the agy CLI cannot run over a plain SSH session because SSH cannot reach Windows Credential Manager, where the login token lives - the workaround is an interactive scheduled task in my desktop session that writes its output to a file.
- Remote PC automation over Tailscale/SSH worked today: updated the NVIDIA GPU driver (621.40 to 621.47, verified active) and AMD chipset software, and applied performance settings (Ultimate Performance plan, Game Mode on, Game DVR off). Found my 3200MHz RAM kit running at only 2133MHz because XMP is off in the BIOS - I will fix that at home, it is not done yet.
- Telegram bot debugging continued: the systemd service still crash-loops with `407 Proxy Authentication Required` because the egress proxy credentials are bound to the session that created them, but a direct launch was verified polling (getUpdates HTTP 200) in the evening. Lesson: the watchdog must check for a live direct process before starting the systemd unit, or every run revives the crash-loop.
- B1 German drills continued via @raisxs_bot - the shared phrase index is now 165.

## 2026-12-28
- Telegram bot debugging continued: the proxy credentials differ per exec call, so the bot must be launched in the same call that inherits the proxy environment - sourcing a proxy.env file written by an earlier call gives `407 Proxy Authentication Required`, and the systemd service still crash-loops for the same reason. A direct launch was verified polling (getUpdates HTTP 200) several times today. Lesson: a config file can be correct and still fail if the credentials inside it belong to a different session; the watchdog still needs reworking to check for a live direct process first and revive directly.
- Scheduling/timezone lesson: my phone clock runs old Casablanca +01, one hour ahead of real Morocco time (UTC+0), so my daily automation reminders were shifted one hour earlier in UTC to land at the stated time on my phone. Lesson: always pin a cron job's timezone explicitly and state which clock a time refers to, or reminders silently fire an hour off.
- B1 German drills continued via @raisxs_bot - the shared phrase index is now 167.

## 2026-12-29
- Checked 8 Muse upgrade GitHub repos from a reel before trusting any of them: all 8 are real, but most were created that month, and only muse-xkit (read X without login) and muse-doctor (checks for leaked secrets and broken skills) add anything new for me - the rest duplicate what I already have. Lesson: a repo existing is not proof it is safe or useful; read the code before installing unknown repos. Nothing was installed.
- Checked what it takes to run the Muse Glimmer 1.5 model locally: it is a 30B model needing 24GB+ of VRAM (32GB comfortable), far beyond my RTX 2060 6GB and 16GB RAM, so it is not practical on my PC. Lesson: local AI is limited first by model size versus VRAM - check the hardware requirement before downloading a model. No install ordered.
- Telegram bot operations continued: the direct chat_bot.py poller was relaunched and verified polling (getUpdates HTTP 200) several times today after its log went stale, while the systemd unit was left inactive because that route still crash-loops with `407 Proxy Authentication Required`. Lesson: the watchdog must check the live direct process and its log first, and revive directly, instead of re-enabling a known crash-looping service.
- B1 German drills continued via @raisxs_bot - the shared phrase index is now 170.

## 2026-12-30
- Scoped a new Bro-for-Muse Android app with everything useless removed: its only jobs are hearing me speak and letting bro use my phone (see the screen, tap, type, scroll, open apps) - no Gemini and no extra features. Version 0.1.2 (package xs.bro.muse, installs beside Bro) was delivered by rebranding the MuseDive core with apktool because the Gradle source build was blocked on the VM, with the source fork kept for later. Lesson: when a full source build is blocked, repackaging a working core can ship a testable app, but it is not the same as building from source. Install, pairing and on-phone test are still unconfirmed, so it is not proven working yet.
- Learned how the phone pairing works: my PC is needed one time only to pair, after which the phone connects to Muse directly over the internet and the PC can stay off.
- Diagnosed my PC hard-freezing only in games from the crash log: nvlddmkm error 153 right before every freeze, with NVIDIA driver 621.47 installed on 27 Dec and the crashes starting 28 Dec. Lesson: correlate the crash timestamps with what changed just before they started before changing hardware settings. A clean rollback to driver 617.42 was offered but not approved or done yet.
- B1 German drills continued via @raisxs_bot - the shared phrase index is now 173.

## 2026-12-31
- Installed Bro-for-Muse v0.1.3 on my phone (same signing key, installs over v0.1.2 without uninstalling) with a built-in offline QR scanner, after v0.1.2's scanner showed unavailable on my S9. Lesson: keeping the same signing key is what lets an update install over the old app and keep its data.
- Debugged the Bro-for-Muse pairing flow end to end: Allow Community Devices was already on, but MG-win was not found in Muse Devices, the PC Muse Pair timer expired, and same-phone Bluetooth advertising found nothing. Pairing is still not completed, so the app is not proven working yet - it waits until I can reach my PC again for the token paste, MG-win and QR scan, or use a second device.
- Security lesson from the pairing attempt: an SDK token pasted into chat is exposed and must be revoked and regenerated before any use, never stored or reused from chat - a fresh token should only be pasted directly into Muse Pair on the PC.
- Telegram bot operations continued: the direct chat_bot.py poller died and was revived directly several times today, each time verified with fresh getUpdates HTTP 200 polls, while the systemd unit was left inactive because that route crash-loops with `407 Proxy Authentication Required` from per-session proxy credentials.
