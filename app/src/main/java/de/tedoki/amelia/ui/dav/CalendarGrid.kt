package de.tedoki.amelia.ui.dav

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.tedoki.amelia.mail.dav.CalEvent
import de.tedoki.amelia.ui.components.GlassIconButton
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/** Grenzen der Stundenhöhe in dp: ganzer Tag auf einen Blick bis Viertelstunden lesbar. */
private const val MIN_HOUR = 24f
private const val MAX_HOUR = 200f
private val GUTTER = 50.dp
private val WEEKDAYS = listOf("Mo", "Di", "Mi", "Do", "Fr", "Sa", "So")
private val rangeFormat = SimpleDateFormat("d. MMM", Locale.GERMANY)
private val monthFormat = SimpleDateFormat("MMMM yyyy", Locale.GERMANY)
private val monthShort = SimpleDateFormat("MMM", Locale.GERMANY)

private fun weekdayName(day: Long): String {
    val c = Calendar.getInstance().apply { timeInMillis = day }
    return WEEKDAYS[(c.get(Calendar.DAY_OF_WEEK) + 5) % 7]
}

private fun dayNumber(day: Long): String =
    Calendar.getInstance().apply { timeInMillis = day }.get(Calendar.DAY_OF_MONTH).toString()

/** Aktuelle Zeit, jede halbe Minute aufgefrischt (für „heute“ und die Jetzt-Linie). */
@Composable
private fun rememberNow(): Long {
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000)
            now = System.currentTimeMillis()
        }
    }
    return now
}

/** Seitlich wischen blättert vor und zurück. */
@Composable
private fun Modifier.swipePages(onPrev: () -> Unit, onNext: () -> Unit): Modifier {
    val prev by rememberUpdatedState(onPrev)
    val next by rememberUpdatedState(onNext)
    return this.pointerInput(Unit) {
        var total = 0f
        detectHorizontalDragGestures(
            onDragStart = { total = 0f },
            onDragEnd = {
                val limit = 56.dp.toPx()
                if (total > limit) prev() else if (total < -limit) next()
            },
            onHorizontalDrag = { _, amount -> total += amount }
        )
    }
}

/** Zwei Finger auseinander oder zusammen: meldet Zoomfaktor und Höhe der Mitte zwischen den Fingern. */
@Composable
private fun Modifier.pinch(onZoom: (Float, Float) -> Unit): Modifier {
    val zoomed by rememberUpdatedState(onZoom)
    return this.pointerInput(Unit) {
        awaitEachGesture {
            var pinching = false
            // Vor dem Scrollen und Tippen auswerten, sonst schnappt sich das Raster die Finger
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.changes.count { it.pressed } >= 2) {
                    pinching = true
                    val zoom = event.calculateZoom()
                    val center = event.calculateCentroid()
                    if (zoom != 1f && zoom > 0f && center.isSpecified) zoomed(zoom, center.y)
                }
                if (pinching) event.changes.forEach { it.consume() }
            } while (event.changes.any { it.pressed })
        }
    }
}

@Composable
private fun NavRow(title: String, onPrev: () -> Unit, onToday: () -> Unit, onNext: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        GlassIconButton(Icons.Outlined.ChevronLeft, "Zurück", size = 40.dp, onClick = onPrev)
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).clickable(onClick = onToday).padding(vertical = 8.dp)
        )
        GlassIconButton(Icons.Outlined.ChevronRight, "Weiter", size = 40.dp, onClick = onNext)
    }
}

@Composable
private fun blockColor(base: Color, past: Boolean): Color =
    if (past) base.copy(alpha = 0.5f).compositeOver(MaterialTheme.colorScheme.surface) else base

private fun textOn(background: Color): Color = if (background.luminance() > 0.42f) Color(0xFF16181D) else Color.White

/** Einzeiliger farbiger Block (ganztägige Termine und Monatsansicht). */
@Composable
private fun EventChip(event: CalEvent, base: Color, past: Boolean, modifier: Modifier = Modifier) {
    val color = blockColor(base, past)
    Box(
        modifier.fillMaxWidth().height(16.dp).padding(horizontal = 1.dp, vertical = 1.dp)
            .clip(RoundedCornerShape(3.dp)).background(color).padding(horizontal = 3.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        Text(
            event.title, color = textOn(color), fontSize = 10.sp, lineHeight = 12.sp,
            maxLines = 1, softWrap = false, overflow = TextOverflow.Clip
        )
    }
}

// ===================================================================== 5 und 7 Tage

/** Zeitraster: Tage als Spalten, Stunden als Zeilen, Termine als Blöcke in ihrer Länge. */
@Composable
internal fun ColumnScope.TimeGrid(
    events: List<CalEvent>,
    colorOf: (CalEvent) -> Color,
    anchor: Long,
    count: Int,
    setAnchor: (Long) -> Unit,
    onOpen: (CalEvent) -> Unit,
    onCreate: (Long) -> Unit,
    savedHourHeight: Int,
    saveHourHeight: (Int) -> Unit
) {
    var hour by remember { mutableStateOf(savedHourHeight.toFloat().coerceIn(MIN_HOUR, MAX_HOUR)) }
    val hourHeight = hour.dp
    val scope = rememberCoroutineScope()
    LaunchedEffect(hour) {
        delay(400)
        if (hour.roundToInt() != savedHourHeight) saveHourHeight(hour.roundToInt())
    }
    val now = rememberNow()
    val today = startOfDay(now)
    val first = if (count == 7) mondayOf(anchor) else startOfDay(anchor)
    val days = remember(first, count) { (0 until count).map { addDays(first, it) } }
    val allDay = remember(events, days) { days.map { d -> eventsOn(events, d).filter { it.allDay } } }
    val minBlock = minBlockMinutes(hour)
    val blocks = remember(events, days, minBlock) { days.map { layoutDay(events, it, minBlock) } }
    val line = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f)
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val hourPx = with(LocalDensity.current) { hourHeight.toPx() }
    val scroll = rememberScrollState(initial = (hourPx * 7).toInt())
    val prev = { setAnchor(addDays(first, -count)) }
    val next = { setAnchor(addDays(first, count)) }

    NavRow(
        rangeFormat.format(Date(days.first())) + " – " + rangeFormat.format(Date(days.last())),
        prev, { setAnchor(startOfDay(System.currentTimeMillis())) }, next
    )

    Column(
        Modifier.weight(1f).fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.55f))
            .swipePages(prev, next)
    ) {
        // Kopfzeile: Monat und Woche, dann die Tage
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.width(GUTTER), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(monthShort.format(Date(days.first())), fontSize = 13.sp, maxLines = 1)
                Text("KW ${weekNumber(days.first())}", fontSize = 11.sp, color = muted, maxLines = 1)
            }
            days.forEach { d ->
                val isToday = d == today
                val color = if (isToday) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(weekdayName(d), fontSize = 13.sp, color = color, fontWeight = if (isToday) FontWeight.Bold else FontWeight.Normal)
                    Text(dayNumber(d), fontSize = 15.sp, color = color, fontWeight = if (isToday) FontWeight.Bold else FontWeight.Normal)
                }
            }
        }
        // Ganztägige Termine stehen fest über dem Zeitraster
        if (allDay.any { it.isNotEmpty() }) {
            Row(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
                Text("ganzt.", fontSize = 10.sp, color = muted, textAlign = TextAlign.Center, modifier = Modifier.width(GUTTER))
                allDay.forEach { list ->
                    Column(Modifier.weight(1f)) {
                        val visible = if (list.size > 3) list.take(2) else list
                        visible.forEach { e ->
                            EventChip(e, colorOf(e), e.end <= now, Modifier.clickable { onOpen(e) })
                        }
                        if (list.size > visible.size) {
                            Text(
                                "+${list.size - visible.size}", fontSize = 10.sp, color = muted,
                                modifier = Modifier.fillMaxWidth().clickable { onOpen(list[visible.size]) }.padding(start = 4.dp)
                            )
                        }
                    }
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(line))

        val zoom: (Float, Float) -> Unit = { factor, y ->
            val next = (hour * factor).coerceIn(MIN_HOUR, MAX_HOUR)
            // Die Uhrzeit zwischen den Fingern bleibt an ihrer Stelle
            val delta = (scroll.value + y) * (next / hour - 1f)
            hour = next
            val rest = delta - scroll.dispatchRawDelta(delta)
            if (rest > 0.5f) scope.launch {
                withFrameNanos { }
                scroll.dispatchRawDelta(rest)
            }
        }
        Row(Modifier.weight(1f).fillMaxWidth().pinch(zoom).verticalScroll(scroll)) {
            Box(Modifier.width(GUTTER).height(hourHeight * 24)) {
                for (h in 1..23) {
                    Text(
                        "%02d:00".format(h), fontSize = 12.sp, lineHeight = 16.sp, color = muted, textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().offset(y = hourHeight * h - 8.dp)
                    )
                }
            }
            days.forEachIndexed { index, day ->
                val create by rememberUpdatedState(onCreate)
                val currentHourPx by rememberUpdatedState(hourPx)
                BoxWithConstraints(
                    Modifier.weight(1f).height(hourHeight * 24)
                        .drawBehind {
                            val stroke = 1.dp.toPx()
                            drawLine(line, Offset(0f, 0f), Offset(0f, size.height), stroke)
                            for (h in 1..23) drawLine(line, Offset(0f, hourPx * h), Offset(size.width, hourPx * h), stroke)
                            // Stark vergrößert helfen Linien zur halben Stunde
                            if (hour >= 100f) for (h in 0..23) {
                                drawLine(line.copy(alpha = 0.07f), Offset(0f, hourPx * (h + 0.5f)), Offset(size.width, hourPx * (h + 0.5f)), stroke)
                            }
                        }
                        .pointerInput(day) {
                            // Freie Stelle antippen: neuer Termin zur halben Stunde
                            detectTapGestures { p ->
                                val half = (p.y / currentHourPx * 2).toInt().coerceIn(0, 47)
                                create(atMinute(day, half * 30))
                            }
                        }
                ) {
                    val full = maxWidth
                    blocks[index].forEach { b ->
                        val width = full / b.columns
                        val color = blockColor(colorOf(b.event), b.event.end <= now)
                        Box(
                            Modifier
                                .offset(x = width * b.column, y = hourHeight * (b.startMin / 60f))
                                .width(width)
                                .height(hourHeight * ((b.endMin - b.startMin) / 60f))
                                .padding(start = 1.dp, end = 1.dp, bottom = 1.dp)
                                .clip(RoundedCornerShape(5.dp))
                                .background(color)
                                .clickable { onOpen(b.event) }
                                .padding(horizontal = 3.dp, vertical = 2.dp)
                        ) {
                            Text(
                                b.event.title, color = textOn(color), fontSize = 11.sp, lineHeight = 13.sp,
                                maxLines = ((hour * (b.endMin - b.startMin) / 60f - 5f) / 13f).toInt().coerceIn(1, 20), overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    if (day == today) {
                        val y = hourHeight * (minuteOfDay(now) / 60f)
                        val mark = MaterialTheme.colorScheme.onSurface
                        Box(Modifier.offset(y = y - 1.dp).fillMaxWidth().height(2.dp).background(mark))
                        Box(Modifier.offset(x = (-4).dp, y = y - 4.dp).size(8.dp).clip(CircleShape).background(mark))
                    }
                }
            }
        }
    }
}

// ===================================================================== Monat

/** Monatsraster über die ganze Höhe, Termine als farbige Blöcke im jeweiligen Tag. */
@Composable
internal fun ColumnScope.MonthGrid(
    events: List<CalEvent>,
    colorOf: (CalEvent) -> Color,
    anchor: Long,
    setAnchor: (Long) -> Unit,
    onDay: (Long) -> Unit
) {
    val now = rememberNow()
    val today = startOfDay(now)
    val month = monthStart(anchor)
    val nextMonth = addMonths(anchor, 1)
    val (gridStart, weeks) = remember(month) { monthGrid(month) }
    val cells = remember(events, gridStart, weeks) {
        (0 until weeks * 7).map { i -> addDays(gridStart, i).let { d -> d to eventsOn(events, d) } }
    }
    val line = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f)
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val prev = { setAnchor(addMonths(anchor, -1)) }
    val next = { setAnchor(addMonths(anchor, 1)) }

    NavRow(monthFormat.format(Date(month)), prev, { setAnchor(startOfDay(System.currentTimeMillis())) }, next)

    Column(
        Modifier.weight(1f).fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.55f))
            .swipePages(prev, next)
    ) {
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
            Text("KW", fontSize = 11.sp, color = muted, textAlign = TextAlign.Center, modifier = Modifier.width(26.dp))
            WEEKDAYS.forEach { Text(it, fontSize = 13.sp, textAlign = TextAlign.Center, modifier = Modifier.weight(1f)) }
        }
        for (w in 0 until weeks) {
            Row(
                Modifier.weight(1f).fillMaxWidth()
                    .drawBehind { drawLine(line, Offset(0f, 0f), Offset(size.width, 0f), 1.dp.toPx()) }
            ) {
                Text(
                    weekNumber(cells[w * 7].first).toString(), fontSize = 11.sp, color = muted, textAlign = TextAlign.Center,
                    modifier = Modifier.width(26.dp).padding(top = 5.dp)
                )
                for (i in 0 until 7) {
                    val (day, list) = cells[w * 7 + i]
                    val inMonth = day >= month && day < nextMonth
                    val isToday = day == today
                    BoxWithConstraints(
                        Modifier.weight(1f).fillMaxHeight()
                            .drawBehind { drawLine(line, Offset(0f, 0f), Offset(0f, size.height), 1.dp.toPx()) }
                            .clickable { onDay(day) }
                    ) {
                        // So viele Blöcke zeigen, wie in die Zelle passen
                        val fit = ((maxHeight - 26.dp) / 16.dp).toInt().coerceAtLeast(0)
                        val visible = if (list.size > fit) list.take((fit - 1).coerceAtLeast(0)) else list
                        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Top) {
                            Box(
                                Modifier.padding(vertical = 2.dp).size(22.dp).clip(CircleShape)
                                    .background(if (isToday) MaterialTheme.colorScheme.primary else Color.Transparent),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    dayNumber(day), fontSize = 12.sp, lineHeight = 14.sp,
                                    fontWeight = if (isToday) FontWeight.Bold else FontWeight.Normal,
                                    color = when {
                                        isToday -> MaterialTheme.colorScheme.onPrimary
                                        inMonth -> MaterialTheme.colorScheme.onSurface
                                        else -> muted.copy(alpha = 0.5f)
                                    }
                                )
                            }
                            visible.forEach { e -> EventChip(e, colorOf(e), e.end <= now) }
                            if (list.size > visible.size) {
                                Text("+${list.size - visible.size}", fontSize = 10.sp, lineHeight = 12.sp, color = muted)
                            }
                        }
                    }
                }
            }
        }
    }
}
