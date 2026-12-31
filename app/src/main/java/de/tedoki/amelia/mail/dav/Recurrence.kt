package de.tedoki.amelia.mail.dav

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class Frequency(val rule: String, val one: String, val many: String) {
    DAILY("DAILY", "Täglich", "Tage"),
    WEEKLY("WEEKLY", "Wöchentlich", "Wochen"),
    MONTHLY("MONTHLY", "Monatlich", "Monate"),
    YEARLY("YEARLY", "Jährlich", "Jahre")
}

/**
 * Wiederholung, wie sie sich im Editor einstellen lässt. Regeln mit weiteren Angaben
 * liefert [parse] als null; sie bleiben dann unverändert als Text erhalten.
 */
data class Recurrence(
    val freq: Frequency,
    val interval: Int = 1,
    /** Nur wöchentlich. */
    val days: Set<DayOfWeek> = emptySet(),
    /** Nur monatlich: „jeder n-te Wochentag“ (-1 = letzter), null = am selben Tag des Monats. */
    val nth: Int? = null,
    val nthDay: DayOfWeek? = null,
    val until: LocalDate? = null,
    val count: Int? = null
) {
    fun toRule(): String {
        val parts = ArrayList<String>()
        parts += "FREQ=${freq.rule}"
        if (interval > 1) parts += "INTERVAL=$interval"
        if (freq == Frequency.WEEKLY && days.isNotEmpty()) parts += "BYDAY=" + days.sorted().joinToString(",") { code(it) }
        if (freq == Frequency.MONTHLY && nth != null && nthDay != null) parts += "BYDAY=$nth${code(nthDay)}"
        if (until != null) parts += "UNTIL=${DATE.format(until)}" else if (count != null) parts += "COUNT=$count"
        return parts.joinToString(";")
    }

    /** Passt Wochentage an, wenn der Beginn auf ein anderes Datum gelegt wird. */
    fun moved(from: LocalDate, to: LocalDate): Recurrence {
        if (from == to) return this
        val shift = to.toEpochDay() - from.toEpochDay()
        return when {
            freq == Frequency.WEEKLY -> copy(days = days.map { it.plus(shift) }.toSet())
            freq == Frequency.MONTHLY && nth != null -> copy(nth = if (nth < 0 && isLast(to)) -1 else nthOf(to), nthDay = to.dayOfWeek)
            else -> this
        }
    }

    fun describe(): String {
        val sb = StringBuilder(if (interval == 1) freq.one else "Alle $interval ${freq.many}")
        if (freq == Frequency.WEEKLY && days.isNotEmpty()) {
            sb.append(if (days == WORKDAYS) " (Mo–Fr)" else " (" + days.sorted().joinToString(", ") { shortName(it) } + ")")
        }
        if (freq == Frequency.MONTHLY && nth != null && nthDay != null) sb.append(" am ${ordinal(nth)} ${longName(nthDay)}")
        if (until != null) sb.append(", bis ${GERMAN.format(until)}")
        else if (count != null) sb.append(", $count-mal")
        return sb.toString()
    }

    companion object {
        val WORKDAYS = setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)
        private val DATE = DateTimeFormatter.ofPattern("yyyyMMdd", Locale.US)
        private val DATE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss", Locale.US)
        private val GERMAN = DateTimeFormatter.ofPattern("dd.MM.yyyy", Locale.GERMANY)
        private val CODES = listOf("MO", "TU", "WE", "TH", "FR", "SA", "SU")
        private val SHORT = listOf("Mo", "Di", "Mi", "Do", "Fr", "Sa", "So")
        private val LONG = listOf("Montag", "Dienstag", "Mittwoch", "Donnerstag", "Freitag", "Samstag", "Sonntag")

        fun code(d: DayOfWeek) = CODES[d.value - 1]
        fun shortName(d: DayOfWeek) = SHORT[d.value - 1]
        fun longName(d: DayOfWeek) = LONG[d.value - 1]
        fun ordinal(n: Int) = if (n < 0) "letzten" else "$n."
        fun dayOf(code: String): DayOfWeek? = CODES.indexOf(code.uppercase(Locale.US)).takeIf { it >= 0 }?.let { DayOfWeek.of(it + 1) }

        /** Der wievielte seiner Art im Monat ist dieser Tag? */
        fun nthOf(d: LocalDate): Int = (d.dayOfMonth - 1) / 7 + 1
        fun isLast(d: LocalDate): Boolean = d.dayOfMonth + 7 > d.lengthOfMonth()

        fun parts(rule: String): Map<String, String> = rule.trim().split(';').mapNotNull { p ->
            val eq = p.indexOf('=')
            if (eq > 0) p.substring(0, eq).trim().uppercase(Locale.US) to p.substring(eq + 1).trim() else null
        }.toMap()

        /** Letzter Tag einer UNTIL-Angabe in Gerätezeit. */
        fun untilDate(value: String): LocalDate? = try {
            if (value.length == 8) LocalDate.parse(value, DATE)
            else {
                val t = LocalDateTime.parse(value.trimEnd('Z', 'z'), DATE_TIME)
                if (value.endsWith("Z", true)) t.atZone(ZoneOffset.UTC).withZoneSameInstant(ZoneId.systemDefault()).toLocalDate() else t.toLocalDate()
            }
        } catch (_: Exception) { null }

        fun parse(rule: String): Recurrence? {
            if (rule.isBlank()) return null
            val p = parts(rule)
            if (p.keys.any { it !in setOf("FREQ", "INTERVAL", "BYDAY", "UNTIL", "COUNT", "WKST") }) return null
            val freq = Frequency.values().firstOrNull { it.rule.equals(p["FREQ"], true) } ?: return null
            val interval = if (p["INTERVAL"] == null) 1 else p["INTERVAL"]?.toIntOrNull() ?: return null
            val until = p["UNTIL"]?.let { untilDate(it) ?: return null }
            val count = p["COUNT"]?.let { it.toIntOrNull() ?: return null }
            val tokens = p["BYDAY"]?.split(',')?.map { it.trim() }.orEmpty()
            val base = Recurrence(freq, interval, until = until, count = count)
            if (tokens.isEmpty()) return base
            return when (freq) {
                Frequency.WEEKLY -> base.copy(days = tokens.map { dayOf(it) ?: return null }.toSet())
                Frequency.MONTHLY -> {
                    val token = tokens.singleOrNull() ?: return null
                    val nth = token.dropLast(2).toIntOrNull()?.takeIf { it in 1..5 || it == -1 } ?: return null
                    base.copy(nth = nth, nthDay = dayOf(token.takeLast(2)) ?: return null)
                }
                else -> null
            }
        }

        fun describe(rule: String): String = when {
            rule.isBlank() -> "Nie"
            else -> parse(rule)?.describe() ?: "Eigene Regel (bleibt erhalten)"
        }

        /** UNTIL muss bei ganztägigen Terminen ein Datum sein, sonst ein UTC-Zeitpunkt. */
        fun normalizeUntil(rule: String, allDay: Boolean): String {
            val value = parts(rule)["UNTIL"] ?: return rule
            val day = untilDate(value) ?: return rule
            val fixed = when {
                allDay -> DATE.format(day)
                value.length == 8 -> DATE_TIME.format(
                    Instant.ofEpochMilli(day.plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli() - 1000).atZone(ZoneOffset.UTC)
                ) + "Z"
                else -> value
            }
            return rule.split(';').joinToString(";") { if (it.trim().startsWith("UNTIL=", true)) "UNTIL=$fixed" else it }
        }
    }
}
