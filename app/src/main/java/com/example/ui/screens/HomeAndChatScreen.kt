package com.example.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.core.VoiceListeningState
import com.example.data.model.AssistantMode
import com.example.data.model.Conversation
import com.example.data.model.DEFAULT_PROMPT_SUGGESTIONS
import com.example.data.model.PromptSuggestion
import com.example.ui.components.AssistantMessageBubble
import com.example.ui.components.ChatComposerBar
import com.example.ui.components.UserMessageBubble
import com.example.ui.components.VoiceListeningBanner
import com.example.ui.components.modeIcon
import com.example.ui.theme.CosmicCyan
import com.example.ui.theme.ElectricPurple
import com.example.ui.theme.IndigoPulse
import com.example.ui.theme.LuminousViolet
import com.example.ui.theme.MidnightDeep
import com.example.ui.theme.RadjaBrushes
import com.example.ui.viewmodel.RadjaViewModel
import com.example.ui.viewmodel.UiState

@Composable
fun HomeAndChatScreen(
    viewModel: RadjaViewModel,
    onOpenImageStudio: () -> Unit,
    onOpenHistory: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current

    val profileState by viewModel.userProfile.collectAsStateWithLifecycle()
    val conversationsState by viewModel.conversationsState.collectAsStateWithLifecycle()
    val activeConversationId by viewModel.activeConversationId.collectAsStateWithLifecycle()
    val messagesState by viewModel.messagesState.collectAsStateWithLifecycle()
    val selectedMode by viewModel.selectedMode.collectAsStateWithLifecycle()
    val composerText by viewModel.composerText.collectAsStateWithLifecycle()
    val attachedBitmap by viewModel.attachedBitmap.collectAsStateWithLifecycle()
    val pendingUserMessage by viewModel.pendingUserMessage.collectAsStateWithLifecycle()
    val isGenerating by viewModel.isGeneratingReply.collectAsStateWithLifecycle()
    val streamingReply by viewModel.streamingReplyText.collectAsStateWithLifecycle()
    val lastFirstTokenLatencyMs by viewModel.lastFirstTokenLatencyMs.collectAsStateWithLifecycle()
    val chatError by viewModel.chatError.collectAsStateWithLifecycle()
    val canRetryLastMessage by viewModel.canRetryLastMessage.collectAsStateWithLifecycle()
    val listeningState by viewModel.listeningState.collectAsStateWithLifecycle()
    val speakingMessageId by viewModel.speakingMessageId.collectAsStateWithLifecycle()
    val voiceConversationActive by viewModel.voiceConversationActive.collectAsStateWithLifecycle()
    val loadedBitmaps by viewModel.loadedBitmaps.collectAsStateWithLifecycle()

    var pendingAutoSendVoice by remember { mutableStateOf(false) }

    val audioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            viewModel.startVoiceDictation(autoSend = pendingAutoSendVoice)
        } else {
            viewModel.showMessage("Permission microphone refusée. Activez-la dans les paramètres pour utiliser la voix.")
        }
        pendingAutoSendVoice = false
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            viewModel.attachImageFromUri(uri)
        }
    }

    fun launchVoice(autoSend: Boolean) {
        if (listeningState is VoiceListeningState.Listening) {
            viewModel.stopVoiceDictation()
            return
        }
        val hasPerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (hasPerm) {
            viewModel.startVoiceDictation(autoSend = autoSend)
        } else {
            pendingAutoSendVoice = autoSend
            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    fun shareText(text: String) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Réponse Radja AI")
            putExtra(Intent.EXTRA_TEXT, text)
        }
        context.startActivity(Intent.createChooser(intent, "Partager avec"))
    }

    BackHandler(enabled = activeConversationId != null) {
        viewModel.startNewConversation()
    }

    val profileName = (profileState as? UiState.Success)?.data?.displayName
        ?.split(" ")?.firstOrNull().orEmpty()

    Column(
        modifier = modifier
            .fillMaxSize()
            .imePadding()
    ) {
        // Top Header Bar
        Surface(
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
            tonalElevation = 2.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (activeConversationId != null) {
                        IconButton(
                            onClick = { viewModel.startNewConversation() },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("back_to_home_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = "Retour à l'accueil"
                            )
                        }
                    } else {
                        Image(
                            painter = painterResource(id = R.drawable.img_radja_logo),
                            contentDescription = stringResource(R.string.cd_radja_logo),
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .border(1.dp, LuminousViolet.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                    }
                    Column {
                        Text(
                            text = "Radja AI",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        val ttftText = lastFirstTokenLatencyMs?.takeIf { activeConversationId != null }?.let { ms ->
                            if (ms < 1000L) " · 1er texte ${ms}ms"
                            else " · 1er texte ${String.format(java.util.Locale.FRANCE, "%.1fs", ms / 1000.0)}"
                        }.orEmpty()
                        Text(
                            text = "${selectedMode.labelFr}$ttftText",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        onClick = {
                            val next = !voiceConversationActive
                            viewModel.toggleVoiceConversationMode(next)
                            if (next) {
                                launchVoice(autoSend = true)
                            }
                        },
                        shape = CircleShape,
                        color = if (voiceConversationActive) ElectricPurple else MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("voice_mode_toggle")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.RecordVoiceOver,
                                contentDescription = stringResource(R.string.cd_voice_mode),
                                tint = if (voiceConversationActive) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Vocal",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (voiceConversationActive) Color.White else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    IconButton(
                        onClick = onOpenHistory,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("header_history_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.History,
                            contentDescription = "Historique des conversations"
                        )
                    }

                    if (activeConversationId != null) {
                        IconButton(
                            onClick = { viewModel.startNewConversation() },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("new_chat_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Add,
                                contentDescription = stringResource(R.string.cd_new_chat)
                            )
                        }
                    }
                }
            }
        }

        // Main Body: Home Dashboard or Active Conversation
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = Alignment.TopCenter
        ) {
            if (activeConversationId == null) {
                val recentConversations = (conversationsState as? UiState.Success)?.data
                    ?.take(3)
                    ?: emptyList()

                HomeWelcomeContent(
                    firstName = profileName,
                    selectedMode = selectedMode,
                    recentConversations = recentConversations,
                    isGenerating = isGenerating,
                    onSelectMode = { viewModel.selectMode(it) },
                    onSuggestionClick = { suggestion ->
                        viewModel.sendMessage(
                            overridePrompt = suggestion.prompt,
                            overrideMode = suggestion.mode
                        )
                    },
                    onOpenImageStudio = onOpenImageStudio,
                    onStartVoiceChat = {
                        viewModel.toggleVoiceConversationMode(true)
                        launchVoice(autoSend = true)
                    },
                    onOpenHistory = onOpenHistory,
                    onOpenConversation = { viewModel.openConversation(it) }
                )
            } else {
                ChatThreadContent(
                    messagesState = messagesState,
                    pendingUserMessage = pendingUserMessage,
                    isGenerating = isGenerating,
                    streamingReply = streamingReply,
                    speakingMessageId = speakingMessageId,
                    loadedBitmaps = loadedBitmaps,
                    onNeedBitmap = { viewModel.loadMessageBitmapIfNeeded(it) },
                    onToggleReadAloud = { id, text -> viewModel.toggleReadMessage(id, text) },
                    onCopy = { text ->
                        clipboard.setText(AnnotatedString(text))
                        viewModel.showMessage("Texte copié dans le presse-papiers.")
                    },
                    onShare = { text -> shareText(text) }
                )
            }
        }

        // Error Banner, Voice Banner & Bottom Chat Composer
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AnimatedVisibility(visible = chatError != null) {
                if (chatError != null) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 720.dp)
                            .testTag("chat_error_banner")
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = chatError.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.weight(1f)
                            )
                            if (canRetryLastMessage) {
                                TextButton(
                                    onClick = { viewModel.retryLastMessage() },
                                    modifier = Modifier.testTag("retry_chat_button")
                                ) {
                                    Text(
                                        text = "Réessayer",
                                        color = MaterialTheme.colorScheme.onErrorContainer
                                    )
                                }
                            }
                            IconButton(
                                onClick = { viewModel.clearChatError() },
                                modifier = Modifier.testTag("dismiss_chat_error_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "Fermer l'erreur",
                                    tint = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                        }
                    }
                }
            }

            VoiceListeningBanner(
                listeningState = listeningState,
                onStopClick = { viewModel.stopVoiceDictation() },
                onDismissError = { viewModel.clearVoiceError() }
            )

            ChatComposerBar(
                text = composerText,
                onTextChange = { viewModel.updateComposerText(it) },
                attachedBitmap = attachedBitmap,
                onClearAttachedBitmap = { viewModel.clearAttachedImage() },
                onPickImageClick = {
                    photoPickerLauncher.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                    )
                },
                onOpenImageStudioClick = onOpenImageStudio,
                onMicClick = { launchVoice(autoSend = voiceConversationActive) },
                onSendClick = { viewModel.sendMessage() },
                onStopClick = { viewModel.stopGeneration() },
                isGenerating = isGenerating,
                isListening = listeningState is VoiceListeningState.Listening
            )
        }
    }
}

@Composable
private fun HomeWelcomeContent(
    firstName: String,
    selectedMode: AssistantMode,
    recentConversations: List<Conversation>,
    isGenerating: Boolean,
    onSelectMode: (AssistantMode) -> Unit,
    onSuggestionClick: (PromptSuggestion) -> Unit,
    onOpenImageStudio: () -> Unit,
    onStartVoiceChat: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenConversation: (Conversation) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .widthIn(max = 760.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        // Hero Welcome Card with Radja AI Logo & Luminous Dark Aura
        Surface(
            shape = RoundedCornerShape(26.dp),
            color = MidnightDeep,
            border = BorderStroke(1.dp, LuminousViolet.copy(alpha = 0.4f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Box(modifier = Modifier.fillMaxWidth()) {
                Image(
                    painter = painterResource(id = R.drawable.img_hero_aura),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    alpha = 0.55f,
                    modifier = Modifier.matchParentSize()
                )
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(
                            Brush.horizontalGradient(
                                listOf(
                                    Color(0xFF06070B).copy(alpha = 0.88f),
                                    Color(0xFF0B1020).copy(alpha = 0.65f)
                                )
                            )
                        )
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.img_radja_logo),
                        contentDescription = stringResource(R.string.cd_radja_logo),
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(62.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .border(1.5.dp, RadjaBrushes.luminousBorder, RoundedCornerShape(18.dp))
                    )
                    Spacer(modifier = Modifier.width(16.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (firstName.isNotBlank()) "Bonjour $firstName !" else "Bienvenue sur Radja AI",
                            style = MaterialTheme.typography.headlineSmall,
                            color = Color.White
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Posez une question, dictez à la voix, codez ou générez des images.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color(0xFFCBD5E1)
                        )
                    }
                }
            }
        }

        // Mode selector chips
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Modes intelligents",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(end = 8.dp)
            ) {
                items(AssistantMode.entries.filter { it != AssistantMode.IMAGE }) { mode ->
                    val isSelected = mode == selectedMode
                    FilterChip(
                        selected = isSelected,
                        onClick = { onSelectMode(mode) },
                        label = {
                            Text(
                                text = mode.shortLabelFr,
                                style = MaterialTheme.typography.labelLarge
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = modeIcon(mode),
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = ElectricPurple,
                            selectedLabelColor = Color.White,
                            selectedLeadingIconColor = Color.White
                        ),
                        modifier = Modifier.testTag("mode_chip_${mode.wireKey}")
                    )
                }
            }
        }

        // Quick Action Tiles: Image Generation & Voice Conversation
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            QuickFeatureCard(
                title = "Générer une image",
                subtitle = "Studio visuel IA",
                icon = Icons.Rounded.Image,
                accent = CosmicCyan,
                onClick = onOpenImageStudio,
                modifier = Modifier
                    .weight(1f)
                    .testTag("home_image_gen_card")
            )
            QuickFeatureCard(
                title = "Parler à Radja AI",
                subtitle = "Conversation vocale",
                icon = Icons.Rounded.Mic,
                accent = LuminousViolet,
                onClick = onStartVoiceChat,
                modifier = Modifier
                    .weight(1f)
                    .testTag("home_voice_chat_card")
            )
        }

        // Suggestions de questions
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = "Suggestions de questions",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            DEFAULT_PROMPT_SUGGESTIONS.chunked(2).forEach { pair ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    pair.forEach { suggestion ->
                        SuggestionTile(
                            suggestion = suggestion,
                            enabled = !isGenerating,
                            onClick = { onSuggestionClick(suggestion) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    if (pair.size == 1) {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        }

        // Recent History Preview
        if (recentConversations.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Reprendre une conversation",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    AssistChip(
                        onClick = onOpenHistory,
                        label = { Text("Tout voir") },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.History,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    )
                }

                recentConversations.forEach { conv ->
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenConversation(conv) }
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = modeIcon(conv.assistantMode()),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = conv.title,
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = conv.lastMessagePreview,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickFeatureCard(
    title: String,
    subtitle: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.38f)),
        modifier = modifier
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = accent.copy(alpha = 0.18f),
                modifier = Modifier.size(40.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.width(10.dp))
            Column {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun SuggestionTile(
    suggestion: PromptSuggestion,
    enabled: Boolean = true,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.testTag("suggestion_${suggestion.mode.wireKey}")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = modeIcon(suggestion.mode),
                    contentDescription = null,
                    tint = IndigoPulse,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = suggestion.mode.shortLabelFr,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Text(
                text = suggestion.title,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = suggestion.prompt,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun ChatThreadContent(
    messagesState: UiState<List<com.example.data.model.ChatMessage>>,
    pendingUserMessage: com.example.data.model.ChatMessage?,
    isGenerating: Boolean,
    streamingReply: String,
    speakingMessageId: String?,
    loadedBitmaps: Map<String, android.graphics.Bitmap>,
    onNeedBitmap: (String?) -> Unit,
    onToggleReadAloud: (String, String) -> Unit,
    onCopy: (String) -> Unit,
    onShare: (String) -> Unit
) {
    val listState = rememberLazyListState()

    when (messagesState) {
        is UiState.Loading -> {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        }

        is UiState.Error -> {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = messagesState.message,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }

        is UiState.Success -> {
            val persistedMessages = messagesState.data
            val displayMessages = remember(persistedMessages, pendingUserMessage) {
                val pending = pendingUserMessage
                val alreadyPersisted = pending != null && persistedMessages.lastOrNull()?.let {
                    it.isFromUser && it.content == pending.content
                } == true
                if (pending != null && !alreadyPersisted) {
                    persistedMessages + pending
                } else {
                    persistedMessages
                }
            }

            val streamScrollBucket = streamingReply.length / 120
            LaunchedEffect(displayMessages.size, isGenerating, streamScrollBucket) {
                val total = displayMessages.size + (if (isGenerating) 1 else 0)
                if (total > 0) {
                    listState.animateScrollToItem(total - 1)
                }
            }

            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 760.dp)
            ) {
                items(displayMessages, key = { it.id }) { msg ->
                    LaunchedEffect(msg.imageFileName) {
                        onNeedBitmap(msg.imageFileName)
                    }
                    val bmp = msg.imageFileName?.let { loadedBitmaps[it] }
                    if (msg.isFromUser) {
                        UserMessageBubble(message = msg, bitmap = bmp)
                    } else {
                        AssistantMessageBubble(
                            messageId = msg.id,
                            content = msg.content,
                            bitmap = bmp,
                            isStreaming = false,
                            isSpeakingThis = speakingMessageId == msg.id,
                            onToggleReadAloud = { onToggleReadAloud(msg.id, msg.content) },
                            onCopy = { onCopy(msg.content) },
                            onShare = { onShare(msg.content) }
                        )
                    }
                }

                if (isGenerating) {
                    item(key = "streaming_assistant_bubble") {
                        AssistantMessageBubble(
                            messageId = "streaming",
                            content = streamingReply,
                            bitmap = null,
                            isStreaming = true,
                            isSpeakingThis = false,
                            onToggleReadAloud = {},
                            onCopy = {},
                            onShare = {}
                        )
                    }
                }
            }
        }
    }
}
