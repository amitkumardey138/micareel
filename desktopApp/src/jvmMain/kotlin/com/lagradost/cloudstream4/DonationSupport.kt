package com.lagradost.cloudstream4

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.lagradost.cloudstream4.compose.WhiteButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.awt.Desktop
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.net.URI

/**
 * Update these constants with your real donation links and UPI ID.
 */
object DonationConfig {
    const val BUY_ME_A_COFFEE_URL = "https://buymeacoffee.com/bughimer"
    const val DISCORD_URL = "https://discord.gg/eZ4xN6TCF"
    const val MONTHLY_GOAL_USD = 200
    const val MONTHLY_RAISED_USD = 0
}

private suspend fun resolveDesktopSupportAdUrl(): String? {
    val fallback = "https://asiafilm.org/4/49c903465e0186fddc9f8ada5bc39f55"
    return runCatching {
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
}

/**
 * Controls occasional startup donation prompts using persistent preferences.
 */
object DonationPromptTracker {
    private const val MIN_LAUNCHES_BEFORE_FIRST_PROMPT = 3
    private const val LAUNCH_INTERVAL = 5
    private const val MIN_INTERVAL_MS = 3L * 24L * 60L * 60L * 1000L // 3 days

    private val store by lazy { FilePreferenceStore() }
    private val launchCountPref by lazy { store.getInt("donation_launch_count", 0) }
    private val lastShownAtPref by lazy { store.getLong("donation_last_shown_ms", 0L) }
    private val dismissedForeverPref by lazy { store.getBoolean("donation_dont_show_again", false) }

    fun shouldShowOnStartup(): Boolean {
        if (dismissedForeverPref.get()) return false
        val launches = launchCountPref.get() + 1
        launchCountPref.set(launches)

        if (launches < MIN_LAUNCHES_BEFORE_FIRST_PROMPT) return false
        if ((launches - MIN_LAUNCHES_BEFORE_FIRST_PROMPT) % LAUNCH_INTERVAL != 0) return false

        val now = System.currentTimeMillis()
        val lastShown = lastShownAtPref.get()
        if (lastShown > 0L && (now - lastShown) < MIN_INTERVAL_MS) return false

        lastShownAtPref.set(now)
        return true
    }

    fun markDismissedForever() {
        dismissedForeverPref.set(true)
    }
}

private fun openDonationUrl(url: String): Boolean = runCatching {
    if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
        Desktop.getDesktop().browse(URI(url))
        true
    } else {
        false
    }
}.getOrDefault(false)

private fun copyDonationText(text: String): Boolean = runCatching {
    Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
    true
}.getOrDefault(false)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DonateDialog(
    onDismiss: () -> Unit,
    onDismissForever: (() -> Unit)? = null,
) {
    var statusMessage by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val raised = DonationConfig.MONTHLY_RAISED_USD
    val goal = DonationConfig.MONTHLY_GOAL_USD
    val progress = (raised.toFloat() / goal.toFloat()).coerceIn(0f, 1f)

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier
                .widthIn(min = 420.dp, max = 520.dp)
                .fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
            tonalElevation = 8.dp,
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "♥",
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = "Support MicaReel",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }

                Text(
                    text = "We need \$$goal/month to support development and keep MicaReel free. Can't donate? You can support us for free by watching an ad!",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Monthly Goal",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "\$$raised / \$$goal (${(progress * 100).toInt()}%)",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        LinearProgressIndicator(
                            progress = { progress },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(8.dp)
                                .clip(RoundedCornerShape(999.dp)),
                        )
                    }
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = {
                            statusMessage = if (openDonationUrl(DonationConfig.BUY_ME_A_COFFEE_URL)) {
                                "Opened Buy Me a Coffee in browser"
                            } else {
                                "Could not open browser"
                            }
                        },
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Text("☕ Buy Me a Coffee")
                    }
                    OutlinedButton(
                        onClick = {
                            scope.launch(Dispatchers.IO) {
                                val adUrl = resolveDesktopSupportAdUrl()
                                if (!adUrl.isNullOrBlank()) {
                                    val opened = openDonationUrl(adUrl)
                                    statusMessage = if (opened) {
                                        "Opened support ad in browser. Thank you!"
                                    } else {
                                        "Could not open browser"
                                    }
                                } else {
                                    statusMessage = "Support ad is currently unavailable"
                                }
                            }
                        },
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Text("🎬 Watch Ad")
                    }
                    OutlinedButton(
                        onClick = {
                            statusMessage = if (openDonationUrl(DonationConfig.DISCORD_URL)) {
                                "Opened Discord server in browser"
                            } else {
                                "Could not open browser"
                            }
                        },
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Text("Discord")
                    }
                }

                statusMessage?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = if (onDismissForever != null) {
                        Arrangement.SpaceBetween
                    } else {
                        Arrangement.End
                    },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (onDismissForever != null) {
                        TextButton(onClick = onDismissForever) {
                            Text("Don't show again")
                        }
                    }
                    TextButton(onClick = onDismiss) {
                        Text("Maybe Later")
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DonationSettingsContent(
    onOpenDonateDialog: () -> Unit,
) {
    var feedback by remember { mutableStateOf<String?>(null) }

    Text(
        text = "Support MicaReel development on Buy Me a Coffee.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(12.dp))
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        WhiteButton(text = "♥ Buy Me a Coffee") {
            feedback = if (openDonationUrl(DonationConfig.BUY_ME_A_COFFEE_URL)) {
                "Opened Buy Me a Coffee"
            } else {
                "Could not open browser"
            }
        }
        OutlinedButton(
            onClick = {
                feedback = if (openDonationUrl(DonationConfig.DISCORD_URL)) {
                    "Opened Discord server"
                } else {
                    "Could not open browser"
                }
            },
            shape = RoundedCornerShape(10.dp),
        ) {
            Text("💬 Discord (Issues & Help)")
        }
        OutlinedButton(
            onClick = {
                onOpenDonateDialog()
            },
            shape = RoundedCornerShape(10.dp),
        ) {
            Text("Donate Dialog")
        }
    }
    feedback?.let { msg ->
        Spacer(Modifier.height(8.dp))
        Text(
            text = msg,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}
