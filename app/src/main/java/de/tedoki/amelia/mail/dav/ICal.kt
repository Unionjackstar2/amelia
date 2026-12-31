package de.tedoki.amelia.mail.dav

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Eine Datei auf dem Server (Termin oder Kontakt) mit Rohtext. */
data class DavResource(val href: String, val etag: String, val collection: String, val raw: String)

/** Ein Termin (bei Serien: ein einzelnes Vorkommen). */
data class CalEvent(
    val uid: String,
    val href: String,
    val etag: String,
    val calendarUrl: String,
    val title: String,
    val start: Long,
    val end: Long,
    val allDay: Boolean,
    val location: String,
    val description: String,
    val recurring: Boolean,
    val accountId: Long = 0,
    /** Wiederholungsregel im Original (leer bei Einzelterminen). */
    val rrule: String = "",
    /** Minuten vor Beginn; negative Werte liegen nach Beginn (z. B. 9 Uhr bei ganztägigen Terminen). */
    val reminders: List<Int> = emptyList(),
    val url: String = "",
    val busy: Boolean = true,
    val isPrivate: Boolean = false,
    /** Ursprünglicher Beginn innerhalb der Serie. */
    val originalStart: Long = start,
    /** Einzeln geänderter Termin einer Serie. */
    val isException: Boolean = false
)

/** Eingaben beim Anlegen/Ändern eines Termins. */
data class EventInput(
    val title: String,
    val start: Long,
    val end: Long,
    val allDay: Boolean,
    val location: String = "",
    val description: String = "",
    val rrule: String = "",
    val reminders: List<Int> = emptyList(),
    val url: String = "",
    val busy: Boolean = true,
    val isPrivate: Boolean = false
)

/** iCalendar-Leser und -Schreiber für Termine, Serien, Ausnahmen und Erinnerungen. */
object ICal {

    private data class Prop(val name: String, val params: Map<String, String>, val value: String)

    private fun unfold(text: String): List<String> {
        val lines = ArrayList<String>()
        for (raw in text.split('\n')) {
            val line = raw.trimEnd('\r')
            if (line.isNotEmpty() && (line[0] == ' ' || line[0] == '\t') && lines.isNotEmpty()) {
                lines[lines.size - 1] = lines.last() + line.substring(1)
            } else {
                lines.add(line)
            }
        }
        return lines
    }

    private fun parseProp(line: String): Prop? {
        // Name[;PARAM=wert]*:Wert — Doppelpunkte in Anführungszeichen überspringen
        var inQuote = false
        var colon = -1
        for (i in line.indices) {
            val c = line[i]
            if (c == '"') inQuote = !inQuote
            if (c == ':' && !inQuote) { colon = i; break }
        }
        if (colon <= 0) return null
        val head = line.substring(0, colon)
        val value = line.substring(colon + 1)
        val parts = splitOutsideQuotes(head, ';')
        val name = parts[0].trim().uppercase(Locale.US)
        val params = HashMap<String, String>()
        for (p in parts.drop(1)) {
            val eq = p.indexOf('=')
            if (eq > 0) params[p.substring(0, eq).trim().uppercase(Locale.US)] = p.substring(eq + 1).trim().trim('"')
        }
        return Prop(name, params, value)
    }

    private fun splitOutsideQuotes(text: String, sep: Char): List<String> {
        val out = ArrayList<String>()
        val cur = StringBuilder()
        var inQuote = false
        for (c in text) {
            if (c == '"') inQuote = !inQuote
            if (c == sep && !inQuote) { out.add(cur.toString()); cur.setLength(0) } else cur.append(c)
        }
        out.add(cur.toString())
        return out
    }

    fun unescape(v: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < v.length) {
            val c = v[i]
            if (c == '\\' && i + 1 < v.length) {
                when (val n = v[i + 1]) {
                    'n', 'N' -> sb.append('\n')
                    else -> sb.append(n)
                }
                i += 2
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }

    fun escape(v: String): String = v
        .replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,")
        .replace("\r\n", "\n").replace("\r", "\n").replace("\n", "\\n")

    private class Moment(val zoned: ZonedDateTime, val allDay: Boolean)

    private fun zoneOf(id: String?): ZoneId {
        if (id.isNullOrBlank()) return ZoneId.systemDefault()
        return try { ZoneId.of(id.trim('"')) } catch (_: Exception) {
            // Windows-Namen u. ä. kennen wir nicht: Gerätezeit nehmen
            ZoneId.systemDefault()
        }
    }

    private val DATE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss", Locale.US)
    private val DATE = DateTimeFormatter.ofPattern("yyyyMMdd", Locale.US)

    private fun parseMoment(p: Prop): Moment? {
        val v = p.value.trim()
        return try {
            if (p.params["VALUE"].equals("DATE", true) || (v.length == 8 && !v.contains('T'))) {
                val d = LocalDate.parse(v.take(8), DATE)
                Moment(d.atStartOfDay(ZoneId.systemDefault()), true)
            } else {
                val utc = v.endsWith("Z", true)
                val ldt = LocalDateTime.parse(v.trimEnd('Z', 'z'), DATE_TIME)
                val zone = if (utc) ZoneOffset.UTC else zoneOf(p.params["TZID"])
                Moment(ldt.atZone(zone), false)
            }
        } catch (_: Exception) { null }
    }

    private class Rule(value: String) {
        private val p = Recurrence.parts(value)
        val freq = p["FREQ"]?.uppercase(Locale.US).orEmpty()
        val supported = freq in setOf("DAILY", "WEEKLY", "MONTHLY", "YEARLY")
        val interval = p["INTERVAL"]?.toLongOrNull()?.coerceAtLeast(1) ?: 1L
        val count = p["COUNT"]?.toIntOrNull()
        val until: Instant? = p["UNTIL"]?.let { u ->
            parseMoment(Prop("UNTIL", emptyMap(), u))?.zoned?.let { if (u.length == 8) it.plusDays(1).minusSeconds(1) else it }?.toInstant()
        }
        val byDay: List<Pair<Int, DayOfWeek>> = p["BYDAY"]?.split(',')?.mapNotNull { t ->
            Recurrence.dayOf(t.trim().takeLast(2))?.let { (t.trim().dropLast(2).toIntOrNull() ?: 0) to it }
        }.orEmpty()
        val byMonthDay = ints("BYMONTHDAY")
        val byMonth = ints("BYMONTH")
        val bySetPos = ints("BYSETPOS")
        private fun ints(key: String) = p[key]?.split(',')?.mapNotNull { it.trim().toIntOrNull() }.orEmpty()

        /** Tage eines Monats, auf die die Regel zutrifft. */
        fun inMonth(month: YearMonth, first: LocalDate): List<LocalDate> {
            val length = month.lengthOfMonth()
            val all = (1..length).map { month.atDay(it) }
            fun matchesDay(d: LocalDate) = byDay.any { (n, w) ->
                d.dayOfWeek == w && when {
                    n == 0 -> true
                    n > 0 -> (d.dayOfMonth - 1) / 7 + 1 == n
                    else -> (length - d.dayOfMonth) / 7 + 1 == -n
                }
            }
            fun matchesMonthDay(d: LocalDate) = byMonthDay.any { it == d.dayOfMonth || it == d.dayOfMonth - length - 1 }
            return when {
                byDay.isNotEmpty() && byMonthDay.isNotEmpty() -> all.filter { matchesDay(it) && matchesMonthDay(it) }
                byDay.isNotEmpty() -> all.filter { matchesDay(it) }
                byMonthDay.isNotEmpty() -> all.filter { matchesMonthDay(it) }
                else -> all.filter { it.dayOfMonth == first.dayOfMonth }
            }
        }

        private fun pick(days: List<LocalDate>): List<LocalDate> =
            if (bySetPos.isEmpty()) days
            else bySetPos.mapNotNull { days.getOrNull(if (it > 0) it - 1 else days.size + it) }.sorted()

        /** Alle Tage der [step]-ten Periode ab [first]. */
        fun period(first: LocalDate, step: Long): List<LocalDate> {
            val n = step * interval
            return when (freq) {
                "DAILY" -> listOf(first.plusDays(n)).filter { d ->
                    (byDay.isEmpty() || byDay.any { it.second == d.dayOfWeek }) && (byMonth.isEmpty() || d.monthValue in byMonth) &&
                        (byMonthDay.isEmpty() || d.dayOfMonth in byMonthDay)
                }
                "WEEKLY" -> {
                    val monday = first.minusDays((first.dayOfWeek.value - 1).toLong()).plusWeeks(n)
                    val days = if (byDay.isEmpty()) listOf(first.dayOfWeek) else byDay.map { it.second }.distinct().sorted()
                    pick(days.map { monday.plusDays((it.value - 1).toLong()) }).filter { byMonth.isEmpty() || it.monthValue in byMonth }
                }
                "MONTHLY" -> {
                    val month = YearMonth.from(first).plusMonths(n)
                    if (byMonth.isNotEmpty() && month.monthValue !in byMonth) emptyList() else pick(inMonth(month, first))
                }
                else -> {
                    val year = first.year + n.toInt()
                    pick(byMonth.ifEmpty { listOf(first.monthValue) }.sorted().flatMap { inMonth(YearMonth.of(year, it), first) })
                }
            }
        }
    }

    /** Alle Starts einer Regel bis [limit]. Der erste Termin zählt nach RFC 5545 immer mit. */
    private fun expand(first: ZonedDateTime, rule: Rule, limit: Instant): List<ZonedDateTime> {
        val out = arrayListOf(first)
        if (!rule.supported) return out
        val day = first.toLocalDate()
        val time = first.toLocalTime()
        var step = 0L
        while (step < 20_000 && (rule.count == null || out.size < rule.count)) {
            for (d in rule.period(day, step)) {
                if (!d.isAfter(day)) continue
                val t = d.atTime(time).atZone(first.zone)
                val instant = t.toInstant()
                if (instant.isAfter(limit) || (rule.until != null && instant.isAfter(rule.until))) return out
                if (rule.count != null && out.size >= rule.count) return out
                out.add(t)
            }
            step++
            val reached = when (rule.freq) {
                "DAILY" -> day.plusDays(step * rule.interval)
                "WEEKLY" -> day.plusWeeks(step * rule.interval).minusDays(7)
                "MONTHLY" -> day.plusMonths(step * rule.interval).minusDays(31)
                else -> day.plusYears(step * rule.interval).minusDays(366)
            }
            if (reached.atStartOfDay(first.zone).toInstant().isAfter(limit)) break
        }
        return out
    }

    // ---------------------------------------------------------------- Aufbau einer Datei

    /** Ein VEVENT: eigene Zeilen und eingebettete Blöcke (z. B. VALARM, inklusive BEGIN/END). */
    private class Block(val props: MutableList<String> = ArrayList(), val subs: MutableList<List<String>> = ArrayList()) {
        fun prop(name: String): Prop? = props.firstOrNull { nameOf(it) == name }?.let { parseProp(it) }
        fun all(name: String): List<Prop> = props.filter { nameOf(it) == name }.mapNotNull { parseProp(it) }
        fun drop(vararg names: String) { props.removeAll { nameOf(it) in names } }
        fun lines() = listOf("BEGIN:VEVENT") + props + subs.flatten() + "END:VEVENT"
        fun copy() = Block(ArrayList(props), ArrayList(subs))
        val recurrenceId: Moment? get() = prop("RECURRENCE-ID")?.let { parseMoment(it) }
    }

    private class Document(val head: MutableList<String>, val events: MutableList<Block>, val tail: List<String>) {
        fun text(): String = (head + events.flatMap { it.lines() } + tail).joinToString("\r\n") { fold(it) } + "\r\n"
        val master: Block? get() = events.firstOrNull { it.prop("RECURRENCE-ID") == null }
    }

    private fun nameOf(line: String) = line.takeWhile { it != ':' && it != ';' }.trim().uppercase(Locale.US)

    private fun read(raw: String): Document {
        val head = ArrayList<String>()
        val tail = ArrayList<String>()
        val events = ArrayList<Block>()
        var current: Block? = null
        var sub: ArrayList<String>? = null
        var depth = 0
        for (line in unfold(raw)) {
            if (line.isBlank()) continue
            val upper = line.trim().uppercase(Locale.US)
            val block = current
            if (block == null) {
                when {
                    upper == "BEGIN:VEVENT" -> current = Block()
                    upper == "END:VCALENDAR" -> tail += line
                    else -> head += line
                }
                continue
            }
            val open = sub
            when {
                upper.startsWith("BEGIN:") -> {
                    depth++
                    if (open == null) sub = arrayListOf(line) else open += line
                }
                open != null -> {
                    open += line
                    if (upper.startsWith("END:") && --depth == 0) { block.subs += open; sub = null }
                }
                upper == "END:VEVENT" -> { events += block; current = null }
                else -> block.props += line
            }
        }
        return Document(head, events, tail)
    }

    private fun Moment.ms() = zoned.toInstant().toEpochMilli()

    private fun durationOf(b: Block, start: Moment): Long {
        val end = b.prop("DTEND")?.let { parseMoment(it) }
        return when {
            end != null -> end.ms() - start.ms()
            b.prop("DURATION") != null -> parseDuration(b.prop("DURATION")!!.value)
            start.allDay -> 24L * 3600_000
            else -> 0L
        }.coerceAtLeast(0)
    }

    /** Minuten vor Beginn, falls der Alarm eine einfache Anzeige-Erinnerung ist. */
    private fun reminderOf(alarm: List<String>): Int? {
        val action = alarm.firstOrNull { nameOf(it) == "ACTION" }?.substringAfter(':')?.trim()
        if (action.equals("EMAIL", true) || action.equals("NONE", true)) return null
        val trigger = alarm.firstOrNull { nameOf(it) == "TRIGGER" }?.let { parseProp(it) } ?: return null
        if (trigger.params["RELATED"].equals("END", true) || !DURATION.matches(trigger.value.trim())) return null
        return (-parseDuration(trigger.value) / 60_000).toInt()
    }

    /**
     * Liest alle Termine einer .ics-Datei und liefert die Vorkommen im Zeitfenster
     * [windowStart, windowEnd] (Millisekunden).
     */
    fun parse(
        raw: String, href: String, etag: String, calendarUrl: String,
        windowStart: Long, windowEnd: Long
    ): List<CalEvent> {
        val events = read(raw).events
        val exceptions = events.mapNotNull { it.recurrenceId?.ms() }.toSet()
        val results = ArrayList<CalEvent>()
        for (ev in events) {
            if (ev.prop("STATUS")?.value?.trim().equals("CANCELLED", true)) continue
            val start = ev.prop("DTSTART")?.let { parseMoment(it) } ?: continue
            val duration = durationOf(ev, start)
            val recurrenceId = ev.recurrenceId
            val rrule = if (recurrenceId == null) ev.prop("RRULE")?.value?.trim().orEmpty() else ""
            val template = CalEvent(
                uid = ev.prop("UID")?.value?.trim().orEmpty().ifEmpty { href },
                href = href, etag = etag, calendarUrl = calendarUrl,
                title = unescape(ev.prop("SUMMARY")?.value.orEmpty()).ifBlank { "(Ohne Titel)" },
                start = 0, end = 0, allDay = start.allDay,
                location = unescape(ev.prop("LOCATION")?.value.orEmpty()),
                description = unescape(ev.prop("DESCRIPTION")?.value.orEmpty()),
                recurring = rrule.isNotEmpty() || recurrenceId != null,
                rrule = rrule,
                reminders = ev.subs.filter { it.first().trim().equals("BEGIN:VALARM", true) }.mapNotNull { reminderOf(it) }.distinct().sorted(),
                url = ev.prop("URL")?.value?.trim().orEmpty(),
                busy = !ev.prop("TRANSP")?.value?.trim().equals("TRANSPARENT", true),
                isPrivate = ev.prop("CLASS")?.value?.trim()?.uppercase(Locale.US) in setOf("PRIVATE", "CONFIDENTIAL"),
                isException = recurrenceId != null
            )
            val excluded = ev.all("EXDATE").flatMap { p ->
                p.value.split(',').mapNotNull { parseMoment(Prop("EXDATE", p.params, it))?.ms() }
            }.toSet()
            val starts = if (rrule.isEmpty()) listOf(start.zoned) else expand(start.zoned, Rule(rrule), Instant.ofEpochMilli(windowEnd))
            for (s in starts) {
                val from = s.toInstant().toEpochMilli()
                if (recurrenceId == null && (from in excluded || (rrule.isNotEmpty() && from in exceptions))) continue
                // Ganztägig in Kalendertagen rechnen, damit die Zeitumstellung nichts verschiebt
                val to = if (start.allDay) s.plusDays((duration + 43_200_000) / 86_400_000).toInstant().toEpochMilli() else from + duration
                if (to < windowStart || from > windowEnd) continue
                results.add(template.copy(start = from, end = to, originalStart = recurrenceId?.ms() ?: from))
            }
        }
        return results
    }

    private val DURATION = Regex("^([+-])?P(?:(\\d+)W)?(?:(\\d+)D)?(?:T(?:(\\d+)H)?(?:(\\d+)M)?(?:(\\d+)S)?)?$", RegexOption.IGNORE_CASE)

    private fun parseDuration(v: String): Long {
        val g = DURATION.find(v.trim())?.groupValues ?: return 0
        fun n(i: Int) = g[i].toLongOrNull() ?: 0L
        val ms = ((n(2) * 7 + n(3)) * 86400 + n(4) * 3600 + n(5) * 60 + n(6)) * 1000
        return if (g[1] == "-") -ms else ms
    }

    // ---------------------------------------------------------------- Schreiben

    private fun fold(line: String): String {
        val bytes = line.toByteArray(Charsets.UTF_8)
        if (bytes.size <= 75) return line
        val sb = StringBuilder()
        var count = 0
        var limit = 75
        for (ch in line) {
            val size = ch.toString().toByteArray(Charsets.UTF_8).size
            if (count + size > limit) {
                sb.append("\r\n ")
                count = 1
                limit = 75
            }
            sb.append(ch)
            count += size
        }
        return sb.toString()
    }

    private fun utc(ms: Long): String = DATE_TIME.format(Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC)) + "Z"

    // --- Zeitzonen

    private fun isUtc(zone: ZoneId) = zone is ZoneOffset || zone.id in setOf("UTC", "GMT", "Etc/UTC", "Z")

    private fun offsetText(o: ZoneOffset): String {
        val s = kotlin.math.abs(o.totalSeconds)
        return (if (o.totalSeconds < 0) "-" else "+") + "%02d%02d".format(Locale.US, s / 3600, s / 60 % 60)
    }

    /** Beschreibt die Zeitzone mit ihren heutigen Umstellungsregeln, wie es iCalendar verlangt. */
    private fun timezoneLines(zone: ZoneId): List<String> {
        val rules = zone.rules
        val out = arrayListOf("BEGIN:VTIMEZONE", "TZID:${zone.id}")
        if (rules.transitionRules.isEmpty()) {
            val offset = offsetText(rules.getStandardOffset(Instant.now()))
            out += listOf("BEGIN:STANDARD", "DTSTART:19700101T000000", "TZOFFSETFROM:$offset", "TZOFFSETTO:$offset", "END:STANDARD")
        }
        for (r in rules.transitionRules) {
            val kind = if (r.offsetAfter == r.standardOffset) "STANDARD" else "DAYLIGHT"
            val length = r.month.length(false)
            val day = r.dayOfMonthIndicator
            val by = when {
                r.dayOfWeek == null -> "BYMONTHDAY=$day"
                day == -1 || day + 6 == length -> "BYDAY=-1${Recurrence.code(r.dayOfWeek)}"
                day > 0 -> "BYDAY=${Recurrence.code(r.dayOfWeek)};BYMONTHDAY=" + (day..minOf(day + 6, length)).joinToString(",")
                else -> "BYDAY=${Recurrence.code(r.dayOfWeek)};BYMONTHDAY=" + (day - 6..day).joinToString(",")
            }
            out += listOf(
                "BEGIN:$kind",
                "DTSTART:${DATE_TIME.format(r.createTransition(1970).dateTimeBefore)}",
                "RRULE:FREQ=YEARLY;BYMONTH=${r.month.value};$by",
                "TZOFFSETFROM:${offsetText(r.offsetBefore)}",
                "TZOFFSETTO:${offsetText(r.offsetAfter)}",
                "END:$kind"
            )
        }
        out += "END:VTIMEZONE"
        return out
    }

    /** Fügt die Zeitzone hinzu, falls ein Termin sie nutzt und sie noch fehlt. */
    private fun ensureTimezone(doc: Document, zone: ZoneId) {
        if (isUtc(zone)) return
        val used = doc.events.any { e -> e.props.any { it.contains("TZID=${zone.id}:") } }
        val known = doc.head.any { it.trim() == "TZID:${zone.id}" }
        if (used && !known) doc.head += timezoneLines(zone)
    }

    private fun stamp(name: String, t: LocalDateTime, zone: ZoneId, allDay: Boolean): String = when {
        allDay -> "$name;VALUE=DATE:${DATE.format(t)}"
        isUtc(zone) -> "$name:${DATE_TIME.format(t)}Z"
        else -> "$name;TZID=${zone.id}:${DATE_TIME.format(t)}"
    }

    private fun local(ms: Long, zone: ZoneId): LocalDateTime = Instant.ofEpochMilli(ms).atZone(zone).toLocalDateTime()

    // --- Felder

    /** Länge der Eingabe: ganze Tage (Ende einschließlich) oder Millisekunden. */
    private fun lastDayExclusive(input: EventInput): LocalDate {
        val s = localDate(input.start)
        val e = localDate(input.end)
        return (if (e.isBefore(s)) s else e).plusDays(1)
    }

    private fun setTimes(b: Block, start: LocalDateTime, input: EventInput, zone: ZoneId) {
        b.drop("DTSTART", "DTEND", "DURATION")
        b.props += stamp("DTSTART", start, zone, input.allDay)
        val end = if (input.allDay) {
            val days = lastDayExclusive(input).toEpochDay() - localDate(input.start).toEpochDay()
            start.toLocalDate().plusDays(days).atStartOfDay()
        } else {
            start.atZone(zone).toInstant().plusMillis((input.end - input.start).coerceAtLeast(0)).atZone(zone).toLocalDateTime()
        }
        b.props += stamp("DTEND", end, zone, input.allDay)
    }

    private fun setText(b: Block, name: String, value: String, old: String?, raw: Boolean = false) {
        if (old != null && old == value) return
        b.drop(name)
        if (value.isNotBlank()) b.props += "$name:" + if (raw) value.replace("\r", "").replace("\n", "").trim() else escape(value)
    }

    private fun duration(minutes: Int): String {
        val m = kotlin.math.abs(minutes)
        val body = when {
            m == 0 -> "PT0M"
            m % 1440 == 0 -> "P${m / 1440}D"
            m % 60 == 0 -> "PT${m / 60}H"
            else -> "PT${m}M"
        }
        return if (minutes > 0) "-$body" else body
    }

    /** Übernimmt die Eingaben; unveränderte Felder (gegenüber [old]) bleiben wörtlich stehen. */
    private fun setFields(b: Block, input: EventInput, old: CalEvent?) {
        val oldTitle = old?.title?.takeIf { b.prop("SUMMARY") != null }
        setText(b, "SUMMARY", input.title, oldTitle)
        setText(b, "LOCATION", input.location, old?.location?.trim())
        setText(b, "DESCRIPTION", input.description, old?.description?.trim())
        if (old != null && old.description.trim() != input.description) b.drop("X-ALT-DESC")
        setText(b, "URL", input.url, old?.url, raw = true)
        if (old == null || old.busy != input.busy) {
            b.drop("TRANSP")
            b.props += "TRANSP:" + if (input.busy) "OPAQUE" else "TRANSPARENT"
        }
        if ((old?.isPrivate ?: false) != input.isPrivate) {
            b.drop("CLASS")
            if (input.isPrivate) b.props += "CLASS:PRIVATE"
        }
        val reminders = input.reminders.distinct().sorted()
        if (old == null || old.reminders != reminders) {
            b.subs.removeAll { it.first().trim().equals("BEGIN:VALARM", true) && reminderOf(it) != null }
            reminders.forEach {
                b.subs += listOf("BEGIN:VALARM", "ACTION:DISPLAY", "DESCRIPTION:${escape(input.title)}", "TRIGGER:${duration(it)}", "END:VALARM")
            }
        }
        val sequence = b.prop("SEQUENCE")?.value?.trim()?.toIntOrNull() ?: 0
        b.drop("DTSTAMP", "LAST-MODIFIED", "SEQUENCE")
        b.props += "DTSTAMP:${utc(System.currentTimeMillis())}"
        b.props += "LAST-MODIFIED:${utc(System.currentTimeMillis())}"
        if (old != null) b.props += "SEQUENCE:${sequence + 1}"
    }

    /** Legt den ersten Termin auf einen Wochentag, der zur Regel passt. */
    private fun align(start: LocalDateTime, rrule: String): LocalDateTime {
        val days = Recurrence.parse(rrule)?.takeIf { it.freq == Frequency.WEEKLY }?.days.orEmpty()
        if (days.isEmpty()) return start
        return (0L..6L).map { start.plusDays(it) }.first { it.dayOfWeek in days }
    }

    fun build(uid: String, input: EventInput): String {
        val zone = ZoneId.systemDefault()
        val b = Block()
        b.props += "UID:$uid"
        b.props += "CREATED:${utc(System.currentTimeMillis())}"
        setTimes(b, align(local(input.start, zone), input.rrule), input, zone)
        if (input.rrule.isNotBlank()) b.props += "RRULE:" + Recurrence.normalizeUntil(input.rrule, input.allDay)
        setFields(b, input, null)
        val doc = Document(
            arrayListOf("BEGIN:VCALENDAR", "VERSION:2.0", "PRODID:-//Tedoki Labs//Amelia//DE"), arrayListOf(b), listOf("END:VCALENDAR")
        )
        ensureTimezone(doc, zone)
        return doc.text()
    }

    private fun timesChanged(old: CalEvent, input: EventInput): Boolean {
        if (old.allDay != input.allDay) return true
        if (!input.allDay) return old.start != input.start || old.end != input.end
        return localDate(old.start) != localDate(input.start) || localDate(old.end) != lastDayExclusive(input)
    }

    /** Zeitzone des Termins behalten, wenn sie bekannt ist; sonst die des Geräts. */
    private fun writeZone(b: Block): ZoneId {
        val id = b.prop("DTSTART")?.params?.get("TZID") ?: return ZoneId.systemDefault()
        return try { ZoneId.of(id) } catch (_: Exception) { ZoneId.systemDefault() }
    }

    /**
     * Ändert einen vorhandenen Termin. [old] ist das angetippte Vorkommen. Bei Serien gilt die
     * Änderung für alle ([wholeSeries]) oder nur für dieses eine. Unbekannte Felder wie
     * Teilnehmer bleiben erhalten.
     */
    fun update(raw: String, old: CalEvent, input: EventInput, wholeSeries: Boolean = true): String {
        val doc = read(raw)
        val master = doc.master
        val changed = timesChanged(old, input)

        if (old.isException || (old.recurring && !wholeSeries)) {
            val existing = doc.events.firstOrNull { it.recurrenceId?.ms() == old.originalStart }
            val block = existing ?: (master ?: throw IllegalStateException("Serie nicht gefunden")).copy().also { b ->
                b.props += recurrenceStamp(master, "RECURRENCE-ID", old.originalStart)
                b.drop("RRULE", "RDATE", "EXDATE", "EXRULE")
                doc.events += b
            }
            // Kopien der Serie tragen noch deren ersten Termin: Zeiten immer setzen
            if (changed || existing == null) {
                val zone = writeZone(block)
                setTimes(block, if (input.allDay) localDate(input.start).atStartOfDay() else local(input.start, zone), input, zone)
                ensureTimezone(doc, zone)
            }
            setFields(block, input, old)
            return doc.text()
        }

        val block = master ?: doc.events.firstOrNull() ?: throw IllegalStateException("Termin nicht lesbar")
        val ruleChanged = old.rrule != input.rrule
        val start = block.prop("DTSTART")?.let { parseMoment(it) }
        if (start != null && (changed || ruleChanged)) {
            val zone = if (start.allDay) ZoneId.systemDefault() else writeZone(block)
            fun day(ms: Long, allDay: Boolean) = if (allDay) localDate(ms) else local(ms, zone).toLocalDate()
            val shift = day(input.start, input.allDay).toEpochDay() - day(old.start, old.allDay).toEpochDay()
            val time = if (input.allDay) LocalTime.MIDNIGHT else local(input.start, zone).toLocalTime()
            fun moved(m: Moment): LocalDateTime =
                (if (m.allDay) m.zoned.toLocalDate() else m.zoned.withZoneSameInstant(zone).toLocalDate()).plusDays(shift).atTime(time)

            if (changed) {
                // Ausnahmen beziehen sich auf die alten Zeiten und wandern deshalb mit
                val excluded = block.all("EXDATE").flatMap { p -> p.value.split(',').mapNotNull { parseMoment(Prop("EXDATE", p.params, it)) } }
                block.drop("EXDATE")
                excluded.forEach { block.props += stamp("EXDATE", moved(it), zone, input.allDay) }
                doc.events.filter { it !== block }.forEach { e ->
                    val id = e.recurrenceId ?: return@forEach
                    e.drop("RECURRENCE-ID")
                    e.props += stamp("RECURRENCE-ID", moved(id), zone, input.allDay)
                }
            }
            val first = if (changed) moved(start) else if (start.allDay) start.zoned.toLocalDateTime() else start.zoned.withZoneSameInstant(zone).toLocalDateTime()
            val aligned = if (ruleChanged) align(first, input.rrule) else first
            if (changed || aligned != first) setTimes(block, aligned, input, zone)
            val rrule = block.prop("RRULE")?.value
            block.drop("RRULE")
            if (input.rrule.isNotBlank()) {
                block.props += "RRULE:" + Recurrence.normalizeUntil(if (ruleChanged) input.rrule else rrule ?: input.rrule, input.allDay)
            } else {
                block.drop("EXDATE", "RDATE")
                doc.events.removeAll { it !== block }
            }
            ensureTimezone(doc, zone)
        }
        setFields(block, input, old)
        return doc.text()
    }

    /** Zeitangabe in derselben Schreibweise wie der Beginn der Serie. */
    private fun recurrenceStamp(master: Block, name: String, ms: Long): String {
        val p = master.prop("DTSTART") ?: return "$name:${utc(ms)}"
        val m = parseMoment(p) ?: return "$name:${utc(ms)}"
        if (m.allDay) return "$name;VALUE=DATE:${DATE.format(localDate(ms))}"
        if (p.value.trim().endsWith("Z", true)) return "$name:${utc(ms)}"
        val tzid = p.params["TZID"]?.let { ";TZID=" + if (it.any { c -> c == ':' || c == ';' || c == ',' }) "\"$it\"" else it }.orEmpty()
        return "$name$tzid:${DATE_TIME.format(local(ms, m.zoned.zone))}"
    }

    /** Nimmt ein einzelnes Vorkommen aus der Serie. */
    fun removeOccurrence(raw: String, old: CalEvent): String {
        val doc = read(raw)
        doc.events.removeAll { it.recurrenceId?.ms() == old.originalStart }
        val master = doc.master ?: return doc.text()
        master.props += recurrenceStamp(master, "EXDATE", old.originalStart)
        return doc.text()
    }

    fun localDate(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate()
    fun localTime(ms: Long): LocalTime = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalTime()
}
