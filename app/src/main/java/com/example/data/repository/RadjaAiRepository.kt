package com.example.data.repository

import android.content.Context
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import com.example.data.model.AssistantMode
import com.example.data.model.ChatMessage
import com.example.data.model.ImageAspectRatio
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.ai.FirebaseAI
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.APINotConfiguredException
import com.google.firebase.ai.type.AspectRatio
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.ContentBlockedException
import com.google.firebase.ai.type.FirebaseAIException
import com.google.firebase.ai.type.GenerativeBackend
import com.google.firebase.ai.type.ImageConfig
import com.google.firebase.ai.type.ImagePart
import com.google.firebase.ai.type.ImageSize
import com.google.firebase.ai.type.InvalidAPIKeyException
import com.google.firebase.ai.type.InvalidLocationException
import com.google.firebase.ai.type.PromptBlockedException
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestOptions
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.ResponseModality
import com.google.firebase.ai.type.ResponseStoppedException
import com.google.firebase.ai.type.SerializationException
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ServiceDisabledException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.UnsupportedUserLocationException
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.auth.auth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.net.ConnectException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.SSLException
import kotlin.math.pow
import kotlin.random.Random

private const val TAG = "RadjaAiRepository"
private const val DIAG_PREFIX = "[RADJA_AI_DIAG]"

internal const val FIREBASE_AI_HOST = "firebasevertexai.googleapis.com"
internal const val CHAT_MODEL_NAME = "gemini-3.5-flash-lite"
internal const val CHAT_FALLBACK_MODEL_NAME = "gemini-3.8-flash"
internal const val IMAGE_MODEL_NAME = "gemini-nano-banana-2.1"

internal const val STREAM_FIRST_CHUNK_TIMEOUT_MS = 20_000L
internal const val FALLBACK_UNARY_TIMEOUT_MS = 20_000L
internal const val FALLBACK_LITE_TIMEOUT_MS = 16_000L
internal const val AI_TOTAL_TIMEOUT_MS = 60_000L

internal const val SIMPLE_MAX_OUTPUT_TOKENS = 768
internal const val DETAILED_MAX_OUTPUT_TOKENS = 2_400

internal const val MAX_RATE_LIMIT_RETRIES = 3
internal const val BACKOFF_INITIAL_DELAY_MS = 1_500L
internal const val BACKOFF_MAX_DELAY_MS = 8_000L
internal const val BACKOFF_JITTER_MS = 350L
internal const val RATE_LIMIT_COOLDOWN_MS = 2_000L

internal const val MAX_HISTORY_MESSAGES = 8
internal const val MAX_HISTORY_MESSAGE_CHARS = 1_200
internal const val MAX_HISTORY_TOTAL_CHARS = 6_000
internal const val MAX_CURRENT_PROMPT_CHARS = 4_000
internal const val MAX_USER_BIO_CHARS = 240

private const val TCP_PROBE_TIMEOUT_MS = 2_500
private const val APP_CHECK_PROBE_TIMEOUT_MS = 6_000L
private const val AUTH_PROBE_TIMEOUT_MS = 4_000L
private const val PREFLIGHT_CACHE_TTL_MS = 60_000L
private const val MAX_INLINE_IMAGE_DIMENSION = 1024

private val DETAILED_PROMPT_KEYWORDS = listOf(
    "détail",
    "detail",
    "approfondi",
    "complet",
    "complète",
    "étape par étape",
    "step by step",
    "explique",
    "explain",
    "cours",
    "dissertation",
    "essai",
    "article",
    "programme",
    "code",
    "script",
    "architecture",
    "analyse",
    "compar",
    "liste",
    "long"
)

internal enum class ResponseDepth {
    SIMPLE,
    DETAILED
}

internal data class ChatGenerationProfile(
    val depth: ResponseDepth,
    val maxOutputTokens: Int,
    val thinkingLevel: ThinkingLevel
)

internal fun isDetailedResponseRequested(
    userPrompt: String,
    mode: AssistantMode,
    hasImage: Boolean
): Boolean {
    if (hasImage) return true
    if (mode == AssistantMode.CODING || mode == AssistantMode.PROBLEM_SOLVING || mode == AssistantMode.STUDY) {
        return true
    }
    if (userPrompt.length > 260) return true
    val lower = userPrompt.lowercase()
    return DETAILED_PROMPT_KEYWORDS.any { keyword -> lower.contains(keyword) }
}

internal fun resolveChatGenerationProfile(
    userPrompt: String,
    mode: AssistantMode,
    hasImage: Boolean,
    modelName: String
): ChatGenerationProfile {
    val detailed = isDetailedResponseRequested(userPrompt, mode, hasImage)
    val depth = if (detailed) ResponseDepth.DETAILED else ResponseDepth.SIMPLE
    val maxTokens = if (detailed) DETAILED_MAX_OUTPUT_TOKENS else SIMPLE_MAX_OUTPUT_TOKENS
    // gemini-3.8-flash rejects ThinkingLevel.MINIMAL (HTTP 400); minimum supported is LOW.
    val thinking = when {
        modelName == CHAT_FALLBACK_MODEL_NAME -> ThinkingLevel.LOW
        detailed -> ThinkingLevel.LOW
        else -> ThinkingLevel.MINIMAL
    }
    return ChatGenerationProfile(
        depth = depth,
        maxOutputTokens = maxTokens,
        thinkingLevel = thinking
    )
}

class RadjaAiException(
    message: String,
    cause: Throwable? = null
) : IllegalStateException(message, cause)

internal data class PreflightDiagnostic(
    val projectId: String,
    val networkOnline: Boolean?,
    val networkValidated: Boolean?,
    val ipv4Count: Int,
    val ipv6Count: Int,
    val ipv4Probe: String,
    val ipv6Probe: String,
    val appCheckStatus: String,
    val authStatus: String,
    val tcpReachable: Boolean,
    val appCheckFatalError: String? = null
) {
    fun toCompactSummary(): String =
        "IPv4=$ipv4Probe($ipv4Count) | IPv6=$ipv6Probe($ipv6Count) | AppCheck=$appCheckStatus | Auth=$authStatus"
}

internal fun truncateTextForGemini(text: String, maxChars: Int): String {
    val trimmed = text.trim()
    if (maxChars <= 0) return ""
    if (trimmed.length <= maxChars) return trimmed
    if (maxChars == 1) return trimmed.take(1)
    return trimmed.take(maxChars - 1).trimEnd() + "…"
}

internal fun limitPromptLength(
    prompt: String,
    maxChars: Int = MAX_CURRENT_PROMPT_CHARS
): String = truncateTextForGemini(prompt, maxChars)

/**
 * Sanitizes and budgets chat history before passing it to Gemini `startChat`:
 * - Drops blank messages
 * - Keeps at most the latest [maxMessages] turns
 * - Truncates individual historical messages to [maxMessageChars]
 * - Ensures history starts with a `user` turn (never `model`)
 * - Merges consecutive turns from the same role
 * - Drops trailing `user` turns left behind by a failed request
 * - Trims oldest `[user, model]` pairs until total character count stays <= [maxTotalChars].
 */
internal fun sanitizeHistoryForGemini(
    history: List<ChatMessage>,
    maxMessages: Int = MAX_HISTORY_MESSAGES,
    maxMessageChars: Int = MAX_HISTORY_MESSAGE_CHARS,
    maxTotalChars: Int = MAX_HISTORY_TOTAL_CHARS
): List<ChatMessage> {
    if (maxMessages <= 0 || maxTotalChars <= 0) return emptyList()

    val nonBlank = history
        .filter { it.content.isNotBlank() }
        .takeLast(maxMessages)
        .map { it.copy(content = truncateTextForGemini(it.content, maxMessageChars)) }

    if (nonBlank.isEmpty()) return emptyList()

    val firstUserIndex = nonBlank.indexOfFirst { it.isFromUser }
    if (firstUserIndex < 0) return emptyList()

    val trimmedStart = nonBlank.subList(firstUserIndex, nonBlank.size)
    val alternating = mutableListOf<ChatMessage>()
    for (msg in trimmedStart) {
        val last = alternating.lastOrNull()
        if (last != null && last.isFromUser == msg.isFromUser) {
            val combined = truncateTextForGemini("${last.content}\n\n${msg.content}", maxMessageChars)
            alternating[alternating.lastIndex] = last.copy(content = combined)
        } else {
            alternating.add(msg)
        }
    }

    while (alternating.lastOrNull()?.isFromUser == true) {
        alternating.removeAt(alternating.lastIndex)
    }

    if (alternating.isEmpty()) return emptyList()

    val budgetedReversed = mutableListOf<ChatMessage>()
    var totalChars = 0
    var idx = alternating.lastIndex
    while (idx >= 1) {
        val modelMsg = alternating[idx]
        val userMsg = alternating[idx - 1]
        val pairChars = userMsg.content.length + modelMsg.content.length
        if (totalChars + pairChars <= maxTotalChars) {
            budgetedReversed.add(modelMsg)
            budgetedReversed.add(userMsg)
            totalChars += pairChars
            idx -= 2
        } else {
            if (budgetedReversed.isEmpty() && maxTotalChars >= 2) {
                val perTurnCap = maxTotalChars / 2
                budgetedReversed.add(modelMsg.copy(content = truncateTextForGemini(modelMsg.content, perTurnCap)))
                budgetedReversed.add(userMsg.copy(content = truncateTextForGemini(userMsg.content, maxTotalChars - perTurnCap)))
            }
            break
        }
    }

    return budgetedReversed.asReversed()
}

internal fun isQuotaOrRateLimitError(error: Throwable): Boolean {
    return generateSequence(error) { it.cause }.any { throwable ->
        if (throwable is QuotaExceededException) return@any true
        val msg = throwable.message.orEmpty()
        msg.contains("429") ||
            msg.contains("RESOURCE_EXHAUSTED", ignoreCase = true) ||
            msg.contains("too many requests", ignoreCase = true) ||
            msg.contains("rate limit", ignoreCase = true) ||
            msg.contains("rate_limit", ignoreCase = true) ||
            msg.contains("quota", ignoreCase = true)
    }
}

internal fun isAuthOrAppCheckError(error: Throwable): Boolean {
    return generateSequence(error) { it.cause }.any { throwable ->
        val msg = throwable.message.orEmpty()
        msg.contains("403") ||
            msg.contains("401") ||
            msg.contains("App Check", ignoreCase = true) ||
            msg.contains("AppCheck", ignoreCase = true) ||
            msg.contains("attestation", ignoreCase = true) ||
            msg.contains("UNAUTHENTICATED", ignoreCase = true) ||
            msg.contains("PERMISSION_DENIED", ignoreCase = true)
    }
}

internal fun isRetryableRateLimitOrTransientError(error: Throwable): Boolean {
    if (error is CancellationException && error !is TimeoutCancellationException) {
        return false
    }
    if (isQuotaOrRateLimitError(error)) {
        return true
    }
    if (isAuthOrAppCheckError(error)) {
        return false
    }
    val chain = generateSequence(error) { it.cause }.toList()
    if (chain.any {
            it is RadjaAiException ||
                it is ServiceDisabledException ||
                it is APINotConfiguredException ||
                it is InvalidAPIKeyException ||
                it is PromptBlockedException ||
                it is ContentBlockedException ||
                it is UnsupportedUserLocationException ||
                it is InvalidLocationException ||
                it is ResponseStoppedException
        }
    ) {
        return false
    }
    if (chain.any { it is RequestTimeoutException || it is SocketTimeoutException || it is TimeoutCancellationException }) {
        return true
    }
    val serverErr = chain.filterIsInstance<ServerException>().firstOrNull()
    if (serverErr != null) {
        val raw = serverErr.message.orEmpty()
        val isBadRequest = raw.contains("400") || raw.contains("INVALID_ARGUMENT", ignoreCase = true)
        return !isBadRequest
    }
    return false
}

internal fun calculateExponentialBackoffDelayMs(
    attempt: Int,
    initialDelayMs: Long = BACKOFF_INITIAL_DELAY_MS,
    maxDelayMs: Long = BACKOFF_MAX_DELAY_MS,
    multiplier: Double = 2.0,
    jitterMs: Long = 0L
): Long {
    val exponential = (initialDelayMs.toDouble() * multiplier.pow(attempt.toDouble()))
        .toLong()
        .coerceAtLeast(initialDelayMs)
        .coerceAtMost(maxDelayMs)
    return (exponential + jitterMs.coerceAtLeast(0L)).coerceAtMost(maxDelayMs + BACKOFF_JITTER_MS)
}

internal suspend fun <T> retryWithExponentialBackoff(
    maxRetries: Int = MAX_RATE_LIMIT_RETRIES,
    initialDelayMs: Long = BACKOFF_INITIAL_DELAY_MS,
    maxDelayMs: Long = BACKOFF_MAX_DELAY_MS,
    multiplier: Double = 2.0,
    maxJitterMs: Long = BACKOFF_JITTER_MS,
    jitterProvider: (Long) -> Long = { cap -> if (cap <= 0L) 0L else Random.nextLong(0L, cap + 1L) },
    delayFn: suspend (Long) -> Unit = { ms -> delay(ms) },
    shouldRetry: (Throwable) -> Boolean = ::isRetryableRateLimitOrTransientError,
    onRetry: suspend (nextAttempt: Int, delayMs: Long, error: Throwable) -> Unit = { _, _, _ -> },
    block: suspend (attempt: Int) -> T
): T {
    var attempt = 0
    while (true) {
        try {
            return block(attempt)
        } catch (e: CancellationException) {
            if (e !is TimeoutCancellationException) {
                throw e
            }
            if (attempt >= maxRetries || !shouldRetry(e)) {
                throw e
            }
            val delayMs = calculateExponentialBackoffDelayMs(
                attempt = attempt,
                initialDelayMs = initialDelayMs,
                maxDelayMs = maxDelayMs,
                multiplier = multiplier,
                jitterMs = jitterProvider(maxJitterMs)
            )
            onRetry(attempt + 1, delayMs, e)
            delayFn(delayMs)
            attempt++
        } catch (e: Throwable) {
            if (attempt >= maxRetries || !shouldRetry(e)) {
                throw e
            }
            val delayMs = calculateExponentialBackoffDelayMs(
                attempt = attempt,
                initialDelayMs = initialDelayMs,
                maxDelayMs = maxDelayMs,
                multiplier = multiplier,
                jitterMs = jitterProvider(maxJitterMs)
            )
            onRetry(attempt + 1, delayMs, e)
            delayFn(delayMs)
            attempt++
        }
    }
}

internal fun buildStepTimeoutMessage(
    failedStep: String,
    diagnosticSummary: String?,
    error: Throwable
): String {
    val rootCause = generateSequence(error) { it.cause }.lastOrNull() ?: error
    val causeLabel = rootCause::class.simpleName ?: "Timeout"
    val base = "La réponse de Gemini a expiré à l'étape « $failedStep » ($causeLabel)."
    return if (!diagnosticSummary.isNullOrBlank()) {
        "$base\nDiagnostic : $diagnosticSummary"
    } else {
        "$base Vérifiez votre connexion Internet et réessayez."
    }
}

internal fun mapAiExceptionToUserMessage(
    error: Throwable,
    failedStep: String? = null,
    diagnosticSummary: String? = null
): String {
    val chain = generateSequence(error) { it.cause }.toList()

    chain.filterIsInstance<RadjaAiException>().firstOrNull()?.let {
        return it.message ?: "Erreur lors de la communication avec Gemini."
    }

    val stepSuffix = failedStep?.let { " (étape : $it)" }.orEmpty()
    val diagSuffix = diagnosticSummary?.takeIf { it.isNotBlank() }?.let { "\nDiagnostic : $it" }.orEmpty()

    if (isQuotaOrRateLimitError(error)) {
        return if (failedStep?.contains("image", ignoreCase = true) == true) {
            "Le quota de génération d'images Gemini est temporairement dépassé (HTTP 429)$stepSuffix. Patientez quelques instants et vérifiez que la facturation Blaze est active sur votre projet Firebase.$diagSuffix"
        } else {
            "Le quota de requêtes Gemini est temporairement dépassé (HTTP 429)$stepSuffix, même après plusieurs tentatives automatiques. Patientez 30 à 60 secondes avant de réessayer, ou démarrez une nouvelle conversation plus courte.$diagSuffix"
        }
    }

    chain.forEach { throwable ->
        when (throwable) {
            is QuotaExceededException -> {
                return "Le quota de requêtes Gemini est temporairement dépassé (HTTP 429)$stepSuffix. Patientez 30 à 60 secondes avant de réessayer.$diagSuffix"
            }
            is ServiceDisabledException, is APINotConfiguredException -> {
                return "Le service Firebase AI Logic ($FIREBASE_AI_HOST) n'est pas activé sur le projet Firebase$stepSuffix.$diagSuffix"
            }
            is InvalidAPIKeyException -> {
                return "Clé ou configuration Firebase invalide/restreinte pour Firebase AI Logic$stepSuffix.$diagSuffix"
            }
            is PromptBlockedException -> {
                return "Votre message a été bloqué par les filtres de sécurité Gemini. Essayez de le reformuler."
            }
            is ContentBlockedException -> {
                return "La réponse a été bloquée par les filtres de sécurité Gemini."
            }
            is ResponseStoppedException -> {
                return "La génération a été interrompue par Gemini avant d'être terminée$stepSuffix."
            }
            is UnsupportedUserLocationException, is InvalidLocationException -> {
                return "Le service Gemini n'est pas disponible depuis cette région$stepSuffix."
            }
            is RequestTimeoutException,
            is TimeoutCancellationException,
            is SocketTimeoutException -> {
                return buildStepTimeoutMessage(
                    failedStep = failedStep ?: "Requête Gemini",
                    diagnosticSummary = diagnosticSummary,
                    error = error
                )
            }
            is ServerException -> {
                val rawMsg = throwable.message.orEmpty()
                return if (isAuthOrAppCheckError(throwable)) {
                    "Attestation Firebase App Check refusée$stepSuffix. Vérifiez l'enregistrement du jeton Debug App Check dans Firebase Console.$diagSuffix"
                } else {
                    val detail = rawMsg.take(140).takeIf { it.isNotBlank() }?.let { " : $it" }.orEmpty()
                    "Erreur serveur Gemini$stepSuffix$detail$diagSuffix"
                }
            }
            is UnknownHostException, is ConnectException, is NoRouteToHostException -> {
                val hostMsg = throwable.message?.take(120).orEmpty()
                return "Impossible de joindre $FIREBASE_AI_HOST$stepSuffix ($hostMsg).$diagSuffix"
            }
            is SSLException -> {
                return "Erreur TLS/SSL vers $FIREBASE_AI_HOST$stepSuffix. Vérifiez l'heure et le réseau de l'appareil.$diagSuffix"
            }
            is SerializationException -> {
                return "Réponse Gemini reçue dans un format inattendu$stepSuffix. Veuillez réessayer.$diagSuffix"
            }
        }
    }

    val raw = error.localizedMessage.orEmpty()
    if (isAuthOrAppCheckError(error)) {
        return "Attestation Firebase App Check refusée$stepSuffix. Vérifiez App Check dans Firebase Console.$diagSuffix"
    }
    if (raw.contains("timeout", ignoreCase = true) || raw.contains("timed out", ignoreCase = true)) {
        return buildStepTimeoutMessage(
            failedStep = failedStep ?: "Requête Gemini",
            diagnosticSummary = diagnosticSummary,
            error = error
        )
    }
    return raw.ifBlank { "Erreur inattendue lors de l'appel à Gemini$stepSuffix." } + diagSuffix
}

class RadjaAiRepository(
    private val appContext: Context? = null
) {

    private val aiBackend: FirebaseAI by lazy {
        Firebase.ai(backend = GenerativeBackend.googleAI())
    }

    private val requestOptions = RequestOptions(timeoutInMillis = AI_TOTAL_TIMEOUT_MS)

    private val chatModelsCache = ConcurrentHashMap<String, GenerativeModel>()
    private val imageModelsCache = ConcurrentHashMap<ImageAspectRatio, GenerativeModel>()

    // Strict single-flight lock so concurrent chat/image/retry calls never hit Gemini simultaneously.
    private val aiRequestMutex = Mutex()
    private val lastQuotaExceededAtMs = AtomicLong(0L)
    private val warmUpStarted = AtomicBoolean(false)

    @Volatile
    private var cachedPreflight: Pair<Long, PreflightDiagnostic>? = null

    /**
     * Performs background network/DNS/IPv4-fallback & App Check warm-up while the user is on Home/Auth,
     * avoiding blocking probes on the critical path when a message is sent over 4G.
     */
    suspend fun warmUpConnection() = withContext(Dispatchers.IO) {
        if (!warmUpStarted.compareAndSet(false, true)) return@withContext
        val t0 = System.currentTimeMillis()
        runCatching {
            runPreflightDiagnostic(CHAT_MODEL_NAME)
            // Also pre-initialize the fast default model lazily off the main thread.
            getOrCreateChatModel(
                modelName = CHAT_MODEL_NAME,
                mode = AssistantMode.GENERAL,
                languageCode = "fr",
                userBio = null,
                profile = resolveChatGenerationProfile(
                    userPrompt = "",
                    mode = AssistantMode.GENERAL,
                    hasImage = false,
                    modelName = CHAT_MODEL_NAME
                )
            )
            Log.i(TAG, "$DIAG_PREFIX [WarmUp] Completed in ${System.currentTimeMillis() - t0}ms")
        }.onFailure { err ->
            Log.w(TAG, "$DIAG_PREFIX [WarmUp] Non-fatal warm-up error: ${err.message}")
        }
    }

    private fun getOrCreateChatModel(
        modelName: String,
        mode: AssistantMode,
        languageCode: String,
        userBio: String?,
        profile: ChatGenerationProfile
    ): GenerativeModel {
        val cleanBio = truncateTextForGemini(userBio.orEmpty(), MAX_USER_BIO_CHARS)
        val cacheKey = "$modelName|${mode.wireKey}|$languageCode|${profile.depth.name}|$cleanBio"
        return chatModelsCache.getOrPut(cacheKey) {
            val langNote = if (languageCode == "en") {
                "Réponds en anglais sauf si l'utilisateur écrit dans une autre langue."
            } else {
                "Réponds en français sauf si l'utilisateur écrit ou demande explicitement une autre langue."
            }
            val depthNote = if (profile.depth == ResponseDepth.SIMPLE) {
                "Sois concis, direct et clair pour répondre rapidement."
            } else {
                "Fournis une réponse complète, structurée et détaillée adaptée à la demande."
            }
            val bioNote = cleanBio.takeIf { it.isNotEmpty() }?.let {
                "\nContexte utilisateur : $it"
            }.orEmpty()

            val chatConfig = generationConfig {
                maxOutputTokens = profile.maxOutputTokens
                thinkingConfig = thinkingConfig {
                    thinkingLevel = profile.thinkingLevel
                }
            }

            try {
                aiBackend.generativeModel(
                    modelName = modelName,
                    generationConfig = chatConfig,
                    systemInstruction = content {
                        text("${mode.systemPrompt}\n$langNote $depthNote$bioNote")
                    },
                    requestOptions = requestOptions
                )
            } catch (e: Exception) {
                Log.w(TAG, "$DIAG_PREFIX Falling back to basic generativeModel(model=$modelName) for key=$cacheKey", e)
                aiBackend.generativeModel(
                    modelName = modelName,
                    generationConfig = generationConfig {
                        maxOutputTokens = profile.maxOutputTokens
                    },
                    requestOptions = requestOptions
                )
            }
        }
    }

    private fun getOrCreateImageModel(aspectRatio: ImageAspectRatio): GenerativeModel {
        return imageModelsCache.getOrPut(aspectRatio) {
            val config = when (aspectRatio) {
                ImageAspectRatio.SQUARE_1_1 -> generationConfig {
                    responseModalities = listOf(ResponseModality.IMAGE)
                }
                ImageAspectRatio.LANDSCAPE_16_9 -> generationConfig {
                    responseModalities = listOf(ResponseModality.IMAGE)
                    imageConfig = ImageConfig.builder()
                        .setAspectRatio(AspectRatio.LANDSCAPE_16x9)
                        .setImageSize(ImageSize.SIZE_1K)
                        .build()
                }
                ImageAspectRatio.PORTRAIT_9_16 -> generationConfig {
                    responseModalities = listOf(ResponseModality.IMAGE)
                    imageConfig = ImageConfig.builder()
                        .setAspectRatio(AspectRatio.PORTRAIT_9x16)
                        .setImageSize(ImageSize.SIZE_1K)
                        .build()
                }
                ImageAspectRatio.CLASSIC_4_3 -> generationConfig {
                    responseModalities = listOf(ResponseModality.IMAGE)
                    imageConfig = ImageConfig.builder()
                        .setAspectRatio(AspectRatio.LANDSCAPE_4x3)
                        .setImageSize(ImageSize.SIZE_1K)
                        .build()
                }
            }
            aiBackend.generativeModel(
                modelName = IMAGE_MODEL_NAME,
                generationConfig = config,
                requestOptions = requestOptions
            )
        }
    }

    private fun scaleBitmapForUpload(bitmap: Bitmap): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= MAX_INLINE_IMAGE_DIMENSION && h <= MAX_INLINE_IMAGE_DIMENSION) {
            return bitmap
        }
        val ratio = minOf(
            MAX_INLINE_IMAGE_DIMENSION.toFloat() / w,
            MAX_INLINE_IMAGE_DIMENSION.toFloat() / h
        )
        val newW = (w * ratio).toInt().coerceAtLeast(1)
        val newH = (h * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, newW, newH, true)
    }

    private fun buildSdkHistory(history: List<ChatMessage>): List<Content> {
        return sanitizeHistoryForGemini(history).map { msg ->
            content(role = if (msg.isFromUser) "user" else "model") {
                text(msg.content)
            }
        }
    }

    private fun buildOutgoingContent(userPrompt: String, attachedBitmap: Bitmap?): Content {
        val uploadBitmap = attachedBitmap?.let(::scaleBitmapForUpload)
        val cappedPrompt = limitPromptLength(userPrompt, MAX_CURRENT_PROMPT_CHARS)
        return content("user") {
            if (uploadBitmap != null) {
                image(uploadBitmap)
            }
            if (cappedPrompt.isNotBlank()) {
                text(cappedPrompt)
            } else {
                text("Analyse cette image en détail.")
            }
        }
    }

    private fun checkNetworkAvailableFast() {
        val ctx = appContext ?: return
        try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
            val hasInternet = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
            if (!hasInternet) {
                throw RadjaAiException(
                    "Aucune connexion Internet active détectée sur l'appareil (étape : Réseau). Activez le Wi-Fi ou les données mobiles."
                )
            }
        } catch (e: RadjaAiException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "$DIAG_PREFIX Fast network check skipped: ${e.message}")
        }
    }

    private suspend fun enforceRateLimitCooldownIfNeeded() {
        val lastHit = lastQuotaExceededAtMs.get()
        if (lastHit <= 0L) return
        val elapsed = System.currentTimeMillis() - lastHit
        if (elapsed in 0 until RATE_LIMIT_COOLDOWN_MS) {
            val waitMs = RATE_LIMIT_COOLDOWN_MS - elapsed
            Log.i(TAG, "$DIAG_PREFIX [Cooldown] Waiting ${waitMs}ms after recent HTTP 429 before sending next request.")
            delay(waitMs)
        }
    }

    private fun recordRateLimitIfApplicable(error: Throwable) {
        if (isQuotaOrRateLimitError(error)) {
            lastQuotaExceededAtMs.set(System.currentTimeMillis())
        }
    }

    private fun probeTcpAddress(address: InetAddress?): String {
        if (address == null) return "NONE"
        val t0 = System.currentTimeMillis()
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(address, 443), TCP_PROBE_TIMEOUT_MS)
            }
            "OK(${System.currentTimeMillis() - t0}ms)"
        } catch (e: SocketTimeoutException) {
            "TIMEOUT(${System.currentTimeMillis() - t0}ms)"
        } catch (e: Exception) {
            "ERR:${e::class.simpleName}(${e.message?.take(40)})"
        }
    }

    private suspend fun runPreflightDiagnosticSafe(modelName: String): String? {
        return runCatching {
            runPreflightDiagnostic(modelName).toCompactSummary()
        }.getOrElse { err ->
            if (err is CancellationException) throw err
            err.message
        }
    }

    private suspend fun runPreflightDiagnostic(modelName: String): PreflightDiagnostic = coroutineScope {
        val cached = cachedPreflight
        if (cached != null && (System.currentTimeMillis() - cached.first) < PREFLIGHT_CACHE_TTL_MS) {
            return@coroutineScope cached.second
        }

        val projectId = try {
            FirebaseApp.getInstance().options.projectId.orEmpty().ifBlank { "unknown" }
        } catch (_: Exception) {
            "uninitialized"
        }
        val streamUrl = "https://$FIREBASE_AI_HOST/v1beta/projects/$projectId/models/$modelName:streamGenerateContent?alt=sse"
        val unaryUrl = "https://$FIREBASE_AI_HOST/v1beta/projects/$projectId/models/$modelName:generateContent"

        Log.i(
            TAG,
            "$DIAG_PREFIX [Step 0/Endpoint] project=$projectId model=$modelName streamUrl=$streamUrl unaryUrl=$unaryUrl"
        )

        var networkOnline: Boolean? = null
        var networkValidated: Boolean? = null
        if (appContext != null) {
            try {
                val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                val caps = cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
                networkOnline = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
                networkValidated = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
            } catch (e: Exception) {
                Log.w(TAG, "$DIAG_PREFIX [Step 1/Network] ConnectivityManager check failed: ${e.message}")
            }
        }

        if (networkOnline == false) {
            throw RadjaAiException(
                "Aucune connexion Internet active détectée sur l'appareil (étape : Réseau). Activez le Wi-Fi ou les données mobiles."
            )
        }

        val tDns = System.currentTimeMillis()
        val addresses = try {
            InetAddress.getAllByName(FIREBASE_AI_HOST).toList()
        } catch (e: Exception) {
            Log.e(TAG, "$DIAG_PREFIX [Step 1b/DNS] DNS resolution failed for $FIREBASE_AI_HOST", e)
            throw RadjaAiException(
                "Résolution DNS impossible pour $FIREBASE_AI_HOST (étape : DNS) : ${e.message ?: e::class.simpleName}.",
                e
            )
        }
        val ipv4List = addresses.filterIsInstance<Inet4Address>()
        val ipv6List = addresses.filterIsInstance<Inet6Address>()
        val dnsMs = System.currentTimeMillis() - tDns

        val ipv4Deferred = async(Dispatchers.IO) { probeTcpAddress(ipv4List.firstOrNull()) }
        val ipv6Deferred = async(Dispatchers.IO) { probeTcpAddress(ipv6List.firstOrNull()) }

        val appCheckDeferred = async(Dispatchers.IO) {
            val tAc = System.currentTimeMillis()
            try {
                val tokenResult = withTimeout(APP_CHECK_PROBE_TIMEOUT_MS) {
                    FirebaseAppCheck.getInstance().getAppCheckToken(false).await()
                }
                val ms = System.currentTimeMillis() - tAc
                val len = tokenResult.token.length
                Pair("OK(${ms}ms,len=$len)", null as String?)
            } catch (e: TimeoutCancellationException) {
                val ms = System.currentTimeMillis() - tAc
                Pair("TIMEOUT(${ms}ms)", null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val ms = System.currentTimeMillis() - tAc
                val msg = e.message.orEmpty()
                val fatal = if (msg.contains("403") || msg.contains("attestation", ignoreCase = true)) {
                    "Attestation App Check refusée (HTTP 403) lors de l'échange du jeton Debug. Enregistrez le jeton Debug dans Firebase Console ou relancez l'application."
                } else {
                    null
                }
                Pair("ERR(${ms}ms,${e::class.simpleName}:${msg.take(60)})", fatal)
            }
        }

        val authDeferred = async(Dispatchers.IO) {
            val tAuth = System.currentTimeMillis()
            try {
                val user = Firebase.auth.currentUser
                if (user == null) {
                    "NO_USER"
                } else {
                    val token = withTimeout(AUTH_PROBE_TIMEOUT_MS) {
                        user.getIdToken(false).await()
                    }
                    val ms = System.currentTimeMillis() - tAuth
                    "OK(${ms}ms,len=${token.token?.length ?: 0})"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "ERR(${e::class.simpleName})"
            }
        }

        val ipv4Probe = ipv4Deferred.await()
        val ipv6Probe = ipv6Deferred.await()
        val (appCheckStatus, appCheckFatal) = appCheckDeferred.await()
        val authStatus = authDeferred.await()

        val ipv4Ok = ipv4Probe.startsWith("OK")
        val ipv6Ok = ipv6Probe.startsWith("OK")
        if (ipv4Ok && !ipv6Ok) {
            Log.w(
                TAG,
                "$DIAG_PREFIX [Step 1c/TCP] IPv6 unreachable ($ipv6Probe) while IPv4 succeeded ($ipv4Probe); applying java.net.preferIPv4Stack=true"
            )
            runCatching {
                System.setProperty("java.net.preferIPv4Stack", "true")
                System.setProperty("java.net.preferIPv6Addresses", "false")
            }
        }

        val diag = PreflightDiagnostic(
            projectId = projectId,
            networkOnline = networkOnline,
            networkValidated = networkValidated,
            ipv4Count = ipv4List.size,
            ipv6Count = ipv6List.size,
            ipv4Probe = ipv4Probe,
            ipv6Probe = ipv6Probe,
            appCheckStatus = appCheckStatus,
            authStatus = authStatus,
            tcpReachable = ipv4Ok || ipv6Ok,
            appCheckFatalError = appCheckFatal
        )

        Log.i(
            TAG,
            "$DIAG_PREFIX [Step 2/Preflight] dns=${dnsMs}ms ${diag.toCompactSummary()}"
        )

        if (!diag.tcpReachable) {
            throw RadjaAiException(
                "Impossible d'établir une connexion TCP/443 vers $FIREBASE_AI_HOST (étape : Connexion réseau).\nDiagnostic : ${diag.toCompactSummary()}"
            )
        }

        if (appCheckFatal != null) {
            throw RadjaAiException("$appCheckFatal\nDiagnostic : ${diag.toCompactSummary()}")
        }

        cachedPreflight = System.currentTimeMillis() to diag
        diag
    }

    private suspend fun executeUnaryChatCall(
        model: GenerativeModel,
        modelName: String,
        sdkHistory: List<Content>,
        outgoing: Content,
        timeoutMs: Long,
        stepName: String
    ): String {
        return retryWithExponentialBackoff(
            onRetry = { nextAttempt, delayMs, err ->
                recordRateLimitIfApplicable(err)
                Log.w(
                    TAG,
                    "$DIAG_PREFIX [$stepName] Retry #$nextAttempt in ${delayMs}ms after ${err::class.simpleName}: ${err.message?.take(100)}"
                )
            }
        ) { attempt ->
            val t0 = System.currentTimeMillis()
            Log.i(
                TAG,
                "$DIAG_PREFIX [$stepName] Starting unary generateContent (model=$modelName, attempt=${attempt + 1}, history=${sdkHistory.size}, timeout=${timeoutMs}ms)"
            )
            val response = withTimeout(timeoutMs) {
                if (sdkHistory.isEmpty()) {
                    model.generateContent(outgoing)
                } else {
                    model.startChat(history = sdkHistory).sendMessage(outgoing)
                }
            }
            val elapsed = System.currentTimeMillis() - t0
            val text = response.text.orEmpty()
            Log.i(TAG, "$DIAG_PREFIX [$stepName] Completed in ${elapsed}ms (chars=${text.length})")
            text
        }
    }

    fun streamChatReply(
        history: List<ChatMessage>,
        userPrompt: String,
        attachedBitmap: Bitmap?,
        mode: AssistantMode,
        languageCode: String,
        userBio: String?
    ): Flow<String> = channelFlow {
        aiRequestMutex.withLock {
            enforceRateLimitCooldownIfNeeded()
            checkNetworkAvailableFast()

            val requestStartMs = System.currentTimeMillis()
            val primaryProfile = resolveChatGenerationProfile(
                userPrompt = userPrompt,
                mode = mode,
                hasImage = attachedBitmap != null,
                modelName = CHAT_MODEL_NAME
            )
            val primaryModel = getOrCreateChatModel(
                modelName = CHAT_MODEL_NAME,
                mode = mode,
                languageCode = languageCode,
                userBio = userBio,
                profile = primaryProfile
            )
            val sdkHistory = buildSdkHistory(history)
            val outgoing = buildOutgoingContent(userPrompt, attachedBitmap)

            val accumulated = StringBuilder()
            var streamStalledBeforeFirstChunk = false
            var currentStep = "Streaming SSE ($CHAT_MODEL_NAME)"
            var firstTokenMs: Long? = null

            try {
                retryWithExponentialBackoff(
                    shouldRetry = { err ->
                        accumulated.isEmpty() && isRetryableRateLimitOrTransientError(err)
                    },
                    onRetry = { nextAttempt, delayMs, err ->
                        recordRateLimitIfApplicable(err)
                        Log.w(
                            TAG,
                            "$DIAG_PREFIX [Step 3/StreamSSE] Rate-limit/transient retry #$nextAttempt in ${delayMs}ms (${err::class.simpleName}: ${err.message?.take(100)})"
                        )
                    }
                ) { attempt ->
                    streamStalledBeforeFirstChunk = false
                    val firstChunkArrived = CompletableDeferred<Unit>()

                    coroutineScope {
                        val streamJob = launch {
                            val tStreamStart = System.currentTimeMillis()
                            Log.i(
                                TAG,
                                "$DIAG_PREFIX [Step 3/StreamSSE] Opening stream (model=$CHAT_MODEL_NAME, depth=${primaryProfile.depth}, thinking=${primaryProfile.thinkingLevel.ordinal}, maxTokens=${primaryProfile.maxOutputTokens}, attempt=${attempt + 1}, history=${sdkHistory.size})"
                            )
                            val streamFlow = if (sdkHistory.isEmpty()) {
                                primaryModel.generateContentStream(outgoing)
                            } else {
                                primaryModel.startChat(history = sdkHistory).sendMessageStream(outgoing)
                            }
                            withTimeout(AI_TOTAL_TIMEOUT_MS) {
                                streamFlow.collect { chunk ->
                                    val piece = chunk.text.orEmpty()
                                    if (piece.isNotEmpty()) {
                                        if (!firstChunkArrived.isCompleted) {
                                            val ttft = System.currentTimeMillis() - tStreamStart
                                            firstTokenMs = ttft
                                            Log.i(
                                                TAG,
                                                "$DIAG_PREFIX [Step 3/StreamSSE] First token received in ${ttft}ms (totalFromCall=${System.currentTimeMillis() - requestStartMs}ms)"
                                            )
                                            firstChunkArrived.complete(Unit)
                                        }
                                        accumulated.append(piece)
                                        send(accumulated.toString())
                                    }
                                }
                            }
                            Log.i(
                                TAG,
                                "$DIAG_PREFIX [Step 3/StreamSSE] Completed in ${System.currentTimeMillis() - tStreamStart}ms (totalChars=${accumulated.length})"
                            )
                            if (!firstChunkArrived.isCompleted) {
                                firstChunkArrived.complete(Unit)
                            }
                        }

                        try {
                            withTimeout(STREAM_FIRST_CHUNK_TIMEOUT_MS) {
                                firstChunkArrived.await()
                            }
                        } catch (_: TimeoutCancellationException) {
                            if (accumulated.isEmpty() && streamJob.isActive) {
                                Log.w(
                                    TAG,
                                    "$DIAG_PREFIX [Step 3/StreamSSE] No SSE chunk within ${STREAM_FIRST_CHUNK_TIMEOUT_MS}ms; joining cancelled SSE before unary fallback."
                                )
                                streamStalledBeforeFirstChunk = true
                                streamJob.cancelAndJoin()
                            }
                        }

                        if (!streamStalledBeforeFirstChunk) {
                            try {
                                streamJob.join()
                            } catch (e: TimeoutCancellationException) {
                                if (accumulated.isNotBlank()) {
                                    Log.w(TAG, "$DIAG_PREFIX [Step 3/StreamSSE] Hit 60s total cap after partial output; keeping reply.", e)
                                } else {
                                    throw e
                                }
                            }
                        }
                    }
                }

                if (streamStalledBeforeFirstChunk && accumulated.isEmpty()) {
                    currentStep = "Requête unaire ($CHAT_MODEL_NAME)"
                    val unaryText = try {
                        executeUnaryChatCall(
                            model = primaryModel,
                            modelName = CHAT_MODEL_NAME,
                            sdkHistory = sdkHistory,
                            outgoing = outgoing,
                            timeoutMs = FALLBACK_UNARY_TIMEOUT_MS,
                            stepName = "Step 4/UnaryPrimary"
                        )
                    } catch (unaryErr: Exception) {
                        if (unaryErr is CancellationException && unaryErr !is TimeoutCancellationException) {
                            throw unaryErr
                        }
                        recordRateLimitIfApplicable(unaryErr)
                        if (!shouldRetryWithFallbackModel(unaryErr)) {
                            throw unaryErr
                        }
                        Log.w(
                            TAG,
                            "$DIAG_PREFIX [Step 4/UnaryPrimary] Failed (${unaryErr::class.simpleName}: ${unaryErr.message}); retrying with $CHAT_FALLBACK_MODEL_NAME",
                            unaryErr
                        )
                        currentStep = "Requête de secours ($CHAT_FALLBACK_MODEL_NAME)"
                        val fallbackProfile = resolveChatGenerationProfile(
                            userPrompt = userPrompt,
                            mode = mode,
                            hasImage = attachedBitmap != null,
                            modelName = CHAT_FALLBACK_MODEL_NAME
                        )
                        val fallbackModel = getOrCreateChatModel(
                            modelName = CHAT_FALLBACK_MODEL_NAME,
                            mode = mode,
                            languageCode = languageCode,
                            userBio = userBio,
                            profile = fallbackProfile
                        )
                        executeUnaryChatCall(
                            model = fallbackModel,
                            modelName = CHAT_FALLBACK_MODEL_NAME,
                            sdkHistory = sdkHistory,
                            outgoing = outgoing,
                            timeoutMs = FALLBACK_LITE_TIMEOUT_MS,
                            stepName = "Step 5/UnarySecondaryFallback"
                        )
                    }

                    if (unaryText.isNotBlank()) {
                        accumulated.append(unaryText)
                        send(unaryText)
                    }
                }

                if (accumulated.isBlank()) {
                    val diagSummary = runPreflightDiagnosticSafe(CHAT_MODEL_NAME)
                    throw RadjaAiException(
                        "Le modèle Gemini ($CHAT_MODEL_NAME) a renvoyé une réponse vide." +
                            (diagSummary?.let { "\nDiagnostic : $it" }.orEmpty())
                    )
                }

                Log.i(
                    TAG,
                    "$DIAG_PREFIX [Perf] Done total=${System.currentTimeMillis() - requestStartMs}ms ttft=${firstTokenMs ?: -1}ms chars=${accumulated.length}"
                )
            } catch (e: TimeoutCancellationException) {
                if (accumulated.isNotBlank()) {
                    Log.w(TAG, "$DIAG_PREFIX Chat timed out after partial output; preserving received reply.", e)
                    return@withLock
                }
                val diagSummary = runPreflightDiagnosticSafe(CHAT_MODEL_NAME)
                Log.e(
                    TAG,
                    "$DIAG_PREFIX [FAILED step=$currentStep totalMs=${System.currentTimeMillis() - requestStartMs}] $diagSummary",
                    e
                )
                throw RadjaAiException(
                    mapAiExceptionToUserMessage(e, failedStep = currentStep, diagnosticSummary = diagSummary),
                    e
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                recordRateLimitIfApplicable(e)
                if (e is RadjaAiException) throw e
                val diagSummary = runPreflightDiagnosticSafe(CHAT_MODEL_NAME)
                Log.e(
                    TAG,
                    "$DIAG_PREFIX [FAILED step=$currentStep err=${e::class.simpleName}: ${e.message}] $diagSummary",
                    e
                )
                if (isQuotaOrRateLimitError(e) || (e is FirebaseAIException && !shouldRetryUnaryOnStreamError(e))) {
                    throw RadjaAiException(
                        mapAiExceptionToUserMessage(e, failedStep = currentStep, diagnosticSummary = diagSummary),
                        e
                    )
                }
                if (accumulated.isEmpty() && shouldRetryUnaryOnStreamError(e)) {
                    currentStep = "Requête unaire après erreur stream ($CHAT_MODEL_NAME)"
                    Log.w(TAG, "$DIAG_PREFIX [Step 4/UnaryAfterStreamError] Retrying via unary generateContent/sendMessage", e)
                    try {
                        val unaryText = executeUnaryChatCall(
                            model = primaryModel,
                            modelName = CHAT_MODEL_NAME,
                            sdkHistory = sdkHistory,
                            outgoing = outgoing,
                            timeoutMs = FALLBACK_UNARY_TIMEOUT_MS,
                            stepName = "Step 4/UnaryAfterError"
                        )
                        if (unaryText.isNotBlank()) {
                            send(unaryText)
                            return@withLock
                        }
                    } catch (fallbackError: CancellationException) {
                        if (fallbackError is TimeoutCancellationException) {
                            throw RadjaAiException(
                                mapAiExceptionToUserMessage(
                                    fallbackError,
                                    failedStep = currentStep,
                                    diagnosticSummary = diagSummary
                                ),
                                fallbackError
                            )
                        }
                        throw fallbackError
                    } catch (fallbackError: Exception) {
                        recordRateLimitIfApplicable(fallbackError)
                        Log.e(
                            TAG,
                            "$DIAG_PREFIX [FAILED step=$currentStep err=${fallbackError::class.simpleName}] $diagSummary",
                            fallbackError
                        )
                        if (shouldRetryWithFallbackModel(fallbackError)) {
                            try {
                                currentStep = "Requête de secours ($CHAT_FALLBACK_MODEL_NAME)"
                                val fallbackProfile = resolveChatGenerationProfile(
                                    userPrompt = userPrompt,
                                    mode = mode,
                                    hasImage = attachedBitmap != null,
                                    modelName = CHAT_FALLBACK_MODEL_NAME
                                )
                                val fallbackModel = getOrCreateChatModel(
                                    modelName = CHAT_FALLBACK_MODEL_NAME,
                                    mode = mode,
                                    languageCode = languageCode,
                                    userBio = userBio,
                                    profile = fallbackProfile
                                )
                                val fallbackText = executeUnaryChatCall(
                                    model = fallbackModel,
                                    modelName = CHAT_FALLBACK_MODEL_NAME,
                                    sdkHistory = sdkHistory,
                                    outgoing = outgoing,
                                    timeoutMs = FALLBACK_LITE_TIMEOUT_MS,
                                    stepName = "Step 5/UnarySecondaryFallback"
                                )
                                if (fallbackText.isNotBlank()) {
                                    send(fallbackText)
                                    return@withLock
                                }
                            } catch (secondaryError: CancellationException) {
                                if (secondaryError is TimeoutCancellationException) {
                                    throw RadjaAiException(
                                        mapAiExceptionToUserMessage(
                                            secondaryError,
                                            failedStep = currentStep,
                                            diagnosticSummary = diagSummary
                                        ),
                                        secondaryError
                                    )
                                }
                                throw secondaryError
                            } catch (secondaryError: Exception) {
                                recordRateLimitIfApplicable(secondaryError)
                                Log.e(TAG, "$DIAG_PREFIX [FAILED step=$currentStep] Secondary fallback failed", secondaryError)
                                throw RadjaAiException(
                                    mapAiExceptionToUserMessage(
                                        secondaryError,
                                        failedStep = currentStep,
                                        diagnosticSummary = diagSummary
                                    ),
                                    secondaryError
                                )
                            }
                        }
                        throw RadjaAiException(
                            mapAiExceptionToUserMessage(
                                fallbackError,
                                failedStep = currentStep,
                                diagnosticSummary = diagSummary
                            ),
                            fallbackError
                        )
                    }
                }
                throw RadjaAiException(
                    mapAiExceptionToUserMessage(e, failedStep = currentStep, diagnosticSummary = diagSummary),
                    e
                )
            }
        }
    }.flowOn(Dispatchers.IO)

    private fun shouldRetryWithFallbackModel(error: Throwable): Boolean {
        if (isQuotaOrRateLimitError(error) || isAuthOrAppCheckError(error)) {
            return false
        }
        if (error is TimeoutCancellationException || error is RequestTimeoutException || error is SocketTimeoutException) {
            return true
        }
        return when (error) {
            is ServiceDisabledException,
            is APINotConfiguredException,
            is InvalidAPIKeyException,
            is PromptBlockedException,
            is ContentBlockedException,
            is UnsupportedUserLocationException,
            is InvalidLocationException -> false
            else -> true
        }
    }

    private fun shouldRetryUnaryOnStreamError(error: Throwable): Boolean {
        if (isQuotaOrRateLimitError(error) || isAuthOrAppCheckError(error)) {
            return false
        }
        return when (error) {
            is ServiceDisabledException,
            is APINotConfiguredException,
            is InvalidAPIKeyException,
            is PromptBlockedException,
            is ContentBlockedException,
            is UnsupportedUserLocationException,
            is InvalidLocationException -> false
            else -> true
        }
    }

    suspend fun generateImage(
        prompt: String,
        aspectRatio: ImageAspectRatio
    ): Bitmap = withContext(Dispatchers.IO) {
        aiRequestMutex.withLock {
            enforceRateLimitCooldownIfNeeded()
            checkNetworkAvailableFast()

            val model = getOrCreateImageModel(aspectRatio)
            val cappedPrompt = limitPromptLength(prompt, MAX_CURRENT_PROMPT_CHARS)
            val step = "Génération d'image ($IMAGE_MODEL_NAME)"
            val t0 = System.currentTimeMillis()

            try {
                retryWithExponentialBackoff(
                    onRetry = { nextAttempt, delayMs, err ->
                        recordRateLimitIfApplicable(err)
                        Log.w(
                            TAG,
                            "$DIAG_PREFIX [Step 3/ImageGen] Rate-limit/transient retry #$nextAttempt in ${delayMs}ms (${err::class.simpleName})"
                        )
                    }
                ) { attempt ->
                    Log.i(
                        TAG,
                        "$DIAG_PREFIX [Step 3/ImageGen] Starting generateContent(model=$IMAGE_MODEL_NAME, attempt=${attempt + 1}, ratio=${aspectRatio.label})"
                    )
                    withTimeout(AI_TOTAL_TIMEOUT_MS) {
                        val response = model.generateContent(cappedPrompt)
                        val imagePart = response.candidates.firstOrNull()
                            ?.content?.parts?.filterIsInstance<ImagePart>()
                            ?.firstOrNull()
                        val bmp = imagePart?.image
                            ?: throw RadjaAiException("Aucune image générée par le modèle ($IMAGE_MODEL_NAME).")
                        Log.i(TAG, "$DIAG_PREFIX [Step 3/ImageGen] Completed in ${System.currentTimeMillis() - t0}ms")
                        bmp
                    }
                }
            } catch (e: TimeoutCancellationException) {
                val diagSummary = runPreflightDiagnosticSafe(IMAGE_MODEL_NAME)
                Log.e(TAG, "$DIAG_PREFIX [FAILED step=$step] $diagSummary", e)
                throw RadjaAiException(
                    mapAiExceptionToUserMessage(e, failedStep = step, diagnosticSummary = diagSummary),
                    e
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                recordRateLimitIfApplicable(e)
                if (e is RadjaAiException) throw e
                val diagSummary = runPreflightDiagnosticSafe(IMAGE_MODEL_NAME)
                Log.e(TAG, "$DIAG_PREFIX [FAILED step=$step] $diagSummary", e)
                throw RadjaAiException(
                    mapAiExceptionToUserMessage(e, failedStep = step, diagnosticSummary = diagSummary),
                    e
                )
            }
        }
    }
}
