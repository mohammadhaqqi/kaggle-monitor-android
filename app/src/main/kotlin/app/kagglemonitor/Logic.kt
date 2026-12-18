package app.kagglemonitor

/** Notebook states. Pure Kotlin so it can be unit-tested on the PC. */
object Status {
    val RUNNING = setOf("RUNNING")

    /** Waiting for a machine. Not counted as running. */
    val QUEUED = setOf("QUEUED", "NEW_SCRIPT")
    val ACTIVE = RUNNING + QUEUED

    /** Queued for longer than this = stuck: ignored completely. */
    const val STALE_MS = 24L * 3600 * 1000

    fun isStale(k: Kernel, now: Long): Boolean {
        val t = k.started ?: return false
        return k.status in QUEUED && now - t > STALE_MS
    }

    /** (running, queued) among an account's notebooks; stuck queued ones are left out. */
    fun counts(ks: List<Kernel>, now: Long): Pair<Int, Int> {
        var r = 0
        var q = 0
        for (k in ks) {
            if (k.status in RUNNING) r++
            else if (k.status in QUEUED && !isStale(k, now)) q++
        }
        return Pair(r, q)
    }
}

/**
 * Remembers the last status seen per notebook and turns changes into events and marks:
 * started running, queued, finished, stopped. The first check only sets the baseline.
 */
class Tracker {
    var known: MutableMap<String, String>? = null

    fun compare(
        num: Int,
        name: String,
        mask: Boolean,
        kernels: List<Kernel>,
        marks: MutableMap<Int, Mark>,
        now: Long,
    ): List<Event> {
        val out = ArrayList<Event>()
        val first = known == null
        if (first) known = HashMap()
        val kn = known!!
        // A notification can't be tapped to reveal a name: with hidden names it says only the number.
        val who = if (mask) "Account $num" else "Account $num · $name"
        for (k in kernels) {
            val cur = k.status
            if (cur.isEmpty() || cur == "UNKNOWN" || cur == "OLD") continue
            val old = kn[k.ref]
            kn[k.ref] = cur
            if (first || old == cur) continue
            val oldS = old ?: ""
            val stuck = oldS in Status.QUEUED && Status.isStale(Kernel(k.ref, k.title, k.started, oldS), now)
            if (cur in Status.ACTIVE && !Status.isStale(k, now)) marks.remove(num)
            val url = "https://www.kaggle.com/code/${k.ref}"
            if (cur in Status.RUNNING && oldS !in Status.RUNNING) {
                // started running (also straight from the queue)
                out.add(Event("start", "▶ Running: ${k.title}", "$who · running", url, now))
            } else if (cur in Status.QUEUED && oldS !in Status.ACTIVE) {
                if (!Status.isStale(k, now)) out.add(Event("queue", "⏸ Queued: ${k.title}", "$who · waiting for a machine", url, now))
            } else if (stuck && cur !in Status.ACTIVE) {
                // left the queue after more than a day stuck there: no notification, no mark
            } else if (oldS in Status.ACTIVE && cur !in Status.ACTIVE) {
                if (cur == "COMPLETE") {
                    marks[num] = Mark("ok", "✓ DONE", k.title)
                    out.add(Event("ok", "✓ Finished: ${k.title}", "$who · complete", url, now))
                } else {
                    val cancelled = cur.startsWith("CANCEL")
                    marks[num] = Mark("fail", if (cancelled) "■ STOP" else "✕ ERROR", k.title)
                    out.add(Event("fail", "■ Stopped: ${k.title}", "$who · ${if (cancelled) "cancelled" else cur.lowercase()}", url, now))
                }
            }
        }
        return out
    }
}

object Fmt {
    fun age(ms: Long?, now: Long = System.currentTimeMillis()): String {
        if (ms == null || ms <= 0) return ""
        val m = maxOf(0L, (now - ms) / 60000)
        return when {
            m < 1 -> "now"
            m < 60 -> "${m}m"
            m < 2880 -> "${m / 60}h ${(m % 60).toString().padStart(2, '0')}m"
            else -> "${m / 1440}d"
        }
    }

    fun countdown(seconds: Long): String =
        if (seconds >= 60) "${seconds / 60}m ${(seconds % 60).toString().padStart(2, '0')}s" else "${seconds}s"

    fun hours(h: Double): String = String.format(java.util.Locale.US, "%.1fh", h)
}
