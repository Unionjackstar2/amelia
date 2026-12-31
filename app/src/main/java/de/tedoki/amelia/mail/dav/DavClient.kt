package de.tedoki.amelia.mail.dav

import de.tedoki.amelia.mail.net.MailException
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.net.URI
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

enum class CollectionKind { CALENDAR, ADDRESSBOOK }

data class DavCollection(val url: String, val name: String, val kind: CollectionKind, val color: Int? = null, val writable: Boolean = true)

data class DavDiscovery(val calendars: List<DavCollection>, val books: List<DavCollection>)

/** Eine Antwort-Zeile aus einem Multistatus: href plus Eigenschaften (lokaler Name → Text). */
data class DavEntry(val href: String, val props: Map<String, String>)

/** CalDAV/CardDAV-Aufrufe: Erkennen, Auflisten, Schreiben, Löschen. */
class DavClient(private val http: DavHttp) {

    // ---------------------------------------------------------------- XML

    private fun parseXml(bytes: ByteArray): Element? {
        if (bytes.isEmpty()) return null
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = true
        try { factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) } catch (_: Exception) {}
        try { factory.isExpandEntityReferences = false } catch (_: Exception) {}
        return try {
            factory.newDocumentBuilder().parse(bytes.inputStream()).documentElement
        } catch (_: Exception) { null }
    }

    private fun children(e: Element): List<Element> {
        val out = ArrayList<Element>()
        var n: Node? = e.firstChild
        while (n != null) {
            if (n.nodeType == Node.ELEMENT_NODE) out.add(n as Element)
            n = n.nextSibling
        }
        return out
    }

    private fun local(e: Element): String = (e.localName ?: e.nodeName.substringAfter(':')).lowercase(Locale.US)

    /** Liest einen Multistatus; nur Eigenschaften mit Status 200 zählen. */
    internal fun parseMultistatus(bytes: ByteArray): List<DavEntry> {
        val root = parseXml(bytes) ?: return emptyList()
        val entries = ArrayList<DavEntry>()
        for (resp in children(root).filter { local(it) == "response" }) {
            var href = ""
            val props = LinkedHashMap<String, String>()
            for (child in children(resp)) {
                when (local(child)) {
                    "href" -> href = child.textContent.trim()
                    "propstat" -> {
                        val status = children(child).firstOrNull { local(it) == "status" }?.textContent.orEmpty()
                        if (!status.contains(" 200")) continue
                        val prop = children(child).firstOrNull { local(it) == "prop" } ?: continue
                        for (p in children(prop)) {
                            props[local(p)] = when (local(p)) {
                                "current-user-privilege-set" ->
                                    children(p).flatMap { children(it) }.joinToString(",") { local(it) }
                                "resourcetype" -> children(p).joinToString(",") { local(it) }
                                "supported-calendar-component-set" ->
                                    children(p).filter { local(it) == "comp" }.joinToString(",") { it.getAttribute("name").uppercase(Locale.US) }
                                else -> p.textContent.trim()
                            }
                        }
                    }
                }
            }
            if (href.isNotEmpty()) entries.add(DavEntry(href, props))
        }
        return entries
    }

    private fun resolve(base: String, href: String): String = URI(base).resolve(href).toString()

    private fun propfind(url: String, depth: Int, props: String): DavResponse {
        val body = """<?xml version="1.0" encoding="utf-8"?>
<d:propfind xmlns:d="DAV:" xmlns:c="urn:ietf:params:xml:ns:caldav" xmlns:card="urn:ietf:params:xml:ns:carddav" xmlns:cs="http://calendarserver.org/ns/">
<d:prop>$props</d:prop></d:propfind>""".toByteArray(Charsets.UTF_8)
        return http.request(
            "PROPFIND", url,
            mapOf("Depth" to depth.toString(), "Content-Type" to "application/xml; charset=utf-8"),
            body
        )
    }

    private fun ok(r: DavResponse) = r.status in 200..299

    // ---------------------------------------------------------------- Erkennen

    private fun home(startUrl: String, kind: CollectionKind): String? {
        val homeProp = if (kind == CollectionKind.CALENDAR) "c:calendar-home-set" else "card:addressbook-home-set"
        val homeName = if (kind == CollectionKind.CALENDAR) "calendar-home-set" else "addressbook-home-set"
        val first = propfind(startUrl, 0, "<d:current-user-principal/><$homeProp/>")
        if (!ok(first)) return null
        val entry = parseMultistatus(first.body).firstOrNull() ?: return null
        entry.props[homeName]?.takeIf { it.isNotBlank() }?.let { return resolve(first.url, it) }
        val principal = entry.props["current-user-principal"]?.takeIf { it.isNotBlank() } ?: return null
        val principalUrl = resolve(first.url, principal)
        val second = propfind(principalUrl, 0, "<$homeProp/>")
        if (!ok(second)) return null
        val e2 = parseMultistatus(second.body).firstOrNull() ?: return null
        return e2.props[homeName]?.takeIf { it.isNotBlank() }?.let { resolve(second.url, it) }
    }

    private fun collections(homeUrl: String, kind: CollectionKind): List<DavCollection> {
        val r = propfind(homeUrl, 1, "<d:resourcetype/><d:displayname/><d:current-user-privilege-set/><c:supported-calendar-component-set/><a:calendar-color xmlns:a=\"http://apple.com/ns/ical/\"/>")
        if (!ok(r)) return emptyList()
        val wanted = if (kind == CollectionKind.CALENDAR) "calendar" else "addressbook"
        return parseMultistatus(r.body).mapNotNull { e ->
            val types = e.props["resourcetype"].orEmpty().split(',')
            if (wanted !in types) return@mapNotNull null
            if (kind == CollectionKind.CALENDAR) {
                val comps = e.props["supported-calendar-component-set"].orEmpty()
                if (comps.isNotEmpty() && "VEVENT" !in comps) return@mapNotNull null
            }
            val url = resolve(r.url, e.href)
            // Automatische Liste „Kürzlich kontaktiert“ der Nextcloud: nur Dubletten
            if ("z-app-generated--contactsinteraction" in url) return@mapNotNull null
            // Freigegebene Kalender oder der Geburtstagskalender sind oft nur lesbar
            val rights = e.props["current-user-privilege-set"]?.split(',')?.filter { it.isNotEmpty() }.orEmpty()
            val writable = rights.isEmpty() || rights.any { it in setOf("all", "write", "write-content", "bind") }
            val name = e.props["displayname"].orEmpty().ifBlank { url.trimEnd('/').substringAfterLast('/') }
            DavCollection(url, name, kind, parseColor(e.props["calendar-color"]), writable)
        }
    }

    /** Kalenderfarbe des Anbieters (#RRGGBB oder #RRGGBBAA) als deckender ARGB-Wert. */
    internal fun parseColor(value: String?): Int? {
        val hex = Regex("^#([0-9a-fA-F]{6})([0-9a-fA-F]{2})?$").find(value?.trim().orEmpty())?.groupValues?.get(1) ?: return null
        return hex.toInt(16) or (0xFF shl 24)
    }

    private class Search(val found: List<DavCollection>, val answered: Boolean, val error: Exception?)

    private fun search(startUrls: List<String>, kind: CollectionKind): Search {
        var answered = false
        var authError: MailException? = null
        var otherError: Exception? = null
        for (start in startUrls) {
            val host = URI(start).host
            try {
                val home = home(start, kind)
                answered = true
                // Wer die Adresse eines einzelnen Kalenders einträgt, bekommt genau diesen
                val list = home?.let { collections(it, kind) }.orEmpty().ifEmpty { collections(start, kind) }
                if (list.isNotEmpty()) return Search(list, true, null)
            } catch (e: MailException) {
                if (e.kind == MailException.Kind.AUTH) {
                    authError = authError ?: e
                    answered = true
                    // Falsches Passwort beim bekannten Anbieter: nicht weiter durchprobieren
                    if (http.isTrusted(host)) break
                } else {
                    otherError = otherError ?: e
                }
            } catch (e: Exception) {
                otherError = otherError ?: e
            }
        }
        return Search(emptyList(), answered, authError ?: otherError.takeIf { !answered })
    }

    /**
     * Probiert die Startadressen der Reihe nach durch und liefert, was der Server anbietet.
     * Wirft einen Fehler, wenn die Anmeldung scheitert oder gar kein Server erreichbar war,
     * damit „offline“ nicht wie „kein Kalender vorhanden“ aussieht.
     */
    fun discover(calendarUrls: List<String>, bookUrls: List<String>): DavDiscovery {
        val calendars = search(calendarUrls, CollectionKind.CALENDAR)
        val books = search(bookUrls, CollectionKind.ADDRESSBOOK)
        if (calendars.found.isEmpty() && books.found.isEmpty()) {
            (calendars.error ?: books.error)?.let { throw it }
        }
        return DavDiscovery(calendars.found, books.found)
    }

    // ---------------------------------------------------------------- Lesen

    private val stamp = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'", Locale.US).withZone(ZoneOffset.UTC)

    fun listEvents(cal: DavCollection, from: Long, to: Long): List<DavResource> {
        val body = """<?xml version="1.0" encoding="utf-8"?>
<c:calendar-query xmlns:d="DAV:" xmlns:c="urn:ietf:params:xml:ns:caldav">
<d:prop><d:getetag/><c:calendar-data/></d:prop>
<c:filter><c:comp-filter name="VCALENDAR"><c:comp-filter name="VEVENT">
<c:time-range start="${stamp.format(Instant.ofEpochMilli(from))}" end="${stamp.format(Instant.ofEpochMilli(to))}"/>
</c:comp-filter></c:comp-filter></c:filter></c:calendar-query>""".toByteArray(Charsets.UTF_8)
        val r = http.request("REPORT", cal.url, mapOf("Depth" to "1", "Content-Type" to "application/xml; charset=utf-8"), body)
        if (!ok(r)) throw MailException("Kalender „${cal.name}“ konnte nicht geladen werden (Fehler ${r.status}).")
        return parseMultistatus(r.body).mapNotNull { e ->
            val data = e.props["calendar-data"] ?: return@mapNotNull null
            DavResource(resolve(r.url, e.href), e.props["getetag"].orEmpty(), cal.url, data)
        }
    }

    fun listContacts(book: DavCollection): List<DavResource> {
        val body = """<?xml version="1.0" encoding="utf-8"?>
<card:addressbook-query xmlns:d="DAV:" xmlns:card="urn:ietf:params:xml:ns:carddav">
<d:prop><d:getetag/><card:address-data/></d:prop></card:addressbook-query>""".toByteArray(Charsets.UTF_8)
        val r = http.request("REPORT", book.url, mapOf("Depth" to "1", "Content-Type" to "application/xml; charset=utf-8"), body)
        if (!ok(r)) throw MailException("Adressbuch „${book.name}“ konnte nicht geladen werden (Fehler ${r.status}).")
        return parseMultistatus(r.body).mapNotNull { e ->
            val data = e.props["address-data"] ?: return@mapNotNull null
            DavResource(resolve(r.url, e.href), e.props["getetag"].orEmpty(), book.url, data)
        }
    }

    // ---------------------------------------------------------------- Schreiben

    /** Legt eine Datei an (ifMatch = null) oder ersetzt sie (ifMatch = ETag). Gibt das neue ETag zurück. */
    fun put(url: String, contentType: String, body: String, ifMatch: String?, create: Boolean): String {
        val headers = LinkedHashMap<String, String>()
        headers["Content-Type"] = contentType
        if (create) headers["If-None-Match"] = "*" else if (!ifMatch.isNullOrBlank()) headers["If-Match"] = ifMatch
        val r = http.request("PUT", url, headers, body.toByteArray(Charsets.UTF_8))
        if (r.status == 412) throw MailException(CHANGED)
        if (r.status !in 200..299) throw MailException("Der Server hat das Speichern abgelehnt (Fehler ${r.status}).")
        return r.headers["etag"].orEmpty()
    }

    fun delete(url: String, etag: String?) {
        val headers = if (etag.isNullOrBlank()) emptyMap() else mapOf("If-Match" to etag)
        val r = http.request("DELETE", url, headers)
        if (r.status == 412) throw MailException(CHANGED)
        if (r.status !in 200..299 && r.status != 404) throw MailException("Der Server hat das Löschen abgelehnt (Fehler ${r.status}).")
    }

    private companion object {
        const val CHANGED = "Der Eintrag wurde inzwischen an anderer Stelle geändert. Bitte neu laden und noch einmal versuchen."
    }
}
