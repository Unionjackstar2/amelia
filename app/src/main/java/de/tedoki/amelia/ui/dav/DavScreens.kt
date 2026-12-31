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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.tedoki.amelia.data.CalendarMode as CalMode
import de.tedoki.amelia.data.DavState
import de.tedoki.amelia.mail.dav.CalEvent
import de.tedoki.amelia.mail.dav.ContactInput
import de.tedoki.amelia.mail.dav.DavCollection
import de.tedoki.amelia.mail.dav.DavContact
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

/** Führt von der leeren Ansicht direkt zum Verbinden eines Servers. */
@Composable
private fun ConnectButton(vm: AmeliaViewModel) {
    Pill("Nextcloud oder Server verbinden", true) { vm.push(Screen.DavAccountEditor(null)) }
}

internal fun pickDate(context: Context, current: Long, onPicked: (Long) -> Unit) {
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

internal fun pickTime(context: Context, current: Long, onPicked: (Long) -> Unit) {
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
    val accounts by vm.davSources.collectAsState()
    val calendars by vm.dav.calendars.collectAsState()
    val scope = rememberCoroutineScope()
    var past by remember { mutableStateOf(false) }
    // Zuletzt gewählte Ansicht; der Sprung aus dem Monat in einen Tag ist nur vorübergehend
    val savedMode by vm.settings.calendarMode.collectAsState()
    var dayFromMonth by rememberSaveable { mutableStateOf(false) }
    val mode = if (dayFromMonth) CalMode.DAYS5 else savedMode
    val setMode: (CalMode) -> Unit = { dayFromMonth = false; vm.settings.setCalendarMode(it) }
    val hourHeight by vm.settings.calendarHourHeight.collectAsState()
    var anchor by remember { mutableStateOf(startOfDay(System.currentTimeMillis())) }
    var showing by remember { mutableStateOf<CalEvent?>(null) }
    var editing by remember { mutableStateOf<CalEvent?>(null) }
    var copying by remember { mutableStateOf<CalEvent?>(null) }
    var creating by remember { mutableStateOf<Long?>(null) }
    val loading = status.values.any { it.state == DavState.LOADING }

    LaunchedEffect(Unit) { vm.dav.refreshAll(5 * 60_000L) }
    BackHandler(enabled = dayFromMonth) { dayFromMonth = false }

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

    val fallback = MaterialTheme.colorScheme.primary
    val calendarColor: (Long, String) -> Color = { accountId, url ->
        (calendars.firstOrNull { it.first == accountId && it.second.url == url }?.second?.color
            ?: accounts.firstOrNull { it.id == accountId }?.color)?.let { Color(it) } ?: fallback
    }
    val colorOf: (CalEvent) -> Color = { calendarColor(it.accountId, it.calendarUrl) }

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
                CalMode.values().forEach { m -> Pill(m.label, mode == m) { setMode(m) } }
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
                        past -> "Im letzten Jahr gab es keine Termine."
                        else -> "Tippe auf „Termin“, um einen neuen anzulegen."
                    },
                    Modifier.padding(top = 40.dp),
                    action = if (calendars.isEmpty()) ({ ConnectButton(vm) }) else null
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
                            EventRow(e, colorOf(e).toArgb()) { showing = e }
                        }
                    }
                }
            }
            } else if (calendars.isEmpty()) {
                EmptyState(
                    Icons.Outlined.CalendarMonth, "Kein Kalender verbunden",
                    status.values.firstOrNull { it.state == DavState.ERROR || it.state == DavState.NONE }?.message
                        ?: "Wenn dein Mail-Anbieter Kalender anbietet, erscheinen sie hier automatisch.",
                    Modifier.padding(top = 40.dp),
                    action = if (calendars.isEmpty()) ({ ConnectButton(vm) }) else null
                )
            } else if (mode == CalMode.MONTH) {
                MonthGrid(events, colorOf, anchor, { anchor = it }) { day ->
                    anchor = day
                    dayFromMonth = true
                }
            } else {
                TimeGrid(events, colorOf, anchor, if (mode == CalMode.DAYS5) 5 else 7, { anchor = it }, { showing = it }, { if (calendars.any { c -> c.second.writable }) creating = it }, hourHeight) { vm.settings.setCalendarHourHeight(it) }
            }
            if (mode != CalMode.LIST && calendars.isNotEmpty()) {
                // Welche Farbe zu welchem Kalender gehört
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 10.dp).navigationBarsPadding(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    calendars.forEach { (accountId, cal) ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(10.dp).clip(CircleShape).background(calendarColor(accountId, cal.url)))
                            Spacer(Modifier.width(6.dp))
                            Text(cal.name, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                        }
                    }
                }
            }
        }
        if (calendars.any { it.second.writable }) {
            MorphFab(
                Icons.Outlined.Add, if (mode == CalMode.LIST) "Termin" else null,
                Modifier.align(Alignment.BottomEnd).navigationBarsPadding()
                    .padding(end = 20.dp, bottom = if (mode == CalMode.LIST) 20.dp else 52.dp)
            ) { creating = nextFullHour() }
        }
    }

    showing?.let { e ->
        EventSheet(vm, e, { showing = null; editing = e }, { showing = null; copying = e }) { showing = null }
    }
    creating?.let { start -> EventEditor(vm, null, null, start, calendarColor) { creating = null } }
    copying?.let { e -> EventEditor(vm, null, e, e.start, calendarColor) { copying = null } }
    editing?.let { e -> EventEditor(vm, e, null, e.start, calendarColor) { editing = null } }
}

private fun nextFullHour(): Long = java.util.Calendar.getInstance().apply {
    add(java.util.Calendar.HOUR_OF_DAY, 1)
    set(java.util.Calendar.MINUTE, 0)
    set(java.util.Calendar.SECOND, 0)
    set(java.util.Calendar.MILLISECOND, 0)
}.timeInMillis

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

// ===================================================================== Kontakte

@Composable
fun ContactsScreen(vm: AmeliaViewModel) {
    val contacts by vm.dav.contacts.collectAsState()
    val status by vm.dav.status.collectAsState()
    val books by vm.dav.books.collectAsState()
    val accounts by vm.davSources.collectAsState()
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
                    Modifier.padding(top = 40.dp),
                    action = if (books.isEmpty()) ({ ConnectButton(vm) }) else null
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
                            accounts.firstOrNull { it.id == c.accountId }?.let { AccountDot(it.color, size = 8.dp) }
                        }
                    }
                }
            }
        }
        if (books.any { it.second.writable }) {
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
    val accounts by vm.davSources.collectAsState()
    var chosen by remember {
        mutableStateOf(books.firstOrNull { existing != null && it.first == existing.accountId && it.second.url == existing.bookUrl } ?: books.firstOrNull { it.second.writable })
    }
    val readOnly = existing != null && chosen?.second?.writable == false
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
                            if (c == null) "Adressbuch wählen" else c.second.name + " · " + (accounts.firstOrNull { it.id == c.first }?.label.orEmpty()),
                            true
                        ) { menu = true }
                        DropdownMenu(menu, { menu = false }) {
                            books.filter { it.second.writable }.forEach { (accountId, book) ->
                                DropdownMenuItem(
                                    text = { Text(book.name + " · " + accounts.firstOrNull { it.id == accountId }?.label.orEmpty()) },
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
                if (readOnly) Text("Dieses Adressbuch ist nur lesbar.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                if (busy) MorphLoader(size = 28.dp)
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && !readOnly,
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
                if (existing != null && !readOnly) TextButton(enabled = !busy, onClick = { confirmDelete = true }) {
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
