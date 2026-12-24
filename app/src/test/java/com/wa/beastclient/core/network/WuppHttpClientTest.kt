package com.wa.beastclient.core.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class WuppHttpClientTest {

    @Test
    fun derivedClientsShareConnectionPoolAndDispatcher() {
        val base = WuppHttpClient.shared
        val derived = listOf(
            WuppHttpClient.nativeBridgeClient,
            WuppHttpClient.linkPreviewClient,
            WuppHttpClient.versionManifestClient
        )
        for (client in derived) {
            assertSame(base.connectionPool, client.connectionPool)
            assertSame(base.dispatcher, client.dispatcher)
        }
    }

    @Test
    fun redirectPoliciesMatchCallerContracts() {
        assertEquals(false, WuppHttpClient.nativeBridgeClient.followRedirects)
        assertEquals(false, WuppHttpClient.nativeBridgeClient.followSslRedirects)
        assertEquals(false, WuppHttpClient.linkPreviewClient.followRedirects)
        assertEquals(true, WuppHttpClient.versionManifestClient.followRedirects)
    }

    @Test
    fun encodeNativeHttpErrorPreservesTimeoutAndGenericWireFraming() {
        val timeout = WuppHttpClient.encodeNativeHttpError(isTimeout = true, message = "timed out")
        assertEquals(0xFF.toByte(), timeout[0])
        assertEquals(0xFF.toByte(), timeout[1])
        assertEquals("timed out", String(timeout, 2, timeout.size - 2, Charsets.UTF_8))

        val err = WuppHttpClient.encodeNativeHttpError(isTimeout = false, message = "io fail")
        assertEquals(0x00.toByte(), err[0])
        assertEquals(0x00.toByte(), err[1])
        assertEquals("io fail", String(err, 2, err.size - 2, Charsets.UTF_8))
    }

    @Test
    fun parseHeadersJsonSkipsBlankInput() {
        assertTrue(WuppHttpClient.parseHeadersJson("").isEmpty())
        assertTrue(WuppHttpClient.parseHeadersJson("   ").isEmpty())
    }
}
