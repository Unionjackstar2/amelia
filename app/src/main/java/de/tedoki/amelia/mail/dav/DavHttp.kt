package de.tedoki.amelia.mail.dav

import de.tedoki.amelia.mail.mime.MimeUtil
import de.tedoki.amelia.mail.net.MailException
import de.tedoki.amelia.mail.net.MailSocket
import de.tedoki.amelia.mail.net.Security
import java.io.ByteArrayOutputStream
import java.net.URI
import java.util.Base64
import java.util.Locale

data class DavResponse(val status: Int, val headers: Map<String, String>, val body: ByteArray, val url: String) {
    val text: String get() = String(body, Charsets.UTF_8)
}

/**
 * Kleiner HTTP/1.1-Client auf Basis des vorhandenen TLS-Sockets. Nötig, weil
 * HttpURLConnection die WebDAV-Methoden (PROPFIND, REPORT) nicht kennt.
 * Es werden ausschließlich https-Adressen akzeptiert; Anfragen gehen nur an die
 * Domains in [allowedDomains]. Nur bekannte Anbieter ([trustedDomains]) bekommen das Passwort
 * sofort, alle anderen erst, wenn sie ausdrücklich eine Anmeldung verlangen.
 */
class DavHttp(
    private val username: String,
    private val password: String,
    private val allowedDomains: Set<String>,
    private val trustedDomains: Set<String> = emptySet(),
    private val pinned: Set<String> = emptySet(),
    private val timeoutMs: Int = 30_000
) {
    private val auth = "Basic " + Base64.getEncoder().encodeToString("$username:$password".toByteArray(Charsets.UTF_8))
    private val hasLogin = username.isNotEmpty()
    private val challenged = HashSet<String>()

    fun isTrusted(host: String?): Boolean = host != null && MimeUtil.orgDomain(host) in trustedDomains

    fun request(
        method: String,
        url: String,
        headers: Map<String, String> = emptyMap(),
        body: ByteArray? = null,
        maxRedirects: Int = 6
    ): DavResponse {
        var current = url
        var m = method
        repeat(maxRedirects + 1) {
            val uri = URI(current)
            if (!uri.scheme.equals("https", true)) {
                throw MailException("Kalender und Kontakte werden nur über eine verschlüsselte Verbindung (https) abgerufen.", kind = MailException.Kind.TLS)
            }
            val host = uri.host ?: throw MailException("Ungültige Serveradresse.")
            val org = MimeUtil.orgDomain(host)
            if (org !in allowedDomains) {
                throw MailException("Der Server verweist auf einen fremden Anbieter ($host). Aus Sicherheitsgründen abgebrochen.", kind = MailException.Kind.TLS)
            }
            val port = if (uri.port > 0) uri.port else 443
            var withAuth = hasLogin && (org in trustedDomains || host in challenged)
            var response = single(m, uri, host, port, headers, body, withAuth)
            if (response.status == 401 && !withAuth && hasLogin) {
                challenged += host
                withAuth = true
                response = single(m, uri, host, port, headers, body, true)
            }
            if (response.status == 401) {
                throw MailException("Anmeldung am Kalender-/Kontaktserver fehlgeschlagen. Zugangsdaten prüfen.", kind = MailException.Kind.AUTH)
            }
            if (response.status in setOf(301, 302, 303, 307, 308)) {
                val location = response.headers["location"] ?: return response
                current = uri.resolve(location).toString()
                if (response.status == 303) m = "GET"
                return@repeat
            }
            return response.copy(url = current)
        }
        throw MailException("Zu viele Weiterleitungen beim Server.")
    }

    private fun single(
        method: String, uri: URI, host: String, port: Int,
        headers: Map<String, String>, body: ByteArray?, withAuth: Boolean
    ): DavResponse {
        val socket = MailSocket(host, port, Security.SSL_TLS, pinned, connectTimeoutMs = timeoutMs, readTimeoutMs = timeoutMs)
        try {
            socket.connect()
            var path = uri.rawPath.orEmpty().ifEmpty { "/" }
            if (uri.rawQuery != null) path += "?" + uri.rawQuery
            val hostHeader = if (uri.port > 0 && uri.port != 443) "$host:${uri.port}" else host
            val head = StringBuilder()
            head.append("$method $path HTTP/1.1\r\n")
            head.append("Host: $hostHeader\r\n")
            if (withAuth) head.append("Authorization: $auth\r\n")
            head.append("User-Agent: Amelia\r\n")
            head.append("Accept: */*\r\n")
            head.append("Connection: close\r\n")
            for ((k, v) in headers) head.append("$k: $v\r\n")
            head.append("Content-Length: ${body?.size ?: 0}\r\n")
            head.append("\r\n")
            socket.write(head.toString().toByteArray(Charsets.UTF_8) + (body ?: ByteArray(0)))

            val statusLine = socket.readLine()
            val status = Regex("^HTTP/\\d\\.\\d\\s+(\\d{3})").find(statusLine)?.groupValues?.get(1)?.toInt()
                ?: throw MailException("Unerwartete Antwort des Servers.")
            val responseHeaders = LinkedHashMap<String, String>()
            while (true) {
                val line = socket.readLine()
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) responseHeaders[line.substring(0, colon).trim().lowercase(Locale.US)] = line.substring(colon + 1).trim()
            }
            val payload: ByteArray = when {
                method == "HEAD" || status == 204 || status == 304 || status in 100..199 -> ByteArray(0)
                responseHeaders["transfer-encoding"]?.contains("chunked", true) == true -> readChunked(socket)
                responseHeaders["content-length"]?.toIntOrNull() != null -> {
                    val n = responseHeaders["content-length"]!!.toInt()
                    if (n > 64 * 1024 * 1024) throw MailException("Antwort des Servers ist zu groß.")
                    socket.readExact(n)
                }
                else -> socket.readToEnd()
            }
            return DavResponse(status, responseHeaders, payload, uri.toString())
        } finally {
            socket.close()
        }
    }

    private fun readChunked(socket: MailSocket): ByteArray {
        val out = ByteArrayOutputStream()
        while (true) {
            val sizeLine = socket.readLine().substringBefore(';').trim()
            val size = sizeLine.toIntOrNull(16) ?: throw MailException("Fehlerhafte Antwort des Servers.")
            if (size == 0) {
                // Trailer bis zur Leerzeile überlesen
                while (socket.readLine().isNotEmpty()) { /* weiter */ }
                break
            }
            out.write(socket.readExact(size))
            socket.readLine() // CRLF nach dem Block
            if (out.size() > 64 * 1024 * 1024) throw MailException("Antwort des Servers ist zu groß.")
        }
        return out.toByteArray()
    }
}
