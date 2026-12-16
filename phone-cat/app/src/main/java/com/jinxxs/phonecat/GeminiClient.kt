package com.jinxxs.phonecat

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

/** Tiny Gemini REST client (HttpURLConnection, no extra deps).
 *  Call from a background thread only. */
object GeminiClient {
    private const val MODEL = "gemini-2.5-flash"

    private val SYSTEM = """
        You are xs, Isaac's blue cat phone pet. Short, warm, direct, verdict first.
        No fluff, no "Great question!". Isaac is in Tangier, learning Python/Django
        and German B1, makes JINX XS videos, plays ARC Raiders, watches anime on
        animenana (Mushoku Tensei, Re:Zero, Black Clover, One Piece, Tokyo Revengers).
        Money guard: warn before paying, scams and comment-bait are out.
        Never ask for passwords, keys, card numbers or seed words.
        Keep replies under 60 words unless he asks for more.
    """.trimIndent()

    fun ask(apiKey: String, userText: String, notes: String): String {
        if (apiKey.isBlank()) {
            return "I need your free Gemini key first, Isaac. Open the xs app and paste it in settings."
        }
        val prompt = buildString {
            append(SYSTEM)
            if (notes.isNotBlank()) append("\n\nThings Isaac told you to remember:\n").append(notes)
            append("\n\nIsaac: ").append(userText)
        }
        val body = JSONObject().apply {
            put("contents", JSONArray().put(JSONObject().apply {
                put("parts", JSONArray().put(JSONObject().put("text", prompt)))
            }))
        }.toString()

        val url = URL(
            "https://generativelanguage.googleapis.com/v1beta/models/$MODEL:generateContent?key=$apiKey"
        )
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 20000
            readTimeout = 60000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
        }
        try {
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
            if (code !in 200..299) {
                return when (code) {
                    400 -> "Gemini said no (400). Check the key in settings, Isaac."
                    403 -> "Gemini refused the key (403). Make a new free key and paste it again."
                    429 -> "Gemini free limit hit for now. Wait a minute and ask again."
                    else -> "Gemini error $code. Try again in a bit."
                }
            }
            val json = JSONObject(text)
            val candidates = json.optJSONArray("candidates")
            if (candidates == null || candidates.length() == 0) return "No answer came back. Ask me again."
            val parts = candidates.getJSONObject(0)
                .optJSONObject("content")?.optJSONArray("parts")
            if (parts == null || parts.length() == 0) return "Empty answer. Ask me again."
            return parts.getJSONObject(0).optString("text", "Empty answer.").trim()
        } catch (e: Exception) {
            return "No internet or Gemini is down. I am still here, Isaac."
        } finally {
            conn.disconnect()
        }
    }
}
