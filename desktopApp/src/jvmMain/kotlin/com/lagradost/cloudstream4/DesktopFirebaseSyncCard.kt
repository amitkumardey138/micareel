package com.lagradost.cloudstream4

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream4.viewmodels.ExtensionsAction
import com.lagradost.cloudstream4.viewmodels.ExtensionsViewModel2
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

@Composable
fun DesktopFirebaseSyncCard(
    libraryStore: DesktopLibraryStore,
    repositoryManager: DesktopRepositoryManager,
    extensionsViewModel: ExtensionsViewModel2,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    var session by remember { mutableStateOf(DesktopFirebaseSync.loadSession()) }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "Cloud Sync & Account",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )

            if (!DesktopFirebaseSync.isConfigured) {
                Text(
                    text = "Cloud Sync is not configured in this build.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else if (session != null) {
                Text(
                    text = "Signed in as ${session?.email}",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Button(
                        enabled = !busy,
                        onClick = {
                            busy = true
                            status = "Uploading library & repos..."
                            scope.launch {
                                val repoCount = repositoryManager.getRepositories().size
                                val libState = libraryStore.state.value
                                val bundle = buildJsonObject {
                                    put("library", JsonPrimitive(libraryStore.exportJson()))
                                    put("repositories", JsonPrimitive(repositoryManager.exportRepositoriesJson()))
                                }.toString()
                                DesktopFirebaseSync.pushLibrary(bundle)
                                    .onSuccess {
                                        status = "Uploaded ✓ (${libState.history.size} history, ${libState.bookmarks.size} saved, $repoCount repos)"
                                    }
                                    .onFailure { status = it.message ?: "Upload failed" }
                                busy = false
                            }
                        },
                    ) { Text("↑ Upload All") }
                    OutlinedButton(
                        enabled = !busy,
                        onClick = {
                            busy = true
                            status = "Downloading library & repos..."
                            scope.launch {
                                DesktopFirebaseSync.pullLibrary()
                                    .onSuccess { raw ->
                                        if (raw.isNullOrBlank()) {
                                            status = "No cloud backup found"
                                        } else {
                                            val parsed = runCatching {
                                                Json.parseToJsonElement(raw) as? JsonObject
                                            }.getOrNull()
                                            val libRaw = (parsed?.get("library") as? JsonPrimitive)?.content ?: raw
                                            val repoRaw = (parsed?.get("repositories") as? JsonPrimitive)?.content
                                            val okLib = libraryStore.importJson(libRaw)
                                            val okRepo = if (!repoRaw.isNullOrBlank()) {
                                                repositoryManager.importRepositoriesJson(repoRaw).also {
                                                    if (it) extensionsViewModel.onAction(ExtensionsAction.Init)
                                                }
                                            } else {
                                                false
                                            }
                                            val repoCount = repositoryManager.getRepositories().size
                                            val libState = libraryStore.state.value
                                            status = when {
                                                okLib && okRepo -> "Synced ✓ (${libState.history.size} history, ${libState.bookmarks.size} saved, $repoCount repos)"
                                                okLib -> "Library restored ✓ (${libState.history.size} history, no repos in backup)"
                                                okRepo -> "Repos restored ✓ ($repoCount repos)"
                                                else -> "Could not parse backup"
                                            }
                                        }
                                    }
                                    .onFailure { status = it.message ?: "Download failed" }
                                busy = false
                            }
                        },
                    ) { Text("↓ Sync All") }
                    TextButton(
                        onClick = {
                            DesktopFirebaseSync.signOut()
                            session = null
                            status = "Signed out"
                        },
                    ) { Text("Sign Out") }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedTextField(
                        value = email,
                        onValueChange = { email = it },
                        label = { Text("Email") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("Password (6+ chars)") },
                        singleLine = true,
                        visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            TextButton(onClick = { showPassword = !showPassword }) {
                                Text(if (showPassword) "Hide" else "Show")
                            }
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        enabled = !busy && email.isNotBlank() && password.length >= 6,
                        onClick = {
                            busy = true
                            status = "Signing in..."
                            scope.launch {
                                DesktopFirebaseSync.signIn(email, password)
                                    .onSuccess {
                                        session = it
                                        status = "Signed in ✓"
                                    }
                                    .onFailure { status = it.message ?: "Sign in failed" }
                                busy = false
                            }
                        },
                    ) { Text("Sign In") }
                    OutlinedButton(
                        enabled = !busy && email.isNotBlank() && password.length >= 6,
                        onClick = {
                            busy = true
                            status = "Creating account..."
                            scope.launch {
                                DesktopFirebaseSync.signUp(email, password)
                                    .onSuccess {
                                        session = it
                                        status = "Account created ✓"
                                    }
                                    .onFailure { status = it.message ?: "Sign up failed" }
                                busy = false
                            }
                        },
                    ) { Text("Sign Up") }
                }
            }

            status?.let { msg ->
                Text(msg, style = MaterialTheme.typography.bodySmall)
            }

            OutlinedButton(
                onClick = {
                    scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                        val fallback = "https://asiafilm.org/4/49c903465e0186fddc9f8ada5bc39f55"
                        val adUrl = runCatching {
                            val req = okhttp3.Request.Builder()
                                .url("https://micareel.github.io/micareel/support.json")
                                .build()
                            DesktopNetworkConfig.sharedOkHttpClient.newCall(req).execute().use { resp ->
                                if (!resp.isSuccessful) return@runCatching fallback
                                val obj = Json.parseToJsonElement(resp.body.string()) as? JsonObject
                                    ?: return@runCatching fallback
                                val enabled = (obj["enabled"] as? JsonPrimitive)?.content?.toBooleanStrictOrNull() ?: true
                                if (!enabled) return@runCatching null
                                (obj["url"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() } ?: fallback
                            }
                        }.getOrDefault(fallback)
                        if (!adUrl.isNullOrBlank() && java.awt.Desktop.isDesktopSupported()) {
                            runCatching { java.awt.Desktop.getDesktop().browse(java.net.URI(adUrl)) }
                        }
                    }
                },
            ) {
                Text("🎬 Watch Ad to Support")
            }
        }
    }
}
