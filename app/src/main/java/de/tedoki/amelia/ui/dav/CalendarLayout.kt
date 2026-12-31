package de.tedoki.amelia.ui.dav

import de.tedoki.amelia.mail.dav.CalEvent
import java.util.Calendar

/** Reine Rechenlogik der Rasteransichten (ohne Compose, dadurch einzeln testbar). */
internal data class DayBlock(
    val event: CalEvent,
    val startMin: Int,
    val endMin: Int,
    val column: Int,
    val columns: Int
)

internal const val DAY_MINUTES = 24 * 60

/** Kürzere Termine werden so hoch gezeichnet, dass der Titel lesbar bleibt (abhängig vom Zoom). */
internal fun minBlockMinutes(hourHeight: Float): Int = kotlin.math.ceil(17f / hourHeight * 60).toInt().coerceIn(10, 45)

internal fun startOfDay(ms: Long): Long = Calendar.getInstance().apply {
    timeInMillis = ms
    set(Calendar.HOUR_OF_DAY, 0)
    set(Calendar.MINUTE, 0)
    set(Calendar.SECOND, 0)
    set(Calendar.MILLISECOND, 0)
}.timeInMillis

internal fun addDays(ms: Long, n: Int): Long = Calendar.getInstance().apply {
    timeInMillis = ms
    add(Calendar.DAY_OF_YEAR, n)
}.timeInMillis

internal fun monthStart(ms: Long): Long = startOfDay(
    Calendar.getInstance().apply {
        timeInMillis = ms
        set(Calendar.DAY_OF_MONTH, 1)
    }.timeInMillis
)

internal fun addMonths(ms: Long, n: Int): Long = Calendar.getInstance().apply {
    timeInMillis = monthStart(ms)
    add(Calendar.MONTH, n)
}.timeInMillis

internal fun mondayOf(ms: Long): Long {
    val c = Calendar.getInstance().apply { timeInMillis = ms }
    return addDays(startOfDay(ms), -((c.get(Calendar.DAY_OF_WEEK) + 5) % 7))
}

/** Kalenderwoche nach ISO 8601 (Woche beginnt am Montag). */
internal fun weekNumber(ms: Long): Int = Calendar.getInstance().apply {
    firstDayOfWeek = Calendar.MONDAY
    minimalDaysInFirstWeek = 4
    timeInMillis = ms
}.get(Calendar.WEEK_OF_YEAR)

/** Montag der ersten Rasterzeile und Anzahl der Wochen für die Monatsansicht. */
internal fun monthGrid(ms: Long): Pair<Long, Int> {
    val first = monthStart(ms)
    val c = Calendar.getInstance().apply { timeInMillis = first }
    val offset = (c.get(Calendar.DAY_OF_WEEK) + 5) % 7
    val length = c.getActualMaximum(Calendar.DAY_OF_MONTH)
    return addDays(first, -offset) to (offset + length + 6) / 7
}

internal fun minuteOfDay(ms: Long): Int {
    val c = Calendar.getInstance().apply { timeInMillis = ms }
    return c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE)
}

/** Zeitpunkt am Tag [day] zur angegebenen Minute (Uhrzeit, auch bei Zeitumstellung richtig). */
internal fun atMinute(day: Long, minute: Int): Long = Calendar.getInstance().apply {
    timeInMillis = day
    set(Calendar.HOUR_OF_DAY, minute / 60)
    set(Calendar.MINUTE, minute % 60)
}.timeInMillis

internal fun eventsOn(events: List<CalEvent>, day: Long): List<CalEvent> {
    val end = addDays(day, 1)
    return events
        .filter { (it.start < end && it.end > day) || (it.start == it.end && it.start >= day && it.start < end) }
        .sortedWith(compareBy({ !it.allDay }, { it.start }))
}

/** Ordnet die Termine eines Tages an; gleichzeitige Termine teilen sich die Spaltenbreite. */
internal fun layoutDay(events: List<CalEvent>, day: Long, minBlock: Int = 25): List<DayBlock> {
    val dayEnd = addDays(day, 1)
    class Item(val e: CalEvent, val s: Int, val t: Int) { var col = 0 }

    val items = eventsOn(events, day).filter { !it.allDay }.map { e ->
        val rawStart = if (e.start <= day) 0 else minuteOfDay(e.start)
        val s = rawStart.coerceAtMost(DAY_MINUTES - minBlock)
        val t = if (e.end >= dayEnd) DAY_MINUTES else minuteOfDay(e.end)
        Item(e, s, t.coerceIn(s + minBlock, DAY_MINUTES))
    }.sortedWith(compareBy({ it.s }, { -it.t }))

    val out = ArrayList<DayBlock>()
    var group = ArrayList<Item>()
    var groupEnd = -1
    fun flush() {
        val columns = (group.maxOfOrNull { it.col } ?: 0) + 1
        group.forEach { out += DayBlock(it.e, it.s, it.t, it.col, columns) }
        group = ArrayList()
    }
    for (item in items) {
        if (group.isNotEmpty() && item.s >= groupEnd) flush()
        if (group.isEmpty()) groupEnd = -1
        val busy = group.filter { it.t > item.s }.map { it.col }.toSet()
        var col = 0
        while (col in busy) col++
        item.col = col
        group.add(item)
        groupEnd = maxOf(groupEnd, item.t)
    }
    if (group.isNotEmpty()) flush()
    return out
}
