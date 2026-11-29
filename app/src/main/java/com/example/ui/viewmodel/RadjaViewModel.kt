package com.example.ui.viewmodel

import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.core.ImageStorageHelper
import com.example.core.VoiceListeningState
import com.example.core.VoiceManager
import com.example.data.model.AssistantMode
import com.example.data.model.ChatMessage
import com.example.data.model.Conversation
import com.example.data.model.ImageAspectRatio
import com.example.data.model.UserProfile
import com.example.data.repository.FirestoreRepository
import com.example.data.repository.RadjaAiRepository
import com.example.data.repository.mapAiExceptionToUserMessage
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

private const val TAG = "RadjaViewModel"

sealed interface UiState<out T> {
    data object Loading : UiState<Nothing>
    data class Success<T>(val data: T) : UiState<T>
    data class Error(val message: String) : UiState<Nothing>
}

sealed interface ImageGenUiState {
    data object Idle : ImageGenUiState
    data object Loading : ImageGenUiState
    data class Success(val prompt: String, val bitmap: Bitmap, val fileName: String) : ImageGenUiState
    data class Error(val message: String) : ImageGenUiState
}

data class GeneratedImageItem(
    val fileName: String,
    val prompt: String,
    val bitmap: Bitmap
)

@OptIn(ExperimentalCoroutinesApi::class)
class RadjaViewModel(
    private val firestoreRepository: FirestoreRepository,
    private val aiRepository: RadjaAiRepository,
    private val imageStorageHelper: ImageStorageHelper,
    private val voiceManager: VoiceManager,
    private val currentUserId: String
) : ViewModel() {

    val userProfile: StateFlow<UiState<UserProfile?>> =
        firestoreRepository.observeUserProfile(currentUserId)
            .map<UserProfile?, UiState<UserProfile?>> { UiState.Success(it) }
            .catch { error ->
                val firestoreError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreError == null && error is CancellationException) throw error
                val rootError = firestoreError ?: error
                Log.w(TAG, "Error observing profile", rootError)
                emit(UiState.Error(rootError.message ?: "Impossible de charger le profil."))
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000L),
                initialValue = UiState.Loading
            )

    val conversationsState: StateFlow<UiState<List<Conversation>>> =
        firestoreRepository.observeConversations(currentUserId)
            .map<List<Conversation>, UiState<List<Conversation>>> { UiState.Success(it) }
            .catch { error ->
                val firestoreError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreError == null && error is CancellationException) throw error
                val rootError = firestoreError ?: error
                Log.w(TAG, "Error observing conversations", rootError)
                emit(UiState.Error(rootError.message ?: "Impossible de charger l'historique."))
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000L),
                initialValue = UiState.Loading
            )

    private val _activeConversationId = MutableStateFlow<String?>(null)
    val activeConversationId: StateFlow<String?> = _activeConversationId.asStateFlow()

    val messagesState: StateFlow<UiState<List<ChatMessage>>> =
        _activeConversationId
            .flatMapLatest { convId ->
                if (convId == null) {
                    flowOf<UiState<List<ChatMessage>>>(UiState.Success(emptyList()))
                } else {
                    firestoreRepository.observeMessages(currentUserId, convId)
                        .map<List<ChatMessage>, UiState<List<ChatMessage>>> { UiState.Success(it) }
                        .catch { error ->
                            val firestoreError = generateSequence(error) { it.cause }
                                .filterIsInstance<FirebaseFirestoreException>()
                                .firstOrNull()
                            if (firestoreError == null && error is CancellationException) throw error
                            val rootError = firestoreError ?: error
                            Log.w(TAG, "Error observing messages", rootError)
                            emit(UiState.Error(rootError.message ?: "Impossible de charger les messages."))
                        }
                }
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000L),
                initialValue = UiState.Success(emptyList())
            )

    private val _selectedMode = MutableStateFlow(AssistantMode.GENERAL)
    val selectedMode: StateFlow<AssistantMode> = _selectedMode.asStateFlow()

    private val _composerText = MutableStateFlow("")
    val composerText: StateFlow<String> = _composerText.asStateFlow()

    private val _attachedBitmap = MutableStateFlow<Bitmap?>(null)
    val attachedBitmap: StateFlow<Bitmap?> = _attachedBitmap.asStateFlow()

    private val _pendingUserMessage = MutableStateFlow<ChatMessage?>(null)
    val pendingUserMessage: StateFlow<ChatMessage?> = _pendingUserMessage.asStateFlow()

    private val _isGeneratingReply = MutableStateFlow(false)
    val isGeneratingReply: StateFlow<Boolean> = _isGeneratingReply.asStateFlow()

    private val _streamingReplyText = MutableStateFlow("")
    val streamingReplyText: StateFlow<String> = _streamingReplyText.asStateFlow()

    private val _lastFirstTokenLatencyMs = MutableStateFlow<Long?>(null)
    val lastFirstTokenLatencyMs: StateFlow<Long?> = _lastFirstTokenLatencyMs.asStateFlow()

    private val _chatError = MutableStateFlow<String?>(null)
    val chatError: StateFlow<String?> = _chatError.asStateFlow()

    private val _canRetryLastMessage = MutableStateFlow(false)
    val canRetryLastMessage: StateFlow<Boolean> = _canRetryLastMessage.asStateFlow()

    private val _imageGenState = MutableStateFlow<ImageGenUiState>(ImageGenUiState.Idle)
    val imageGenState: StateFlow<ImageGenUiState> = _imageGenState.asStateFlow()

    private val _recentImages = MutableStateFlow<List<GeneratedImageItem>>(emptyList())
    val recentImages: StateFlow<List<GeneratedImageItem>> = _recentImages.asStateFlow()

    private val _voiceConversationActive = MutableStateFlow(false)
    val voiceConversationActive: StateFlow<Boolean> = _voiceConversationActive.asStateFlow()

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    private val _loadedBitmaps = MutableStateFlow<Map<String, Bitmap>>(emptyMap())
    val loadedBitmaps: StateFlow<Map<String, Bitmap>> = _loadedBitmaps.asStateFlow()

    val listeningState: StateFlow<VoiceListeningState> = voiceManager.listeningState
    val speakingMessageId: StateFlow<String?> = voiceManager.speakingMessageId

    private var activeGenerationJob: Job? = null
    private var activeImageJob: Job? = null
    private var lastFailedRequest: PendingAiRequest? = null

    private data class PendingAiRequest(
        val conversationId: String?,
        val prompt: String,
        val bitmap: Bitmap?,
        val mode: AssistantMode,
        val speakReplyWhenDone: Boolean
    )

    init {
        viewModelScope.launch {
            val firebaseUser = Firebase.auth.currentUser
            if (firebaseUser != null && firebaseUser.uid == currentUserId) {
                firestoreRepository.ensureUserProfile(firebaseUser)
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            aiRepository.warmUpConnection()
        }
    }

    fun selectMode(mode: AssistantMode) {
        _selectedMode.value = mode
    }

    fun updateComposerText(text: String) {
        _composerText.value = text
    }

    fun clearChatError() {
        _chatError.value = null
        _canRetryLastMessage.value = false
    }

    fun clearSnackbar() {
        _snackbarMessage.value = null
    }

    fun showMessage(msg: String) {
        _snackbarMessage.value = msg
    }

    fun startNewConversation(mode: AssistantMode = AssistantMode.GENERAL) {
        activeGenerationJob?.cancel()
        lastFailedRequest = null
        _canRetryLastMessage.value = false
        _pendingUserMessage.value = null
        _isGeneratingReply.value = false
        _streamingReplyText.value = ""
        _lastFirstTokenLatencyMs.value = null
        _chatError.value = null
        _attachedBitmap.value = null
        _activeConversationId.value = null
        _selectedMode.value = mode
        voiceManager.stopSpeaking()
    }

    fun openConversation(conversation: Conversation) {
        activeGenerationJob?.cancel()
        lastFailedRequest = null
        _canRetryLastMessage.value = false
        _pendingUserMessage.value = null
        _isGeneratingReply.value = false
        _streamingReplyText.value = ""
        _lastFirstTokenLatencyMs.value = null
        _chatError.value = null
        _attachedBitmap.value = null
        _activeConversationId.value = conversation.id
        _selectedMode.value = conversation.assistantMode()
    }

    fun attachImageFromUri(uri: Uri) {
        viewModelScope.launch {
            val bmp = imageStorageHelper.decodeScaledBitmapFromUri(uri)
            if (bmp != null) {
                _attachedBitmap.value = bmp
            } else {
                _snackbarMessage.value = "Impossible de lire l'image sélectionnée."
            }
        }
    }

    fun clearAttachedImage() {
        _attachedBitmap.value = null
    }

    fun loadMessageBitmapIfNeeded(fileName: String?) {
        if (fileName.isNullOrBlank()) return
        if (_loadedBitmaps.value.containsKey(fileName)) return
        viewModelScope.launch {
            val bmp = imageStorageHelper.loadBitmap(fileName)
            if (bmp != null) {
                _loadedBitmaps.value = _loadedBitmaps.value + (fileName to bmp)
            }
        }
    }

    fun sendMessage(
        overridePrompt: String? = null,
        overrideMode: AssistantMode? = null,
        speakReplyWhenDone: Boolean = false
    ) {
        val promptText = (overridePrompt ?: _composerText.value).trim()
        val bitmapToSend = _attachedBitmap.value
        if (promptText.isEmpty() && bitmapToSend == null) return
        if (_isGeneratingReply.value || activeGenerationJob?.isActive == true) return

        val sendStartedAtMs = System.currentTimeMillis()
        val mode = overrideMode ?: _selectedMode.value
        if (overrideMode != null) {
            _selectedMode.value = overrideMode
        }

        val currentMessages = (messagesState.value as? UiState.Success)?.data ?: emptyList()
        val profile = (userProfile.value as? UiState.Success)?.data
        val languageCode = profile?.preferredLanguage ?: "fr"
        val userBio = profile?.bio

        val displayUserPrompt = promptText.ifBlank { "Analyse cette image." }
        val existingConvId = _activeConversationId.value
        val targetConversationId = existingConvId ?: firestoreRepository.allocateConversationId()
        val isNewConversation = existingConvId == null

        if (isNewConversation) {
            _activeConversationId.value = targetConversationId
        }

        lastFailedRequest = PendingAiRequest(
            conversationId = targetConversationId,
            prompt = displayUserPrompt,
            bitmap = bitmapToSend,
            mode = mode,
            speakReplyWhenDone = speakReplyWhenDone
        )

        _pendingUserMessage.value = ChatMessage(
            id = "pending_user_$sendStartedAtMs",
            userId = currentUserId,
            conversationId = targetConversationId,
            role = "user",
            content = displayUserPrompt,
            mode = mode.wireKey
        )

        _composerText.value = ""
        _attachedBitmap.value = null
        _chatError.value = null
        _canRetryLastMessage.value = false
        _isGeneratingReply.value = true
        _streamingReplyText.value = ""
        _lastFirstTokenLatencyMs.value = null

        activeGenerationJob = viewModelScope.launch {
            // Persist user message to Firestore concurrently so Gemini streaming begins immediately at t = 0ms.
            val userSaveDeferred = async(Dispatchers.IO) {
                val savedImageFileName = if (bitmapToSend != null) {
                    val fileName = imageStorageHelper.saveBitmap(bitmapToSend)
                    _loadedBitmaps.value = _loadedBitmaps.value + (fileName to bitmapToSend)
                    fileName
                } else null

                if (isNewConversation) {
                    val title = displayUserPrompt.replace("\n", " ").take(48)
                    firestoreRepository.createConversationWithIdAndFirstMessage(
                        conversationId = targetConversationId,
                        title = title,
                        mode = mode,
                        content = displayUserPrompt,
                        imageFileName = savedImageFileName
                    )
                } else {
                    firestoreRepository.addMessageAndUpdateConversation(
                        conversationId = targetConversationId,
                        role = "user",
                        content = displayUserPrompt,
                        mode = mode,
                        imageFileName = savedImageFileName
                    )
                }
            }

            try {
                Log.i(
                    TAG,
                    "[RADJA_AI_DIAG] Dispatching Gemini streamChatReply immediately (conv=$targetConversationId, mode=${mode.wireKey}, historySize=${currentMessages.size})"
                )

                streamAndSaveModelReply(
                    targetConversationId = targetConversationId,
                    history = currentMessages,
                    userPrompt = displayUserPrompt,
                    attachedBitmap = bitmapToSend,
                    mode = mode,
                    languageCode = languageCode,
                    userBio = userBio,
                    speakReplyWhenDone = speakReplyWhenDone,
                    voiceAutoRead = profile?.voiceAutoRead == true,
                    requestStartedAtMs = sendStartedAtMs,
                    ensureUserMessageSaved = {
                        val userSaveResult = userSaveDeferred.await()
                        userSaveResult.onFailure { err ->
                            Log.w(TAG, "User message Firestore save failed during parallel dispatch", err)
                        }
                        userSaveResult.isSuccess
                    }
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "[RADJA_AI_DIAG] Failed generating AI reply", e)
                val userSaveOk = runCatching { userSaveDeferred.await().isSuccess }.getOrDefault(false)
                if (!userSaveOk) {
                    lastFailedRequest = lastFailedRequest?.copy(conversationId = null)
                }
                _chatError.value = mapAiExceptionToUserMessage(e)
                _canRetryLastMessage.value = lastFailedRequest != null
            } finally {
                _pendingUserMessage.value = null
                _isGeneratingReply.value = false
                _streamingReplyText.value = ""
            }
        }
    }

    fun retryLastMessage() {
        val pending = lastFailedRequest ?: return
        if (_isGeneratingReply.value || activeGenerationJob?.isActive == true) return

        val existingConvId = pending.conversationId
        if (existingConvId == null || _activeConversationId.value != existingConvId) {
            if (pending.bitmap != null) {
                _attachedBitmap.value = pending.bitmap
            }
            sendMessage(
                overridePrompt = pending.prompt,
                overrideMode = pending.mode,
                speakReplyWhenDone = pending.speakReplyWhenDone
            )
            return
        }

        val retryStartedAtMs = System.currentTimeMillis()
        val currentMessages = (messagesState.value as? UiState.Success)?.data ?: emptyList()
        val profile = (userProfile.value as? UiState.Success)?.data
        val languageCode = profile?.preferredLanguage ?: "fr"
        val userBio = profile?.bio

        _chatError.value = null
        _canRetryLastMessage.value = false
        _isGeneratingReply.value = true
        _streamingReplyText.value = ""
        _lastFirstTokenLatencyMs.value = null

        activeGenerationJob = viewModelScope.launch {
            try {
                streamAndSaveModelReply(
                    targetConversationId = existingConvId,
                    history = currentMessages,
                    userPrompt = pending.prompt,
                    attachedBitmap = pending.bitmap,
                    mode = pending.mode,
                    languageCode = languageCode,
                    userBio = userBio,
                    speakReplyWhenDone = pending.speakReplyWhenDone,
                    voiceAutoRead = profile?.voiceAutoRead == true,
                    requestStartedAtMs = retryStartedAtMs,
                    ensureUserMessageSaved = { true }
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Retry failed generating AI reply", e)
                _chatError.value = mapAiExceptionToUserMessage(e)
                _canRetryLastMessage.value = true
            } finally {
                _isGeneratingReply.value = false
                _streamingReplyText.value = ""
            }
        }
    }

    private suspend fun streamAndSaveModelReply(
        targetConversationId: String,
        history: List<ChatMessage>,
        userPrompt: String,
        attachedBitmap: Bitmap?,
        mode: AssistantMode,
        languageCode: String,
        userBio: String?,
        speakReplyWhenDone: Boolean,
        voiceAutoRead: Boolean,
        requestStartedAtMs: Long,
        ensureUserMessageSaved: suspend () -> Boolean
    ) {
        var finalReply = ""
        var firstTokenRecorded = false
        aiRepository.streamChatReply(
            history = history,
            userPrompt = userPrompt,
            attachedBitmap = attachedBitmap,
            mode = mode,
            languageCode = languageCode,
            userBio = userBio
        ).collect { accumulated ->
            if (!firstTokenRecorded && accumulated.isNotBlank()) {
                firstTokenRecorded = true
                val ttftMs = (System.currentTimeMillis() - requestStartedAtMs).coerceAtLeast(1L)
                _lastFirstTokenLatencyMs.value = ttftMs
                Log.i(TAG, "[RADJA_AI_DIAG] [Perf] UI first token latency=${ttftMs}ms")
            }
            finalReply = accumulated
            _streamingReplyText.value = accumulated
        }

        if (finalReply.isNotBlank()) {
            lastFailedRequest = null
            _canRetryLastMessage.value = false
            val userSaved = ensureUserMessageSaved()
            _pendingUserMessage.value = null
            if (userSaved) {
                val saveReplyResult = firestoreRepository.addMessageAndUpdateConversation(
                    conversationId = targetConversationId,
                    role = "model",
                    content = finalReply,
                    mode = mode
                )
                saveReplyResult.onFailure { err ->
                    _snackbarMessage.value = "Réponse affichée mais non enregistrée : ${err.localizedMessage}"
                }
            } else {
                _snackbarMessage.value = "Réponse reçue, mais la sauvegarde Firestore a échoué."
            }

            if (speakReplyWhenDone || _voiceConversationActive.value || voiceAutoRead) {
                voiceManager.speak(
                    messageId = "reply_${System.currentTimeMillis()}",
                    text = finalReply,
                    languageCode = languageCode
                )
            }
        }
    }

    fun stopGeneration() {
        activeGenerationJob?.cancel()
        _pendingUserMessage.value = null
        _isGeneratingReply.value = false
        _streamingReplyText.value = ""
    }

    fun generateAiImage(prompt: String, aspectRatio: ImageAspectRatio) {
        val cleanPrompt = prompt.trim()
        if (cleanPrompt.isEmpty()) {
            _imageGenState.value = ImageGenUiState.Error("Veuillez saisir une description pour l'image.")
            return
        }
        if (_imageGenState.value is ImageGenUiState.Loading || activeImageJob?.isActive == true) {
            return
        }
        activeImageJob = viewModelScope.launch {
            _imageGenState.value = ImageGenUiState.Loading
            try {
                val bitmap = aiRepository.generateImage(cleanPrompt, aspectRatio)
                val fileName = imageStorageHelper.saveBitmap(bitmap)
                _loadedBitmaps.value = _loadedBitmaps.value + (fileName to bitmap)
                _recentImages.value = listOf(
                    GeneratedImageItem(fileName = fileName, prompt = cleanPrompt, bitmap = bitmap)
                ) + _recentImages.value
                _imageGenState.value = ImageGenUiState.Success(cleanPrompt, bitmap, fileName)

                val convResult = firestoreRepository.createConversationWithFirstMessage(
                    title = "Image : ${cleanPrompt.take(36)}",
                    mode = AssistantMode.IMAGE,
                    content = "Prompt image (${aspectRatio.label}) : $cleanPrompt",
                    imageFileName = fileName
                )
                convResult.onSuccess { convId ->
                    firestoreRepository.addMessageAndUpdateConversation(
                        conversationId = convId,
                        role = "model",
                        content = "Image générée avec succès ($cleanPrompt).",
                        mode = AssistantMode.IMAGE,
                        imageFileName = fileName
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "[RADJA_AI_DIAG] Image generation error", e)
                _imageGenState.value = ImageGenUiState.Error(
                    mapAiExceptionToUserMessage(e)
                )
            }
        }
    }

    fun startVoiceDictation(autoSend: Boolean = false) {
        val profile = (userProfile.value as? UiState.Success)?.data
        val langTag = if (profile?.preferredLanguage == "en") "en-US" else "fr-FR"
        voiceManager.stopSpeaking()
        voiceManager.startListening(languageTag = langTag) { recognizedText ->
            if (autoSend) {
                sendMessage(overridePrompt = recognizedText, speakReplyWhenDone = true)
            } else {
                val current = _composerText.value
                _composerText.value = if (current.isBlank()) recognizedText else "$current $recognizedText"
            }
        }
    }

    fun stopVoiceDictation() {
        voiceManager.stopListening()
    }

    fun clearVoiceError() {
        voiceManager.clearListeningError()
    }

    fun toggleVoiceConversationMode(enabled: Boolean) {
        _voiceConversationActive.value = enabled
        if (!enabled) {
            voiceManager.stopListening()
            voiceManager.stopSpeaking()
        }
    }

    fun toggleReadMessage(messageId: String, text: String) {
        val profile = (userProfile.value as? UiState.Success)?.data
        val lang = profile?.preferredLanguage ?: "fr"
        if (voiceManager.speakingMessageId.value == messageId) {
            voiceManager.stopSpeaking()
        } else {
            voiceManager.speak(messageId, text, lang)
        }
    }

    fun stopSpeaking() {
        voiceManager.stopSpeaking()
    }

    fun togglePinConversation(conversation: Conversation) {
        viewModelScope.launch {
            val res = firestoreRepository.togglePinConversation(conversation.id, !conversation.pinned)
            res.onFailure {
                _snackbarMessage.value = "Impossible de mettre à jour l'épingle."
            }
        }
    }

    fun renameConversation(conversationId: String, newTitle: String) {
        viewModelScope.launch {
            val res = firestoreRepository.renameConversation(conversationId, newTitle)
            res.onSuccess {
                _snackbarMessage.value = "Conversation renommée."
            }.onFailure { err ->
                _snackbarMessage.value = err.localizedMessage ?: "Échec du renommage."
            }
        }
    }

    fun deleteConversation(conversationId: String) {
        viewModelScope.launch {
            val res = firestoreRepository.deleteConversation(conversationId)
            res.onSuccess {
                if (_activeConversationId.value == conversationId) {
                    _activeConversationId.value = null
                }
                _snackbarMessage.value = "Conversation supprimée."
            }.onFailure { err ->
                _snackbarMessage.value = err.localizedMessage ?: "Échec de la suppression."
            }
        }
    }

    fun updateUserProfile(
        displayName: String,
        bio: String,
        preferredLanguage: String,
        voiceAutoRead: Boolean
    ) {
        viewModelScope.launch {
            val res = firestoreRepository.updateUserProfile(
                displayName = displayName,
                bio = bio,
                preferredLanguage = preferredLanguage,
                voiceAutoRead = voiceAutoRead
            )
            res.onSuccess {
                _snackbarMessage.value = "Profil mis à jour."
            }.onFailure { err ->
                _snackbarMessage.value = err.localizedMessage ?: "Échec de la mise à jour du profil."
            }
        }
    }

    fun createShareUriForBitmap(bitmap: Bitmap, onUriReady: (Uri) -> Unit) {
        viewModelScope.launch {
            val uri = imageStorageHelper.createShareUriFromBitmap(bitmap)
            onUriReady(uri)
        }
    }

    fun stopAllVoiceAndAudio() {
        voiceManager.stopListening()
        voiceManager.stopSpeaking()
    }

    override fun onCleared() {
        super.onCleared()
        voiceManager.release()
    }

    companion object {
        fun provideFactory(
            firestoreRepository: FirestoreRepository,
            aiRepository: RadjaAiRepository,
            imageStorageHelper: ImageStorageHelper,
            voiceManager: VoiceManager,
            currentUserId: String
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                RadjaViewModel(
                    firestoreRepository = firestoreRepository,
                    aiRepository = aiRepository,
                    imageStorageHelper = imageStorageHelper,
                    voiceManager = voiceManager,
                    currentUserId = currentUserId
                )
            }
        }
    }
}
