package com.example.keyboard

/**
 * One AI the keyboard can talk to: a provider kind, a model id and a key.
 *
 * Everything in this file is deliberately free of Android and JSON imports so
 * the failover decisions can run as plain JVM tests
 * (`test/keyboard/AiFailoverTest.kt`). Persistence lives in [AiConfigStore]
 * and the network call lives in [AiClient].
 */

/** Wire protocol a backend speaks. */
internal enum class AiKind {
    GEMINI,
    OPENAI_COMPATIBLE;

    val label: String
        get() = when (this) {
            GEMINI -> "Gemini"
            OPENAI_COMPATIBLE -> "OpenAI-compatible"
        }

    /** Used when the user leaves the base URL blank. */
    val defaultBaseUrl: String
        get() = when (this) {
            GEMINI -> "https://generativelanguage.googleapis.com/v1beta"
            OPENAI_COMPATIBLE -> "https://api.openai.com/v1"
        }

    companion object {
        /** Tolerant parser for stored and hand-typed values. */
        fun fromName(raw: String?): AiKind {
            val v = raw?.trim()?.lowercase() ?: return GEMINI
            return when {
                v.contains("openai") || v.contains("gpt") || v.contains("compatible") ||
                    v == "chat" || v == "azure" || v.contains("localhost") ||
                    v.contains("ollama") || v.contains("groq") || v.contains("mistral") -> OPENAI_COMPATIBLE
                else -> GEMINI
            }
        }
    }
}

/**
 * Why one attempt failed. Two things depend on this:
 *  - [failOver]  — is another backend worth trying for this same message?
 *  - [parkFactor] — how long the failing backend is skipped afterwards, as a
 *    multiple of the user's cooldown. A 429 gets a short nap, a dead key gets
 *    a long one, so the next message does not waste time on it.
 */
internal enum class AiErrorKind(val failOver: Boolean, val parkFactor: Int, val userHint: String) {
    /** The user hung up / the editor changed — not the backend's fault. */
    CANCELLED(false, 0, "Cancelled"),
    NETWORK(true, 1, "No internet connection?"),
    TIMEOUT(true, 1, "The provider was too slow"),
    SERVER(true, 2, "Provider outage"),
    EMPTY_REPLY(true, 1, "The model replied with no text"),
    BAD_REQUEST(true, 4, "Model or audio format not accepted"),
    RATE_LIMIT(true, 4, "Rate limit hit — slow down"),
    QUOTA(true, 8, "Quota or billing exhausted"),
    NOT_FOUND(true, 8, "Unknown model id"),
    AUTH(true, 16, "API key rejected"),
    UNKNOWN(true, 2, "Unknown error");

    /** Exponential back-off on top of [parkFactor], capped at one hour. */
    fun parkMs(baseMs: Long, failures: Int): Long {
        if (parkFactor <= 0 || baseMs <= 0L) return 0L
        val step = (failures - 1).coerceIn(0, MAX_BACKOFF_STEP)
        return (baseMs * parkFactor * (1L shl step)).coerceAtMost(MAX_PARK_MS)
    }

    companion object {
        const val MAX_BACKOFF_STEP = 4
        const val MAX_PARK_MS = 60L * 60L * 1000L

        fun fromHttpStatus(code: Int): AiErrorKind = when (code) {
            401, 403 -> AUTH
            402, 404 -> NOT_FOUND
            408, 504 -> TIMEOUT
            429 -> RATE_LIMIT
            400, 409, 413, 415, 422 -> BAD_REQUEST
            in 500..599 -> SERVER
            else -> UNKNOWN
        }
    }
}

/** Result of one request to one backend. */
internal sealed interface AiOutcome {
    data class Success(val text: String, val ms: Long) : AiOutcome
    data class Failure(val kind: AiErrorKind, val message: String, val ms: Long) : AiOutcome
}

/** One backend's turn in a failover chain. */
internal data class AiAttempt(
    val backendId: String,
    val label: String,
    val outcome: AiOutcome
) {
    val succeeded: Boolean get() = outcome is AiOutcome.Success
}

/**
 * A single AI the user added. The order of these in [AiSettings.backends] is
 * the user's preferred priority; [AiSettings.preferredId] is the backend that
 * actually worked last, which is what makes the switch stick across messages.
 */
internal data class AiBackend(
    val id: String,
    val label: String,
    val kind: AiKind,
    val model: String,
    val apiKey: String,
    val baseUrl: String = "",
    val acceptsAudio: Boolean = true,
    val enabled: Boolean = true,
    /** Consecutive failures since the last success — drives the back-off. */
    val failures: Int = 0,
    /** Epoch millis until which this backend is skipped. */
    val parkedUntil: Long = 0L,
    val lastError: String = "",
    val lastErrorKind: String = "",
    val lastErrorAt: Long = 0L,
    val lastSuccessAt: Long = 0L,
    val lastAttemptAt: Long = 0L,
    val lastLatencyMs: Long = 0L
) {
    /** Enabled + has everything a request needs. Ignores health/cooldown. */
    val isConfigured: Boolean
        get() = enabled && model.isNotBlank() && apiKey.isNotBlank()

    /** Usable right now: configured, matches the modality, not cooling down. */
    fun isUsable(now: Long, needAudio: Boolean): Boolean =
        isConfigured && !isParked(now) && (!needAudio || acceptsAudio)

    fun isParked(now: Long): Boolean = parkedUntil > now

    fun parkRemainingMs(now: Long): Long = (parkedUntil - now).coerceAtLeast(0L)

    /** Name shown in the toolbar and the error summary. */
    val displayName: String
        get() = label.ifBlank { model.ifBlank { kind.label } }

    val resolvedBaseUrl: String
        get() = baseUrl.trim().ifBlank { kind.defaultBaseUrl }.trimEnd('/')

    /** One line of what went wrong last, for the settings screens. */
    val healthLine: String
        get() = when {
            !enabled -> "Off"
            model.isBlank() || apiKey.isBlank() -> "Needs a model id and a key"
            failures > 0 -> "${failures}× ${lastErrorKind.ifBlank { "error" }} — ${lastError.ifBlank { "failed" }}"
            lastSuccessAt > 0L -> "Healthy"
            else -> "Not tried yet"
        }
}

/** The full AI configuration: the chain plus how hard the keyboard retries. */
internal data class AiSettings(
    val backends: List<AiBackend> = emptyList(),
    /** Backend that served the last successful request; first in the chain. */
    val preferredId: String = "",
    val failoverEnabled: Boolean = true,
    val maxAttempts: Int = DEFAULT_MAX_ATTEMPTS,
    val cooldownMs: Long = DEFAULT_COOLDOWN_MS,
    /** Millis of the last write — wins the file-vs-prefs staleness contest. */
    val savedAt: Long = 0L
) {
    val configuredBackends: List<AiBackend> get() = backends.filter { it.isConfigured }

    /** At least one backend could take a request (cooldown aside). */
    val hasUsableBackend: Boolean get() = backends.any { it.isConfigured }

    fun backend(id: String): AiBackend? = backends.firstOrNull { it.id == id }

    /** Keeps ids unique, clamps the knobs, drops entries with no id at all. */
    fun normalized(): AiSettings {
        val seen = HashSet<String>()
        val list = backends.filter { it.id.isNotBlank() && seen.add(it.id) }
        val live = list.firstOrNull { it.id == preferredId }?.id
            ?: list.firstOrNull { it.isConfigured }?.id
            ?: ""
        return copy(
            backends = list,
            preferredId = live,
            maxAttempts = maxAttempts.coerceIn(1, MAX_ATTEMPTS_LIMIT),
            cooldownMs = cooldownMs.coerceIn(MIN_COOLDOWN_MS, AiErrorKind.MAX_PARK_MS)
        )
    }

    companion object {
        const val DEFAULT_MAX_ATTEMPTS = 3
        const val MAX_ATTEMPTS_LIMIT = 5
        const val DEFAULT_COOLDOWN_MS = 120_000L
        const val MIN_COOLDOWN_MS = 15_000L
        const val DEFAULT_GEMINI_MODEL = "gemini-3.1-flash-lite"

        val EMPTY = AiSettings()
    }
}
