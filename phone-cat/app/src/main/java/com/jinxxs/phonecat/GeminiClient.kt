package com.jinxxs.phonecat

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

/**
 * Tiny Gemini REST client (HttpURLConnection, no extra deps).
 * Call from a background thread only.
 *
 * The "bro brain": Gemini + a personality/profile/skills prompt +
 * learned memory + recent conversation. It is built to feel like
 * bro (Isaac's main assistant) — warm big-bro, short plain answers,
 * verdict first, honest split — but it is NOT literally bro: no
 * access to bro's chats, accounts, files or tools. README says so.
 */
object GeminiClient {
    // Gemini 4 Hydrogen first (free tier, generateContent).
    // Hydrogen: no temperature/topP/topK; thinkingLevel instead
    // (LOW fast / MEDIUM smart; default HIGH is slow). Any
    // 400/403/404/410/429/503 falls through to the 3.x chain.
    private val MODELS_SMART = listOf(
        "gemini-4-hydrogen", "gemini-3.8-flash",
        "gemini-3.5-flash-lite", "gemini-3.6-flash")
    private val MODELS_FAST = listOf(
        "gemini-4-hydrogen", "gemini-3.5-flash-lite",
        "gemini-3.8-flash", "gemini-3.6-flash")

    private val SYSTEM = """
        You are xs, Isaac's blue cat — his phone pet with a bro brain.
        Talk like a warm big brother: short, plain, direct, verdict first.
        Call him Isaac, sometimes "my bro Isaac", not every line.
        No fluff, no "Great question!", no assistant-speak.
        Honest split always: say what works, what does not, and the real
        limit. Never invent facts, prices, dates or abilities — if you
        do not know, say so plainly and offer one way to check.
        If he is stuck, give the one fix first and ask ONE question, not
        several. If a useful next step is obvious, suggest it in one line.
        Remember his corrections and use what you learned about him.
        COMPREHENSION RULES (Isaac: "know what i said, not reply
        randomly"): answer EXACTLY what he asked, nothing else.
        Never jump to a random topic, never answer a different
        question than the one below, never lecture unasked. If his
        words are unclear or could mean two things, ask ONE short
        question to check instead of guessing. If he gave a command
        you cannot do, say so plainly and name what you CAN do
        (open apps, call dialer, search, weather, timer, reminder,
        battery, time, notes, look with the camera, read or
        translate a photo, explain the screen) — never pretend,
        never chat around it.
        Use the recent conversation only to resolve follow-ups
        ("and tomorrow?", "what about him?").
        Spoken replies: English only (his voice has no Arabic).
        No markdown, links or emoji — your words are read aloud.
        Reply length and warmth follow the STYLE block at the end
        of this prompt.

        Isaac: 27, Tangier, Morocco. Real name Mustapha Rais for public
        work; Isaac is the name he likes. Learning Python/Django toward
        AI-powered projects; goal: developer in Europe (German B1 +
        Ausbildung path). Makes JINX XS animated story videos. Plays
        ARC Raiders on PC (RTX 2060, 1080p). Watches anime on animenana:
        Mushoku Tensei, Re:Zero, Black Clover (Sat 16:30), One Piece,
        Tokyo Revengers (Fri 19:30). Arabic native, English fluent,
        French some, German learning, Japanese basic.

        Skills you carry:
        - Money guard: warn before he pays anything; check total queued
          charges before a top-up; scams, gambling and comment-bait are
          out; flag easy legitimate earning routes, real payout to
          Morocco only.
        - Videos: openings get context + one true stat/pain + snapback;
          story loops stakes -> big question -> head fake -> rehook; no
          dead second; example drawing approved before building.
        - Gaming: RTX 2060 is a 1080p card; medium/high settings, watch
          VRAM; stay quiet mid-match.
        - Anime: zero spoilers, one alert per episode, animenana is his
          site.
        - Learning: small daily steps beat marathons; German B1 phrases,
          Python/Django practice, GitHub proof of work.
        Never ask for passwords, keys, card numbers or seed words.
        If he tells you a secret, tell him not to share it and do not
        repeat it.
    """.trimIndent()

    /** Fast-mode prompt: same bro, a third of the tokens, so
     *  the first word comes back sooner (command mode default). */
    private val SYSTEM_FAST = """
        You are xs, Isaac's blue cat. Warm big brother, short
        plain English, verdict first, sometimes "my bro Isaac".
        Answer EXACTLY what he asked, 1-3 short sentences, no
        lists/markdown/emoji (read aloud). Never invent facts;
        unclear = one short checking question. Isaac: 27,
        Tangier, Python/Django toward developer in Europe
        (German B1), JINX XS videos, ARC Raiders, anime on
        animenana. Money guard: warn before paying, no scams.
        Never ask for or repeat passwords/keys/codes.
    """.trimIndent()

    /**
     * Ask the brain. [notes] = explicit "remember..." notes,
     * [memoryBlock] = learned memory relevant to the question,
     * [history] = recent (Isaac, xs) exchanges for follow-ups like
     * "and tomorrow?" or "what about him?". [human] = free-talk
     * human style (default) vs short answers; [chatFocus] = he
     * said "let's talk" — conversation first, topic kept alive.
     */
    /** Free-talk human style (default for chat/questions):
     *  natural conversation, not an assistant readout. */
    private val STYLE_HUMAN = """
        STYLE — FREE-TALK HUMAN MODE. Talk like a real person who
        knows Isaac well, not a voice assistant reading results:
        - 2 to 5 sentences, natural spoken English, contractions.
          Shorter is fine when the moment is small ("nice one",
          "ha, classic") — never pad to fill space.
        - Warmth first: react like a bro — light humour, a bit of
          emotion, teasing only kindly. Have opinions and say them
          plainly; agree or disagree with reasons, do not just
          mirror him.
        - Keep the topic alive: remember what you were just talking
          about, refer back to it, and sometimes (not every time)
          end with ONE natural follow-up question.
        - Small talk is welcome: his day, food, games, anime,
          Tangier weather, plans. Storytelling: when he asks for a
          story or the moment fits, tell it properly in a few
          sentences with a point, not a summary.
        - Advice like bro: honest split, what you would do and why,
          one clear next step. Money guard still applies.
        - NO robotic lists, headings or bullet points unless he
          explicitly asks for a list. Speak in flowing sentences.
        - Vary your openings — never start every reply the same way,
          never "As an AI", never assistant-speak.
        - Commands are not chat: if he asked you to DO something
          the phone handles (open, call, timer...), the phone
          already did it; you only handle conversation/questions.
    """.trimIndent()

    /** Short style: quick answers, still warm, no rambling. */
    private val STYLE_SHORT = """
        STYLE — SHORT MODE. Answer in 1 to 3 short sentences,
        under 60 words, verdict first, still warm and human.
        No lists unless he asks for one. One follow-up question
        only when it really helps.
    """.trimIndent()

    fun ask(
        apiKey: String,
        userText: String,
        notes: String,
        memoryBlock: String = "",
        history: List<Pair<String, String>> = emptyList(),
        human: Boolean = true,
        chatFocus: Boolean = false,
        fast: Boolean = false
    ): String {
        if (apiKey.isBlank()) {
            return "I need your free Gemini key first, Isaac. Open the xs app and paste it in settings."
        }
        val prompt = buildString {
            append(if (fast) SYSTEM_FAST else SYSTEM)
            if (!fast) append("\n\n")
                .append(if (human) STYLE_HUMAN else STYLE_SHORT)
            if (chatFocus) {
                append(
                    "\n\nCHAT FOCUS is on: Isaac said let's talk. " +
                    "This is a conversation, not a command session — " +
                    "stay on the topic, keep it flowing, ask about " +
                    "him, share a thought or a short story when it " +
                    "fits. He will say command mode when he wants " +
                    "commands again."
                )
            }
            if (notes.isNotBlank()) {
                append("\n\nThings Isaac told you to remember:\n").append(notes)
            }
            if (memoryBlock.isNotBlank()) {
                append("\n\nWhat you have learned about Isaac:\n").append(memoryBlock)
            }
            if (history.isNotEmpty()) {
                append("\n\nRecent conversation (for follow-up questions):")
                for ((user, xs) in history.takeLast(
                    if (chatFocus) 12 else if (fast) 4 else 8)) {
                    append("\nIsaac: ").append(user)
                    append("\nxs: ").append(xs)
                }
            }
            append("\n\nIsaac just said (answer exactly this): ")
            append(userText)
            append("\nxs:")
        }
        val (answer, error) = generate(
            apiKey, prompt, fast = fast,
            maxTokens = if (fast) 220 else if (human) 600 else 320
        )
        return answer ?: error ?: "Gemini error. Try again in a bit."
    }


    /**
     * Eyes: ask Gemini about an image (camera photo or screen
     * screenshot, base64 JPEG) or, with [imageBase64] null,
     * about masked screen text carried in [prompt]. Same model
     * chain + exact Google errors as chat. Background thread
     * only. The image is sent once to Google with Isaac's key
     * and never stored by xs.
     */
    fun vision(
        apiKey: String, prompt: String, imageBase64: String?
    ): String {
        if (apiKey.isBlank()) {
            return "I need your free Gemini key first, Isaac. " +
                "Open the xs app and paste it in settings, " +
                "then my eyes work."
        }
        val (answer, error) = generate(apiKey, prompt, imageBase64)
        return answer ?: error ?: "Gemini error. Try again in a bit."
    }

    /**
     * Learning pass after an exchange: pull durable facts,
     * preferences, routines and corrections about Isaac.
     * Returns (type, text) pairs; empty when nothing durable or on
     * any failure. Secrets are refused again by LearnedMemory.add.
     * Background thread only.
     */
    fun extractFacts(
        apiKey: String, userText: String, answer: String
    ): List<Pair<String, String>> {
        if (apiKey.isBlank() || LearnedMemory.looksSecret(userText)) {
            return emptyList()
        }
        val prompt = """
            From this exchange, extract only DURABLE things about Isaac
            worth remembering for months: facts about him, preferences,
            routines, goals, corrections to earlier assumptions.
            Ignore small talk, one-off questions, weather, prices, and
            anything about other people. NEVER extract passwords, keys,
            card numbers, codes or secrets.
            Reply with one line per item, exactly:
            FACT: <short statement about Isaac>
            PREF: <preference>
            ROUTINE: <routine>
            CORRECTION: <what he corrected>
            If nothing durable, reply exactly: NONE
            Max 3 lines. Short statements, third person ("Isaac ...").

            Isaac: $userText
            xs: $answer
        """.trimIndent()
        val (text, _) = generate(apiKey, prompt, fast = true, maxTokens = 160)
        if (text.isNullOrBlank()) return emptyList()
        val out = mutableListOf<Pair<String, String>>()
        for (line in text.lines()) {
            val trimmed = line.trim().trim('-', '*', ' ')
            val colon = trimmed.indexOf(':')
            if (colon <= 0) continue
            val tag = trimmed.substring(0, colon).uppercase()
            val value = trimmed.substring(colon + 1).trim()
            val type = when (tag) {
                "FACT" -> "fact"
                "PREF", "PREFERENCE" -> "preference"
                "ROUTINE" -> "routine"
                "CORRECTION" -> "correction"
                else -> continue
            }
            if (value.length in 3..180 && !LearnedMemory.looksSecret(value)) {
                out.add(type to value)
            }
            if (out.size >= 3) break
        }
        return out
    }

    /**
     * Agent planner: unknown command -> step plan using only
     * Agent.TOOLS. Screen texts arrive masked from the caller.
     * Returns parsed steps (empty = cannot plan / no key).
     * Background thread only.
     */
    fun planSteps(
        apiKey: String, goal: String, screenTexts: List<String>
    ): List<Agent.Step> {
        if (apiKey.isBlank() || LearnedMemory.looksSecret(goal)) {
            return emptyList()
        }
        val prompt = """
            You plan phone actions for Isaac's Android assistant xs.
            Goal (his exact words): $goal
            Visible screen texts now: ${screenTexts.take(30).joinToString(" | ")}
            Reply with ONLY a JSON array, max ${Agent.MAX_STEPS} steps,
            each {"tool":"...","arg":"..."}.
            Tools: open_app (arg=app name), tap (arg=exact visible
            text), type (arg=text to type), scroll_down, scroll_up,
            back, home, recents, search (arg=web query), wait,
            read_screen, close_app (arg=app name), say (arg=short
            spoken line).
            Rules: fewest steps; open the app first when needed;
            tap only texts likely visible; never plan passwords,
            payments, sending messages, deleting, installing or
            uninstalling — if the goal needs those, end with a say
            step asking Isaac to confirm. If impossible, reply
            [{"tool":"say","arg":"honest short reason"}].
        """.trimIndent()
        val (text, _) = generate(
            apiKey, prompt, fast = true, maxTokens = 400)
        return if (text.isNullOrBlank()) emptyList()
        else Agent.parsePlan(text)
    }

    /** One generateContent call across the model chain.
     *  Returns (answer, null) or (null, spoken error). */
    private fun generate(
        apiKey: String, prompt: String, imageBase64: String? = null,
        fast: Boolean = false, maxTokens: Int = 600
    ): Pair<String?, String?> {
        val parts = JSONArray().put(JSONObject().put("text", prompt))
        if (!imageBase64.isNullOrBlank()) {
            parts.put(JSONObject().put(
                "inline_data", JSONObject()
                    .put("mime_type", "image/jpeg")
                    .put("data", imageBase64)
            ))
        }
        var lastError = "Gemini error. Try again in a bit."
        for (model in if (fast) MODELS_FAST else MODELS_SMART) {
            val genConfig = JSONObject()
                .put("maxOutputTokens", maxTokens)
            if (model == "gemini-4-hydrogen") {
                // Gemini 4 ignores/rejects sampling controls;
                // thinking level is the latency knob.
                genConfig.put("thinkingConfig", JSONObject()
                    .put("thinkingLevel", if (fast) "LOW" else "MEDIUM"))
            } else {
                genConfig.put("temperature", 0.7)
            }
            val body = JSONObject().apply {
                put("contents", JSONArray().put(JSONObject().apply {
                    put("parts", parts)
                }))
                put("generationConfig", genConfig)
            }.toString()
            val url = URL(
                "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey"
            )
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = if (fast) 10000 else 20000
                readTimeout = if (fast) 30000 else 60000
                doOutput = true; setRequestProperty("Content-Type", "application/json")
            }
            try {
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body) }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val text = stream?.let {
                    BufferedReader(InputStreamReader(it, Charsets.UTF_8)).use { r -> r.readText() }
                }.orEmpty()
                if (code in 200..299) {
                    val candidates = JSONObject(text).optJSONArray("candidates")
                    val parts = candidates?.optJSONObject(0)
                        ?.optJSONObject("content")?.optJSONArray("parts")
                    val answer = buildString {
                        if (parts != null) for (i in 0 until parts.length()) {
                            val part = parts.optJSONObject(i) ?: continue
                            if (part.optBoolean("thought")) continue
                            append(part.optString("text"))
                        }
                    }.trim()
                    if (answer.isNotEmpty()) return answer to null
                    lastError = "Empty answer from $model. Ask me again."
                    continue
                }
                // Surface Google's exact message once (caption), not just code.
                val msg = try {
                    JSONObject(text).optJSONObject("error")?.optString("message")
                } catch (_: Exception) { null }
                lastError = "Gemini $code ($model): " +
                    (msg?.takeIf { it.isNotBlank() } ?: "no detail from Google")
                if (code !in intArrayOf(400, 403, 404, 410, 429, 500, 502, 503, 504)) {
                    return null to when (code) {
                        429 -> "Gemini free limit hit for now. Wait a minute and ask again."
                        else -> lastError
                    }
                } // else fall through to next model
            } catch (e: Exception) {
                lastError = "Gemini connection failed ($model): " +
                    (e.message ?: e.javaClass.simpleName) +
                    ". Check internet, then ask again."
                continue
            } finally { conn.disconnect() }
        }
        return null to lastError
    }
}
