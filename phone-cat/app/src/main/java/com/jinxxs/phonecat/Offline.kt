package com.jinxxs.phonecat

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import org.json.JSONArray
import org.json.JSONObject
import kotlin.random.Random

/**
 * Offline-first layer (Isaac 2026-12-19: "gave as much offline
 * commands it needs so he use online on research and learning").
 *
 * Everything that can be answered on the phone IS answered on
 * the phone: time/date/battery/flashlight/volume/brightness/
 * open-close apps/timers/reminders/notes/shopping/money diary/
 * calc/convert/spell/define (small dictionary)/jokes/facts/
 * German phrases/cached prayer/cached weather/music/phone
 * control/sentry/multi-task/usage patterns/memory recall.
 *
 * Online is only for research + learning: hard questions,
 * fresh news/prices/scores, unknown translations, eyes.
 * Offline (forced toggle OR no network detected), those are
 * queued and answered automatically when internet returns.
 * Recent brain answers are cached on-phone and reused offline
 * for exact/similar questions. Secrets never enter the cache
 * or the queue.
 */
object Offline {

    // ---------- connectivity ----------
    fun isOnline(ctx: Context): Boolean = try {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE)
            as ConnectivityManager
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    } catch (_: Exception) { false }

    /** Why online work is blocked right now, or null if fine. */
    fun offlineReason(ctx: Context): String? = when {
        Prefs.offlineMode(ctx) -> "offline mode is on"
        !isOnline(ctx) -> "no internet"
        else -> null
    }

    fun statusLine(ctx: Context): String {
        val reason = offlineReason(ctx)
        val queued = queue(ctx).size
        val cached = cacheEntries(ctx).size
        return if (reason != null) {
            "Offline ($reason) — local commands work, " +
                "$queued research question(s) queued, " +
                "$cached cached answer(s)."
        } else {
            "Online — local commands stay local, internet " +
                "only for research/learning. " +
                "$queued queued, $cached cached answer(s)."
        }
    }

    val OFFLINE_COMMANDS = listOf(
        "time / date / battery", "flashlight on/off",
        "volume + brightness", "open / close apps",
        "timers + reminders", "notes + shopping list",
        "money diary", "calculator + convert units",
        "spell any word", "define (built-in dictionary)",
        "joke / fact / coin / dice / random number",
        "German phrase + drill", "prayer times (cached)",
        "weather (last cached)", "music play/pause/next",
        "tap / type / scroll / read screen",
        "sentry mode", "multi-task commands",
        "usual apps + habits", "what do you remember",
        "accent training", "find my phone / SOS dialer"
    )

    // ---------- commands ----------
    sealed class Command {
        object Joke : Command()
        object Fact : Command()
        data class Define(val word: String) : Command()
        data class Spell(val word: String) : Command()
        object Coin : Command()
        object Dice : Command()
        data class RandomNumber(val max: Int) : Command()
        object Status : Command()
        object QueueList : Command()
        object QueueClear : Command()
        data class SetOffline(val on: Boolean) : Command()
        object CommandsList : Command()
    }

    fun parse(t: String): Command? {
        when (t) {
            "tell me a joke", "joke", "make me laugh",
            "another joke", "say a joke" -> return Command.Joke
            "tell me a fact", "fact", "random fact",
            "interesting fact", "another fact" ->
                return Command.Fact
            "flip a coin", "coin flip", "heads or tails" ->
                return Command.Coin
            "roll a dice", "roll dice", "throw dice" ->
                return Command.Dice
            "offline status", "are you offline",
            "are we online", "internet status",
            "connection status" -> return Command.Status
            "research queue", "queued questions",
            "what is queued", "my queue" ->
                return Command.QueueList
            "clear research queue", "clear queue",
            "forget queued questions" ->
                return Command.QueueClear
            "offline mode on", "go offline",
            "offline mode", "stay offline" ->
                return Command.SetOffline(true)
            "offline mode off", "go online",
            "online mode", "use internet" ->
                return Command.SetOffline(false)
            "offline commands", "what works offline",
            "what can you do offline" ->
                return Command.CommandsList
        }
        Regex("""^(?:define|what does) ([a-z][a-z\- ]*?)(?: mean)?$""")
            .find(t)?.let {
                val w = it.groupValues[1].trim()
                if (w in DICTIONARY) return Command.Define(w)
                // Unknown word: NOT claimed here — online
                // research (or queue) handles it.
                return null
            }
        Regex("""^(?:spell|how do you spell) ([a-z]+)$""")
            .find(t)?.let { return Command.Spell(it.groupValues[1]) }
        Regex("""^random number(?: (?:to|up to|max) (\d+))?$""")
            .find(t)?.let {
                val max = it.groupValues[1].toIntOrNull()
                    ?.coerceIn(2, 100000) ?: 100
                return Command.RandomNumber(max)
            }
        return null
    }

    // ---------- local pack ----------
    private var jokeIndex = Random.nextInt(JOKES.size)
    private var factIndex = Random.nextInt(FACTS.size)
    fun joke(): String = JOKES[jokeIndex++ % JOKES.size]
    fun fact(): String = FACTS[factIndex++ % FACTS.size]
    fun define(word: String): String =
        "$word: ${DICTIONARY[word] ?: "not in my offline dictionary."}"
    fun spell(word: String): String =
        "$word is spelled: " +
            word.uppercase().toCharArray().joinToString("-") + "."
    fun coin(): String =
        if (Random.nextBoolean()) "Heads, Isaac." else "Tails, Isaac."
    fun dice(): String = "You rolled a ${Random.nextInt(1, 7)}, Isaac."
    fun randomNumber(max: Int): String =
        "Random number up to $max: ${Random.nextInt(1, max + 1)}."

    // ---------- answer cache ----------
    private fun prefs(ctx: Context) =
        ctx.getSharedPreferences("xs_offline", Context.MODE_PRIVATE)

    data class Cached(val q: String, val a: String, val at: Long)

    fun cacheEntries(ctx: Context): List<Cached> = try {
        val arr = JSONArray(prefs(ctx).getString("cache", "[]"))
        (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            Cached(o.optString("q"), o.optString("a"),
                o.optLong("at"))
        }.filter { it.q.isNotBlank() && it.a.isNotBlank() }
    } catch (_: Exception) { emptyList() }

    /** Save a brain answer for offline reuse. Secrets refused,
     *  error answers refused, cap 100, newest first. */
    fun cacheAnswer(ctx: Context, question: String, answer: String) {
        if (question.length < 4 || answer.length < 4) return
        if (LearnedMemory.looksSecret(question) ||
            LearnedMemory.looksSecret(answer)) return
        val low = answer.lowercase()
        if ("gemini" in low && ("error" in low ||
                "failed" in low || "quota" in low)) return
        if (low.startsWith("no internet") ||
            low.startsWith("i need your")) return
        val entries = cacheEntries(ctx)
            .filter { normalizeQ(it.q) != normalizeQ(question) }
            .toMutableList()
        entries.add(0, Cached(question.trim(),
            answer.trim().take(900), System.currentTimeMillis()))
        val arr = JSONArray()
        entries.take(100).forEach {
            arr.put(JSONObject().put("q", it.q)
                .put("a", it.a).put("at", it.at))
        }
        prefs(ctx).edit().putString("cache", arr.toString()).apply()
    }

    /** Exact or similar (token overlap >= 0.8) cached answer. */
    fun cachedAnswer(ctx: Context, question: String): Cached? {
        val nq = normalizeQ(question)
        val tokens = nq.split(" ").filter { it.length > 2 }.toSet()
        var best: Cached? = null
        var bestScore = 0.0
        for (e in cacheEntries(ctx)) {
            if (normalizeQ(e.q) == nq) return e
            val et = normalizeQ(e.q).split(" ")
                .filter { it.length > 2 }.toSet()
            if (tokens.isEmpty() || et.isEmpty()) continue
            val score = tokens.intersect(et).size.toDouble() /
                maxOf(tokens.size, et.size)
            if (score > bestScore) { bestScore = score; best = e }
        }
        return if (bestScore >= 0.8) best else null
    }

    fun clearCache(ctx: Context) =
        prefs(ctx).edit().remove("cache").apply()

    private fun normalizeQ(s: String): String = s.lowercase()
        .replace(Regex("[^a-z0-9 ]"), " ")
        .replace(Regex("\\s+"), " ").trim()

    // ---------- research queue ----------
    data class Queued(val q: String, val at: Long)

    fun queue(ctx: Context): List<Queued> = try {
        val arr = JSONArray(prefs(ctx).getString("queue", "[]"))
        (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            Queued(o.optString("q"), o.optLong("at"))
        }.filter { it.q.isNotBlank() }
    } catch (_: Exception) { emptyList() }

    /** Queue a research question. Returns queue size, or -1
     *  when refused (secret / duplicate / full). */
    fun enqueue(ctx: Context, question: String): Int {
        val q = question.trim()
        if (q.length < 3 || LearnedMemory.looksSecret(q)) return -1
        val items = queue(ctx).toMutableList()
        if (items.any { normalizeQ(it.q) == normalizeQ(q) }) {
            return items.size
        }
        if (items.size >= 20) return -1
        items.add(Queued(q, System.currentTimeMillis()))
        saveQueue(ctx, items)
        return items.size
    }

    fun dequeue(ctx: Context): Queued? {
        val items = queue(ctx).toMutableList()
        if (items.isEmpty()) return null
        val first = items.removeAt(0)
        saveQueue(ctx, items)
        return first
    }

    fun clearQueue(ctx: Context): Int {
        val n = queue(ctx).size
        prefs(ctx).edit().remove("queue").apply()
        return n
    }

    private fun saveQueue(ctx: Context, items: List<Queued>) {
        val arr = JSONArray()
        items.forEach {
            arr.put(JSONObject().put("q", it.q).put("at", it.at))
        }
        prefs(ctx).edit().putString("queue", arr.toString()).apply()
    }

    // ---------- packs ----------
    private val JOKES = listOf(
        "Why do programmers prefer dark mode? Because light attracts bugs.",
        "I told my computer I needed a break. Now it will not stop sending me KitKat ads.",
        "Why did the developer go broke? He used up all his cache.",
        "There are only 10 types of people: those who understand binary and those who do not.",
        "Why do cats make great programmers? They are purr-fect at catching mice.",
        "What do you call a fish without eyes? A fsh.",
        "Why did the scarecrow win an award? He was outstanding in his field.",
        "How does a penguin build its house? Igloos it together.",
        "Why did the math book look sad? It had too many problems.",
        "What did one wall say to the other? I will meet you at the corner.",
        "Why do cows have hooves instead of feet? Because they lactose.",
        "What do you call cheese that is not yours? Nacho cheese.",
        "Why did the bicycle fall over? It was two tired.",
        "How do you make a tissue dance? Put a little boogie in it.",
        "Why did the coffee file a police report? It got mugged.",
        "What did the ocean say to the beach? Nothing, it just waved.",
        "Why do bees have sticky hair? Because they use honeycombs.",
        "What do you call a can opener that does not work? A cannot opener.",
        "Why did the student eat his homework? The teacher said it was a piece of cake.",
        "How does the moon cut his hair? Eclipse it.",
        "Why did the tomato blush? It saw the salad dressing.",
        "What do you call a sleeping bull? A bulldozer.",
        "Why did the golfer bring two pairs of pants? In case he got a hole in one.",
        "I am reading a book about anti-gravity. It is impossible to put down."
    )

    private val FACTS = listOf(
        "Honey never spoils. Pots found in ancient Egyptian tombs are still edible.",
        "Octopuses have three hearts and blue blood.",
        "Bananas are berries, but strawberries are not, botanically.",
        "The Sahara was green with lakes about 6,000 years ago.",
        "Morocco's University of al-Qarawiyyin in Fes, founded in 859, is the oldest existing university.",
        "A day on Venus is longer than a year on Venus.",
        "Sea otters hold hands while sleeping so they do not drift apart.",
        "The first computer programmer was Ada Lovelace, in the 1840s.",
        "Hot water can freeze faster than cold water. It is called the Mpemba effect.",
        "Your nose can remember about 50,000 different scents.",
        "Wombat poop is cube-shaped.",
        "The Great Wall of China is held together in places by sticky rice mortar.",
        "Sharks existed before trees.",
        "A single strand of spaghetti is called a spaghetto.",
        "The unicorn is the national animal of Scotland.",
        "Mantis shrimp can punch with the force of a bullet.",
        "There are more possible chess games than atoms in the observable universe.",
        "The heart of a blue whale is the size of a small car.",
        "Tangier is where the Atlantic Ocean meets the Mediterranean Sea.",
        "Cows have best friends and get stressed when separated.",
        "The Eiffel Tower grows about 15 centimetres taller in summer heat.",
        "A bolt of lightning is five times hotter than the surface of the sun.",
        "Sloths can hold their breath longer than dolphins can.",
        "The first oranges were green, from Southeast Asia."
    )

    /** Small built-in dictionary — common + tech words Isaac
     *  meets. Unknown words go to online research / queue. */
    private val DICTIONARY = mapOf(
        "algorithm" to "a step-by-step recipe a computer follows to solve a problem.",
        "api" to "a doorway that lets one program talk to another program.",
        "backend" to "the server side of an app: database, logic, security. Your Django side.",
        "frontend" to "the part of an app the user sees and touches.",
        "database" to "an organized store of data an app can search and update.",
        "server" to "a computer that provides services or data to other computers.",
        "client" to "the app or device asking a server for something.",
        "framework" to "a ready-made structure you build your app inside, like Django.",
        "library" to "reusable code someone else wrote that your program can use.",
        "variable" to "a named box that holds a value in code.",
        "function" to "a named block of code that does one job and can be reused.",
        "loop" to "code that repeats until a condition is met.",
        "bug" to "a mistake in code that makes it behave wrong.",
        "debug" to "finding and fixing bugs in code.",
        "deploy" to "putting your app live so real users can use it.",
        "repository" to "a project folder tracked by Git, often on GitHub.",
        "commit" to "a saved snapshot of your code changes in Git.",
        "branch" to "a separate line of work in Git that does not touch the main code.",
        "merge" to "combining two branches of code into one.",
        "cache" to "a fast temporary store so repeated work is instant.",
        "token" to "a secret key string that proves who you are to a service. Never share it.",
        "encryption" to "scrambling data so only the right key can read it.",
        "password" to "a secret only you know, used to prove it is you. Never share it.",
        "quota" to "a limit on how much of a service you may use, like free Gemini calls per day.",
        "latency" to "the delay before something responds.",
        "bandwidth" to "how much data can move per second.",
        "pixel" to "one tiny dot of light on a screen.",
        "resolution" to "how many pixels a screen or video has; more means sharper.",
        "thumbnail" to "the small preview image of a video.",
        "algorithmic" to "decided by an algorithm, like a feed ranking videos.",
        "monetization" to "earning money from content, like YouTube ads.",
        "audience" to "the people who watch or follow your content.",
        "engagement" to "likes, comments, shares and watch time from viewers.",
        "viral" to "spreading very fast because many people share it.",
        "freelance" to "working for different clients instead of one employer.",
        "invoice" to "a bill you send a client asking for payment.",
        "deposit" to "part of the price paid first, before work starts.",
        "contract" to "a written agreement both sides must follow.",
        "salary" to "fixed money paid every month for a job.",
        "budget" to "a plan for how much money you can spend.",
        "savings" to "money kept aside instead of spent.",
        "interest" to "extra money paid for borrowing, or earned for saving.",
        "inflation" to "prices rising over time, so money buys less.",
        "currency" to "the money system of a country, like dirham or euro.",
        "visa" to "official permission to enter or live in a country.",
        "passport" to "the official book that proves your identity and nationality abroad.",
        "residence" to "legal permission to live in a country.",
        "ausbildung" to "German dual training: work in a company plus school, paid monthly.",
        "apprenticeship" to "learning a job by working under experts, like Ausbildung.",
        "certificate" to "an official paper proving you passed or completed something.",
        "interview" to "a meeting where an employer checks if you fit the job.",
        "resume" to "a short document listing your skills and work history. Also called CV.",
        "portfolio" to "a collection showing your best work to employers or clients.",
        "deadline" to "the last time something must be finished.",
        "schedule" to "a plan of times for things to happen.",
        "routine" to "the regular things you do every day.",
        "habit" to "something you do often, almost without thinking.",
        "focus" to "giving full attention to one thing.",
        "discipline" to "doing what needs doing even when you do not feel like it.",
        "patience" to "waiting calmly without getting angry.",
        "courage" to "doing something even though it scares you.",
        "honest" to "telling the truth and not cheating.",
        "generous" to "happy to give time or money to others.",
        "curious" to "wanting to know and learn new things.",
        "ancient" to "very, very old, from thousands of years ago.",
        "empire" to "a large group of lands ruled by one emperor.",
        "kingdom" to "a country ruled by a king or queen.",
        "revolution" to "a big sudden change, often people replacing a government.",
        "invention" to "a new thing someone created that did not exist before.",
        "discovery" to "finding something that existed but nobody knew.",
        "planet" to "a large round world orbiting a star, like Earth.",
        "gravity" to "the force pulling things toward the ground.",
        "eclipse" to "when the moon blocks the sun, or Earth blocks the moon.",
        "volcano" to "a mountain that can erupt with lava.",
        "desert" to "dry land with very little rain, like the Sahara.",
        "ocean" to "a huge body of salt water, like the Atlantic.",
        "climate" to "the usual weather of a place over many years.",
        "energy" to "the power to do work, move, heat or light.",
        "battery" to "a store of electrical energy for a device.",
        "solar" to "related to the sun, like solar panels making electricity.",
        "protein" to "the nutrient in meat, eggs and beans that builds muscle.",
        "vitamin" to "a substance your body needs in small amounts to stay healthy.",
        "exercise" to "moving your body to stay strong and healthy.",
        "muscle" to "body tissue that contracts to move you.",
        "brain" to "the organ in your head that thinks and remembers.",
        "memory" to "your ability to store and recall information.",
        "dream" to "images and stories your mind makes while sleeping; also a big goal.",
        "language" to "a system of words people use to communicate.",
        "grammar" to "the rules for building correct sentences.",
        "vocabulary" to "all the words you know in a language.",
        "accent" to "the way your pronunciation sounds, shaped by your first language.",
        "fluent" to "speaking a language smoothly and easily.",
        "translate" to "changing words from one language to another.",
        "dictionary" to "a book or app explaining what words mean.",
        "chapter" to "one main part of a book.",
        "author" to "the person who wrote a book or text.",
        "audience retention" to "how long viewers keep watching before leaving."
    )
}
