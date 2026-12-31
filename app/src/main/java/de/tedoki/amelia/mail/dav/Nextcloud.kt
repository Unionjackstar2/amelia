package de.tedoki.amelia.mail.dav

import de.tedoki.amelia.mail.mime.MimeUtil
import de.tedoki.amelia.mail.net.MailException
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder

/** Zugang, den Nextcloud nach der Freigabe im Browser ausstellt. */
data class NextcloudCredentials(val server: String, val loginName: String, val appPassword: String)

/** Laufende Anmeldung: [loginUrl] öffnet der Browser, bei [endpoint] wird auf die Freigabe gewartet. */
data class NextcloudFlow(val base: String, val loginUrl: String, val endpoint: String, val token: String)

/**
 * Anmeldung per „Login Flow v2“: Das Nextcloud-Passwort gibt der Nutzer nur im Browser ein,
 * Amelia erhält ein eigenes, jederzeit widerrufbares App-Passwort.
 */
object Nextcloud {

    /** Der Server hält die Anmeldung 20 Minuten offen. */
    const val LIFETIME_MS = 20 * 60_000L

    fun davUrl(server: String) = server.trimEnd('/') + "/remote.php/dav/"

    /** Macht aus einer eingetippten oder aus dem Browser kopierten Adresse die Grundadresse. */
    fun baseUrl(input: String): String {
        val text = input.trim()
        if (text.isEmpty()) throw MailException("Bitte die Adresse deiner Nextcloud eingeben.")
        val url = "https://" + text.substringAfter("://")
        val uri = try { URI(url) } catch (_: Exception) { null }
        if (uri?.host.isNullOrBlank()) throw MailException("Diese Adresse ist ungültig. Beispiel: cloud.example.de")
        var path = uri!!.rawPath.orEmpty()
        for (marker in listOf("/index.php", "/remote.php", "/apps/", "/login", "/settings/", "/status.php")) {
            val at = path.indexOf(marker)
            if (at >= 0) path = path.substring(0, at)
        }
        return "https://" + uri.rawAuthority + path.trimEnd('/')
    }

    private fun http(url: String, pinned: Set<String>) = DavHttp("", "", setOf(MimeUtil.orgDomain(URI(url).host)), pinned = pinned)

    /**
     * Adressen vom Server müssen auf denselben Rechner zeigen. Hinter einem Reverse Proxy melden
     * manche Nextclouds fälschlich http; verbunden wird trotzdem nur verschlüsselt.
     */
    private fun sameServer(base: String, value: String): String {
        val url = if (value.startsWith("http://", true)) "https://" + value.substring(7) else value
        val uri = try { URI(url) } catch (_: Exception) { null }
        if (uri?.scheme.equals("https", true) && uri?.host.equals(URI(base).host, true)) return url
        throw MailException(
            "Die Nextcloud meldet sich unter einer anderen Adresse (${uri?.host ?: "unbekannt"}). Bitte genau diese Adresse eingeben.",
            kind = MailException.Kind.TLS
        )
    }

    fun start(input: String, pinned: Set<String> = emptySet()): NextcloudFlow {
        val base = baseUrl(input)
        val r = http(base, pinned).request("POST", "$base/index.php/login/v2")
        if (r.status == 429) throw MailException("Die Nextcloud bremst gerade zu viele Anmeldeversuche. Bitte in ein paar Minuten noch einmal versuchen.")
        val json = if (r.status == 200) try { JSONObject(r.text) } catch (_: Exception) { null } else null
        val poll = json?.optJSONObject("poll")
            ?: throw MailException("Unter dieser Adresse antwortet keine Nextcloud (Code ${r.status}). Liegt sie in einem Unterordner, bitte mit angeben.")
        return NextcloudFlow(
            base, sameServer(base, json.getString("login")), sameServer(base, poll.getString("endpoint")), poll.getString("token")
        )
    }

    /** null, solange die Freigabe im Browser noch aussteht. Der Server gibt die Daten nur einmal heraus. */
    fun poll(flow: NextcloudFlow, pinned: Set<String> = emptySet()): NextcloudCredentials? {
        val r = http(flow.base, pinned).request(
            "POST", flow.endpoint, mapOf("Content-Type" to "application/x-www-form-urlencoded"),
            ("token=" + URLEncoder.encode(flow.token, "UTF-8")).toByteArray()
        )
        if (r.status != 200) return null
        val json = JSONObject(r.text)
        // Die eingegebene Adresse hat funktioniert; die gemeldete nur nehmen, wenn sie zum selben Server führt
        val server = try { sameServer(flow.base, json.getString("server")) } catch (_: MailException) { flow.base }
        return NextcloudCredentials(server.trimEnd('/'), json.getString("loginName"), json.getString("appPassword"))
    }

    /** Macht das App-Passwort auf dem Server ungültig. */
    fun revoke(server: String, user: String, password: String, pinned: Set<String> = emptySet()): Boolean {
        val org = setOf(MimeUtil.orgDomain(URI(server).host))
        val r = DavHttp(user, password, org, org, pinned).request(
            "DELETE", server.trimEnd('/') + "/ocs/v2.php/core/apppassword", mapOf("OCS-APIRequest" to "true")
        )
        return r.status == 200
    }
}
