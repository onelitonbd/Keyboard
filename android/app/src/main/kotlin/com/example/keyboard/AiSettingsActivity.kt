package com.example.keyboard

import android.app.Activity
import android.content.res.Configuration
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * The keyboard's own AI screen: the user's keys, the models to try and the
 * failover rules. Launched from the keyboard (tap the gear, or hold the mic).
 *
 * Being native and living in the SAME package (and process) as the IME, what
 * is saved here is exactly what the keyboard reads — no Flutter bridge in
 * between. Everything goes through [AiConfigStore], which mirrors the same
 * document into preferences for the Flutter app.
 */
class AiSettingsActivity : Activity() {

    private val rows = mutableListOf<Row>()
    private var settings = AiSettings.EMPTY
    /** The key that was stored when this screen opened (see [save]). */
    private var loadedDefaultKey = ""

    private lateinit var keyEdit: EditText
    private lateinit var modelEdit: EditText
    private lateinit var addKeyEdit: EditText
    private lateinit var baseUrlEdit: EditText
    private lateinit var kindButton: Button
    private lateinit var listContainer: LinearLayout
    private lateinit var failoverCheck: CheckBox
    private lateinit var attemptsButton: Button
    private lateinit var cooldownButton: Button
    private lateinit var statusText: TextView
    private lateinit var testAllButton: Button
    private var newKind = AiKind.GEMINI

    private var dark = false
    private val fgColor get() = if (dark) Palette.dark.keyText else Palette.light.keyText
    private val subColor get() = if (dark) Palette.dark.superColor else Palette.light.superColor
    private val cardColor get() = if (dark) Palette.dark.key else Palette.light.key

    /** One AI in the chain, with the widgets that render it. */
    private inner class Row(var backend: AiBackend) {
        val title = TextView(this@AiSettingsActivity)
        val detail = TextView(this@AiSettingsActivity)
        val health = TextView(this@AiSettingsActivity)
        val star = Button(this@AiSettingsActivity).apply { text = "★" }
        val up = Button(this@AiSettingsActivity).apply { text = "↑" }
        val test = Button(this@AiSettingsActivity).apply { text = "Test" }
        val remove = Button(this@AiSettingsActivity).apply { text = "×" }
        var busy = false

        fun render() {
            val isPreferred = backend.id == settings.preferredId
            title.text = buildString {
                append(backend.displayName)
                if (isPreferred) append("  ★ first")
                if (!backend.enabled) append("   · off")
            }
            title.typeface = Typeface.DEFAULT_BOLD
            title.textSize = 14f
            title.setTextColor(if (backend.enabled) fgColor else subColor)
            detail.text = "${backend.kind.label} · ${backend.model}"
            detail.textSize = 12f
            detail.setTextColor(subColor)
            val parked = backend.parkRemainingMs(System.currentTimeMillis())
            health.text = when {
                parked > 0 ->
                    "Skipped for ${fmtShort(parked)} · ${readable(backend.lastErrorKind)}"
                backend.lastError.isNotBlank() && backend.failures > 0 ->
                    "${backend.failures}× ${readable(backend.lastErrorKind)} — ${backend.lastError.take(80)}"
                else -> backend.healthLine
            }
            health.textSize = 12f
            health.setTextColor(
                when {
                    parked > 0 -> WARN
                    backend.failures > 0 -> BAD
                    backend.lastSuccessAt > 0L -> GOOD
                    else -> subColor
                }
            )
            star.text = if (isPreferred) "★ first" else "make first"
            up.visibility = if (rows.indexOf(this) > 0) View.VISIBLE else View.INVISIBLE
        }

        private fun readable(kind: String): String =
            kind.lowercase().replace('_', ' ').ifBlank { "error" }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        settings = try {
            AiConfigStore.load(this)
        } catch (t: Throwable) {
            Log.e(TAG, "AI settings load failed", t)
            AiSettings.EMPTY.normalized()
        }
        loadedDefaultKey = settings.backends.firstOrNull { it.apiKey.isNotBlank() }?.apiKey.orEmpty()
        settings.backends.forEach { rows.add(Row(it)) }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(if (dark) Palette.dark.background else Palette.light.background)
            setPadding(dp(20), dp(22), dp(20), dp(20))
        }

        root.addView(
            TextView(this).apply {
                text = "Voice input — AI models"
                textSize = 20f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(fgColor)
            }
        )
        root.addView(spaced(6))
        root.addView(
            TextView(this).apply {
                text = "Add more than one AI and the keyboard switches on its own: if a " +
                    "model errors out, the next one answers the same message, and the one " +
                    "that worked is asked first from then on. Keys stay on this device and " +
                    "are sent to the provider only while you dictate."
                textSize = 12.5f
                setTextColor(subColor)
            }
        )
        root.addView(spaced(16))

        root.addView(label("Default API key (for AIs with no key of their own)", fgColor))
        keyEdit = editText(hintForKey())
        keyEdit.setText(loadedDefaultKey)
        root.addView(keyEdit)
        root.addView(spaced(18))

        root.addView(label("The chain — tried top to bottom", fgColor))
        listContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(listContainer)
        root.addView(spaced(4))
        root.addView(
            Button(this).apply {
                text = "Reset health (un-park all)"
                isAllCaps = false
                textSize = 12f
                setTextColor(subColor)
                setOnClickListener {
                    // Memory only, like every other edit here: Save applies it.
                    settings = AiFailover.clearHealth(currentSettings())
                    rows.forEach { row ->
                        row.backend = settings.backend(row.backend.id) ?: row.backend
                    }
                    rows.forEach { it.render() }
                    showStatus("Health cleared — press Save to apply")
                }
            }
        )
        root.addView(spaced(14))

        root.addView(label("Add an AI", fgColor))
        kindButton = Button(this).apply {
            isAllCaps = false
            textSize = 12f
            text = newKind.label
            setOnClickListener {
                newKind = if (newKind == AiKind.GEMINI) AiKind.OPENAI_COMPATIBLE else AiKind.GEMINI
                text = newKind.label
                modelEdit.hint = modelHint()
                baseUrlEdit.hint = newKind.defaultBaseUrl
                addKeyEdit.hint = hintForKey()
            }
        }
        modelEdit = editText(modelHint())
        root.addView(rowOf(kindButton to 1f, modelEdit to 2f))
        addKeyEdit = editText("API key (blank = default key)")
        baseUrlEdit = editText("base URL (optional)")
        root.addView(addKeyEdit)
        root.addView(spaced(6))
        root.addView(baseUrlEdit)
        root.addView(spaced(6))
        root.addView(
            Button(this).apply {
                text = "+ Add to the chain"
                isAllCaps = false
                setOnClickListener { addBackend() }
            }
        )
        root.addView(spaced(16))

        root.addView(label("If one fails", fgColor))
        failoverCheck = CheckBox(this).apply {
            text = "Switch to the next AI automatically"
            textSize = 13f
            setTextColor(fgColor)
            isChecked = settings.failoverEnabled
        }
        root.addView(failoverCheck)
        attemptsButton = Button(this).apply {
            isAllCaps = false
            textSize = 12f
            setOnClickListener {
                settings = settings.copy(
                    maxAttempts = (settings.maxAttempts % AiSettings.MAX_ATTEMPTS_LIMIT) + 1
                )
                syncHeader()
            }
        }
        cooldownButton = Button(this).apply {
            isAllCaps = false
            textSize = 12f
            setOnClickListener {
                val at = COOLDOWNS.indexOfFirst { it == settings.cooldownMs }
                settings = settings.copy(
                    cooldownMs = COOLDOWNS[if (at < 0) 1 else (at + 1) % COOLDOWNS.size]
                )
                syncHeader()
            }
        }
        root.addView(rowOf(attemptsButton to 1f, cooldownButton to 1f))
        root.addView(spaced(10))

        statusText = TextView(this).apply {
            textSize = 12f
            setTextColor(subColor)
            visibility = View.GONE
        }
        root.addView(statusText)
        root.addView(spaced(8))

        testAllButton = Button(this).apply {
            text = "Test all"
            isAllCaps = false
            setOnClickListener { testAll() }
        }
        val saveButton = Button(this).apply {
            text = "Save"
            isAllCaps = false
            setOnClickListener { save() }
        }
        root.addView(rowOf(testAllButton to 1f, saveButton to 1f))

        setContentView(
            ScrollView(this).apply {
                addView(
                    root,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                )
            }
        )
        rebuildRows()
        syncHeader()
    }

    // region the chain list

    private fun syncRows() {
        rows.clear()
        settings.backends.forEach { rows.add(Row(it)) }
        rebuildRows()
        syncHeader()
    }

    private fun rebuildRows() {
        listContainer.removeAllViews()
        if (rows.isEmpty()) {
            listContainer.addView(
                TextView(this).apply {
                    text = "Nothing in the chain yet — add one below. An AI that fails is " +
                        "skipped for a while, so the next message goes straight to a " +
                        "working one."
                    textSize = 12f
                    setTextColor(subColor)
                }
            )
            return
        }
        rows.forEach { row -> listContainer.addView(buildRowView(row)) }
        rows.forEach { it.render() }
    }

    private fun buildRowView(row: Row): View {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(cardColor)
            setPadding(dp(10), dp(8), dp(10), dp(4))
        }
        container.addView(row.title, fillWidth())
        container.addView(row.detail, fillWidth())
        container.addView(row.health, fillWidth())
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf(row.star, row.up, row.test, row.remove).forEach { b ->
            b.isAllCaps = false
            b.textSize = 11f
            b.setPadding(dp(4), 0, dp(4), 0)
            b.minWidth = 0
            b.minimumWidth = 0
            buttons.addView(b, LinearLayout.LayoutParams(0, dp(38), 1f))
        }
        row.star.setOnClickListener {
            settings = settings.copy(preferredId = row.backend.id)
            rows.forEach { it.render() }
        }
        row.up.setOnClickListener {
            val i = rows.indexOf(row)
            if (i > 0) {
                val moved = ArrayList(rows)
                moved.add(i - 1, moved.removeAt(i))
                rows.clear()
                rows.addAll(moved)
                settings = settings.copy(backends = moved.map { it.backend })
                // moving to the top is explicit: that AI is asked first now
                if (i - 1 == 0) settings = settings.copy(preferredId = row.backend.id)
                rebuildRows()
            }
        }
        row.test.setOnClickListener {
            if (!row.busy) runTests(listOf(row), finishAfter = true)
        }
        row.remove.setOnClickListener {
            val removed = rows.removeAt(rows.indexOf(row))
            if (settings.preferredId == removed.backend.id) settings = settings.copy(preferredId = "")
            settings = settings.copy(backends = rows.map { it.backend })
            rebuildRows()
            syncHeader()
        }
        container.addView(buttons, fillWidth())
        return container
    }

    private fun addBackend() {
        val model = modelEdit.text.toString().trim()
        if (model.isEmpty()) {
            toast("Type a model id first")
            return
        }
        if (rows.any { it.backend.kind == newKind && it.backend.model == model }) {
            toast("That model is already in the chain")
            return
        }
        val id = AiConfigStore.uniqueId(newKind, model, rows.mapTo(HashSet()) { it.backend.id })
        val backend = AiBackend(
            id = id,
            label = AiConfigStore.prettyModelId(model),
            kind = newKind,
            model = model,
            apiKey = addKeyEdit.text.toString().trim(),
            baseUrl = baseUrlEdit.text.toString().trim(),
            acceptsAudio = true,
            enabled = true
        )
        rows.add(Row(backend))
        settings = settings.copy(
            backends = rows.map { it.backend },
            preferredId = settings.preferredId.ifBlank { id }
        )
        modelEdit.setText("")
        addKeyEdit.setText("")
        baseUrlEdit.setText("")
        rebuildRows()
        syncHeader()
    }

    private fun syncHeader() {
        attemptsButton.text = "Try up to ${settings.maxAttempts} AIs"
        cooldownButton.text = "Cool down ${fmtShort(settings.cooldownMs)}"
    }

    /**
     * Everything on screen as a config, with the default key applied. A backend
     * that still holds the OLD default key is rotated to the new one, so one
     * edit in this field updates exactly the AIs that were using it.
     */
    private fun currentSettings(): AiSettings {
        val key = keyEdit.text.toString().trim()
        val backends = rows.map { row ->
            val b = row.backend
            when {
                b.apiKey.isBlank() && key.isNotEmpty() -> b.copy(apiKey = key)
                loadedDefaultKey.isNotEmpty() && b.apiKey == loadedDefaultKey && b.apiKey != key -> b.copy(apiKey = key)
                else -> b
            }
        }
        return settings.copy(
            backends = backends,
            failoverEnabled = failoverCheck.isChecked,
            preferredId = backends.firstOrNull { it.id == settings.preferredId }?.id
                ?: backends.firstOrNull()?.id
                ?: ""
        )
    }

    // endregion

    // region testing

    private fun testAll() {
        if (rows.isEmpty()) {
            toast("Add an AI first")
            return
        }
        runTests(rows.toList(), finishAfter = false)
    }

    /**
     * Pings each AI in chain order. Results are saved as health, so a manual
     * test also decides who is asked first next time — the same rule the
     * keyboard applies after a dictation.
     */
    private fun runTests(targets: List<Row>, finishAfter: Boolean) {
        val snapshot = currentSettings()
        val keyed = snapshot.backends.associateBy { it.id }
        targets.forEach { row ->
            row.busy = true
            row.test.isEnabled = false
        }
        testAllButton.isEnabled = false
        showStatus(if (targets.size == 1) "Testing ${targets.first().backend.displayName}…" else "Testing ${targets.size} AIs…")
        val context = applicationContext
        Thread {
            var live = snapshot
            val summary = StringBuilder()
            targets.forEach { row ->
                val backend = keyed[row.backend.id] ?: row.backend
                val started = System.currentTimeMillis()
                val outcome: AiOutcome = try {
                    AiOutcome.Success(AiClient.ping(backend), System.currentTimeMillis() - started)
                } catch (t: Throwable) {
                    if (t is AiCallException) {
                        AiOutcome.Failure(t.kind, t.message ?: "failed", System.currentTimeMillis() - started)
                    } else {
                        AiOutcome.Failure(AiErrorKind.UNKNOWN, t.message ?: "failed", System.currentTimeMillis() - started)
                    }
                }
                live = AiFailover.applyOutcome(
                    live,
                    AiFailover.RunResult(
                        backend = if (outcome is AiOutcome.Success) backend else null,
                        text = (outcome as? AiOutcome.Success)?.text.orEmpty(),
                        attempts = listOf(AiAttempt(backend.id, backend.displayName, outcome))
                    ),
                    System.currentTimeMillis()
                )
                summary.append(
                    when (outcome) {
                        is AiOutcome.Success -> "${backend.displayName}: works ✓  "
                        is AiOutcome.Failure -> "${backend.displayName}: ${outcome.kind.userHint}  "
                    }
                )
                val settled = live
                runOnUiThread {
                    row.busy = false
                    row.test.isEnabled = true
                    row.backend = settled.backend(backend.id) ?: backend
                    rows.forEach { it.render() }
                }
            }
            try {
                AiConfigStore.save(context, live)
            } catch (t: Throwable) {
                Log.e(TAG, "saving AI test results failed", t)
            }
            runOnUiThread {
                testAllButton.isEnabled = true
                settings = live
                showStatus(
                    (summary.toString().trim().ifEmpty { "Done" }) + " · saved"
                )
                if (finishAfter) {
                    Handler(Looper.getMainLooper()).postDelayed({ finish() }, 1000)
                }
            }
        }.start()
    }

    // endregion

    private fun save() {
        val snapshot = currentSettings()
        if (snapshot.backends.isEmpty()) {
            toast("Add at least one AI")
            return
        }
        settings = AiConfigStore.save(this, snapshot)
        loadedDefaultKey = keyEdit.text.toString().trim()
        syncRows()
        val chain = AiFailover.plan(settings, System.currentTimeMillis(), needAudio = true)
        val live = AiFailover.ready(settings, System.currentTimeMillis(), needAudio = true).size
        showStatus(
            "Saved ✓ — $live of ${settings.backends.size} AI(s) ready · first: " +
                (chain.firstOrNull()?.displayName ?: "none") +
                if (settings.failoverEnabled && chain.size > 1) " · failover ×${chain.size}" else " · no failover"
        )
        toast("Saved — go back and tap the mic")
        Handler(Looper.getMainLooper()).postDelayed({ finish() }, 1400)
    }

    // region small helpers

    private fun hintForKey(): String = if (newKind == AiKind.GEMINI) "AIza…" else "sk-…"

    private fun modelHint(): String =
        if (newKind == AiKind.GEMINI) AiSettings.DEFAULT_GEMINI_MODEL else "gpt-4o-mini"

    /** Always on the UI thread: tests report from a worker. */
    private fun showStatus(msg: String) {
        runOnUiThread {
            statusText.visibility = View.VISIBLE
            statusText.text = msg
        }
    }

    private fun editText(hint: String): EditText = EditText(this).apply {
        textSize = 14f
        setTextColor(fgColor)
        setHintTextColor(subColor)
        this.hint = hint
        maxLines = 1
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
    }

    private fun fillWidth(): LinearLayout.LayoutParams = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
    )

    /** Views sharing one horizontal line. */
    private fun rowOf(vararg parts: Pair<View, Float>): LinearLayout {
        val line = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        parts.forEach { (view, weight) ->
            line.addView(
                view,
                LinearLayout.LayoutParams(0, dp(46), weight).apply { marginEnd = dp(8) }
            )
        }
        return line
    }

    private fun fmtShort(ms: Long): String {
        val seconds = ms / 1000
        return when {
            seconds < 60 -> "$seconds sec"
            seconds < 3600 -> "${seconds / 60} min"
            else -> "${seconds / 3600} h"
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun spaced(heightDp: Int): View = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(heightDp))
    }

    private fun label(text: String, color: Int): TextView = TextView(this).apply {
        this.text = text
        textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(color)
    }

    private fun dp(value: Int): Int = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics
    ).toInt()

    companion object {
        private const val TAG = "OneLitonIME"
        private val COOLDOWNS = longArrayOf(30_000L, 120_000L, 600_000L, 1_800_000L)
        private val GOOD = 0xFF66BB6A.toInt()
        private val BAD = 0xFFE57373.toInt()
        private val WARN = 0xFFFFB74D.toInt()
    }
}
