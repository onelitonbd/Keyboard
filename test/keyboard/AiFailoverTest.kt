import com.example.keyboard.AiBackend
import com.example.keyboard.AiErrorKind
import com.example.keyboard.AiFailover
import com.example.keyboard.AiKind
import com.example.keyboard.AiOutcome
import com.example.keyboard.AiSettings
import com.example.keyboard.AiAttempt

/**
 * Regression tests for the multi-AI failover brain: ordering, the "remember
 * the switch" promotion, cooldowns and what the user is told. Pure logic only,
 * so it runs on the JVM with no Android and no network.
 */
fun main() {
    var passed = 0
    fun test(name: String, block: () -> Unit) {
        block()
        passed++
        println("PASS  $name")
    }

    fun backend(
        model: String,
        kind: AiKind = AiKind.GEMINI,
        key: String = "AIza-test",
        enabled: Boolean = true,
        acceptsAudio: Boolean = true,
        failures: Int = 0,
        parkedUntil: Long = 0L
    ) = AiBackend(
        id = "${kind.name.lowercase()}-$model",
        label = model,
        kind = kind,
        model = model,
        apiKey = key,
        enabled = enabled,
        acceptsAudio = acceptsAudio,
        failures = failures,
        parkedUntil = parkedUntil
    )

    fun config(vararg models: String, failover: Boolean = true, attempts: Int = 3) = AiSettings(
        backends = models.map { backend(it) },
        preferredId = "",
        failoverEnabled = failover,
        maxAttempts = attempts,
        cooldownMs = 120_000L
    ).normalized()

    val now = 1_000_000L

    test("every AI the user added is a candidate, in the order they listed them") {
        val cfg = config("gemini-3.1-flash-lite", "gemini-3.5-flash-lite", "gpt-4o-mini")
        val plan = AiFailover.plan(cfg, now, needAudio = true)
        check(plan.map { it.model } == listOf("gemini-3.1-flash-lite", "gemini-3.5-flash-lite", "gpt-4o-mini"))
    }

    test("a model that answered last is asked first from now on") {
        val cfg = config("a-model", "b-model", "c-model")
        val afterSuccess = AiFailover.markSuccess(cfg, "gemini-b-model", now, latencyMs = 800L)
        val plan = AiFailover.plan(afterSuccess, now, needAudio = true)
        check(plan.first().model == "b-model")
        check(plan.map { it.model } == listOf("b-model", "a-model", "c-model"))
        check(afterSuccess.preferredId == "gemini-b-model")
        // ...and the user's own list order is untouched, only the pointer moved
        check(afterSuccess.backends.map { it.model } == listOf("a-model", "b-model", "c-model"))
    }

    test("one failing AI does not fail the message: the next one answers") {
        val cfg = config("a-model", "b-model")
        val plan = AiFailover.plan(cfg, now, needAudio = true)
        val result = AiFailover.run(plan) { b ->
            if (b.model == "a-model") AiOutcome.Failure(AiErrorKind.RATE_LIMIT, "HTTP 429 slow down", 12L)
            else AiOutcome.Success("hello from b", 34L)
        }
        check(result.succeeded)
        check(result.text == "hello from b")
        check(result.tried == 2)
        check(result.usedFallback)
        check(AiFailover.fallbackNote(result) == "Switched to b-model ✓ (a-model failed)")
    }

    test("the failing AI is parked, so the next message goes straight to a working one") {
        val cfg = config("a-model", "b-model")
        val failure = AiAttempt("gemini-a-model", "a-model", AiOutcome.Failure(AiErrorKind.NETWORK, "no route", 5L))
        val after = AiFailover.markFailure(cfg, failure, now)
        val parked = after.backend("gemini-a-model")!!
        check(parked.failures == 1)
        check(parked.parkedUntil == now + 120_000L)
        check(parked.isParked(now + 60_000L))
        check(!parked.isParked(now + 121_000L)) // it comes back on its own
        check(AiFailover.plan(after, now, needAudio = true).map { it.model } == listOf("b-model"))
        // once the cool-down ends it is eligible again — but second, because
        // b-model holds the crown now (a-model was the one that failed)
        check(AiFailover.plan(after, now + 121_000L, needAudio = true).map { it.model } ==
            listOf("b-model", "a-model"))
    }

    test("the crown is handed over when the preferred AI dies") {
        val cfg = config("a-model", "b-model")
        val liked = AiFailover.markSuccess(cfg, "gemini-a-model", now, latencyMs = 10L)
        val died = AiFailover.markFailure(
            liked,
            AiAttempt("gemini-a-model", "a-model", AiOutcome.Failure(AiErrorKind.SERVER, "503", 9L)),
            now
        )
        check(died.preferredId == "gemini-b-model")
        check(AiFailover.plan(died, now, needAudio = true).first().model == "b-model")
    }

    test("repeated failures back off further, and a bad key is parked longest") {
        var cfg = config("a-model", "b-model")
        val wanted = longArrayOf(120_000L, 240_000L, 480_000L, 960_000L)
        wanted.forEachIndexed { index, want ->
            val at = now + index * 10_000_000L
            cfg = AiFailover.markFailure(
                cfg,
                AiAttempt("gemini-a-model", "a-model", AiOutcome.Failure(AiErrorKind.NETWORK, "down", 1L)),
                at
            )
            val parked = cfg.backend("gemini-a-model")!!
            check(parked.failures == index + 1)
            check(parked.parkedUntil - at == want)
        }
        check(AiErrorKind.NETWORK.parkMs(120_000L, 1) == 120_000L)
        check(AiErrorKind.NETWORK.parkMs(120_000L, 2) == 240_000L)
        check(AiErrorKind.RATE_LIMIT.parkMs(120_000L, 1) == 480_000L)
        check(AiErrorKind.AUTH.parkMs(120_000L, 1) == 1_920_000L)
        // the back-off is capped, so a provider that comes back is retried again
        check(AiErrorKind.AUTH.parkMs(120_000L, 9) == AiErrorKind.MAX_PARK_MS)
        check(AiErrorKind.CANCELLED.parkMs(120_000L, 3) == 0L)
    }

    test("a cancelled request stops the chain and blames nobody") {
        val cfg = config("a-model", "b-model")
        var calls = 0
        val result = AiFailover.run(AiFailover.plan(cfg, now, true), call = {
            calls++
            AiOutcome.Failure(AiErrorKind.CANCELLED, "cancelled", 1L)
        })
        check(calls == 1)
        check(!result.succeeded && result.cancelled)
        check(result.failures.size == 1)
        val after = AiFailover.applyOutcome(cfg, result, now)
        check(after.backends.all { it.failures == 0 && it.parkedUntil == 0L })
    }

    test("cancelling mid-chain never burns the remaining AIs") {
        val cfg = config("a-model", "b-model", "c-model")
        var cancelled = false
        var calls = 0
        AiFailover.run(
            AiFailover.plan(cfg, now, true),
            isCancelled = { cancelled },
            call = { calls++; cancelled = true; AiOutcome.Failure(AiErrorKind.NETWORK, "down", 1L) }
        )
        check(calls == 1)
    }

    test("failover off means exactly one AI is asked") {
        val cfg = config("a-model", "b-model", failover = false)
        check(AiFailover.plan(cfg, now, needAudio = true).size == 1)
        check(!AiFailover.willFailOver(cfg, now, needAudio = true))
        check(AiFailover.willFailOver(config("a-model", "b-model"), now, needAudio = true))
    }

    test("max attempts caps the chain so one message cannot hang forever") {
        val cfg = config("a-model", "b-model", "c-model", "d-model", attempts = 2)
        check(AiFailover.plan(cfg, now, true).map { it.model } == listOf("a-model", "b-model"))
        val outOfRange = cfg.copy(maxAttempts = 99).normalized()
        check(outOfRange.maxAttempts == AiSettings.MAX_ATTEMPTS_LIMIT)
        var calls = 0
        val result = AiFailover.run(AiFailover.plan(outOfRange, now, true), call = {
            calls++; AiOutcome.Failure(AiErrorKind.NETWORK, "down", 1L)
        })
        check(calls == 4) // clamped to 5, but only four AIs exist
        check(!result.succeeded)
    }

    test("when every AI is cooling down the mic still tries one, so it is never locked out") {
        val cfg = config("a-model", "b-model").let { s ->
            s.copy(backends = s.backends.map { it.copy(failures = 2, parkedUntil = now + 600_000L) })
        }
        check(AiFailover.ready(cfg, now, needAudio = true).isEmpty())
        val plan = AiFailover.plan(cfg, now, needAudio = true)
        check(plan.size == 1)
        check(plan.first().model == "a-model")
        check(AiFailover.statusLine(cfg, now, true) == "All 2 AIs cooling · retrying soon")
    }

    test("an AI without a key or model, or switched off, is never asked") {
        val cfg = AiSettings(
            backends = listOf(
                backend("a-model", key = ""),
                backend("b-model", enabled = false),
                AiBackend(id = "c", label = "no model", kind = AiKind.GEMINI, model = "", apiKey = "k"),
                backend("d-model")
            )
        ).normalized()
        val plan = AiFailover.plan(cfg, now, needAudio = true)
        check(plan.map { it.model } == listOf("d-model"))
        check(AiFailover.statusLine(cfg, now, true) == "1 AI ✓ · 1 AI only")
    }

    test("a text-only model is skipped for dictation, not for a ping") {
        val cfg = AiSettings(
            backends = listOf(backend("a-model", acceptsAudio = false), backend("b-model"))
        ).normalized()
        check(AiFailover.plan(cfg, now, needAudio = true).map { it.model } == listOf("b-model"))
        check(AiFailover.plan(cfg, now, needAudio = false).map { it.model } == listOf("a-model", "b-model"))
    }

    test("every failure is reported, one label per line, and truncated") {
        val cfg = config("a-model", "b-model")
        val result = AiFailover.run(AiFailover.plan(cfg, now, true)) {
            AiOutcome.Failure(AiErrorKind.AUTH, "HTTP 403 Permission denied on API project " + "x".repeat(300), 3L)
        }
        val text = AiFailover.failureText(result)
        check(text.startsWith("All 2 AIs failed — a-model: HTTP 403"))
        check(text.contains("b-model: HTTP 403"))
        check(text.length < 400)
        check(!result.usedFallback)
        check(AiFailover.fallbackNote(result) == null)
    }

    test("a successful ping repairs the health record") {
        val cfg = config("a-model", "b-model")
        val broken = AiFailover.markFailure(
            cfg,
            AiAttempt("gemini-a-model", "a-model", AiOutcome.Failure(AiErrorKind.SERVER, "500", 1L)),
            now
        )
        check(AiFailover.plan(broken, now, true).map { it.model } == listOf("b-model"))
        val fixed = AiFailover.markSuccess(broken, "gemini-a-model", now + 1000L, latencyMs = 512L)
        val healed = fixed.backend("gemini-a-model")!!
        check(healed.failures == 0 && healed.parkedUntil == 0L && healed.lastError.isEmpty())
        check(healed.lastLatencyMs == 512L)
        check(AiFailover.plan(fixed, now, true).first().model == "a-model")
    }

    test("reset health un-parks everyone without touching the user's list") {
        val cfg = config("a-model", "b-model")
        val parked = AiFailover.markFailure(
            cfg,
            AiAttempt("gemini-a-model", "a-model", AiOutcome.Failure(AiErrorKind.QUOTA, "quota", 1L)),
            now
        )
        val cleared = AiFailover.clearHealth(parked)
        check(cleared.backends.none { it.isParked(now) })
        check(cleared.backends.map { it.model } == listOf("a-model", "b-model"))
    }

    test("an unknown provider kind still gets a sane default endpoint") {
        check(AiKind.fromName("openai_compatible") == AiKind.OPENAI_COMPATIBLE)
        check(AiKind.fromName("GPT-4o") == AiKind.OPENAI_COMPATIBLE)
        check(AiKind.fromName("ollama") == AiKind.OPENAI_COMPATIBLE)
        check(AiKind.fromName("gemini") == AiKind.GEMINI)
        check(AiKind.fromName(null) == AiKind.GEMINI)
        val openAi = backend("gpt-4o-mini", kind = AiKind.OPENAI_COMPATIBLE, key = "sk-x")
        check(openAi.resolvedBaseUrl == "https://api.openai.com/v1")
        check(openAi.copy(baseUrl = "https://ml.local:8080/v1/").resolvedBaseUrl == "https://ml.local:8080/v1")
        check(AiErrorKind.fromHttpStatus(429) == AiErrorKind.RATE_LIMIT)
        check(AiErrorKind.fromHttpStatus(401) == AiErrorKind.AUTH)
        check(AiErrorKind.fromHttpStatus(404) == AiErrorKind.NOT_FOUND)
        check(AiErrorKind.fromHttpStatus(503) == AiErrorKind.SERVER)
        check(AiErrorKind.fromHttpStatus(413) == AiErrorKind.BAD_REQUEST)
    }

    test("editing a backend clears only its own health") {
        val cfg = config("a-model", "b-model")
        val broken = AiFailover.markFailure(
            cfg,
            AiAttempt("gemini-a-model", "a-model", AiOutcome.Failure(AiErrorKind.AUTH, "401", 1L)),
            now
        ).let { AiFailover.markFailure(it, AiAttempt("gemini-b-model", "b-model", AiOutcome.Failure(AiErrorKind.AUTH, "401", 1L)), now) }
        val edited = AiFailover.resetHealthOf(broken, "gemini-a-model")
        check(!edited.backend("gemini-a-model")!!.isParked(now))
        check(edited.backend("gemini-b-model")!!.isParked(now))
    }

    println("\n$passed AI failover tests passed.")
}
