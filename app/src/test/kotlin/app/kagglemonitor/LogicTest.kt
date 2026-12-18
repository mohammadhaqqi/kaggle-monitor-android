package app.kagglemonitor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LogicTest {
    private val hour = 3600_000L
    private val now = 1_800_000_000_000L

    private fun k(ref: String, status: String, hoursAgo: Long = 1) = Kernel(ref, ref, now - hoursAgo * hour, status)

    private fun tracker(known: Map<String, String> = mapOf("u/other" to "COMPLETE")) =
        Tracker().apply { this.known = known.toMutableMap() }

    private fun compare(t: Tracker, ks: List<Kernel>, marks: MutableMap<Int, Mark> = HashMap(), mask: Boolean = true) =
        t.compare(1, "someuser", mask, ks, marks, now)

    @Test fun staleQueueIsDetected() {
        assertTrue(Status.isStale(k("u/a", "QUEUED", 30), now))
        assertFalse(Status.isStale(k("u/a", "QUEUED", 3), now))
        assertFalse(Status.isStale(k("u/a", "RUNNING", 30), now))   // a running notebook is never "stuck"
    }

    @Test fun queuedIsNotRunningAndStuckQueueIsIgnored() {
        val c = Status.counts(
            listOf(k("u/1", "RUNNING", 30), k("u/2", "QUEUED", 3), k("u/3", "QUEUED", 30), k("u/4", "NEW_SCRIPT", 1), k("u/5", "COMPLETE", 1)),
            now,
        )
        assertEquals(1, c.first)
        assertEquals(2, c.second)
    }

    @Test fun firstCheckOnlySetsABaseline() {
        val t = Tracker()   // known == null: nothing was ever checked
        val marks = HashMap<Int, Mark>()
        assertTrue(compare(t, listOf(k("u/a", "RUNNING")), marks).isEmpty())
        assertNotNull(t.known)
        assertTrue(marks.isEmpty())
    }

    @Test fun freshQueueNotifiesQueued() {
        val ev = compare(tracker(), listOf(k("u/n1", "QUEUED", 1)))
        assertEquals(listOf("⏸ Queued: u/n1"), ev.map { it.title })
        assertEquals("queue", ev[0].kind)
    }

    @Test fun stuckQueueNotifiesNothing() {
        assertTrue(compare(tracker(), listOf(k("u/n2", "QUEUED", 30))).isEmpty())
    }

    @Test fun queueThenRunningNotifiesRunning() {
        val t = tracker(mapOf("u/n1" to "QUEUED"))
        val ev = compare(t, listOf(k("u/n1", "RUNNING", 1)))
        assertEquals(listOf("▶ Running: u/n1"), ev.map { it.title })
    }

    @Test fun runningThenCompleteGivesFinishedAndBlueMark() {
        val marks = HashMap<Int, Mark>()
        val ev = compare(tracker(mapOf("u/n1" to "RUNNING")), listOf(k("u/n1", "COMPLETE")), marks)
        assertEquals("✓ Finished: u/n1", ev[0].title)
        assertEquals("ok", marks[1]?.kind)
        assertEquals("https://www.kaggle.com/code/u/n1", ev[0].url)
    }

    @Test fun errorGivesRedMarkAndCancelGivesStop() {
        val marks = HashMap<Int, Mark>()
        val e1 = compare(tracker(mapOf("u/n3" to "RUNNING")), listOf(k("u/n3", "ERROR")), marks)
        assertEquals("✕ ERROR", marks[1]?.label)
        assertTrue(e1[0].title.startsWith("■ Stopped"))
        val e2 = compare(tracker(mapOf("u/n4" to "RUNNING")), listOf(k("u/n4", "CANCEL_ACKNOWLEDGED")), marks)
        assertEquals("■ STOP", marks[1]?.label)
        assertTrue(e2[0].body.endsWith("cancelled"))
    }

    @Test fun stuckQueueLaterCancelledNotifiesNothing() {
        val marks = HashMap<Int, Mark>()
        val ks = listOf(Kernel("u/n5", "n5", now - 30 * hour, "CANCEL_ACKNOWLEDGED"))
        assertTrue(compare(tracker(mapOf("u/n5" to "QUEUED")), ks, marks).isEmpty())
        assertNull(marks[1])
    }

    @Test fun notificationHidesTheNameWhenMasked() {
        val hidden = compare(tracker(mapOf("u/n1" to "RUNNING")), listOf(k("u/n1", "COMPLETE")), mask = true)
        assertEquals("Account 1 · complete", hidden[0].body)
        val shown = compare(tracker(mapOf("u/n1" to "RUNNING")), listOf(k("u/n1", "COMPLETE")), mask = false)
        assertEquals("Account 1 · someuser · complete", shown[0].body)
    }

    @Test fun startingAgainClearsTheOldMark() {
        val marks = hashMapOf(1 to Mark("ok", "✓ DONE", "old"))
        compare(tracker(mapOf("u/n6" to "COMPLETE")), listOf(k("u/n6", "RUNNING")), marks)
        assertNull(marks[1])
    }

    @Test fun unchangedStatusIsSilent() {
        assertTrue(compare(tracker(mapOf("u/n7" to "RUNNING")), listOf(k("u/n7", "RUNNING"))).isEmpty())
    }

    @Test fun formatting() {
        assertEquals("5m", Fmt.age(now - 5 * 60_000, now))
        assertEquals("2h 05m", Fmt.age(now - 125 * 60_000, now))
        assertEquals("3d", Fmt.age(now - 3 * 24 * hour, now))
        assertEquals("1m 05s", Fmt.countdown(65))
        assertEquals("30s", Fmt.countdown(30))
        assertEquals("22.8h", Fmt.hours(22.84))
    }
}
