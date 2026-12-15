package com.attendly.app

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter

const val MATCH = LinearLayout.LayoutParams.MATCH_PARENT
const val WRAP = LinearLayout.LayoutParams.WRAP_CONTENT

// ---------------- small UI helpers (matte, flat) ----------------
fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()
fun Context.col(id: Int) = ContextCompat.getColor(this, id)

fun Context.label(s: String, sp: Float = 14f, mono: Boolean = false, color: Int = R.color.text): TextView =
    TextView(this).apply {
        text = s; textSize = sp; setTextColor(col(color))
        typeface = if (mono) Typeface.MONOSPACE else Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

/** Uppercase micro-label. */
fun Context.micro(s: String): TextView = label(s.uppercase(), 11f, true, R.color.muted).apply { letterSpacing = 0.1f }

/** Bold monospace number (tabular look). */
fun Context.num(s: String, sp: Float, color: Int = R.color.text): TextView =
    label(s, sp, true, color).apply { setTypeface(Typeface.MONOSPACE, Typeface.BOLD); fontFeatureSettings = "tnum" }

fun Context.pill(s: String, color: Int): TextView = label(s, 10f, true, color).apply {
    setPadding(dp(8), dp(3), dp(8), dp(3))
    background = GradientDrawable().apply {
        setColor(col(R.color.bg)); cornerRadius = dp(10).toFloat(); setStroke(dp(1), col(color))
    }
}

/** Flat two-tone progress bar. */
fun Context.bar(frac: Float, color: Int, h: Int = 6): LinearLayout {
    val f = frac.coerceIn(0f, 1f)
    return LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        addView(View(context).apply { setBackgroundColor(col(color)) }, LinearLayout.LayoutParams(0, dp(h), f * 1000f))
        addView(View(context).apply { setBackgroundColor(col(R.color.border)) }, LinearLayout.LayoutParams(0, dp(h), (1f - f) * 1000f))
    }
}

fun Context.btn(s: String, alt: Boolean = false): TextView = TextView(this).apply {
    text = s; textSize = 14f; gravity = Gravity.CENTER; isClickable = true; isFocusable = true
    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    setTextColor(col(if (alt) R.color.text else R.color.on_accent))
    setBackgroundResource(if (alt) R.drawable.bg_btn_alt else R.drawable.bg_btn)
    setPadding(dp(14), dp(10), dp(14), dp(10))
}

fun LinearLayout.card(): LinearLayout {
    val c = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundResource(R.drawable.bg_card)
        elevation = context.dp(2).toFloat()
        val p = context.dp(12); setPadding(p, p, p, p)
    }
    addView(c, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = context.dp(8) })
    return c
}

fun LinearLayout.row(): LinearLayout {
    val r = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    addView(r, LinearLayout.LayoutParams(MATCH, WRAP))
    return r
}

fun LinearLayout.hint(s: String) = addView(context.label(s, 13f, false, R.color.muted))

fun initials(n: String): String =
    n.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.take(2).joinToString("") { it.take(1).uppercase() }

// ---------------- attendance math ----------------
fun pct(p: Int, t: Int) = if (t == 0) "--" else "%.1f%%".format(100.0 * p / t)
fun okPct(p: Int, t: Int) = t == 0 || p * 4 >= 3 * t

fun advice(p: Int, t: Int): String = when {
    t == 0 -> "no data yet"
    p * 4 >= 3 * t -> { val x = (4 * p - 3 * t) / 3; if (x > 0) "can bunk $x more" else "don't miss the next one" }
    else -> "attend next ${3 * t - 4 * p} in a row"
}

// ---------------- preferences ----------------
object P {
    fun sp(c: Context): SharedPreferences = c.getSharedPreferences("attendly", Context.MODE_PRIVATE)
    fun campus(c: Context): Triple<Double, Double, Int>? {
        val s = sp(c)
        val la = s.getString("lat", null)?.toDoubleOrNull() ?: return null
        val lo = s.getString("lng", null)?.toDoubleOrNull() ?: return null
        return Triple(la, lo, s.getInt("radius", 200))
    }
}

// ---------------- notifications ----------------
object Notifier {
    private const val CH = "attendly"

    fun show(ctx: Context, id: Int, title: String, text: String, open: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, "Planick reminders", NotificationManager.IMPORTANCE_HIGH))
        val i = Intent(ctx, MainActivity::class.java).putExtra("open", open)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pi = PendingIntent.getActivity(ctx, id, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(ctx, CH).setSmallIcon(R.drawable.ic_stat).setContentTitle(title)
            .setContentText(text).setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(pi).setAutoCancel(true).build()
        nm.notify(id, n)
    }

    fun cancel(ctx: Context, id: Int) = ctx.getSystemService(NotificationManager::class.java).cancel(id)
}

// ---------------- location (native LocationManager only) ----------------
object LocationHelper {
    fun enabled(ctx: Context): Boolean {
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        return lm.isProviderEnabled(LocationManager.GPS_PROVIDER) || lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
    }

    @SuppressLint("MissingPermission")
    private fun lastKnown(lm: LocationManager): Location? =
        listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
            .mapNotNull { try { lm.getLastKnownLocation(it) } catch (e: Exception) { null } }
            .maxByOrNull { it.time }

    @SuppressLint("MissingPermission")
    fun locate(ctx: Context, timeoutMs: Long = 9000, cb: (Location?) -> Unit) {
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val provider = when {
            lm.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
            lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
            else -> null
        }
        if (provider == null) { cb(lastKnown(lm)); return }
        var done = false
        var listener: LocationListener? = null
        fun finish(l: Location?) {
            if (done) return
            done = true
            listener?.let { try { lm.removeUpdates(it) } catch (e: Exception) { } }
            cb(l ?: lastKnown(lm))
        }
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                lm.getCurrentLocation(provider, null, ctx.mainExecutor) { finish(it) }
            } else {
                val l = LocationListener { finish(it) }
                listener = l
                lm.requestSingleUpdate(provider, l, Looper.getMainLooper())
            }
        } catch (e: Exception) { finish(null) }
        Handler(Looper.getMainLooper()).postDelayed({ finish(null) }, timeoutMs)
    }
}

// ---------------- holiday gap finder ----------------
object Gaps {
    fun find(db: Db): List<String> {
        val marks = db.marks()
        val satClass = db.slots(6).isNotEmpty()
        val sunClass = db.slots(7).isNotEmpty()
        val today = LocalDate.now()
        fun off(d: LocalDate) = (d.dayOfWeek == DayOfWeek.SUNDAY && !sunClass) || marks[d.toString()] == "HOLIDAY" ||
            (d.dayOfWeek == DayOfWeek.SATURDAY && !satClass)

        val days = (-4..150).map { today.plusDays(it.toLong()) }
        class Run(val from: Int, val to: Int, val off: Boolean) { val len get() = to - from + 1 }
        val runs = ArrayList<Run>()
        var i = 0
        while (i < days.size) {
            var j = i
            val o = off(days[i])
            while (j + 1 < days.size && off(days[j + 1]) == o) j++
            runs.add(Run(i, j, o)); i = j + 1
        }
        val f = DateTimeFormatter.ofPattern("EEE d MMM")
        val fd = DateTimeFormatter.ofPattern("EEEE")
        val out = ArrayList<String>()
        for (k in 1 until runs.size - 1) {
            val r = runs[k]
            if (days[r.to] < today) continue
            if (!r.off && r.len <= 2 && runs[k - 1].off && runs[k + 1].off) {
                val total = runs[k - 1].len + r.len + runs[k + 1].len
                if (total >= 4) {
                    val names = (r.from..r.to).joinToString(" & ") { days[it].format(fd) }
                    out.add("Holiday Gap Alert: $names ${if (r.len == 1) "is" else "are"} the only working ${if (r.len == 1) "day" else "days"} " +
                        "between breaks — taking ${if (r.len == 1) "it" else "them"} off gives you a $total-day break " +
                        "(${days[runs[k - 1].from].format(f)} – ${days[runs[k + 1].to].format(f)}).")
                }
            }
            if (r.off && r.len >= 3 && (r.from..r.to).any { marks[days[it].toString()] == "HOLIDAY" }) {
                out.add("Long break: ${r.len} days off, ${days[r.from].format(f)} – ${days[r.to].format(f)}. Plan travel early.")
            }
        }
        return out
    }
}
