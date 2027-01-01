package com.minetallest.openmi

import com.minetallest.openmi.data.ChatMessage
import com.minetallest.openmi.data.OpenmiApi
import com.minetallest.openmi.data.QueueWaitInfo
import com.minetallest.openmi.data.ToolExecutionItem
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueRetryResilienceTest {

    @Test
    fun rate_limit_errors_are_retryable_while_quota_and_auth_are_permanent() {
        assertTrue(OpenmiApi.isRetryableRateLimit(429, "http_429", "Too many requests"))
        assertTrue(OpenmiApi.isRetryableRateLimit(429, "rate_limit_exceeded", "Free model busy, retry in 45s"))
        assertTrue(OpenmiApi.isRetryableRateLimit(0, "upstream_rate_limited", "Please wait 30 seconds"))
        assertTrue(OpenmiApi.isTransientSseError("upstream_timeout", "Provider timed out"))
        assertTrue(OpenmiApi.isTransientSseError("503", "Model is temporarily overloaded"))

        // Permanent errors must never loop forever
        assertTrue(OpenmiApi.isPermanentQuotaOrAuthError(402, "insufficient_credits", "Not enough credits"))
        assertFalse(OpenmiApi.isRetryableRateLimit(429, "insufficient_quota", "Daily token limit reached"))
        assertFalse(OpenmiApi.isRetryableRateLimit(401, "unauthorized", "Session expired"))
        assertFalse(OpenmiApi.isTransientSseError("context_length_exceeded", "Maximum context length exceeded"))
        assertFalse(OpenmiApi.isTransientSseError("paid_only", "Upgrade required for this model"))
    }

    @Test
    fun parses_retry_after_from_headers_json_and_messages() {
        assertEquals(42L, OpenmiApi.parseRetryAfterSeconds("42", null, ""))
        assertEquals(13L, OpenmiApi.parseRetryAfterSeconds("12.3", null, ""))

        val bodySec = buildJsonObject { put("retry_after", 75) }
        assertEquals(75L, OpenmiApi.parseRetryAfterSeconds(null, bodySec, ""))

        val nestedMs = buildJsonObject {
            putJsonObject("error") {
                put("retry_after_ms", 4500)
            }
        }
        assertEquals(5L, OpenmiApi.parseRetryAfterSeconds(null, nestedMs, ""))

        assertEquals(90L, OpenmiApi.parseRetryAfterSeconds(null, null, "Rate limited. Please try again in 1m 30s."))
        assertEquals(45L, OpenmiApi.parseRetryAfterSeconds(null, null, "Free tier busy, wait 45 seconds."))
        assertEquals(120L, OpenmiApi.parseRetryAfterSeconds(null, null, "Retry after 2 minutes"))
    }

    @Test
    fun persistent_backoff_honors_long_waits_and_estimates_queue_position() {
        assertEquals(120L, OpenmiApi.computeRetryWaitSeconds(120L, attempt = 1, isRateLimit = true, persistent = true))
        assertEquals(180L, OpenmiApi.computeRetryWaitSeconds(300L, attempt = 1, isRateLimit = true, persistent = true))
        assertEquals(60L, OpenmiApi.computeRetryWaitSeconds(null, attempt = 10, isRateLimit = true, persistent = true))
        assertEquals(30L, OpenmiApi.computeRetryWaitSeconds(null, attempt = 10, isRateLimit = false, persistent = true))

        assertEquals(4, OpenmiApi.estimateQueuePosition(lastServerPosition = 5, waitSecs = 20L, attempt = 2))
        assertEquals(1, OpenmiApi.estimateQueuePosition(lastServerPosition = 2, waitSecs = 20L, attempt = 5))
        assertTrue(OpenmiApi.estimateQueuePosition(lastServerPosition = null, waitSecs = 60L, attempt = 1) >= 1)
    }

    @Test
    fun chat_message_clears_queue_wait_when_stream_progresses() {
        val queued = ChatMessage(
            id = "m1",
            role = "assistant",
            queueNote = "Queue #2 · ~15s",
            queueWait = QueueWaitInfo(position = 2, estimatedWaitSec = 15, isEstimatedPosition = true),
        )
        assertNull(queued.withThinkingDelta("Thinking...").queueWait)
        assertEquals("", queued.withThinkingDelta("Thinking...").queueNote)
        assertNull(queued.withTextDelta("Hello").queueWait)
        assertEquals("", queued.withTextDelta("Hello").queueNote)
        assertNull(
            queued.withToolStarted(ToolExecutionItem(callId = "c1", toolName = "read_file", summary = "Read")).queueWait,
        )
    }
}
