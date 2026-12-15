package com.example.keyboard

/**
 * The failover brain: which AI to ask, what to do when it fails, and what to
 * remember for the next message.
 *
 * Pure decisions only — no network, no Android, no JSON — so the behaviour the
 * user asked for ("if one errors, go to the next, and remember the switch")
 * is covered by [test/keyboard/AiFailoverTest.kt] on the JVM.
 */
internal object AiFailover {

    /** Outcome of one whole message: one winner, or a list of failures. */
    data class RunResult(
        val backend: AiBackend?,
        val text: String = "",
        val attempts: List<AiAttempt> = emptyList(),
        val cancelled: Boolean = false
    ) {
        val succeeded: Boolean get() = backend != null
        val tried: Int get() = attempts.size
        val failures: List<AiAttempt> get() = attempts.filterNot { it.succeeded }
        /** True when a later backend had to take over. */
        val usedFallback: Boolean get() = succeeded && attempts.size > 1
    }

    // region Ordering

    /** Configured backends in the order they should be tried: healthy-first. */
    fun priority(backends: List<AiBackend>, preferredId: String): List<AiBackend> {
        val usable = backends.filter { it.isConfigured }
        if (preferredId.isBlank()) return usable
        val head = usable.firstOrNull { it.id == preferredId } ?: return usable
        return listOf(head) + usable.filterNot { it.id == preferredId }
    }

    fun priority(settings: AiSettings): List<AiBackend> =
        priority(settings.backends, settings.preferredId)

    /** Priority order, narrowed to what could serve a request right now. */
    fun ready(backends: List<AiBackend>, now: Long, needAudio: Boolean): List<AiBackend> =
        backends.filter { it.isUsable(now, needAudio) }

    fun ready(settings: AiSettings, now: Long, needAudio: Boolean): List<AiBackend> =
        ready(priority(settings), now, needAudio)

    /**
     * The chain to try for one message.
     *
     *  - failover off, or only one AI: exactly one attempt;
     *  - otherwise up to [AiSettings.maxAttempts] ready backends, the last
     *    known-good one first;
     *  - if every backend is parked (they all failed recently) we still send
     *    ONE request in the user's own order, so a stale cooldown can never
     *    lock the mic and the user sees a real error instead of silence.
     */
    fun plan(settings: AiSettings, now: Long, needAudio: Boolean): List<AiBackend> {
        val ready = ready(settings, now, needAudio)
        if (ready.isEmpty()) return probe(settings.backends, needAudio)
        if (!settings.failoverEnabled) return ready.take(1)
        return ready.take(settings.maxAttempts.coerceAtLeast(1))
    }

    /** One "let's see if it recovered" candidate, ignoring cooldown. */
    fun probe(backends: List<AiBackend>, needAudio: Boolean): List<AiBackend> =
        backends.filter { it.enabled && it.model.isNotBlank() && it.apiKey.isNotBlank() }
            .filter { !needAudio || it.acceptsAudio }
            .take(1)

    /** Whether the keyboard will retry on another AI when this one fails. */
    fun willFailOver(settings: AiSettings, now: Long, needAudio: Boolean): Boolean =
        settings.failoverEnabled && ready(settings, now, needAudio).size > 1

    // endregion

    // region Running one message

    /**
     * Tries [planned] in order, stopping at the first success.
     *
     * [call] performs the request (and must never throw — the caller maps its
     * exception to [AiOutcome.Failure]); [isCancelled] is checked before every
     * attempt so a cancelled or stale voice request abandons the chain instead
     * of burning through the user's quota.
     */
    fun run(
        planned: List<AiBackend>,
        isCancelled: () -> Boolean = { false },
        onAttempt: (AiBackend, Int) -> Unit = { _, _ -> },
        call: (AiBackend) -> AiOutcome
    ): RunResult {
        val attempts = mutableListOf<AiAttempt>()
        for ((index, backend) in planned.withIndex()) {
            if (isCancelled()) {
                return RunResult(backend = null, attempts = attempts, cancelled = true)
            }
            onAttempt(backend, index)
            val outcome = call(backend)
            attempts += AiAttempt(backend.id, backend.displayName, outcome)
            when (outcome) {
                is AiOutcome.Success ->
                    return RunResult(backend, outcome.text, attempts, cancelled = false)
                is AiOutcome.Failure -> if (!outcome.kind.failOver) {
                    return RunResult(
                        backend = null,
                        attempts = attempts,
                        cancelled = outcome.kind == AiErrorKind.CANCELLED
                    )
                }
            }
        }
        return RunResult(backend = null, attempts = attempts, cancelled = isCancelled())
    }

    // endregion

    // region Health bookkeeping

    /**
     * Remembers the switch: the backend that answered becomes the new head of
     * the chain, so the NEXT message starts there without another retry.
     */
    fun markSuccess(settings: AiSettings, id: String, now: Long, latencyMs: Long): AiSettings {
        val backends = settings.backends.map { b ->
            if (b.id != id) b else b.copy(
                failures = 0,
                parkedUntil = 0L,
                lastError = "",
                lastErrorKind = "",
                lastErrorAt = 0L,
                lastSuccessAt = now,
                lastAttemptAt = now,
                lastLatencyMs = latencyMs
            )
        }
        return settings.copy(backends = backends, preferredId = id, savedAt = now)
    }

    /** Parks the failing backend for its back-off and hands the crown over. */
    fun markFailure(settings: AiSettings, attempt: AiAttempt, now: Long): AiSettings {
        val failure = attempt.outcome as? AiOutcome.Failure ?: return settings
        // A cancellation is not the backend's fault: no park, no strike.
        if (failure.kind == AiErrorKind.CANCELLED) return settings
        val backends = settings.backends.map { b ->
            if (b.id != attempt.backendId) b else {
                val failures = b.failures + 1
                b.copy(
                    failures = failures,
                    parkedUntil = now + failure.kind.parkMs(settings.cooldownMs, failures),
                    lastError = failure.message.take(200),
                    lastErrorKind = failure.kind.name,
                    lastErrorAt = now,
                    lastAttemptAt = now
                )
            }
        }
        val preferred = if (settings.preferredId == attempt.backendId) {
            ready(backends, now, needAudio = false)
                .firstOrNull { it.id != attempt.backendId }
                ?.id ?: ""
        } else {
            settings.preferredId
        }
        return settings.copy(backends = backends, preferredId = preferred, savedAt = now)
    }

    /** Applies every attempt of a finished message in one write. */
    fun applyOutcome(settings: AiSettings, result: RunResult, now: Long): AiSettings {
        var out = settings
        for (attempt in result.attempts) {
            out = when (val outcome = attempt.outcome) {
                is AiOutcome.Success -> markSuccess(out, attempt.backendId, now, outcome.ms)
                is AiOutcome.Failure -> markFailure(out, attempt, now)
            }
        }
        return out
    }

    /** "Reset health": forget every failure so all AIs are tried again. */
    fun clearHealth(settings: AiSettings): AiSettings = settings.copy(
        backends = settings.backends.map {
            it.copy(failures = 0, parkedUntil = 0L, lastError = "", lastErrorKind = "", lastErrorAt = 0L)
        }
    )

    /** An edited backend's health is no longer meaningful. */
    fun resetHealthOf(settings: AiSettings, id: String): AiSettings = settings.copy(
        backends = settings.backends.map {
            if (it.id != id) it else it.copy(
                failures = 0, parkedUntil = 0L, lastError = "", lastErrorKind = "", lastErrorAt = 0L
            )
        }
    )

    /**
     * What to tell the user after the chain. A single failure keeps its own
     * message; several failures are summarised, one backend per line.
     */
    fun failureText(result: RunResult): String {
        val errors = result.failures
        if (errors.isEmpty()) return "No AI replied"
        if (errors.size == 1) return detail(errors.first())
        return "All ${errors.size} AIs failed — " +
            errors.joinToString("; ") { "${it.label}: ${detail(it)}" }
    }

    private fun detail(attempt: AiAttempt): String = when (val outcome = attempt.outcome) {
        is AiOutcome.Failure ->
            (outcome.message.ifBlank { outcome.kind.userHint }).replace('\n', ' ').take(140)
        is AiOutcome.Success -> "ok"
    }

    /** Shown after a successful fallback, so the switch is not silent. */
    fun fallbackNote(result: RunResult): String? {
        if (!result.usedFallback) return null
        val winner = result.backend ?: return null
        val failed = result.failures.joinToString(", ") { it.label }
        return "Switched to ${winner.displayName} ✓ ($failed failed)"
    }

    /** One line of "who is live" for the toolbar and the settings header. */
    fun statusLine(settings: AiSettings, now: Long, needAudio: Boolean): String {
        val configured = settings.backends.filter { it.isConfigured }
        if (configured.isEmpty()) return "No AI set up"
        val live = ready(settings, now, needAudio).size
        val parked = configured.count { it.isParked(now) }
        if (live == 0) return "All ${configured.size} AIs cooling · retrying soon"
        val base = if (configured.size == 1) "1 AI ✓" else "$live of ${configured.size} AIs ✓"
        val mode = if (settings.failoverEnabled && configured.size > 1) "auto-switch" else "1 AI only"
        val back = if (parked > 0) " · $parked cooling" else ""
        return "$base · $mode$back"
    }

    // endregion
}
