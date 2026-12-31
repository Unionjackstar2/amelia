package de.tedoki.amelia.ui.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import de.tedoki.amelia.data.DavAccount
import de.tedoki.amelia.mail.net.CertificateInfo
import de.tedoki.amelia.ui.AmeliaViewModel
import de.tedoki.amelia.ui.NextcloudLogin
import de.tedoki.amelia.ui.components.MorphLoader
import de.tedoki.amelia.ui.components.Pill
import kotlinx.coroutines.launch

private fun openBrowser(context: Context, url: String): Boolean = try {
    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    true
} catch (_: Exception) {
    false
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 6.dp))
}

/** Verbindet eine Nextcloud oder einen beliebigen CalDAV-/CardDAV-Server, oder bearbeitet ein solches Konto. */
@Composable
internal fun DavAccountScreen(vm: AmeliaViewModel, id: Long?) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val own by vm.dav.own.collectAsState()
    val status by vm.dav.status.collectAsState()
    val login by vm.nextcloud.collectAsState()
    val existing = own.firstOrNull { it.id == id }
    val initial = remember { existing }

    var nextcloud by rememberSaveable { mutableStateOf(initial?.nextcloud ?: true) }
    var label by rememberSaveable { mutableStateOf(initial?.label.orEmpty()) }
    var url by rememberSaveable { mutableStateOf(initial?.url.orEmpty()) }
    var cardUrl by rememberSaveable { mutableStateOf(initial?.cardUrl.orEmpty()) }
    var split by rememberSaveable { mutableStateOf(!initial?.cardUrl.isNullOrBlank()) }
    var user by rememberSaveable { mutableStateOf(initial?.username.orEmpty()) }
    // Bewusst nicht gespeichert, damit das Passwort nicht im App-Zustand landet
    var password by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var color by rememberSaveable { mutableStateOf(initial?.color ?: accountColors[(own.size + 2) % accountColors.size].toArgb()) }
    var pinned by rememberSaveable { mutableStateOf(initial?.pinned.orEmpty().joinToString("\n")) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var certificate by remember { mutableStateOf<CertificateInfo?>(null) }
    var confirmRemove by remember { mutableStateOf(false) }
    var opened by rememberSaveable { mutableStateOf("") }

    fun pins() = pinned.lines().filter { it.isNotBlank() }.toSet()

    fun leave() {
        vm.resetNextcloud()
        vm.pop()
    }

    fun startLogin() {
        error = null
        vm.startNextcloud(url, pins(), color, existing?.id)
    }

    fun saveManual() {
        if (url.isBlank()) { error = "Bitte die Serveradresse eingeben."; return }
        if (user.isBlank()) { error = "Bitte den Benutzernamen eingeben."; return }
        if (existing == null && password.isEmpty()) { error = "Bitte das Passwort eingeben."; return }
        busy = true
        error = null
        scope.launch {
            val account = (existing ?: DavAccount(0, "", "")).copy(
                label = label.trim().ifBlank { url.substringAfter("://").substringBefore('/') },
                url = url.trim(), cardUrl = if (split) cardUrl.trim() else "", username = user.trim(), pinned = pins(), color = color, nextcloud = false
            )
            val result = vm.dav.test(account, password.takeIf { it.isNotEmpty() })
            when {
                result.certificate != null -> certificate = result.certificate
                result.error != null -> error = result.error
                else -> {
                    val saved = vm.dav.saveOwn(account, password.takeIf { it.isNotEmpty() })
                    vm.refreshDav(saved)
                    vm.toast("Verbunden: ${result.calendars} Kalender, ${result.books} Adressbücher")
                    vm.pop()
                }
            }
            busy = false
        }
    }

    LaunchedEffect(login) {
        when (val l = login) {
            is NextcloudLogin.Waiting -> if (opened != l.loginUrl) {
                opened = l.loginUrl
                if (!openBrowser(context, l.loginUrl)) error = "Kein Browser gefunden."
            }
            is NextcloudLogin.Done -> {
                vm.toast("Nextcloud verbunden")
                leave()
            }
            else -> {}
        }
    }

    // Verlassen bricht eine wartende Anmeldung ab
    BackHandler { leave() }
    Column(Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
        TopBar(if (initial == null) "Server verbinden" else "Kalender & Kontakte") { leave() }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 14.dp).navigationBarsPadding().padding(bottom = 24.dp)) {
            if (initial == null) {
                Row(Modifier.padding(4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill("Nextcloud", nextcloud) { nextcloud = true; error = null }
                    Pill("Anderer Server", !nextcloud) { nextcloud = false; error = null; vm.resetNextcloud() }
                }
            }
            (error ?: (login as? NextcloudLogin.Failed)?.message)?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(10.dp))
            }

            Section(if (nextcloud) "Nextcloud" else "CalDAV und CardDAV") {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    if (nextcloud) {
                        OutlinedTextField(
                            url, { url = it }, label = { Text("Adresse, z. B. cloud.example.de") }, singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth()
                        )
                        if (initial != null) Hint("Angemeldet als $user")
                        Hint("Du meldest dich im Browser auf deiner Nextcloud an und bestätigst den Zugriff. Amelia sieht dein Passwort nicht, sondern bekommt ein eigenes App-Passwort. Du kannst es in der Nextcloud unter Einstellungen → Sicherheit jederzeit widerrufen.")
                        when (login) {
                            NextcloudLogin.Connecting -> MorphLoader(size = 32.dp)
                            is NextcloudLogin.Waiting -> {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    MorphLoader(size = 28.dp)
                                    Text("Warte auf die Freigabe im Browser …", style = MaterialTheme.typography.bodyMedium)
                                }
                                Row {
                                    TextButton(onClick = { openBrowser(context, (login as NextcloudLogin.Waiting).loginUrl) }) { Text("Browser öffnen") }
                                    TextButton(onClick = { vm.resetNextcloud() }) { Text("Abbrechen") }
                                }
                            }
                            else -> Pill(if (initial == null) "Im Browser anmelden" else "Neu anmelden", true) { startLogin() }
                        }
                    } else {
                        OutlinedTextField(
                            url, { url = it }, label = { Text(if (split) "CalDAV-Adresse (Kalender)" else "Serveradresse") }, singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth()
                        )
                        if (split) {
                            OutlinedTextField(
                                cardUrl, { cardUrl = it }, label = { Text("CardDAV-Adresse (Kontakte)") }, singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth()
                            )
                        }
                        TextButton(onClick = { split = !split }) {
                            Text(if (split) "Eine gemeinsame Adresse verwenden" else "Getrennte Adressen für Kalender und Kontakte")
                        }
                        OutlinedTextField(user, { user = it }, label = { Text("Benutzername") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(
                            password, { password = it }, label = { Text(if (initial == null) "Passwort" else "Neues Passwort (leer = unverändert)") }, singleLine = true,
                            visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth()
                        )
                        TextButton(onClick = { showPassword = !showPassword }) { Text(if (showPassword) "Passwort verbergen" else "Passwort anzeigen") }
                        Hint("Oft genügt der Servername, Amelia sucht den Rest. Die Verbindung muss verschlüsselt sein (https).")
                    }
                }
            }

            Section("Anzeige") {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    if (!nextcloud || initial != null) {
                        OutlinedTextField(label, { label = it }, label = { Text("Name (z. B. Privat)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    }
                    Text("Farbe", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 10.dp, bottom = 8.dp))
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        accountColors.forEach { c ->
                            Box(
                                Modifier.size(36.dp).clip(CircleShape).background(c)
                                    .then(if (c.toArgb() == color) Modifier.border(3.dp, MaterialTheme.colorScheme.onSurface, CircleShape) else Modifier)
                                    .clickable { color = c.toArgb() }
                            )
                        }
                    }
                    Hint("Kalender mit eigener Farbe auf dem Server behalten diese.")
                }
            }

            Spacer(Modifier.height(14.dp))
            if (busy) {
                MorphLoader(size = 36.dp)
            } else if (!nextcloud) {
                Pill("Prüfen und speichern", true) { saveManual() }
            } else if (existing != null) {
                Pill("Name und Farbe speichern", true) {
                    scope.launch {
                        vm.dav.saveOwn(existing.copy(label = label.trim().ifBlank { existing.label }, color = color), null)
                        leave()
                    }
                }
            }
            if (existing != null) {
                Hint(davStatusText(status[existing.id], true))
                Row {
                    TextButton(onClick = { vm.refreshDav(existing.id) }) { Text("Jetzt abgleichen") }
                    TextButton(onClick = { confirmRemove = true }) { Text("Konto entfernen", color = MaterialTheme.colorScheme.error) }
                }
            }
        }
    }

    (certificate ?: (login as? NextcloudLogin.Certificate)?.info)?.let { cert ->
        CertificateDialog(
            cert,
            onTrust = {
                pinned = (pins() + cert.fingerprint).joinToString("\n")
                certificate = null
                if (nextcloud) startLogin() else saveManual()
            },
            onDismiss = {
                certificate = null
                vm.resetNextcloud()
                error = "Zertifikat nicht bestätigt, Verbindung nicht möglich."
            }
        )
    }
    if (confirmRemove && existing != null) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("Konto entfernen?") },
            text = {
                Text(
                    "Kalender und Kontakte von „${existing.label}“ verschwinden aus Amelia. Auf dem Server bleibt alles erhalten." +
                        if (existing.nextcloud) " Das App-Passwort wird dort gelöscht." else ""
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmRemove = false
                    vm.removeDavAccount(existing.id)
                    leave()
                }) { Text("Entfernen", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Abbrechen") } }
        )
    }
}
