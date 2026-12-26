package com.wa.beastclient.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wa.beastclient.core.intel.AppExporter
import com.wa.beastclient.core.intel.IntelApiServer
import com.wa.beastclient.core.intel.TunnelManager
import com.wa.beastclient.core.service.WaRealtimeService
import com.wa.beastclient.data.db.PresenceWatchLogEntity
import com.wa.beastclient.data.db.WaUiDatabase
import com.wa.beastclient.domain.stealth.StealthMatrixManager
import com.wa.beastclient.ui.theme.LocalWaColors
import com.wa.beastclient.ui.theme.LocalWaMonoFamily
import com.wa.beastclient.ui.theme.WuppRadius
import com.wa.beastclient.ui.theme.WuppTextSize
import com.wa.beastclient.ui.theme.contrastingContentColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun fmtTime(epochMs: Long): String {
    if (epochMs <= 0L) return "—"
    return SimpleDateFormat("MMM d · HH:mm:ss", Locale.getDefault()).format(Date(epochMs))
}

private fun onlineSecs(events: List<PresenceWatchLogEntity>, nowMs: Long): Long {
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

/**
 * One operator screen that replaces the scattered Settings rows: three tabs — API server,
 * Presence watch, Avatars.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IntelConsoleSheet(
    initialTab: Int = 0,
    onDismiss: () -> Unit,
    onOpenAvatars: () -> Unit,
    onFetchAvatars: () -> Unit
) {
    val context = LocalContext.current
    val colors = LocalWaColors.current
    val mono = LocalWaMonoFamily.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val stealth by StealthMatrixManager.config.collectAsStateWithLifecycle()
    var tab by remember(initialTab) { mutableIntStateOf(initialTab.coerceIn(0, 2)) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.elevatedBar
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(com.wa.beastclient.ui.icons.WuppGlyphs.Signal, null, tint = colors.accentGreen, modifier = Modifier.width(22.dp).height(22.dp))
                    Column {
                        Text("Intel console", color = colors.textPrimary, fontWeight = FontWeight.Bold, fontSize = WuppTextSize.TitleLarge)
                        Text("Lookup API · presence watch · exports · avatars", color = colors.textSecondary, fontSize = WuppTextSize.Label)
                    }
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, "Close", tint = colors.textSecondary)
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(0 to "API server", 1 to "Presence watch", 2 to "Export").forEach { (idx, label) ->
                    FilterChip(
                        selected = tab == idx,
                        onClick = { tab = idx },
                        label = { Text(label, fontSize = WuppTextSize.Label) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = colors.pillActiveBg,
                            selectedLabelColor = colors.accentGreen
                        )
                    )
                }
                FilterChip(
                    selected = false,
                    onClick = { onDismiss(); onOpenAvatars() },
                    label = { Text("Avatars →", fontSize = WuppTextSize.Label) }
                )
            }
            if (tab == 0) {
                ApiServerTab(context, stealth, mono)
            } else if (tab == 1) {
                PresenceTab(context, mono)
            } else {
                ExportTab(context)
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}

@Composable
private fun ApiServerTab(context: Context, stealth: com.wa.beastclient.domain.stealth.GlobalStealthConfig, mono: FontFamily) {
    val colors = LocalWaColors.current
    val cfg = stealth.intel
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(2000)
            tick++
        }
    }
    val serverUp = remember(tick) { IntelApiServer.isRunning() }
    val tunnelUp = remember(tick) { TunnelManager.isRunning() }
    val qDepth = remember(tick) { IntelApiServer.queueDepth() }
    var apiKeyInput by remember(cfg.apiKey) { mutableStateOf(cfg.apiKey) }
    var tokenInput by remember(cfg.tunnelToken) { mutableStateOf(cfg.tunnelToken) }
    var urlInput by remember(cfg.publicUrl) { mutableStateOf(cfg.publicUrl) }
    var ccInput by remember(cfg.countryCode) { mutableStateOf(cfg.countryCode) }
    var usyncInput by remember(cfg.usyncGapSec) { mutableStateOf(cfg.usyncGapSec.toString()) }
    var avatarGapInput by remember(cfg.avatarGapMs) { mutableStateOf(cfg.avatarGapMs.toString()) }
    var avatarPerHourInput by remember(cfg.avatarPerHour) { mutableStateOf(cfg.avatarPerHour.toString()) }

    Column(
        modifier = Modifier.fillMaxWidth().height(460.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Card(colors = CardDefaults.cardColors(containerColor = colors.appSurface), shape = RoundedCornerShape(WuppRadius.Large)) {
            Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Server + Cloudflare tunnel", color = colors.textPrimary, fontSize = WuppTextSize.Body, fontWeight = FontWeight.SemiBold)
                        Text(
                            "server ${if (serverUp) "up" else "down"} · tunnel ${if (tunnelUp) "up" else "down"} · queue $qDepth",
                            color = if (serverUp && tunnelUp) colors.accentGreen else colors.textSecondary,
                            fontSize = WuppTextSize.Label
                        )
                    }
                    WuppSwitch(
                        checked = cfg.enabled,
                        onCheckedChange = { WaRealtimeService.setIntelApiEnabled(context, it) }
                    )
                }
                Text(cfg.publicUrl, color = colors.textPrimary, fontSize = WuppTextSize.Label, fontFamily = mono)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("url", cfg.publicUrl))
                        Toast.makeText(context, "URL copied", Toast.LENGTH_SHORT).show()
                    }) { Text("Copy URL", fontSize = WuppTextSize.Label) }
                    TextButton(onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("key", cfg.apiKey))
                        Toast.makeText(context, "API key copied", Toast.LENGTH_SHORT).show()
                    }) { Text("Copy API key", fontSize = WuppTextSize.Label) }
                }
            }
        }
        Text("Connection", color = colors.textSecondary, fontSize = WuppTextSize.Label, fontWeight = FontWeight.SemiBold)
        OutlinedTextField(value = urlInput, onValueChange = { urlInput = it }, label = { Text("Public URL (display only)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = tokenInput, onValueChange = { tokenInput = it }, label = { Text("Cloudflare tunnel token (this device)") }, placeholder = { Text("Paste from Cloudflare dashboard") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = apiKeyInput, onValueChange = { apiKeyInput = it }, label = { Text("API keys (comma separated, one per user)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = ccInput, onValueChange = { ccInput = it.filter { c -> c.isDigit() } }, label = { Text("Optional country code for local 0… numbers") }, placeholder = { Text("blank = strict E.164") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Text("Rate limits (WhatsApp-safe defaults)", color = colors.textSecondary, fontSize = WuppTextSize.Label, fontWeight = FontWeight.SemiBold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(value = usyncInput, onValueChange = { usyncInput = it.filter { c -> c.isDigit() } }, label = { Text("usync gap (s)") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(value = avatarGapInput, onValueChange = { avatarGapInput = it.filter { c -> c.isDigit() } }, label = { Text("avatar gap (ms)") }, singleLine = true, modifier = Modifier.weight(1f))
        }
        OutlinedTextField(value = avatarPerHourInput, onValueChange = { avatarPerHourInput = it.filter { c -> c.isDigit() } }, label = { Text("Avatar fetch cap per hour") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Button(
            onClick = {
                StealthMatrixManager.setIntelPublicUrl(urlInput.trim())
                StealthMatrixManager.setIntelTunnelToken(tokenInput.trim())
                StealthMatrixManager.setIntelApiKey(apiKeyInput.trim())
                StealthMatrixManager.setIntelCountryCode(ccInput.trim())
                StealthMatrixManager.setIntelUsyncGapSec(usyncInput.toIntOrNull() ?: 30)
                StealthMatrixManager.setIntelAvatarGapMs(avatarGapInput.toIntOrNull() ?: 1500)
                StealthMatrixManager.setIntelAvatarPerHour(avatarPerHourInput.toIntOrNull() ?: 2000)
                if (StealthMatrixManager.config.value.intel.enabled) {
                    TunnelManager.stop()
                    TunnelManager.start(context)
                }
                Toast.makeText(context, "Saved", Toast.LENGTH_SHORT).show()
            },
            colors = ButtonDefaults.buttonColors(containerColor = colors.accentGreen),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Save settings", color = colors.accentGreen.contrastingContentColor(), fontWeight = FontWeight.SemiBold)
        }
        Text(
            "Endpoints: GET /v1/lookup?phone=  ·  POST /v1/lookup {phones:[]}  ·  GET /v1/job/{id}  ·  GET /v1/presence/timeline?phone=  ·  GET /v1/health",
            color = colors.textSecondary,
            fontSize = WuppTextSize.Caption,
            fontFamily = mono
        )
    }
}

private data class WatchRow(
    val jid: String,
    val lastState: String,
    val lastEventAt: Long,
    val onlineSec24h: Long,
    val events24h: Int
)

@Composable
private fun PresenceTab(context: Context, mono: FontFamily) {
    val colors = LocalWaColors.current
    var addText by remember { mutableStateOf("") }
    var tick by remember { mutableIntStateOf(0) }
    var rows by remember { mutableStateOf<List<WatchRow>>(emptyList()) }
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
                    WatchRow(
                        jid = jid,
                        lastState = last?.state ?: "",
                        lastEventAt = last?.eventAt ?: 0L,
                        onlineSec24h = onlineSecs(events, now),
                        events24h = events.size
                    )
                }.sortedByDescending { it.lastEventAt }
            }.getOrDefault(emptyList())
        }
        rows = list
    }
    LaunchedEffect(Unit) {
        while (true) {
            delay(3000)
            tick++
        }
    }

    if (timelineJid != null) {
        PresenceTimelineInline(jid = timelineJid!!, context = context, mono = mono, onBack = { timelineJid = null })
        return
    }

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
                    val digits = addText.filter { it.isDigit() }
                    if (digits.length in 7..15) {
                        val jid = "$digits@s.whatsapp.net"
                        val next = StealthMatrixManager.config.value.intel.presenceWatchJids + jid
                        StealthMatrixManager.setIntelPresenceWatchJids(next)
                        WaRealtimeService.subscribePresenceWatchJid(context, jid)
                        addText = ""
                        tick++
                    } else {
                        Toast.makeText(context, "Enter an E.164 number", Toast.LENGTH_SHORT).show()
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = colors.accentGreen)
            ) {
                Text("Add", color = colors.accentGreen.contrastingContentColor())
            }
        }
        Text(
            "Watched: ${rows.size} · online/offline events log while the app is connected. Tap a number for its timeline.",
            color = colors.textSecondary,
            fontSize = WuppTextSize.Label
        )
        if (rows.isEmpty()) {
            Text("No numbers watched yet.", color = colors.textSecondary, fontSize = WuppTextSize.Body)
        } else {
            LazyColumn(modifier = Modifier.fillMaxWidth().height(360.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(rows, key = { it.jid }) { w ->
                    Card(colors = CardDefaults.cardColors(containerColor = colors.appSurface), shape = RoundedCornerShape(WuppRadius.Large)) {
                        Row(
                            modifier = Modifier.fillMaxWidth().clickable { timelineJid = w.jid }.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "+${w.jid.substringBefore("@")}",
                                    color = colors.textPrimary,
                                    fontSize = WuppTextSize.Body,
                                    fontWeight = FontWeight.SemiBold,
                                    fontFamily = mono,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    "${w.lastState.ifBlank { "no events" }} · last ${fmtTime(w.lastEventAt)} · online 24h ${w.onlineSec24h / 60}m · ${w.events24h} events",
                                    color = colors.textSecondary,
                                    fontSize = WuppTextSize.Label
                                )
                            }
                            IconButton(onClick = {
                                val next = StealthMatrixManager.config.value.intel.presenceWatchJids - w.jid
                                StealthMatrixManager.setIntelPresenceWatchJids(next)
                                tick++
                            }) {
                                Icon(Icons.Rounded.Close, contentDescription = "Remove", tint = colors.antiDeleteRed)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PresenceTimelineInline(jid: String, context: Context, mono: FontFamily, onBack: () -> Unit) {
    val colors = LocalWaColors.current
    var events by remember(jid) { mutableStateOf<List<PresenceWatchLogEntity>>(emptyList()) }
    LaunchedEffect(jid) {
        events = withContext(Dispatchers.IO) {
            runCatching { WaUiDatabase.getInstance(context).waDao().getAllPresenceWatchLogs(jid) }.getOrDefault(emptyList())
        }
    }
    val now = System.currentTimeMillis()
    val onlineSec = onlineSecs(events, now)
    val last = events.lastOrNull()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = colors.textPrimary)
            }
            Column {
                Text("+${jid.substringBefore("@")}", color = colors.textPrimary, fontWeight = FontWeight.Bold, fontFamily = mono)
                Text(
                    "${events.size} events · online total ${onlineSec / 60}m · last ${last?.state ?: "—"} ${fmtTime(last?.eventAt ?: 0L)}",
                    color = colors.textSecondary,
                    fontSize = WuppTextSize.Label
                )
            }
        }
        if (events.isEmpty()) {
            Text(
                "No presence events yet. WhatsApp only sends presence when the contact's privacy allows it and while this device is connected.",
                color = colors.textSecondary,
                fontSize = WuppTextSize.Body
            )
        } else {
            LazyColumn(modifier = Modifier.fillMaxWidth().height(380.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(events, key = { it.id }) { e ->
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(
                            e.state,
                            color = if (e.state == "ONLINE") colors.accentGreen else colors.textSecondary,
                            fontSize = WuppTextSize.Label,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            fmtTime(e.eventAt) + if (e.lastSeenAt > 0L) " · seen ${fmtTime(e.lastSeenAt)}" else "",
                            color = colors.textSecondary,
                            fontSize = WuppTextSize.Label
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ExportTab(context: Context) {
    val colors = LocalWaColors.current
    val mono = LocalWaMonoFamily.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var groups by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var showGroupList by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        groups = withContext(Dispatchers.IO) {
            runCatching {
                WaUiDatabase.getInstance(context).waDao().getAllChatsOnce()
                    .filter { it.isGroup }
                    .map { it.jid to it.name.ifBlank { it.jid.substringBefore("@") } }
                    .sortedBy { it.second.lowercase() }
            }.getOrDefault(emptyList())
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth().height(420.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            "ZIPs are written to Android/media/com.wupp.app/vault/exports — visible in any file manager.",
            color = colors.textSecondary,
            fontSize = WuppTextSize.Label
        )
        Button(
            onClick = {
                if (busy) return@Button
                busy = true
                status = "Exporting everything…"
                scope.launch {
                    val r = withContext(Dispatchers.IO) { AppExporter.exportEverything(context) }
                    status = if (r != null) "Saved ${r.file.name} (${r.file.length() / 1024} KB · ${r.files} files · ${r.members} members)" else "Export failed"
                    busy = false
                }
            },
            enabled = !busy,
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.accentGreen,
                contentColor = colors.accentGreen.contrastingContentColor(),
                disabledContainerColor = colors.accentGreen.copy(alpha = 0.35f),
                disabledContentColor = colors.textSecondary
            ),
            modifier = Modifier.fillMaxWidth()
        ) { Text("Export everything (ZIP)", fontSize = WuppTextSize.Label, fontWeight = FontWeight.SemiBold) }

        Button(
            onClick = {
                if (busy) return@Button
                busy = true
                status = "Exporting all groups…"
                scope.launch {
                    val r = withContext(Dispatchers.IO) { AppExporter.exportGroups(context, null) }
                    status = if (r != null) "Saved ${r.file.name} (${r.file.length() / 1024} KB · ${r.groups} groups · ${r.members} members · ${r.files} avatars)" else "Export failed"
                    busy = false
                }
            },
            enabled = !busy,
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.accentGreen,
                contentColor = colors.accentGreen.contrastingContentColor(),
                disabledContainerColor = colors.accentGreen.copy(alpha = 0.35f),
                disabledContentColor = colors.textSecondary
            ),
            modifier = Modifier.fillMaxWidth()
        ) { Text("Export all groups + members + avatars (ZIP)", fontSize = WuppTextSize.Label, fontWeight = FontWeight.SemiBold) }

        OutlinedButton(
            onClick = { showGroupList = true },
            enabled = !busy && groups.isNotEmpty(),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.accentGreen, disabledContentColor = colors.textSecondary),
            modifier = Modifier.fillMaxWidth()
        ) { Text("Export one group…", fontSize = WuppTextSize.Label) }

        if (status.isNotBlank()) {
            Text(status, color = colors.textPrimary, fontSize = WuppTextSize.Label, fontFamily = mono)
        }
        Text(
            "Everything = groups + members + chats + contacts + messages (20k) + avatars + statuses + presence + lookup cache + vault media (calls, status, view-once, custom).",
            color = colors.textSecondary,
            fontSize = WuppTextSize.Caption
        )
    }

    if (showGroupList) {
        AlertDialog(
            onDismissRequest = { showGroupList = false },
            containerColor = colors.elevatedBar,
            title = { Text("Pick a group to export", color = colors.textPrimary, fontWeight = FontWeight.Bold) },
            text = {
                LazyColumn(modifier = Modifier.fillMaxWidth().height(320.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(groups, key = { it.first }) { (jid, name) ->
                        Text(
                            name,
                            color = colors.textPrimary,
                            fontSize = WuppTextSize.Body,
                            modifier = Modifier.fillMaxWidth().clickable {
                                showGroupList = false
                                if (!busy) {
                                    busy = true
                                    status = "Exporting group…"
                                    scope.launch {
                                        val r = withContext(Dispatchers.IO) { AppExporter.exportGroups(context, jid) }
                                        status = if (r != null) "Saved ${r.file.name} (${r.file.length() / 1024} KB · ${r.members} members · ${r.files} avatars)" else "Export failed"
                                        busy = false
                                    }
                                }
                            }.padding(vertical = 6.dp)
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showGroupList = false }) { Text("Close", color = colors.accentGreen) } }
        )
    }
}
