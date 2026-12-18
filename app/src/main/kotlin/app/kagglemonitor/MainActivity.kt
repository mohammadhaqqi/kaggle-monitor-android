package app.kagglemonitor

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** A thin rounded bar: the GPU hours left. */
class BarView(c: Context) : View(c) {
    var frac = 0f
    var color = Palette.KAGGLE
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(canvas: Canvas) {
        val r = height / 2f
        p.color = Palette.TRACK
        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, p)
        p.color = color
        canvas.drawRoundRect(0f, 0f, width * frac.coerceIn(0f, 1f), height.toFloat(), r, r, p)
    }
}

class MainActivity : Activity() {
    private lateinit var statusView: TextView
    private lateinit var content: LinearLayout
    private lateinit var scroll: ScrollView
    private var detail: Int? = null
    private var revealUntil = 0L
    private var keepScroll = true

    private val ui = Handler(Looper.getMainLooper())
    private val listener = Runnable { ui.post { render() } }
    private val ticker = object : Runnable {
        override fun run() {
            statusView.text = Engine.statusText(System.currentTimeMillis())
            ui.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Engine.init(this)
        window.statusBarColor = Palette.BG
        window.navigationBarColor = Palette.BG
        buildFrame()
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        Engine.start()
        Engine.syncService(this)
        if (Engine.accounts().isEmpty()) showAccountsMenu()
    }

    override fun onStart() {
        super.onStart()
        Engine.addListener(listener)
        render()
        ui.post(ticker)
    }

    override fun onStop() {
        Engine.removeListener(listener)
        ui.removeCallbacks(ticker)
        super.onStop()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (detail != null) {
            detail = null
            keepScroll = false
            render()
        } else {
            super.onBackPressed()
        }
    }

    // ------------------------------------------------------------------ small helpers
    private val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    private val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

    private fun label(t: String, size: Float, color: Int, bold: Boolean = false, mono: Boolean = false): TextView =
        TextView(this).apply {
            text = t
            textSize = size
            setTextColor(color)
            if (mono) typeface = Typeface.create(Typeface.MONOSPACE, if (bold) Typeface.BOLD else Typeface.NORMAL)
            else if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun bg(color: Int, radius: Int = 12, stroke: Int? = null): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        if (stroke != null) setStroke(dp(1), stroke)
    }

    private fun mix(a: Int, b: Int, t: Float): Int = Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt(),
    )

    private fun lp(w: Int, h: Int, weight: Float = 0f, top: Int = 0, bottom: Int = 0): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(w, h, weight).apply { setMargins(0, dp(top), 0, dp(bottom)) }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    private fun dialog(): AlertDialog.Builder = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)

    private fun namesHidden(): Boolean = Engine.settings.mask && System.currentTimeMillis() > revealUntil
    private fun maskName(s: String): String = "•".repeat(s.length.coerceIn(4, 12))
    private fun shownName(n: Int): String = Engine.nameOf(n).let { if (namesHidden()) maskName(it) else it }

    private fun gapLabel(s: Int): String = when {
        s == 0 -> "none"
        s < 60 -> "$s s"
        else -> "${s / 60} min"
    }

    // ------------------------------------------------------------------ frame
    private fun buildFrame() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.BG)
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(8), dp(8))
        }
        val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titles.addView(label("KAGGLE", 20f, Palette.KAGGLE, bold = true))
        statusView = label("", 12f, Palette.MUTED)
        titles.addView(statusView)
        head.addView(titles, lp(0, WRAP, 1f))
        val buttons: List<Pair<Int, () -> Unit>> = listOf(
            R.drawable.ic_eye to { reveal() },
            R.drawable.ic_person to { showAccountsMenu() },
            R.drawable.ic_refresh to { Engine.checkNow(); toast("Checking now") },
            R.drawable.ic_settings to { showSettingsMenu() },
        )
        for ((icon, action) in buttons) {
            head.addView(ImageView(this).apply {
                setImageResource(icon)
                setColorFilter(Palette.KAGGLE)   // the icons are white shapes, tinted Kaggle blue
                setPadding(dp(11), dp(11), dp(11), dp(11))
                setOnClickListener { action() }
            }, LinearLayout.LayoutParams(dp(48), dp(48)))
        }
        scroll = ScrollView(this)
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(4), dp(12), dp(28))
        }
        scroll.addView(content)
        root.addView(head, lp(MATCH, WRAP))
        root.addView(scroll, lp(MATCH, 0, 1f))
        setContentView(root)
    }

    private fun reveal() {
        revealUntil = System.currentTimeMillis() + 5000
        render()
        ui.postDelayed({ render() }, 5200)
    }

    private fun render() {
        val y = if (keepScroll) scroll.scrollY else 0
        keepScroll = true
        content.removeAllViews()
        val d = detail
        if (d != null && d in Engine.accounts()) {
            renderDetail(d)
        } else {
            detail = null
            renderList()
        }
        scroll.post { scroll.scrollTo(0, y) }
        statusView.text = Engine.statusText(System.currentTimeMillis())
    }

    private fun add(v: View, top: Int = 6) = content.addView(v, lp(MATCH, WRAP, top = top))

    // ------------------------------------------------------------------ the list
    private fun renderList() {
        val s = Engine.summary()
        val border = if (s.failed > 0) Palette.FAIL else if (s.done > 0) Palette.DONE else null
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = bg(Palette.CARD, 12, border)
        }
        val line = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        if (s.running > 0) line.addView(label("▶ ${s.running} running", 16f, Palette.RUN, true))
        else if (s.queued == 0) line.addView(label("Nothing running", 16f, Palette.MUTED, true))
        if (s.queued > 0) line.addView(label("  ⏸ ${s.queued} queued", 16f, Palette.QUEUE, true))
        if (s.done > 0) line.addView(label("  ✓${s.done}", 16f, Palette.DONE, true))
        if (s.failed > 0) line.addView(label("  ✕${s.failed}", 16f, Palette.FAIL, true))
        line.addView(View(this), lp(0, 1, 1f))
        line.addView(label("GPU ${Fmt.hours(s.gpuLeft)}", 15f, Palette.TEXT, bold = true, mono = true))
        card.addView(line)
        add(card, 4)

        // recent events stay until tapped
        for (ev in Engine.recentEvents().takeLast(3).reversed()) {
            val c = when (ev.kind) {
                "start" -> Palette.RUN
                "queue" -> Palette.QUEUE
                "ok" -> Palette.DONE
                else -> Palette.FAIL
            }
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(10), dp(14), dp(10))
                background = bg(mix(Palette.CARD, c, 0.18f))
                setOnClickListener { Engine.dismissEvent(ev) }
            }
            box.addView(label(ev.title, 14f, c, true))
            box.addView(label("${ev.body} · ${Fmt.age(ev.at)} ago · tap to hide", 11f, Palette.MUTED))
            add(box)
        }

        val nums = Engine.accounts()
        if (nums.isEmpty()) {
            val empty = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(14), dp(24), dp(14), dp(24))
            }
            empty.addView(label("No accounts yet", 16f, Palette.MUTED))
            empty.addView(Button(this).apply {
                text = "Add account"
                setOnClickListener { showAddToken(null) }
            })
            add(empty)
        }
        for (n in nums) add(accountRow(n))
        add(label("Tick the accounts to check. Only ticked accounts are checked, every ${Engine.settings.intervalMin} min.", 11f, Palette.MUTED), 12)
    }

    private fun accountRow(n: Int): View {
        val d = Engine.data(n)
        val st = Engine.stateOf(n)
        val off = !Engine.isTicked(n)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), dp(6), dp(12), dp(6))
            background = bg(st.tint?.let { mix(Palette.CARD, it, 0.18f) } ?: Palette.CARD)
            alpha = if (off) 0.5f else 1f
            setOnClickListener {
                Engine.ack(n)
                detail = n
                keepScroll = false
                render()
            }
        }
        // the tick box: include the account in the periodic checks or leave it out
        row.addView(label(if (off) "☐" else "☑", 26f, if (off) Palette.MUTED else Palette.KAGGLE).apply {
            setPadding(dp(12), dp(6), dp(8), dp(6))
            setOnClickListener { Engine.setTick(n, off) }
        })
        val tint = st.tint
        val mid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        mid.addView(label("$n   ${shownName(n)}", 15f, tint ?: if (off) Palette.MUTED else Palette.TEXT, bold = tint != null))
        val g = d?.gpu
        val sub = when {
            g != null -> "GPU ${Fmt.hours(g.left)} of ${g.total.toInt()}h"
            d?.error != null -> d.error
            else -> "…"
        }
        mid.addView(label(if (off) "not checked · $sub" else sub, 11f, if (d?.error != null && g == null && !off) Palette.FAIL else Palette.MUTED))
        row.addView(mid, lp(0, WRAP, 1f))
        val right = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
        }
        if (st.label.isNotEmpty()) right.addView(label(st.label, 11f, tint ?: Palette.MUTED, bold = true, mono = true))
        if (g != null) {
            right.addView(label(Fmt.hours(g.left), 14f, Palette.TEXT, bold = true, mono = true))
            right.addView(BarView(this).apply {
                frac = if (g.total > 0) (g.left / g.total).toFloat() else 0f
                color = if (g.left < 2) Palette.FAIL else if (g.left < 6) Palette.WARN else Palette.KAGGLE
            }, lp(dp(46), dp(4), top = 3))
        }
        row.addView(right, lp(WRAP, WRAP))
        return row
    }

    // ------------------------------------------------------------------ one account
    private fun renderDetail(n: Int) {
        val d = Engine.data(n)
        val back = label("‹ Back", 15f, Palette.KAGGLE, true).apply {
            setPadding(dp(4), dp(10), dp(12), dp(10))
            setOnClickListener {
                detail = null
                keepScroll = false
                render()
            }
        }
        add(back, 0)
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = bg(Palette.CARD)
        }
        head.addView(label("Account $n", 18f, Palette.TEXT, true))
        head.addView(label(shownName(n), 13f, Palette.MUTED).apply { setOnClickListener { reveal() } })
        for ((name, q) in listOf("GPU" to d?.gpu, "TPU" to d?.tpu)) {
            if (q == null) continue
            val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            line.addView(label(name, 14f, if (name == "GPU") Palette.KAGGLE else Palette.TPU, bold = true, mono = true), lp(dp(48), WRAP))
            line.addView(label("${Fmt.hours(q.left)} of ${q.total.toInt()}h left · used ${Fmt.hours(q.used)}", 13f, Palette.MUTED))
            head.addView(line, lp(MATCH, WRAP, top = 8))
            head.addView(BarView(this).apply {
                frac = if (q.total > 0) (q.used / q.total).toFloat() else 0f
                color = if (name == "GPU") (if (q.left < 2) Palette.FAIL else if (q.left < 6) Palette.WARN else Palette.KAGGLE) else Palette.TPU
            }, lp(MATCH, dp(5), top = 4))
        }
        d?.refresh?.let {
            head.addView(label("Quota renews " + SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()).format(Date(it)), 12f, Palette.MUTED), lp(MATCH, WRAP, top = 8))
        }
        d?.error?.let { head.addView(label(it, 12f, Palette.FAIL), lp(MATCH, WRAP, top = 8)) }
        add(head, 0)

        val off = !Engine.isTicked(n)
        add(label(if (off) "☐  Not checked (tap to check periodically)" else "☑  Checked periodically (tap to stop)", 14f,
            if (off) Palette.MUTED else Palette.KAGGLE, true).apply {
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = bg(Palette.CARD)
            setOnClickListener { Engine.setTick(n, off) }
        })
        add(Button(this).apply {
            text = "Check this account now"
            setOnClickListener {
                Thread { Engine.checkOne(n) }.start()
                toast("Checking account $n")
            }
        })

        val now = System.currentTimeMillis()
        add(label("LAST NOTEBOOKS", 11f, Palette.MUTED, true), 14)
        val kernels = d?.kernels ?: emptyList()
        if (kernels.isEmpty()) add(label("No notebooks", 13f, Palette.MUTED))
        for (k in kernels) {
            val stuck = Status.isStale(k, now)
            val color = if (stuck) Palette.MUTED else when (k.status) {
                "RUNNING" -> Palette.RUN
                "QUEUED", "NEW_SCRIPT" -> Palette.QUEUE
                "COMPLETE" -> Palette.DONE
                "ERROR" -> Palette.FAIL
                else -> Palette.MUTED
            }
            val name = when (k.status) {
                "CANCEL_ACKNOWLEDGED" -> "CANCELLED"
                "CANCEL_REQUESTED" -> "CANCELLING"
                "OLD" -> "DONE"
                else -> k.status
            }
            val a = Fmt.age(k.started, now)
            val whenText = when {
                k.status in Status.RUNNING -> "running $a"
                stuck -> "stuck >1 day"
                k.status in Status.QUEUED -> "queued $a"
                else -> "$a ago"
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = bg(Palette.CARD)
                setOnClickListener { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.kaggle.com/code/${k.ref}"))) }
            }
            row.addView(label(name, 11f, color, bold = true, mono = true), lp(dp(92), WRAP))
            val mid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            mid.addView(label(k.title, 14f, Palette.TEXT).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
            mid.addView(label(whenText, 11f, Palette.MUTED))
            row.addView(mid, lp(0, WRAP, 1f))
            add(row)
        }
    }

    // ------------------------------------------------------------------ menus
    private fun showSettingsMenu() {
        val s = Engine.settings
        fun onOff(b: Boolean) = if (b) "on" else "off"
        val items = arrayOf(
            "Check every: ${s.intervalMin} min",
            "Pause between accounts: ${gapLabel(s.gapSec)}",
            "Hide names: ${onOff(s.mask)}",
            "Notifications: ${onOff(s.notify)}",
            "Keep checking with the screen off: ${onOff(s.background)}",
            "Keep the phone awake for exact timing: ${onOff(s.exact)}",
            "Start again after the phone restarts: ${onOff(s.boot)}",
            "Allow in background (battery)…",
            "Clear finished / stopped marks",
        )
        dialog().setTitle("Settings").setItems(items) { _, which ->
            when (which) {
                0 -> choose("Check every", listOf(5, 10, 15, 30, 60), { "$it minutes" }) { s.intervalMin = it; Engine.checkNow() }
                1 -> choose("Pause between accounts", listOf(0, 3, 30, 60, 120, 300, 600), { gapLabel(it) }) { s.gapSec = it }
                2 -> { s.mask = !s.mask; Engine.saveSettings() }
                3 -> { s.notify = !s.notify; Engine.saveSettings() }
                4 -> { s.background = !s.background; Engine.saveSettings() }
                5 -> { s.exact = !s.exact; Engine.saveSettings() }
                6 -> { s.boot = !s.boot; Engine.saveSettings() }
                7 -> askBattery()
                8 -> Engine.clearMarks()
            }
        }.show()
    }

    private fun <T> choose(title: String, options: List<T>, text: (T) -> String, apply: (T) -> Unit) {
        dialog().setTitle(title).setItems(options.map(text).toTypedArray()) { _, i ->
            apply(options[i])
            Engine.saveSettings()
        }.show()
    }

    private fun askBattery() {
        val pm = getSystemService(PowerManager::class.java)
        if (pm.isIgnoringBatteryOptimizations(packageName)) {
            toast("Already allowed")
            return
        }
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        } catch (e: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    private fun showAccountsMenu() {
        val bad = Engine.accounts().filter { n -> Engine.data(n)?.let { it.error != null && it.gpu == null } == true }
        val items = arrayOf("Add or replace a token…", "Remove an account…", "Remove all not working (${bad.size})…")
        dialog().setTitle("Accounts").setItems(items) { _, which ->
            when (which) {
                0 -> showAddToken(null)
                1 -> removeOne()
                2 -> if (bad.isEmpty()) toast("Every account is working") else confirmRemove(bad)
            }
        }.show()
    }

    private fun removeOne() {
        val nums = Engine.accounts()
        if (nums.isEmpty()) return
        dialog().setTitle("Remove an account").setItems(nums.map { "$it · ${shownName(it)}" }.toTypedArray()) { _, i ->
            confirmRemove(listOf(nums[i]))
        }.show()
    }

    private fun confirmRemove(list: List<Int>) {
        dialog().setTitle(if (list.size > 1) "Remove ${list.size} accounts?" else "Remove account ${list[0]}?")
            .setMessage("The saved token is deleted from this phone. You can add the account again with a token.")
            .setPositiveButton("Remove") { _, _ ->
                Engine.removeAccounts(list)
                toast("Removed")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Paste a token. It is checked with Kaggle before it is saved. */
    private fun showAddToken(replace: Int?) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        box.addView(label("On kaggle.com sign in to the account, open Settings → API and tap “Generate New Token”. Copy it and paste it here.", 13f, Palette.MUTED))
        val num = EditText(this).apply {
            hint = "Account number (empty = new account)"
            inputType = InputType.TYPE_CLASS_NUMBER
            if (replace != null) setText(replace.toString())
        }
        val token = EditText(this).apply {
            hint = "Token"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val name = EditText(this).apply {
            hint = "Name (optional)"
            inputType = InputType.TYPE_CLASS_TEXT
        }
        val msg = label("", 12f, Palette.MUTED)
        box.addView(num)
        box.addView(token)
        box.addView(name)
        box.addView(msg, lp(MATCH, WRAP, top = 8))
        val d = dialog().setTitle("Add or replace a token").setView(box)
            .setPositiveButton("Check and save", null).setNegativeButton("Cancel", null).create()
        d.show()
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { v ->
            val b = v as Button
            b.isEnabled = false
            msg.text = "Checking the token with Kaggle…"
            msg.setTextColor(Palette.MUTED)
            val n = num.text.toString().trim().toIntOrNull()
            val tok = token.text.toString()
            val nm = name.text.toString()
            Thread {
                val err = Engine.addAccount(n, tok, nm)
                runOnUiThread {
                    if (err == null) {
                        d.dismiss()
                        toast("Saved")
                    } else {
                        msg.text = err
                        msg.setTextColor(Palette.FAIL)
                        b.isEnabled = true
                    }
                }
            }.start()
        }
    }
}
