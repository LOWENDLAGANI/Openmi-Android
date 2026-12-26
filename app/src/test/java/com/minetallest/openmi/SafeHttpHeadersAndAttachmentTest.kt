package com.minetallest.openmi

import com.minetallest.openmi.data.ChatAttachmentStore
import com.minetallest.openmi.data.SafeHttpHeaders
import com.minetallest.openmi.data.safeHeader
import com.minetallest.openmi.data.safeHeaders
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SafeHttpHeadersAndAttachmentTest {

    @Test
    fun `SafeHttpHeaders constants match exact ASCII names and pass validation`() {
        val expected = mapOf(
            SafeHttpHeaders.ACCEPT to "Accept",
            SafeHttpHeaders.AUTHORIZATION to "Authorization",
            SafeHttpHeaders.CONTENT_TYPE to "Content-Type",
            SafeHttpHeaders.USER_AGENT to "User-Agent",
            SafeHttpHeaders.APIKEY to "apikey",
            SafeHttpHeaders.PREFER to "Prefer",
            SafeHttpHeaders.RETRY_AFTER to "Retry-After",
            SafeHttpHeaders.LOCATION to "Location",
            SafeHttpHeaders.MCP_SESSION_ID to "Mcp-Session-Id",
            SafeHttpHeaders.X_OPENMI_QUEUE_TICKET to "X-Openmi-Queue-Ticket",
            SafeHttpHeaders.X_OPENMI_ADMIN_PASSPHRASE to "X-Openmi-Admin-Passphrase",
        )
        for ((actual, want) in expected) {
            assertEquals(want, actual)
            assertTrue("Expected valid header name: $actual", SafeHttpHeaders.isValidHeaderName(actual))
        }
    }

    @Test
    fun `safeHeader skips invalid names like Kabul Et and sanitizes unsafe values`() {
        assertFalse(SafeHttpHeaders.isValidHeaderName("Kabul Et"))
        assertFalse(SafeHttpHeaders.isValidHeaderName(""))
        assertFalse(SafeHttpHeaders.isValidHeaderName("İzin"))
        assertFalse(SafeHttpHeaders.isValidHeaderName("Bad\r\nHeader"))

        val req = Request.Builder()
            .url("https://example.com/functions/v1/chat")
            .safeHeader("Kabul Et", "text/event-stream")
            .safeHeader("  ", "ignored")
            .safeHeader("İzin", "Bearer secret")
            .safeHeader(SafeHttpHeaders.ACCEPT, "text/event-stream\r\nInjected: 1")
            .safeHeaders(
                mapOf(
                    "Kabul Et" to "application/json",
                    "X-Custom-Header" to "ok-value",
                    "X-Unicode-Value" to "hello\u0000world Türkçe",
                ),
            )
            .build()

        assertNull(req.header("Kabul Et"))
        assertEquals("text/event-streamInjected: 1", req.header("Accept"))
        assertEquals("ok-value", req.header("X-Custom-Header"))
        assertEquals("helloworld Trke", req.header("X-Unicode-Value"))
    }

    @Test
    fun `ChatAttachmentStore uses 100 MB limit and never formats 0 B limit`() {
        assertEquals(100L * 1024L * 1024L, ChatAttachmentStore.MAX_FILE_BYTES)
        assertEquals("100.0 MB", ChatAttachmentStore.formatAttachmentLimit(ChatAttachmentStore.MAX_FILE_BYTES))
        assertEquals("100.0 MB", ChatAttachmentStore.formatAttachmentLimit(0L))
        assertEquals("100.0 MB", ChatAttachmentStore.formatAttachmentLimit(-5L))

        val errWithSize = ChatAttachmentStore.buildFileTooLargeError(
            displayName = "buddy-v3.0.0.apk",
            declaredSize = 120L * 1024L * 1024L,
            maxBytes = 0L,
        )
        assertEquals("buddy-v3.0.0.apk (120.0 MB) exceeds the 100.0 MB limit.", errWithSize)

        val errWithoutSize = ChatAttachmentStore.buildFileTooLargeError(
            displayName = "buddy-v3.0.0.apk",
            declaredSize = -1L,
            maxBytes = ChatAttachmentStore.MAX_FILE_BYTES,
        )
        assertEquals("buddy-v3.0.0.apk exceeds the 100.0 MB limit.", errWithoutSize)
    }

    @Test
    fun `ChatAttachmentStore readTextPreviewBounded truncates cleanly without reading whole file`() {
        val tmp = File.createTempFile("openmi_preview_", ".txt")
        try {
            tmp.writeText("0123456789abcdefghij")
            val (full, fullTrunc) = ChatAttachmentStore.readTextPreviewBounded(tmp, 25)
            assertEquals("0123456789abcdefghij", full)
            assertFalse(fullTrunc)

            val (exact, exactTrunc) = ChatAttachmentStore.readTextPreviewBounded(tmp, 20)
            assertEquals("0123456789abcdefghij", exact)
            assertFalse(exactTrunc)

            val (short, shortTrunc) = ChatAttachmentStore.readTextPreviewBounded(tmp, 10)
            assertEquals("0123456789", short)
            assertTrue(shortTrunc)
        } finally {
            tmp.delete()
        }
    }
}
