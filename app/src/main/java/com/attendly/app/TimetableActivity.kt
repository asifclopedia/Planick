package com.attendly.app

import android.app.TimePickerDialog
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.time.LocalTime

/** Weekly timetable grid: sticky weekday column + horizontally scrollable period columns. */
class TimetableActivity : AppCompatActivity() {
    private lateinit var db: Db
    private lateinit var holder: LinearLayout
    private val days = arrayOf("", "MON", "TUE", "WED", "THU", "FRI", "SAT", "SUN")

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        db = Db(this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(col(R.color.bg)) }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(4), dp(8), dp(16), dp(8))
        }
        val back = label("‹", 28f, true).apply { setPadding(dp(14), 0, dp(14), 0); setOnClickListener { finish() } }
        val add = btn("+ PERIOD").apply { setOnClickListener { addPeriod() } }
        bar.addView(back)
        bar.addView(micro("Weekly timetable"), LinearLayout.LayoutParams(0, WRAP, 1f))
        bar.addView(add)
        root.addView(bar, LinearLayout.LayoutParams(MATCH, WRAP))
        root.addView(View(this).apply { setBackgroundColor(col(R.color.border)) }, LinearLayout.LayoutParams(MATCH, 1))
        holder = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(12), dp(8), dp(24)) }
        root.addView(ScrollView(this).apply { addView(holder) }, LinearLayout.LayoutParams(MATCH, 0, 1f))
        setContentView(root)
        render()
    }

    override fun finish() { super.finish(); overridePendingTransition(R.anim.fade_in, R.anim.fade_out) }

    private fun lp(w: Int, h: Int) = LinearLayout.LayoutParams(w, h).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) }
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    private fun render() {
        holder.removeAllViews()
        val ps = db.periods()
        val cw = dp(104); val ch = dp(64); val hh = dp(56); val dw = dp(48)
        val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        left.addView(View(this), lp(dw, hh))
        for (d in 1..7) left.addView(label(days[d], 12f, true, R.color.accent).apply { gravity = Gravity.CENTER }, lp(dw, ch))

        val hs = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val table = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (p in ps) head.addView(tile("${p.start}\n${p.end}", true, true).apply {
            setOnClickListener { periodMenu(p) }
            setOnLongClickListener { removePeriod(p); true }
        }, lp(cw, hh))
        table.addView(head)
        for (d in 1..7) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (p in ps) {
                val s = db.cell(d, p.id)
                row.addView(tile(s?.subject ?: "+", s != null, false).apply { setOnClickListener { cellDialog(d, p, s) } }, lp(cw, ch))
            }
            table.addView(row)
        }
        hs.addView(table)
        val outer = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        outer.addView(left); outer.addView(hs, LinearLayout.LayoutParams(0, WRAP, 1f))
        holder.addView(outer, LinearLayout.LayoutParams(MATCH, WRAP))
        holder.addView(label("Tap a header to edit or remove a period (long-press removes). Tap a cell to set or clear a subject. " +
            "Every subject you enter is saved to your subject list for attendance, exams and notes.", 12f, false, R.color.muted)
            .apply { setPadding(0, dp(16), 0, 0) })
    }

    private fun tile(text: String, filled: Boolean, mono: Boolean): TextView =
        label(text, 12f, mono, if (filled) R.color.text else R.color.muted).apply {
            gravity = Gravity.CENTER; maxLines = 2; ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(6), dp(4), dp(6), dp(4)); isClickable = true
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                if (filled) { setColor(col(R.color.card)); setStroke(dp(1), col(R.color.accent2)) }
                else { setColor(col(R.color.bg)); setStroke(dp(1), col(R.color.border), dp(4).toFloat(), dp(3).toFloat()) }
            }
        }

    private fun cellDialog(d: Int, p: Period, cur: Slot?) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        val et = AutoCompleteTextView(this).apply {
            hint = "Subject name"; setSingleLine(); threshold = 1
            setAdapter(ArrayAdapter(this@TimetableActivity, android.R.layout.simple_dropdown_item_1line, db.subjects()))
            setText(cur?.subject ?: "", false)
            setOnClickListener { showDropDown() }
        }
        box.addView(et)
        AlertDialog.Builder(this).setTitle("${days[d]} · ${p.start}–${p.end}").setView(box)
            .setPositiveButton("Save") { _, _ -> db.setCell(d, p, et.text.toString()); render() }
            .setNeutralButton("Clear") { _, _ -> db.setCell(d, p, ""); render() }
            .setNegativeButton("Cancel", null).show()
    }

    private fun periodMenu(p: Period) {
        AlertDialog.Builder(this).setTitle("${p.start} – ${p.end}")
            .setItems(arrayOf("Edit start time", "Edit end time", "Remove period")) { _, w ->
                when (w) {
                    0 -> pickTime(p.start) { if (it >= p.end) toast("Start must be before end") else { db.updatePeriod(p.id, it, p.end); render() } }
                    1 -> pickTime(p.end) { if (it <= p.start) toast("End must be after start") else { db.updatePeriod(p.id, p.start, it); render() } }
                    else -> removePeriod(p)
                }
            }.show()
    }

    private fun pickTime(cur: String, ok: (String) -> Unit) {
        val t = LocalTime.parse(cur)
        TimePickerDialog(this, { _, h, m -> ok("%02d:%02d".format(h, m)) }, t.hour, t.minute, true).show()
    }

    private fun removePeriod(p: Period) {
        if (db.periods().size <= 1) { toast("Keep at least one period"); return }
        val n = db.cellCount(p.id)
        val msg = if (n > 0) "This period has $n scheduled class(es). Remove it and those classes?" else "Remove this period?"
        AlertDialog.Builder(this).setMessage(msg)
            .setPositiveButton("Remove") { _, _ -> db.deletePeriod(p.id); render() }
            .setNegativeButton("Cancel", null).show()
    }

    private fun addPeriod() {
        val start = db.periods().maxOfOrNull { it.end } ?: "09:00"
        val st = LocalTime.parse(start)
        val en = if (st.hour >= 23) LocalTime.of(23, 59) else st.plusHours(1)
        if (st >= en) { toast("No room left in the day"); return }
        db.addPeriod(start, "%02d:%02d".format(en.hour, en.minute)); render()
    }
}
