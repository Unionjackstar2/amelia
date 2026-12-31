package de.tedoki.amelia.mail.dav

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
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
    val accountId: Long = 0
)

/** Eingaben beim Anlegen/Ändern eines Termins. */
data class EventInput(
    val title: String,
    val start: Long,
    val end: Long,
    val allDay: Boolean,
    val location: String = "",
    val description: String = ""
)

/** Minimaler iCalendar-Leser und -Schreiber (VEVENT, einfache Wiederholungsregeln). */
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

    private class Rule(
        val freq: String,
        val interval: Int,
        val count: Int?,
        val until: ZonedDateTime?,
        val byDay: List<Pair<Int, DayOfWeek>>,
        val byMonthDay: Int?
    )

    private fun dayOf(token: String): DayOfWeek? = when (token.takeLast(2).uppercase(Locale.US)) {
        "MO" -> DayOfWeek.MONDAY
        "TU" -> DayOfWeek.TUESDAY
        "WE" -> DayOfWeek.WEDNESDAY
        "TH" -> DayOfWeek.THURSDAY
        "FR" -> DayOfWeek.FRIDAY
        "SA" -> DayOfWeek.SATURDAY
        "SU" -> DayOfWeek.SUNDAY
        else -> null
    }

    private fun parseRule(value: String): Rule? {
        val map = value.split(';').mapNotNull { p ->
            val eq = p.indexOf('=')
            if (eq > 0) p.substring(0, eq).uppercase(Locale.US) to p.substring(eq + 1) else null
        }.toMap()
        val freq = map["FREQ"]?.uppercase(Locale.US) ?: return null
        if (freq !in setOf("DAILY", "WEEKLY", "MONTHLY", "YEARLY")) return null
        val until = map["UNTIL"]?.let { u ->
            parseMoment(Prop("UNTIL", emptyMap(), u))?.zoned?.let { z -> if (u.length == 8) z.plusDays(1).minusSeconds(1) else z }
        }
        val byDay = map["BYDAY"]?.split(',')?.mapNotNull { t ->
            val d = dayOf(t) ?: return@mapNotNull null
            val n = t.dropLast(2).toIntOrNull() ?: 0
            n to d
        }.orEmpty()
        return Rule(
            freq, map["INTERVAL"]?.toIntOrNull()?.coerceAtLeast(1) ?: 1, map["COUNT"]?.toIntOrNull(), until,
            byDay, map["BYMONTHDAY"]?.toIntOrNull()
        )
    }

    /** Alle Starts einer Regel (vereinfacht), bis [limit] erreicht ist. */
    private fun expand(first: ZonedDateTime, rule: Rule, limit: ZonedDateTime): List<ZonedDateTime> {
        val out = ArrayList<ZonedDateTime>()
        var produced = 0
        fun add(t: ZonedDateTime): Boolean {
            if (t.isBefore(first)) return true
            if (rule.until != null && t.isAfter(rule.until)) return false
            if (t.isAfter(limit)) return false
            produced++
            out.add(t)
            return rule.count == null || produced < rule.count
        }
        var step = 0L
        var guard = 0
        while (guard++ < 6000) {
            val ok: Boolean = when (rule.freq) {
                "DAILY" -> add(first.plusDays(step * rule.interval))
                "WEEKLY" -> {
                    val weekStart = first.plusWeeks(step * rule.interval)
                    val days = if (rule.byDay.isEmpty()) listOf(first.dayOfWeek) else rule.byDay.map { it.second }
                    var cont = true
                    for (d in days.sortedBy { it.value }) {
                        val delta = d.value - first.dayOfWeek.value
                        val t = weekStart.plusDays(delta.toLong())
                        if (!add(t)) { cont = false; break }
                    }
                    cont
                }
                "MONTHLY" -> {
                    val base = first.plusMonths(step * rule.interval)
                    val t = if (rule.byDay.isNotEmpty()) {
                        val (n, d) = rule.byDay.first()
                        val adj = when {
                            n == 0 -> null
                            n > 0 -> TemporalAdjusters.dayOfWeekInMonth(n, d)
                            else -> TemporalAdjusters.lastInMonth(d)
                        }
                        if (adj == null) base else base.with(adj)
                    } else {
                        val day = rule.byMonthDay ?: first.dayOfMonth
                        val len = base.toLocalDate().lengthOfMonth()
                        if (day > len) null else base.withDayOfMonth(day)
                    }
                    if (t == null) true else add(t)
                }
                else -> add(first.plusYears(step * rule.interval))
            }
            if (!ok) break
            step++
            if (first.plus(step * rule.interval, when (rule.freq) {
                    "DAILY" -> ChronoUnit.DAYS
                    "WEEKLY" -> ChronoUnit.WEEKS
                    "MONTHLY" -> ChronoUnit.MONTHS
                    else -> ChronoUnit.YEARS
                }).isAfter(limit.plusYears(1))) break
        }
        return out
    }

    /**
     * Liest alle Termine einer .ics-Datei und liefert die Vorkommen im Zeitfenster
     * [windowStart, windowEnd] (Millisekunden).
     */
    fun parse(
        raw: String, href: String, etag: String, calendarUrl: String,
        windowStart: Long, windowEnd: Long
    ): List<CalEvent> {
        val lines = unfold(raw)
        class Ev(val props: MutableList<Prop> = ArrayList())
        val events = ArrayList<Ev>()
        var current: Ev? = null
        var depth = 0
        for (line in lines) {
            val upper = line.uppercase(Locale.US)
            if (upper == "BEGIN:VEVENT") { current = Ev(); depth = 0; continue }
            if (current != null) {
                if (upper.startsWith("BEGIN:")) { depth++; continue }   // z. B. VALARM
                if (upper.startsWith("END:")) {
                    if (depth > 0) { depth--; continue }
                    if (upper == "END:VEVENT") { events.add(current); current = null }
                    continue
                }
                if (depth == 0) parseProp(line)?.let { current.props.add(it) }
            }
        }
        if (events.isEmpty()) return emptyList()

        fun Ev.first(name: String) = props.firstOrNull { it.name == name }
        val results = ArrayList<CalEvent>()
        val overrides = HashSet<String>()
        for (ev in events) {
            val rid = ev.first("RECURRENCE-ID")?.let { parseMoment(it) }
            val uid = ev.first("UID")?.value.orEmpty()
            if (rid != null) overrides.add(uid + "@" + rid.zoned.toInstant().toEpochMilli())
        }
        val winStart = Instant.ofEpochMilli(windowStart)
        val winEnd = Instant.ofEpochMilli(windowEnd)
        for (ev in events) {
            if (ev.first("STATUS")?.value.equals("CANCELLED", true)) continue
            val startProp = ev.first("DTSTART") ?: continue
            val start = parseMoment(startProp) ?: continue
            val endMoment = ev.first("DTEND")?.let { parseMoment(it) }
            val durationMs = when {
                endMoment != null -> endMoment.zoned.toInstant().toEpochMilli() - start.zoned.toInstant().toEpochMilli()
                ev.first("DURATION") != null -> parseDuration(ev.first("DURATION")!!.value)
                start.allDay -> 24L * 3600_000
                else -> 0L
            }.coerceAtLeast(0)
            val uid = ev.first("UID")?.value.orEmpty().ifEmpty { href }
            val title = unescape(ev.first("SUMMARY")?.value.orEmpty()).ifBlank { "(Ohne Titel)" }
            val location = unescape(ev.first("LOCATION")?.value.orEmpty())
            val description = unescape(ev.first("DESCRIPTION")?.value.orEmpty())
            val rule = ev.first("RRULE")?.let { parseRule(it.value) }
            val recurrenceId = ev.first("RECURRENCE-ID") != null
            val exdates = HashSet<Long>()
            for (p in ev.props.filter { it.name == "EXDATE" }) {
                for (piece in p.value.split(',')) {
                    parseMoment(Prop("EXDATE", p.params, piece))?.let { exdates.add(it.zoned.toInstant().toEpochMilli()) }
                }
            }
            val starts: List<ZonedDateTime> = if (rule != null && !recurrenceId) {
                expand(start.zoned, rule, winEnd.atZone(ZoneOffset.UTC))
            } else listOf(start.zoned)
            for (s in starts) {
                val sMs = s.toInstant().toEpochMilli()
                if (sMs in exdates) continue
                if (rule != null && (uid + "@" + sMs) in overrides) continue
                val eMs = sMs + durationMs
                if (eMs < windowStart && sMs < windowStart) continue
                if (sMs > windowEnd) continue
                results.add(
                    CalEvent(uid, href, etag, calendarUrl, title, sMs, eMs, start.allDay, location, description, rule != null)
                )
            }
        }
        @Suppress("UNUSED_VARIABLE") val unused = winStart
        return results
    }

    private fun parseDuration(v: String): Long {
        val m = Regex("^([+-])?P(?:(\\d+)W)?(?:(\\d+)D)?(?:T(?:(\\d+)H)?(?:(\\d+)M)?(?:(\\d+)S)?)?$").find(v.trim()) ?: return 0
        val g = m.groupValues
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

    private fun eventLines(uid: String, input: EventInput): List<String> {
        val lines = ArrayList<String>()
        lines += "UID:$uid"
        lines += "DTSTAMP:${utc(System.currentTimeMillis())}"
        if (input.allDay) {
            val zone = ZoneId.systemDefault()
            val s = Instant.ofEpochMilli(input.start).atZone(zone).toLocalDate()
            var e = Instant.ofEpochMilli(input.end).atZone(zone).toLocalDate()
            if (!e.isAfter(s)) e = s.plusDays(1) else e = e.plusDays(1)
            lines += "DTSTART;VALUE=DATE:${DATE.format(s)}"
            lines += "DTEND;VALUE=DATE:${DATE.format(e)}"
        } else {
            lines += "DTSTART:${utc(input.start)}"
            lines += "DTEND:${utc(maxOf(input.end, input.start))}"
        }
        lines += "SUMMARY:${escape(input.title)}"
        if (input.location.isNotBlank()) lines += "LOCATION:${escape(input.location)}"
        if (input.description.isNotBlank()) lines += "DESCRIPTION:${escape(input.description)}"
        return lines
    }

    fun build(uid: String, input: EventInput): String {
        val all = listOf("BEGIN:VCALENDAR", "VERSION:2.0", "PRODID:-//Tedoki Labs//Amelia//DE", "BEGIN:VEVENT") +
            eventLines(uid, input) + listOf("END:VEVENT", "END:VCALENDAR")
        return all.joinToString("\r\n") { fold(it) } + "\r\n"
    }

    /** Ändert einen vorhandenen Termin, übrige Felder (Teilnehmer, Erinnerungen …) bleiben erhalten. */
    fun update(raw: String, input: EventInput, keepTimes: Boolean = false): String {
        val lines = unfold(raw).filter { it.isNotEmpty() }
        val replaced = if (keepTimes) setOf("SUMMARY", "LOCATION", "DESCRIPTION", "DTSTAMP")
        else setOf("DTSTART", "DTEND", "DURATION", "SUMMARY", "LOCATION", "DESCRIPTION", "DTSTAMP")
        val uid = lines.firstOrNull { it.uppercase(Locale.US).startsWith("UID") }?.substringAfter(':').orEmpty()
        val out = ArrayList<String>()
        var depth = 0
        var inEvent = false
        var done = false
        for (line in lines) {
            val upper = line.uppercase(Locale.US)
            if (!done && upper == "BEGIN:VEVENT") { inEvent = true; depth = 0; out += line; continue }
            if (inEvent) {
                if (upper.startsWith("BEGIN:")) { depth++; out += line; continue }
                if (upper.startsWith("END:")) {
                    if (depth > 0) { depth--; out += line; continue }
                    if (upper == "END:VEVENT") {
                        out += eventLines(uid, input).filter { l ->
                            !l.startsWith("UID:") && (!keepTimes || !(l.startsWith("DTSTART") || l.startsWith("DTEND")))
                        }
                        out += line
                        inEvent = false
                        done = true
                        continue
                    }
                }
                if (depth == 0) {
                    val name = line.substringBefore(':').substringBefore(';').uppercase(Locale.US)
                    if (name in replaced) continue
                    if (name == "SEQUENCE") continue
                }
            }
            out += line
        }
        return out.joinToString("\r\n") { fold(it) } + "\r\n"
    }

    fun localDate(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate()
    fun localTime(ms: Long): LocalTime = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalTime()
}
