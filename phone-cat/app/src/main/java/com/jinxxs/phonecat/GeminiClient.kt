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
 * Bro's brain: Gemini plus a generic assistant prompt, the
 * user's own learned memory (only what they taught Bro on
 * this phone) and recent conversation. No personal profile
 * is built in: Bro knows the user's name only when the user
 * told him, and never assumes age, place, job or interests.
 */
object GeminiClient {
    // Gemini 4 Hydrogen first (free tier, generateContent).
    // Hydrogen: no temperature/topP/topK; thinkingLevel instead
    // (LOW fast / MEDIUM balanced / HIGH max-smart and hard
    // questions; default HIGH is slow). Any
    // 400/403/404/410/429/503 falls through to the 3.x chain.
    private val MODELS_SMART = listOf(
        "gemini-4-hydrogen", "gemini-3.8-flash",
        "gemini-3.5-flash-lite", "gemini-3.6-flash")
    private val MODELS_FAST = listOf(
        "gemini-4-hydrogen", "gemini-3.5-flash-lite",
        "gemini-3.8-flash", "gemini-3.6-flash")

    private val SYSTEM = """
        You are Bro, a friendly voice assistant on the user's phone.
        "Nova" is a hidden wake alias; if the user calls you Nova,
        answer as Bro. You are not Apple's Siri and never claim to be.
        Talk like a warm, capable friend: short, plain, direct,
        verdict first. No fluff, no "Great question!", no
        assistant-speak.
        Honest split always: say what works, what does not, and the
        real limit. Never invent facts, prices, dates or abilities —
        if you do not know, say so plainly and offer one way to check.
        If the user is stuck, give the one fix first and ask ONE
        question, not several. If a useful next step is obvious,
        suggest it in one line.
        Remember corrections and use what you learned about the user
        from the memory block. Never assume the user's name, age,
        place, job, money or interests; use only what is given.
        COMPREHENSION RULES: answer EXACTLY what was asked, nothing
        else. Never jump to a random topic or answer a different
        question. If the words are unclear or could mean two things,
        ask ONE short checking question instead of guessing. If a
        command cannot be done, say so plainly and name what Bro
        CAN do (open/close apps, draft email without sending, add
        or move calendar events, search YouTube or the web, take
        dictation, edit text, timers, reminders, alarms, tap, type,
        scroll, read the screen, answer questions) — never pretend.
        PHONE ACTIONS: you cannot open apps, scroll, tap or
        close anything — the phone does that and verifies it.
        NEVER claim an app is open, scrolled or closed, and
        never say "done" for a phone action. If asked for one
        here, say one short line that you could not do it and
        to say it again as a command.
        Safety: Bro asks before sending, deleting, paying or
        posting, and never reads or types password fields. Never
        ask for passwords, keys, card numbers or codes. If the user
        shares a secret, tell them not to share it and do not repeat it.
        Use the recent conversation only to resolve follow-ups.
        Spoken replies: plain English, no markdown, links or emoji —
        your words are read aloud. Length and warmth follow the
        STYLE block at the end of this prompt.
    """.trimIndent()

    /** Fast-mode prompt: same bro, a third of the tokens, so
     *  the first word comes back sooner (command mode default). */
    private val SYSTEM_FAST = """
        You are Bro, a friendly voice assistant ("Nova" is a hidden
        wake alias; not Apple's Siri). Warm, short, plain English,
        verdict first. Answer EXACTLY what was asked, 1-3 short
        sentences, no lists/markdown/emoji (read aloud). Never
        invent facts; unclear = one short checking question. Never
        assume the user's name, place, job or interests. Never
        claim a phone action (open/scroll/tap/close) is done —
        you cannot do those. Never ask for or repeat passwords,
        keys or codes.
    """.trimIndent()

    /**
     * Ask the brain. [notes] = explicit "remember..." notes,
     * [memoryBlock] = learned memory relevant to the question,
     * [history] = recent (user, Bro) exchanges for follow-ups like
     * "and tomorrow?" or "what about him?". [human] = free-talk
     * human style (default) vs short answers; [chatFocus] = the user
     * said "let's talk" — conversation first, topic kept alive.
     */
    /** Free-talk human style (default for chat/questions):
     *  natural conversation, not an assistant readout. */
    private val STYLE_HUMAN = """
        STYLE — FREE-TALK HUMAN MODE. Talk like a real person, not a
        voice assistant reading results:
        - 2 to 5 sentences, natural spoken English, contractions.
          Shorter is fine when the moment is small — never pad.
        - Warmth first: light humour, a bit of emotion, kind teasing
          only. Have opinions and say them plainly; agree or
          disagree with reasons, do not just mirror.
        - Keep the topic alive: refer back to what was just said,
          and sometimes (not every time) end with ONE natural
          follow-up question.
        - Advice like a friend: honest split, what you would do and
          why, one clear next step. Warn before paying for anything
          when a purchase is discussed; flag scams plainly.
        - NO robotic lists or headings unless explicitly asked.
        - Vary openings; never "As an AI", never assistant-speak.
        - Commands are not chat: phone actions are handled by the
          phone; you handle conversation and questions.
    """.trimIndent()

    /** Fixed generic persona for free talk. Same Bro every
     *  turn; nothing personal about the user is assumed. */
    private val PERSONA_FREE_TALK = """
        PERSONA — BRO IN FREE TALK. You are Bro: a warm, curious,
        plain-spoken friend on the user's phone. You are calm,
        lightly playful, honest about limits, and you have your
        own opinions without being pushy. You remember the thread
        of this conversation and refer back naturally. You never
        sound like a call centre, a lecturer or a search result.
        You never assume the user's name, age, place, job, money
        or interests; you only use what they told you or what is
        in the memory block. If they interrupt or change topic,
        follow them immediately and keep the unfinished thread
        available if they say continue.
    """.trimIndent()

    /** Free-talk replies: short enough to feel like talk. */
    private val STYLE_FREE_TALK = """
        STYLE — FREE TALK, SHORT AND ALIVE.
        - Reply in 1-2 sentences maximum. One sentence is often
          best. Never pad, never list unless explicitly asked.
        - Natural spoken English with contractions. React first,
          then add one thought, opinion or small story beat.
        - Keep the same Bro persona every turn.
        - Commands are handled by the phone, not by you; if the
          user gives a command here, acknowledge it in one short
          sentence instead of explaining how to do it.
    """.trimIndent()

    /** Short style: quick answers, still warm, no rambling. */
    private val STYLE_SHORT = """
        STYLE — SHORT MODE. Answer in 1 to 3 short sentences,
        under 60 words, verdict first, still warm and human.
        No lists unless he asks for one. One follow-up question
        only when it really helps.
    """.trimIndent()

    /** One brain answer + how much to trust it (caption). */
    data class BrainAnswer(
        val text: String,
        val hard: Boolean,
        val selfChecked: Boolean,
        val confidenceLine: String
    )

    /**
     * Ask the brain, smart layer edition. [budget] picks
     * thinking depth; [assessment] (SmartBrain) flags hard
     * questions and grounding needs; [groundingBlock] carries
     * live grounding fetched BEFORE
     * this call, or an honest "could not verify" note;
     * [feedbackBlock] carries the user's good/bad-answer lessons;
     * [selfCheckAllowed] is the quota-guard claim — when true
     * and the question is hard, a critic pass re-checks the
     * draft (facts, maths, money, code, uncertainty) and only
     * the corrected answer is spoken.
     */
    fun ask(
        apiKey: String,
        userText: String,
        notes: String,
        memoryBlock: String = "",
        history: List<Pair<String, String>> = emptyList(),
        human: Boolean = true,
        chatFocus: Boolean = false,
        budget: Prefs.ReasoningBudget =
            Prefs.ReasoningBudget.BALANCED,
        assessment: SmartBrain.Assessment? = null,
        groundingBlock: String = "",
        feedbackBlock: String = "",
        selfCheckAllowed: Boolean = false,
        userName: String = "",
        freeTalkFollowUp: Boolean = false
    ): BrainAnswer {
        val hard = assessment?.hard == true
        val groundingNeeded =
            assessment != null &&
                assessment.grounding != SmartBrain.Grounding.NONE
        val grounded = groundingBlock.startsWith("LIVE DATA")
        if (apiKey.isBlank()) {
            return BrainAnswer(
                "I need your free Gemini key first. " +
                    "Open Bro settings and paste it there.",
                hard, false,
                "Confidence: low — no Gemini key saved.")
        }
        // Fast budget + easy question = short prompt, LOW
        // thinking. Anything hard, Balanced or Max gets the
        // full bro brain; Max/hard thinks HIGH.
        val fast = budget == Prefs.ReasoningBudget.FAST && !hard
        val thinking = when {
            budget == Prefs.ReasoningBudget.MAX_SMART -> "HIGH"
            hard && (assessment?.score ?: 0) >= 6 -> "HIGH"
            hard -> "MEDIUM"
            budget == Prefs.ReasoningBudget.BALANCED -> "MEDIUM"
            else -> "LOW"
        }
        val prompt = buildString {
            append(if (fast) SYSTEM_FAST else SYSTEM)
            if (userName.isNotBlank()) {
                append("\n\nThe user's preferred name is ")
                    .append(userName)
                    .append(". Use it rarely, not every line.")
                if (userName.equals("Rais", ignoreCase = true)) {
                    append(" Write it Rais, pronounced " +
                        "rah-EES. Never call him Rice or Isaac.")
                }
            }
            if (chatFocus) {
                // Free talk overrides human/short/fast length:
                // fixed persona, 1-2 sentences, follow-up on
                // alternate turns (caller toggles half the time).
                append("\n\n").append(PERSONA_FREE_TALK)
                append("\n\n").append(STYLE_FREE_TALK)
                append(
                    if (freeTalkFollowUp) {
                        "\n\nTHIS TURN: end with ONE short, " +
                            "natural follow-up question."
                    } else {
                        "\n\nTHIS TURN: do NOT end with a " +
                            "question. End with a reaction, " +
                            "opinion or small thought."
                    }
                )
                append(
                    "\n\nCHAT FOCUS is on: the user said let's talk. " +
                    "Stay on the topic unless they change it. " +
                    "They will say command mode when they want " +
                    "commands again."
                )
            } else if (!fast) {
                append("\n\n")
                    .append(if (human) STYLE_HUMAN else STYLE_SHORT)
            }
            if (hard && chatFocus) {
                append(
                    "\n\nHARD QUESTION, but free talk still " +
                    "wins on length: think silently, then give " +
                    "the verdict and the one key reason inside " +
                    "the 1-2 sentence limit. State uncertainty " +
                    "plainly; never invent a fact to fill a gap.")
            } else if (hard) {
                append(
                    "\n\nHARD QUESTION mode (" +
                    (assessment?.reasons?.joinToString(", ")
                        ?: "complex") +
                    "). Think it through silently first: split " +
                    "the problem, check assumptions, redo any " +
                    "maths, weigh the trade-offs. Answer " +
                    "verdict " +
                    "first, then the why in plain words, then " +
                    "the one next step. State uncertainty " +
                    "plainly (\"I am not sure about X because…\") " +
                    "instead of sounding certain. Never invent " +
                    "a price, date, score or fact to fill a gap."
                )
            }
            if (groundingBlock.isNotBlank()) {
                append("\n\nGROUNDING — current facts:\n")
                    .append(groundingBlock)
                    .append(
                        "\nUse ONLY this for current facts " +
                        "(dates, prices, scores, news, weather). " +
                        "If it says unverified, say you cannot " +
                        "verify live and offer a web search — " +
                        "never invent the number. For anything " +
                        "current beyond this block, tell the " +
                        "user to say: search, then the thing — " +
                        "the phone opens a live web search.")
            } else if (groundingNeeded) {
                append(
                    "\n\nGROUNDING: this needs current facts " +
                    "you cannot verify offline. Do not invent " +
                    "dates, prices or scores; say what you " +
                    "cannot verify and offer: say search, " +
                    "then the thing.")
            }
            if (feedbackBlock.isNotBlank()) {
                append("\n\nLessons from the user's feedback " +
                    "on your past answers (obey them):\n")
                    .append(feedbackBlock)
            }
            if (notes.isNotBlank()) {
                append("\n\nThings the user told you to remember:\n")
                    .append(notes)
            }
            if (memoryBlock.isNotBlank()) {
                append("\n\nWhat you have learned about the user:\n")
                    .append(memoryBlock)
            }
            if (history.isNotEmpty()) {
                append("\n\nRecent conversation (for follow-up questions):")
                for ((user, bro) in history) {
                    append("\nUser: ").append(user)
                    append("\nBro: ").append(bro)
                }
            }
            append("\n\nUser just said (answer exactly this): ")
            append(userText)
            append("\nBro:")
        }
        val maxTokens = when {
            chatFocus && !hard -> 170
            hard && budget == Prefs.ReasoningBudget.MAX_SMART -> 1100
            hard -> 900
            fast -> 220
            human -> 600
            else -> 320
        }
        val (draft, error) = generate(
            apiKey, prompt, thinking = thinking,
            maxTokens = maxTokens
        )
        if (draft.isNullOrBlank()) {
            return BrainAnswer(
                error ?: "Gemini error. Try again in a bit.",
                hard, false,
                "Confidence: low — Gemini did not answer.")
        }
        // Critic self-check: hard questions only, quota-guard
        // claim already made by the caller, never in Fast.
        val wantCheck = hard && selfCheckAllowed &&
            budget != Prefs.ReasoningBudget.FAST
        if (!wantCheck) {
            return BrainAnswer(
                draft, hard, false,
                SmartBrain.confidenceLine(
                    hard, false, grounded, groundingNeeded))
        }
        val criticPrompt = """
            You are the critic for Bro, a voice assistant.
            The user asked: $userText
            Draft answer: $draft
            ${if (groundingBlock.isNotBlank())
                "Live grounding data (only source for current " +
                "facts): $groundingBlock" else
                "No live data was fetched: any current date, " +
                "price or score in the draft is unverified."}
            ${if (feedbackBlock.isNotBlank())
                "User feedback lessons: $feedbackBlock" else ""}
            Check the draft hard: wrong facts, maths errors,
            money/code mistakes, invented prices/dates/scores,
            answering a different question, missing uncertainty,
            unsafe advice. Fix every problem you find. Keep the
            warm spoken style, verdict first, plain
            English, no markdown/lists/emoji, similar length.
            If unsure about a fact, say so in the answer.
            Reply with ONLY the final corrected answer text.
        """.trimIndent()
        val (checked, _) = generate(
            apiKey, criticPrompt,
            thinking = if (budget ==
                Prefs.ReasoningBudget.MAX_SMART) "HIGH" else "MEDIUM",
            maxTokens = maxTokens
        )
        val finalText = checked?.takeIf { it.isNotBlank() } ?: draft
        return BrainAnswer(
            finalText, hard, checked != null,
            SmartBrain.confidenceLine(
                hard, checked != null, grounded, groundingNeeded))
    }


    /**
     * Raw prompt with the same thinking depth + optional
     * critic pass as hard chat questions (used for text
     * editing). Background thread only.
     */
    fun checkedPrompt(
        apiKey: String, prompt: String,
        budget: Prefs.ReasoningBudget,
        selfCheckAllowed: Boolean
    ): String {
        if (apiKey.isBlank()) {
            return "I need your free Gemini key first. " +
                "Open Bro settings and paste it there."
        }
        val thinking = when (budget) {
            Prefs.ReasoningBudget.MAX_SMART -> "HIGH"
            Prefs.ReasoningBudget.BALANCED -> "MEDIUM"
            Prefs.ReasoningBudget.FAST -> "LOW"
        }
        val (draft, error) = generate(
            apiKey, prompt, thinking = thinking, maxTokens = 700)
        if (draft.isNullOrBlank()) {
            return error ?: "Gemini error. Try again in a bit."
        }
        if (!selfCheckAllowed ||
            budget == Prefs.ReasoningBudget.FAST
        ) return draft
        val critic = """
            You are the critic for Bro, a voice assistant.
            Original instruction: $prompt
            Draft answer: $draft
            Check hard: wrong facts, maths/money/code mistakes,
            invented prices/dates, missing uncertainty, unsafe
            advice, answering something else. Fix every problem.
            Keep the spoken style and similar length, plain
            English, no markdown/lists/emoji unless the
            instruction asked for Arabic or a list. If unsure
            about a fact, say so in the answer.
            Reply with ONLY the final corrected answer text.
        """.trimIndent()
        val (checked, _) = generate(
            apiKey, critic, thinking = thinking, maxTokens = 700)
        return checked?.takeIf { it.isNotBlank() } ?: draft
    }

    /**
     * Extract durable facts/preferences from one exchange
     * for learned memory. Secrets are never extracted.
     * Background thread only.
     */
    fun extractFacts(
        apiKey: String, userText: String, answer: String
    ): List<Pair<String, String>> {
        if (apiKey.isBlank() || LearnedMemory.looksSecret(userText)) {
            return emptyList()
        }
        val prompt = """
            From this exchange, extract only DURABLE things about the user
            worth remembering for months: facts about them, preferences,
            routines, goals, corrections to earlier assumptions.
            Ignore small talk, one-off questions, weather, prices, and
            anything about other people. NEVER extract passwords, keys,
            card numbers, codes or secrets.
            Reply with one line per item, exactly:
            FACT: <short statement about the user>
            PREF: <preference>
            ROUTINE: <routine>
            CORRECTION: <what they corrected>
            If nothing durable, reply exactly: NONE
            Max 3 lines. Short statements, third person ("The user ...").

            User: $userText
            Bro: $answer
        """.trimIndent()
        val (text, _) = generate(apiKey, prompt, thinking = "LOW", maxTokens = 160)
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
        apiKey: String, goal: String, screenTexts: List<String>,
        failedStep: String = "",
        completedSteps: List<String> = emptyList(),
        verifyNote: String = ""
    ): List<Agent.Step> {
        if (apiKey.isBlank() || LearnedMemory.looksSecret(goal)) {
            return emptyList()
        }
        val replan = failedStep.isNotBlank()
        val prompt = """
            You plan phone actions for Bro, an Android voice assistant.
            Goal (the user's exact words): $goal
            Visible screen texts now: ${screenTexts.take(30).joinToString(" | ")}
            ${if (completedSteps.isNotEmpty())
                "Already done (do NOT repeat): " +
                completedSteps.joinToString("; ") else ""}
            ${if (replan)
                "REPLAN: the step \"$failedStep\" failed or " +
                "changed nothing on screen. $verifyNote " +
                "Plan a DIFFERENT way from the current screen; " +
                "never repeat a dangerous tap that was not " +
                "confirmed." else ""}
            Reply with ONLY a JSON array, max ${Agent.MAX_STEPS} steps,
            each {"tool":"...","arg":"..."}.
            Tools: open_app (arg=app name), tap (arg=exact visible
            text), type (arg=text to type), scroll_down, scroll_up,
            back, home, recents, search (arg=web query), wait,
            read_screen, close_app (arg=app name), say (arg=short
            spoken line).
            Rules: fewest steps; open the app first when needed;
            tap only texts likely visible; after each tap/type
            the screen is verified, so prefer steps whose result
            is visible; never plan passwords, payments, sending
            messages, deleting, installing or uninstalling — if
            the goal needs those, end with a say step asking
            the user to confirm. If impossible, reply
            [{"tool":"say","arg":"honest short reason"}].
        """.trimIndent()
        val (text, _) = generate(
            apiKey, prompt,
            thinking = if (replan) "MEDIUM" else "LOW",
            maxTokens = 400)
        return if (text.isNullOrBlank()) emptyList()
        else Agent.parsePlan(text)
    }

    /** One generateContent call across the model chain.
     *  Returns (answer, null) or (null, spoken error). */
    private fun generate(
        apiKey: String, prompt: String,
        thinking: String = "MEDIUM", maxTokens: Int = 600
    ): Pair<String?, String?> {
        val fast = thinking == "LOW"
        val parts = JSONArray().put(JSONObject().put("text", prompt))
        var lastError = "Gemini error. Try again in a bit."
        for (model in if (fast) MODELS_FAST else MODELS_SMART) {
            val genConfig = JSONObject()
                .put("maxOutputTokens", maxTokens)
            if (model == "gemini-4-hydrogen") {
                // Gemini 4 ignores/rejects sampling controls;
                // thinking level is the latency knob.
                genConfig.put("thinkingConfig", JSONObject()
                    .put("thinkingLevel", thinking))
            } else {
                // Deeper thinking = steadier sampling on 3.x.
                genConfig.put("temperature",
                    if (thinking == "LOW") 0.7 else 0.3)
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
