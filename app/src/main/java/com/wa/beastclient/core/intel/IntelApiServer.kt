package com.wa.beastclient.core.intel

import android.content.Context
import android.os.SystemClock
import com.wa.beastclient.core.logging.AppLogManager
import com.wa.beastclient.core.service.WaRealtimeService
import com.wa.beastclient.data.db.IntelJobEntity
import com.wa.beastclient.data.db.IntelJobItemEntity
import com.wa.beastclient.data.db.LookupCacheEntity
import com.wa.beastclient.data.db.WaUiDatabase
import com.wa.beastclient.data.media.EagerMediaVault
import com.wa.beastclient.domain.stealth.IntelApiConfig
import com.wa.beastclient.domain.stealth.StealthMatrixManager
import com.wa.bridge.whatsbridge.Whatsbridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * Localhost HTTP API for number intelligence lookups, built for large batches (10k+ numbers).
 *
 * Durable design: jobs and per-phone items live in Room (`intel_jobs`, `intel_job_items`), so a
 * 10k-number batch survives app restarts and is processed in WhatsApp-safe batches:
 *   - <=25 numbers per usync verify batch, >=30 s between usync calls (configurable)
 *   - one batched user-info usync per batch (about / pictureId / business / devices / username)
 *   - profile-picture + business-profile fetches paced separately (configurable ms gaps)
 *   - adaptive backoff on rate-limit errors (429/463/too many/flood)
 *   - 6 h result cache: already-fresh numbers are answered without touching WhatsApp
 *
 * Endpoints (X-API-Key or Authorization: Bearer <key>):
 *   GET    /v1/health
 *   GET    /v1/lookup?phone=+92300...&force=1          single (waits up to 45 s, else 202 + job_id)
 *   POST   /v1/lookup  {"phones":[...],"fields":"exists,about,avatar,business,devices,groups","force":false}
 *   GET    /v1/job/{id}?offset=0&limit=100             job status + paginated results
 *   GET    /v1/job/{id}/export?format=ndjson|csv       full result export
 *   GET    /v1/jobs                                    recent jobs
 *   DELETE /v1/job/{id}                                cancel job
 *   GET    /v1/cache?phone=+92300...
 */
object IntelApiServer {
    private const val TAG = "IntelApi"
    private const val PORT_DEFAULT = 8088
    private const val CACHE_TTL_MS = 6 * 60 * 60 * 1000L
    private const val BATCH_SIZE = 25
    private const val SINGLE_WAIT_MS = 45_000L
    private const val MAX_BACKOFF_MS = 10 * 60 * 1000L
    private const val DEFAULT_FIELDS = "exists,about,avatar,business,devices,groups"

    private var appCtx: Context? = null
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var workerJob: Job? = null
    private val activeCount = AtomicInteger(0)
    @Volatile private var lastUsyncAtMs = 0L
    @Volatile private var lastAvatarAtMs = 0L
    @Volatile private var lastBusinessAtMs = 0L
    @Volatile private var extraGapMs = 0L
    @Volatile private var lastError: String = ""
    @Volatile private var avatarFreezeUntilMs = 0L
    @Volatile private var businessFreezeUntilMs = 0L
    private val avatarFetchTimesMs = ArrayDeque<Long>()

    fun start(context: Context) {
        val app = context.applicationContext
        appCtx = app
        if (serverSocket != null) return
        val port = StealthMatrixManager.config.value.intel.port.takeIf { it in 1024..65535 } ?: PORT_DEFAULT
        runCatching {
            val ss = ServerSocket()
            ss.reuseAddress = true
            ss.bind(InetSocketAddress("127.0.0.1", port))
            serverSocket = ss
            acceptJob = scope.launch { acceptLoop(app, ss) }
            ensureWorker()
            AppLogManager.log("INFO", TAG, "API server listening on 127.0.0.1:$port")
        }.onFailure { AppLogManager.log("ERROR", TAG, "API server start failed: ${it.message}") }
    }

    fun stop() {
        runCatching { acceptJob?.cancel() }
        runCatching { serverSocket?.close() }
        serverSocket = null
        acceptJob = null
        workerJob?.cancel()
        workerJob = null
    }

    fun isRunning(): Boolean = serverSocket != null
    fun activeCount(): Int = activeCount.get()
    fun queueDepth(): Int = activeCount.get()

    private suspend fun acceptLoop(app: Context, ss: ServerSocket) {
        while (currentCoroutineContext().isActive) {
            val socket = runCatching { ss.accept() }.getOrNull() ?: break
            scope.launch { runCatching { handleConnection(app, socket) } }
        }
    }

    private suspend fun handleConnection(app: Context, socket: Socket) {
        socket.use { s ->
            s.soTimeout = 20_000
            val reader = BufferedReader(InputStreamReader(s.getInputStream()))
            val requestLine = reader.readLine() ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) return
            val method = parts[0].uppercase()
            val target = parts[1]
            val headers = HashMap<String, String>()
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                val idx = line.indexOf(':')
                if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
            }
            val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
            val body = if (contentLength > 0) {
                val buf = CharArray(contentLength.coerceAtMost(8_000_000))
                var read = 0
                while (read < buf.size) {
                    val r = reader.read(buf, read, buf.size - read)
                    if (r < 0) break
                    read += r
                }
                String(buf, 0, read)
            } else ""
            val resp = route(app, method, target, headers, body)
            respond(s.getOutputStream(), resp.first, resp.second, resp.third)
        }
    }

    private fun respond(out: OutputStream, status: Int, body: String, contentType: String = "application/json; charset=utf-8") {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val reason = when (status) {
            200 -> "OK"; 202 -> "Accepted"; 400 -> "Bad Request"; 401 -> "Unauthorized"
            404 -> "Not Found"; 405 -> "Method Not Allowed"; 429 -> "Too Many Requests"
            500 -> "Internal Server Error"; else -> "OK"
        }
        val head = "HTTP/1.1 $status $reason\r\nContent-Type: $contentType\r\n" +
            "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        runCatching {
            out.write(head.toByteArray(Charsets.UTF_8))
            out.write(bytes)
            out.flush()
        }
    }

    private suspend fun route(
        app: Context,
        method: String,
        target: String,
        headers: Map<String, String>,
        body: String
    ): Triple<Int, String, String> {
        val path = target.substringBefore("?")
        val query = target.substringAfter("?", "")
        val cfg = StealthMatrixManager.config.value
        val keys = cfg.intel.apiKey.split(",", "\n").map { it.trim() }.filter { it.isNotBlank() }
        val provided = headers["x-api-key"] ?: headers["authorization"]?.removePrefix("Bearer ")?.trim()
        if (keys.isNotEmpty() && provided !in keys) {
            return Triple(401, JSONObject().put("error", "unauthorized").toString(), "application/json")
        }
        val dao = WaUiDatabase.getInstance(app).waDao()
        return when {
            path == "/v1/health" && method == "GET" -> {
                val jobs = runCatching { dao.getActiveIntelJobs() }.getOrDefault(emptyList())
                val pending = jobs.sumOf { j -> runCatching { dao.countPendingIntelItems(j.id) }.getOrDefault(0) }
                Triple(200, JSONObject()
                    .put("ok", true)
                    .put("connected", runCatching { Whatsbridge.isConnected() }.getOrDefault(false))
                    .put("tunnel", TunnelManager.isRunning())
                    .put("active_jobs", jobs.size)
                    .put("pending_items", pending)
                    .put("active_batch", activeCount.get())
                    .put("usync_gap_sec", cfg.intel.usyncGapSec)
                    .put("extra_gap_ms", extraGapMs)
                    .put("avatar_hour_count", avatarWindowCount())
                    .put("avatar_per_hour", cfg.intel.avatarPerHour)
                    .put("avatar_freeze_ms", (avatarFreezeUntilMs - System.currentTimeMillis()).coerceAtLeast(0))
                    .put("last_error", lastError)
                    .toString(), "application/json")
            }

            path == "/v1/lookup" && method == "GET" -> {
                val params = queryParams(query)
                val phone = params["phone"] ?: return Triple(400, JSONObject().put("error", "phone required").toString(), "application/json")
                val force = params["force"] == "1"
                val norm = normalizePhone(app, phone) ?: return Triple(400, JSONObject().put("error", "invalid phone").toString(), "application/json")
                if (!force) {
                    freshCache(app, norm)?.let { return Triple(200, it.toString(), "application/json") }
                }
                val jobId = createJob(app, listOf(norm), DEFAULT_FIELDS, force = force, priority = 1)
                val deadline = SystemClock.elapsedRealtime() + SINGLE_WAIT_MS
                while (SystemClock.elapsedRealtime() < deadline) {
                    delay(400)
                    val item = runCatching { dao.getIntelJobItem(jobId, norm) }.getOrNull()
                    if (item != null && item.status == "done" && item.resultJson.isNotBlank()) {
                        return Triple(200, item.resultJson, "application/json")
                    }
                    if (item != null && item.status == "error") {
                        return Triple(200, JSONObject().put("phone", "+$norm").put("error", item.resultJson.ifBlank { "lookup failed" }).toString(), "application/json")
                    }
                }
                Triple(202, JSONObject().put("status", "queued").put("job_id", jobId).put("phone", "+$norm").toString(), "application/json")
            }

            path == "/v1/lookup" && method == "POST" -> {
                val obj = runCatching { JSONObject(body) }.getOrNull()
                    ?: return Triple(400, JSONObject().put("error", "body must be JSON {\"phones\":[...]}").toString(), "application/json")
                val arr = obj.optJSONArray("phones")
                    ?: return Triple(400, JSONObject().put("error", "phones array required").toString(), "application/json")
                val raw = (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotBlank() } }
                val phones = raw.mapNotNull { normalizePhone(app, it) }.distinct()
                if (phones.isEmpty()) return Triple(400, JSONObject().put("error", "no valid phones").toString(), "application/json")
                val fields = parseFields(obj.optString("fields", DEFAULT_FIELDS))
                val force = obj.optBoolean("force", false)
                val jobId = createJob(app, phones, fields, force = force, priority = 0)
                val eta = estimateEtaSeconds(app, phones.size, fields)
                Triple(202, JSONObject()
                    .put("job_id", jobId)
                    .put("total", phones.size)
                    .put("duplicates_removed", raw.size - phones.size)
                    .put("fields", fields)
                    .put("eta_seconds", eta)
                    .toString(), "application/json")
            }

            path.startsWith("/v1/job/") && path.endsWith("/export") && method == "GET" -> {
                val id = path.removePrefix("/v1/job/").removeSuffix("/export")
                val job = dao.getIntelJob(id) ?: return Triple(404, JSONObject().put("error", "job not found").toString(), "application/json")
                val items = dao.getAllIntelJobItems(id)
                val format = queryParams(query)["format"] ?: "ndjson"
                if (format == "csv") {
                    val sb = StringBuilder()
                    sb.append("phone,exists,jid,lid,business_name,about,is_business,verified_name,devices,username,avatar_sha256,avatar_versions,error\n")
                    items.forEach { it ->
                        val r = runCatching { JSONObject(it.resultJson) }.getOrNull() ?: JSONObject()
                        fun esc(v: String) = "\"" + v.replace("\"", "\"\"") + "\""
                        sb.append(listOf(
                            r.optString("phone"), r.optBoolean("exists").toString(), r.optString("jid"), r.optString("lid"),
                            r.optString("business_name"), r.optString("about"), r.optBoolean("is_business").toString(),
                            r.optString("verified_name"), r.optJSONArray("devices")?.toString().orEmpty(),
                            r.optString("username"), r.optString("avatar_sha256"),
                            r.optInt("avatar_versions").toString(), if (it.status == "error") it.resultJson else ""
                        ).joinToString(",") { esc(it) })
                        sb.append("\n")
                    }
                    Triple(200, sb.toString(), "text/csv; charset=utf-8")
                } else {
                    val sb = StringBuilder()
                    items.forEach { it ->
                        val line = if (it.resultJson.isNotBlank()) it.resultJson else JSONObject().put("phone", "+${it.phone}").put("status", it.status).toString()
                        sb.append(line).append("\n")
                    }
                    Triple(200, sb.toString(), "application/x-ndjson; charset=utf-8")
                }
            }

            path.startsWith("/v1/job/") && method == "GET" -> {
                val id = path.removePrefix("/v1/job/")
                val job = dao.getIntelJob(id) ?: return Triple(404, JSONObject().put("error", "job not found").toString(), "application/json")
                val params = queryParams(query)
                val offset = (params["offset"]?.toIntOrNull() ?: 0).coerceAtLeast(0)
                val limit = (params["limit"]?.toIntOrNull() ?: 100).coerceIn(1, 1000)
                val items = dao.getIntelJobItems(id, limit, offset)
                val pending = dao.countPendingIntelItems(id)
                val done = dao.countDoneIntelItems(id)
                val failed = dao.countErrorIntelItems(id)
                val arr = JSONArray()
                items.forEach { it ->
                    if (it.status == "done" && it.resultJson.isNotBlank()) {
                        arr.put(runCatching { JSONObject(it.resultJson) }.getOrNull() ?: JSONObject().put("phone", "+${it.phone}"))
                    } else {
                        arr.put(JSONObject().put("phone", "+${it.phone}").put("status", it.status).put("attempts", it.attempts))
                    }
                }
                Triple(200, JSONObject()
                    .put("job_id", job.id)
                    .put("status", job.status)
                    .put("total", job.total)
                    .put("done", done)
                    .put("failed", failed)
                    .put("pending", pending)
                    .put("offset", offset)
                    .put("limit", limit)
                    .put("eta_seconds", estimateEtaSeconds(app, pending, job.fields))
                    .put("results", arr)
                    .toString(), "application/json")
            }

            path == "/v1/jobs" && method == "GET" -> {
                val jobs = dao.listIntelJobs(50)
                val arr = JSONArray()
                jobs.forEach { j ->
                    arr.put(JSONObject()
                        .put("job_id", j.id)
                        .put("status", j.status)
                        .put("total", j.total)
                        .put("done", j.done)
                        .put("failed", j.failed)
                        .put("fields", j.fields)
                        .put("created_at", j.createdAt)
                        .put("updated_at", j.updatedAt))
                }
                Triple(200, JSONObject().put("jobs", arr).toString(), "application/json")
            }

            path.startsWith("/v1/job/") && method == "DELETE" -> {
                val id = path.removePrefix("/v1/job/")
                val job = dao.getIntelJob(id) ?: return Triple(404, JSONObject().put("error", "job not found").toString(), "application/json")
                dao.cancelPendingIntelItems(id, System.currentTimeMillis())
                dao.upsertIntelJob(job.copy(status = "cancelled", updatedAt = System.currentTimeMillis()))
                Triple(200, JSONObject().put("job_id", id).put("status", "cancelled").toString(), "application/json")
            }

            path == "/v1/presence/watch" && method == "GET" -> {
                val jids = cfg.intel.presenceWatchJids.toList()
                val arr = JSONArray()
                jids.forEach { jid ->
                    arr.put(presenceWatchSummary(app, jid))
                }
                Triple(200, JSONObject().put("count", jids.size).put("watched", arr).toString(), "application/json")
            }

            path == "/v1/presence/watch" && method == "POST" -> {
                val obj = runCatching { JSONObject(body) }.getOrNull()
                    ?: return Triple(400, JSONObject().put("error", "body must be {\"phones\":[...]}").toString(), "application/json")
                val arr = obj.optJSONArray("phones")
                    ?: return Triple(400, JSONObject().put("error", "phones array required").toString(), "application/json")
                val phones = (0 until arr.length()).mapNotNull { normalizePhone(app, arr.optString(it)) }.distinct()
                if (phones.isEmpty()) return Triple(400, JSONObject().put("error", "no valid phones").toString(), "application/json")
                val jids = phones.map { "$it@s.whatsapp.net" }
                val next = cfg.intel.presenceWatchJids + jids
                StealthMatrixManager.setIntelPresenceWatchJids(next)
                jids.forEach { jid -> runCatching { WaRealtimeService.subscribePresenceWatchJid(app, jid) } }
                Triple(200, JSONObject()
                    .put("added", JSONArray(jids))
                    .put("count", next.size)
                    .toString(), "application/json")
            }

            path == "/v1/presence/watch" && method == "DELETE" -> {
                val phone = queryParams(query)["phone"] ?: return Triple(400, JSONObject().put("error", "phone required").toString(), "application/json")
                val norm = normalizePhone(app, phone) ?: return Triple(400, JSONObject().put("error", "invalid phone").toString(), "application/json")
                val jid = "$norm@s.whatsapp.net"
                val next = cfg.intel.presenceWatchJids - jid
                StealthMatrixManager.setIntelPresenceWatchJids(next)
                Triple(200, JSONObject().put("removed", jid).put("count", next.size).toString(), "application/json")
            }

            path == "/v1/presence/timeline" && method == "GET" -> {
                val params = queryParams(query)
                val phone = params["phone"] ?: return Triple(400, JSONObject().put("error", "phone required").toString(), "application/json")
                val norm = normalizePhone(app, phone) ?: return Triple(400, JSONObject().put("error", "invalid phone").toString(), "application/json")
                val jid = "$norm@s.whatsapp.net"
                val fromMs = params["from"]?.toLongOrNull() ?: 0L
                val toMs = params["to"]?.toLongOrNull() ?: System.currentTimeMillis()
                val limit = (params["limit"]?.toIntOrNull() ?: 500).coerceIn(1, 5000)
                val events = dao.getPresenceWatchLogs(jid, fromMs, toMs, limit)
                Triple(200, presenceTimelineJson(jid, norm, events, toMs), "application/json")
            }

            path == "/v1/presence/export" && method == "GET" -> {
                val params = queryParams(query)
                val phone = params["phone"] ?: return Triple(400, JSONObject().put("error", "phone required").toString(), "application/json")
                val norm = normalizePhone(app, phone) ?: return Triple(400, JSONObject().put("error", "invalid phone").toString(), "application/json")
                val jid = "$norm@s.whatsapp.net"
                val events = dao.getAllPresenceWatchLogs(jid)
                val format = params["format"] ?: "ndjson"
                if (format == "csv") {
                    val sb = StringBuilder("phone,state,event_at,event_iso,last_seen_at\n")
                    events.forEach { e ->
                        sb.append("+$norm,${e.state},${e.eventAt},${java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", java.util.Locale.US).format(java.util.Date(e.eventAt))},${e.lastSeenAt}\n")
                    }
                    Triple(200, sb.toString(), "text/csv; charset=utf-8")
                } else {
                    val sb = StringBuilder()
                    events.forEach { e ->
                        sb.append(JSONObject().put("phone", "+$norm").put("state", e.state).put("event_at", e.eventAt).put("last_seen_at", e.lastSeenAt).toString()).append("\n")
                    }
                    Triple(200, sb.toString(), "application/x-ndjson; charset=utf-8")
                }
            }

            path == "/v1/cache" && method == "GET" -> {
                val phone = queryParams(query)["phone"] ?: return Triple(400, JSONObject().put("error", "phone required").toString(), "application/json")
                val norm = normalizePhone(app, phone) ?: return Triple(400, JSONObject().put("error", "invalid phone").toString(), "application/json")
                val row = dao.getLookupCache(norm)
                if (row == null) Triple(404, JSONObject().put("error", "not cached").toString(), "application/json")
                else Triple(200, row.json, "application/json")
            }

            else -> Triple(404, JSONObject().put("error", "not found").toString(), "application/json")
        }
    }

    private suspend fun presenceWatchSummary(app: Context, jid: String): JSONObject {
        val dao = WaUiDatabase.getInstance(app).waDao()
        val last = runCatching { dao.getLastPresenceWatchLog(jid) }.getOrNull()
        val dayAgo = System.currentTimeMillis() - 24 * 3600_000L
        val events = runCatching { dao.getPresenceWatchLogs(jid, dayAgo, System.currentTimeMillis(), 5000) }.getOrDefault(emptyList())
        val onlineSec = onlineSeconds(events, System.currentTimeMillis())
        return JSONObject()
            .put("phone", "+" + jid.substringBefore("@"))
            .put("jid", jid)
            .put("last_state", last?.state ?: "")
            .put("last_event_at", last?.eventAt ?: 0L)
            .put("currently_online", last?.state == "ONLINE")
            .put("online_seconds_24h", onlineSec)
            .put("events_24h", events.size)
    }

    private fun onlineSeconds(events: List<com.wa.beastclient.data.db.PresenceWatchLogEntity>, nowMs: Long): Long {
        var total = 0L
        var onlineStart = 0L
        events.forEach { e ->
            if (e.state == "ONLINE") {
                if (onlineStart == 0L) onlineStart = e.eventAt
            } else {
                if (onlineStart > 0L) {
                    total += (e.eventAt - onlineStart).coerceAtLeast(0L)
                    onlineStart = 0L
                }
            }
        }
        if (onlineStart > 0L) total += (nowMs - onlineStart).coerceAtLeast(0L)
        return total / 1000L
    }

    private fun presenceTimelineJson(
        jid: String,
        phone: String,
        events: List<com.wa.beastclient.data.db.PresenceWatchLogEntity>,
        nowMs: Long
    ): String {
        val arr = JSONArray()
        val spans = JSONArray()
        var onlineStart = 0L
        var lastSeen = 0L
        events.forEach { e ->
            arr.put(JSONObject().put("state", e.state).put("at", e.eventAt).put("last_seen_at", e.lastSeenAt))
            if (e.state == "ONLINE") {
                if (onlineStart == 0L) onlineStart = e.eventAt
            } else {
                if (e.lastSeenAt > 0L) lastSeen = e.lastSeenAt
                if (onlineStart > 0L) {
                    spans.put(JSONObject()
                        .put("state", "ONLINE")
                        .put("from", onlineStart)
                        .put("to", e.eventAt)
                        .put("duration_sec", ((e.eventAt - onlineStart).coerceAtLeast(0L)) / 1000L))
                    onlineStart = 0L
                }
            }
        }
        if (onlineStart > 0L) {
            spans.put(JSONObject()
                .put("state", "ONLINE")
                .put("from", onlineStart)
                .put("to", 0L)
                .put("duration_sec", ((nowMs - onlineStart).coerceAtLeast(0L)) / 1000L)
                .put("ongoing", true))
        }
        val last = events.lastOrNull()
        return JSONObject()
            .put("phone", "+$phone")
            .put("jid", jid)
            .put("events_count", events.size)
            .put("last_state", last?.state ?: "")
            .put("last_event_at", last?.eventAt ?: 0L)
            .put("last_seen_at", lastSeen)
            .put("currently_online", last?.state == "ONLINE")
            .put("online_seconds_total", onlineSeconds(events, nowMs))
            .put("spans", spans)
            .put("events", arr)
            .toString()
    }

    private fun queryParams(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        return query.split("&").mapNotNull { part ->
            val idx = part.indexOf('=')
            if (idx <= 0) null
            else URLDecoder.decode(part.substring(0, idx), "UTF-8") to URLDecoder.decode(part.substring(idx + 1), "UTF-8")
        }.toMap()
    }

    /**
     * Normalizes a phone to E.164 digits (no +). Accepts any country's E.164 number
     * ("+92300…", "92300…", "0092300…"). Local numbers starting with 0 are only accepted
     * when an optional country code is configured; otherwise they are rejected (strict E.164).
     */
    fun normalizePhone(app: Context, raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        var d = raw.filter { it.isDigit() }
        if (d.isEmpty()) return null
        if (d.startsWith("00")) d = d.substring(2)
        val cc = StealthMatrixManager.config.value.intel.countryCode.filter { it.isDigit() }
        if (d.startsWith("0")) {
            if (cc.isBlank()) return null
            d = cc + d.substring(1)
        }
        if (d.length < 7 || d.length > 15) return null
        return d
    }

    private fun parseFields(raw: String): String {
        val allowed = setOf("exists", "about", "avatar", "business", "devices", "groups")
        val parts = raw.split(",").map { it.trim().lowercase() }.filter { it in allowed }.distinct()
        return if (parts.isEmpty()) DEFAULT_FIELDS else parts.joinToString(",")
    }

    private fun fieldsNeedUserInfo(fields: String): Boolean =
        fields.split(",").any { it == "about" || it == "devices" || it == "business" }

    private fun fieldsNeedAvatar(fields: String): Boolean = fields.split(",").contains("avatar")
    private fun fieldsNeedBusiness(fields: String): Boolean = fields.split(",").contains("business")
    private fun fieldsNeedGroups(fields: String): Boolean = fields.split(",").contains("groups")

    private fun estimateEtaSeconds(app: Context, pending: Int, fields: String): Long {
        if (pending <= 0) return 0
        val cfg = StealthMatrixManager.config.value
        val usyncGap = cfg.intel.usyncGapSec.toLong()
        val batches = (pending + BATCH_SIZE - 1) / BATCH_SIZE
        val usyncPerBatch = if (fieldsNeedUserInfo(fields)) 2 else 1
        val usyncSec = batches * usyncPerBatch * usyncGap
        val avatarSec = if (fieldsNeedAvatar(fields)) (pending * cfg.intel.avatarGapMs / 1000L) / 2 else 0
        return usyncSec + avatarSec
    }

    private suspend fun freshCache(app: Context, phone: String): JSONObject? {
        val row = runCatching { WaUiDatabase.getInstance(app).waDao().getLookupCache(phone) }.getOrNull() ?: return null
        if (System.currentTimeMillis() - row.updatedAt > CACHE_TTL_MS) return null
        return runCatching { JSONObject(row.json) }.getOrNull()
    }

    private suspend fun createJob(app: Context, phones: List<String>, fields: String, force: Boolean, priority: Int): String {
        val dao = WaUiDatabase.getInstance(app).waDao()
        val id = UUID.randomUUID().toString().take(8)
        val now = System.currentTimeMillis()
        val f = if (force) "$fields,force" else fields
        dao.upsertIntelJob(IntelJobEntity(id = id, status = "queued", total = phones.size, fields = f, priority = priority, createdAt = now, updatedAt = now))
        dao.insertIntelJobItems(phones.map { IntelJobItemEntity(jobId = id, phone = it, status = "pending") })
        ensureWorker()
        return id
    }

    private fun ensureWorker() {
        if (workerJob?.isActive == true) return
        workerJob = scope.launch { workerLoop() }
    }

    private suspend fun workerLoop() {
        val app = appCtx ?: return
        val dao = WaUiDatabase.getInstance(app).waDao()
        while (currentCoroutineContext().isActive) {
            val jobs = runCatching { dao.getActiveIntelJobs() }.getOrDefault(emptyList())
            if (jobs.isEmpty()) {
                delay(1000)
                continue
            }
            val job = jobs.first()
            val batch = runCatching { dao.getPendingIntelItems(job.id, BATCH_SIZE) }.getOrDefault(emptyList())
            if (batch.isEmpty()) {
                val pending = dao.countPendingIntelItems(job.id)
                if (pending == 0) {
                    val done = dao.countDoneIntelItems(job.id)
                    val failed = dao.countErrorIntelItems(job.id)
                    dao.upsertIntelJob(job.copy(status = "done", done = done, failed = failed, updatedAt = System.currentTimeMillis()))
                }
                continue
            }
            activeCount.set(batch.size)
            try {
                processBatch(app, job, batch)
            } catch (t: Throwable) {
                lastError = t.message.orEmpty().take(200)
                AppLogManager.log("ERROR", TAG, "batch failed: ${t.message}")
                delay(2000)
            } finally {
                activeCount.set(0)
            }
            val done = runCatching { dao.countDoneIntelItems(job.id) }.getOrDefault(0)
            val failed = runCatching { dao.countErrorIntelItems(job.id) }.getOrDefault(0)
            val pending = runCatching { dao.countPendingIntelItems(job.id) }.getOrDefault(0)
            val status = if (pending == 0) "done" else "running"
            runCatching { dao.upsertIntelJob(job.copy(status = status, done = done, failed = failed, updatedAt = System.currentTimeMillis())) }
        }
    }

    private fun isRateLimitError(msg: String): Boolean {
        val m = msg.lowercase()
        return m.contains("429") || m.contains("463") || m.contains("rate") || m.contains("too many") ||
            m.contains("flood") || m.contains("throttl") || m.contains("wait 30s") || m.contains("please wait") ||
            m.contains("resource-limit") || m.contains("419")
    }

    private fun avatarWindowCount(): Int {
        val cutoff = System.currentTimeMillis() - 3600_000L
        synchronized(avatarFetchTimesMs) {
            while (avatarFetchTimesMs.isNotEmpty() && avatarFetchTimesMs.first() < cutoff) {
                avatarFetchTimesMs.removeFirst()
            }
            return avatarFetchTimesMs.size
        }
    }

    private fun recordAvatarFetch() {
        synchronized(avatarFetchTimesMs) { avatarFetchTimesMs.addLast(System.currentTimeMillis()) }
    }

    private fun avatarBudgetLeft(cfg: IntelApiConfig): Int = cfg.avatarPerHour - avatarWindowCount()

    private suspend fun paceUsync() {
        val gap = StealthMatrixManager.config.value.intel.usyncGapSec * 1000L + extraGapMs
        val since = SystemClock.elapsedRealtime() - lastUsyncAtMs
        if (lastUsyncAtMs > 0 && since < gap) delay(gap - since)
        lastUsyncAtMs = SystemClock.elapsedRealtime()
    }

    /** Returns false when the avatar lane is frozen or the hourly cap is exhausted. */
    private suspend fun paceAvatar(): Boolean {
        val cfg = StealthMatrixManager.config.value.intel
        if (avatarBudgetLeft(cfg) <= 0) return false
        val nowMs = System.currentTimeMillis()
        if (avatarFreezeUntilMs > nowMs) {
            delay((avatarFreezeUntilMs - nowMs).coerceAtMost(60_000L))
            if (avatarFreezeUntilMs > System.currentTimeMillis()) return false
        }
        val gap = cfg.avatarGapMs.toLong() + extraGapMs / 4
        val since = SystemClock.elapsedRealtime() - lastAvatarAtMs
        if (lastAvatarAtMs > 0 && since < gap) delay(gap - since)
        lastAvatarAtMs = SystemClock.elapsedRealtime()
        recordAvatarFetch()
        return true
    }

    private suspend fun paceBusiness() {
        val gap = StealthMatrixManager.config.value.intel.businessGapMs.toLong() + extraGapMs / 4
        val since = SystemClock.elapsedRealtime() - lastBusinessAtMs
        if (lastBusinessAtMs > 0 && since < gap) delay(gap - since)
        lastBusinessAtMs = SystemClock.elapsedRealtime()
    }

    private fun bumpBackoff() {
        extraGapMs = if (extraGapMs <= 0) 15_000L else (extraGapMs * 2).coerceAtMost(MAX_BACKOFF_MS)
    }

    private fun decayBackoff() {
        if (extraGapMs > 0) extraGapMs = (extraGapMs / 2).coerceAtLeast(0L)
    }

    private suspend fun processBatch(app: Context, job: IntelJobEntity, batch: List<IntelJobItemEntity>) {
        val dao = WaUiDatabase.getInstance(app).waDao()
        val fields = job.fields
        val force = fields.split(",").contains("force")
        val now = System.currentTimeMillis()
        val cfg = StealthMatrixManager.config.value
        val maxAttempts = cfg.intel.maxAttempts

        // 1) cache hits first (no WhatsApp traffic)
        val toQuery = ArrayList<IntelJobItemEntity>()
        batch.forEach { item ->
            val cached = if (force) null else freshCache(app, item.phone)
            if (cached != null) {
                runCatching { dao.completeIntelPhoneAcrossJobs(item.phone, cached.toString(), now) }
            } else {
                toQuery.add(item)
            }
        }
        if (toQuery.isEmpty()) return

        if (!runCatching { Whatsbridge.isConnected() }.getOrDefault(false)) {
            delay(3000)
            return
        }

        // 2) verify batch (usync, <=25)
        paceUsync()
        val verifyJson = runCatching { Whatsbridge.verifyNumbersOnWhatsApp(toQuery.joinToString(",") { it.phone }) }
            .getOrElse { e ->
                val msg = e.message.orEmpty()
                lastError = msg.take(200)
                if (isRateLimitError(msg)) {
                    bumpBackoff()
                    AppLogManager.log("WARN", TAG, "verify rate-limited: $msg — backoff=${extraGapMs}ms")
                    return
                }
                toQuery.forEach { item ->
                    val attempts = item.attempts + 1
                    if (attempts >= maxAttempts) dao.updateIntelItem(job.id, item.phone, "error", msg.take(200), attempts, now)
                    else dao.updateIntelItem(job.id, item.phone, "pending", "", attempts, now)
                }
                return
            }
        decayBackoff()
        val verifyArr = runCatching { JSONArray(verifyJson) }.getOrNull() ?: JSONArray()
        val byQuery = HashMap<String, JSONObject>()
        for (i in 0 until verifyArr.length()) {
            val o = verifyArr.optJSONObject(i) ?: continue
            byQuery[o.optString("query")] = o
        }

        // 3) build base records
        val records = LinkedHashMap<String, JSONObject>()
        val registeredJids = ArrayList<String>()
        toQuery.forEach { item ->
            val rec = JSONObject()
            rec.put("phone", "+${item.phone}")
            rec.put("e164", "+${item.phone}")
            rec.put("queried_at", now)
            val v = byQuery[item.phone]
            if (v == null) {
                rec.put("exists", false)
                rec.put("error", "no verify result")
            } else {
                val exists = v.optBoolean("isIn", false)
                rec.put("exists", exists)
                rec.put("jid", v.optString("jid"))
                rec.put("lid", v.optString("lid"))
                rec.put("business_name", v.optString("businessName"))
                if (exists) registeredJids.add(v.optString("jid"))
            }
            records[item.phone] = rec
        }

        // 4) batched user info (about / pictureId / isBusiness / verifiedName / devices / username)
        if (fieldsNeedUserInfo(fields) && registeredJids.isNotEmpty()) {
            paceUsync()
            var uiErr: Throwable? = null
            val uiJson = runCatching { Whatsbridge.getUserInfoJson(registeredJids.joinToString(",")) }
                .onFailure { uiErr = it }
                .getOrNull()
            if (uiJson == null) {
                val msg = uiErr?.message.orEmpty()
                lastError = msg.take(200)
                if (isRateLimitError(msg)) {
                    bumpBackoff()
                    AppLogManager.log("WARN", TAG, "user-info rate-limited: $msg — backoff=${extraGapMs}ms (batch stays pending)")
                    return
                }
            } else {
                val uiArr = runCatching { JSONArray(uiJson) }.getOrNull() ?: JSONArray()
                val byJid = HashMap<String, JSONObject>()
                for (i in 0 until uiArr.length()) {
                    val o = uiArr.optJSONObject(i) ?: continue
                    byJid[o.optString("jid")] = o
                }
                records.forEach { (_, rec) ->
                    val jid = rec.optString("jid")
                    val ui = byJid[jid] ?: return@forEach
                    rec.put("about", ui.optString("status"))
                    rec.put("picture_id", ui.optString("pictureId"))
                    rec.put("is_business", ui.optBoolean("isBusiness"))
                    rec.put("verified_name", ui.optString("verifiedName"))
                    rec.put("devices", ui.optJSONArray("devices") ?: JSONArray())
                    rec.put("username", ui.optString("username"))
                }
            }
        }

        // 5) avatar fetch per registered number: skip unchanged picture_id, respect freeze + hourly cap
        if (fieldsNeedAvatar(fields)) {
            records.forEach { (phone, rec) ->
                if (!rec.optBoolean("exists")) return@forEach
                val jid = rec.optString("jid")
                val pictureId = rec.optString("picture_id")
                if (pictureId.isBlank()) {
                    rec.put("avatar_status", "no_picture_id")
                    return@forEach
                }
                // Same picture_id already archived on disk? Reuse it — no WhatsApp IQ needed.
                val prevRow = runCatching { dao.getLookupCache(phone) }.getOrNull()
                val prevRec = prevRow?.json?.let { runCatching { JSONObject(it) }.getOrNull() }
                if (prevRec != null && prevRec.optString("picture_id") == pictureId && prevRec.optString("avatar_sha256").isNotBlank()) {
                    val avPath = prevRec.optString("avatar_path")
                    if (avPath.isNotBlank() && File(avPath).exists()) {
                        rec.put("avatar_path", avPath)
                        rec.put("avatar_sha256", prevRec.optString("avatar_sha256"))
                        rec.put("avatar_versions", prevRec.optInt("avatar_versions", 1))
                        rec.put("avatar_status", "unchanged")
                        return@forEach
                    }
                }
                val nowMs = System.currentTimeMillis()
                if (avatarFreezeUntilMs > nowMs) {
                    rec.put("avatar_status", "rate_limited")
                    rec.put("avatar_deferred", true)
                    return@forEach
                }
                if (avatarBudgetLeft(cfg.intel) <= 0) {
                    rec.put("avatar_status", "hour_cap")
                    rec.put("avatar_deferred", true)
                    return@forEach
                }
                if (!paceAvatar()) {
                    val status = if (avatarBudgetLeft(cfg.intel) <= 0) "hour_cap" else "rate_limited"
                    rec.put("avatar_status", status)
                    rec.put("avatar_deferred", true)
                    return@forEach
                }
                var avErr: Throwable? = null
                val fetched = runCatching { Whatsbridge.fetchFullProfilePicture(jid) }
                    .onFailure { avErr = it }
                    .getOrNull()
                    .orEmpty()
                if (avErr != null) {
                    val msg = avErr.message.orEmpty()
                    lastError = msg.take(200)
                    if (isRateLimitError(msg)) {
                        bumpBackoff()
                        avatarFreezeUntilMs = System.currentTimeMillis() + extraGapMs.coerceAtLeast(5 * 60_000L)
                        AppLogManager.log("WARN", TAG, "avatar rate-limited: $msg — freeze ${extraGapMs}ms, backoff=${extraGapMs}ms")
                        rec.put("avatar_status", "rate_limited")
                        rec.put("avatar_deferred", true)
                    } else {
                        rec.put("avatar_status", "error:" + msg.take(80))
                    }
                    return@forEach
                }
                if (fetched.isNotBlank()) {
                    val name = runCatching { dao.getChat(jid)?.name?.takeIf { it.isNotBlank() } }.getOrNull()
                        ?: rec.optString("verified_name").takeIf { it.isNotBlank() }
                        ?: "+$phone"
                    val file = runCatching {
                        EagerMediaVault.archiveAvatarWithMeta(
                            context = app,
                            sourcePath = fetched,
                            jid = jid,
                            displayName = name,
                            timestampMs = System.currentTimeMillis(),
                            allowLowRes = false,
                            source = EagerMediaVault.AvatarCaptureSource.FETCH,
                            pn = phone,
                            lid = rec.optString("lid"),
                            pushname = "",
                            aboutText = rec.optString("about"),
                            groups = ""
                        )
                    }.getOrNull()
                    if (file != null) {
                        rec.put("avatar_path", file.absolutePath)
                        rec.put("avatar_sha256", runCatching { EagerMediaVault.computeSha256(file) }.getOrDefault(""))
                        rec.put("avatar_versions", runCatching { dao.getVaultAvatarsForJid(jid).size }.getOrDefault(1))
                        rec.put("avatar_status", "fetched")
                    } else {
                        rec.put("avatar_status", "archive_failed")
                    }
                } else {
                    rec.put("avatar_status", "empty")
                }
            }
        }

        // 6) business profile only for business accounts (rate-limit aware)
        if (fieldsNeedBusiness(fields)) {
            records.forEach { (_, rec) ->
                if (!rec.optBoolean("exists") || !rec.optBoolean("is_business")) return@forEach
                val jid = rec.optString("jid")
                val nowMs = System.currentTimeMillis()
                if (businessFreezeUntilMs > nowMs) {
                    rec.put("business_status", "rate_limited")
                    return@forEach
                }
                paceBusiness()
                var bpErr: Throwable? = null
                val bp = runCatching { Whatsbridge.getBusinessProfileJson(jid) }.onFailure { bpErr = it }.getOrNull()
                if (bpErr != null) {
                    val msg = bpErr.message.orEmpty()
                    if (isRateLimitError(msg)) {
                        bumpBackoff()
                        businessFreezeUntilMs = System.currentTimeMillis() + extraGapMs.coerceAtLeast(5 * 60_000L)
                        rec.put("business_status", "rate_limited")
                    } else {
                        rec.put("business_status", "error:" + msg.take(80))
                    }
                    return@forEach
                }
                if (!bp.isNullOrBlank() && bp != "null") {
                    rec.put("business", runCatching { JSONObject(bp) }.getOrNull() ?: JSONObject())
                    rec.put("business_status", "ok")
                }
            }
        }

        // 7) groups from local DB (free)
        if (fieldsNeedGroups(fields)) {
            records.forEach { (_, rec) ->
                if (!rec.optBoolean("exists")) return@forEach
                val jid = rec.optString("jid")
                val groups = runCatching {
                    dao.getGroupJidsForMember(jid).mapNotNull { g ->
                        dao.getChat(g)?.name?.takeIf { it.isNotBlank() } ?: g.substringBefore("@")
                    }
                }.getOrDefault(emptyList())
                rec.put("groups", JSONArray(groups))
            }
        }

        // 8) persist: deferred-avatar records are NOT cached and only complete this job; full records
        //    are cached (6 h) and complete the phone across every active job (multi-user dedupe)
        records.forEach { (phone, rec) ->
            runCatching {
                val nowMs = System.currentTimeMillis()
                val deferred = rec.optBoolean("avatar_deferred", false)
                if (!deferred) {
                    dao.upsertLookupCache(LookupCacheEntity(phone = phone, json = rec.toString(), updatedAt = nowMs))
                    dao.completeIntelPhoneAcrossJobs(phone, rec.toString(), nowMs)
                } else {
                    dao.updateIntelItem(job.id, phone, "done", rec.toString(), 0, nowMs)
                }
            }
        }
    }
}
