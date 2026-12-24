package com.wa.beastclient.core.network

import okhttp3.OkHttpClient
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Shared OkHttp 5 client registry for Wupp.
 *
 * All derived clients are built with [OkHttpClient.newBuilder] so they share a single
 * connection pool, HTTP/2 multiplexing table, and thread dispatcher while keeping
 * per-caller timeouts and redirect policies isolated.
 */
object WuppHttpClient {

    val shared: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    /**
     * Used by `Whatsbridge.executeNativeHttp` for Android-mode media CDN and direct HTTP calls.
     * Redirects stay disabled so callers see exact status codes and headers.
     */
    val nativeBridgeClient: OkHttpClient by lazy {
        shared.newBuilder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .cache(null)
            .build()
    }

    /**
     * Used by `LinkPreviews` with manual redirect validation so non-HTTP(S) schemes are rejected.
     */
    val linkPreviewClient: OkHttpClient by lazy {
        shared.newBuilder()
            .connectTimeout(7, TimeUnit.SECONDS)
            .readTimeout(7, TimeUnit.SECONDS)
            .writeTimeout(7, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    /**
     * Used by `WaRealtimeService` for short-timeout version manifest checks.
     */
    val versionManifestClient: OkHttpClient by lazy {
        shared.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .writeTimeout(5, TimeUnit.SECONDS)
            .cache(null)
            .build()
    }

    internal fun parseHeadersJson(headersJson: String): List<Pair<String, String>> {
        if (headersJson.isBlank()) return emptyList()
        val obj = JSONObject(headersJson)
        val out = ArrayList<Pair<String, String>>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next().trim()
            val v = obj.optString(k, "").trim()
            if (k.isNotEmpty() && v.isNotEmpty()) {
                out.add(k to v)
            }
        }
        return out
    }

    internal fun encodeNativeHttpError(isTimeout: Boolean, message: String): ByteArray {
        val bytes = message.toByteArray(Charsets.UTF_8)
        return ByteArray(2 + bytes.size).also { arr ->
            val marker = if (isTimeout) 0xFF.toByte() else 0x00.toByte()
            arr[0] = marker
            arr[1] = marker
            System.arraycopy(bytes, 0, arr, 2, bytes.size)
        }
    }
}
