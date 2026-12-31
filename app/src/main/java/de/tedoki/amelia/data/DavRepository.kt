package de.tedoki.amelia.data

import android.content.Context
import de.tedoki.amelia.data.db.Account
import de.tedoki.amelia.data.db.Contact
import de.tedoki.amelia.data.db.pinnedSet
import de.tedoki.amelia.mail.Providers
import de.tedoki.amelia.mail.dav.CalEvent
import de.tedoki.amelia.mail.dav.CollectionKind
import de.tedoki.amelia.mail.dav.ContactInput
import de.tedoki.amelia.mail.dav.DavClient
import de.tedoki.amelia.mail.dav.DavCollection
import de.tedoki.amelia.mail.dav.DavContact
import de.tedoki.amelia.mail.dav.DavHttp
import de.tedoki.amelia.mail.dav.DavResource
import de.tedoki.amelia.mail.dav.EventInput
import de.tedoki.amelia.mail.dav.ICal
import de.tedoki.amelia.mail.dav.VCard
import de.tedoki.amelia.mail.dav.Nextcloud
import de.tedoki.amelia.mail.dav.NextcloudCredentials
import de.tedoki.amelia.mail.mime.MimeUtil
import de.tedoki.amelia.mail.net.CertificateInfo
import de.tedoki.amelia.mail.net.CertificateUntrustedException
import de.tedoki.amelia.mail.net.MailException
import de.tedoki.amelia.mail.net.friendlyMessage
import de.tedoki.amelia.notify.EventReminders
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.UUID

enum class DavState { OFF, IDLE, LOADING, OK, NONE, ERROR }

data class DavStatus(
    val state: DavState = DavState.IDLE,
    val message: String = "",
    val calendars: Int = 0,
    val books: Int = 0,
    val lastSync: Long = 0
)

/** Eigenes Kalender- und Kontaktkonto ohne Mailkonto. Die Kennungen sind negativ und kollidieren so nie mit Mailkonten. */
data class DavAccount(
    val id: Long,
    val label: String,
    /** Nextcloud: Grundadresse des Servers, sonst die CalDAV-Adresse. */
    val url: String,
    /** Abweichende CardDAV-Adresse, leer = wie [url]. */
    val cardUrl: String = "",
    val username: String = "",
    val passwordEnc: String = "",
    val pinned: Set<String> = emptySet(),
    val color: Int = 0,
    val nextcloud: Boolean = false
)

/** Name und Farbe einer Quelle, egal ob Mailkonto oder eigenes Konto. */
data class DavSource(val id: Long, val label: String, val color: Int)

data class DavTestResult(
    val error: String? = null, val certificate: CertificateInfo? = null, val calendars: Int = 0, val books: Int = 0
)

private data class AccountDav(
    val calendars: List<DavCollection> = emptyList(),
    val books: List<DavCollection> = emptyList(),
    val eventFiles: List<DavResource> = emptyList(),
    val contactFiles: List<DavResource> = emptyList(),
    val lastSync: Long = 0
)

/**
 * Kalender (CalDAV) und Kontakte (CardDAV) der Mail-Anbieter. Die Daten werden beim Öffnen
 * und im Hintergrund abgeglichen und lokal zwischengespeichert, damit sie auch offline da sind.
 */
class DavRepository private constructor(private val context: Context) {

    private val mail = MailRepository.get(context)
    private val prefs = context.getSharedPreferences("amelia_dav", Context.MODE_PRIVATE)
    private val dir = File(context.filesDir, "dav").apply { mkdirs() }
    private val locks = HashMap<Long, Mutex>()
    private val cache = java.util.concurrent.ConcurrentHashMap<Long, AccountDav>()
    private var loaded = false
    /** Wann zuletzt nach Kalendern und Adressbüchern gesucht wurde. */
    private val discovered = java.util.concurrent.ConcurrentHashMap<Long, Long>()

    private val _status = MutableStateFlow<Map<Long, DavStatus>>(emptyMap())
    val status: StateFlow<Map<Long, DavStatus>> = _status.asStateFlow()
    private val _events = MutableStateFlow<List<CalEvent>>(emptyList())
    val events: StateFlow<List<CalEvent>> = _events.asStateFlow()
    private val _contacts = MutableStateFlow<List<DavContact>>(emptyList())
    val contacts: StateFlow<List<DavContact>> = _contacts.asStateFlow()
    private val _calendars = MutableStateFlow<List<Pair<Long, DavCollection>>>(emptyList())
    val calendars: StateFlow<List<Pair<Long, DavCollection>>> = _calendars.asStateFlow()
    private val _books = MutableStateFlow<List<Pair<Long, DavCollection>>>(emptyList())
    val books: StateFlow<List<Pair<Long, DavCollection>>> = _books.asStateFlow()

    // ---------------------------------------------------------------- Eigene Konten (Nextcloud, CalDAV, CardDAV)

    private val _own = MutableStateFlow(readOwn())
    val own: StateFlow<List<DavAccount>> = _own.asStateFlow()

    private fun readOwn(): List<DavAccount> = try {
        val arr = JSONArray(prefs.getString("own_accounts", "[]"))
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            DavAccount(
                o.getLong("id"), o.getString("label"), o.getString("url"), o.optString("cardUrl"), o.optString("user"), o.optString("password"),
                o.optString("pinned").lines().filter { it.isNotBlank() }.toSet(), o.optInt("color"), o.optBoolean("nextcloud")
            )
        }
    } catch (_: Exception) {
        emptyList()
    }

    @Synchronized
    private fun writeOwn(change: (List<DavAccount>) -> List<DavAccount>) {
        val list = change(_own.value)
        val arr = JSONArray(
            list.map {
                JSONObject().put("id", it.id).put("label", it.label).put("url", it.url).put("cardUrl", it.cardUrl).put("user", it.username)
                    .put("password", it.passwordEnc).put("pinned", it.pinned.joinToString("\n")).put("color", it.color).put("nextcloud", it.nextcloud)
            }
        )
        prefs.edit().putString("own_accounts", arr.toString()).apply()
        _own.value = list
    }

    /** Prüft Adresse und Zugangsdaten, ohne etwas zu speichern. [password] null = gespeichertes nehmen. */
    suspend fun test(a: DavAccount, password: String?): DavTestResult = withContext(Dispatchers.IO) {
        try {
            val starts = startUrls(a)
            val found = client(a.username, if (password == null) a.passwordEnc else null, password, starts, a.pinned)
                .discover(starts.calendars, starts.books)
            if (found.calendars.isEmpty() && found.books.isEmpty()) {
                DavTestResult("Unter dieser Adresse wurde kein Kalender und kein Adressbuch gefunden.")
            } else {
                DavTestResult(calendars = found.calendars.size, books = found.books.size)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: CertificateUntrustedException) {
            DavTestResult(e.message, e.info)
        } catch (e: Throwable) {
            DavTestResult(e.friendlyMessage())
        }
    }

    /** Legt ein Konto an ([DavAccount.id] = 0) oder ändert es. Liefert die Kennung. */
    suspend fun saveOwn(a: DavAccount, password: String?): Long = withContext(Dispatchers.IO) {
        val id = if (a.id != 0L) a.id else synchronized(this@DavRepository) {
            val next = prefs.getLong("own_next", -1L)
            prefs.edit().putLong("own_next", next - 1).apply()
            next
        }
        val saved = a.copy(id = id, passwordEnc = if (password == null) a.passwordEnc else CredentialVault.encrypt(password))
        val before = _own.value.firstOrNull { it.id == id }
        writeOwn { list -> if (before == null) list + saved else list.map { if (it.id == id) saved else it } }
        if (before != null && (before.url != saved.url || before.cardUrl != saved.cardUrl || before.username != saved.username)) forget(id)
        id
    }

    suspend fun removeOwn(id: Long) = withContext(Dispatchers.IO + NonCancellable) {
        val a = _own.value.firstOrNull { it.id == id } ?: return@withContext
        writeOwn { list -> list.filter { it.id != id } }
        lock(id).withLock { forget(id) }
        prefs.edit().remove("enabled_$id").apply()
        if (a.nextcloud) revoke(a)
    }

    /** App-Passwort auf der Nextcloud löschen; ohne Netz bleibt es dort stehen und lässt sich von Hand widerrufen. */
    private fun revoke(a: DavAccount) {
        try {
            CredentialVault.decrypt(a.passwordEnc)?.let { Nextcloud.revoke(a.url, a.username, it, a.pinned) }
        } catch (_: Exception) {
        }
    }

    private fun forget(id: Long) {
        cache.remove(id)
        file(id).delete()
        discovered.remove(id)
        _status.value = _status.value - id
        publish()
    }

    /** Speichert den Zugang aus der Browser-Anmeldung. [replace] = bestehendes Konto neu anmelden. */
    suspend fun addNextcloud(c: NextcloudCredentials, pinned: Set<String>, color: Int, replace: Long?): Long {
        val old = _own.value.firstOrNull { it.id == replace }
        val base = old ?: DavAccount(0, java.net.URI(c.server).host ?: "Nextcloud", c.server, color = color, nextcloud = true)
        val id = saveOwn(base.copy(url = c.server, username = c.loginName, pinned = pinned), c.appPassword)
        if (old != null) withContext(Dispatchers.IO) { revoke(old) }
        return id
    }

    // ---------------------------------------------------------------- Einstellungen pro Konto

    fun enabled(accountId: Long) = prefs.getBoolean("enabled_$accountId", true)
    fun setEnabled(accountId: Long, value: Boolean) {
        prefs.edit().putBoolean("enabled_$accountId", value).apply()
        if (!value) {
            cache.remove(accountId)
            File(dir, "$accountId.json").delete()
            publish()
            setStatus(accountId, DavStatus(DavState.OFF))
        }
    }
    fun customUrl(accountId: Long): String = prefs.getString("url_$accountId", "").orEmpty()
    fun setCustomUrl(accountId: Long, value: String) {
        prefs.edit().putString("url_$accountId", value.trim()).apply()
        cache[accountId]?.let { cache[accountId] = it.copy(calendars = emptyList(), books = emptyList()) }
    }

    private fun lock(id: Long) = synchronized(locks) { locks.getOrPut(id) { Mutex() } }

    private fun setStatus(id: Long, s: DavStatus) { _status.value = _status.value + (id to s) }

    // ---------------------------------------------------------------- Zwischenspeicher

    private fun file(id: Long) = File(dir, "$id.json")

    private fun colToJson(c: DavCollection) = JSONObject().put("url", c.url).put("name", c.name).put("kind", c.kind.name).put("color", c.color ?: JSONObject.NULL).put("writable", c.writable)
    private fun colFromJson(o: JSONObject) = DavCollection(o.getString("url"), o.getString("name"), CollectionKind.valueOf(o.getString("kind")), if (o.isNull("color")) null else o.getInt("color"), o.optBoolean("writable", true))
    private fun resToJson(r: DavResource) = JSONObject().put("href", r.href).put("etag", r.etag).put("col", r.collection).put("raw", r.raw)
    private fun resFromJson(o: JSONObject) = DavResource(o.getString("href"), o.optString("etag"), o.getString("col"), o.getString("raw"))

    private fun save(id: Long, d: AccountDav) {
        try {
            val o = JSONObject()
            o.put("version", CACHE_VERSION)
            o.put("lastSync", d.lastSync)
            o.put("calendars", JSONArray(d.calendars.map { colToJson(it) }))
            o.put("books", JSONArray(d.books.map { colToJson(it) }))
            o.put("events", JSONArray(d.eventFiles.map { resToJson(it) }))
            o.put("contacts", JSONArray(d.contactFiles.map { resToJson(it) }))
            val tmp = File(dir, "$id.json.tmp")
            tmp.writeText(o.toString())
            tmp.renameTo(file(id))
        } catch (_: Exception) {
        }
    }

    private fun loadAll() {
        if (loaded) return
        loaded = true
        for (f in dir.listFiles().orEmpty()) {
            val id = f.name.removeSuffix(".json").toLongOrNull() ?: continue
            try {
                val o = JSONObject(f.readText())
                if (o.optInt("version") != CACHE_VERSION) { f.delete(); continue }
                fun <T> list(key: String, make: (JSONObject) -> T): List<T> {
                    val arr = o.optJSONArray(key) ?: return emptyList()
                    return (0 until arr.length()).map { make(arr.getJSONObject(it)) }
                }
                cache[id] = AccountDav(
                    list("calendars") { colFromJson(it) }, list("books") { colFromJson(it) },
                    list("events") { resFromJson(it) }, list("contacts") { resFromJson(it) }, o.optLong("lastSync")
                )
                setStatus(
                    id,
                    DavStatus(DavState.OK, "", cache[id]!!.calendars.size, cache[id]!!.books.size, cache[id]!!.lastSync)
                )
            } catch (_: Exception) {
                f.delete()
            }
        }
        publish()
    }

    /** Wandelt die zwischengespeicherten Dateien in Termine/Kontakte um. */
    private fun publish() {
        val now = System.currentTimeMillis()
        val from = now - PAST_MS
        val to = now + FUTURE_MS
        val events = ArrayList<CalEvent>()
        val contacts = ArrayList<DavContact>()
        val cals = ArrayList<Pair<Long, DavCollection>>()
        val books = ArrayList<Pair<Long, DavCollection>>()
        for ((id, d) in cache) {
            for (r in d.eventFiles) {
                try {
                    events += ICal.parse(r.raw, r.href, r.etag, r.collection, from, to).map { it.copy(accountId = id) }
                } catch (_: Exception) {
                }
            }
            for (r in d.contactFiles) {
                try {
                    VCard.parse(r.raw, r.href, r.etag, r.collection)?.let { contacts += it.copy(accountId = id) }
                } catch (_: Exception) {
                }
            }
            d.calendars.forEach { cals += id to it }
            d.books.forEach { books += id to it }
        }
        _events.value = events.sortedBy { it.start }
        _contacts.value = contacts.sortedBy { it.name.lowercase(Locale.getDefault()) }
        _calendars.value = cals
        _books.value = books
        EventReminders.schedule(context, _events.value)
    }

    fun rescheduleReminders() = EventReminders.schedule(context, _events.value)

    suspend fun ensureLoaded() = withContext(Dispatchers.IO) {
        synchronized(this@DavRepository) { loadAll() }
    }

    // ---------------------------------------------------------------- Abgleich

    private class Starts(val calendars: List<String>, val books: List<String>, val trusted: Set<String>) {
        val domains: Set<String>
            get() = (calendars + books).mapNotNull { hostDomain(it) }.toSet()
    }

    private fun startUrls(a: Account): Starts {
        val cal = LinkedHashSet<String>()
        val card = LinkedHashSet<String>()
        val custom = customUrl(a.id).trim()
        if (custom.isNotEmpty()) {
            val url = if (custom.contains("://")) custom else "https://$custom"
            cal += url
            card += url
        }
        Providers.forEmail(a.email)?.let { p ->
            p.davUrl?.let { cal += it }
            (p.cardDavUrl ?: p.davUrl)?.let { card += it }
        }
        // Eigene Eingabe und bekannte Anbieter gelten als vertrauenswürdig, ebenso der Mailserver selbst
        val trusted = (cal + card).mapNotNull { hostDomain(it) }.toMutableSet()
        val domains = LinkedHashSet<String>()
        if (a.inHost.isNotBlank()) {
            domains += MimeUtil.orgDomain(a.inHost)
            trusted += MimeUtil.orgDomain(a.inHost)
        }
        a.email.substringAfter('@', "").takeIf { it.isNotBlank() }?.let { domains += it.lowercase(Locale.US) }
        for (d in domains) {
            cal += "https://$d/.well-known/caldav"
            card += "https://$d/.well-known/carddav"
        }
        return Starts(cal.toList(), card.toList(), trusted)
    }

    private fun startUrls(a: DavAccount): Starts {
        fun options(input: String, service: String): List<String> {
            if (a.nextcloud) return listOf(Nextcloud.davUrl(input))
            if (input.trim().startsWith("http://", true)) throw MailException("Unverschlüsselte Adressen (http) sind nicht erlaubt. Bitte https verwenden.", kind = MailException.Kind.TLS)
            val url = if (input.contains("://")) input.trim() else "https://" + input.trim()
            val host = try { java.net.URI(url).rawAuthority } catch (_: Exception) { null }
                ?: throw MailException("Diese Adresse ist ungültig. Beispiel: https://dav.example.de/")
            // Bei selbst betriebenen Nextclouds fehlt die Weiterleitung unter .well-known manchmal
            return listOf(url, "https://$host/.well-known/$service", Nextcloud.davUrl(url)).distinct()
        }
        val cal = options(a.url, "caldav")
        val card = options(a.cardUrl.ifBlank { a.url }, "carddav")
        return Starts(cal, card, (cal + card).mapNotNull { hostDomain(it) }.toSet())
    }

    private fun client(user: String, encrypted: String?, plain: String?, starts: Starts, pinned: Set<String>): DavClient {
        val pw = plain ?: CredentialVault.decrypt(encrypted.orEmpty())
            ?: throw MailException("Das gespeicherte Passwort ist nicht mehr lesbar. Bitte im Konto neu eingeben.", kind = MailException.Kind.AUTH)
        return DavClient(DavHttp(user, pw, starts.domains, starts.trusted, pinned))
    }

    /** Alles, was für den Zugriff auf eine Quelle nötig ist. */
    private class Access(val starts: Starts, val client: DavClient)

    /** Mailkonto (positive Kennung) oder eigenes Konto (negativ). */
    private suspend fun access(id: Long): Access {
        if (id < 0) {
            val a = _own.value.firstOrNull { it.id == id } ?: throw MailException("Konto nicht gefunden.")
            val starts = startUrls(a)
            return Access(starts, client(a.username, a.passwordEnc, null, starts, a.pinned))
        }
        val a = mail.account(id) ?: throw MailException("Konto nicht gefunden.")
        val starts = startUrls(a)
        return Access(starts, client(a.inUser.ifBlank { a.email }, a.passwordEnc, null, starts, a.pinnedSet))
    }

    /**
     * Gleicht ein Konto ab. Fehler werden als Status gemeldet, nicht geworfen.
     * [rediscover] sucht auch nach neu angelegten Kalendern und Adressbüchern (sonst einmal täglich).
     */
    suspend fun refresh(accountId: Long, rediscover: Boolean = false) = withContext(Dispatchers.IO + NonCancellable) {
        ensureLoaded()
        val a = if (accountId > 0) mail.account(accountId) ?: return@withContext else null
        if (a == null && _own.value.none { it.id == accountId }) return@withContext
        if (!enabled(accountId)) { setStatus(accountId, DavStatus(DavState.OFF)); return@withContext }
        lock(accountId).withLock {
            val before = _status.value[accountId]
            setStatus(accountId, (before ?: DavStatus()).copy(state = DavState.LOADING, message = ""))
            try {
                val provider = a?.let { Providers.forEmail(it.email) }
                if (provider?.noDav == true && customUrl(accountId).isBlank()) {
                    setStatus(
                        accountId,
                        DavStatus(DavState.NONE, "${provider.name} gibt Kalender und Kontakte nicht mit Passwort-Anmeldung frei.")
                    )
                    return@withLock
                }
                val access = access(accountId)
                val client = access.client
                val old = cache[accountId]
                var calendars = old?.calendars.orEmpty()
                var books = old?.books.orEmpty()
                val searchedAt = discovered[accountId] ?: 0L
                if (rediscover || System.currentTimeMillis() - searchedAt > 24 * 3_600_000L || (calendars.isEmpty() && books.isEmpty())) {
                    val found = client.discover(access.starts.calendars, access.starts.books)
                    discovered[accountId] = System.currentTimeMillis()
                    calendars = found.calendars.ifEmpty { calendars }
                    books = found.books.ifEmpty { books }
                }
                if (calendars.isEmpty() && books.isEmpty()) {
                    setStatus(
                        accountId,
                        DavStatus(DavState.NONE, "Kein Kalender oder Adressbuch gefunden. Ist der Dienst beim Anbieter aktiv? Einen anderen Server kannst du in den Einstellungen verbinden.")
                    )
                    return@withLock
                }
                val now = System.currentTimeMillis()
                val from = now - PAST_MS
                val to = now + FUTURE_MS
                val eventFiles = calendars.flatMap { client.listEvents(it, from, to) }
                val contactFiles = books.flatMap { client.listContacts(it) }
                val data = AccountDav(calendars, books, eventFiles, contactFiles, now)
                if (accountId < 0 && _own.value.none { it.id == accountId }) return@withLock // inzwischen entfernt
                cache[accountId] = data
                save(accountId, data)
                publish()
                setStatus(accountId, DavStatus(DavState.OK, "", calendars.size, books.size, now))
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                // Gespeicherte Adressen könnten veraltet sein: beim nächsten Mal neu suchen
                val old = cache[accountId]
                if (old != null && e is MailException && e.kind == MailException.Kind.PROTOCOL) cache[accountId] = old.copy(calendars = emptyList(), books = emptyList())
                setStatus(accountId, (_status.value[accountId] ?: DavStatus()).copy(state = DavState.ERROR, message = e.friendlyMessage()))
            }
        }
    }

    suspend fun refreshAll(maxAgeMs: Long = 0) {
        ensureLoaded()
        val ids = mail.allAccounts().map { it.id } + _own.value.map { it.id }
        // Zwischenspeicher gelöschter Konten entfernen
        for (id in cache.keys.toList()) if (id !in ids) { cache.remove(id); file(id).delete() }
        _status.value = _status.value.filterKeys { it in ids }
        publish()
        for (id in ids) {
            val st = _status.value[id]
            if (maxAgeMs > 0 && st != null && st.state == DavState.OK && System.currentTimeMillis() - st.lastSync < maxAgeMs) continue
            if (maxAgeMs > 0 && st != null && st.state == DavState.NONE) continue
            refresh(id, rediscover = maxAgeMs <= 0)
        }
    }

    // ---------------------------------------------------------------- Termine ändern

    private fun fileUrl(collectionUrl: String, name: String) = collectionUrl.trimEnd('/') + "/" + name

    private fun rawOf(event: CalEvent): String =
        cache[event.accountId]?.eventFiles?.firstOrNull { it.href == event.href }?.raw
            ?: throw MailException("Der Termin ist nicht mehr vorhanden. Bitte neu laden.")

    /** [wholeSeries] ist nur bei Serien von Bedeutung. Ein anderer Kalender verschiebt den Termin dorthin. */
    suspend fun saveEvent(
        accountId: Long, calendar: DavCollection, existing: CalEvent?, input: EventInput, wholeSeries: Boolean = true
    ) = withContext(Dispatchers.IO + NonCancellable) {
        if (existing == null) {
            val uid = UUID.randomUUID().toString()
            access(accountId).client.put(fileUrl(calendar.url, "$uid.ics"), ICS, ICal.build(uid, input), null, true)
        } else {
            val body = ICal.update(rawOf(existing), existing, input, wholeSeries)
            if (existing.accountId == accountId && existing.calendarUrl == calendar.url) {
                access(accountId).client.put(existing.href, ICS, body, existing.etag, false)
            } else {
                // Erst im neuen Kalender anlegen, dann im alten löschen: so geht nichts verloren
                val source = access(existing.accountId).client
                access(accountId).client.put(fileUrl(calendar.url, "${UUID.randomUUID()}.ics"), ICS, body, null, true)
                source.delete(existing.href, existing.etag)
                if (existing.accountId != accountId) refresh(existing.accountId)
            }
        }
        refresh(accountId)
    }

    suspend fun deleteEvent(event: CalEvent, wholeSeries: Boolean = true) = withContext(Dispatchers.IO + NonCancellable) {
        if (event.recurring && !wholeSeries) {
            access(event.accountId).client.put(event.href, ICS, ICal.removeOccurrence(rawOf(event), event), event.etag, false)
        } else {
            access(event.accountId).client.delete(event.href, event.etag)
        }
        refresh(event.accountId)
    }

    // ---------------------------------------------------------------- Kontakte ändern

    suspend fun saveContact(accountId: Long, book: DavCollection, existing: DavContact?, input: ContactInput) = withContext(Dispatchers.IO) {
        val client = access(accountId).client
        if (existing == null) {
            val uid = VCard.newUid()
            client.put(fileUrl(book.url, "$uid.vcf"), "text/vcard; charset=utf-8", VCard.build(uid, input), null, true)
        } else {
            client.put(existing.href, "text/vcard; charset=utf-8", VCard.update(existing.raw, input), existing.etag, false)
        }
        refresh(accountId)
    }

    suspend fun deleteContact(contact: DavContact) = withContext(Dispatchers.IO) {
        access(contact.accountId).client.delete(contact.href, contact.etag)
        refresh(contact.accountId)
    }

    // ---------------------------------------------------------------- Adressvorschläge

    suspend fun search(q: String): List<Contact> = withContext(Dispatchers.Default) {
        val query = q.trim().lowercase(Locale.getDefault())
        if (query.length < 2) return@withContext emptyList()
        _contacts.value.asSequence()
            .flatMap { c -> c.emails.asSequence().map { e -> c to e } }
            .filter { (c, e) -> c.name.lowercase(Locale.getDefault()).contains(query) || e.lowercase(Locale.getDefault()).contains(query) }
            .map { (c, e) -> Contact(c.name, e, 0) }
            .take(8)
            .toList()
    }

    companion object {
        /** Geladener Zeitraum: ein Jahr zurück, zwei Jahre voraus. */
        private const val PAST_MS = 366L * 86_400_000
        private const val FUTURE_MS = 732L * 86_400_000
        private const val CACHE_VERSION = 2
        private const val ICS = "text/calendar; charset=utf-8"

        private fun hostDomain(url: String): String? =
            try { java.net.URI(url).host?.let { MimeUtil.orgDomain(it) } } catch (_: Exception) { null }

        @Volatile private var instance: DavRepository? = null
        fun get(context: Context): DavRepository = instance ?: synchronized(this) {
            instance ?: DavRepository(context.applicationContext).also { instance = it }
        }
    }
}
