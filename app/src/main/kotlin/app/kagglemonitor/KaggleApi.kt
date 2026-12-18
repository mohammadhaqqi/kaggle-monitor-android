package app.kagglemonitor

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/**
 * Read-only calls to Kaggle's own API (the ones the `kaggle` command line tool makes):
 *   POST https://api.kaggle.com/v1/kernels.KernelsApiService/<Method>   Authorization: Bearer <token>
 * The app never starts, stops or edits anything on Kaggle.
 */
object KaggleApi {
    private const val BASE = "https://api.kaggle.com/v1/kernels.KernelsApiService/"

    /** Only runs started this recently can still be running or queued, so only those are asked for a status. */
    private const val FRESH_MS = 25L * 3600 * 1000

    class Rejected : IOException("rejected")

    private fun call(token: String, method: String, body: JSONObject): JSONObject {
        val conn = URL(BASE + method).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 20_000
            conn.readTimeout = 30_000
            conn.doOutput = true
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code == 401 || code == 403) throw Rejected()
            if (code !in 200..299) throw IOException("Kaggle answered HTTP $code")
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            return if (text.isBlank()) JSONObject() else JSONObject(text)
        } finally {
            conn.disconnect()
        }
    }

    fun friendly(e: Throwable): String = when {
        e is Rejected -> "Kaggle rejected the token (expired, revoked or account blocked)"
        e is java.net.UnknownHostException || e is java.net.SocketTimeoutException || e is java.net.ConnectException ->
            "No connection to Kaggle"
        else -> e.message ?: e.javaClass.simpleName
    }

    /** Kaggle sends durations like "11366.657s". */
    private fun hours(s: String?): Double = (s?.trimEnd('s', ' ')?.toDoubleOrNull() ?: 0.0) / 3600.0

    private fun quota(o: JSONObject?): Quota? {
        if (o == null || !o.has("totalTimeAllowed")) return null
        return Quota(hours(o.optString("timeUsed")), hours(o.optString("totalTimeAllowed")))
    }

    private fun time(s: String?): Long? = try {
        if (s.isNullOrEmpty()) null else Instant.parse(s).toEpochMilli()
    } catch (e: Exception) {
        null
    }

    /** RUNNING, QUEUED, COMPLETE, ERROR, CANCEL_ACKNOWLEDGED ... or UNKNOWN if the call fails. */
    fun status(token: String, ref: String): String {
        val parts = ref.split("/", limit = 2)
        if (parts.size != 2) return "UNKNOWN"
        return try {
            call(token, "GetKernelSessionStatus", JSONObject().put("userName", parts[0]).put("kernelSlug", parts[1]))
                .optString("status", "UNKNOWN").ifEmpty { "UNKNOWN" }
        } catch (e: Exception) {
            "UNKNOWN"
        }
    }

    /** Statuses of several notebooks at once. */
    fun statuses(token: String, refs: List<String>): Map<String, String> {
        if (refs.isEmpty()) return emptyMap()
        val pool = Executors.newFixedThreadPool(minOf(5, refs.size))
        try {
            val futures = refs.map { ref -> pool.submit(Callable { ref to status(token, ref) }) }
            return futures.associate { it.get() }
        } finally {
            pool.shutdown()
        }
    }

    /** Quota and the last notebooks (with their status) of one account. Never throws: a failure comes back in `error`. */
    fun checkAccount(num: Int, label: String, token: String, recent: Int = 5): AccData {
        val now = System.currentTimeMillis()
        try {
            val q = call(token, "GetAcceleratorQuotaStatistics", JSONObject())
            val list = call(
                token, "ListKernels",
                JSONObject().put("group", "KERNELS_LIST_VIEW_TYPE_PROFILE").put("sortBy", "DATE_RUN").put("pageSize", recent)
            )
            val arr = list.optJSONArray("kernels")
            val raw = ArrayList<Triple<String, String, Long?>>()
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val k = arr.getJSONObject(i)
                    val ref = k.optString("ref")
                    raw.add(Triple(ref, k.optString("title").ifEmpty { ref }, time(k.optString("lastRunTime"))))
                }
            }
            val fresh = raw.filter { it.third != null && now - it.third!! < FRESH_MS }.map { it.first }
            val st = statuses(token, fresh)
            val kernels = raw.map { Kernel(it.first, it.second, it.third, st[it.first] ?: "OLD") }
            val name = label.ifEmpty { raw.firstOrNull()?.first?.substringBefore('/') ?: "" }
            return AccData(
                num, name, quota(q.optJSONObject("gpuQuota")), quota(q.optJSONObject("tpuQuota")),
                time(q.optString("quotaRefreshTime")), kernels, null, now,
            )
        } catch (e: Exception) {
            return AccData(num, label, error = friendly(e), checked = now)
        }
    }

    /** null if Kaggle accepts the token, otherwise a message for the user. */
    fun validate(token: String): String? = try {
        call(token, "GetAcceleratorQuotaStatistics", JSONObject())
        null
    } catch (e: Exception) {
        friendly(e)
    }
}
