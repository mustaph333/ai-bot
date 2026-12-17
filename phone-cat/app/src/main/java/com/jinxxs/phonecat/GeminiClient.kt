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
    // 2.5-flash 404s on Isaac's new project; try newest first.
    private val MODELS = listOf("gemini-3.8-flash", "gemini-3.5-flash-lite", "gemini-3.6-flash")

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

        var lastError = "Gemini error. Try again in a bit."
        for (model in MODELS) {
            val url = URL(
                "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=$apiKey"
            )
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"; connectTimeout = 20000; readTimeout = 60000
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
                    val answer = parts?.optJSONObject(0)?.optString("text")?.trim().orEmpty()
                    if (answer.isNotEmpty()) return answer
                    lastError = "Empty answer from $model. Ask me again."
                    continue
                }
                // Surface Google's exact message once (caption), not just code.
                val msg = try {
                    JSONObject(text).optJSONObject("error")?.optString("message")
                } catch (_: Exception) { null }
                lastError = "Gemini $code ($model): " +
                    (msg?.takeIf { it.isNotBlank() } ?: "no detail from Google")
                if (code !in intArrayOf(400, 403, 404, 410)) {
                    return when (code) {
                        429 -> "Gemini free limit hit for now. Wait a minute and ask again."
                        else -> lastError
                    }
                } // else fall through to next model
            } catch (e: Exception) {
                return "No internet or Gemini is down. I am still here, Isaac."
            } finally { conn.disconnect() }
        }
        return lastError
    }
}
