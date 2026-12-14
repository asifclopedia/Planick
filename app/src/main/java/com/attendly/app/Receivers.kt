package com.attendly.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.os.Build
import java.time.LocalDate
import java.util.Calendar

/** Schedules the five recurring alarms. Each alarm re-arms itself when it fires. */
object Scheduler {
    const val NOON = "attendly.NOON"
    const val SIX = "attendly.SIX_PM"
    const val SUN = "attendly.SUNDAY_7PM"
    const val ELEVEN = "attendly.ELEVEN_PM"
    const val FALLBACK = "attendly.FALLBACK_1155"

    private class Spec(val action: String, val hour: Int, val min: Int, val dow: Int?)
    private val specs = listOf(
        Spec(NOON, 12, 0, null), Spec(SIX, 18, 0, null), Spec(SUN, 19, 0, Calendar.SUNDAY),
        Spec(ELEVEN, 23, 0, null), Spec(FALLBACK, 23, 55, null)
    )

    fun scheduleAll(ctx: Context) = specs.forEach { set(ctx, it) }
    fun again(ctx: Context, action: String) = specs.firstOrNull { it.action == action }?.let { set(ctx, it) }

    private fun nextTime(h: Int, m: Int, dow: Int?): Long {
        val c = Calendar.getInstance()
        c.set(Calendar.HOUR_OF_DAY, h); c.set(Calendar.MINUTE, m); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0)
        if (dow != null) c.set(Calendar.DAY_OF_WEEK, dow)
        val now = System.currentTimeMillis() + 1000
        while (c.timeInMillis <= now) c.add(Calendar.DAY_OF_YEAR, if (dow != null) 7 else 1)
        return c.timeInMillis
    }

    private fun set(ctx: Context, s: Spec) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getBroadcast(ctx, s.action.hashCode(),
            Intent(ctx, AlarmReceiver::class.java).setAction(s.action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val t = nextTime(s.hour, s.min, s.dow)
        try {
            if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms())
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi) // inexact until user grants exact alarms
        } catch (e: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi)
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) { Scheduler.scheduleAll(ctx) }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val a = intent.action ?: return
        Scheduler.again(ctx, a)
        val db = Db(ctx)
        val today = LocalDate.now()
        val ds = today.toString()
        val slots = if (db.mark(ds) == "HOLIDAY") emptyList() else db.slots(today.dayOfWeek.value)

        when (a) {
            Scheduler.NOON -> {
                if (slots.isEmpty()) return
                val pr = goAsync()
                noonCheck(ctx, db, ds, slots) { pr.finish() }
            }
            Scheduler.ELEVEN -> if (slots.isNotEmpty())
                Notifier.show(ctx, 11, "Attendance", "Update your attendance — tap to check or uncheck today's lectures.", "checklist")
            Scheduler.FALLBACK -> if (slots.isNotEmpty() && P.sp(ctx).getString("submitted", null) != ds) {
                db.fillUnrecorded(ds, slots)
                Notifier.cancel(ctx, 11)
                Notifier.show(ctx, 12, "Attendance auto-filled", "No response by 11:55 PM — unconfirmed lectures were marked Present.", "dash")
            }
            Scheduler.SIX -> {
                val n = db.unresolvedCount()
                if (n > 0) Notifier.show(ctx, 16, "Missed lectures",
                    "You have $n unresolved lecture note issues to clear today.", "issues")
            }
            Scheduler.SUN -> Notifier.show(ctx, 17, "Weekly check-in",
                "Any upcoming tests, submissions, or events this week? Tap to feed them into your schedule.", "events")
        }
    }

    private fun noonCheck(ctx: Context, db: Db, ds: String, slots: List<Slot>, done: () -> Unit) {
        val campus = P.campus(ctx)
        if (campus == null) {
            Notifier.show(ctx, 10, "Set your campus", "Open Attendly and set campus coordinates so attendance can be auto-marked.", "dash")
            done(); return
        }
        if (ctx.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            Notifier.show(ctx, 10, "Location permission needed", "Grant location (Allow all the time) so the 12:00 PM check can run.", "dash")
            done(); return
        }
        if (!LocationHelper.enabled(ctx))
            Notifier.show(ctx, 13, "Location is off", "Turn on GPS/location so the 12:00 PM attendance check works.", "dash")
        LocationHelper.locate(ctx) { loc ->
            if (loc == null) {
                Notifier.show(ctx, 10, "No location fix", "Couldn't read your location at 12:00 PM. You can confirm attendance at 11 PM.", "dash")
            } else {
                val r = FloatArray(1)
                Location.distanceBetween(loc.latitude, loc.longitude, campus.first, campus.second, r)
                if (r[0] <= campus.third) {
                    for (s in slots) if (db.status(ds, s.id) == null) db.setAttendance(ds, s, true)
                    Notifier.show(ctx, 10, "On campus", "${slots.size} lecture(s) marked Present for today.", "dash")
                }
            }
            done()
        }
    }
}
