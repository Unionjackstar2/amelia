package de.tedoki.amelia.ui.dav

import android.content.Context
import android.content.Intent
import android.net.Uri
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import de.tedoki.amelia.mail.dav.CalEvent
import de.tedoki.amelia.mail.dav.EventInput
import de.tedoki.amelia.mail.dav.Frequency
import de.tedoki.amelia.mail.dav.ICal
import de.tedoki.amelia.mail.dav.Recurrence
import de.tedoki.amelia.mail.net.friendlyMessage
import de.tedoki.amelia.ui.AmeliaViewModel
import de.tedoki.amelia.ui.components.GlassIconButton
import de.tedoki.amelia.ui.components.GlassSheet
import de.tedoki.amelia.ui.components.MorphLoader
import de.tedoki.amelia.ui.components.Pill
import de.tedoki.amelia.ui.components.SheetRow
import de.tedoki.amelia.ui.theme.AuroraBackground
import de.tedoki.amelia.ui.theme.glass
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.util.Date
import java.util.Locale

private val dateFormat = SimpleDateFormat("EEE, d. MMM yyyy", Locale.GERMANY)
private val timeFormat = SimpleDateFormat("HH:mm", Locale.GERMANY)
private const val NO_TITLE = "(Ohne Titel)"

/** Minuten vor Beginn in Worten; bei ganztägigen Terminen mit Uhrzeit. */
internal fun reminderText(minutes: Int, allDay: Boolean): String {
    if (allDay) {
        val days = Math.floorDiv(minutes + 1439, 1440)
        val clock = days * 1440 - minutes
        val time = "%02d:%02d Uhr".format(clock / 60, clock % 60)
        return when (days) {
            0 -> "Am selben Tag um $time"
            1 -> "Am Vortag um $time"
            7 -> "1 Woche vorher um $time"
            else -> if (days < 0) "${-days} Tage danach um $time" else "$days Tage vorher um $time"
        }
    }
    val m = kotlin.math.abs(minutes)
    val amount = when {
        m == 0 -> return "Zum Beginn"
        m % 10_080 == 0 -> if (m == 10_080) "1 Woche" else "${m / 10_080} Wochen"
        m % 1440 == 0 -> if (m == 1440) "1 Tag" else "${m / 1440} Tage"
        m % 60 == 0 -> if (m == 60) "1 Stunde" else "${m / 60} Stunden"
        else -> if (m == 1) "1 Minute" else "$m Minuten"
    }
    return if (minutes > 0) "$amount vorher" else "$amount nach Beginn"
}

private fun eventTimeText(e: CalEvent): String {
    val last = if (e.allDay) e.end - 1 else e.end
    val sameDay = startOfDay(e.start) == startOfDay(maxOf(last, e.start))
    val from = dateFormat.format(Date(e.start))
    return when {
        e.allDay && sameDay -> "$from, ganztägig"
        e.allDay -> "$from – ${dateFormat.format(Date(last))}, ganztägig"
        e.end <= e.start -> "$from, ${timeFormat.format(Date(e.start))}"
        sameDay -> "$from, ${timeFormat.format(Date(e.start))} – ${timeFormat.format(Date(e.end))}"
        else -> "$from, ${timeFormat.format(Date(e.start))} – ${dateFormat.format(Date(e.end))}, ${timeFormat.format(Date(e.end))}"
    }
}

private fun openUri(context: Context, uri: String): Boolean = try {
    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)))
    true
} catch (_: Exception) {
    false
}

@Composable
private fun InfoRow(icon: ImageVector, text: String, onClick: (() -> Unit)? = null) {
    val base = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
    Row(
        (if (onClick != null) base.clickable(onClick = onClick) else base).padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(14.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = if (onClick != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
    }
}

// ===================================================================== Details

/** Übersicht eines Termins mit den Aktionen Bearbeiten, Duplizieren und Löschen. */
@Composable
internal fun EventSheet(vm: AmeliaViewModel, event: CalEvent, onEdit: () -> Unit, onDuplicate: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val calendars by vm.dav.calendars.collectAsState()
    val writable = calendars.firstOrNull { it.first == event.accountId && it.second.url == event.calendarUrl }?.second?.writable != false
    var askDelete by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }

    fun delete(wholeSeries: Boolean) {
        askDelete = false
        busy = true
        scope.launch {
            try {
                vm.dav.deleteEvent(event, wholeSeries)
                onDismiss()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                vm.toast(e.friendlyMessage())
                busy = false
            }
        }
    }

    GlassSheet(event.title, onDismiss) {
        InfoRow(Icons.Outlined.CalendarMonth, eventTimeText(event))
        if (event.isException) InfoRow(Icons.Outlined.Repeat, "Einzeln geänderter Termin einer Serie")
        else if (event.recurring) InfoRow(Icons.Outlined.Repeat, Recurrence.describe(event.rrule))
        if (event.location.isNotBlank()) {
            InfoRow(Icons.Outlined.Place, event.location) {
                if (!openUri(context, "geo:0,0?q=" + Uri.encode(event.location))) vm.toast("Keine Karten-App gefunden.")
            }
        }
        if (event.url.startsWith("http://", true) || event.url.startsWith("https://", true)) {
            InfoRow(Icons.Outlined.Link, event.url) { if (!openUri(context, event.url)) vm.toast("Link lässt sich nicht öffnen.") }
        }
        if (event.reminders.isNotEmpty()) {
            InfoRow(Icons.Outlined.Notifications, event.reminders.joinToString("\n") { reminderText(it, event.allDay) })
        }
        val notes = listOfNotNull(
            calendars.firstOrNull { it.first == event.accountId && it.second.url == event.calendarUrl }?.second?.name,
            if (event.busy) null else "Frei",
            if (event.isPrivate) "Privat" else null,
            if (writable) null else "Nur lesbar"
        )
        if (notes.isNotEmpty()) InfoRow(Icons.Outlined.Check, notes.joinToString(" · "))
        if (event.description.isNotBlank()) {
            Text(event.description.trim(), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp))
        }
        Spacer(Modifier.height(8.dp))
        if (busy) {
            MorphLoader(size = 32.dp)
        } else {
            if (writable) SheetRow(Icons.Outlined.Edit, "Bearbeiten", onClick = onEdit)
            SheetRow(Icons.Outlined.ContentCopy, "Duplizieren", "Als Vorlage für einen neuen Termin", onClick = onDuplicate)
            if (writable) SheetRow(Icons.Outlined.Delete, "Löschen", tint = MaterialTheme.colorScheme.error) { askDelete = true }
        }
    }

    if (askDelete) {
        if (event.recurring) {
            SeriesDialog("Termin löschen?", "Der Termin gehört zu einer Serie.", { delete(false) }, { delete(true) }) { askDelete = false }
        } else {
            AlertDialog(
                onDismissRequest = { askDelete = false },
                title = { Text("Termin löschen?") },
                text = { Text("„${event.title}“ wird auch auf dem Server gelöscht.") },
                confirmButton = { TextButton(onClick = { delete(true) }) { Text("Löschen", color = MaterialTheme.colorScheme.error) } },
                dismissButton = { TextButton(onClick = { askDelete = false }) { Text("Abbrechen") } }
            )
        }
    }
}

@Composable
private fun SeriesDialog(title: String, text: String, onOne: () -> Unit, onAll: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                Text(text)
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = onOne) { Text("Nur dieser Termin") }
                TextButton(onClick = onAll) { Text("Ganze Serie") }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } }
    )
}

// ===================================================================== Editor

private enum class Sheet { NONE, REPEAT, REMIND, CALENDAR }

@Composable
private fun Card(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp).glass(RoundedCornerShape(26.dp)).padding(horizontal = 16.dp, vertical = 12.dp), content = content)
}

@Composable
private fun OptionRow(icon: ImageVector, title: String, value: String, dot: Color? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(value, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (dot != null) Box(Modifier.size(14.dp).clip(CircleShape).background(dot))
    }
}

/** Bildschirmfüllender Editor. [template] füllt einen neuen Termin vor (Duplizieren). */
@Composable
internal fun EventEditor(
    vm: AmeliaViewModel,
    existing: CalEvent?,
    template: CalEvent?,
    initialStart: Long,
    colorOf: (Long, String) -> Color,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val calendars by vm.dav.calendars.collectAsState()
    val accounts by vm.davSources.collectAsState()
    val source = existing ?: template
    val firstStart = source?.start ?: initialStart
    val firstEnd = when {
        source == null -> firstStart + 3_600_000L
        source.allDay -> (source.end - 1).coerceAtLeast(source.start)
        else -> source.end
    }
    val firstReminders = source?.reminders ?: listOf(vm.settings.defaultReminder.value).filter { it >= 0 }

    var chosen by remember {
        mutableStateOf(calendars.firstOrNull { source != null && it.first == source.accountId && it.second.url == source.calendarUrl } ?.takeIf { existing != null || it.second.writable } ?: calendars.firstOrNull { it.second.writable })
    }
    var title by remember { mutableStateOf(source?.title?.takeIf { it != NO_TITLE }.orEmpty()) }
    var allDay by remember { mutableStateOf(source?.allDay ?: false) }
    var start by remember { mutableStateOf(firstStart) }
    var end by remember { mutableStateOf(firstEnd) }
    var rrule by remember { mutableStateOf(source?.rrule.orEmpty()) }
    var ruleTouched by remember { mutableStateOf(false) }
    var reminders by remember { mutableStateOf(firstReminders) }
    var location by remember { mutableStateOf(source?.location.orEmpty()) }
    var url by remember { mutableStateOf(source?.url.orEmpty()) }
    var notes by remember { mutableStateOf(source?.description.orEmpty()) }
    var busyTime by remember { mutableStateOf(source?.busy ?: true) }
    var isPrivate by remember { mutableStateOf(source?.isPrivate ?: false) }

    var sheet by remember { mutableStateOf(Sheet.NONE) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var askSeries by remember { mutableStateOf(false) }
    var askDiscard by remember { mutableStateOf(false) }

    fun input() = EventInput(
        title = title.trim().ifEmpty { NO_TITLE },
        start = if (allDay) startOfDay(start) else start,
        end = if (allDay) startOfDay(maxOf(end, start)) else maxOf(end, start),
        allDay = allDay, location = location.trim(), description = notes.trim(), rrule = rrule,
        reminders = reminders.distinct().sorted(), url = url.trim(), busy = busyTime, isPrivate = isPrivate
    )
    val initial = remember { input() to chosen }

    fun leave() {
        if (saving) return
        if (input() to chosen != initial) askDiscard = true else onDismiss()
    }

    /** Beginn verschieben: Dauer bleibt gleich, Wochentage der Wiederholung wandern mit. */
    fun changeStart(v: Long) {
        val length = (end - start).coerceAtLeast(0)
        Recurrence.parse(rrule)?.let { rrule = it.moved(ICal.localDate(start), ICal.localDate(v)).let { r -> if (r == it) rrule else r.toRule() } }
        start = v
        end = v + length
    }

    fun save(wholeSeries: Boolean) {
        val target = chosen
        if (target == null) { error = "Kein Kalender verfügbar."; return }
        askSeries = false
        saving = true
        error = null
        scope.launch {
            try {
                vm.dav.saveEvent(target.first, target.second, existing, input(), wholeSeries)
                onDismiss()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = e.friendlyMessage()
                saving = false
            }
        }
    }

    fun submit() {
        if (title.isBlank()) { error = "Bitte einen Titel eingeben."; return }
        val moved = existing != null && chosen?.let { it.first != existing.accountId || it.second.url != existing.calendarUrl } == true
        when {
            existing == null || !existing.recurring -> save(true)
            existing.isException -> save(false)
            // Regel oder Kalender lassen sich nur für die ganze Serie ändern
            ruleTouched || moved -> save(true)
            else -> askSeries = true
        }
    }

    BackHandler { leave() }
    AuroraBackground {
        Column(Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                GlassIconButton(Icons.Outlined.Close, "Schließen", onClick = { leave() })
                Spacer(Modifier.width(14.dp))
                Text(
                    if (existing == null) "Neuer Termin" else "Termin bearbeiten",
                    style = MaterialTheme.typography.titleLarge, maxLines = 1, modifier = Modifier.weight(1f)
                )
                if (saving) MorphLoader(size = 32.dp) else Pill("Speichern", true) { submit() }
            }
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 14.dp).navigationBarsPadding().padding(bottom = 24.dp)
            ) {
                error?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(8.dp))
                }
                Card {
                    OutlinedTextField(title, { title = it }, label = { Text("Titel") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
                Card {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("Ganztägig", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        Switch(allDay, {
                            allDay = it
                            // „15 Minuten vorher“ ergibt ganztägig keinen Sinn und umgekehrt
                            if (reminders.isNotEmpty()) reminders = listOf(if (it) -540 else 15)
                        })
                    }
                    TimeRow("Beginn", start, allDay, { pickDate(context, start) { changeStart(it) } }) { pickTime(context, start) { changeStart(it) } }
                    TimeRow("Ende", end, allDay, { pickDate(context, end) { end = maxOf(it, start) } }) { pickTime(context, end) { end = maxOf(it, start) } }
                    if (existing?.isException != true) {
                        OptionRow(Icons.Outlined.Repeat, "Wiederholung", Recurrence.describe(rrule)) { sheet = Sheet.REPEAT }
                    }
                }
                Card {
                    OptionRow(
                        Icons.Outlined.Notifications, "Erinnerungen",
                        if (reminders.isEmpty()) "Keine" else reminders.sorted().joinToString("\n") { reminderText(it, allDay) }
                    ) { sheet = Sheet.REMIND }
                    chosen?.let { c ->
                        OptionRow(
                            Icons.Outlined.CalendarMonth, "Kalender",
                            c.second.name + " · " + accounts.firstOrNull { it.id == c.first }?.label.orEmpty(),
                            colorOf(c.first, c.second.url)
                        ) { sheet = Sheet.CALENDAR }
                    }
                }
                Card {
                    OutlinedTextField(location, { location = it }, label = { Text("Ort") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(
                        url, { url = it }, label = { Text("Link, z. B. zur Videokonferenz") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(notes, { notes = it }, label = { Text("Notizen") }, minLines = 3, maxLines = 8, modifier = Modifier.fillMaxWidth())
                }
                Card {
                    Text("Anzeigen als", style = MaterialTheme.typography.titleMedium)
                    Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Pill("Beschäftigt", busyTime) { busyTime = true }
                        Pill("Frei", !busyTime) { busyTime = false }
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Privat", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "In freigegebenen Kalendern sollen andere keine Einzelheiten sehen. Der Anbieter muss das unterstützen.",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(isPrivate, { isPrivate = it })
                    }
                }
            }
        }

        when (sheet) {
            Sheet.NONE -> {}
            Sheet.REPEAT -> RepeatSheet(rrule, ICal.localDate(start), { rrule = it; ruleTouched = true }) { sheet = Sheet.NONE }
            Sheet.REMIND -> ReminderSheet(reminders, allDay, { reminders = it }) { sheet = Sheet.NONE }
            Sheet.CALENDAR -> GlassSheet("Kalender", { sheet = Sheet.NONE }) {
                calendars.filter { it.second.writable }.forEach { (accountId, cal) ->
                    SheetRow(
                        if (chosen?.first == accountId && chosen?.second?.url == cal.url) Icons.Outlined.Check else Icons.Outlined.CalendarMonth,
                        cal.name, accounts.firstOrNull { it.id == accountId }?.label, colorOf(accountId, cal.url)
                    ) {
                        chosen = accountId to cal
                        sheet = Sheet.NONE
                    }
                }
            }
        }
    }

    if (askSeries) {
        SeriesDialog("Serientermin ändern", "Wofür soll die Änderung gelten?", { save(false) }, { save(true) }) { askSeries = false }
    }
    if (askDiscard) {
        AlertDialog(
            onDismissRequest = { askDiscard = false },
            title = { Text("Änderungen verwerfen?") },
            text = { Text("Deine Eingaben sind noch nicht gespeichert.") },
            confirmButton = { TextButton(onClick = onDismiss) { Text("Verwerfen", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { askDiscard = false }) { Text("Weiter bearbeiten") } }
        )
    }
}

@Composable
private fun TimeRow(label: String, value: Long, allDay: Boolean, onDate: () -> Unit, onTime: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Pill(dateFormat.format(Date(value)), false, onClick = onDate)
        if (!allDay) Pill(timeFormat.format(Date(value)), false, onClick = onTime)
    }
}

/** Zahl mit Minus- und Plus-Taste. */
@Composable
private fun Stepper(value: Int, range: IntRange, text: String, onChange: (Int) -> Unit) {
    Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        GlassIconButton(Icons.Outlined.Remove, "Weniger", size = 40.dp) { if (value > range.first) onChange(value - 1) }
        Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 14.dp))
        GlassIconButton(Icons.Outlined.Add, "Mehr", size = 40.dp) { if (value < range.last) onChange(value + 1) }
    }
}

@Composable
private fun PillRow(content: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) { content() }
}

@Composable
private fun RepeatSheet(rule: String, start: LocalDate, onChange: (String) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val current = Recurrence.parse(rule)
    fun set(r: Recurrence) = onChange(r.toRule())
    fun pick(f: Frequency) = set(
        Recurrence(f, days = if (f == Frequency.WEEKLY) setOf(start.dayOfWeek) else emptySet(), until = current?.until, count = current?.count)
    )

    GlassSheet("Wiederholung", onDismiss) {
        if (rule.isNotBlank() && current == null) {
            Text(
                "Dieser Termin nutzt eine Regel, die Amelia nicht im Einzelnen anzeigen kann. Sie bleibt erhalten, solange du hier nichts auswählst.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        PillRow {
            Pill("Nie", rule.isBlank()) { onChange("") }
            Frequency.values().forEach { f -> Pill(f.one, current?.freq == f) { if (current?.freq != f) pick(f) } }
        }
        if (current != null) {
            Stepper(current.interval, 1..99, if (current.interval == 1) current.freq.one else "Alle ${current.interval} ${current.freq.many}") {
                set(current.copy(interval = it))
            }
            if (current.freq == Frequency.WEEKLY) {
                val days = current.days.ifEmpty { setOf(start.dayOfWeek) }
                PillRow {
                    DayOfWeek.values().forEach { d ->
                        Pill(Recurrence.shortName(d), d in days) {
                            val next = if (d in days) days - d else days + d
                            if (next.isNotEmpty()) set(current.copy(days = next))
                        }
                    }
                }
                PillRow { Pill("Montag bis Freitag", days == Recurrence.WORKDAYS) { set(current.copy(days = Recurrence.WORKDAYS)) } }
            }
            if (current.freq == Frequency.MONTHLY) {
                val nth = Recurrence.nthOf(start)
                PillRow {
                    Pill("Am ${start.dayOfMonth}.", current.nth == null) { set(current.copy(nth = null, nthDay = null)) }
                    if (nth <= 4) {
                        Pill("Am $nth. ${Recurrence.longName(start.dayOfWeek)}", current.nth == nth) { set(current.copy(nth = nth, nthDay = start.dayOfWeek)) }
                    }
                    if (Recurrence.isLast(start)) {
                        Pill("Am letzten ${Recurrence.longName(start.dayOfWeek)}", current.nth == -1) { set(current.copy(nth = -1, nthDay = start.dayOfWeek)) }
                    }
                }
            }
            Text("Endet", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 10.dp))
            val untilMs = (current.until ?: start.plusMonths(if (current.freq == Frequency.YEARLY) 60 else 3))
                .atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
            fun askUntil() = pickDate(context, untilMs) { picked ->
                val day = ICal.localDate(picked)
                set(current.copy(until = if (day.isBefore(start)) start else day, count = null))
            }
            PillRow {
                Pill("Nie", current.until == null && current.count == null) { set(current.copy(until = null, count = null)) }
                Pill(if (current.until == null) "An einem Datum" else "Am " + dateFormat.format(Date(untilMs)), current.until != null) { askUntil() }
                Pill("Nach Anzahl", current.count != null) { if (current.count == null) set(current.copy(until = null, count = 10)) }
            }
            current.count?.let { n -> Stepper(n, 1..999, if (n == 1) "1 Termin" else "$n Termine") { set(current.copy(count = it)) } }
        }
        SheetRow(Icons.Outlined.Check, "Fertig", Recurrence.describe(rule), onClick = onDismiss)
    }
}

@Composable
private fun ReminderSheet(selected: List<Int>, allDay: Boolean, onChange: (List<Int>) -> Unit, onDismiss: () -> Unit) {
    val presets = if (allDay) listOf(-540, 360, 900, 2340, 9540) else listOf(0, 5, 10, 15, 30, 60, 120, 1440, 2880, 10_080)
    var amount by remember { mutableStateOf("") }
    var unit by remember { mutableStateOf(1) }
    GlassSheet("Erinnerungen", onDismiss) {
        Text(
            "Mehrere sind möglich.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        (presets + selected).distinct().sorted().forEach { m ->
            val on = m in selected
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable { onChange(if (on) selected - m else selected + m) }
                    .padding(horizontal = 8.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(reminderText(m, allDay), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                if (on) Icon(Icons.Outlined.Check, "Ausgewählt", tint = MaterialTheme.colorScheme.primary)
            }
        }
        if (!allDay) {
            Text("Eigene Zeit", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 10.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    amount, { v -> amount = v.filter { it.isDigit() }.take(3) }, singleLine = true,
                    placeholder = { Text("45") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.width(84.dp)
                )
                Pill("Min.", unit == 1) { unit = 1 }
                Pill("Std.", unit == 60) { unit = 60 }
                Pill("Tage", unit == 1440) { unit = 1440 }
                GlassIconButton(Icons.Outlined.Add, "Hinzufügen", size = 40.dp) {
                    amount.toIntOrNull()?.let { n -> onChange((selected + n * unit).distinct()); amount = "" }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        SheetRow(Icons.Outlined.Check, "Fertig", onClick = onDismiss)
    }
}
