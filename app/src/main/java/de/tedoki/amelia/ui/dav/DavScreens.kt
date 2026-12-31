package de.tedoki.amelia.ui.dav

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Contacts
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.tedoki.amelia.data.DavState
import de.tedoki.amelia.data.db.Account
import de.tedoki.amelia.mail.dav.CalEvent
import de.tedoki.amelia.mail.dav.ContactInput
import de.tedoki.amelia.mail.dav.DavCollection
import de.tedoki.amelia.mail.dav.DavContact
import de.tedoki.amelia.mail.dav.EventInput
import de.tedoki.amelia.mail.net.friendlyMessage
import de.tedoki.amelia.ui.AmeliaViewModel
import de.tedoki.amelia.ui.ComposeArgs
import de.tedoki.amelia.ui.ComposeMode
import de.tedoki.amelia.ui.Screen
import de.tedoki.amelia.ui.components.AccountDot
import de.tedoki.amelia.ui.components.EmptyState
import de.tedoki.amelia.ui.components.GlassIconButton
import de.tedoki.amelia.ui.components.MorphFab
import de.tedoki.amelia.ui.components.MorphLoader
import de.tedoki.amelia.ui.components.Pill
import de.tedoki.amelia.ui.theme.glass
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val dayFormat = SimpleDateFormat("EEEE, d. MMMM yyyy", Locale.GERMANY)
private val dateFormat = SimpleDateFormat("EEE, d. MMM yyyy", Locale.GERMANY)
private val timeFormat = SimpleDateFormat("HH:mm", Locale.GERMANY)

@Composable
private fun DavTopBar(title: String, onBack: () -> Unit, actions: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        GlassIconButton(Icons.AutoMirrored.Outlined.ArrowBack, "Zurück", onClick = onBack)
        Spacer(Modifier.width(14.dp))
        Text(title, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
        actions()
    }
}

private fun startOfDay(ms: Long): Long = java.util.Calendar.getInstance().apply {
    timeInMillis = ms
    set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0)
    set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
}.timeInMillis

private fun pickDate(context: Context, current: Long, onPicked: (Long) -> Unit) {
    val c = java.util.Calendar.getInstance().apply { timeInMillis = current }
    DatePickerDialog(
        context,
        { _, y, m, d ->
            val n = java.util.Calendar.getInstance().apply { timeInMillis = current; set(y, m, d) }
            onPicked(n.timeInMillis)
        },
        c.get(java.util.Calendar.YEAR), c.get(java.util.Calendar.MONTH), c.get(java.util.Calendar.DAY_OF_MONTH)
    ).show()
}

private fun pickTime(context: Context, current: Long, onPicked: (Long) -> Unit) {
    val c = java.util.Calendar.getInstance().apply { timeInMillis = current }
    TimePickerDialog(
        context,
        { _, h, min ->
            val n = java.util.Calendar.getInstance().apply {
                timeInMillis = current; set(java.util.Calendar.HOUR_OF_DAY, h); set(java.util.Calendar.MINUTE, min)
            }
            onPicked(n.timeInMillis)
        },
        c.get(java.util.Calendar.HOUR_OF_DAY), c.get(java.util.Calendar.MINUTE), true
    ).show()
}

// ===================================================================== Kalender

@Composable
fun CalendarScreen(vm: AmeliaViewModel) {
    val events by vm.dav.events.collectAsState()
    val status by vm.dav.status.collectAsState()
    val accounts by vm.accounts.collectAsState()
    val calendars by vm.dav.calendars.collectAsState()
    val scope = rememberCoroutineScope()
    var past by remember { mutableStateOf(false) }
    var mode by remember { mutableStateOf(CalMode.LIST) }
    var anchor by remember { mutableStateOf(startOfDay(System.currentTimeMillis())) }
    var editing by remember { mutableStateOf<CalEvent?>(null) }
    var creating by remember { mutableStateOf(false) }
    val loading = status.values.any { it.state == DavState.LOADING }

    LaunchedEffect(Unit) { vm.dav.refreshAll(5 * 60_000L) }

    val today = startOfDay(System.currentTimeMillis())
    val shown = remember(events, past, today) {
        if (past) events.filter { it.end <= today && it.start < today }.sortedByDescending { it.start }
        else events.filter { it.end > today || it.start >= today }.sortedBy { it.start }
    }
    val rows = remember(shown) {
        val out = ArrayList<Any>()
        var lastDay = -1L
        for (e in shown) {
            val d = startOfDay(e.start)
            if (d != lastDay) { out += dayFormat.format(Date(d)); lastDay = d }
            out += e
        }
        out
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            DavTopBar("Kalender", { vm.pop() }) {
                if (loading) MorphLoader(size = 28.dp) else GlassIconButton(Icons.Outlined.Refresh, "Neu laden") {
                    scope.launch { vm.dav.refreshAll() }
                }
            }
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Pill("Liste", mode == CalMode.LIST) { mode = CalMode.LIST }
                Pill("5 Tage", mode == CalMode.DAYS5) { mode = CalMode.DAYS5 }
                Pill("7 Tage", mode == CalMode.DAYS7) { mode = CalMode.DAYS7 }
                Pill("Monat", mode == CalMode.MONTH) { mode = CalMode.MONTH }
                if (mode == CalMode.LIST) {
                    Spacer(Modifier.width(8.dp))
                    Pill("Anstehend", !past) { past = false }
                    Pill("Vergangen", past) { past = true }
                }
            }
            if (mode == CalMode.LIST) {
            if (rows.isEmpty()) {
                val problem = status.values.firstOrNull { it.state == DavState.ERROR || it.state == DavState.NONE }
                EmptyState(
                    Icons.Outlined.CalendarMonth,
                    if (calendars.isEmpty()) "Kein Kalender verbunden" else "Keine Termine",
                    when {
                        loading -> "Wird geladen …"
                        calendars.isEmpty() && problem != null -> problem.message
                        calendars.isEmpty() -> "Wenn dein Mail-Anbieter Kalender anbietet (z. B. Posteo oder mailbox.org), erscheinen sie hier automatisch. Unter Einstellungen → Kalender & Kontakte lässt sich das prüfen."
                        past -> "In den letzten 30 Tagen gab es keine Termine."
                        else -> "Tippe auf „Termin“, um einen neuen anzulegen."
                    },
                    Modifier.padding(top = 40.dp)
                )
            } else {
                LazyColumn(Modifier.weight(1f).padding(horizontal = 14.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 110.dp)) {
                    items(rows) { row ->
                        if (row is String) {
                            Text(
                                row, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(start = 8.dp, top = 18.dp, bottom = 6.dp)
                            )
                        } else {
                            val e = row as CalEvent
                            EventRow(e, accounts?.firstOrNull { it.id == e.accountId }?.color) { editing = e }
                        }
                    }
                }
            }
            } else if (calendars.isEmpty()) {
                EmptyState(
                    Icons.Outlined.CalendarMonth, "Kein Kalender verbunden",
                    status.values.firstOrNull { it.state == DavState.ERROR || it.state == DavState.NONE }?.message
                        ?: "Wenn dein Mail-Anbieter Kalender anbietet, erscheinen sie hier automatisch.",
                    Modifier.padding(top = 40.dp)
                )
            } else if (mode == CalMode.MONTH) {
                MonthView(events, accounts, anchor, { anchor = it }) { editing = it }
            } else {
                DaysView(events, accounts, anchor, if (mode == CalMode.DAYS5) 5 else 7, { anchor = it }) { editing = it }
            }
        }
        if (calendars.isNotEmpty()) {
            MorphFab(
                Icons.Outlined.Add, "Termin",
                Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(20.dp)
            ) { creating = true }
        }
    }

    if (creating) EventEditor(vm, null) { creating = false }
    editing?.let { e -> EventEditor(vm, e) { editing = null } }
}

private enum class CalMode { LIST, DAYS5, DAYS7, MONTH }

private fun addDays(ms: Long, n: Int): Long = java.util.Calendar.getInstance().apply {
    timeInMillis = ms; add(java.util.Calendar.DAY_OF_YEAR, n)
}.timeInMillis

private fun addMonths(ms: Long, n: Int): Long = java.util.Calendar.getInstance().apply {
    timeInMillis = ms; set(java.util.Calendar.DAY_OF_MONTH, 1); add(java.util.Calendar.MONTH, n)
}.timeInMillis

private fun eventsOn(events: List<CalEvent>, day: Long): List<CalEvent> {
    val end = addDays(day, 1)
    return events.filter { (it.start < end && it.end > day) || (it.start == it.end && it.start >= day && it.start < end) }
        .sortedWith(compareBy({ !it.allDay }, { it.start }))
}

private val rangeFormat = SimpleDateFormat("d. MMM", Locale.GERMANY)
private val monthFormat = SimpleDateFormat("MMMM yyyy", Locale.GERMANY)
private val weekdayFormat = SimpleDateFormat("EEEE, d. MMMM", Locale.GERMANY)

@Composable
private fun NavRow(title: String, onPrev: () -> Unit, onToday: () -> Unit, onNext: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        GlassIconButton(Icons.Outlined.ChevronLeft, "Zurück", size = 40.dp, onClick = onPrev)
        Text(
            title, style = MaterialTheme.typography.titleMedium, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            modifier = Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).clickable(onClick = onToday).padding(vertical = 8.dp)
        )
        GlassIconButton(Icons.Outlined.ChevronRight, "Weiter", size = 40.dp, onClick = onNext)
    }
}

@Composable
private fun ColumnScope.DaysView(
    events: List<CalEvent>, accounts: List<Account>?, anchor: Long, count: Int,
    setAnchor: (Long) -> Unit, onOpen: (CalEvent) -> Unit
) {
    val today = startOfDay(System.currentTimeMillis())
    // Wochenansicht beginnt am Montag, 5-Tage-Ansicht am gewählten Tag
    val first = if (count == 7) java.util.Calendar.getInstance().apply {
        timeInMillis = anchor
        val back = (get(java.util.Calendar.DAY_OF_WEEK) + 5) % 7
        add(java.util.Calendar.DAY_OF_YEAR, -back)
    }.timeInMillis else anchor
    val days = (0 until count).map { addDays(first, it) }
    NavRow(
        rangeFormat.format(Date(days.first())) + " – " + rangeFormat.format(Date(days.last())),
        { setAnchor(addDays(anchor, -count)) }, { setAnchor(today) }, { setAnchor(addDays(anchor, count)) }
    )
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 14.dp).navigationBarsPadding().padding(bottom = 90.dp)) {
        days.forEach { d ->
            val list = eventsOn(events, d)
            Text(
                weekdayFormat.format(Date(d)),
                style = MaterialTheme.typography.titleSmall,
                color = if (d == today) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = if (d == today) FontWeight.Bold else FontWeight.Normal,
                modifier = Modifier.padding(start = 8.dp, top = 14.dp, bottom = 4.dp)
            )
            if (list.isEmpty()) {
                Text("–", color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(start = 8.dp))
            } else {
                list.forEach { e -> EventRow(e, accounts?.firstOrNull { it.id == e.accountId }?.color) { onOpen(e) } }
            }
        }
    }
}

@Composable
private fun ColumnScope.MonthView(
    events: List<CalEvent>, accounts: List<Account>?, anchor: Long,
    setAnchor: (Long) -> Unit, onOpen: (CalEvent) -> Unit
) {
    val today = startOfDay(System.currentTimeMillis())
    var selected by remember { mutableStateOf(today) }
    val monthStart = java.util.Calendar.getInstance().apply {
        timeInMillis = anchor; set(java.util.Calendar.DAY_OF_MONTH, 1)
        set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
    }
    val month = monthStart.get(java.util.Calendar.MONTH)
    val offset = (monthStart.get(java.util.Calendar.DAY_OF_WEEK) + 5) % 7
    val gridStart = addDays(monthStart.timeInMillis, -offset)
    val weeks = run {
        val len = monthStart.getActualMaximum(java.util.Calendar.DAY_OF_MONTH)
        (offset + len + 6) / 7
    }
    NavRow(
        monthFormat.format(Date(monthStart.timeInMillis)),
        { setAnchor(addMonths(anchor, -1)) },
        { setAnchor(today); selected = today },
        { setAnchor(addMonths(anchor, 1)) }
    )
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 14.dp).navigationBarsPadding().padding(bottom = 90.dp)) {
        Row(Modifier.fillMaxWidth()) {
            listOf("Mo", "Di", "Mi", "Do", "Fr", "Sa", "So").forEach {
                Text(
                    it, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                )
            }
        }
        for (w in 0 until weeks) {
            Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                for (i in 0 until 7) {
                    val day = addDays(gridStart, w * 7 + i)
                    val cal = java.util.Calendar.getInstance().apply { timeInMillis = day }
                    val inMonth = cal.get(java.util.Calendar.MONTH) == month
                    val count = eventsOn(events, day).size
                    val isSel = day == selected
                    Column(
                        Modifier.weight(1f).height(52.dp).padding(2.dp).clip(RoundedCornerShape(14.dp))
                            .background(
                                when {
                                    isSel -> MaterialTheme.colorScheme.primary
                                    day == today -> MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                                    else -> androidx.compose.ui.graphics.Color.Transparent
                                }
                            )
                            .clickable { selected = day },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text(
                            cal.get(java.util.Calendar.DAY_OF_MONTH).toString(),
                            color = when {
                                isSel -> MaterialTheme.colorScheme.onPrimary
                                inMonth -> MaterialTheme.colorScheme.onSurface
                                else -> MaterialTheme.colorScheme.outline
                            },
                            fontWeight = if (day == today) FontWeight.Bold else FontWeight.Normal
                        )
                        Row(Modifier.height(8.dp), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
                            repeat(minOf(count, 3)) {
                                Box(
                                    Modifier.size(5.dp).clip(CircleShape).background(
                                        if (isSel) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.primary
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }
        Text(
            weekdayFormat.format(Date(selected)), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 8.dp, top = 16.dp, bottom = 4.dp)
        )
        val list = eventsOn(events, selected)
        if (list.isEmpty()) Text("Keine Termine", color = MaterialTheme.colorScheme.outline, modifier = Modifier.padding(start = 8.dp))
        list.forEach { e -> EventRow(e, accounts?.firstOrNull { it.id == e.accountId }?.color) { onOpen(e) } }
    }
}

@Composable
private fun EventRow(e: CalEvent, color: Int?, onClick: () -> Unit) {
    val whenText = if (e.allDay) "Ganztägig"
    else timeFormat.format(Date(e.start)) + if (e.end > e.start) " – " + timeFormat.format(Date(e.end)) else ""
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp).glass(RoundedCornerShape(22.dp)).clickable(onClick = onClick).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (color != null) { AccountDot(color, size = 10.dp); Spacer(Modifier.width(12.dp)) }
        Column(Modifier.weight(1f)) {
            Text(e.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                whenText + if (e.recurring) " · wiederholt sich" else "",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (e.location.isNotBlank()) {
                Text(e.location, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun EventEditor(vm: AmeliaViewModel, existing: CalEvent?, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val calendars by vm.dav.calendars.collectAsState()
    val accounts by vm.accounts.collectAsState()
    var chosen by remember {
        mutableStateOf(
            calendars.firstOrNull { existing != null && it.first == existing.accountId && it.second.url == existing.calendarUrl }
                ?: calendars.firstOrNull()
        )
    }
    var title by remember { mutableStateOf(existing?.title?.takeIf { it != "(Ohne Titel)" }.orEmpty()) }
    var location by remember { mutableStateOf(existing?.location.orEmpty()) }
    var notes by remember { mutableStateOf(existing?.description.orEmpty()) }
    var allDay by remember { mutableStateOf(existing?.allDay ?: false) }
    val firstStart = remember {
        existing?.start ?: java.util.Calendar.getInstance().apply {
            add(java.util.Calendar.HOUR_OF_DAY, 1); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis
    }
    var start by remember { mutableStateOf(firstStart) }
    var end by remember {
        mutableStateOf(
            when {
                existing == null -> firstStart + 3_600_000L
                existing.allDay -> (existing.end - 1).coerceAtLeast(existing.start)
                else -> existing.end
            }
        )
    }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val recurring = existing?.recurring == true

    fun setStart(v: Long) {
        val length = (end - start).coerceAtLeast(0)
        start = v
        end = v + length
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(if (existing == null) "Neuer Termin" else "Termin") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(title, { title = it }, label = { Text("Titel") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (recurring) {
                    Text(
                        "Dieser Termin wiederholt sich. Zeiten lassen sich hier nicht ändern, Titel, Ort und Notizen schon (gilt für die ganze Serie).",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Ganztägig", Modifier.weight(1f))
                        Switch(allDay, { allDay = it })
                    }
                    Text("Beginn", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Pill(dateFormat.format(Date(start)), false) { pickDate(context, start) { setStart(it) } }
                        if (!allDay) Pill(timeFormat.format(Date(start)), false) { pickTime(context, start) { setStart(it) } }
                    }
                    Text("Ende", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Pill(dateFormat.format(Date(end)), false) { pickDate(context, end) { end = maxOf(it, if (allDay) startOfDay(start) else start) } }
                        if (!allDay) Pill(timeFormat.format(Date(end)), false) { pickTime(context, end) { end = maxOf(it, start) } }
                    }
                }
                OutlinedTextField(location, { location = it }, label = { Text("Ort") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(notes, { notes = it }, label = { Text("Notizen") }, minLines = 2, maxLines = 5, modifier = Modifier.fillMaxWidth())
                if (existing == null && calendars.size > 1) {
                    Box {
                        val c = chosen
                        Pill(
                            if (c == null) "Kalender wählen" else c.second.name + " · " + (accounts?.firstOrNull { it.id == c.first }?.label.orEmpty()),
                            true
                        ) { menu = true }
                        DropdownMenu(menu, { menu = false }) {
                            calendars.forEach { (accountId, cal) ->
                                DropdownMenuItem(
                                    text = { Text(cal.name + " · " + accounts?.firstOrNull { it.id == accountId }?.label.orEmpty()) },
                                    onClick = { chosen = accountId to cal; menu = false }
                                )
                            }
                        }
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                if (busy) MorphLoader(size = 28.dp)
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy,
                onClick = {
                    val target = chosen
                    if (title.isBlank()) { error = "Bitte einen Titel eingeben."; return@TextButton }
                    if (target == null) { error = "Kein Kalender verfügbar."; return@TextButton }
                    busy = true
                    error = null
                    scope.launch {
                        try {
                            val input = EventInput(
                                title.trim(),
                                if (allDay) startOfDay(start) else start,
                                if (allDay) startOfDay(end) else maxOf(end, start),
                                allDay, location.trim(), notes.trim()
                            )
                            vm.dav.saveEvent(existing?.accountId ?: target.first, target.second.let { c ->
                                if (existing != null) DavCollection(existing.calendarUrl, c.name, c.kind) else c
                            }, existing, input)
                            onDismiss()
                        } catch (e: Throwable) {
                            if (e is kotlinx.coroutines.CancellationException) throw e
                            error = e.friendlyMessage()
                            busy = false
                        }
                    }
                }
            ) { Text("Speichern") }
        },
        dismissButton = {
            Row {
                if (existing != null) TextButton(enabled = !busy, onClick = { confirmDelete = true }) {
                    Text("Löschen", color = MaterialTheme.colorScheme.error)
                }
                TextButton(enabled = !busy, onClick = onDismiss) { Text("Abbrechen") }
            }
        }
    )

    if (confirmDelete && existing != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Termin löschen?") },
            text = { Text(if (recurring) "Der Termin wiederholt sich. Die ganze Serie wird gelöscht." else "„${existing.title}“ wird auch auf dem Server gelöscht.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    busy = true
                    scope.launch {
                        try {
                            vm.dav.deleteEvent(existing)
                            onDismiss()
                        } catch (e: Throwable) {
                            if (e is kotlinx.coroutines.CancellationException) throw e
                            error = e.friendlyMessage()
                            busy = false
                        }
                    }
                }) { Text("Löschen", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Abbrechen") } }
        )
    }
}

// ===================================================================== Kontakte

@Composable
fun ContactsScreen(vm: AmeliaViewModel) {
    val contacts by vm.dav.contacts.collectAsState()
    val status by vm.dav.status.collectAsState()
    val books by vm.dav.books.collectAsState()
    val accounts by vm.accounts.collectAsState()
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf<DavContact?>(null) }
    var creating by remember { mutableStateOf(false) }
    val loading = status.values.any { it.state == DavState.LOADING }

    LaunchedEffect(Unit) { vm.dav.refreshAll(5 * 60_000L) }

    val filtered = remember(contacts, query) {
        val q = query.trim().lowercase(Locale.getDefault())
        if (q.isEmpty()) contacts
        else contacts.filter { c ->
            c.name.lowercase(Locale.getDefault()).contains(q) || c.emails.any { it.lowercase(Locale.getDefault()).contains(q) } ||
                c.org.lowercase(Locale.getDefault()).contains(q) || c.phones.any { it.contains(q) }
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            DavTopBar("Kontakte", { vm.pop() }) {
                if (loading) MorphLoader(size = 28.dp) else GlassIconButton(Icons.Outlined.Refresh, "Neu laden") {
                    scope.launch { vm.dav.refreshAll() }
                }
            }
            if (contacts.isNotEmpty()) {
                OutlinedTextField(
                    query, { query = it }, placeholder = { Text("Suchen") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 4.dp)
                )
            }
            if (filtered.isEmpty()) {
                val problem = status.values.firstOrNull { it.state == DavState.ERROR || it.state == DavState.NONE }
                EmptyState(
                    Icons.Outlined.Contacts,
                    if (books.isEmpty()) "Kein Adressbuch verbunden" else "Keine Kontakte",
                    when {
                        loading -> "Wird geladen …"
                        books.isEmpty() && problem != null -> problem.message
                        books.isEmpty() -> "Wenn dein Mail-Anbieter ein Adressbuch bietet (z. B. Posteo oder mailbox.org), erscheint es hier automatisch."
                        query.isNotBlank() -> "Nichts gefunden."
                        else -> "Tippe auf „Kontakt“, um einen neuen anzulegen."
                    },
                    Modifier.padding(top = 40.dp)
                )
            } else {
                LazyColumn(Modifier.weight(1f).padding(horizontal = 14.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 110.dp)) {
                    items(filtered, key = { it.accountId.toString() + it.href }) { c ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 4.dp).glass(RoundedCornerShape(22.dp)).clickable { editing = c }.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                Modifier.size(42.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    c.name.firstOrNull()?.uppercase() ?: "?", color = MaterialTheme.colorScheme.primary,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(c.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val sub = c.emails.firstOrNull() ?: c.phones.firstOrNull() ?: c.org
                                if (sub.isNotBlank()) {
                                    Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            accounts?.firstOrNull { it.id == c.accountId }?.let { AccountDot(it.color, size = 8.dp) }
                        }
                    }
                }
            }
        }
        if (books.isNotEmpty()) {
            MorphFab(
                Icons.Outlined.Add, "Kontakt",
                Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(20.dp)
            ) { creating = true }
        }
    }

    if (creating) ContactEditor(vm, null) { creating = false }
    editing?.let { c -> ContactEditor(vm, c) { editing = null } }
}

@Composable
private fun ContactEditor(vm: AmeliaViewModel, existing: DavContact?, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val books by vm.dav.books.collectAsState()
    val accounts by vm.accounts.collectAsState()
    var chosen by remember {
        mutableStateOf(books.firstOrNull { existing != null && it.first == existing.accountId && it.second.url == existing.bookUrl } ?: books.firstOrNull())
    }
    var given by remember { mutableStateOf(existing?.given.orEmpty()) }
    var family by remember { mutableStateOf(existing?.family.orEmpty()) }
    var emails by remember { mutableStateOf(existing?.emails?.joinToString("\n").orEmpty()) }
    var phones by remember { mutableStateOf(existing?.phones?.joinToString("\n").orEmpty()) }
    var org by remember { mutableStateOf(existing?.org.orEmpty()) }
    var note by remember { mutableStateOf(existing?.note.orEmpty()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(if (existing == null) "Neuer Kontakt" else existing.name) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(given, { given = it }, label = { Text("Vorname") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(family, { family = it }, label = { Text("Nachname") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(emails, { emails = it }, label = { Text("E-Mail (eine pro Zeile)") }, minLines = 1, maxLines = 4, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(phones, { phones = it }, label = { Text("Telefon (eine pro Zeile)") }, minLines = 1, maxLines = 4, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(org, { org = it }, label = { Text("Firma") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(note, { note = it }, label = { Text("Notiz") }, minLines = 2, maxLines = 5, modifier = Modifier.fillMaxWidth())
                if (existing == null && books.size > 1) {
                    Box {
                        val c = chosen
                        Pill(
                            if (c == null) "Adressbuch wählen" else c.second.name + " · " + (accounts?.firstOrNull { it.id == c.first }?.label.orEmpty()),
                            true
                        ) { menu = true }
                        DropdownMenu(menu, { menu = false }) {
                            books.forEach { (accountId, book) ->
                                DropdownMenuItem(
                                    text = { Text(book.name + " · " + accounts?.firstOrNull { it.id == accountId }?.label.orEmpty()) },
                                    onClick = { chosen = accountId to book; menu = false }
                                )
                            }
                        }
                    }
                }
                val firstMail = emails.lines().firstOrNull { it.isNotBlank() }?.trim()
                if (existing != null && firstMail != null) {
                    Row(
                        Modifier.clip(RoundedCornerShape(14.dp)).clickable {
                            onDismiss()
                            vm.push(Screen.Compose(ComposeArgs(ComposeMode.NEW, null, firstMail)))
                        }.padding(vertical = 8.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Outlined.Email, null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(10.dp))
                        Text("E-Mail schreiben", color = MaterialTheme.colorScheme.primary)
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                if (busy) MorphLoader(size = 28.dp)
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy,
                onClick = {
                    val target = chosen
                    val input = ContactInput(
                        given.trim(), family.trim(),
                        emails.lines().map { it.trim() }.filter { it.isNotEmpty() },
                        phones.lines().map { it.trim() }.filter { it.isNotEmpty() },
                        org.trim(), note.trim()
                    )
                    if (input.displayName.isBlank()) { error = "Bitte mindestens einen Namen oder eine Adresse eingeben."; return@TextButton }
                    if (target == null) { error = "Kein Adressbuch verfügbar."; return@TextButton }
                    busy = true
                    error = null
                    scope.launch {
                        try {
                            vm.dav.saveContact(existing?.accountId ?: target.first, target.second.let { b ->
                                if (existing != null) DavCollection(existing.bookUrl, b.name, b.kind) else b
                            }, existing, input)
                            onDismiss()
                        } catch (e: Throwable) {
                            if (e is kotlinx.coroutines.CancellationException) throw e
                            error = e.friendlyMessage()
                            busy = false
                        }
                    }
                }
            ) { Text("Speichern") }
        },
        dismissButton = {
            Row {
                if (existing != null) TextButton(enabled = !busy, onClick = { confirmDelete = true }) {
                    Text("Löschen", color = MaterialTheme.colorScheme.error)
                }
                TextButton(enabled = !busy, onClick = onDismiss) { Text("Abbrechen") }
            }
        }
    )

    if (confirmDelete && existing != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Kontakt löschen?") },
            text = { Text("„${existing.name}“ wird auch auf dem Server gelöscht.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    busy = true
                    scope.launch {
                        try {
                            vm.dav.deleteContact(existing)
                            onDismiss()
                        } catch (e: Throwable) {
                            if (e is kotlinx.coroutines.CancellationException) throw e
                            error = e.friendlyMessage()
                            busy = false
                        }
                    }
                }) { Text("Löschen", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Abbrechen") } }
        )
    }
}
