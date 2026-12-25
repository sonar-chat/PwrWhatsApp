package com.wa.beastclient.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.wa.beastclient.data.db.PresenceWatchLogEntity
import com.wa.beastclient.data.db.WaUiDatabase
import com.wa.beastclient.domain.stealth.StealthMatrixManager
import com.wa.beastclient.ui.theme.LocalWaColors
import com.wa.beastclient.ui.theme.LocalWaMonoFamily
import com.wa.beastclient.ui.theme.WuppTextSize
import com.wa.beastclient.ui.theme.contrastingContentColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class PresenceWatchSummary(
    val jid: String,
    val lastState: String,
    val lastEventAt: Long,
    val onlineSeconds24h: Long,
    val events24h: Int
)

private fun formatWatchTime(epochMs: Long): String {
    if (epochMs <= 0L) return "—"
    return SimpleDateFormat("MMM d · HH:mm:ss", Locale.getDefault()).format(Date(epochMs))
}

private fun onlineSecondsOf(events: List<PresenceWatchLogEntity>, nowMs: Long): Long {
    var total = 0L
    var start = 0L
    events.forEach { e ->
        if (e.state == "ONLINE") {
            if (start == 0L) start = e.eventAt
        } else if (start > 0L) {
            total += (e.eventAt - start).coerceAtLeast(0L)
            start = 0L
        }
    }
    if (start > 0L) total += (nowMs - start).coerceAtLeast(0L)
    return total / 1000L
}

@Composable
fun PresenceWatchDialog(
    onDismiss: () -> Unit,
    onAddPhone: (String) -> Unit,
    onRemoveJid: (String) -> Unit
) {
    val context = LocalContext.current
    val colors = LocalWaColors.current
    val mono = LocalWaMonoFamily.current
    var tick by remember { mutableIntStateOf(0) }
    var addText by remember { mutableStateOf("") }
    var watched by remember { mutableStateOf<List<PresenceWatchSummary>>(emptyList()) }
    var timelineJid by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(tick) {
        val list = withContext(Dispatchers.IO) {
            runCatching {
                val cfg = StealthMatrixManager.config.value.intel
                val dao = WaUiDatabase.getInstance(context).waDao()
                val now = System.currentTimeMillis()
                val dayAgo = now - 24 * 3600_000L
                cfg.presenceWatchJids.map { jid ->
                    val last = dao.getLastPresenceWatchLog(jid)
                    val events = dao.getPresenceWatchLogs(jid, dayAgo, now, 5000)
                    PresenceWatchSummary(
                        jid = jid,
                        lastState = last?.state ?: "",
                        lastEventAt = last?.eventAt ?: 0L,
                        onlineSeconds24h = onlineSecondsOf(events, now),
                        events24h = events.size
                    )
                }.sortedByDescending { it.lastEventAt }
            }.getOrDefault(emptyList())
        }
        watched = list
    }
    LaunchedEffect(Unit) {
        while (true) {
            delay(3000)
            tick++
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.elevatedBar,
        title = { Text("Presence watch", color = colors.textPrimary, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = addText,
                        onValueChange = { addText = it },
                        placeholder = { Text("+92300… (E.164)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = {
                            val p = addText.trim()
                            if (p.isNotBlank()) {
                                onAddPhone(p)
                                addText = ""
                                tick++
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = colors.accentGreen)
                    ) {
                        Text("Add", color = colors.accentGreen.contrastingContentColor())
                    }
                }
                Text(
                    "Watched: ${watched.size} · online/offline events are logged while connected",
                    color = colors.textSecondary,
                    fontSize = WuppTextSize.Label
                )
                if (watched.isEmpty()) {
                    Text("No numbers watched yet. Add an E.164 number above.", color = colors.textSecondary, fontSize = WuppTextSize.Body)
                } else {
                    LazyColumn(modifier = Modifier.fillMaxWidth().height(300.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(watched, key = { it.jid }) { w ->
                            Row(
                                modifier = Modifier.fillMaxWidth().clickable { timelineJid = w.jid }.padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        "+${w.jid.substringBefore("@")}",
                                        color = colors.textPrimary,
                                        fontSize = WuppTextSize.Body,
                                        fontWeight = FontWeight.SemiBold,
                                        fontFamily = mono
                                    )
                                    Text(
                                        "${w.lastState.ifBlank { "no events" }} · last ${formatWatchTime(w.lastEventAt)} · online 24h ${w.onlineSeconds24h / 60}m · ${w.events24h} events",
                                        color = colors.textSecondary,
                                        fontSize = WuppTextSize.Label
                                    )
                                }
                                IconButton(onClick = { onRemoveJid(w.jid); tick++ }) {
                                    Icon(Icons.Rounded.Close, contentDescription = "Remove", tint = colors.antiDeleteRed)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close", color = colors.accentGreen) } }
    )

    timelineJid?.let { jid -> PresenceTimelineDialog(jid = jid, onDismiss = { timelineJid = null }) }
}

@Composable
private fun PresenceTimelineDialog(jid: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val colors = LocalWaColors.current
    val mono = LocalWaMonoFamily.current
    var events by remember(jid) { mutableStateOf<List<PresenceWatchLogEntity>>(emptyList()) }
    LaunchedEffect(jid) {
        events = withContext(Dispatchers.IO) {
            runCatching { WaUiDatabase.getInstance(context).waDao().getAllPresenceWatchLogs(jid) }.getOrDefault(emptyList())
        }
    }
    val now = System.currentTimeMillis()
    val onlineSec = onlineSecondsOf(events, now)
    val last = events.lastOrNull()
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.elevatedBar,
        title = {
            Text(
                "+${jid.substringBefore("@")}",
                color = colors.textPrimary,
                fontWeight = FontWeight.Bold,
                fontFamily = mono
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    "events ${events.size} · online total ${onlineSec / 60}m · last ${last?.state ?: "—"} ${formatWatchTime(last?.eventAt ?: 0L)}",
                    color = colors.textSecondary,
                    fontSize = WuppTextSize.Label
                )
                if (events.isEmpty()) {
                    Text(
                        "No presence events yet. WhatsApp only sends presence when the contact's privacy allows it and while this device is connected.",
                        color = colors.textSecondary,
                        fontSize = WuppTextSize.Body
                    )
                } else {
                    LazyColumn(modifier = Modifier.fillMaxWidth().height(320.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        items(events, key = { it.id }) { e ->
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(
                                    e.state,
                                    color = if (e.state == "ONLINE") colors.accentGreen else colors.textSecondary,
                                    fontSize = WuppTextSize.Label,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    formatWatchTime(e.eventAt) + if (e.lastSeenAt > 0L) " · seen ${formatWatchTime(e.lastSeenAt)}" else "",
                                    color = colors.textSecondary,
                                    fontSize = WuppTextSize.Label
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close", color = colors.accentGreen) } }
    )
}
