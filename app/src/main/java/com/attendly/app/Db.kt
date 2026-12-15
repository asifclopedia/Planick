package com.attendly.app

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

data class Slot(val id: Long, val day: Int, val subject: String, val start: String, val end: String)
data class Period(val id: Long, val start: String, val end: String)
data class Issue(val date: String, val slotId: Long, val subject: String, val note: String, val resolved: Boolean)
data class Note(val id: Long, val subject: String, val kind: String, val label: String, val value: String)
data class Event(val id: Long, val title: String, val kind: String, val ts: Long)

/** All persistence (plain SQLite). Days: 1=Mon .. 7=Sun. v2 adds timetable periods + subject registry. */
class Db(ctx: Context) : SQLiteOpenHelper(ctx.applicationContext, "attendly.db", null, 2) {

    override fun onCreate(d: SQLiteDatabase) {
        d.execSQL("CREATE TABLE slot(id INTEGER PRIMARY KEY AUTOINCREMENT, day INTEGER, subject TEXT, start_t TEXT, end_t TEXT, period INTEGER DEFAULT -1)")
        d.execSQL("CREATE TABLE att(date TEXT, slot_id INTEGER, subject TEXT, status INTEGER, PRIMARY KEY(date, slot_id))")
        d.execSQL("CREATE TABLE issue(date TEXT, slot_id INTEGER, subject TEXT, note TEXT DEFAULT '', resolved INTEGER DEFAULT 0, PRIMARY KEY(date, slot_id))")
        d.execSQL("CREATE TABLE daymark(date TEXT PRIMARY KEY, kind TEXT)")
        d.execSQL("CREATE TABLE note(id INTEGER PRIMARY KEY AUTOINCREMENT, subject TEXT, kind TEXT, label TEXT, value TEXT)")
        d.execSQL("CREATE TABLE event(id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT, kind TEXT, ts INTEGER)")
        d.execSQL("CREATE TABLE period(id INTEGER PRIMARY KEY AUTOINCREMENT, start_t TEXT, end_t TEXT)")
        d.execSQL("CREATE TABLE subject(name TEXT PRIMARY KEY)")
    }

    override fun onUpgrade(d: SQLiteDatabase, o: Int, n: Int) {
        if (o < 2) {
            d.execSQL("ALTER TABLE slot ADD COLUMN period INTEGER DEFAULT -1")
            d.execSQL("CREATE TABLE period(id INTEGER PRIMARY KEY AUTOINCREMENT, start_t TEXT, end_t TEXT)")
            d.execSQL("CREATE TABLE subject(name TEXT PRIMARY KEY)")
            val pairs = ArrayList<Pair<String, String>>()
            d.rawQuery("SELECT DISTINCT start_t, end_t FROM slot ORDER BY start_t", null).use {
                while (it.moveToNext()) pairs.add(Pair(it.getString(0), it.getString(1)))
            }
            for ((a, b) in pairs) {
                d.execSQL("INSERT INTO period(start_t,end_t) VALUES(?,?)", arrayOf<Any>(a, b))
                d.execSQL("UPDATE slot SET period=(SELECT id FROM period WHERE start_t=? AND end_t=?) WHERE start_t=? AND end_t=?",
                    arrayOf<Any>(a, b, a, b))
            }
            d.execSQL("INSERT OR IGNORE INTO subject SELECT DISTINCT subject FROM slot")
        }
    }

    // ---- timetable periods (grid columns) ----
    private fun readPeriods(): List<Period> {
        val out = ArrayList<Period>()
        readableDatabase.query("period", null, null, null, null, null, "start_t, id").use {
            while (it.moveToNext()) out.add(Period(it.getLong(0), it.getString(1), it.getString(2)))
        }
        return out
    }

    /** Seeds 7 default hourly periods (09:00-16:00) the first time. */
    fun periods(): List<Period> {
        var out = readPeriods()
        if (out.isEmpty()) {
            for (h in 9..15) addPeriod("%02d:00".format(h), "%02d:00".format(h + 1))
            out = readPeriods()
        }
        return out
    }

    fun addPeriod(start: String, end: String): Long =
        writableDatabase.insert("period", null, ContentValues().apply { put("start_t", start); put("end_t", end) })

    fun updatePeriod(id: Long, start: String, end: String) {
        val d = writableDatabase
        d.execSQL("UPDATE period SET start_t=?, end_t=? WHERE id=?", arrayOf<Any>(start, end, id))
        d.execSQL("UPDATE slot SET start_t=?, end_t=? WHERE period=?", arrayOf<Any>(start, end, id))
    }

    fun cellCount(periodId: Long): Int =
        readableDatabase.rawQuery("SELECT COUNT(*) FROM slot WHERE period=?", arrayOf(periodId.toString())).use { it.moveToFirst(); it.getInt(0) }

    fun deletePeriod(id: Long) {
        val d = writableDatabase
        d.delete("slot", "period=?", arrayOf(id.toString()))
        d.delete("period", "id=?", arrayOf(id.toString()))
    }

    fun cell(day: Int, periodId: Long): Slot? =
        readableDatabase.query("slot", null, "day=? AND period=?", arrayOf(day.toString(), periodId.toString()), null, null, null, "1").use {
            if (it.moveToFirst()) Slot(it.getLong(0), it.getInt(1), it.getString(2), it.getString(3), it.getString(4)) else null
        }

    /** Sets (or clears, if blank) a timetable cell and registers the subject globally. */
    fun setCell(day: Int, p: Period, subject: String) {
        val d = writableDatabase
        val s = subject.trim()
        val ex = cell(day, p.id)
        if (s.isEmpty()) { if (ex != null) d.delete("slot", "id=?", arrayOf(ex.id.toString())); return }
        addSubject(s)
        if (ex != null) d.execSQL("UPDATE slot SET subject=? WHERE id=?", arrayOf<Any>(s, ex.id))
        else d.insert("slot", null, ContentValues().apply {
            put("day", day); put("subject", s); put("start_t", p.start); put("end_t", p.end); put("period", p.id)
        })
    }

    fun slots(day: Int? = null): List<Slot> {
        val out = ArrayList<Slot>()
        val where = if (day == null) null else "day=$day"
        readableDatabase.query("slot", null, where, null, null, null, "day, start_t").use { c ->
            while (c.moveToNext()) out.add(Slot(c.getLong(0), c.getInt(1), c.getString(2), c.getString(3), c.getString(4)))
        }
        return out
    }

    // ---- global subject registry ----
    fun addSubject(name: String) {
        val s = name.trim()
        if (s.isNotEmpty()) writableDatabase.execSQL("INSERT OR IGNORE INTO subject VALUES(?)", arrayOf<Any>(s))
    }

    fun subjects(): List<String> {
        val out = ArrayList<String>()
        readableDatabase.rawQuery("SELECT name FROM subject ORDER BY name COLLATE NOCASE", null).use { while (it.moveToNext()) out.add(it.getString(0)) }
        return out
    }

    // ---- attendance ----
    fun status(date: String, slotId: Long): Int? =
        readableDatabase.rawQuery("SELECT status FROM att WHERE date=? AND slot_id=?", arrayOf(date, slotId.toString())).use {
            if (it.moveToFirst()) it.getInt(0) else null
        }

    /** Upsert attendance. Absent => auto-create a pending issue; Present => drop an unresolved issue. */
    fun setAttendance(date: String, s: Slot, present: Boolean) {
        val d = writableDatabase
        d.execSQL("INSERT OR REPLACE INTO att VALUES(?,?,?,?)", arrayOf<Any>(date, s.id, s.subject, if (present) 1 else 0))
        if (present) d.execSQL("DELETE FROM issue WHERE date=? AND slot_id=? AND resolved=0", arrayOf<Any>(date, s.id))
        else d.execSQL("INSERT OR IGNORE INTO issue(date,slot_id,subject) VALUES(?,?,?)", arrayOf<Any>(date, s.id, s.subject))
    }

    fun fillUnrecorded(date: String, slots: List<Slot>): Int {
        var n = 0
        for (s in slots) if (status(date, s.id) == null) { setAttendance(date, s, true); n++ }
        return n
    }

    fun totalPresent(): Int =
        readableDatabase.rawQuery("SELECT COALESCE(SUM(status),0) FROM att", null).use { it.moveToFirst(); it.getInt(0) }

    fun stats(): Map<String, Pair<Int, Int>> {
        val m = sortedMapOf<String, Pair<Int, Int>>()
        readableDatabase.rawQuery("SELECT subject, SUM(status), COUNT(*) FROM att GROUP BY subject", null).use {
            while (it.moveToNext()) m[it.getString(0)] = Pair(it.getInt(1), it.getInt(2))
        }
        return m
    }

    fun dayStats(prefix: String): Map<String, Pair<Int, Int>> {
        val m = HashMap<String, Pair<Int, Int>>()
        readableDatabase.rawQuery("SELECT date, SUM(status), COUNT(*) FROM att WHERE date LIKE ? GROUP BY date", arrayOf("$prefix%")).use {
            while (it.moveToNext()) m[it.getString(0)] = Pair(it.getInt(1), it.getInt(2))
        }
        return m
    }

    // ---- issues ----
    fun issues(): List<Issue> {
        val out = ArrayList<Issue>()
        readableDatabase.rawQuery("SELECT date, slot_id, subject, note, resolved FROM issue ORDER BY resolved, date DESC", null).use {
            while (it.moveToNext()) out.add(Issue(it.getString(0), it.getLong(1), it.getString(2), it.getString(3) ?: "", it.getInt(4) == 1))
        }
        return out
    }

    fun unresolvedCount(): Int =
        readableDatabase.rawQuery("SELECT COUNT(*) FROM issue WHERE resolved=0", null).use { it.moveToFirst(); it.getInt(0) }

    fun updateIssue(date: String, slotId: Long, note: String, resolved: Boolean) {
        writableDatabase.execSQL("UPDATE issue SET note=?, resolved=? WHERE date=? AND slot_id=?",
            arrayOf<Any>(note, if (resolved) 1 else 0, date, slotId))
    }

    // ---- calendar marks (HOLIDAY / EXAM) ----
    fun marks(): Map<String, String> {
        val m = HashMap<String, String>()
        readableDatabase.rawQuery("SELECT date, kind FROM daymark", null).use { while (it.moveToNext()) m[it.getString(0)] = it.getString(1) }
        return m
    }

    fun mark(date: String): String? =
        readableDatabase.rawQuery("SELECT kind FROM daymark WHERE date=?", arrayOf(date)).use { if (it.moveToFirst()) it.getString(0) else null }

    fun setMark(date: String, kind: String?) {
        if (kind == null) writableDatabase.delete("daymark", "date=?", arrayOf(date))
        else writableDatabase.execSQL("INSERT OR REPLACE INTO daymark VALUES(?,?)", arrayOf<Any>(date, kind))
    }

    // ---- notes ----
    fun notes(subject: String): List<Note> {
        val out = ArrayList<Note>()
        readableDatabase.rawQuery("SELECT id, subject, kind, label, value FROM note WHERE subject=? ORDER BY id DESC", arrayOf(subject)).use {
            while (it.moveToNext()) out.add(Note(it.getLong(0), it.getString(1), it.getString(2), it.getString(3), it.getString(4)))
        }
        return out
    }

    fun addNote(subject: String, kind: String, label: String, value: String) {
        writableDatabase.insert("note", null, ContentValues().apply {
            put("subject", subject); put("kind", kind); put("label", label); put("value", value)
        })
    }

    fun deleteNote(id: Long) { writableDatabase.delete("note", "id=?", arrayOf(id.toString())) }

    // ---- events / exams ----
    fun events(): List<Event> {
        val out = ArrayList<Event>()
        readableDatabase.rawQuery("SELECT id, title, kind, ts FROM event ORDER BY ts", null).use {
            while (it.moveToNext()) out.add(Event(it.getLong(0), it.getString(1), it.getString(2), it.getLong(3)))
        }
        return out
    }

    fun addEvent(title: String, kind: String, ts: Long) {
        writableDatabase.insert("event", null, ContentValues().apply { put("title", title); put("kind", kind); put("ts", ts) })
    }

    fun deleteEvent(id: Long) { writableDatabase.delete("event", "id=?", arrayOf(id.toString())) }
}
