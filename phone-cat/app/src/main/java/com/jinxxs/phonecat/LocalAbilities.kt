package com.jinxxs.phonecat

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Local abilities that need NO Gemini key and no quota:
 * time/date, battery, calculations, unit conversion and
 * durations for timers/reminders. Weather is a live web
 * search (no hardcoded place), handled by OverlayService.
 */
object LocalAbilities {

    // ---------- spoken numbers ----------
    private val NUMBER_WORDS = mapOf(
        "zero" to 0.0, "one" to 1.0, "two" to 2.0, "three" to 3.0,
        "four" to 4.0, "five" to 5.0, "six" to 6.0, "seven" to 7.0,
        "eight" to 8.0, "nine" to 9.0, "ten" to 10.0, "eleven" to 11.0,
        "twelve" to 12.0, "thirteen" to 13.0, "fourteen" to 14.0,
        "fifteen" to 15.0, "sixteen" to 16.0, "seventeen" to 17.0,
        "eighteen" to 18.0, "nineteen" to 19.0, "twenty" to 20.0,
        "thirty" to 30.0, "forty" to 40.0, "fifty" to 50.0,
        "sixty" to 60.0, "seventy" to 70.0, "eighty" to 80.0,
        "ninety" to 90.0, "hundred" to 100.0, "thousand" to 1000.0,
        "a" to 1.0, "an" to 1.0, "half" to 0.5
    )

    /** Replace number words with digits: "five minutes" -> "5 minutes",
     *  "twenty five" -> "25". Leaves other words untouched. */
    fun digitsFromWords(text: String): String {
        val words = text.lowercase(Locale.US).split(" ")
        val out = mutableListOf<String>()
        var i = 0
        while (i < words.size) {
            val w = words[i].trim('.', ',', '?', '!')
            // "a" is only a number before a unit ("a minute"),
            // never in "call a friend".
            val nextWord = words.getOrNull(i + 1)?.trim('.', ',', '?', '!')
            val value = if ((w == "a" || w == "an") &&
                nextWord !in setOf(
                    "second", "seconds", "minute", "minutes",
                    "hour", "hours", "hundred", "thousand"
                )
            ) null else NUMBER_WORDS[w]
            if (value == null) {
                out.add(words[i]); i++
            } else {
                // Combine tens + ones / hundred / thousand runs.
                var total = 0.0
                var current = 0.0
                var consumed = 0
                var j = i
                while (j < words.size) {
                    val part = NUMBER_WORDS[words[j].trim('.', ',', '?', '!')] ?: break
                    when {
                        part >= 1000 -> { current = (if (current == 0.0) 1.0 else current) * part; total += current; current = 0.0 }
                        part >= 100 -> current = (if (current == 0.0) 1.0 else current) * part
                        else -> current += part
                    }
                    consumed++; j++
                }
                total += current
                out.add(formatNumber(total))
                i += consumed
            }
        }
        return out.joinToString(" ")
    }

    fun formatNumber(value: Double): String {
        if (value.isNaN() || value.isInfinite()) return "not a number"
        val rounded = (value * 100).roundToInt() / 100.0
        return if (rounded == rounded.toLong().toDouble()) {
            rounded.toLong().toString()
        } else {
            rounded.toString().trimEnd('0').trimEnd('.')
        }
    }

    // ---------- durations: "5 minutes", "1 hour 30 minutes", "90 seconds" ----------
    /** Total seconds in a phrase, or null if no duration found. */
    fun parseDurationSeconds(raw: String): Long? {
        val text = digitsFromWords(raw)
        var total = 0.0
        var found = false
        val pattern = Regex("""(\d+(?:\.\d+)?)\s*(seconds?|secs?|minutes?|mins?|hours?|hrs?)\b""")
        for (m in pattern.findAll(text)) {
            val amount = m.groupValues[1].toDoubleOrNull() ?: continue
            val unit = m.groupValues[2]
            total += when {
                unit.startsWith("h") -> amount * 3600
                unit.startsWith("m") -> amount * 60
                else -> amount
            }
            found = true
        }
        if (!found || total <= 0) return null
        return total.roundToInt().toLong().coerceIn(1L, 7L * 24 * 3600)
    }

    fun describeDuration(seconds: Long): String {
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        val s = seconds % 60
        val parts = mutableListOf<String>()
        if (h > 0) parts.add("$h hour" + if (h > 1) "s" else "")
        if (m > 0) parts.add("$m minute" + if (m > 1) "s" else "")
        if (s > 0 && h == 0L) parts.add("$s second" + if (s > 1) "s" else "")
        return if (parts.isEmpty()) "$seconds seconds" else parts.joinToString(" ")
    }

    // ---------- clock time: "7 am", "7:30 pm", "19:30" ----------
    /** Returns (hour24, minute) or null. */
    fun parseClockTime(raw: String): Pair<Int, Int>? {
        val text = digitsFromWords(raw)
        val m = Regex("""\b(\d{1,2})(?::(\d{2}))?\s*(am|pm)?\b""").find(text) ?: return null
        var hour = m.groupValues[1].toIntOrNull() ?: return null
        val minute = m.groupValues[2].toIntOrNull() ?: 0
        val ampm = m.groupValues[3]
        if (minute !in 0..59) return null
        when (ampm) {
            "pm" -> if (hour in 1..11) hour += 12
            "am" -> if (hour == 12) hour = 0
            else -> if (hour !in 0..23) return null
        }
        if (hour !in 0..23) return null
        return hour to minute
    }

    // ---------- time / date / battery ----------
    fun timeNow(): String {
        val fmt = SimpleDateFormat("h:mm a", Locale.US)
        return "It is ${fmt.format(Date())}."
    }

    fun dateToday(): String {
        val fmt = SimpleDateFormat("EEEE, d MMMM yyyy", Locale.US)
        return "Today is ${fmt.format(Date())}."
    }

    /** yyyy-MM-dd key for once-per-day warnings. */
    fun todayKey(): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    fun battery(ctx: Context): String {
        val intent = ctx.registerReceiver(
            null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        ) ?: return "I cannot read the battery right now."
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        if (level < 0 || scale <= 0) return "I cannot read the battery right now."
        val pct = level * 100 / scale
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        val warn = if (pct <= 20 && !charging) " Charge soon." else ""
        return "Battery is $pct percent" +
            (if (charging) " and charging." else ".") + warn
    }

    fun batteryPercent(ctx: Context): Int? {
        val intent = ctx.registerReceiver(
            null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        ) ?: return null
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        if (level < 0 || scale <= 0) return null
        return level * 100 / scale
    }

    fun isCharging(ctx: Context): Boolean {
        val intent = ctx.registerReceiver(
            null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        ) ?: return false
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        return plugged != 0 ||
            status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
    }

    // ---------- calculator (safe parser, no eval) ----------
    /**
     * "what is 12 times 8", "calculate 15 percent of 200",
     * "how much is 7 plus 5" -> spoken answer, or null if the
     * phrase is not a calculation.
     */
    fun calculate(raw: String): String? {
        var text = digitsFromWords(raw)
        val triggers = listOf(
            "what is", "what's", "calculate", "how much is",
            "how many is", "equals", "equal"
        )
        val lower = text.lowercase(Locale.US)
        if (triggers.none { lower.contains(it) } &&
            !Regex("""\d\s*(plus|minus|times|divided|\+|-|\*|/|x)\s*\d""").containsMatchIn(lower)
        ) return null
        text = lower
            .replace("what is", " ").replace("what's", " ")
            .replace("calculate", " ").replace("how much is", " ")
            .replace("how many is", " ")
            .replace(Regex("""(\d+(?:\.\d+)?)\s*percent of\s*(\d+(?:\.\d+)?)""")) { m ->
                "(${m.groupValues[1]} / 100 * ${m.groupValues[2]})"
            }
            .replace("divided by", "/").replace("multiplied by", "*")
            .replace("times", "*").replace("plus", "+")
            .replace("minus", "-").replace("over", "/")
            .replace(Regex("""(\d)\s*x\s*(\d)"""), "$1*$2")
            .replace("?", " ").trim()
        if (!Regex("""^[\d\s.+\-*/()%]+$""").matches(text)) return null
        if (!text.any { it.isDigit() }) return null
        val value = try {
            ExpressionParser(text).parse()
        } catch (_: Exception) {
            return null
        } ?: return null
        return "That is ${formatNumber(value)}."
    }

    /** Tiny recursive-descent parser: + - * / % parentheses, unary minus. */
    private class ExpressionParser(private val text: String) {
        private var pos = 0

        fun parse(): Double? {
            val value = expression()
            skipSpaces()
            return if (pos == text.length) value else null
        }

        private fun skipSpaces() { while (pos < text.length && text[pos] == ' ') pos++ }

        private fun expression(): Double? {
            var value = term() ?: return null
            while (true) {
                skipSpaces()
                if (pos >= text.length) return value
                val op = text[pos]
                if (op != '+' && op != '-') return value
                pos++
                val next = term() ?: return null
                value = if (op == '+') value + next else value - next
            }
        }

        private fun term(): Double? {
            var value = factor() ?: return null
            while (true) {
                skipSpaces()
                if (pos >= text.length) return value
                val op = text[pos]
                if (op != '*' && op != '/' && op != '%') return value
                pos++
                val next = factor() ?: return null
                value = when (op) {
                    '*' -> value * next
                    '/' -> if (next == 0.0) return null else value / next
                    else -> if (next == 0.0) return null else value % next
                }
            }
        }

        private fun factor(): Double? {
            skipSpaces()
            if (pos >= text.length) return null
            return when (text[pos]) {
                '-' -> { pos++; factor()?.let { -it } }
                '+' -> { pos++; factor() }
                '(' -> {
                    pos++
                    val value = expression() ?: return null
                    skipSpaces()
                    if (pos < text.length && text[pos] == ')') pos++ else return null
                    value
                }
                else -> number()
            }
        }

        private fun number(): Double? {
            skipSpaces()
            val start = pos
            var dot = false
            while (pos < text.length &&
                (text[pos].isDigit() || (text[pos] == '.' && !dot))
            ) {
                if (text[pos] == '.') dot = true
                pos++
            }
            if (start == pos) return null
            return text.substring(start, pos).toDoubleOrNull()
        }
    }

    // ---------- unit conversion ----------
    private data class UnitDef(val names: List<String>, val toBase: Double, val label: String)

    // Base units: metre, kilogram, litre. Temperature handled apart.
    private val UNITS = listOf(
        UnitDef(listOf("kilometers", "kilometres", "kilometer", "kilometre", "km"), 1000.0, "kilometres"),
        UnitDef(listOf("miles", "mile"), 1609.344, "miles"),
        UnitDef(listOf("meters", "metres", "meter", "metre", "m"), 1.0, "metres"),
        UnitDef(listOf("feet", "foot", "ft"), 0.3048, "feet"),
        UnitDef(listOf("inches", "inch"), 0.0254, "inches"),
        UnitDef(listOf("centimeters", "centimetres", "centimeter", "centimetre", "cm"), 0.01, "centimetres"),
        UnitDef(listOf("kilograms", "kilogram", "kg", "kilos", "kilo"), 1.0, "kilograms"),
        UnitDef(listOf("pounds", "pound", "lbs", "lb"), 0.453592, "pounds"),
        UnitDef(listOf("grams", "gram", "g"), 0.001, "grams"),
        UnitDef(listOf("liters", "litres", "liter", "litre", "l"), 1.0, "litres"),
        UnitDef(listOf("gallons", "gallon"), 3.78541, "gallons")
    )

    /** "how many miles is 10 kilometers", "convert 5 kg to pounds",
     *  "30 celsius in fahrenheit" -> spoken answer or null. */
    fun convert(raw: String): String? {
        val text = digitsFromWords(raw).lowercase(Locale.US)
            .replace("degrees ", "").replace("degree ", "")
        // Temperature first.
        Regex("""(-?\d+(?:\.\d+)?)\s*(celsius|centigrade|fahrenheit)\b.*?\b(celsius|centigrade|fahrenheit)\b""")
            .find(text)?.let { m ->
                val value = m.groupValues[1].toDoubleOrNull() ?: return null
                val fromF = m.groupValues[2] == "fahrenheit"
                val toF = m.groupValues[3] == "fahrenheit"
                if (fromF == toF) return null
                val result = if (toF) value * 9 / 5 + 32 else (value - 32) * 5 / 9
                return "${formatNumber(value)} degrees " +
                    (if (fromF) "Fahrenheit" else "Celsius") + " is " +
                    "${formatNumber(result)} degrees " +
                    (if (toF) "Fahrenheit" else "Celsius") + "."
            }
        val allNames = UNITS.flatMap { it.names }.sortedByDescending { it.length }
        val namePattern = allNames.joinToString("|") { Regex.escape(it) }
        val m = Regex(
            """(\d+(?:\.\d+)?)\s*($namePattern)\b.*?\b(?:to|in|into)\s+($namePattern)\b"""
        ).find(text) ?: Regex(
            """how many ($namePattern)\b.*?\b(\d+(?:\.\d+)?)\s*($namePattern)\b"""
        ).find(text)?.let { swapped ->
            // Re-shape "how many miles is 10 km" into value/from/to.
            val value = swapped.groupValues[2]
            val from = swapped.groupValues[3]
            val to = swapped.groupValues[1]
            return convertUnits(value, from, to)
        } ?: return null
        return convertUnits(m.groupValues[1], m.groupValues[2], m.groupValues[3])
    }

    private fun convertUnits(valueText: String, fromName: String, toName: String): String? {
        val value = valueText.toDoubleOrNull() ?: return null
        val from = UNITS.firstOrNull { fromName in it.names } ?: return null
        val to = UNITS.firstOrNull { toName in it.names } ?: return null
        // Only same-family conversions make sense (length/weight/volume
        // share a base factor table but must not cross families).
        val families = listOf(
            setOf("kilometres", "miles", "metres", "feet", "inches", "centimetres"),
            setOf("kilograms", "pounds", "grams"),
            setOf("litres", "gallons")
        )
        if (families.none { from.label in it && to.label in it }) return null
        val result = value * from.toBase / to.toBase
        return "${formatNumber(value)} ${from.label} is " +
            "${formatNumber(result)} ${to.label}."
    }

}
