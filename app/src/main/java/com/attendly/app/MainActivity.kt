package com.attendly.app

import android.Manifest
import android.app.DatePickerDialog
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
    private val titles = arrayOf("Attendance", "Backlog", "Calendar", "Notes & Events")
    private val tabNames = arrayOf("Attend", "Backlog", "Calendar", "Notes")
    private val dayNames = arrayOf("", "MON", "TUE", "WED", "THU", "FRI", "SAT")
    private var month = YearMonth.now()
    private var pendingSubject = ""
    private val ui = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() { renderEvents(); ui.postDelayed(this, 30_000) }
    }
    private val timeRx = Regex("([01]?\\d|2[0-3]):[0-5]\\d")

    // ------------------------------------------------------------ lifecycle
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        setContentView(R.layout.activity_main)
        db = Db(this)
        flipper = findViewById(R.id.flipper)
        listOf(R.id.tab0, R.id.tab1, R.id.tab2, R.id.tab3).forEachIndexed { i, id ->
            val tv = findViewById<TextView>(id)
            tabs.add(tv); tv.text = tabNames[i]; tv.setOnClickListener { setTab(i) }
        }
        wire()
        Scheduler.scheduleAll(this)
        val sp = P.sp(this)
        if (!sp.getBoolean("asked", false)) { sp.edit().putBoolean("asked", true).apply(); askPerms(0) }
        setTab(0)
        handleIntent(intent)
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); setIntent(i); handleIntent(i) }

    override fun onResume() {
        super.onResume()
        Scheduler.scheduleAll(this)   // picks up newly granted exact-alarm permission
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
        findViewById<TextView>(R.id.tvHeader).text = titles[i].uppercase()
        tabs.forEachIndexed { k, tv ->
            tv.setTextColor(col(if (k == i) R.color.accent else R.color.muted))
            tv.typeface = if (k == i) Typeface.create("sans-serif-medium", Typeface.BOLD) else Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        refresh()
    }

    private fun refresh() { renderDash(); renderIssues(); renderCalendar(); renderNotes() }

    // shortcuts
    private fun t(id: Int) = findViewById<TextView>(id)
    private fun ll(id: Int) = findViewById<LinearLayout>(id)
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    private fun lp0() = LinearLayout.LayoutParams(0, WRAP, 1f)
    private fun has(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    private fun confirm(msg: String, ok: () -> Unit) {
        AlertDialog.Builder(this).setMessage(msg).setPositiveButton("Yes") { _, _ -> ok() }.setNegativeButton("No", null).show()
    }

    private fun wire() {
        findViewById<View>(R.id.btnToday).setOnClickListener { showChecklist() }
        findViewById<View>(R.id.btnPerms).setOnClickListener { askPerms(0) }
        findViewById<View>(R.id.btnHere).setOnClickListener { useHere() }
        findViewById<View>(R.id.btnCampus).setOnClickListener { editCampus() }
        findViewById<View>(R.id.btnAddSlot).setOnClickListener { slotDialog() }
        findViewById<View>(R.id.btnPrev).setOnClickListener { month = month.minusMonths(1); renderCalendar() }
        findViewById<View>(R.id.btnNext).setOnClickListener { month = month.plusMonths(1); renderCalendar() }
        findViewById<View>(R.id.btnAddEvent).setOnClickListener { eventDialog() }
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
                if (Build.VERSION.SDK_INT >= 31 && !getSystemService(android.app.AlarmManager::class.java).canScheduleExactAlarms()) {
                    toast("Allow \"Alarms & reminders\" for exact times")
                    try { startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName"))) } catch (e: Exception) { }
                }
                Scheduler.scheduleAll(this)
            }
        }
    }

    override fun onRequestPermissionsResult(rc: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(rc, perms, res)
        if (rc == 10) askPerms(1) else if (rc == 11) askPerms(2)
    }

    // ------------------------------------------------------------ TAB 1: dashboard
    private fun renderDash() {
        val today = LocalDate.now(); val ds = today.toString()
        val n = db.slots(today.dayOfWeek.value).size
        t(R.id.tvToday).text = when {
            db.mark(ds) == "HOLIDAY" -> "TODAY · HOLIDAY"
            n == 0 -> "TODAY · NO CLASSES"
            else -> "TODAY · $n CLASSES"
        }
        val st = db.stats()
        var p = 0; var tot = 0
        st.values.forEach { p += it.first; tot += it.second }
        t(R.id.tvOverall).text = pct(p, tot)
        t(R.id.tvOverall).setTextColor(col(if (okPct(p, tot)) R.color.accent2 else R.color.accent))
        t(R.id.tvOverallSub).text = "$p of $tot lectures · ${advice(p, tot)}"

        val list = ll(R.id.subjectList); list.removeAllViews()
        if (st.isEmpty()) list.hint("Add your timetable below. Attendance builds up automatically.")
        for ((s, v) in st) {
            val c = list.card(); val r = c.row()
            r.addView(label(s, 15f), lp0())
            r.addView(label(pct(v.first, v.second), 16f, true, if (okPct(v.first, v.second)) R.color.accent2 else R.color.accent))
            c.addView(label("${v.first}/${v.second} · ${advice(v.first, v.second)}", 12f, true, R.color.muted))
        }

        val cp = P.campus(this)
        t(R.id.tvCampus).text = if (cp == null) "Not set" else "%.5f, %.5f · radius %d m".format(cp.first, cp.second, cp.third)

        val sl = ll(R.id.slotList); sl.removeAllViews()
        if (db.slots().isEmpty()) sl.hint("No classes yet.")
        for (s in db.slots()) {
            val c = sl.card(); val r = c.row()
            r.addView(label(dayNames[s.day], 12f, true, R.color.accent), LinearLayout.LayoutParams(dp(44), WRAP))
            r.addView(label(s.subject, 14f), lp0())
            r.addView(label("${s.start}–${s.end}", 12f, true, R.color.muted))
            c.setOnClickListener { confirm("Delete ${s.subject} (${dayNames[s.day]})?") { db.deleteSlot(s.id); refresh() } }
        }
    }

    private fun useHere() {
        if (!has(Manifest.permission.ACCESS_FINE_LOCATION)) { askPerms(0); return }
        toast("Getting location…")
        LocationHelper.locate(this, 20000) { l ->
            if (l == null) toast("No fix. Turn on location and try near a window.")
            else {
                P.sp(this).edit().putString("lat", l.latitude.toString()).putString("lng", l.longitude.toString()).apply()
                refresh(); toast("Campus saved")
            }
        }
    }

    private fun editCampus() {
        val cp = P.campus(this)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        val num = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
        fun field(h: String, v: String) = EditText(this).apply { hint = h; setText(v); inputType = num; setSingleLine() }.also { box.addView(it) }
        val la = field("Latitude", cp?.first?.toString() ?: "")
        val lo = field("Longitude", cp?.second?.toString() ?: "")
        val ra = field("Radius in meters", (cp?.third ?: 200).toString())
        AlertDialog.Builder(this).setTitle("Campus").setView(box).setPositiveButton("Save") { _, _ ->
            val a = la.text.toString().toDoubleOrNull(); val b = lo.text.toString().toDoubleOrNull(); val r = ra.text.toString().toDoubleOrNull()?.toInt()
            if (a == null || b == null || r == null || r <= 0) toast("Enter valid numbers")
            else { P.sp(this).edit().putString("lat", a.toString()).putString("lng", b.toString()).putInt("radius", r).apply(); refresh() }
        }.setNegativeButton("Cancel", null).show()
    }

    private fun slotDialog() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        val subj = EditText(this).apply { hint = "Subject name"; setSingleLine() }
        val day = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                arrayOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday"))
        }
        val st = EditText(this).apply { hint = "Start time HH:mm (e.g. 09:00)"; setSingleLine() }
        val en = EditText(this).apply { hint = "End time HH:mm (e.g. 10:00)"; setSingleLine() }
        listOf(subj, day, st, en).forEach { box.addView(it) }
        AlertDialog.Builder(this).setTitle("Add class").setView(box).setPositiveButton("Add") { _, _ ->
            val s = subj.text.toString().trim(); val a = st.text.toString().trim(); val b = en.text.toString().trim()
            if (s.isEmpty() || !timeRx.matches(a) || !timeRx.matches(b)) toast("Enter a subject and times like 09:00")
            else { db.addSlot(day.selectedItemPosition + 1, s, norm(a), norm(b)); refresh() }
        }.setNegativeButton("Cancel", null).show()
    }

    private fun norm(x: String): String { val p = x.split(":"); return "%02d:%02d".format(p[0].toInt(), p[1].toInt()) }

    /** Today's checklist: checked = Present, unchecked = Absent (creates a backlog issue). */
    private fun showChecklist() {
        val today = LocalDate.now(); val ds = today.toString()
        if (db.mark(ds) == "HOLIDAY") { toast("Today is marked as a holiday"); return }
        val slots = db.slots(today.dayOfWeek.value)
        if (slots.isEmpty()) { toast("No classes scheduled today"); return }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        val boxes = slots.map { s ->
            CheckBox(this).apply {
                text = "${s.subject}  ${s.start}–${s.end}"
                isChecked = (db.status(ds, s.id) ?: 1) == 1
            }.also { box.addView(it) }
        }
        AlertDialog.Builder(this).setTitle("Today's lectures (checked = Present)").setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Save") { _, _ ->
                slots.forEachIndexed { i, s -> db.setAttendance(ds, s, boxes[i].isChecked) }
                P.sp(this).edit().putString("submitted", ds).apply()
                Notifier.cancel(this, 11)
                refresh()
            }.setNegativeButton("Cancel", null).show()
    }

    // ------------------------------------------------------------ TAB 2: backlog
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
            val date = LocalDate.parse(i.date).format(f)
            c.addView(label("${i.subject} — $date", 15f, false, if (i.resolved) R.color.muted else R.color.text))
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

    // ------------------------------------------------------------ TAB 3: calendar
    private fun renderCalendar() {
        t(R.id.tvMonth).text = month.format(DateTimeFormatter.ofPattern("MMMM yyyy")).uppercase()
        val g = ll(R.id.calGrid); g.removeAllViews()
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (c in "MTWTFSS") head.addView(label(c.toString(), 12f, true, R.color.muted).apply { gravity = Gravity.CENTER }, lp0())
        g.addView(head, LinearLayout.LayoutParams(MATCH, WRAP))

        val att = db.dayStats(month.toString()); val marks = db.marks()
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
            .setItems(arrayOf("Mark as holiday", "Mark as exam day", "Clear mark")) { _, w ->
                db.setMark(ds, when (w) { 0 -> "HOLIDAY"; 1 -> "EXAM"; else -> null }); refresh()
            }.show()
    }

    // ------------------------------------------------------------ TAB 4: notes + events
    private fun renderNotes() {
        renderEvents()
        val l = ll(R.id.notesList); l.removeAllViews()
        val subs = db.slots().map { it.subject }.distinct().sorted()
        if (subs.isEmpty()) l.hint("Add classes in the timetable to create subject folders.")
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
                c.addView(item, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(10) })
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

    private fun renderEvents() {
        val l = ll(R.id.eventList); l.removeAllViews()
        val evs = db.events()
        if (evs.isEmpty()) l.hint("No events yet.")
        val now = System.currentTimeMillis()
        val f = DateTimeFormatter.ofPattern("EEE d MMM, HH:mm")
        for (e in evs) {
            val diff = e.ts - now
            val c = l.card(); val r = c.row()
            r.addView(label(e.title, 15f), lp0())
            val color = when { diff < 0 -> R.color.muted; diff < 2 * 86_400_000L -> R.color.accent; else -> R.color.accent2 }
            r.addView(label(if (diff < 0) "PAST" else "%dd %02dh %02dm".format(diff / 86_400_000L, diff / 3_600_000L % 24, diff / 60_000L % 60), 14f, true, color))
            c.addView(label("${e.kind.uppercase()} · ${Instant.ofEpochMilli(e.ts).atZone(ZoneId.systemDefault()).format(f)}", 12f, true, R.color.muted))
            c.setOnClickListener { confirm("Delete \"${e.title}\"?") { db.deleteEvent(e.id); refresh() } }
        }
    }

    private fun eventDialog() {
        var date = LocalDate.now().plusDays(1); var time = LocalTime.of(9, 0)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        val title = EditText(this).apply { hint = "Title (e.g. DSA mid-term)"; setSingleLine() }
        val kind = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                arrayOf("Exam", "Viva", "Assignment", "Study timer", "Other"))
        }
        val bd = btn("Date: $date", true); val bt = btn("Time: $time", true)
        bd.setOnClickListener {
            DatePickerDialog(this, { _, y, m, d -> date = LocalDate.of(y, m + 1, d); bd.text = "Date: $date" },
                date.year, date.monthValue - 1, date.dayOfMonth).show()
        }
        bt.setOnClickListener {
            TimePickerDialog(this, { _, h, m -> time = LocalTime.of(h, m); bt.text = "Time: $time" }, time.hour, time.minute, true).show()
        }
        box.addView(title); box.addView(kind)
        box.addView(bd, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })
        box.addView(bt, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })
        AlertDialog.Builder(this).setTitle("Add event").setView(box).setPositiveButton("Add") { _, _ ->
            val s = title.text.toString().trim()
            if (s.isEmpty()) toast("Enter a title") else {
                val ts = LocalDateTime.of(date, time).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                db.addEvent(s, kind.selectedItem.toString(), ts); refresh()
            }
        }.setNegativeButton("Cancel", null).show()
    }
}
