package com.jinxxs.phonecat

import java.util.Locale

/**
 * Claude CommandParser (2026-12-25), adapted to Bro:
 * package/API renamed (Heard -> BroHeard, Run carries the
 * display label), mishearing fixes kept from .13, special
 * system apps (camera/settings/browser/messages) left to
 * the existing AppCommands intent path.
 *
 * Only the narrow open/scroll grammar is claimed here.
 * Everything else is Other -> existing Comprehension.judge
 * -> handleUserText / Gemini, unchanged.
 */
sealed class BroHeard {
    /** app = package (null = current app), label = display. */
    data class Run(
        val app: String?,
        val label: String,
        val scrollUp: Boolean?
    ) : BroHeard()

    data class Ask(val label: String, val cmd: Run) : BroHeard()

    /** Hand to the existing judge/brain path. */
    object Other : BroHeard()
}

object CommandParser {
    private val re = Regex(
        "^(?:(?:open|launch) (.+?))?" +
            "(?: ?(?:and |then )*scroll (down|up))?$")

    // Special intents in AppCommands.openApp are more
    // reliable than a package launch; do not claim them.
    private val special = setOf(
        "camera", "settings", "browser", "internet",
        "messages", "message", "calculator")

    /** apps: lowercase label -> package (cached launcher). */
    fun parse(
        alts: List<String>,
        conf: FloatArray?,
        apps: Map<String, String>
    ): BroHeard {
        val found = alts.mapNotNull { match(it, apps) }
        val best = found.firstOrNull() ?: return BroHeard.Other
        val (cmd, label, score) = best
        // Alternatives naming a different app = real doubt
        // (Instagram vs Signal). Wording variants of the
        // same app never block a clear command (.13 fix:
        // no-score disagreement felt like deafness).
        val rival = found.any { it.first.app != cmd.app }
        val c = conf?.firstOrNull() ?: -1f // -1/0 = not reported
        return when {
            cmd.app == null -> cmd
            score < 0.85f || (rival && c < 0.8f) ->
                BroHeard.Ask(label, cmd)
            else -> cmd
        }
    }

    private fun match(
        text: String,
        apps: Map<String, String>
    ): Triple<BroHeard.Run, String, Float>? {
        var t = text.lowercase(Locale.US)
            .replace(Regex("[^\\p{L}\\p{N} ]"), "").trim()
        // .13 mishearings, kept.
        t = t.replace("school dawn", "scroll down")
            .replace("swipe dawn", "scroll down")
            .replace("scroll app", "scroll up")
        val m = re.find(t) ?: return null
        val name = m.groupValues[1].trim()
            .removePrefix("the ").removeSuffix(" app").trim()
        val up = m.groupValues[2].takeIf { it.isNotEmpty() }
            ?.let { it == "up" }
        if (name.isEmpty()) {
            return up?.let {
                Triple(BroHeard.Run(null, "", it), "", 1f)
            }
        }
        if (name in special) return null
        // Exact label first (score 1), else best similarity.
        apps[name]?.let { pkg ->
            return Triple(
                BroHeard.Run(pkg, titleCase(name), up), name, 1f)
        }
        val (label, score) = apps.keys
            .map { it to similarity(name, it) }
            .maxByOrNull { it.second } ?: return null
        if (score < 0.6f) return null
        return Triple(
            BroHeard.Run(
                apps.getValue(label), titleCase(label), up),
            label, score)
    }

    private fun titleCase(s: String): String =
        s.split(" ").joinToString(" ") {
            it.replaceFirstChar { ch -> ch.uppercase() }
        }

    private fun similarity(a: String, b: String): Float {
        val x = a.replace(" ", "")
        val y = b.replace(" ", "")
        var prev = IntArray(y.length + 1) { it }
        for (i in 1..x.length) {
            val cur = IntArray(y.length + 1); cur[0] = i
            for (j in 1..y.length) {
                cur[j] = minOf(
                    cur[j - 1] + 1, prev[j] + 1,
                    prev[j - 1] +
                        if (x[i - 1] == y[j - 1]) 0 else 1)
            }
            prev = cur
        }
        return 1f - prev[y.length].toFloat() /
            maxOf(x.length, y.length, 1)
    }
}
