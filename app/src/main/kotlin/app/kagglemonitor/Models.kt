package app.kagglemonitor

data class Quota(val used: Double, val total: Double) {
    val left: Double get() = maxOf(0.0, total - used)
}

/** One notebook with its status. [started] is the last run time in milliseconds. */
data class Kernel(val ref: String, val title: String, val started: Long?, val status: String)

data class AccData(
    val num: Int,
    val name: String = "",
    val gpu: Quota? = null,
    val tpu: Quota? = null,
    val refresh: Long? = null,
    val kernels: List<Kernel> = emptyList(),
    val error: String? = null,
    val checked: Long = 0L,
)

/** A finished / stopped mark on an account, kept until the account is tapped. kind: "ok" or "fail". */
data class Mark(val kind: String, val label: String, val title: String)

/** kind: "start", "queue", "ok" or "fail". */
data class Event(val kind: String, val title: String, val body: String, val url: String, val at: Long)

class AppSettings {
    var intervalMin = 5          // how often the ticked accounts are checked
    var gapSec = 3               // pause between two accounts
    var mask = true              // names hidden until revealed
    var notify = true
    var background = true        // keep checking with the screen off (foreground service)
    var exact = true             // keep the CPU awake so the timing stays exact (uses more battery)
    var boot = false             // start again after the phone restarts
    val unticked = mutableSetOf<Int>()
    val labels = mutableMapOf<Int, String>()
}

data class RowState(val kind: String, val label: String, val tint: Int?)

data class Summary(val running: Int, val queued: Int, val done: Int, val failed: Int, val gpuLeft: Double)
