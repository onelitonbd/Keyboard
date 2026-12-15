package com.example.keyboard

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Reads and writes the AI list, the failover knobs and each backend's health.
 *
 * Two mirrors, same document, newest wins:
 *  - `ai_config.json` in the app's `filesDir` — written by the keyboard's own
 *    settings screen; synchronous and cache-free, so the mic sees it instantly;
 *  - the `ai_config` shared preference — what the Flutter app writes.
 *
 * Whichever source was saved last is the one the keyboard uses, so editing in
 * either place wins without either side having to know about the other. The
 * v1/v2 keys (`gemini_api_key`, `gemini_models`, `gemini_keys.txt`) are read
 * once for migration and mirrored on every save, so an older build or an
 * unread migration still leaves the mic working.
 */
internal object AiConfigStore {

    private const val TAG = "OneLitonIME"
    private const val JSON_VERSION = 2

    const val PREF_AI_CONFIG = "ai_config"
    const val AI_CONFIG_FILE = "ai_config.json"

    /** Legacy keys, kept for migration + as a fallback for older code paths. */
    const val PREF_GEMINI_KEY = "gemini_api_key"
    const val PREF_GEMINI_MODELS = "gemini_models"
    const val LEGACY_KEYS_FILE = "gemini_keys.txt"

    // region public API

    fun load(context: Context): AiSettings {
        val sources = listOfNotNull(
            decode(readConfigFile(context)),
            decode(readPref(context, PREF_AI_CONFIG))
        )
        val newest = sources.maxByOrNull { it.savedAt }
        if (newest != null) return newest.normalized()
        return (migrate(context) ?: defaultConfig(context)).normalized()
    }

    /** Persists to every mirror and returns what was written. */
    fun save(context: Context, settings: AiSettings): AiSettings {
        val stamped = settings.normalized().copy(savedAt = System.currentTimeMillis())
        val json = encode(stamped)
        try {
            prefs(context).edit()
                .putString("flutter.$PREF_AI_CONFIG", json)
                .putString(PREF_AI_CONFIG, json)
                .commit()
        } catch (t: Throwable) {
            Log.e(TAG, "ai_config pref write failed", t)
        }
        try {
            File(context.filesDir, AI_CONFIG_FILE).writeText(json)
        } catch (t: Throwable) {
            Log.e(TAG, "ai_config file write failed", t)
        }
        writeLegacyMirrors(context, stamped)
        return stamped
    }

    /** Health bookkeeping after a message: one write, no UI involved. */
    fun saveHealth(context: Context, settings: AiSettings) {
        save(context, settings)
    }

    // endregion

    // region JSON codec

    fun encode(settings: AiSettings): String {
        val backends = JSONArray()
        settings.backends.forEach { backends.put(toJson(it)) }
        return JSONObject()
            .put("version", JSON_VERSION)
            .put("savedAt", settings.savedAt)
            .put("preferred", settings.preferredId)
            .put("failover", settings.failoverEnabled)
            .put("maxAttempts", settings.maxAttempts)
            .put("cooldownMs", settings.cooldownMs)
            .put("backends", backends)
            .toString()
    }

    /** Null when the text is empty or not a config we understand. */
    fun decode(raw: String?): AiSettings? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty() || !text.startsWith("{")) return null
        return try {
            val root = JSONObject(text)
            val arr = root.optJSONArray("backends") ?: return null
            val backends = ArrayList<AiBackend>(arr.length())
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { fromJson(it, i) }?.let { backends.add(it) }
            }
            AiSettings(
                backends = backends,
                preferredId = root.optString("preferred", ""),
                failoverEnabled = if (root.has("failover")) root.optBoolean("failover", true) else true,
                maxAttempts = root.optInt("maxAttempts", AiSettings.DEFAULT_MAX_ATTEMPTS),
                cooldownMs = root.optLong("cooldownMs", AiSettings.DEFAULT_COOLDOWN_MS),
                savedAt = root.optLong("savedAt", 0L)
            )
        } catch (t: Throwable) {
            Log.w(TAG, "ai_config parse failed", t)
            null
        }
    }

    private fun toJson(b: AiBackend): JSONObject = JSONObject()
        .put("id", b.id)
        .put("name", b.label)
        .put("kind", b.kind.name.lowercase())
        .put("model", b.model)
        .put("key", b.apiKey)
        .put("baseUrl", b.baseUrl)
        .put("acceptsAudio", b.acceptsAudio)
        .put("enabled", b.enabled)
        .put("failures", b.failures)
        .put("parkedUntil", b.parkedUntil)
        .put("lastError", b.lastError)
        .put("lastErrorKind", b.lastErrorKind)
        .put("lastErrorAt", b.lastErrorAt)
        .put("lastSuccessAt", b.lastSuccessAt)
        .put("lastAttemptAt", b.lastAttemptAt)
        .put("lastLatencyMs", b.lastLatencyMs)

    private fun fromJson(o: JSONObject, index: Int): AiBackend? {
        val model = o.optString("model", "").trim()
        val kind = AiKind.fromName(o.optString("kind", ""))
        val id = o.optString("id", "").trim()
            .ifBlank { uniqueId(kind, model.ifBlank { "model-$index" }, emptySet()) }
        return AiBackend(
            id = id,
            label = o.optString("name", "").trim(),
            kind = kind,
            model = model,
            apiKey = o.optString("key", "").trim(),
            baseUrl = o.optString("baseUrl", "").trim(),
            acceptsAudio = if (o.has("acceptsAudio")) o.optBoolean("acceptsAudio", true) else true,
            enabled = if (o.has("enabled")) o.optBoolean("enabled", true) else true,
            failures = o.optInt("failures", 0),
            parkedUntil = o.optLong("parkedUntil", 0L),
            lastError = o.optString("lastError", ""),
            lastErrorKind = o.optString("lastErrorKind", ""),
            lastErrorAt = o.optLong("lastErrorAt", 0L),
            lastSuccessAt = o.optLong("lastSuccessAt", 0L),
            lastAttemptAt = o.optLong("lastAttemptAt", 0L),
            lastLatencyMs = o.optLong("lastLatencyMs", 0L)
        )
    }

    // endregion

    // region migration from the single-key / model-list version

    /**
     * Builds a chain out of `gemini_api_key` + `gemini_models` (+ the old
     * two-line key file). The model marked `default` becomes both the first
     * entry and the preferred one, so upgrading keeps today's behaviour.
     */
    private fun migrate(context: Context): AiSettings? {
        var globalKey = readPref(context, PREF_GEMINI_KEY).orEmpty().trim()
        var primaryModel = ""
        try {
            val file = File(context.filesDir, LEGACY_KEYS_FILE)
            if (file.exists()) {
                val lines = file.readLines()
                if (globalKey.isBlank() && lines.isNotEmpty()) globalKey = lines[0].trim()
                if (lines.size > 1) primaryModel = lines[1].trim()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "legacy key file unreadable", t)
        }
        val ids = LinkedHashMap<String, String>() // model id -> friendly name
        if (primaryModel.isNotBlank()) ids[primaryModel] = prettyModelId(primaryModel)
        try {
            val raw = readPref(context, PREF_GEMINI_MODELS)
            if (!raw.isNullOrBlank() && raw.trimStart().startsWith("[")) {
                val arr = JSONArray(raw)
                var preferred: String? = null
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id", "").trim()
                    if (id.isEmpty()) continue
                    val name = o.optString("name", "").trim().ifBlank { prettyModelId(id) }
                    ids[id] = name
                    if (o.optBoolean("default", false)) preferred = id
                }
                if (!preferred.isNullOrBlank()) primaryModel = preferred
            }
        } catch (t: Throwable) {
            Log.w(TAG, "legacy model list unreadable", t)
        }
        if (ids.isEmpty()) {
            if (globalKey.isBlank()) return null
            ids[AiSettings.DEFAULT_GEMINI_MODEL] = prettyModelId(AiSettings.DEFAULT_GEMINI_MODEL)
            primaryModel = AiSettings.DEFAULT_GEMINI_MODEL
        }
        val taken = HashSet<String>()
        val backends = ids.map { (model, name) ->
            val id = uniqueId(AiKind.GEMINI, model, taken).also { taken.add(it) }
            AiBackend(
                id = id,
                label = name,
                kind = AiKind.GEMINI,
                model = model,
                apiKey = globalKey
            )
        }
        val head = primaryModel.ifBlank { backends.first().model }
        val preferredId = backends.firstOrNull { it.model == head }?.id ?: backends.first().id
        val ordered = listOfNotNull(backends.firstOrNull { it.id == preferredId }) +
            backends.filterNot { it.id == preferredId }
        return AiSettings(
            backends = ordered,
            preferredId = preferredId,
            failoverEnabled = true,
            maxAttempts = AiSettings.DEFAULT_MAX_ATTEMPTS
        )
    }

    /** Nothing stored yet: one empty Gemini slot so the screens have a row. */
    private fun defaultConfig(context: Context): AiSettings {
        val key = readPref(context, PREF_GEMINI_KEY).orEmpty().trim()
        val backend = AiBackend(
            id = uniqueId(AiKind.GEMINI, AiSettings.DEFAULT_GEMINI_MODEL, emptySet()),
            label = prettyModelId(AiSettings.DEFAULT_GEMINI_MODEL),
            kind = AiKind.GEMINI,
            model = AiSettings.DEFAULT_GEMINI_MODEL,
            apiKey = key
        )
        return AiSettings(backends = listOf(backend), preferredId = backend.id)
    }

    /** Old readers only ever looked at one key/model — keep that true. */
    private fun writeLegacyMirrors(context: Context, settings: AiSettings) {
        val head = settings.backend(settings.preferredId)
            ?: settings.backends.firstOrNull()
            ?: return
        val primaryModel = head.model.ifBlank { AiSettings.DEFAULT_GEMINI_MODEL }
        try {
            File(context.filesDir, LEGACY_KEYS_FILE).writeText("${head.apiKey}\n$primaryModel\n")
        } catch (t: Throwable) {
            Log.w(TAG, "legacy key file write failed", t)
        }
        try {
            val arr = JSONArray()
            settings.backends.forEach {
                arr.put(
                    JSONObject()
                        .put("id", it.model)
                        .put("name", it.displayName)
                        .put("default", it.id == head.id)
                )
            }
            prefs(context).edit()
                .putString("flutter.$PREF_GEMINI_KEY", head.apiKey)
                .putString(PREF_GEMINI_KEY, head.apiKey)
                .putString("flutter.$PREF_GEMINI_MODELS", arr.toString())
                .putString(PREF_GEMINI_MODELS, arr.toString())
                .commit()
        } catch (t: Throwable) {
            Log.w(TAG, "legacy model mirror failed", t)
        }
    }

    // endregion

    // region low-level reads

    /**
     * Stable id for a backend, so its health survives a reorder or a rename.
     * The same provider + model reuses the same id; a real duplicate (one model
     * with two different keys) gets a numeric suffix instead of a collision.
     */
    fun uniqueId(kind: AiKind, model: String, taken: Set<String>): String {
        val raw = "${kind.name.lowercase()}-${model.trim().ifBlank { "unnamed" }}"
        val base = raw.lowercase().replace(Regex("[^a-z0-9_.-]"), "-")
        if (!taken.contains(base)) return base
        var n = 2
        while (taken.contains("$base-$n")) n++
        return "$base-$n"
    }

    fun prettyModelId(id: String): String = id
        .split("-")
        .joinToString(" ") { part -> part.replaceFirstChar { c -> c.uppercaseChar() } }

    private fun readConfigFile(context: Context): String? = try {
        val file = File(context.filesDir, AI_CONFIG_FILE)
        if (file.exists()) file.readText() else null
    } catch (t: Throwable) {
        Log.w(TAG, "ai_config file read failed", t)
        null
    }

    /**
     * The Flutter plugin prefixes preference keys with `flutter.`; the keyboard
     * writes both names. If neither is visible in memory (a second process
     * holding a stale copy), fall back to scraping the prefs XML on disk.
     */
    private fun readPref(context: Context, key: String): String? {
        return try {
            val prefs = prefs(context)
            prefs.getString("flutter.$key", null)
                ?: prefs.getString(key, null)
                ?: prefsFromDisk(context, key)
        } catch (t: Throwable) {
            Log.w(TAG, "pref read failed for $key", t)
            prefsFromDisk(context, key)
        }
    }

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences("${context.packageName}_preferences", Context.MODE_PRIVATE)

    private fun prefsFromDisk(context: Context, key: String): String? {
        return try {
            val file = File(
                context.filesDir, "../shared_prefs/${context.packageName}_preferences.xml"
            )
            if (!file.exists()) return null
            Regex("""<string name="${Regex.escape(key)}">([^<]*)</string>""")
                .find(file.readText())
                ?.groupValues?.get(1)
                ?.let {
                    it.replace("&lt;", "<")
                        .replace("&gt;", ">")
                        .replace("&quot;", "\"")
                        .replace("&amp;", "&")
                }
        } catch (t: Throwable) {
            null
        }
    }

    // endregion
}
