package com.wa.beastclient.core.intel

import android.content.Context
import com.wa.beastclient.core.logging.AppLogManager
import com.wa.beastclient.domain.stealth.StealthMatrixManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress

/**
 * Runs the bundled cloudflared (arm64) as a Cloudflare named-tunnel connector.
 *
 * Android quirks handled here (see the cloudflared-on-Android guide):
 *  - binary lives in jniLibs as libcloudflared.so and is executed from nativeLibraryDir
 *  - Go's DNS is broken on Android, so edge IPs are resolved from Java and passed via --edge
 *  - one --edge flag per address, --edge-ip-version 4, --no-autoupdate
 *  - token-based named tunnel: `tunnel run --token <token>`
 */
object TunnelManager {
    private const val TAG = "IntelTunnel"
    private var process: Process? = null
    private var job: Job? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun isRunning(): Boolean = runCatching { process?.isAlive == true }.getOrDefault(false)

    fun start(context: Context) {
        val app = context.applicationContext
        val token = StealthMatrixManager.config.value.intel.tunnelToken.trim()
        if (token.isBlank()) {
            AppLogManager.log("WARN", TAG, "tunnel token empty — skipping tunnel start")
            return
        }
        if (job?.isActive == true) return
        job = scope.launch {
            while (currentCoroutineContext().isActive) {
                val bin = File(app.applicationInfo.nativeLibraryDir, "libcloudflared.so")
                if (!bin.exists()) {
                    AppLogManager.log("ERROR", TAG, "cloudflared binary missing (arm64-v8a only)")
                    return@launch
                }
                val edges = resolveEdges()
                val cmd = mutableListOf(bin.absolutePath, "tunnel", "--no-autoupdate", "--edge-ip-version", "4")
                edges.forEach { cmd.addAll(listOf("--edge", it)) }
                cmd.addAll(listOf("run", "--token", token))
                val p = runCatching {
                    ProcessBuilder(cmd).directory(app.cacheDir).redirectErrorStream(true).start()
                }.getOrNull()
                if (p == null) {
                    AppLogManager.log("ERROR", TAG, "cloudflared failed to start")
                    delay(15_000)
                    continue
                }
                process = p
                AppLogManager.log("INFO", TAG, "cloudflared started edges=${edges.joinToString(",")}")
                runCatching {
                    p.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            if (line.isNotBlank()) AppLogManager.log("INFO", TAG, line.take(300))
                        }
                    }
                }
                val code = runCatching { p.waitFor() }.getOrDefault(-1)
                AppLogManager.log("WARN", TAG, "cloudflared exited code=$code — restarting in 5s")
                process = null
                delay(5_000)
            }
        }
    }

    fun stop() {
        runCatching { job?.cancel() }
        job = null
        runCatching { process?.destroy() }
        process = null
    }

    private fun resolveEdges(): List<String> {
        val out = LinkedHashSet<String>()
        for (host in listOf("region1.v2.argotunnel.com", "region2.v2.argotunnel.com")) {
            runCatching {
                InetAddress.getAllByName(host)
                    .filterIsInstance<Inet4Address>()
                    .forEach { out.add("${it.hostAddress}:7844") }
            }
        }
        return out.take(4).toList()
    }
}
