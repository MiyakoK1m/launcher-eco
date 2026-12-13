package kz.minimal.launcher

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract.Instances
import java.util.Calendar
import java.util.TimeZone

data class CalEvent(
    val id: Long,
    val title: String,
    val begin: Long,
    val end: Long,
    val allDay: Boolean,
    val color: Int,
    val location: String,
    val dayStart: Long,   // локальная полночь первого дня
    val dayEnd: Long,     // локальная полночь дня ПОСЛЕ последнего (не включительно)
)

object CalendarRepo {

    fun hasPermission(c: Context) =
        c.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    /** Все события всех видимых календарей телефона (Google, Samsung, Outlook…) в диапазоне. */
    fun query(c: Context, from: Long, to: Long): List<CalEvent> {
        if (!hasPermission(c)) return emptyList()
        val b = Instances.CONTENT_URI.buildUpon()
        ContentUris.appendId(b, from - 86_400_000L)   // запас на события «весь день» (UTC)
        ContentUris.appendId(b, to + 86_400_000L)
        val proj = arrayOf(
            Instances.EVENT_ID, Instances.TITLE, Instances.BEGIN, Instances.END,
            Instances.ALL_DAY, Instances.DISPLAY_COLOR, Instances.EVENT_LOCATION
        )
        val out = ArrayList<CalEvent>()
        try {
            c.contentResolver.query(b.build(), proj, "${Instances.VISIBLE}=1", null, "${Instances.BEGIN} ASC")
                ?.use { cur ->
                    while (cur.moveToNext()) {
                        val allDay = cur.getInt(4) == 1
                        val begin = cur.getLong(2)
                        val end = maxOf(cur.getLong(3), begin)
                        val ds: Long
                        val de: Long
                        if (allDay) {
                            ds = utcToLocalDay(begin)
                            de = maxOf(utcToLocalDay(end), addDays(ds, 1))
                        } else {
                            ds = dayStart(begin)
                            de = addDays(dayStart(maxOf(begin, end - 1)), 1)
                        }
                        if (de <= from || ds >= to) continue
                        out += CalEvent(
                            id = cur.getLong(0),
                            title = cur.getString(1)?.takeIf { it.isNotBlank() } ?: "(без названия)",
                            begin = begin, end = end, allDay = allDay,
                            color = cur.getInt(5),
                            location = cur.getString(6) ?: "",
                            dayStart = ds, dayEnd = de,
                        )
                    }
                }
        } catch (_: SecurityException) {
        }
        return out
    }

    fun dayStart(t: Long): Long = Calendar.getInstance().apply {
        timeInMillis = t
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    fun addDays(t: Long, n: Int): Long = Calendar.getInstance().apply {
        timeInMillis = t
        add(Calendar.DAY_OF_MONTH, n)
    }.timeInMillis

    private fun utcToLocalDay(t: Long): Long {
        val u = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = t }
        return Calendar.getInstance().apply {
            clear()
            set(u.get(Calendar.YEAR), u.get(Calendar.MONTH), u.get(Calendar.DAY_OF_MONTH))
        }.timeInMillis
    }
}
