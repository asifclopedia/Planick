package com.attendly.app

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

data class Slot(val id: Long, val day: Int, val subject: String, val start: String, val end: String)
data class Issue(val date: String, val slotId: Long, val subject: String, val note: String, val resolved: Boolean)
data class Note(val id: Long, val subject: String, val kind: String, val label: String, val value: String)
data class Event(val id: Long, val title: String, val kind: String, val ts: Long)

/** All persistence lives here (plain SQLite, no libraries). Days: 1=Mon .. 6=Sat. */
class Db(ctx: Context) : SQLiteOpenHelper(ctx.applicationContext, "attendly.db", null, 1) {

    override fun onCreate(d: SQLiteDatabase) {
        d.execSQL("CREATE TABLE slot(id INTEGER PRIMARY KEY AUTOINCREMENT, day INTEGER, subject TEXT, start_t TEXT, end_t TEXT)")
        d.execSQL("CREATE TABLE att(date TEXT, slot_id INTEGER, subject TEXT, status INTEGER, PRIMARY KEY(date, slot_id))")
        d.execSQL("CREATE TABLE issue(date TEXT, slot_id INTEGER, subject TEXT, note TEXT DEFAULT '', resolved INTEGER DEFAULT 0, PRIMARY KEY(date, slot_id))")
        d.execSQL("CREATE TABLE daymark(date TEXT PRIMARY KEY, kind TEXT)")
        d.execSQL("CREATE TABLE note(id INTEGER PRIMARY KEY AUTOINCREMENT, subject TEXT, kind TEXT, label TEXT, value TEXT)")
        d.execSQL("CREATE TABLE event(id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT, kind TEXT, ts INTEGER)")
    }

    override fun onUpgrade(d: SQLiteDatabase, o: Int, n: Int) {}

    // ---- timetable ----
    fun addSlot(day: Int, subject: String, start: String, end: String) {
        writableDatabase.insert("slot", null, ContentValues().apply {
            put("day", day); put("subject", subject); put("start_t", start); put("end_t", end)
        })
    }

    fun deleteSlot(id: Long) { writableDatabase.delete("slot", "id=?", arrayOf(id.toString())) }

    fun slots(day: Int? = null): List<Slot> {
        val out = ArrayList<Slot>()
        val where = if (day == null) null else "day=$day"
        readableDatabase.query("slot", null, where, null, null, null, "day, start_t").use { c ->
            while (c.moveToNext()) out.add(Slot(c.getLong(0), c.getInt(1), c.getString(2), c.getString(3), c.getString(4)))
        }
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

    /** Marks every slot with no record yet as Present. Returns how many were filled. */
    fun fillUnrecorded(date: String, slots: List<Slot>): Int {
        var n = 0
        for (s in slots) if (status(date, s.id) == null) { setAttendance(date, s, true); n++ }
        return n
    }

    fun stats(): Map<String, Pair<Int, Int>> {
        val m = sortedMapOf<String, Pair<Int, Int>>()
        readableDatabase.rawQuery("SELECT subject, SUM(status), COUNT(*) FROM att GROUP BY subject", null).use {
            while (it.moveToNext()) m[it.getString(0)] = Pair(it.getInt(1), it.getInt(2))
        }
        return m
    }

    /** date -> (present, total) for dates starting with prefix (e.g. "2026-12" or a full date). */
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

    // ---- events ----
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
