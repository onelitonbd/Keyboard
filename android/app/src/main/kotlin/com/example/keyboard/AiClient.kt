package com.example.keyboard

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL

/**
 * One HTTP client for every AI the keyboard knows about.
 *
 *  - [AiKind.GEMINI]            POST {base}/models/{model}:generateContent
 *                               with `x-goog-api-key` (the old BYOK path);
 *  - [AiKind.OPENAI_COMPATIBLE] POST {base}/chat/completions with
 *                               `Authorization: Bearer …`, which covers
 *                               OpenAI, Groq, Mistral, OpenRouter, LM Studio,
 *                               Ollama and any other gateway.
 *
 * Audio travels inline as base64 in both cases (a 3-minute Opus recording is
 * ~1 MB, far below every provider's limit, so no upload API is needed).
 *
 * Every failure is reported as [AiCallException] carrying an [AiErrorKind],
 * which is what lets [AiFailover] decide whether the next AI is worth asking.
 */
internal object AiClient {

    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 90_000

    /** The message the settings screens send when the user taps "Test". */
    const val PING_PROMPT = "Reply with exactly: ok"

    /** One text (optionally audio) completion. Throws [AiCallException]. */
    fun complete(
        backend: AiBackend,
        prompt: String,
        audioBase64: String? = null,
        audioMime: String = "audio/ogg"
    ): String {
        val request = prepare(backend, prompt, audioBase64, audioMime)
        val raw = post(request, backend)
        return parse(backend.kind, raw)
    }

    /** Convenience for the "does this key work?" check. */
    fun ping(backend: AiBackend): String = complete(backend, PING_PROMPT)

    // region request building

    private data class Request(val url: String, val body: String, val bearer: Boolean)

    private fun prepare(
        backend: AiBackend,
        prompt: String,
        audioBase64: String?,
        audioMime: String
    ): Request {
        if (backend.model.isBlank()) {
            throw AiCallException(AiErrorKind.NOT_FOUND, "No model id set for ${backend.displayName}")
        }
        if (backend.apiKey.isBlank()) {
            throw AiCallException(AiErrorKind.AUTH, "No API key set for ${backend.displayName}")
        }
        val base = backend.resolvedBaseUrl
        return when (backend.kind) {
            AiKind.GEMINI -> {
                val parts = JSONArray()
                if (audioBase64 != null) {
                    parts.put(
                        JSONObject().put(
                            "inline_data",
                            JSONObject()
                                .put("mime_type", audioMime)
                                .put("data", audioBase64)
                        )
                    )
                }
                parts.put(JSONObject().put("text", prompt))
                val body = JSONObject()
                    .put(
                        "contents",
                        JSONArray().put(JSONObject().put("role", "user").put("parts", parts))
                    )
                    .put("generationConfig", JSONObject().put("temperature", 0.1))
                    .toString()
                Request("$base/models/${backend.model}:generateContent", body, bearer = false)
            }
            AiKind.OPENAI_COMPATIBLE -> {
                val parts = JSONArray()
                if (audioBase64 != null) {
                    parts.put(
                        JSONObject()
                            .put("type", "input_audio")
                            .put(
                                "input_audio",
                                JSONObject()
                                    .put("data", audioBase64)
                                    .put("format", openAiAudioFormat(audioMime))
                            )
                    )
                }
                parts.put(JSONObject().put("type", "text").put("text", prompt))
                val body = JSONObject()
                    .put("model", backend.model)
                    .put("temperature", 0.1)
                    .put(
                        "messages",
                        JSONArray().put(
                            JSONObject()
                                .put("role", "user")
                                .put("content", parts)
                        )
                    )
                    .toString()
                Request("$base/chat/completions", body, bearer = true)
            }
        }
    }

    /** OpenAI names a handful of container formats; map ours onto that list. */
    private fun openAiAudioFormat(mime: String): String = when {
        mime.contains("ogg") || mime.contains("opus") -> "ogg"
        mime.contains("wav") -> "wav"
        mime.contains("flac") -> "wav"
        mime.contains("mpeg") || mime.contains("mp3") -> "mp3"
        else -> "wav"
    }

    private fun post(request: Request, backend: AiBackend): String {
        val conn = try {
            (URL(request.url).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                setRequestProperty("Content-Type", "application/json")
                if (request.bearer) {
                    setRequestProperty("Authorization", "Bearer ${backend.apiKey}")
                } else {
                    setRequestProperty("x-goog-api-key", backend.apiKey)
                }
                doOutput = true
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
            }
        } catch (t: Throwable) {
            throw AiCallException(AiErrorKind.NETWORK, "Could not reach ${backend.displayName}")
        }
        try {
            conn.outputStream.use { it.write(request.body.toByteArray(Charsets.UTF_8)) }
        } catch (t: Throwable) {
            throw classifySend(t)
        }
        try {
            val code = try { conn.responseCode } catch (t: Throwable) { throw classifySend(t) }
            val raw = try {
                (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.use { it.readBytes().decodeToString() } ?: ""
            } catch (t: SocketTimeoutException) {
                throw AiCallException(AiErrorKind.TIMEOUT, "${backend.displayName} timed out")
            } catch (t: Throwable) {
                throw classifySend(t)
            }
            if (code !in 200..299) throw httpFailure(code, raw)
            return raw
        } finally {
            conn.disconnect()
        }
    }

    private fun classifySend(t: Throwable): AiCallException = when (t) {
        is SocketTimeoutException -> AiCallException(AiErrorKind.TIMEOUT, "Timed out")
        is IOException -> AiCallException(AiErrorKind.NETWORK, t.message ?: "Network error")
        else -> AiCallException(AiErrorKind.UNKNOWN, t.message ?: "Request failed")
    }

    /** Pulls the provider's own message out of an error body, then classifies. */
    private fun httpFailure(code: Int, raw: String): AiCallException {
        val detail = try {
            val root = JSONObject(raw)
            val message = root.optJSONObject("error")?.optString("message")
                ?: root.optJSONArray("error")?.optJSONObject(0)?.optString("message")
                ?: root.optString("message", "")
            message.trim()
        } catch (t: Throwable) {
            ""
        }
        val lower = detail.lowercase()
        val kind = when {
            code == 429 -> AiErrorKind.RATE_LIMIT
            lower.contains("quota") || lower.contains("billing") ||
                lower.contains("insufficient") || lower.contains("credit") -> AiErrorKind.QUOTA
            else -> AiErrorKind.fromHttpStatus(code)
        }
        val text = "HTTP $code${if (detail.isEmpty()) "" else " $detail"}"
        return AiCallException(kind, text.take(300))
    }

    // endregion

    // region response parsing

    private fun parse(kind: AiKind, raw: String): String {
        val root = try {
            JSONObject(raw)
        } catch (t: Throwable) {
            throw AiCallException(AiErrorKind.SERVER, "The provider sent something unreadable")
        }
        val (text, stopReason) = when (kind) {
            AiKind.GEMINI -> {
                // Bound to a local first: `a?.b().c()` would short-circuit the
                // whole chain and hand back a String?, and joinText() already
                // accepts a nullable receiver.
                val candidate = root.optJSONArray("candidates")?.optJSONObject(0)
                val parts = candidate?.optJSONObject("content")?.optJSONArray("parts")
                Pair(
                    parts.joinText(),
                    candidate?.optString("finishReason", "").orEmpty()
                )
            }
            AiKind.OPENAI_COMPATIBLE -> {
                val choice = root.optJSONArray("choices")?.optJSONObject(0)
                val content = choice?.optJSONObject("message")?.opt("content")
                Pair(
                    when (content) {
                        is JSONArray -> content.joinText()
                        null -> ""
                        else -> content.toString()
                    },
                    choice?.optString("finish_reason", "").orEmpty()
                )
            }
        }
        val reply = text.trim()
        if (reply.isEmpty()) {
            val refused = stopReason.contains("SAFETY", ignoreCase = true) ||
                stopReason.contains("refusal", ignoreCase = true) ||
                root.has("promptFeedback")
            throw AiCallException(
                AiErrorKind.EMPTY_REPLY,
                if (refused) "The model refused to answer" else "The model returned no text"
            )
        }
        return reply
    }

    /** Gemini and the parts-style OpenAI content both return an array of text. */
    private fun JSONArray?.joinText(): String {
        if (this == null) return ""
        val out = StringBuilder()
        for (i in 0 until length()) {
            val part = optJSONObject(i) ?: continue
            out.append(part.optString("text"))
        }
        return out.toString()
    }

    // endregion
}

/** A failed attempt, already classified so [AiFailover] can act on it. */
internal class AiCallException(val kind: AiErrorKind, message: String) : IOException(message)
