package com.example

import com.example.data.model.AssistantMode
import com.example.data.model.ChatMessage
import com.example.data.repository.AI_TOTAL_TIMEOUT_MS
import com.example.data.repository.BACKOFF_INITIAL_DELAY_MS
import com.example.data.repository.BACKOFF_MAX_DELAY_MS
import com.example.data.repository.CHAT_FALLBACK_MODEL_NAME
import com.example.data.repository.CHAT_MODEL_NAME
import com.example.data.repository.DETAILED_MAX_OUTPUT_TOKENS
import com.example.data.repository.FALLBACK_LITE_TIMEOUT_MS
import com.example.data.repository.FALLBACK_UNARY_TIMEOUT_MS
import com.example.data.repository.FIREBASE_AI_HOST
import com.example.data.repository.IMAGE_MODEL_NAME
import com.example.data.repository.MAX_CURRENT_PROMPT_CHARS
import com.example.data.repository.MAX_HISTORY_MESSAGES
import com.example.data.repository.MAX_HISTORY_MESSAGE_CHARS
import com.example.data.repository.MAX_HISTORY_TOTAL_CHARS
import com.example.data.repository.MAX_RATE_LIMIT_RETRIES
import com.example.data.repository.RadjaAiException
import com.example.data.repository.ResponseDepth
import com.example.data.repository.SIMPLE_MAX_OUTPUT_TOKENS
import com.example.data.repository.STREAM_FIRST_CHUNK_TIMEOUT_MS
import com.example.data.repository.buildStepTimeoutMessage
import com.example.data.repository.calculateExponentialBackoffDelayMs
import com.example.data.repository.isQuotaOrRateLimitError
import com.example.data.repository.isRetryableRateLimitOrTransientError
import com.example.data.repository.limitPromptLength
import com.example.data.repository.mapAiExceptionToUserMessage
import com.example.data.repository.resolveChatGenerationProfile
import com.example.data.repository.retryWithExponentialBackoff
import com.example.data.repository.sanitizeHistoryForGemini
import com.google.firebase.ai.type.ThinkingLevel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

class RadjaAiRepositoryTest {

    @Test
    fun `model, endpoint, backoff, and context budget constants match Gemini 3_5 Flash Lite configuration`() {
        assertEquals("firebasevertexai.googleapis.com", FIREBASE_AI_HOST)
        assertEquals("gemini-3.5-flash-lite", CHAT_MODEL_NAME)
        assertEquals("gemini-3.8-flash", CHAT_FALLBACK_MODEL_NAME)
        assertEquals("gemini-nano-banana-2.1", IMAGE_MODEL_NAME)
        assertEquals(60_000L, AI_TOTAL_TIMEOUT_MS)
        assertEquals(20_000L, STREAM_FIRST_CHUNK_TIMEOUT_MS)
        assertEquals(20_000L, FALLBACK_UNARY_TIMEOUT_MS)
        assertEquals(16_000L, FALLBACK_LITE_TIMEOUT_MS)
        assertEquals(768, SIMPLE_MAX_OUTPUT_TOKENS)
        assertEquals(2_400, DETAILED_MAX_OUTPUT_TOKENS)
        assertEquals(3, MAX_RATE_LIMIT_RETRIES)
        assertEquals(1_500L, BACKOFF_INITIAL_DELAY_MS)
        assertEquals(8_000L, BACKOFF_MAX_DELAY_MS)
        assertEquals(8, MAX_HISTORY_MESSAGES)
        assertEquals(1_200, MAX_HISTORY_MESSAGE_CHARS)
        assertEquals(6_000, MAX_HISTORY_TOTAL_CHARS)
        assertEquals(4_000, MAX_CURRENT_PROMPT_CHARS)
    }

    @Test
    fun `resolveChatGenerationProfile minimizes thinking and output tokens for simple questions while preserving detail on demand`() {
        val simpleProfile = resolveChatGenerationProfile(
            userPrompt = "Quelle est la capitale du Sénégal ?",
            mode = AssistantMode.GENERAL,
            hasImage = false,
            modelName = CHAT_MODEL_NAME
        )
        assertEquals(ResponseDepth.SIMPLE, simpleProfile.depth)
        assertEquals(SIMPLE_MAX_OUTPUT_TOKENS, simpleProfile.maxOutputTokens)
        assertEquals(ThinkingLevel.MINIMAL, simpleProfile.thinkingLevel)

        val detailedPromptProfile = resolveChatGenerationProfile(
            userPrompt = "Explique en détail le fonctionnement des coroutines Kotlin étape par étape.",
            mode = AssistantMode.GENERAL,
            hasImage = false,
            modelName = CHAT_MODEL_NAME
        )
        assertEquals(ResponseDepth.DETAILED, detailedPromptProfile.depth)
        assertEquals(DETAILED_MAX_OUTPUT_TOKENS, detailedPromptProfile.maxOutputTokens)
        assertEquals(ThinkingLevel.LOW, detailedPromptProfile.thinkingLevel)

        val codingProfile = resolveChatGenerationProfile(
            userPrompt = "Fais un tri rapide.",
            mode = AssistantMode.CODING,
            hasImage = false,
            modelName = CHAT_MODEL_NAME
        )
        assertEquals(ResponseDepth.DETAILED, codingProfile.depth)
        assertEquals(DETAILED_MAX_OUTPUT_TOKENS, codingProfile.maxOutputTokens)

        // gemini-3.8-flash rejects ThinkingLevel.MINIMAL, so fallback must clamp to LOW.
        val fallbackSimple = resolveChatGenerationProfile(
            userPrompt = "Salut",
            mode = AssistantMode.GENERAL,
            hasImage = false,
            modelName = CHAT_FALLBACK_MODEL_NAME
        )
        assertEquals(ThinkingLevel.LOW, fallbackSimple.thinkingLevel)
    }

    @Test
    fun `sanitizeHistoryForGemini drops leading model turns and trailing failed user turns`() {
        val raw = listOf(
            ChatMessage(id = "1", role = "model", content = "Orphan model reply"),
            ChatMessage(id = "2", role = "user", content = "Bonjour"),
            ChatMessage(id = "3", role = "model", content = "Salut !"),
            ChatMessage(id = "4", role = "user", content = "   "),
            ChatMessage(id = "5", role = "user", content = "Question qui a expire"),
            ChatMessage(id = "6", role = "user", content = "Nouvelle tentative")
        )

        val sanitized = sanitizeHistoryForGemini(raw)

        assertEquals(2, sanitized.size)
        assertEquals("user", sanitized[0].role)
        assertEquals("Bonjour", sanitized[0].content)
        assertEquals("model", sanitized[1].role)
        assertEquals("Salut !", sanitized[1].content)
    }

    @Test
    fun `sanitizeHistoryForGemini merges consecutive model turns`() {
        val raw = listOf(
            ChatMessage(id = "1", role = "user", content = "Explique Kotlin"),
            ChatMessage(id = "2", role = "model", content = "Partie 1"),
            ChatMessage(id = "3", role = "model", content = "Partie 2")
        )

        val sanitized = sanitizeHistoryForGemini(raw)

        assertEquals(2, sanitized.size)
        assertEquals("user", sanitized[0].role)
        assertEquals("model", sanitized[1].role)
        assertTrue(sanitized[1].content.contains("Partie 1"))
        assertTrue(sanitized[1].content.contains("Partie 2"))
    }

    @Test
    fun `sanitizeHistoryForGemini enforces message count, per-message cap, and total char budget prioritizing recent pairs`() {
        val oldUser = ChatMessage(id = "u1", role = "user", content = "Old " + "A".repeat(400))
        val oldModel = ChatMessage(id = "m1", role = "model", content = "OldReply " + "B".repeat(400))
        val recentUser = ChatMessage(id = "u2", role = "user", content = "Question récente")
        val recentModel = ChatMessage(id = "m2", role = "model", content = "Réponse récente")

        val sanitized = sanitizeHistoryForGemini(
            history = listOf(oldUser, oldModel, recentUser, recentModel),
            maxMessages = 8,
            maxMessageChars = 150,
            maxTotalChars = 200
        )

        assertEquals(2, sanitized.size)
        assertEquals("Question récente", sanitized[0].content)
        assertEquals("Réponse récente", sanitized[1].content)
        assertTrue(sanitized.sumOf { it.content.length } <= 200)

        val longMessages = (1..12).map { index ->
            val role = if (index % 2 == 1) "user" else "model"
            ChatMessage(id = "id_$index", role = role, content = "Msg $index " + "X".repeat(2_000))
        }
        val capped = sanitizeHistoryForGemini(longMessages)
        assertTrue(capped.size <= MAX_HISTORY_MESSAGES)
        assertTrue(capped.all { it.content.length <= MAX_HISTORY_MESSAGE_CHARS })
        assertTrue(capped.sumOf { it.content.length } <= MAX_HISTORY_TOTAL_CHARS)
        assertTrue(capped.first().isFromUser)
        assertFalse(capped.last().isFromUser)
    }

    @Test
    fun `limitPromptLength caps oversized prompts cleanly`() {
        val hugePrompt = "A".repeat(5_000)
        val limited = limitPromptLength(hugePrompt)
        assertEquals(MAX_CURRENT_PROMPT_CHARS, limited.length)
        assertTrue(limited.endsWith("…"))

        val shortPrompt = "  Bonjour Radja AI  "
        assertEquals("Bonjour Radja AI", limitPromptLength(shortPrompt))
    }

    @Test
    fun `exponential backoff calculates progressive capped delays and retries HTTP 429 until recovery`() = runBlocking {
        assertEquals(1_500L, calculateExponentialBackoffDelayMs(attempt = 0, jitterMs = 0L))
        assertEquals(3_000L, calculateExponentialBackoffDelayMs(attempt = 1, jitterMs = 0L))
        assertEquals(6_000L, calculateExponentialBackoffDelayMs(attempt = 2, jitterMs = 0L))
        assertEquals(8_000L, calculateExponentialBackoffDelayMs(attempt = 3, jitterMs = 0L))

        val recordedDelays = mutableListOf<Long>()
        var attempts = 0
        val result = retryWithExponentialBackoff(
            maxRetries = 3,
            initialDelayMs = 1_500L,
            maxDelayMs = 8_000L,
            maxJitterMs = 0L,
            jitterProvider = { 0L },
            delayFn = { ms -> recordedDelays.add(ms) }
        ) {
            attempts++
            if (attempts < 3) {
                throw IllegalStateException("HTTP 429 RESOURCE_EXHAUSTED: Quota exceeded")
            }
            "Réponse réussie"
        }

        assertEquals("Réponse réussie", result)
        assertEquals(3, attempts)
        assertEquals(listOf(1_500L, 3_000L), recordedDelays)
    }

    @Test
    fun `exponential backoff aborts immediately on non-retryable auth errors and fails cleanly after max retries`() = runBlocking {
        val authError = IllegalStateException("HTTP 403 AppCheck token rejected")
        assertFalse(isQuotaOrRateLimitError(authError))
        assertFalse(isRetryableRateLimitOrTransientError(authError))

        var authAttempts = 0
        var caughtAuth: Throwable? = null
        try {
            retryWithExponentialBackoff(
                maxRetries = 3,
                delayFn = {}
            ) {
                authAttempts++
                throw authError
            }
        } catch (t: Throwable) {
            caughtAuth = t
        }
        assertEquals(1, authAttempts)
        assertEquals(authError, caughtAuth)

        val quotaError = RuntimeException("wrapper", IllegalStateException("429 Too Many Requests / quota exceeded"))
        assertTrue(isQuotaOrRateLimitError(quotaError))
        assertTrue(isRetryableRateLimitOrTransientError(quotaError))

        val delays = mutableListOf<Long>()
        var quotaAttempts = 0
        var caughtQuota: Throwable? = null
        try {
            retryWithExponentialBackoff(
                maxRetries = 3,
                initialDelayMs = 1_500L,
                maxDelayMs = 8_000L,
                jitterProvider = { 0L },
                delayFn = { ms -> delays.add(ms) }
            ) {
                quotaAttempts++
                throw quotaError
            }
        } catch (t: Throwable) {
            caughtQuota = t
        }
        assertEquals(4, quotaAttempts)
        assertEquals(listOf(1_500L, 3_000L, 6_000L), delays)
        assertEquals(quotaError, caughtQuota)
    }

    @Test
    fun `mapAiExceptionToUserMessage returns clear French quota, timeout, and network messages`() {
        val quotaChatMsg = mapAiExceptionToUserMessage(
            error = IllegalStateException("429 RESOURCE_EXHAUSTED"),
            failedStep = "Streaming SSE (gemini-3.5-flash-lite)"
        )
        assertTrue(quotaChatMsg.contains("HTTP 429"))
        assertTrue(quotaChatMsg.contains("temporairement dépassé"))
        assertTrue(quotaChatMsg.contains("30 à 60 secondes"))

        val quotaImageMsg = mapAiExceptionToUserMessage(
            error = IllegalStateException("Quota exceeded (429)"),
            failedStep = "Génération d'image (gemini-nano-banana-2.1)"
        )
        assertTrue(quotaImageMsg.contains("HTTP 429"))
        assertTrue(quotaImageMsg.contains("Blaze"))

        val timeoutMsg = mapAiExceptionToUserMessage(
            error = SocketTimeoutException("Read timed out"),
            failedStep = "Streaming SSE (gemini-3.5-flash-lite)",
            diagnosticSummary = "IPv4=OK(45ms)(8) | IPv6=TIMEOUT(2500ms)(8) | AppCheck=OK(120ms,len=400)"
        )
        assertTrue(timeoutMsg.contains("Streaming SSE (gemini-3.5-flash-lite)"))
        assertTrue(timeoutMsg.contains("SocketTimeoutException"))
        assertTrue(timeoutMsg.contains("IPv4=OK(45ms)"))

        val directTimeout = buildStepTimeoutMessage(
            failedStep = "Requête de secours (gemini-3.8-flash)",
            diagnosticSummary = null,
            error = RuntimeException("wrapper", SocketTimeoutException("connect timed out"))
        )
        assertTrue(directTimeout.contains("Requête de secours"))
        assertTrue(directTimeout.contains("SocketTimeoutException"))

        val dnsMsg = mapAiExceptionToUserMessage(UnknownHostException("firebasevertexai.googleapis.com"))
        assertTrue(dnsMsg.contains("firebasevertexai.googleapis.com"))

        val connectMsg = mapAiExceptionToUserMessage(ConnectException("Failed to connect"))
        assertTrue(connectMsg.contains("firebasevertexai.googleapis.com"))

        val sslMsg = mapAiExceptionToUserMessage(SSLException("Handshake failed"))
        assertTrue(sslMsg.contains("TLS/SSL"))

        val appCheckMsg = mapAiExceptionToUserMessage(IllegalStateException("HTTP 403 AppCheck token rejected"))
        assertTrue(appCheckMsg.contains("App Check"))

        val wrappedMsg = mapAiExceptionToUserMessage(RadjaAiException("Message direct"))
        assertEquals("Message direct", wrappedMsg)
        assertFalse(wrappedMsg.isBlank())
    }
}
