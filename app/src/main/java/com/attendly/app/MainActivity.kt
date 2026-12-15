package com.attendly.app

import android.Manifest
import android.app.DatePickerDialog
import android.app.Dialog
import android.app.TimePickerDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.AlphaAnimation
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import java.time.*
import java.time.format.DateTimeFormatter

class MainActivity : AppCompatActivity() {

    private lateinit var db: Db
    private lateinit var flipper: ViewFlipper
    private val tabs = ArrayList<TextView>()
    private val titles = arrayOf("Attendance", "Backlog", "Calendar", "Exams", "Notes")
    private val tabNames = arrayOf("Attend", "Backlog", "Calendar", "Exams", "Notes")
    private var month = YearMonth.now()
    private var pendingSubject = ""
    private val ui = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() { renderEvents(); ui.postDelayed(this, 30_000) }
    }
    // cumulative classes attended -> badge
    private val achievements = listOf(
        Pair(1, "First Step"), Pair(10, "Consistent"), Pair(25, "Dedicated"), Pair(50, "Iron Streak"), Pair(100, "Scholar")
    )

    // ------------------------------------------------------------ lifecycle
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        setContentView(R.layout.activity_main)
        db = Db(this)
        flipper = findViewById(R.id.flipper)
        flipper.inAnimation = AlphaAnimation(0f, 1f).apply { duration = 220 }
        flipper.outAnimation = AlphaAnimation(1f, 0f).apply { duration = 120 }
        listOf(R.id.tab0, R.id.tab1, R.id.tab2, R.id.tab3, R.id.tab4).forEachIndexed { i, id ->
            val tv = findViewById<TextView>(id)
            tabs.add(tv); tv.text = tabNames[i]; tv.setOnClickListener { setTab(i) }
        }
        findViewById<View>(R.id.tvProfile).setOnClickListener { profileSheet() }
        findViewById<View>(R.id.btnPrev).setOnClickListener { month = month.minusMonths(1); renderCalendar() }
        findViewById<View>(R.id.btnNext).setOnClickListener { month = month.plusMonths(1); renderCalendar() }
        findViewById<View>(R.id.btnAddEvent).setOnClickListener { eventDialog() }
        Scheduler.scheduleAll(this)
        setTab(0)
        val fromNotification = intent.getStringExtra("open") != null
        if (b == null && !fromNotification) runSplash()
        else { findViewById<View>(R.id.splash).visibility = View.GONE; firstRun() }
        handleIntent(intent)
    }

    private fun runSplash() {
        val splash = findViewById<View>(R.id.splash)
        val content = findViewById<View>(R.id.content)
        val id = resources.getIdentifier("ic_planick_logo", "drawable", packageName)
        findViewById<ImageView>(R.id.splashLogo).setImageResource(if (id != 0) id else R.drawable.ic_launcher)
        content.alpha = 0f; content.translationY = dp(20).toFloat()
        ui.postDelayed({
            content.animate().alpha(1f).translationY(0f).setDuration(380).start()
            splash.animate().alpha(0f).setDuration(380).withEndAction { splash.visibility = View.GONE; firstRun() }.start()
        }, 1000)
    }

    private fun firstRun() {
        val sp = P.sp(this)
        if (!sp.getBoolean("asked", false)) { sp.edit().putBoolean("asked", true).apply(); askPerms(0) }
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); setIntent(i); handleIntent(i) }

    override fun onResume() {
        super.onResume()
        Scheduler.scheduleAll(this)
        refresh()
        ui.postDelayed(tick, 30_000)
    }

    override fun onPause() { super.onPause(); ui.removeCallbacks(tick) }

    private fun handleIntent(i: Intent?) {
        when (i?.getStringExtra("open")) {
            "checklist" -> { setTab(0); showChecklist() }
            "issues" -> setTab(1)
            "events" -> { setTab(3); eventDialog() }
            "dash" -> setTab(0)
        }
        i?.removeExtra("open")
    }

    private fun setTab(i: Int) {
        flipper.displayedChild = i
        t(R.id.tvHeader).text = titles[i].uppercase()
        tabs.forEachIndexed { k, tv ->
            tv.setTextColor(col(if (k == i) R.color.accent else R.color.muted))
            tv.typeface = Typeface.create("sans-serif-medium", if (k == i) Typeface.BOLD else Typeface.NORMAL)
        }
        refresh()
    }

    private fun refresh() { renderDash(); renderIssues(); renderCalendar(); renderEvents(); renderNotes(); renderProfileBadge() }

    // shortcuts
    private fun t(id: Int) = findViewById<TextView>(id)
    private fun ll(id: Int) = findViewById<LinearLayout>(id)
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    private fun lp0() = LinearLayout.LayoutParams(0, WRAP, 1f)
    private fun has(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    private fun LinearLayout.addTop(v: View) = addView(v, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(10) })
    private fun confirm(msg: String, ok: () -> Unit) {
        AlertDialog.Builder(this).setMessage(msg).setPositiveButton("Yes") { _, _ -> ok() }.setNegativeButton("No", null).show()
    }

    /** Bottom sheet with slide-up transition (plain Dialog, no libraries). */
    private fun sheet(title: String, build: (LinearLayout, Dialog) -> Unit) {
        val d = Dialog(this, R.style.SheetTheme)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_sheet)
            setPadding(dp(20), dp(16), dp(20), dp(20))
        }
        root.addView(micro(title))
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(8), 0, 0) }
        root.addView(ScrollView(this).apply { addView(body) }, LinearLayout.LayoutParams(MATCH, WRAP))
        build(body, d)
        d.setContentView(root)
        d.window?.apply {
            setLayout(MATCH, WRAP)
            setGravity(Gravity.BOTTOM)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        d.show()
    }

    // ------------------------------------------------------------ permissions
    private fun askPerms(step: Int) {
        when (step) {
            0 -> {
                val need = ArrayList<String>()
                if (!has(Manifest.permission.ACCESS_FINE_LOCATION)) {
                    need.add(Manifest.permission.ACCESS_FINE_LOCATION); need.add(Manifest.permission.ACCESS_COARSE_LOCATION)
                }
                if (Build.VERSION.SDK_INT >= 33 && !has(Manifest.permission.POST_NOTIFICATIONS)) need.add(Manifest.permission.POST_NOTIFICATIONS)
                if (need.isNotEmpty()) { ActivityCompat.requestPermissions(this, need.toTypedArray(), 10); return }
                askPerms(1)
            }
            1 -> {
                if (Build.VERSION.SDK_INT >= 29 && has(Manifest.permission.ACCESS_FINE_LOCATION) &&
                    !has(Manifest.permission.ACCESS_BACKGROUND_LOCATION)) {
                    toast("Choose \"Allow all the time\" for the 12 PM auto-check")
                    ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), 11); return
                }
                askPerms(2)
            }
            2 -> {
                if (!exactOk()) {
                    toast("Allow \"Alarms & reminders\" for exact times")
                    try { startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName"))) } catch (e: Exception) { }
                }
                Scheduler.scheduleAll(this)
            }
        }
    }

    private fun exactOk() = Build.VERSION.SDK_INT < 31 || getSystemService(android.app.AlarmManager::class.java).canScheduleExactAlarms()

    override fun onRequestPermissionsResult(rc: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(rc, perms, res)
        if (rc == 10) askPerms(1) else if (rc == 11) askPerms(2)
    }

    // ------------------------------------------------------------ HOME (attend tab)
    private fun renderProfileBadge() {
        val n = P.sp(this).getString("p_name", "") ?: ""
        val ini = initials(n)
        t(R.id.tvProfile).text = if (ini.isEmpty()) "+" else ini
        t(R.id.tvProfile).setTextColor(col(if (ini.isEmpty()) R.color.muted else R.color.accent))
    }

    private fun renderDash() {
        val today = LocalDate.now(); val ds = today.toString()
        val holiday = db.mark(ds) == "HOLIDAY"
        val todaySlots = if (holiday) emptyList() else db.slots(today.dayOfWeek.value)
        val marked = todaySlots.count { db.status(ds, it.id) != null }
        val st = db.stats()
        var p = 0; var tot = 0
        st.values.forEach { p += it.first; tot += it.second }
        val good = okPct(p, tot)

        // hero card
        val hero = ll(R.id.heroCard); hero.removeAllViews()
        val top = hero.row()
        top.addView(micro("Overall attendance"), lp0())
        top.addView(pill(
            when { holiday -> "HOLIDAY"; todaySlots.isEmpty() -> "NO CLASSES TODAY"; else -> "TODAY $marked/${todaySlots.size} MARKED" },
            if (todaySlots.isNotEmpty() && marked == todaySlots.size) R.color.accent2 else R.color.muted))
        hero.addView(num(pct(p, tot), 46f, if (good) R.color.accent2 else R.color.accent))
        hero.addView(segBar(if (tot == 0) 0.0 else 100.0 * p / tot), LinearLayout.LayoutParams(MATCH, dp(16)).apply { topMargin = dp(8) })
        val foot = hero.row(); foot.setPadding(0, dp(8), 0, 0)
        foot.addView(label("TARGET 75%", 11f, true, R.color.muted), lp0())
        foot.addView(label("$p/$tot LECTURES", 11f, true, R.color.muted))
        hero.addView(label(advice(p, tot), 12f, true, if (good) R.color.accent2 else R.color.accent).apply { setPadding(0, dp(4), 0, 0) })

        // quick action grid
        val now = System.currentTimeMillis()
        val next = db.events().firstOrNull { it.ts >= now && (it.kind == "Exam" || it.kind == "Viva") }
        val examSub = if (next == null) "No exams added" else {
            val diff = next.ts - now
            "${next.title} · in " + (if (diff >= 86_400_000L) "${diff / 86_400_000L}d" else "${diff / 3_600_000L}h")
        }
        val cp = P.campus(this)
        val g = ll(R.id.quickGrid); g.removeAllViews()
        val r1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val r2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        r1.addView(quick(R.drawable.ic_check, "Update Attendance",
            if (holiday) "Holiday today" else if (todaySlots.isEmpty()) "No classes today" else "$marked/${todaySlots.size} marked today") { showChecklist() }, qlp())
        r1.addView(quick(R.drawable.ic_grid, "Timetable",
            "${db.slots().size} classes · ${db.periods().size} periods") { openTimetable() }, qlp())
        r2.addView(quick(R.drawable.ic_exam, "Exam Schedule", examSub) { setTab(3) }, qlp())
        r2.addView(quick(R.drawable.ic_pin, "School Location",
            if (cp == null) "Not set" else "Set · ${cp.third} m") { campusSheet() }, qlp())
        g.addView(r1, LinearLayout.LayoutParams(MATCH, WRAP)); g.addView(r2, LinearLayout.LayoutParams(MATCH, WRAP))

        // subject cards
        val list = ll(R.id.subjectList); list.removeAllViews()
        val names = (st.keys + db.subjects()).toSortedSet()
        if (names.isEmpty()) list.hint("Add subjects in the Timetable grid. They appear here automatically.")
        for (s in names) {
            val v = st[s] ?: Pair(0, 0)
            val ok = okPct(v.first, v.second)
            val color = if (ok) R.color.accent2 else R.color.accent
            val c = list.card(); val r = c.row()
            r.addView(label(s, 15f), lp0())
            r.addView(num(pct(v.first, v.second), 18f, if (v.second == 0) R.color.muted else color))
            if (v.second > 0) c.addView(bar(v.first.toFloat() / v.second, color), LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })
            val r2s = c.row(); r2s.setPadding(0, dp(8), 0, 0)
            val status = when { v.second == 0 -> "NO DATA YET"; ok -> "SAFE · ${advice(v.first, v.second)}"; else -> "BELOW 75% · ${advice(v.first, v.second)}" }
            r2s.addView(label(status, 11f, true, if (v.second == 0) R.color.muted else color), lp0())
            r2s.addView(label("${v.first}/${v.second}  NOTES ›", 11f, true, R.color.muted))
            c.setOnClickListener { setTab(4) }
        }
    }

    private fun qlp() = LinearLayout.LayoutParams(0, MATCH, 1f).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) }

    private fun quick(icon: Int, title: String, sub: String, onClick: () -> Unit): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_card); elevation = dp(2).toFloat()
            setPadding(dp(14), dp(14), dp(14), dp(14)); isClickable = true; isFocusable = true
            setOnClickListener { onClick() }
            val badge = ImageView(context).apply { setImageResource(icon); setBackgroundResource(R.drawable.bg_badge); setPadding(dp(8), dp(8), dp(8), dp(8)) }
            addView(badge, LinearLayout.LayoutParams(dp(40), dp(40)))
            addView(label(title, 14f).apply { setPadding(0, dp(12), 0, 0) })
            addView(label(sub, 11f, true, R.color.muted).apply { setPadding(0, dp(4), 0, 0); maxLines = 2 })
        }

    /** 20-segment bar, one segment per 5%, tick marking the 75% target. */
    private fun segBar(pct: Double): LinearLayout {
        val filled = (pct / 5.0).toInt()
        val c = col(if (pct >= 75.0) R.color.accent2 else R.color.accent)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        for (i in 0 until 20) {
            if (i == 15) row.addView(View(this).apply { setBackgroundColor(col(R.color.text)) },
                LinearLayout.LayoutParams(dp(2), dp(16)).apply { setMargins(dp(1), 0, dp(1), 0) })
            row.addView(View(this).apply { setBackgroundColor(if (i < filled) c else col(R.color.border)) },
                LinearLayout.LayoutParams(0, dp(8), 1f).apply { setMargins(dp(1), 0, dp(1), 0) })
        }
        return row
    }

    private fun openTimetable() {
        startActivity(Intent(this, TimetableActivity::class.java))
        overridePendingTransition(R.anim.fade_in, R.anim.fade_out)
    }

    // ------------------------------------------------------------ campus sheet
    private fun statusRow(l: String, v: String, ok: Boolean): LinearLayout {
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(6), 0, dp(6)) }
        r.addView(micro(l), lp0()); r.addView(label(v, 12f, true, if (ok) R.color.accent2 else R.color.accent))
        return r
    }

    private fun fetchHere(done: (Double, Double) -> Unit) {
        if (!has(Manifest.permission.ACCESS_FINE_LOCATION)) { askPerms(0); return }
        toast("Getting location…")
        LocationHelper.locate(this, 20000) { l ->
            if (l == null) toast("No fix. Turn on location and try near a window.") else done(l.latitude, l.longitude)
        }
    }

    private fun campusSheet() {
        sheet("School / college location") { body, d ->
            val cp = P.campus(this)
            val fine = has(Manifest.permission.ACCESS_FINE_LOCATION)
            val bg = Build.VERSION.SDK_INT < 29 || has(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            body.addView(statusRow("Campus", if (cp == null) "NOT SET" else "SET · ${cp.third} m", cp != null))
            body.addView(statusRow("Location access", if (!fine) "DENIED" else if (!bg) "WHILE IN USE ONLY" else "ALWAYS", fine && bg))
            body.addView(statusRow("Exact alarms", if (exactOk()) "ALLOWED" else "NOT ALLOWED", exactOk()))
            body.addView(statusRow("Notifications", if (Build.VERSION.SDK_INT < 33 || has(Manifest.permission.POST_NOTIFICATIONS)) "ALLOWED" else "DENIED",
                Build.VERSION.SDK_INT < 33 || has(Manifest.permission.POST_NOTIFICATIONS)))
            val num = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
            fun field(h: String, v: String) = EditText(this).apply { hint = h; setText(v); inputType = num; setSingleLine() }.also { body.addTop(it) }
            val la = field("Latitude", cp?.first?.toString() ?: "")
            val lo = field("Longitude", cp?.second?.toString() ?: "")
            val ra = field("Radius in meters", (cp?.third ?: 200).toString())
            body.addTop(btn("Use current location", true).apply {
                setOnClickListener { fetchHere { a, b -> la.setText(a.toString()); lo.setText(b.toString()); toast("Fix loaded — tap Save") } }
            })
            body.addTop(btn("Save location").apply {
                setOnClickListener {
                    val a = la.text.toString().toDoubleOrNull(); val b = lo.text.toString().toDoubleOrNull()
                    val r = ra.text.toString().toDoubleOrNull()?.toInt()
                    if (a == null || b == null || r == null || r <= 0) toast("Enter valid numbers")
                    else { P.sp(this@MainActivity).edit().putString("lat", a.toString()).putString("lng", b.toString()).putInt("radius", r).apply(); d.dismiss(); refresh() }
                }
            })
            body.addTop(btn("Grant permissions & exact alarms", true).apply { setOnClickListener { d.dismiss(); askPerms(0) } })
        }
    }

    // ------------------------------------------------------------ profile + achievements
    private fun profileSheet() {
        val sp = P.sp(this)
        val total = db.totalPresent()
        sheet("Student profile") { body, d ->
            fun field(h: String, key: String) = EditText(this).apply { hint = h; setText(sp.getString(key, "") ?: ""); setSingleLine() }.also { body.addView(it) }
            val n = field("Student name", "p_name"); val c = field("College name", "p_college")
            val b = field("Branch (e.g. CSE)", "p_branch"); val y = field("Field / Year (e.g. 1st year)", "p_year")
            body.addTop(btn("Save profile").apply {
                setOnClickListener {
                    sp.edit().putString("p_name", n.text.toString().trim()).putString("p_college", c.text.toString().trim())
                        .putString("p_branch", b.text.toString().trim()).putString("p_year", y.text.toString().trim()).apply()
                    d.dismiss(); refresh()
                }
            })
            body.addView(micro("Achievements · $total classes attended").apply { setPadding(0, dp(22), 0, dp(6)) })
            for ((need, name) in achievements) {
                val unlocked = total >= need
                val tint = if (need >= 50) R.color.accent2 else R.color.accent
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; alpha = if (unlocked) 1f else 0.55f }
                val badge = num("$need", 16f, if (unlocked) R.color.on_accent else R.color.muted).apply {
                    gravity = Gravity.CENTER
                    background = GradientDrawable().apply {
                        setColor(col(if (unlocked) tint else R.color.card)); cornerRadius = dp(10).toFloat()
                        setStroke(dp(1), col(if (unlocked) tint else R.color.border))
                    }
                }
                row.addView(badge, LinearLayout.LayoutParams(dp(52), dp(52)))
                val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                info.addView(label(name, 14f))
                info.addView(label(if (unlocked) "UNLOCKED" else "$total / $need classes", 11f, true, if (unlocked) tint else R.color.muted))
                if (!unlocked) info.addView(bar(total.toFloat() / need, tint), LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(6) })
                row.addView(info, LinearLayout.LayoutParams(0, WRAP, 1f).apply { leftMargin = dp(12) })
                body.addTop(row)
            }
        }
    }

    // ------------------------------------------------------------ today's checklist
    private fun showChecklist() {
        val today = LocalDate.now(); val ds = today.toString()
        if (db.mark(ds) == "HOLIDAY") { toast("Today is marked as a holiday"); return }
        val slots = db.slots(today.dayOfWeek.value)
        if (slots.isEmpty()) { toast("No classes scheduled today — add them in Timetable"); return }
        sheet("Today's lectures · checked = present") { body, d ->
            val boxes = slots.map { s ->
                CheckBox(this).apply {
                    text = "${s.subject}  ${s.start}–${s.end}"
                    isChecked = (db.status(ds, s.id) ?: 1) == 1
                }.also { body.addView(it) }
            }
            body.addTop(btn("Save attendance").apply {
                setOnClickListener {
                    slots.forEachIndexed { i, s -> db.setAttendance(ds, s, boxes[i].isChecked) }
                    P.sp(this@MainActivity).edit().putString("submitted", ds).apply()
                    Notifier.cancel(this@MainActivity, 11)
                    d.dismiss(); refresh()
                }
            })
        }
    }

    // ------------------------------------------------------------ BACKLOG
    private fun renderIssues() {
        val all = db.issues(); val open = all.count { !it.resolved }
        t(R.id.tvIssueCount).text = open.toString()
        t(R.id.tvIssueSub).text = if (open == 0) "all clear — no unresolved lecture issues" else "unresolved lecture issues"
        tabs[1].text = if (open > 0) "Backlog·$open" else tabNames[1]
        val l = ll(R.id.issueList); l.removeAllViews()
        if (all.isEmpty()) l.hint("Nothing here. Missed lectures show up automatically.")
        val f = DateTimeFormatter.ofPattern("MMM d")
        for (i in all) {
            val c = l.card()
            c.addView(label("${i.subject} — ${LocalDate.parse(i.date).format(f)}", 15f, false, if (i.resolved) R.color.muted else R.color.text))
            c.addView(label(if (i.resolved) "RESOLVED · ${i.note}" else (if (i.note.isBlank()) "Collect notes & class details" else i.note),
                12f, true, if (i.resolved) R.color.accent2 else R.color.muted))
            c.setOnClickListener { issueDialog(i) }
        }
    }

    private fun issueDialog(i: Issue) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        val note = EditText(this).apply { hint = "Recovery notes (who has notes, what was taught…)"; setText(i.note); minLines = 3 }
        box.addView(note)
        AlertDialog.Builder(this).setTitle("${i.subject} · ${i.date}").setView(box)
            .setPositiveButton(if (i.resolved) "Reopen" else "Resolve") { _, _ ->
                db.updateIssue(i.date, i.slotId, note.text.toString().trim(), !i.resolved); refresh()
            }
            .setNeutralButton("Save note") { _, _ -> db.updateIssue(i.date, i.slotId, note.text.toString().trim(), i.resolved); refresh() }
            .setNegativeButton("Close", null).show()
    }

    // ------------------------------------------------------------ CALENDAR
    private fun renderCalendar() {
        t(R.id.tvMonth).text = month.format(DateTimeFormatter.ofPattern("MMMM yyyy")).uppercase()
        val g = ll(R.id.calGrid); g.removeAllViews()
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (c in "MTWTFSS") head.addView(label(c.toString(), 12f, true, R.color.muted).apply { gravity = Gravity.CENTER }, lp0())
        g.addView(head, LinearLayout.LayoutParams(MATCH, WRAP))

        val att = db.dayStats(month.toString())
        val marks = HashMap(db.marks())
        // exams/vivas from the Exams tab show as EXAM on the calendar
        for (e in db.events()) if (e.kind == "Exam" || e.kind == "Viva") {
            val ds = Instant.ofEpochMilli(e.ts).atZone(ZoneId.systemDefault()).toLocalDate().toString()
            if (marks[ds] != "HOLIDAY") marks[ds] = "EXAM"
        }
        val todayStr = LocalDate.now().toString()
        var day = 1 - (month.atDay(1).dayOfWeek.value - 1)
        while (day <= month.lengthOfMonth()) {
            val rowL = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (c in 0..6) {
                val cell = TextView(this).apply { gravity = Gravity.CENTER; typeface = Typeface.MONOSPACE; textSize = 13f }
                if (day in 1..month.lengthOfMonth()) {
                    val d = month.atDay(day); val ds = d.toString()
                    val mk = marks[ds]; val a = att[ds]
                    var bg = R.color.card; var fg = R.color.text
                    if (mk == "HOLIDAY") { bg = R.color.border; fg = R.color.muted }
                    else if (a != null && a.first < a.second) { bg = R.color.accent; fg = R.color.on_accent }
                    else if (a != null) { bg = R.color.accent2; fg = R.color.on_accent }
                    cell.text = if (mk == "EXAM") "$day\nEXAM" else "$day"
                    if (mk == "EXAM") cell.textSize = 10f
                    cell.setTextColor(col(fg))
                    cell.background = GradientDrawable().apply {
                        setColor(col(bg)); cornerRadius = dp(6).toFloat()
                        setStroke(if (ds == todayStr) dp(2) else dp(1), col(if (ds == todayStr) R.color.text else R.color.border))
                    }
                    cell.setOnClickListener { dayDialog(d) }
                }
                rowL.addView(cell, LinearLayout.LayoutParams(0, dp(46), 1f).apply { setMargins(dp(2), dp(2), dp(2), dp(2)) })
                day++
            }
            g.addView(rowL, LinearLayout.LayoutParams(MATCH, WRAP))
        }

        val gl = ll(R.id.gapList); gl.removeAllViews()
        val gaps = Gaps.find(db)
        if (gaps.isEmpty()) gl.hint("No gaps found yet. Mark holidays on the calendar and gaps appear here.")
        for (g2 in gaps) gl.card().addView(label(g2, 13f))
    }

    private fun dayDialog(d: LocalDate) {
        val ds = d.toString()
        val a = db.dayStats(ds)[ds]
        val title = d.format(DateTimeFormatter.ofPattern("EEE d MMM")) + (if (a != null) " · ${a.first}/${a.second} present" else "")
        AlertDialog.Builder(this).setTitle(title)
            .setItems(arrayOf("Mark as holiday", "Clear holiday")) { _, w ->
                db.setMark(ds, if (w == 0) "HOLIDAY" else null); refresh()
            }.show()
    }

    // ------------------------------------------------------------ EXAMS tab
    private fun renderEvents() {
        val l = ll(R.id.eventList); l.removeAllViews()
        val evs = db.events()
        if (evs.isEmpty()) l.hint("No exams yet. Add one — subjects come from your timetable.")
        val now = System.currentTimeMillis()
        val f = DateTimeFormatter.ofPattern("EEE d MMM, HH:mm")
        val (upcoming, past) = evs.partition { it.ts >= now }
        fun add(e: Event) {
            val diff = e.ts - now
            val c = l.card(); val r = c.row()
            r.addView(label(e.title, 15f, false, if (diff < 0) R.color.muted else R.color.text), lp0())
            val color = when { diff < 0 -> R.color.muted; diff < 2 * 86_400_000L -> R.color.accent; else -> R.color.accent2 }
            r.addView(num(if (diff < 0) "PAST" else "%dd %02dh %02dm".format(diff / 86_400_000L, diff / 3_600_000L % 24, diff / 60_000L % 60), 14f, color))
            val meta = c.row(); meta.setPadding(0, dp(6), 0, 0)
            meta.addView(pill(e.kind.uppercase(), if (e.kind == "Exam" || e.kind == "Viva") R.color.accent else R.color.muted))
            meta.addView(label("   ${Instant.ofEpochMilli(e.ts).atZone(ZoneId.systemDefault()).format(f)}", 11f, true, R.color.muted))
            c.setOnClickListener { confirm("Delete \"${e.title}\"?") { db.deleteEvent(e.id); refresh() } }
        }
        upcoming.forEach { add(it) }
        if (past.isNotEmpty()) { l.addView(micro("Past").apply { setPadding(0, dp(14), 0, dp(8)) }); past.forEach { add(it) } }
    }

    private fun eventDialog() {
        var date = LocalDate.now().plusDays(1); var time = LocalTime.of(9, 0)
        val subs = db.subjects()
        val items = subs + "Custom…"
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        val kind = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                arrayOf("Exam", "Viva", "Assignment", "Study timer", "Other"))
        }
        val subj = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, items)
        }
        val custom = EditText(this).apply {
            hint = "Custom subject / title"; setSingleLine()
            visibility = if (subs.isEmpty()) View.VISIBLE else View.GONE
        }
        subj.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                custom.visibility = if (pos == items.size - 1) View.VISIBLE else View.GONE
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        val bd = btn("Date: $date", true); val bt = btn("Time / shift: $time", true)
        bd.setOnClickListener {
            DatePickerDialog(this, { _, y, m, d -> date = LocalDate.of(y, m + 1, d); bd.text = "Date: $date" },
                date.year, date.monthValue - 1, date.dayOfMonth).show()
        }
        bt.setOnClickListener {
            TimePickerDialog(this, { _, h, m -> time = LocalTime.of(h, m); bt.text = "Time / shift: $time" }, time.hour, time.minute, true).show()
        }
        box.addView(kind); box.addView(subj); box.addView(custom)
        box.addTop(bd); box.addTop(bt)
        AlertDialog.Builder(this).setTitle("Add exam / event").setView(box).setPositiveButton("Add") { _, _ ->
            val isCustom = subj.selectedItemPosition == items.size - 1
            val name = (if (isCustom) custom.text.toString() else items[subj.selectedItemPosition]).trim()
            val k = kind.selectedItem.toString()
            if (name.isEmpty()) toast("Choose or enter a subject")
            else {
                if (isCustom && (k == "Exam" || k == "Viva" || k == "Assignment")) db.addSubject(name)
                val ts = LocalDateTime.of(date, time).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                db.addEvent(name, k, ts); refresh()
            }
        }.setNegativeButton("Cancel", null).show()
    }

    // ------------------------------------------------------------ NOTES tab
    private fun renderNotes() {
        val l = ll(R.id.notesList); l.removeAllViews()
        val subs = db.subjects()
        if (subs.isEmpty()) l.hint("Add classes in the Timetable to create subject folders.")
        for (s in subs) {
            val c = l.card(); val r = c.row()
            r.addView(label(s, 15f), lp0())
            r.addView(btn("+ Add", true).apply { setOnClickListener { addNoteDialog(s) } })
            for (n in db.notes(s)) {
                val item = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                item.addView(label(n.label, 14f))
                item.addView(label("${n.kind} · ${if (n.kind == "FILE") "tap to open" else n.value.take(70)}", 11f, true, R.color.muted))
                item.setOnClickListener { openNote(n) }
                item.setOnLongClickListener { confirm("Delete \"${n.label}\"?") { db.deleteNote(n.id); refresh() }; true }
                c.addTop(item)
            }
        }
    }

    private fun addNoteDialog(subject: String) {
        AlertDialog.Builder(this).setTitle(subject).setItems(arrayOf("Attach a file / document", "Notebook or folder tag", "Text snippet or link")) { _, w ->
            when (w) {
                0 -> {
                    pendingSubject = subject
                    val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                    }
                    startActivityForResult(i, 20)
                }
                1 -> textNoteDialog(subject, "TAG", "Topic / chapter", "e.g. Spiral Notebook #2, Page 45")
                else -> textNoteDialog(subject, "TEXT", "Title", "Snippet or https:// link")
            }
        }.show()
    }

    private fun textNoteDialog(subject: String, kind: String, h1: String, h2: String) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        val a = EditText(this).apply { hint = h1; setSingleLine() }
        val b = EditText(this).apply { hint = h2 }
        box.addView(a); box.addView(b)
        AlertDialog.Builder(this).setTitle(subject).setView(box).setPositiveButton("Save") { _, _ ->
            val x = a.text.toString().trim(); val y = b.text.toString().trim()
            if (x.isEmpty() || y.isEmpty()) toast("Fill both fields") else { db.addNote(subject, kind, x, y); refresh() }
        }.setNegativeButton("Cancel", null).show()
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(rc: Int, res: Int, data: Intent?) {
        super.onActivityResult(rc, res, data)
        if (rc != 20 || res != RESULT_OK) return
        val u = data?.data ?: return
        try { contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (e: Exception) { }
        var name = "Document"
        contentResolver.query(u, null, null, null, null)?.use {
            if (it.moveToFirst()) { val ix = it.getColumnIndex(OpenableColumns.DISPLAY_NAME); if (ix >= 0) name = it.getString(ix) }
        }
        db.addNote(pendingSubject, "FILE", name, u.toString()); refresh()
    }

    private fun openNote(n: Note) {
        try {
            when {
                n.kind == "FILE" -> startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(n.value), contentResolver.getType(Uri.parse(n.value)))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                n.value.startsWith("http") -> startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(n.value)))
                else -> AlertDialog.Builder(this).setTitle(n.label).setMessage(n.value).setPositiveButton("OK", null).show()
            }
        } catch (e: Exception) { toast("Can't open this item (file moved or no app)") }
    }
}
