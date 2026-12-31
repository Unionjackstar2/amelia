package de.tedoki.amelia.mail.dav

import de.tedoki.amelia.mail.mime.MimeUtil
import java.util.Locale
import java.util.UUID

/** Ein Kontakt vom Server (Rohtext bleibt erhalten, damit unbekannte Felder nicht verloren gehen). */
data class DavContact(
    val uid: String,
    val href: String,
    val etag: String,
    val bookUrl: String,
    val name: String,
    val given: String,
    val family: String,
    val emails: List<String>,
    val phones: List<String>,
    val org: String,
    val note: String,
    val raw: String,
    val accountId: Long = 0
)

data class ContactInput(
    val given: String,
    val family: String,
    val emails: List<String>,
    val phones: List<String>,
    val org: String = "",
    val note: String = ""
) {
    val displayName: String
        get() = listOf(given, family).filter { it.isNotBlank() }.joinToString(" ").ifBlank { org.ifBlank { emails.firstOrNull().orEmpty() } }
}

object VCard {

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

    private class Line(val group: String, val name: String, val params: String, val value: String)

    private fun parseLine(line: String): Line? {
        val colon = line.indexOf(':')
        if (colon <= 0) return null
        val head = line.substring(0, colon)
        val semi = head.indexOf(';')
        val nameWithGroup = if (semi >= 0) head.substring(0, semi) else head
        val params = if (semi >= 0) head.substring(semi + 1) else ""
        val dot = nameWithGroup.indexOf('.')
        val group = if (dot >= 0) nameWithGroup.substring(0, dot) else ""
        val name = (if (dot >= 0) nameWithGroup.substring(dot + 1) else nameWithGroup).uppercase(Locale.US)
        var value = line.substring(colon + 1)
        if (params.uppercase(Locale.US).contains("QUOTED-PRINTABLE")) {
            val charset = Regex("CHARSET=([A-Za-z0-9_-]+)", RegexOption.IGNORE_CASE).find(params)?.groupValues?.get(1)
            value = MimeUtil.decodeText(MimeUtil.decodeQuotedPrintable(value.toByteArray(Charsets.ISO_8859_1)), charset)
        }
        return Line(group, name, params, value)
    }

    private fun unescape(v: String): String = ICal.unescape(v)

    /** Teilt an unmaskierten Semikola (für das N-Feld). */
    private fun splitStructured(v: String): List<String> {
        val parts = ArrayList<String>()
        val cur = StringBuilder()
        var i = 0
        while (i < v.length) {
            val c = v[i]
            if (c == '\\' && i + 1 < v.length) { cur.append(c).append(v[i + 1]); i += 2; continue }
            if (c == ';') { parts.add(cur.toString()); cur.setLength(0) } else cur.append(c)
            i++
        }
        parts.add(cur.toString())
        return parts.map { unescape(it) }
    }

    fun parse(raw: String, href: String, etag: String, bookUrl: String): DavContact? {
        val lines = unfold(raw).mapNotNull { parseLine(it) }
        if (lines.none { it.name == "BEGIN" && it.value.equals("VCARD", true) }) return null
        var fn = ""
        var given = ""
        var family = ""
        var org = ""
        var note = ""
        var uid = ""
        val emails = ArrayList<String>()
        val phones = ArrayList<String>()
        for (l in lines) {
            when (l.name) {
                "FN" -> fn = unescape(l.value).trim()
                "N" -> {
                    val p = splitStructured(l.value)
                    family = p.getOrElse(0) { "" }.trim()
                    given = p.getOrElse(1) { "" }.trim()
                }
                "EMAIL" -> unescape(l.value).trim().removePrefix("mailto:").takeIf { it.isNotEmpty() }?.let { emails.add(it) }
                "TEL" -> unescape(l.value).trim().removePrefix("tel:").takeIf { it.isNotEmpty() }?.let { phones.add(it) }
                "ORG" -> org = splitStructured(l.value).filter { it.isNotBlank() }.joinToString(", ")
                "NOTE" -> note = unescape(l.value)
                "UID" -> uid = l.value.trim()
            }
        }
        val name = fn.ifBlank { listOf(given, family).filter { it.isNotBlank() }.joinToString(" ") }
            .ifBlank { org.ifBlank { emails.firstOrNull().orEmpty() } }
        return DavContact(uid.ifEmpty { href }, href, etag, bookUrl, name, given, family, emails, phones, org, note, raw)
    }

    private fun esc(v: String) = ICal.escape(v)

    private fun contactLines(input: ContactInput): List<String> {
        val lines = ArrayList<String>()
        lines += "FN:${esc(input.displayName)}"
        lines += "N:${esc(input.family)};${esc(input.given)};;;"
        input.emails.filter { it.isNotBlank() }.forEach { lines += "EMAIL;TYPE=INTERNET:${esc(it.trim())}" }
        input.phones.filter { it.isNotBlank() }.forEach { lines += "TEL:${esc(it.trim())}" }
        if (input.org.isNotBlank()) lines += "ORG:${esc(input.org)}"
        if (input.note.isNotBlank()) lines += "NOTE:${esc(input.note)}"
        return lines
    }

    private fun fold(line: String): String {
        if (line.toByteArray(Charsets.UTF_8).size <= 75) return line
        val sb = StringBuilder()
        var count = 0
        for (ch in line) {
            val size = ch.toString().toByteArray(Charsets.UTF_8).size
            if (count + size > 75) { sb.append("\r\n "); count = 1 }
            sb.append(ch)
            count += size
        }
        return sb.toString()
    }

    fun newUid(): String = UUID.randomUUID().toString()

    fun build(uid: String, input: ContactInput): String {
        val all = listOf("BEGIN:VCARD", "VERSION:3.0", "PRODID:-//Tedoki Labs//Amelia//DE", "UID:$uid") +
            contactLines(input) + listOf("END:VCARD")
        return all.joinToString("\r\n") { fold(it) } + "\r\n"
    }

    /**
     * Übernimmt nur, was sich geändert hat. Unveränderte Zeilen bleiben wörtlich stehen
     * (z. B. „mobil“/„Arbeit“ bei Telefonnummern), ebenso Foto, Adresse, Geburtstag usw.
     */
    fun update(raw: String, input: ContactInput): String {
        val old = parse(raw, "", "", "") ?: return build(newUid(), input)
        val nameChanged = old.given != input.given || old.family != input.family
        val mailsLeft = input.emails.map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
        val phonesLeft = input.phones.map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
        val orgChanged = old.org.trim() != input.org.trim()
        val noteChanged = old.note.trim() != input.note.trim()
        val out = ArrayList<String>()
        for (line in unfold(raw).filter { it.isNotEmpty() }) {
            val l = parseLine(line)
            when (l?.name) {
                "FN" -> if (!nameChanged) out += line
                "N" -> if (!nameChanged) {
                    out += line
                } else {
                    // Weitere Vornamen, Titel und Zusätze erhalten
                    val rest = splitStructured(l.value).drop(2)
                    out += "N:" + (listOf(input.family, input.given) + List(3) { rest.getOrElse(it) { "" } }).joinToString(";") { esc(it) }
                }
                "EMAIL" -> if (mailsLeft.remove(unescape(l.value).trim().removePrefix("mailto:"))) out += line
                "TEL" -> if (phonesLeft.remove(unescape(l.value).trim().removePrefix("tel:"))) out += line
                "ORG" -> if (!orgChanged) out += line
                "NOTE" -> if (!noteChanged) out += line
                "END" -> {
                    if (nameChanged) {
                        out += "FN:${esc(input.displayName)}"
                        if (out.none { it.startsWith("N:") }) out += "N:${esc(input.family)};${esc(input.given)};;;"
                    }
                    mailsLeft.forEach { out += "EMAIL;TYPE=INTERNET:${esc(it)}" }
                    phonesLeft.forEach { out += "TEL:${esc(it)}" }
                    if (orgChanged && input.org.isNotBlank()) out += "ORG:${esc(input.org)}"
                    if (noteChanged && input.note.isNotBlank()) out += "NOTE:${esc(input.note)}"
                    out += line
                }
                else -> out += line
            }
        }
        return out.joinToString("\r\n") { fold(it) } + "\r\n"
    }
}
