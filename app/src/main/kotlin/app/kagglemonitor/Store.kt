package app.kagglemonitor

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Tokens are encrypted with a key that never leaves the Android Keystore. */
object Vault {
    private const val ALIAS = "kaggle_monitor_tokens"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore")
        ks.load(null)
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    fun encrypt(plain: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        val out = c.iv + c.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    fun decrypt(stored: String): String? = try {
        val raw = Base64.decode(stored, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, raw.copyOfRange(0, 12)))
        String(c.doFinal(raw.copyOfRange(12, raw.size)), Charsets.UTF_8)
    } catch (e: Exception) {
        null
    }
}

/** Everything the app remembers. Tokens are encrypted; the rest is plain JSON in private storage. */
class Store(ctx: Context) {
    private val sp = ctx.getSharedPreferences("km", Context.MODE_PRIVATE)

    // ---- accounts and tokens
    fun accounts(): List<Int> {
        val a = sp.getString("accounts", null) ?: return emptyList()
        return try {
            val j = JSONArray(a)
            (0 until j.length()).map { j.getInt(it) }.sorted()
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun saveAccounts(nums: List<Int>) {
        sp.edit().putString("accounts", JSONArray(nums).toString()).apply()
    }

    fun token(num: Int): String? = sp.getString("tok_$num", null)?.let { Vault.decrypt(it) }
    fun saveToken(num: Int, token: String) { sp.edit().putString("tok_$num", Vault.encrypt(token)).apply() }
    fun removeToken(num: Int) { sp.edit().remove("tok_$num").apply() }

    // ---- settings
    fun loadSettings(): AppSettings {
        val s = AppSettings()
        val t = sp.getString("settings", null) ?: return s
        try {
            val j = JSONObject(t)
            s.intervalMin = j.optInt("interval", 5)
            s.gapSec = j.optInt("gap", 3)
            s.mask = j.optBoolean("mask", true)
            s.notify = j.optBoolean("notify", true)
            s.background = j.optBoolean("background", true)
            s.exact = j.optBoolean("exact", true)
            s.boot = j.optBoolean("boot", false)
            j.optJSONArray("unticked")?.let { a -> for (i in 0 until a.length()) s.unticked.add(a.getInt(i)) }
            j.optJSONObject("labels")?.let { o -> for (k in o.keys()) s.labels[k.toInt()] = o.getString(k) }
        } catch (e: Exception) {
        }
        return s
    }

    fun saveSettings(s: AppSettings) {
        val labels = JSONObject()
        for ((k, v) in s.labels) labels.put(k.toString(), v)
        val j = JSONObject()
            .put("interval", s.intervalMin).put("gap", s.gapSec).put("mask", s.mask).put("notify", s.notify)
            .put("background", s.background).put("exact", s.exact).put("boot", s.boot)
            .put("unticked", JSONArray(s.unticked.toList())).put("labels", labels)
        sp.edit().putString("settings", j.toString()).apply()
    }

    // ---- state: last results, marks, events, last status per notebook
    fun saveData(data: Map<Int, AccData>, lastFull: Long) {
        val o = JSONObject()
        for ((k, v) in data) o.put(k.toString(), accToJson(v))
        sp.edit().putString("data", o.toString()).putLong("lastFull", lastFull).apply()
    }

    fun loadData(): Map<Int, AccData> {
        val t = sp.getString("data", null) ?: return emptyMap()
        return try {
            val o = JSONObject(t)
            val out = HashMap<Int, AccData>()
            for (k in o.keys()) out[k.toInt()] = accFromJson(o.getJSONObject(k))
            out
        } catch (e: Exception) {
            emptyMap()
        }
    }

    fun lastFull(): Long = sp.getLong("lastFull", 0L)

    fun saveMarks(marks: Map<Int, Mark>, events: List<Event>) {
        val m = JSONObject()
        for ((k, v) in marks) m.put(k.toString(), JSONObject().put("kind", v.kind).put("label", v.label).put("title", v.title))
        val e = JSONArray()
        for (ev in events.takeLast(20)) {
            e.put(JSONObject().put("kind", ev.kind).put("title", ev.title).put("body", ev.body).put("url", ev.url).put("at", ev.at))
        }
        sp.edit().putString("marks", m.toString()).putString("events", e.toString()).apply()
    }

    fun loadMarks(): MutableMap<Int, Mark> {
        val out = HashMap<Int, Mark>()
        try {
            val o = JSONObject(sp.getString("marks", "{}")!!)
            for (k in o.keys()) {
                val m = o.getJSONObject(k)
                out[k.toInt()] = Mark(m.getString("kind"), m.getString("label"), m.getString("title"))
            }
        } catch (e: Exception) {
        }
        return out
    }

    fun loadEvents(): MutableList<Event> {
        val out = ArrayList<Event>()
        try {
            val a = JSONArray(sp.getString("events", "[]")!!)
            for (i in 0 until a.length()) {
                val e = a.getJSONObject(i)
                out.add(Event(e.getString("kind"), e.getString("title"), e.getString("body"), e.getString("url"), e.getLong("at")))
            }
        } catch (e: Exception) {
        }
        return out
    }

    fun saveKnown(known: Map<String, String>?) {
        if (known == null) return
        val o = JSONObject()
        for ((k, v) in known) o.put(k, v)
        sp.edit().putString("known", o.toString()).apply()
    }

    /** null until the first check has set a baseline. */
    fun loadKnown(): MutableMap<String, String>? {
        val t = sp.getString("known", null) ?: return null
        return try {
            val o = JSONObject(t)
            val out = HashMap<String, String>()
            for (k in o.keys()) out[k] = o.getString(k)
            out
        } catch (e: Exception) {
            null
        }
    }

    // ---- JSON of one account result
    private fun accToJson(a: AccData): JSONObject {
        val ks = JSONArray()
        for (k in a.kernels) {
            ks.put(JSONObject().put("ref", k.ref).put("title", k.title).put("started", k.started ?: JSONObject.NULL).put("status", k.status))
        }
        return JSONObject().put("num", a.num).put("name", a.name)
            .put("gpu", a.gpu?.let { JSONObject().put("used", it.used).put("total", it.total) } ?: JSONObject.NULL)
            .put("tpu", a.tpu?.let { JSONObject().put("used", it.used).put("total", it.total) } ?: JSONObject.NULL)
            .put("refresh", a.refresh ?: JSONObject.NULL).put("kernels", ks)
            .put("error", a.error ?: JSONObject.NULL).put("checked", a.checked)
    }

    private fun quotaOf(o: JSONObject?): Quota? = if (o == null) null else Quota(o.optDouble("used"), o.optDouble("total"))

    private fun accFromJson(o: JSONObject): AccData {
        val ks = ArrayList<Kernel>()
        val a = o.optJSONArray("kernels")
        if (a != null) {
            for (i in 0 until a.length()) {
                val k = a.getJSONObject(i)
                ks.add(Kernel(k.getString("ref"), k.getString("title"), if (k.isNull("started")) null else k.getLong("started"), k.getString("status")))
            }
        }
        return AccData(
            num = o.getInt("num"), name = o.optString("name", ""),
            gpu = quotaOf(o.optJSONObject("gpu")), tpu = quotaOf(o.optJSONObject("tpu")),
            refresh = if (o.isNull("refresh")) null else o.getLong("refresh"),
            kernels = ks, error = if (o.isNull("error")) null else o.getString("error"),
            checked = o.optLong("checked", 0L),
        )
    }
}
