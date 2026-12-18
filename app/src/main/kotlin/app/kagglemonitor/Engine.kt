package app.kagglemonitor

import android.content.Context
import android.content.Intent
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The same logic as the Windows app: only ticked accounts are checked, one after another with a pause
 * between two accounts; running notebooks are re-checked every 2 minutes; marks and notifications when a
 * notebook starts, is queued, finishes or stops. One instance lives in the process, shared by the screens
 * and the background service.
 */
object Engine {
    private const val QUICK_MS = 120_000L

    private lateinit var ctx: Context
    private lateinit var store: Store
    private val lock = Any()

    var settings = AppSettings()
        private set
    private var nums: List<Int> = emptyList()
    private val data = HashMap<Int, AccData>()
    private val marks = HashMap<Int, Mark>()
    private val events = ArrayList<Event>()
    private val tracker = Tracker()

    @Volatile var lastFull = 0L
        private set
    @Volatile private var nextFull = 0L
    @Volatile private var nextAt = 0L
    @Volatile private var progressI = -1
    @Volatile private var progressTotal = 0
    @Volatile private var busy = false
    @Volatile private var wake = false
    @Volatile private var stopFlag = false
    private var lastQuick = 0L
    private var thread: Thread? = null
    private val listeners = CopyOnWriteArrayList<Runnable>()

    fun init(c: Context) {
        synchronized(lock) {
            if (::ctx.isInitialized) return
            ctx = c.applicationContext
            store = Store(ctx)
            Notifier.channels(ctx)
            settings = store.loadSettings()
            nums = store.accounts()
            data.putAll(store.loadData())
            marks.putAll(store.loadMarks())
            events.addAll(store.loadEvents())
            tracker.known = store.loadKnown()
            lastFull = store.lastFull()
        }
    }

    fun start() {
        synchronized(lock) {
            if (thread?.isAlive == true) return
            stopFlag = false
            thread = Thread({ loop() }, "km-loop").apply {
                isDaemon = true
                start()
            }
        }
    }

    fun addListener(r: Runnable) { listeners.add(r) }
    fun removeListener(r: Runnable) { listeners.remove(r) }
    private fun changed() { for (l in listeners) l.run() }

    // ------------------------------------------------------------------ reading state (screens)
    fun accounts(): List<Int> = synchronized(lock) { nums }
    fun data(n: Int): AccData? = synchronized(lock) { data[n] }
    fun mark(n: Int): Mark? = synchronized(lock) { marks[n] }
    fun recentEvents(): List<Event> = synchronized(lock) { events.toList() }
    fun isTicked(n: Int): Boolean = synchronized(lock) { n !in settings.unticked }
    fun tickedNums(): List<Int> = synchronized(lock) { nums.filter { it !in settings.unticked } }
    fun isBusy(): Boolean = busy

    fun nameOf(n: Int): String = synchronized(lock) {
        settings.labels[n]?.takeIf { it.isNotEmpty() } ?: data[n]?.name?.takeIf { it.isNotEmpty() } ?: "Account $n"
    }

    /** Row state: running (green), queued (orange), finished (blue) or stopped (red); the last two stay until tapped. */
    fun stateOf(n: Int): RowState = synchronized(lock) {
        if (n in settings.unticked) return RowState("off", "", null)
        val c = Status.counts(data[n]?.kernels ?: emptyList(), System.currentTimeMillis())
        if (c.first > 0) {
            return RowState("run", (if (c.first > 1) "▶ ${c.first} RUN" else "▶ RUN") + (if (c.second > 0) " +${c.second}Q" else ""), Palette.RUN)
        }
        if (c.second > 0) return RowState("queue", if (c.second > 1) "⏸ ${c.second} QUEUE" else "⏸ QUEUE", Palette.QUEUE)
        val m = marks[n] ?: return RowState("idle", "", null)
        RowState(m.kind, m.label, if (m.kind == "ok") Palette.DONE else Palette.FAIL)
    }

    fun summary(): Summary = synchronized(lock) {
        var r = 0
        var q = 0
        var done = 0
        var fail = 0
        var gpu = 0.0
        val now = System.currentTimeMillis()
        for (n in nums) {
            if (n in settings.unticked) continue
            data[n]?.let {
                val c = Status.counts(it.kernels, now)
                r += c.first
                q += c.second
                gpu += it.gpu?.left ?: 0.0
            }
            marks[n]?.let { if (it.kind == "ok") done++ else fail++ }
        }
        Summary(r, q, done, fail, gpu)
    }

    fun statusText(now: Long): String {
        if (accounts().isEmpty()) return "No accounts yet · tap the person icon"
        if (tickedNums().isEmpty()) return "No accounts ticked"
        if (progressI >= 0) {
            return if (nextAt > 0) {
                "${progressI + 1}/$progressTotal · next in " + Fmt.countdown(maxOf(0L, (nextAt - now) / 1000))
            } else {
                "checking ${progressI + 1}/$progressTotal"
            }
        }
        if (lastFull <= 0) return "starting…"
        val a = Fmt.age(lastFull, now)
        return (if (a == "now") "checked just now" else "checked $a ago") +
            " · next in " + Fmt.countdown(maxOf(0L, (nextFull - now) / 1000))
    }

    fun serviceText(): String {
        val s = summary()
        val t = tickedNums().size
        return "Checking $t account${if (t == 1) "" else "s"} every ${settings.intervalMin} min" +
            (if (s.running > 0) " · ▶ ${s.running} running" else "") +
            (if (s.queued > 0) " · ⏸ ${s.queued} queued" else "")
    }

    // ------------------------------------------------------------------ the loop
    private fun nap(ms: Long) {
        var left = ms
        while (left > 0 && !wake && !stopFlag) {
            Thread.sleep(minOf(left, 500L))
            left -= 500L
        }
    }

    private fun loop() {
        while (!stopFlag) {
            try {
                val now = System.currentTimeMillis()
                if (!busy && now >= nextFull) fullRound()
                else if (!busy && now - lastQuick >= QUICK_MS) quickCheck()
            } catch (e: Throwable) {
                busy = false
            }
            nap(2000)
            wake = false
        }
    }

    /** Ticked accounts one after another, with a pause between two accounts. */
    private fun fullRound() {
        val list = tickedNums()
        nextFull = System.currentTimeMillis() + settings.intervalMin * 60_000L
        if (list.isEmpty()) return
        busy = true
        try {
            var done = 0
            for (n in list) {
                if (stopFlag) break
                if (!isTicked(n) || n !in accounts()) continue   // unticked or removed while this round runs
                if (done > 0) pause(settings.gapSec)
                if (!isTicked(n)) continue
                progressI = list.indexOf(n)
                progressTotal = list.size
                checkOne(n)
                done++
            }
            if (done > 0) {
                lastFull = System.currentTimeMillis()
                synchronized(lock) { persistLocked() }
            }
        } finally {
            busy = false
            progressI = -1
            nextAt = 0
            nextFull = System.currentTimeMillis() + settings.intervalMin * 60_000L
            changed()
        }
    }

    /** Wait between two accounts. A long pause still re-checks running notebooks every 2 minutes. */
    private fun pause(seconds: Int) {
        if (seconds <= 0) return
        val end = System.currentTimeMillis() + seconds * 1000L
        nextAt = end
        wake = false
        var lastQ = System.currentTimeMillis()
        while (System.currentTimeMillis() < end && !stopFlag && !wake) {
            nap(1000)
            if (System.currentTimeMillis() - lastQ >= QUICK_MS && end - System.currentTimeMillis() > 10_000) {
                quickCheck()
                lastQ = System.currentTimeMillis()
            }
        }
        nextAt = 0
    }

    /** Status of the notebooks that were running or queued, so a stop is noticed within about 2 minutes. */
    private fun quickCheck() {
        lastQuick = System.currentTimeMillis()
        for (n in tickedNums()) {
            val now = System.currentTimeMillis()
            val live = (data(n)?.kernels ?: emptyList()).filter { it.status in Status.ACTIVE && !Status.isStale(it, now) }
            if (live.isEmpty()) continue
            val token = store.token(n) ?: continue
            val st = KaggleApi.statuses(token, live.map { it.ref })
            var evs: List<Event> = emptyList()
            synchronized(lock) {
                val d = data[n] ?: return@synchronized
                val updated = d.kernels.map { k -> st[k.ref]?.takeIf { it != "UNKNOWN" }?.let { k.copy(status = it) } ?: k }
                data[n] = d.copy(kernels = updated)
                evs = tracker.compare(n, d.name, settings.mask, updated, marks, System.currentTimeMillis())
                events.addAll(evs)
                persistLocked()
            }
            postAll(evs)
        }
        changed()
    }

    /** Blocking: call from a background thread. */
    fun checkOne(num: Int) {
        val token = store.token(num)
        val label = synchronized(lock) { settings.labels[num] ?: "" }
        val res = if (token == null) {
            AccData(num, label, error = "Token not found. Replace it from Accounts.", checked = System.currentTimeMillis())
        } else {
            KaggleApi.checkAccount(num, label, token)
        }
        apply(res)
    }

    private fun apply(res: AccData) {
        var evs: List<Event> = emptyList()
        synchronized(lock) {
            if (res.num !in nums) return
            val old = data[res.num]
            if (res.error != null && res.kernels.isEmpty() && old != null && old.kernels.isNotEmpty()) {
                data[res.num] = res.copy(kernels = old.kernels)   // a failed check keeps what we knew, without notifying
            } else {
                data[res.num] = res
                if (res.num !in settings.unticked) {
                    evs = tracker.compare(res.num, res.name, settings.mask, res.kernels, marks, System.currentTimeMillis())
                }
            }
            events.addAll(evs)
            persistLocked()
        }
        postAll(evs)
        changed()
    }

    private fun postAll(evs: List<Event>) {
        if (!settings.notify) return
        for (e in evs) Notifier.post(ctx, e)
    }

    private fun persistLocked() {
        store.saveData(data, lastFull)
        store.saveMarks(marks, events)
        store.saveKnown(tracker.known)
    }

    // ------------------------------------------------------------------ actions
    fun checkNow() {
        nextFull = 0
        wake = true
    }

    fun setTick(num: Int, on: Boolean) {
        var check = false
        synchronized(lock) {
            val had = num !in settings.unticked
            if (on) settings.unticked.remove(num) else settings.unticked.add(num)
            if (on && !had) check = true   // a newly ticked account is checked at once
            if (!on) {
                marks.remove(num)
                for (k in data[num]?.kernels ?: emptyList()) tracker.known?.remove(k.ref)   // ticking it again starts fresh
            }
            store.saveSettings(settings)
            persistLocked()
        }
        changed()
        if (check) Thread { checkOne(num) }.start()
        syncService(ctx)
    }

    fun saveSettings() {
        synchronized(lock) { store.saveSettings(settings) }
        changed()
        syncService(ctx)
    }

    fun ack(n: Int) {
        synchronized(lock) {
            if (marks.remove(n) != null) persistLocked()
        }
        changed()
    }

    fun clearMarks() {
        synchronized(lock) {
            marks.clear()
            events.clear()
            persistLocked()
        }
        changed()
    }

    fun dismissEvent(ev: Event) {
        synchronized(lock) {
            events.remove(ev)
            persistLocked()
        }
        changed()
    }

    fun cleanToken(s: String): String {
        val raw = s.trim()
        if (raw.startsWith("{")) {
            try {
                val k = org.json.JSONObject(raw).optString("key")
                if (k.isNotEmpty()) return k.trim()
            } catch (e: Exception) {
            }
        }
        return raw.filter { !it.isWhitespace() }
    }

    /** Blocking. Checks the token with Kaggle first and saves it only if it works. Returns an error message or null. */
    fun addAccount(num: Int?, rawToken: String, label: String): String? {
        val token = cleanToken(rawToken)
        if (token.length < 20) return "Paste the whole token first."
        val n = num ?: synchronized(lock) { (1..99).firstOrNull { it !in nums } } ?: return "No free account number."
        if (n < 1 || n > 99) return "The account number must be between 1 and 99."
        KaggleApi.validate(token)?.let { return "Not saved: $it" }
        synchronized(lock) {
            store.saveToken(n, token)
            if (n !in nums) {
                nums = (nums + n).sorted()
                store.saveAccounts(nums)
            }
            if (label.isBlank()) settings.labels.remove(n) else settings.labels[n] = label.trim()
            settings.unticked.remove(n)
            data.remove(n)
            marks.remove(n)
            store.saveSettings(settings)
            persistLocked()
        }
        changed()
        Thread { checkOne(n) }.start()
        syncService(ctx)
        return null
    }

    fun removeAccounts(list: List<Int>) {
        synchronized(lock) {
            for (n in list) {
                for (k in data[n]?.kernels ?: emptyList()) tracker.known?.remove(k.ref)
                store.removeToken(n)
                data.remove(n)
                marks.remove(n)
                settings.labels.remove(n)
                settings.unticked.remove(n)
            }
            nums = nums.filter { it !in list }
            store.saveAccounts(nums)
            store.saveSettings(settings)
            persistLocked()
        }
        changed()
        syncService(ctx)
    }

    /** Starts or stops the background service: it runs while some account is ticked and background checks are on. */
    fun syncService(c: Context) {
        val want = settings.background && tickedNums().isNotEmpty()
        val i = Intent(c, MonitorService::class.java)
        try {
            if (want) c.startForegroundService(i) else c.stopService(i)
        } catch (e: Exception) {
            // starting a foreground service is refused while the app is in the background on some phones
        }
    }
}
