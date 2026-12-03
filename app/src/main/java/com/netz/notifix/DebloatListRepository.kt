package com.netz.notifix

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import javax.net.ssl.HttpsURLConnection

internal data class DebloatEntry(
    val id: String,
    val list: String,
    val description: String,
    val removal: String,
    val labels: List<String>,
    val dependencies: List<String> = emptyList(),
    val neededBy: List<String> = emptyList(),
)

internal object DebloatListRepository {
    const val SOURCE_URL = "https://raw.githubusercontent.com/Universal-Debloater-Alliance/universal-android-debloater-next-generation/main/resources/assets/uad_lists.json"

    private const val CONNECT_TIMEOUT_MILLIS = 15_000
    private const val READ_TIMEOUT_MILLIS = 15_000
    private const val MAX_LIST_BYTES = 4 * 1024 * 1024
    private val packageNameRegex = Regex("^[A-Za-z0-9_][A-Za-z0-9._-]*$")
    private const val CACHE_FILE_NAME = "uad_lists.json"
    private const val CACHE_PREFS = "uda_list_cache"
    private const val KEY_LAST_FETCHED_AT = "last_fetched_at_millis"
    private const val STALE_AFTER_MILLIS = 12L * 60L * 60L * 1000L // 12 hours

    fun fetch(): List<DebloatEntry> = parse(fetchRaw())

    fun fetchRaw(): String {
        val connection = URL(SOURCE_URL).openConnection() as HttpsURLConnection
        connection.connectTimeout = CONNECT_TIMEOUT_MILLIS
        connection.readTimeout = READ_TIMEOUT_MILLIS
        connection.requestMethod = "GET"
        connection.setRequestProperty("Accept", "application/json")
        connection.setRequestProperty("User-Agent", "NotiFix")

        try {
            check(connection.responseCode == HttpURLConnection.HTTP_OK) {
                "UDA list request failed with HTTP ${connection.responseCode}."
            }
            val json = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            check(json.toByteArray(Charsets.UTF_8).size <= MAX_LIST_BYTES) {
                "UDA list response exceeded the size limit."
            }
            return json
        } finally {
            connection.disconnect()
        }
    }

    /**
     * Loads the locally cached UDA list. Returns the raw JSON together with the parsed
     * entries, or null when no usable cache exists yet.
     */
    fun loadCached(context: Context): Pair<String, List<DebloatEntry>>? {
        val cachedFile = cacheFile(context)
        if (cachedFile.length() > MAX_LIST_BYTES) return null
        return runCatching {
            val json = cachedFile.readText(Charsets.UTF_8)
            json to parse(json)
        }.getOrNull()
    }

    /** Persists the raw UDA list JSON and stamps the fetch time used for staleness checks. */
    fun saveCached(context: Context, json: String) {
        runCatching {
            cacheFile(context).writeText(json, Charsets.UTF_8)
            context.getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE)
                .edit()
                .putLong(KEY_LAST_FETCHED_AT, System.currentTimeMillis())
                .commit()
        }
    }

    /** True when there is no cache yet or the last successful fetch is older than 12 hours. */
    fun isStale(context: Context): Boolean {
        val lastFetchedAt = context.getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE)
            .getLong(KEY_LAST_FETCHED_AT, 0L)
        return lastFetchedAt <= 0L ||
            System.currentTimeMillis() - lastFetchedAt >= STALE_AFTER_MILLIS
    }

    private fun cacheFile(context: Context) = File(context.filesDir, CACHE_FILE_NAME)

    internal fun parse(json: String): List<DebloatEntry> {
        val entries = JSONObject(json)
        return entries.keys().asSequence().map { packageName ->
            require(packageNameRegex.matches(packageName)) {
                "UDA list contains an invalid package name: $packageName"
            }
            val data = entries.getJSONObject(packageName)
            val labels = data.getJSONArray("labels")
            val dependencies = data.optJSONArray("dependencies")
            val neededBy = data.optJSONArray("neededBy")
            DebloatEntry(
                id = packageName,
                list = data.getString("list"),
                description = data.getString("description"),
                removal = data.getString("removal"),
                labels = List(labels.length()) { index -> labels.getString(index) },
                dependencies = dependencies?.let { values ->
                    List(values.length()) { index -> values.getString(index) }
                }.orEmpty(),
                neededBy = neededBy?.let { values ->
                    List(values.length()) { index -> values.getString(index) }
                }.orEmpty(),
            )
        }.sortedBy(DebloatEntry::id).toList()
    }
}
