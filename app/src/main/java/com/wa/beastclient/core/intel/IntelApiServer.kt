package com.wa.beastclient.core.intel

import android.content.Context
import android.os.SystemClock
import com.wa.beastclient.core.logging.AppLogManager
import com.wa.beastclient.data.db.LookupCacheEntity
import com.wa.beastclient.data.db.WaUiDatabase
import com.wa.beastclient.data.media.EagerMediaVault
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
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Localhost HTTP API for number intelligence lookups (single + bulk queue).
 *
 * Endpoints (all require X-API-Key or Authorization: Bearer <key> when a key is configured):
 *   GET  /v1/health
 *   GET  /v1/lookup?phone=+92300...&force=1
 *   POST /v1/lookup            {"phones": ["+92300...", "0300..."]}
 *   GET  /v1/job/{id}
 *   GET  /v1/cache?phone=+92300...
 *
 * WhatsApp rate limits honoured: <=25 numbers per verify batch, >=30 s between batches,
 * 1.2 s between per-number enrichment calls, 6 h result cache.
 */
object IntelApiServer {
    private const val TAG = "IntelApi"
    private const val PORT_DEFAULT = 8088
    private const val CACHE_TTL_MS = 6 * 60 * 60 * 1000L
    private const val BATCH_SIZE = 25
    private const val BATCH_GAP_MS = 30_000L
    private const val ENRICH_GAP_MS = 1_200L
    private const val SINGLE_WAIT_MS = 45_000L

    private var appCtx: Context? = null
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queue = ArrayDeque<String>()
    private val queueLock = Any()
    private var workerJob: Job? = null
    private val jobs = ConcurrentHashMap<String, JobState>()
    private var lastBatchAtMs = 0L
    private val activeCount = AtomicInteger(0)

    data class JobState(
        val id: String,
        val phones: List<String>,
        var status: String = "queued",
        val createdAt: Long = System.currentTimeMillis()
    )

    fun start(context: Context) {
        val app = context.applicationContext
        appCtx = app
        if (serverSocket != null) return
        val port = StealthMatrixManager.config.value.intelApiPort.takeIf { it in 1024..65535 } ?: PORT_DEFAULT
        runCatching {
            val ss = ServerSocket()
            ss.reuseAddress = true
            ss.bind(InetSocketAddress("127.0.0.1", port))
            serverSocket = ss
            acceptJob = scope.launch { acceptLoop(app, ss) }
            AppLogManager.log("INFO", TAG, "API server listening on 127.0.0.1:$port")
        }.onFailure { AppLogManager.log("ERROR", TAG, "API server start failed: ${it.message}") }
    }

    fun stop() {
        runCatching { acceptJob?.cancel() }
        runCatching { serverSocket?.close() }
        serverSocket = null
        acceptJob = null
        synchronized(queueLock) { queue.clear() }
        workerJob?.cancel()
        workerJob = null
    }

    fun isRunning(): Boolean = serverSocket != null

    fun queueDepth(): Int = synchronized(queueLock) { queue.size }

    fun activeCount(): Int = activeCount.get()

    private suspend fun acceptLoop(app: Context, ss: ServerSocket) {
        while (currentCoroutineContext().isActive) {
            val socket = runCatching { ss.accept() }.getOrNull() ?: break
            scope.launch { runCatching { handleConnection(app, socket) } }
        }
    }

    private suspend fun handleConnection(app: Context, socket: Socket) {
        socket.use { s ->
            s.soTimeout = 15_000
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
                val buf = CharArray(contentLength.coerceAtMost(1_000_000))
                var read = 0
                while (read < buf.size) {
                    val r = reader.read(buf, read, buf.size - read)
                    if (r < 0) break
                    read += r
                }
                String(buf, 0, read)
            } else ""
            val (status, json) = route(app, method, target, headers, body)
            respond(s.getOutputStream(), status, json)
        }
    }

    private fun respond(out: OutputStream, status: Int, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val reason = when (status) {
            200 -> "OK"; 202 -> "Accepted"; 400 -> "Bad Request"; 401 -> "Unauthorized"
            404 -> "Not Found"; 405 -> "Method Not Allowed"; 429 -> "Too Many Requests"
            500 -> "Internal Server Error"; else -> "OK"
        }
        val head = "HTTP/1.1 $status $reason\r\nContent-Type: application/json; charset=utf-8\r\n" +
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
    ): Pair<Int, String> {
        val path = target.substringBefore("?")
        val query = target.substringAfter("?", "")
        val cfg = StealthMatrixManager.config.value
        val key = cfg.intelApiKey
        val provided = headers["x-api-key"] ?: headers["authorization"]?.removePrefix("Bearer ")?.trim()
        if (key.isNotBlank() && provided != key) {
            return 401 to JSONObject().put("error", "unauthorized").toString()
        }
        return when {
            path == "/v1/health" && method == "GET" -> 200 to JSONObject()
                .put("ok", true)
                .put("connected", runCatching { Whatsbridge.isConnected() }.getOrDefault(false))
                .put("queue", queueDepth())
                .put("active", activeCount())
                .put("jobs", jobs.size)
                .put("tunnel", TunnelManager.isRunning())
                .toString()

            path == "/v1/lookup" && method == "GET" -> {
                val params = queryParams(query)
                val phone = params["phone"] ?: return 400 to JSONObject().put("error", "phone required").toString()
                val force = params["force"] == "1"
                val norm = normalizePhone(app, phone) ?: return 400 to JSONObject().put("error", "invalid phone").toString()
                val cached = freshCache(app, norm)
                if (cached != null && !force) return 200 to cached.toString()
                enqueue(listOf(norm))
                val deadline = SystemClock.elapsedRealtime() + SINGLE_WAIT_MS
                while (SystemClock.elapsedRealtime() < deadline) {
                    delay(500)
                    val row = freshCache(app, norm)
                    if (row != null) return 200 to row.toString()
                }
                202 to JSONObject().put("status", "queued").put("phone", "+$norm").toString()
            }

            path == "/v1/lookup" && method == "POST" -> {
                val arr = runCatching { JSONObject(body).optJSONArray("phones") }.getOrNull()
                    ?: return 400 to JSONObject().put("error", "body must be {\"phones\":[...]}").toString()
                val phones = (0 until arr.length()).mapNotNull { normalizePhone(app, arr.optString(it)) }.distinct()
                if (phones.isEmpty()) return 400 to JSONObject().put("error", "no valid phones").toString()
                val job = JobState(id = UUID.randomUUID().toString().take(8), phones = phones)
                jobs[job.id] = job
                enqueue(phones)
                202 to JSONObject().put("job_id", job.id).put("count", phones.size).toString()
            }

            path.startsWith("/v1/job/") && method == "GET" -> {
                val id = path.removePrefix("/v1/job/")
                val job = jobs[id] ?: return 404 to JSONObject().put("error", "job not found").toString()
                val arr = JSONArray()
                var done = 0
                job.phones.forEach { p ->
                    val row = runCatching { WaUiDatabase.getInstance(app).waDao().getLookupCache(p) }.getOrNull()
                    if (row != null && row.updatedAt >= job.createdAt) {
                        done++
                        arr.put(runCatching { JSONObject(row.json) }.getOrNull() ?: JSONObject().put("phone", "+$p"))
                    } else {
                        arr.put(JSONObject().put("phone", "+$p").put("status", "pending"))
                    }
                }
                if (done >= job.phones.size) job.status = "done" else if (done > 0) job.status = "running"
                JSONObject()
                    .put("job_id", job.id)
                    .put("status", job.status)
                    .put("total", job.phones.size)
                    .put("done", done)
                    .put("results", arr)
                    .toString().let { 200 to it }
            }

            path == "/v1/cache" && method == "GET" -> {
                val phone = queryParams(query)["phone"] ?: return 400 to JSONObject().put("error", "phone required").toString()
                val norm = normalizePhone(app, phone) ?: return 400 to JSONObject().put("error", "invalid phone").toString()
                val row = WaUiDatabase.getInstance(app).waDao().getLookupCache(norm)
                if (row == null) 404 to JSONObject().put("error", "not cached").toString()
                else 200 to row.json
            }

            else -> 404 to JSONObject().put("error", "not found").toString()
        }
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
        val cc = StealthMatrixManager.config.value.intelCountryCode.filter { it.isDigit() }
        if (d.startsWith("0")) {
            if (cc.isBlank()) return null
            d = cc + d.substring(1)
        }
        if (d.length < 7 || d.length > 15) return null
        return d
    }

    private suspend fun freshCache(app: Context, phone: String): JSONObject? {
        val row = runCatching { WaUiDatabase.getInstance(app).waDao().getLookupCache(phone) }.getOrNull() ?: return null
        if (System.currentTimeMillis() - row.updatedAt > CACHE_TTL_MS) return null
        return runCatching { JSONObject(row.json) }.getOrNull()
    }

    private fun enqueue(phones: List<String>) {
        synchronized(queueLock) { queue.addAll(phones) }
        ensureWorker()
    }

    private fun ensureWorker() {
        if (workerJob?.isActive == true) return
        workerJob = scope.launch { workerLoop() }
    }

    private suspend fun workerLoop() {
        while (currentCoroutineContext().isActive) {
            val batch = synchronized(queueLock) {
                val b = ArrayList<String>()
                while (queue.isNotEmpty() && b.size < BATCH_SIZE) b.add(queue.removeFirst())
                b
            }
            if (batch.isEmpty()) {
                delay(500)
                continue
            }
            activeCount.set(batch.size)
            try {
                processBatch(batch)
            } catch (t: Throwable) {
                AppLogManager.log("ERROR", TAG, "batch failed: ${t.message}")
            } finally {
                activeCount.set(0)
            }
            val since = SystemClock.elapsedRealtime() - lastBatchAtMs
            if (since < BATCH_GAP_MS) delay(BATCH_GAP_MS - since)
        }
    }

    private suspend fun processBatch(batch: List<String>) {
        if (!runCatching { Whatsbridge.isConnected() }.getOrDefault(false)) {
            synchronized(queueLock) { batch.asReversed().forEach { queue.addFirst(it) } }
            delay(3000)
            return
        }
        val app = appCtx ?: return
        val dao = WaUiDatabase.getInstance(app).waDao()
        lastBatchAtMs = SystemClock.elapsedRealtime()
        val verifyJson = runCatching { Whatsbridge.verifyNumbersOnWhatsApp(batch.joinToString(",")) }.getOrNull() ?: "[]"
        val verifyArr = runCatching { JSONArray(verifyJson) }.getOrNull() ?: JSONArray()
        val byQuery = HashMap<String, JSONObject>()
        for (i in 0 until verifyArr.length()) {
            val o = verifyArr.optJSONObject(i) ?: continue
            byQuery[o.optString("query")] = o
        }
        batch.forEach { phone ->
            val rec = JSONObject()
            rec.put("phone", "+$phone")
            rec.put("e164", "+$phone")
            rec.put("queried_at", System.currentTimeMillis())
            val v = byQuery[phone]
            if (v == null) {
                rec.put("exists", false)
                rec.put("error", "no verify result")
            } else {
                val exists = v.optBoolean("isIn", false)
                rec.put("exists", exists)
                rec.put("jid", v.optString("jid"))
                rec.put("lid", v.optString("lid"))
                rec.put("business_name", v.optString("businessName"))
                if (exists) {
                    val jid = v.optString("jid")
                    val ui = runCatching { JSONArray(Whatsbridge.getUserInfoJson(jid)).optJSONObject(0) }.getOrNull()
                    if (ui != null) {
                        rec.put("about", ui.optString("status"))
                        rec.put("picture_id", ui.optString("pictureId"))
                        rec.put("is_business", ui.optBoolean("isBusiness"))
                        rec.put("verified_name", ui.optString("verifiedName"))
                        rec.put("devices", ui.optJSONArray("devices") ?: JSONArray())
                        rec.put("username", ui.optString("username"))
                    }
                    delay(ENRICH_GAP_MS)
                    val fetched = runCatching { Whatsbridge.fetchFullProfilePicture(jid) }.getOrDefault("")
                    if (fetched.isNotBlank()) {
                        val name = runCatching { dao.getChat(jid)?.name?.takeIf { it.isNotBlank() } }.getOrNull()
                            ?: ui?.optString("verifiedName")?.takeIf { it.isNotBlank() }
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
                                lid = v.optString("lid"),
                                pushname = "",
                                aboutText = ui?.optString("status").orEmpty(),
                                groups = ""
                            )
                        }.getOrNull()
                        if (file != null) {
                            rec.put("avatar_path", file.absolutePath)
                            rec.put("avatar_sha256", runCatching { EagerMediaVault.computeSha256(file) }.getOrDefault(""))
                            val versions = runCatching { dao.getVaultAvatarsForJid(jid).size }.getOrDefault(1)
                            rec.put("avatar_versions", versions)
                        }
                    }
                    delay(ENRICH_GAP_MS)
                    val bp = runCatching { Whatsbridge.getBusinessProfileJson(jid) }.getOrNull()
                    if (!bp.isNullOrBlank() && bp != "null") {
                        rec.put("business", runCatching { JSONObject(bp) }.getOrNull() ?: JSONObject())
                    }
                    val groups = runCatching {
                        dao.getGroupJidsForMember(jid).mapNotNull { g ->
                            dao.getChat(g)?.name?.takeIf { it.isNotBlank() } ?: g.substringBefore("@")
                        }
                    }.getOrDefault(emptyList())
                    rec.put("groups", JSONArray(groups))
                }
            }
            runCatching {
                dao.upsertLookupCache(LookupCacheEntity(phone = phone, json = rec.toString(), updatedAt = System.currentTimeMillis()))
            }
        }
    }
}
