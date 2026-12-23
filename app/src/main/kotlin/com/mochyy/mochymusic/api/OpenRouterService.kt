// OpenRouterService.kt

package com.mochyy.mochymusic.api

import com.mochyy.mochymusic.playback.voice.SongCommand
import com.mochyy.mochymusic.utils.await
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

import java.util.concurrent.TimeUnit

object OpenRouterService {
    private val client by lazy {
        OkHttpClient.Builder()
            .dispatcher(com.mochyy.mochymusic.utils.AppProxy.dispatcher)
            .connectionPool(com.mochyy.mochymusic.utils.AppProxy.connectionPool)
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }
    private val JSON = "application/json; charset=utf-8".toMediaType()

    // Only the text the user explicitly submits is sent. No listening history, IDs or playlist inventory.
    internal suspend fun suggestCommand(
        text: String,
        providerId: String,
        apiKey: String,
        baseUrl: String,
        model: String,
    ): SongCommand? = withContext(Dispatchers.IO) {
        val provider = TranslationProviders.of(providerId)
        require(provider.isAi && provider.id == providerId && (!provider.needsKey || apiKey.isNotBlank()))
        val url = requireNotNull(TranslationProviders.chatUrl(providerId, baseUrl).toHttpUrlOrNull())
        require(TranslationProviders.allowsUrl(url))
        val instruction = """
            Interpret a music request. Return one JSON object with "action" and "value" strings only.
            favorite: like the currently selected song. playlist: add it to the exact playlist named in the request.
            search: return one short title and artist or a useful music search query for a mood or lyric clue.
            none: unsupported, ambiguous, negative or destructive request. Never invent a playlist name.
            The value is the playlist name or search query, otherwise an empty string.
        """.trimIndent()
        val payload = JSONObject().apply {
            model.trim().ifBlank { provider.defaultModel }.takeIf { it.isNotBlank() }?.let { put("model", it) }
            put("messages", JSONArray()
                .put(JSONObject().put("role", "system").put("content", instruction))
                .put(JSONObject().put("role", "user").put("content", text.take(500))))
            put("max_tokens", 160)
        }
        val request = Request.Builder().url(url).apply {
            if (apiKey.isNotBlank() && providerId != "Ollama") header("Authorization", "Bearer ${apiKey.trim()}")
        }.post(payload.toString().toRequestBody(JSON)).build()
        client.newCall(request).apply { timeout().timeout(25, TimeUnit.SECONDS) }.await().use { response ->
            check(response.isSuccessful)
            val content = JSONObject(requireNotNull(response.body).string())
                .getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
            val result = JSONObject(content.trim().removePrefix("```json").removeSuffix("```").trim())
            val value = (result.opt("value") as? String)?.trim().orEmpty()
            if (value.length > 200 || value.any { it.isISOControl() }) return@use null
            when (result.optString("action")) {
                "favorite" -> SongCommand.Favorite
                "playlist" -> SongCommand.Playlist(value)
                "search" -> if (value.isNotEmpty()) SongCommand.Search(value) else null
                else -> null
            }
        }
    }

    suspend fun translate(
        text: String,
        targetLanguage: String,
        apiKey: String,
        baseUrl: String,
        model: String,
        mode: String,
        maxRetries: Int = 3,
        sourceLanguage: String? = null,
        extraInstructions: String = "",
    ): Result<List<String>> = withContext(Dispatchers.IO) {
        var currentAttempt = 0

        if (text.isBlank()) {
            return@withContext Result.failure(Exception("Input text is empty"))
        }

        val resolvedUrl = baseUrl.trim().ifBlank { "https://openrouter.ai/api/v1/chat/completions" }.toHttpUrlOrNull()
        if (resolvedUrl == null || !TranslationProviders.allowsUrl(resolvedUrl)) {
            return@withContext Result.failure(Exception("The API address must use HTTPS (plain http only works for your own computer or home network)"))
        }

        val lines = text.lines()
        val lineCount = lines.size

        while (currentAttempt < maxRetries) {
            try {

                val systemPrompt = """You are a precise lyrics translation assistant. Your output must ALWAYS be a valid JSON array of strings.

CRITICAL RULES:
1. Output ONLY a JSON array: ["line1", "line2", "line3"]
2. NO explanations, NO questions, NO additional text
3. Each input line maps to exactly one output line
4. Preserve empty lines as empty strings ""
5. Return EXACTLY $lineCount items in the array
6. If uncertain, provide best approximation but maintain line count"""

                val userPrompt = when (mode) {
                    "Romanized" -> """Romanize/transliterate the following $lineCount lines into simple Latin script using ONLY basic English letters (a-z, A-Z).

CRITICAL REQUIREMENTS:
- Use ONLY simple ASCII characters (a-z, A-Z, 0-9, basic punctuation)
- NO special characters like ā, ī, ū, ñ, ç, etc.
- NO diacritics or accent marks
- If text is already in Latin script, return it UNCHANGED
- For non-Latin scripts (Hindi, Chinese, Japanese, Korean, Cyrillic, etc.), provide simple romanization
- DO NOT translate meaning, only convert script to simple English letters
- Keep all punctuation and formatting
- Preserve line-by-line structure exactly

Examples of correct simple romanization:
- Sanskrit/Hindi "आ" → "aa" (not "ā")
- Japanese "東京" → "toukyou" or "tokyo" (not "tōkyō")
- Korean "서울" → "seoul" (not "sŏul")

Input ($lineCount lines):
$text

Output MUST be a JSON array with EXACTLY $lineCount strings using ONLY simple ASCII characters."""

                    "Transcribed" -> """Transcribe/transliterate the following $lineCount lines phonetically into $targetLanguage script.

CRITICAL REQUIREMENTS:
- Convert the SOUND/PRONUNCIATION of the original text into $targetLanguage script
- DO NOT translate the meaning - only represent how the original words SOUND
- Use the native script of $targetLanguage (e.g., Devanagari for Hindi, Hangul for Korean, etc.)
- Preserve the original pronunciation as closely as possible in the target script
- Keep punctuation and formatting
- Preserve line-by-line structure exactly
- If text is already in $targetLanguage script, return it UNCHANGED

Examples:
- Japanese "こんにちは" to Hindi → "कोन्निचिवा" (phonetic, not translation)
- English "Hello" to Hindi → "हेलो" (phonetic)
- Korean "안녕하세요" to Hindi → "अन्न्योंग हासेयो" (phonetic)

Input ($lineCount lines):
$text

Output MUST be a JSON array with EXACTLY $lineCount strings in $targetLanguage script."""

                    else -> """Translate the following $lineCount lines to $targetLanguage.

IMPORTANT:
- Provide natural, accurate translation
- Maintain poetic flow and meaning
- Keep punctuation appropriate for target language
- Preserve line-by-line structure exactly
- For song lyrics, prioritize singability

Input ($lineCount lines):
$text

Output MUST be a JSON array with EXACTLY $lineCount strings."""
                }

                val messages = JSONArray().apply {
                    put(JSONObject().apply {
                        put("role", "system")
                        put("content", systemPrompt)
                    })
                    put(JSONObject().apply {
                        put("role", "user")
                        put("content", if (extraInstructions.isBlank()) userPrompt else "$userPrompt\n\nExtra wishes from the listener (follow them, but keep the JSON array and line count rules):\n${extraInstructions.trim()}")
                    })
                }

                val jsonBody = JSONObject().apply {
                    if (model.isNotBlank()) {
                        put("model", model)
                    }
                    put("messages", messages)
                    put("temperature", 0.3)
                    put("max_tokens", lineCount * 100)
                }

                val request = Request.Builder()
                    .url(resolvedUrl)
                    .apply {
                        if (apiKey.isNotBlank()) {
                            addHeader("Authorization", "Bearer ${apiKey.trim()}")
                        }
                    }
                    .addHeader("Content-Type", "application/json")
                    .addHeader("HTTP-Referer", "https://github.com/realidkroo/Mochy-Music")
                    .addHeader("X-Title", "mochy")
                    .post(jsonBody.toString().toRequestBody(JSON))
                    .build()

                val response = client.newCall(request).execute()
                val responseBody = response.body?.string()

                if (!response.isSuccessful) {

                    if (response.code >= 500) {
                        currentAttempt++
                        kotlinx.coroutines.delay(1000L * currentAttempt)
                        continue
                    }

                    val errorMsg = try {
                        JSONObject(responseBody ?: "").optJSONObject("error")?.optString("message")
                            ?: "HTTP ${response.code}: ${response.message}"
                    } catch (e: Exception) {
                        "HTTP ${response.code}: ${response.message}"
                    }
                    return@withContext Result.failure(Exception("Translation failed: $errorMsg"))
                }

                if (responseBody == null) {
                    currentAttempt++
                    continue
                }

                val jsonResponse = JSONObject(responseBody)
                val choices = jsonResponse.optJSONArray("choices")
                if (choices != null && choices.length() > 0) {
                    val message = choices.getJSONObject(0).optJSONObject("message")
                    var content = message?.optString("content")?.trim()

                    if (!content.isNullOrBlank()) {

                        var translatedLines: List<String>? = null

                        try {
                            val jsonArray = JSONArray(content)
                            translatedLines = (0 until jsonArray.length()).map { jsonArray.optString(it) }
                        } catch (e: Exception) {

                            content = content.replace("```json", "").replace("```", "").trim()

                            try {
                                val jsonArray = JSONArray(content)
                                translatedLines = (0 until jsonArray.length()).map { jsonArray.optString(it) }
                            } catch (e2: Exception) {

                                val startIdx = content.indexOf('[')
                                val endIdx = content.lastIndexOf(']')

                                if (startIdx != -1 && endIdx != -1 && endIdx > startIdx) {
                                    val jsonString = content.substring(startIdx, endIdx + 1)
                                    try {
                                        val jsonArray = JSONArray(jsonString)
                                        translatedLines = (0 until jsonArray.length()).map { jsonArray.optString(it) }
                                    } catch (e3: Exception) {

                                        translatedLines = content.lines()
                                            .filter { it.trim().isNotEmpty() }
                                            .map { it.trim().removeSurrounding("\"").removeSurrounding("'") }
                                    }
                                }
                            }
                        }

                        if (translatedLines != null) {

                            if (translatedLines.size == lineCount) {
                                return@withContext Result.success(translatedLines)
                            } else if (translatedLines.size > lineCount) {

                                return@withContext Result.success(translatedLines.take(lineCount))
                            } else {

                                val paddedLines = translatedLines.toMutableList()
                                while (paddedLines.size < lineCount) {
                                    paddedLines.add("")
                                }
                                return@withContext Result.success(paddedLines)
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                if (currentAttempt == maxRetries - 1) {
                    return@withContext Result.failure(e)
                }
            }
            currentAttempt++
            kotlinx.coroutines.delay(1000L * currentAttempt)
        }
        return@withContext Result.failure(Exception("Max retries exceeded"))
    }
}
