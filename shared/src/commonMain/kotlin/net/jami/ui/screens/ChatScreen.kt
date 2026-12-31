/*
 *  Copyright (C) 2004-2025 Savoir-faire Linux Inc.
 *
 *  This program is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  This program is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with this program. If not, see <https://www.gnu.org/licenses/>.
 */
package net.jami.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import net.jami.model.ContactEvent
import net.jami.model.Interaction
import net.jami.ui.viewmodel.DeliveryIndicatorKind
import net.jami.ui.viewmodel.deliveryIndicatorFor
import net.jami.ui.viewmodel.DeliveryStatus
import net.jami.ui.viewmodel.MessageHold
import net.jami.ui.viewmodel.ReactionGroup
import androidx.compose.material.icons.filled.Done
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.material3.SuggestionChip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import net.jami.ui.utils.MessageBody
import net.jami.ui.utils.dateSeparatorLabel
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.foundation.Image
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.automirrored.filled.CallMade
import androidx.compose.material.icons.automirrored.filled.CallMissed
import androidx.compose.material.icons.automirrored.filled.CallMissedOutgoing
import androidx.compose.material.icons.automirrored.filled.CallReceived
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.KeyboardVoice
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Photo
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.Person
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.jami.ui.utils.extractVideoThumbnail
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import okio.Path.Companion.toPath
import net.jami.ui.utils.toImageBitmap
import net.jami.utils.FileUtils
import net.jami.utils.openFile
import net.jami.utils.shareFile
import net.jami.utils.shareText
import net.jami.utils.Log
import net.jami.utils.formatFileSize
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.TextButton
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import net.jami.ui.platform.clipboardFilesForPaste
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.composed
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.text.font.FontWeight
import net.jami.ui.viewmodel.ReplyPreview
import jami_kmp.shared.generated.resources.Res
import jami_kmp.shared.generated.resources.conversation_ended
import jami_kmp.shared.generated.resources.feed_write_comment
import jami_kmp.shared.generated.resources.conversation_reply_you
import jami_kmp.shared.generated.resources.conversation_message_deleted
import jami_kmp.shared.generated.resources.*
import net.jami.ui.TestTags
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource
import net.jami.di.getViewModel
import net.jami.ui.components.mediaSharedKey
import net.jami.ui.components.sharedMediaElement
import net.jami.ui.components.content.AvatarSize
import net.jami.ui.components.content.JamiAvatar
import net.jami.ui.components.content.toAvatarPresence
import net.jami.ui.components.content.PresenceStatus
import net.jami.ui.platform.AppPermission
import net.jami.ui.platform.FilePickerEffect
import net.jami.ui.platform.FileSaveResult
import net.jami.ui.platform.FileSaverEffect
import net.jami.ui.platform.ImageCaptureEffect
import net.jami.ui.platform.VideoCaptureEffect
import net.jami.ui.platform.PermissionRequesterEffect
import net.jami.ui.components.inputs.EmojiCatalog
import net.jami.ui.components.inputs.EmojiPickerDialog
import net.jami.ui.components.inputs.RecentEmoji
import net.jami.ui.platform.rememberSpeechToText
import net.jami.ui.theme.FormFactor
import net.jami.ui.theme.JamiTheme
import net.jami.ui.theme.LocalFormFactor
import net.jami.ui.theme.rememberTvFocusMemory
import net.jami.ui.theme.tvFocusRestorable
import net.jami.ui.components.notification.ConnectivityBannerStrip
import net.jami.ui.viewmodel.ConnectivityBanner
import net.jami.ui.navigation.pagedImagePaths
import net.jami.ui.viewmodel.ChatViewModel
import net.jami.ui.viewmodel.ChatDocumentEvent
import jami_kmp.shared.generated.resources.collab_create_error
import jami_kmp.shared.generated.resources.collab_new_document
import androidx.compose.material.icons.filled.Description
import net.jami.ui.viewmodel.MessageItem
import net.jami.ui.viewmodel.MessageType
import net.jami.ui.components.content.conversationDisplayName

/**
 * The delivery indicator at the end of an outgoing bubble.
 *
 * Follows `ConversationAdapter.configureDisplayIndicator` in the reference client rather than
 * ticking every message, which is what jami-kmp did until 2026-11-08 and what made a screenful
 * of sent messages a column of identical double ticks:
 *
 *  1. nobody has it yet -> a single tick;
 *  2. delivered but unread -> a double tick **only on the last sent message**, nothing on the
 *     older ones;
 *  3. read, and this is where a peer's read position sits -> that peer's avatar, one per peer;
 *  4. read but not anyone's read position -> nothing.
 *
 * Failure and waiting-to-sync keep their own glyphs: the reference surfaces those separately,
 * and the clock belongs to this client's durable outbox, which the reference has no equivalent
 * of.
 */
@Composable
private fun DeliveryIndicator(message: MessageItem, timeColor: Color) {
    when (deliveryIndicatorFor(message)) {
        DeliveryIndicatorKind.None -> Unit

        DeliveryIndicatorKind.SeenBy -> {
            val names = message.seenBy.joinToString(", ") { it.displayName }
            val readBy = stringResource(Res.string.content_desc_message_read_by, names)
            Row(
                horizontalArrangement = Arrangement.spacedBy(1.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.semantics(mergeDescendants = true) {
                    contentDescription = readBy
                },
            ) {
                message.seenBy.forEach { peer ->
                    JamiAvatar(
                        displayName = peer.displayName,
                        avatarBytes = peer.avatarBytes,
                        size = AvatarSize.Tiny,
                        contentDescription = null,
                    )
                }
            }
        }

        DeliveryIndicatorKind.Sending -> StatusGlyph(
            Icons.Default.Done, timeColor, Res.string.content_desc_message_sending,
        )
        DeliveryIndicatorKind.Delivered -> StatusGlyph(
            Icons.Default.DoneAll, timeColor, Res.string.content_desc_message_delivered,
        )
        DeliveryIndicatorKind.Failed -> StatusGlyph(
            Icons.Default.Warning, JamiTheme.colors.error, Res.string.content_desc_message_failed,
        )
        DeliveryIndicatorKind.WaitingToSync -> StatusGlyph(
            Icons.Default.Schedule, timeColor, Res.string.content_desc_message_pending_sync,
        )
    }
}

@Composable
private fun StatusGlyph(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    tint: Color,
    description: org.jetbrains.compose.resources.StringResource,
) {
    Icon(
        imageVector = icon,
        contentDescription = stringResource(description),
        modifier = Modifier.size(12.dp),
        tint = tint,
    )
}

/** Inline-placeholder id reserving room for the timestamp overlay at the end of a bubble. */
private const val OVERLAY_SPACER_ID = "timestampOverlaySpacer"

/**
 * Chat screen for viewing and sending messages in a conversation.
 *
 * Layout:
 * - Top bar: back arrow, avatar + name, phone and video call buttons
 * - Content: reversed LazyColumn of messages with bubbles
 * - Bottom: message input bar with send button
 *
 * @param conversationId The conversation to display.
 * @param onBack Called when the user navigates back.
 * @param onCallClick Called when a call button is tapped with (contactId, isVideo).
 * @param onDetailsClick Called when the conversation title/avatar is tapped.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    conversationId: String,
    onBack: () -> Unit,
    onCallClick: (String, Boolean) -> Unit,
    onDetailsClick: () -> Unit,
    onShareLocation: () -> Unit = {},
    onImageClick: (filePath: String, imagePaths: List<String>) -> Unit = { _, _ -> },
    onVideoClick: (filePath: String, fileName: String) -> Unit = { _, _ -> },
    onGalleryClick: () -> Unit = {},
    onOpenDocument: (accountId: String, conversationId: String, documentId: String, name: String) -> Unit = { _, _, _, _ -> },
) {
    val viewModel = getViewModel<ChatViewModel>()
    val state by viewModel.state.collectAsState()
    var showNewDocumentDialog by remember { mutableStateOf(false) }
    val isRecordingAudio by viewModel.isRecordingAudio.collectAsState()
    val listState = rememberLazyListState()
    val chatFocusMemory = rememberTvFocusMemory()
    // TV: dictation into the message field, appended to what is already there (plan_tv A3).
    val speechPrompt = stringResource(Res.string.conversation_input_speech_hint)
    val speechToText = rememberSpeechToText(speechPrompt) { spoken ->
        viewModel.updateInput(listOf(state.inputText, spoken).filter { it.isNotBlank() }.joinToString(" "))
    }
    val dictate = if (LocalFormFactor.current == FormFactor.Tv) speechToText else null
    val searchFocusRequester = remember { FocusRequester() }
    val inputFocusRequester = remember { FocusRequester() }
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()

    // "Save file" from a file message's long-press menu: a copy goes where the user chooses,
    // the conversation file itself stays (deleteSource = false).
    var pendingSaveFile by remember { mutableStateOf<String?>(null) }
    val fileSavedMsg = stringResource(Res.string.file_saved_successfully)
    val genericErrorMsg = stringResource(Res.string.generic_error)
    val openFileErrorMsg = stringResource(Res.string.conversation_open_file_error)
    FileSaverEffect(sourcePath = pendingSaveFile, deleteSource = false) { result ->
        pendingSaveFile = null
        coroutineScope.launch {
            when (result) {
                FileSaveResult.SAVED -> snackbarHostState.showSnackbar(fileSavedMsg)
                FileSaveResult.FAILED -> snackbarHostState.showSnackbar(genericErrorMsg)
                FileSaveResult.CANCELLED -> Unit
            }
        }
    }
    val openConversationFile: (String) -> Unit = { path ->
        if (!openFile(path)) coroutineScope.launch { snackbarHostState.showSnackbar(openFileErrorMsg) }
    }

    // Collaborative documents: open one (tapped, or just created), or say creation failed.
    val createDocumentErrorMsg = stringResource(Res.string.collab_create_error)
    LaunchedEffect(viewModel) {
        viewModel.documentEvents.collect { event ->
            when (event) {
                is ChatDocumentEvent.Open -> onOpenDocument(event.accountId, event.conversationId, event.documentId, event.name)
                ChatDocumentEvent.CreateFailed -> snackbarHostState.showSnackbar(createDocumentErrorMsg)
            }
        }
    }
    if (showNewDocumentDialog) {
        NewCollabDocumentDialog(
            onCreate = { name ->
                showNewDocumentDialog = false
                viewModel.createDocument(name)
            },
            onDismiss = { showNewDocumentDialog = false },
        )
    }

    // Daemon-reported conversation errors (swarm sync/merge failure, denied member change):
    // shown once, then acknowledged so a later error can be shown again.
    LaunchedEffect(state.conversationError) {
        val error = state.conversationError ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(error)
        viewModel.clearConversationError()
    }

    // Link preview setting
    val settingsRepository: net.jami.repository.SettingsRepository = org.koin.compose.koinInject()
    val privacySettings by settingsRepository.privacySettings.collectAsState()
    val showLinkPreviews = privacySettings.showLinkPreviews

    // Edit mode state — set when user taps "Edit" on a message
    var editingMessageId by remember { mutableStateOf<String?>(null) }
    var editingMessageText by remember { mutableStateOf("") }
    // Reply and edit share the composer: starting one cancels the other.
    val startReply: (String) -> Unit = { messageId ->
        if (editingMessageId != null) {
            editingMessageId = null
            editingMessageText = ""
            viewModel.updateInput("")
        }
        viewModel.startReply(messageId)
    }
    LaunchedEffect(state.replyingTo?.messageId) {
        if (state.replyingTo != null) runCatching { inputFocusRequester.requestFocus() }
    }
    // Editing puts the text in the composer; focus it too, as a reply does — without focus
    // the keyboard stays down and the text cannot be changed before sending.
    LaunchedEffect(editingMessageId) {
        if (editingMessageId != null) runCatching { inputFocusRequester.requestFocus() }
    }

    // Camera permission and capture state
    var requestCameraPermission by remember { mutableStateOf(false) }
    var showImageCapture by remember { mutableStateOf(false) }
    var requestVideoCameraPermission by remember { mutableStateOf(false) }
    var showVideoCapture by remember { mutableStateOf(false) }

    // File picker state
    var showFilePicker by remember { mutableStateOf(false) }
    var filePickerMimeTypes by remember { mutableStateOf(listOf("*/*")) }

    // Location permission state
    var requestLocationPermission by remember { mutableStateOf(false) }
    var locationPermissionGranted by remember { mutableStateOf(false) }

    // The conversation was deleted (here, from the details screen, or on another device):
    // there is nothing left to show, so leave rather than sit on a dead swarm.
    LaunchedEffect(state.isGone) {
        if (state.isGone) onBack()
    }

    // Load conversation on first composition
    LaunchedEffect(conversationId) {
        viewModel.loadConversation(conversationId)
        // Pre-fill shared text immediately (does not need conversation to be fully loaded)
        net.jami.ui.navigation.ShareState.consumeText()?.let { text ->
            viewModel.updateInput(text)
        }
    }

    // Send pending shared files once the conversation is ready (isLoading transitions to false)
    val isLoading = state.isLoading
    var sharePending by remember { mutableStateOf(net.jami.ui.navigation.ShareState.pendingFilePaths.isNotEmpty()) }
    LaunchedEffect(isLoading) {
        if (!isLoading && sharePending) {
            sharePending = false
            val files = net.jami.ui.navigation.ShareState.consumeFiles()
            for (path in files) {
                viewModel.sendFile(path)
            }
        }
    }

    // On screen only while the app is in the foreground, too. Leaving the app with a chat open
    // used to keep it "visible": messages arriving there were marked read, unseen, and the
    // sender could get a read receipt. Start/stop, like the reference's ConversationFragment.
    LifecycleStartEffect(conversationId) {
        viewModel.onEnter(conversationId)
        onStopOrDispose { viewModel.onLeave() }
    }

    // Scroll to bottom when a new message is appended (newest ID changes), not when older
    // history is prepended by loadMore() — and not over a reader who has scrolled back.
    //
    // This used to jump unconditionally, so a peer's message arriving while you were reading
    // history yanked you to the bottom and lost your place. The rule now is the usual one: stay
    // pinned to the newest message while you are already there, and otherwise leave the reader
    // where they are. The jump-to-latest button is the way back down.
    val newestMessage = state.messages.lastOrNull { it.type != MessageType.DateSeparator }
    val newestMessageId = newestMessage?.id
    LaunchedEffect(newestMessageId) {
        if (newestMessageId == null || state.isSearchActive) return@LaunchedEffect
        // Your own message is always followed down: sending is a request to see the result.
        // The reference scrolls to the end on send for the same reason.
        val isOwnSend = newestMessage.isOutgoing
        if (isOwnSend || listState.firstVisibleItemIndex <= AUTO_SCROLL_STICKY_THRESHOLD) {
            listState.animateScrollToItem(0)
        }
    }

    // Whether the newest message is far enough above the viewport to offer a way back to it.
    // derivedStateOf so that scrolling recomposes the button only when the answer flips, not on
    // every pixel of every scroll.
    val showJumpToLatest by remember {
        derivedStateOf { listState.firstVisibleItemIndex > JUMP_TO_LATEST_THRESHOLD }
    }

    // Auto-focus search field when search mode opens
    LaunchedEffect(state.isSearchActive) {
        if (state.isSearchActive) {
            runCatching { searchFocusRequester.requestFocus() }
        }
    }

    // Scroll to and briefly highlight a message after closing search
    LaunchedEffect(state.highlightedMessageId) {
        val targetId = state.highlightedMessageId ?: return@LaunchedEffect
        val idx = state.messages.reversed().indexOfFirst { it.id == targetId }
        if (idx >= 0) listState.animateScrollToItem(idx)
    }

    // Pagination: load more when near the top (end of reversed list) and not currently loading.
    // Use snapshotFlow to reliably observe scroll position and trigger history loading.
    LaunchedEffect(listState, state.hasMoreHistory, state.isLoadingMore) {
        snapshotFlow {
            val layoutInfo = listState.layoutInfo
            val totalItems = layoutInfo.totalItemsCount
            val lastVisibleItem = layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            (totalItems > 0 && lastVisibleItem >= totalItems - 5)
        }.collect { nearTop ->
            // A feed that has drawn nothing yet has nothing to scroll, so `nearTop` can never
            // become true and the first page would never be asked for; see
            // ChatState.shouldPageWithoutScrolling.
            if ((nearTop || state.shouldPageWithoutScrolling) &&
                !state.isLoadingMore && state.hasMoreHistory
            ) {
                Log.d("ChatScreen", "Pagination triggered: loading more history")
                viewModel.loadMore()
            }
        }
    }

    // Handle camera permission request
    PermissionRequesterEffect(
        permission = AppPermission.Camera,
        request = requestCameraPermission,
        onResult = { granted ->
            requestCameraPermission = false
            if (granted) {
                showImageCapture = true
            }
        }
    )

    // Handle image capture
    ImageCaptureEffect(
        show = showImageCapture,
        onImageCaptured = { path ->
            showImageCapture = false
            if (path != null) {
                viewModel.sendImage(path)
            }
        }
    )

    // "Record video": the same camera permission, then the system recorder.
    PermissionRequesterEffect(
        permission = AppPermission.Camera,
        request = requestVideoCameraPermission,
        onResult = { granted ->
            requestVideoCameraPermission = false
            if (granted) showVideoCapture = true
        }
    )

    VideoCaptureEffect(
        show = showVideoCapture,
        onVideoCaptured = { path ->
            showVideoCapture = false
            if (path != null) viewModel.sendFile(path)
        },
        onUnavailable = {
            showVideoCapture = false
            coroutineScope.launch {
                snackbarHostState.showSnackbar(getString(Res.string.video_recorder_error))
            }
        },
    )

    // Handle file picker
    FilePickerEffect(
        show = showFilePicker,
        mimeTypes = filePickerMimeTypes,
        onFilePicked = { path ->
            showFilePicker = false
            if (path != null) {
                viewModel.sendFile(path)
            }
        }
    )

    // Handle location permission request
    PermissionRequesterEffect(
        permission = AppPermission.Location,
        request = requestLocationPermission,
        onResult = { granted ->
            requestLocationPermission = false
            locationPermissionGranted = granted
            if (granted) {
                // Navigate to location sharing screen
                onShareLocation()
            }
        }
    )

    var overflowMenuExpanded by remember { mutableStateOf(false) }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        contentWindowInsets = WindowInsets.safeDrawing.only(
            WindowInsetsSides.Top + WindowInsetsSides.Horizontal
        ),
        topBar = {
            TopAppBar(
                title = {
                    if (state.isSearchActive) {
                        // Search input replaces the normal title
                        OutlinedTextField(
                            value = state.searchQuery,
                            onValueChange = { viewModel.searchConversation(it) },
                            placeholder = { Text(stringResource(Res.string.conversation_search_hint)) },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(searchFocusRequester),
                        )
                    } else {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .combinedClickable(onClick = onDetailsClick)
                                // Tapping the header opens conversation details, but the row
                                // announced its avatar, name and status note as three loose
                                // nodes beside an unnamed control. Merge and name it.
                                .semantics(mergeDescendants = true) {
                                    role = Role.Button
                                    heading()
                                }
                                .padding(vertical = JamiTheme.spacing.xxs),
                        ) {
                            val headerTitle = conversationDisplayName(
                                state.conversationTitle, state.isTitleSyncing
                            )
                            JamiAvatar(
                                displayName = headerTitle,
                                avatarBytes = state.contactAvatarBytes,
                                size = AvatarSize.Small,
                                showPresence = true,
                                presenceStatus = state.contactPresence.toAvatarPresence(),
                            )
                            Spacer(Modifier.width(JamiTheme.spacing.m))
                            Column {
                                Text(
                                    text = headerTitle,
                                    style = JamiTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                // The peer's published status note, when they have one. Dropped
                                // automatically when they go offline (Contact.setPresence).
                                if (state.contactStatusNote.isNotEmpty()) {
                                    Text(
                                        text = state.contactStatusNote,
                                        style = JamiTheme.typography.bodySmall,
                                        color = JamiTheme.colors.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = if (state.isSearchActive) ({ viewModel.closeSearch() }) else onBack) {
                        Icon(
                            imageVector = if (state.isSearchActive) Icons.AutoMirrored.Filled.ArrowBack
                            else Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(Res.string.content_desc_back),
                        )
                    }
                },
                actions = {
                    if (state.isSearchActive) {
                        // Only a close button in search mode
                        IconButton(onClick = { viewModel.closeSearch() }) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = stringResource(Res.string.content_desc_back),
                                tint = JamiTheme.colors.onSurface,
                            )
                        }
                    } else {
                        // Normal mode: call buttons + overflow. No call buttons when the only
                        // party would be this account itself, and none while the account is
                        // switched off — the reference disables them with the offline panel.
                        // None in an ended conversation either: nobody is left to call, and the
                        // composer is already replaced by "Conversation ended."
                        // Not while this device is already in the conversation's call: placing
                        // a second one makes the daemon re-attach a host that is already
                        // attached, and it destroys the conference. The reference disables these
                        // for the same reason (`displayOngoingCallPane`).
                        if (state.canCall && !state.isEnded && !state.isInActiveCall &&
                            state.connectivityBanner != ConnectivityBanner.AccountOffline) {
                        IconButton(onClick = { onCallClick(state.peerUri.ifEmpty { conversationId }, false) }) {
                            Icon(
                                imageVector = Icons.Default.Call,
                                contentDescription = stringResource(Res.string.content_desc_audio_call),
                                tint = JamiTheme.colors.onSurface,
                            )
                        }
                        IconButton(onClick = { onCallClick(state.peerUri.ifEmpty { conversationId }, true) }) {
                            Icon(
                                imageVector = Icons.Default.Videocam,
                                contentDescription = stringResource(Res.string.content_desc_video_call),
                                tint = JamiTheme.colors.onSurface,
                            )
                        }
                        }
                        Box {
                            IconButton(onClick = { overflowMenuExpanded = true }) {
                                Icon(
                                    imageVector = Icons.Default.MoreVert,
                                    contentDescription = stringResource(Res.string.menu_overflow),
                                    tint = JamiTheme.colors.onSurface,
                                )
                            }
                            DropdownMenu(
                                expanded = overflowMenuExpanded,
                                onDismissRequest = { overflowMenuExpanded = false },
                            ) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(Res.string.conversation_details)) },
                                    leadingIcon = { Icon(Icons.Outlined.Person, contentDescription = null) },
                                    onClick = {
                                        overflowMenuExpanded = false
                                        onDetailsClick()
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(Res.string.conversation_search_hint)) },
                                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                                    onClick = {
                                        overflowMenuExpanded = false
                                        viewModel.openSearch()
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(Res.string.action_view_shared_media)) },
                                    leadingIcon = { Icon(Icons.Default.Photo, contentDescription = null) },
                                    onClick = {
                                        overflowMenuExpanded = false
                                        onGalleryClick()
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(Res.string.conversation_action_history_clear)) },
                                    leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null) },
                                    onClick = {
                                        overflowMenuExpanded = false
                                        viewModel.clearHistory()
                                    },
                                )
                            }
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = JamiTheme.colors.surface,
                    titleContentColor = JamiTheme.colors.onSurface,
                ),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)),
        ) {
            // Above everything, including search results: why nothing sent here will arrive.
            state.connectivityBanner?.let { ConnectivityBannerStrip(it) }

            // A call is running in this conversation. Nobody was rung for it — a Jami group
            // call is announced to the swarm, not dialled to its members — so this strip is how
            // anyone finds out, and tapping it is how they get in. Joining is an ordinary call
            // to the conversation: the daemon attaches the caller to the running conference.
            if (state.hasActiveCall && !state.isInActiveCall) {
                OngoingCallStrip(
                    onJoin = { onCallClick(state.peerUri.ifEmpty { conversationId }, false) },
                )
            }

            if (state.isSearchActive) {
                // ── Search mode: show results instead of message list ──
                SearchResultsPanel(
                    results = state.searchResults,
                    query = state.searchQuery,
                    modifier = Modifier.weight(1f),
                    onResultClick = { viewModel.scrollToMessage(it) },
                )
            } else {
                // ── Location sharing indicator ──
                state.contactSharingLocation?.let { locationInfo ->
                    LocationSharingBanner(
                        contactName = locationInfo.displayName,
                        onClick = onShareLocation,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                // ── Normal mode: scrollable message list ──
                // Boxed so the jump-to-latest button can sit over the list's bottom edge,
                // where the reference puts it (`fabLatest`, above the composer).
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                // One implementation of "how a message is drawn", passed to whatever lays the
                // list out. The feed's post cards take it as a slot, so a post, a comment and an
                // ordinary bubble cannot diverge on attachments, reactions, edits or the
                // long-press menu: there is nothing to keep in step. Upstream needed a follow-up
                // commit (881f8d7a2) to realign posts with comments, which is the failure this
                // shape makes unrepresentable.
                val messageContent: @Composable (MessageItem) -> Unit = { message ->
                    // Replying needs a reply grant for whichever kind of reply could be sent,
                    // matching the reference's convActionReply visibility rule.
                    val canReply = viewModel.isReplyable(message) &&
                        (state.permissions.canSendText(message.id) ||
                            state.permissions.canSendFile(message.id))
                    when (message.type) {
                        MessageType.DateSeparator -> DateSeparatorItem(dateSeparatorLabel(message.timestamp))
                        MessageType.System        -> SystemMessage(message)
                        MessageType.Call          -> CallMessage(message)
                        MessageType.CollabDoc     -> CollabDocumentMessage(
                            message = message,
                            currentName = { viewModel.documentName(it) },
                            renames = viewModel::documentRenames,
                            retirements = viewModel::documentRetirements,
                            onOpen = { name -> viewModel.openDocument(message.documentId ?: return@CollabDocumentMessage, name) },
                        )
                        MessageType.Transfer      -> FileTransferMessage(
                            message = message,
                            onAccept = { viewModel.acceptTransfer(message.id, message.fileId ?: "") },
                            onCancel = { viewModel.cancelTransfer(message.id, message.fileId ?: "") },
                            onImageClick = { path -> onImageClick(path, pagedImagePaths(state.messages)) },
                            onVideoClick = onVideoClick,
                            onOpen = openConversationFile,
                            onSave = { path -> pendingSaveFile = path },
                            onShare = { path -> shareFile(path) },
                            onDeleteFile = { viewModel.deleteLocalFile(message.id) },
                            onDelete = { viewModel.deleteMessage(message.id) },
                            onReply = if (canReply) ({ startReply(message.id) }) else null,
                            onReplyQuoteClick = { viewModel.scrollToMessage(it) },
                            onRetry = { viewModel.retryFileTransfer(message.id) },
                            isGroup = state.isGroup,
                            authorAvatar = state.memberAvatars[message.authorUri],
                            canDelete = state.permissions.canDelete(message.type),
                        )
                        // A deleted message is an edit to an empty body; it used to render as
                        // an empty bubble labelled "edited". Shown as the reference does.
                        else -> if (message.type == MessageType.Text && message.isEdited && message.text.isBlank()) {
                            DeletedMessage(message)
                        } else ChatBubble(
                            message = message,
                            isHighlighted = message.id == state.highlightedMessageId,
                            showLinkPreviews = showLinkPreviews,
                            onDelete = { viewModel.deleteMessage(message.id) },
                            onReply = if (canReply) ({ startReply(message.id) }) else null,
                            onReplyQuoteClick = { viewModel.scrollToMessage(it) },
                            onEdit = { originalText ->
                                viewModel.cancelReply()
                                editingMessageId = message.id
                                editingMessageText = originalText
                                viewModel.updateInput(originalText)
                            },
                            onReact = { emoji -> viewModel.sendReaction(message.id, emoji) },
                            onRemoveReaction = { emoji -> viewModel.removeReaction(message.id, emoji) },
                            loadEditHistory = { viewModel.getEditHistory(message.id) },
                            onRetry = { viewModel.retryMessage(message.id) },
                            memberNames = state.mentionNames,
                            isGroup = state.isGroup,
                            canReact = state.permissions.react,
                            canEdit = state.permissions.edit,
                            canDelete = state.permissions.canDelete(message.type),
                            authorAvatar = state.memberAvatars[message.authorUri],
                        )
                    }
                }

                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = JamiTheme.spacing.l),
                    state = listState,
                    reverseLayout = true,
                    verticalArrangement = Arrangement.spacedBy(JamiTheme.spacing.xs),
                ) {
                    // The newest message that arrived from the peer. Only that one is a live
                    // region: making every bubble one would have a screen reader read the
                    // whole history out again on each scroll or history page.
                    val newestIncomingId = state.messages.lastOrNull { !it.isOutgoing }?.id
                    if (state.isFeed) {
                        // A feed arranges the same messages as posts and comments. Everything
                        // else about this list — scroll position, reverse layout, the paging
                        // indicator below — is unchanged, which is why this is one branch and
                        // not a second screen.
                        feedPosts(
                            posts = state.feedPosts.reversed(),
                            isExpanded = { state.isPostExpanded(it) },
                            canComment = { postId ->
                                state.permissions.canSendText(postId) ||
                                    state.permissions.canSendFile(postId)
                            },
                            onToggleComments = viewModel::toggleFeedComments,
                            onComment = { postId -> startReply(postId) },
                            messageContent = messageContent,
                        )
                    } else
                    items(
                        items = state.messages.reversed(),
                        key = { it.id },
                    ) { message ->
                        // Replying needs a reply grant for whichever kind of reply could be
                        // sent, matching the reference's convActionReply visibility rule.
                        val canReply = viewModel.isReplyable(message) &&
                            (state.permissions.canSendText(message.id) ||
                                state.permissions.canSendFile(message.id))
                        val announces = message.id == newestIncomingId
                        Box(
                            Modifier
                                // A new message fades in where it lands instead of appearing
                                // fully formed, and a send that resolves into its real bubble
                                // does not make the column jump.
                                .animateItem()
                                // TV: start on the newest message; after Back from a picture or file,
                                // the message it came from (doc/plan_tv.md, A2). Not the text field:
                                // focusing it would open the on-screen keyboard straight away.
                                .tvFocusRestorable(
                                    chatFocusMemory,
                                    message.id,
                                    initial = message.id == state.messages.lastOrNull()?.id,
                                )
                                .swipeToReply(enabled = canReply) { startReply(message.id) }
                                .then(
                                    if (!announces) Modifier
                                    else Modifier
                                        .testTag(TestTags.INCOMING_MESSAGE)
                                        // Polite: a message is worth hearing, but not worth
                                        // cutting off whatever the reader is in the middle of.
                                        .semantics { liveRegion = LiveRegionMode.Polite }
                                )
                        ) {
                        messageContent(message)
                        }
                    }

                    // Loading indicator at top (end of reversed list)
                    if (state.isLoadingMore) {
                        item(key = "loading_more") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(JamiTheme.spacing.m),
                                contentAlignment = Alignment.Center
                            ) {
                                androidx.compose.material3.CircularProgressIndicator(
                                    modifier = Modifier.size(24.dp),
                                    strokeWidth = 2.dp
                                )
                            }
                        }
                    }
                }

                // ── Jump to latest ──
                // Scrolled back through history, the way down was the scrollbar and patience.
                // The reference shows a small FAB once the newest message is far enough away
                // (`ConversationFragment`, visibleLatestThreshold = 8); index 0 is the newest
                // here because the list is reversed, so the first visible index *is* that
                // distance.
                JumpToLatestButton(
                    visible = showJumpToLatest,
                    onClick = { coroutineScope.launch { listState.animateScrollToItem(0) } },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = JamiTheme.spacing.s),
                )
                }

                // Typing indicator — an incoming-style bubble with three bouncing dots,
                // matching jami-client-android's item_conv_composing.xml.
                if (state.isContactTyping) {
                    TypingIndicator()
                }
            }

            // Audio recording indicator — shown while recording
            if (isRecordingAudio) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = JamiTheme.spacing.m, vertical = JamiTheme.spacing.s),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Default.Mic,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                    )
                    Text(
                        text = stringResource(Res.string.tv_audio_recording),
                        style = JamiTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f).padding(horizontal = JamiTheme.spacing.s),
                    )
                    TextButton(onClick = { viewModel.cancelAudioRecording() }) {
                        Text(stringResource(Res.string.action_cancel))
                    }
                    Button(onClick = { viewModel.stopAudioRecording() }) {
                        Text(stringResource(Res.string.tv_dialog_send))
                    }
                }
            }

            // Reply bar — shown while composing a reply (jami-android-client replyGroup)
            state.replyingTo?.let { reply ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(horizontal = JamiTheme.spacing.l, vertical = JamiTheme.spacing.s),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Reply,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = JamiTheme.colors.primary,
                    )
                    Spacer(Modifier.width(JamiTheme.spacing.s))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(Res.string.in_reply_to) + " " +
                                (reply.author ?: stringResource(Res.string.conversation_reply_you)),
                            style = JamiTheme.typography.labelSmall,
                            color = JamiTheme.colors.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = reply.text,
                            style = JamiTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(
                        onClick = { viewModel.cancelReply() },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = stringResource(Res.string.menu_message_cancel_reply),
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }

            // Editing banner — shown while the user is editing an existing message
            if (editingMessageId != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(horizontal = JamiTheme.spacing.l, vertical = JamiTheme.spacing.s),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Default.Edit,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = JamiTheme.colors.primary,
                    )
                    Spacer(Modifier.width(JamiTheme.spacing.s))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(Res.string.menu_message_edit),
                            style = JamiTheme.typography.labelSmall,
                            color = JamiTheme.colors.primary,
                        )
                        Text(
                            text = editingMessageText,
                            style = JamiTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(
                        onClick = {
                            editingMessageId = null
                            editingMessageText = ""
                            viewModel.updateInput("")
                        },
                        modifier = Modifier.size(32.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = stringResource(Res.string.content_desc_cancel_edit),
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }

            // Message input bar (hidden during search; replaced by call-only notice for SIP)
            if (!state.isSearchActive && state.isLegacy) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(JamiTheme.spacing.m),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(Res.string.chat_sip_call_only),
                        style = JamiTheme.typography.bodyMedium,
                        color = JamiTheme.colors.onSurfaceVariant,
                    )
                }
            }
            // Messages sent while the swarm has no peer device are held in the durable outbox
            // instead of being handed to the daemon, which would drop them. Say so: the held
            // bubble's clock glyph on its own is indistinguishable from "sending".
            val messageHold = state.messageHold
            if (!state.isSearchActive && !state.isLegacy && messageHold != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(JamiTheme.colors.surfaceVariant)
                        .padding(
                            horizontal = JamiTheme.spacing.m,
                            vertical = JamiTheme.spacing.s,
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(JamiTheme.spacing.s),
                ) {
                    Icon(
                        imageVector = Icons.Default.Schedule,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = JamiTheme.colors.onSurfaceVariant,
                    )
                    Text(
                        text = stringResource(
                            when (messageHold) {
                                MessageHold.SYNCING -> Res.string.conversation_syncing
                                MessageHold.AWAITING_PEER -> Res.string.conversation_awaiting_peer
                            }
                        ),
                        style = JamiTheme.typography.bodySmall,
                        color = JamiTheme.colors.onSurfaceVariant,
                    )
                }
            }
            // @mention suggestions, between the composer and the thread so the list grows
            // towards the text being typed rather than away from it.
            if (state.mentionSuggestions.isNotEmpty() && !state.isSearchActive) {
                MentionSuggestions(
                    names = state.mentionSuggestions,
                    onSelect = { viewModel.insertMention(it) },
                )
            }
            if (state.isEnded && !state.isSearchActive) {
                // Everyone else has left: say so instead of offering a composer that reaches
                // no one.
                Text(
                    text = stringResource(Res.string.conversation_ended),
                    style = JamiTheme.typography.bodyMedium,
                    color = JamiTheme.colors.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(JamiTheme.spacing.l),
                )
            } else if (!state.isSearchActive && !state.isLegacy) {
                MessageInputBar(
                    value = state.inputText,
                    onValueChange = { viewModel.updateInput(it) },
                    composerHint = if (state.composerIsForComment) {
                        stringResource(Res.string.feed_write_comment)
                    } else {
                        null
                    },
                    onDictate = dictate,
                    focusRequester = inputFocusRequester,
                    onSend = {
                        val editId = editingMessageId
                        if (editId != null) {
                            viewModel.editMessage(editId, state.inputText)
                            editingMessageId = null
                            editingMessageText = ""
                        } else {
                            viewModel.sendMessage()
                        }
                    },
                    onSendEmoji = { viewModel.sendEmoji() },
                    onTakePicture = {
                        // Check if we have camera permission
                        if (viewModel.hasCameraPermission()) {
                            // Permission granted, show camera
                            showImageCapture = true
                        } else {
                            // Request permission
                            requestCameraPermission = true
                        }
                    },
                    onSelectMedia = {
                        // Open file picker for images and videos
                        filePickerMimeTypes = listOf("image/*", "video/*")
                        showFilePicker = true
                    },
                    onSendFile = {
                        // Open file picker for any file type
                        filePickerMimeTypes = listOf("*/*")
                        showFilePicker = true
                    },
                    onShareLocation = {
                        // Check if we have location permission
                        if (viewModel.hasLocationPermission()) {
                            // Permission granted - navigate to location sharing
                            onShareLocation()
                        } else {
                            // Request permission
                            requestLocationPermission = true
                        }
                    },
                    // The reply bar being open changes which grant applies: replying is a
                    // separate permission from starting a new message.
                    canSendText = state.permissions.canSendText(state.replyingTo?.messageId),
                    canSendFile = state.permissions.canSendFile(state.replyingTo?.messageId),
                    canCreateDocument = state.permissions.createDocument,
                    onNewDocument = { showNewDocumentDialog = true },
                    onPasteFiles = { paths -> paths.forEach { viewModel.sendFile(it) } },
                    onStartAudioRecording = { viewModel.startAudioRecording() },
                    onRecordVideo = {
                        if (viewModel.hasCameraPermission()) showVideoCapture = true
                        else requestVideoCameraPermission = true
                    },
                    onChatExtensionsUnsupported = {
                        coroutineScope.launch {
                            snackbarHostState.showSnackbar(getString(Res.string.chat_extensions_unsupported))
                        }
                    },
                )
            } // end !isSearchActive && !isLegacy
        }
    }
}

/**
 * "Contact is typing…" indicator: an incoming-style bubble with three dots bouncing in
 * sequence, resampling jami-client-android's `item_conv_composing.xml` (grey rounded bubble,
 * white dots, ~300ms per-dot up/down bounce staggered ~150ms apart).
 */
@Composable
private fun TypingIndicator() {
    val bubbleColor = JamiTheme.colors.messageReceived
    val dotColor = JamiTheme.colors.onMessageReceived
    val bubbleShape = RoundedCornerShape(
        topStart = JamiTheme.radius.m,
        topEnd = JamiTheme.radius.m,
        bottomStart = JamiTheme.radius.xs,
        bottomEnd = JamiTheme.radius.m,
    )
    val description = stringResource(Res.string.conversation_contact_is_typing)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 8.dp, end = 56.dp, top = JamiTheme.spacing.xxs, bottom = JamiTheme.spacing.xxs),
        contentAlignment = Alignment.CenterStart,
    ) {
        Surface(
            color = bubbleColor,
            shape = bubbleShape,
            // A description alone meant the bubble could only be found by exploring the
            // screen. As a polite live region the reader announces it when it appears, which
            // is the entire point of a typing indicator.
            modifier = Modifier
                .testTag(TestTags.TYPING_INDICATOR)
                .semantics {
                    contentDescription = description
                    liveRegion = LiveRegionMode.Polite
                },
        ) {
            Row(
                modifier = Modifier.padding(horizontal = JamiTheme.spacing.m, vertical = JamiTheme.spacing.s),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                repeat(3) { index -> TypingDot(dotColor, index) }
            }
        }
    }
}

@Composable
private fun TypingDot(color: Color, index: Int) {
    val transition = rememberInfiniteTransition(label = "typingDot")
    val offsetY by transition.animateFloat(
        initialValue = 0f,
        targetValue = -6f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 300, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
            initialStartOffset = StartOffset(index * 150),
        ),
        label = "typingDotOffset",
    )
    Box(
        modifier = Modifier
            .size(6.dp)
            .graphicsLayer { translationY = offsetY }
            .background(color, CircleShape),
    )
}

/**
 * How far the newest message has to be above the viewport before the jump-to-latest button
 * appears, in list items.
 *
 * The reference's `visibleLatestThreshold`. The list is reversed, so index 0 is the newest
 * message and `firstVisibleItemIndex` is already that distance.
 */
private const val JUMP_TO_LATEST_THRESHOLD = 8

/**
 * How close to the newest message the reader has to be for an arriving message to scroll the
 * list, in list items.
 *
 * Not zero, because inserting at index 0 of a reversed list moves the item the viewport is
 * anchored to from 0 to 1 — someone sitting exactly at the bottom reads as 1, not 0, by the
 * time this is checked. Two leaves a little room without reaching far enough up to yank anyone
 * who has deliberately scrolled back.
 */
private const val AUTO_SCROLL_STICKY_THRESHOLD = 2

/**
 * The button that takes a reader scrolled back through history straight to the newest message.
 *
 * Its own composable rather than an `AnimatedVisibility` at the call site: that call sits
 * inside a `Box` inside a `Column`, and `BoxScope`'s `@LayoutScopeMarker` shadows the outer
 * `ColumnScope`, so overload resolution picks `ColumnScope.AnimatedVisibility` and then finds
 * no receiver for it. A plain composable is in neither scope and resolves to the top-level one.
 */
@Composable
private fun JumpToLatestButton(
    visible: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn() + scaleIn(initialScale = 0.8f),
        exit = fadeOut() + scaleOut(targetScale = 0.8f),
        modifier = modifier,
    ) {
        SmallFloatingActionButton(
            onClick = onClick,
            containerColor = JamiTheme.colors.surfaceVariant,
            contentColor = JamiTheme.colors.onSurfaceVariant,
        ) {
            Icon(
                imageVector = Icons.Default.ArrowDownward,
                contentDescription = stringResource(Res.string.conversation_action_latest),
            )
        }
    }
}

/**
 * Chat message bubble. Outgoing messages are right-aligned with primary
 * color, incoming messages are left-aligned with surface variant color.
 *
 * The timestamp is placed inline with the message text (same line for short
 * messages, next to the last line for multi-line messages) using the
 * transparent-spacer technique: an invisible copy of the timestamp is appended
 * to the message text so that the text wraps appropriately, and the visible
 * timestamp is overlaid at Alignment.BottomEnd — matching the official
 * MessageBubble.kt behaviour.
 *
 * Long-press shows a context menu with Copy, Edit (own messages), and Delete.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChatBubble(
    message: MessageItem,
    isHighlighted: Boolean = false,
    showLinkPreviews: Boolean = false,
    onDelete: () -> Unit = {},
    onEdit: (String) -> Unit = {},
    onReact: (String) -> Unit = {},
    onRemoveReaction: (String) -> Unit = {},
    loadEditHistory: () -> List<Pair<Long, String>> = { emptyList() },
    onRetry: () -> Unit = {},
    /** Null when the message cannot be replied to (e.g. a send that is still pending). */
    onReply: (() -> Unit)? = null,
    onReplyQuoteClick: (String) -> Unit = {},
    /** Group members, so `@name` can be told apart from an email address. Empty in a 1:1. */
    memberNames: List<String> = emptyList(),
    /**
     * True in a group. Two of the reference's rules apply only there: the author's name above
     * the first message of a run, and their avatar beside the last. In a 1:1 both are noise —
     * there is one other person, and this screen used to print their name above every bubble.
     */
    isGroup: Boolean = false,
    /** The daemon's reaction grant: false removes "React" and the quick-reaction row. */
    canReact: Boolean = true,
    /** The daemon's edit grant: false removes "Edit" from an own message's menu. */
    canEdit: Boolean = true,
    /** The daemon's delete grant for this message's kind: false removes "Delete". */
    canDelete: Boolean = true,
    /** The author's avatar, for the group gutter. Null falls back to their coloured initials. */
    authorAvatar: ByteArray? = null,
) {
    val isOutgoing = message.isOutgoing
    var editHistory by remember { mutableStateOf<List<Pair<Long, String>>?>(null) }
    val alignment = if (isOutgoing) Alignment.CenterEnd else Alignment.CenterStart
    val bubbleColor = if (isOutgoing) JamiTheme.colors.messageSent
    else JamiTheme.colors.messageReceived
    val textColor = if (isOutgoing) JamiTheme.colors.onMessageSent
    else JamiTheme.colors.onMessageReceived
    val timeColor = textColor.copy(alpha = 0.7f)
    // The author's side carries the run: its top corner is only round on the first message, so
    // consecutive bubbles meet tightly and read as one block. The far side stays round
    // throughout, and the bottom keeps the existing tail.
    val runTop = if (message.isFirstInSequence) JamiTheme.radius.m else JamiTheme.radius.xs
    val bubbleShape = RoundedCornerShape(
        topStart = if (isOutgoing) JamiTheme.radius.m else runTop,
        topEnd = if (isOutgoing) runTop else JamiTheme.radius.m,
        bottomStart = if (isOutgoing) JamiTheme.radius.m else JamiTheme.radius.xs,
        bottomEnd = if (isOutgoing) JamiTheme.radius.xs else JamiTheme.radius.m,
    )

    var showMenu by remember { mutableStateOf(false) }
    var showEmojiPicker by remember { mutableStateOf(false) }
    // A light tick when a reaction is picked: the menu closes at once, so the tap otherwise
    // leaves no trace until the chip appears under the bubble.
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    val reactWithFeedback: (String) -> Unit = { emoji ->
        haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.VirtualKey)
        onReact(emoji)
    }
    var showFullEmojiPicker by remember { mutableStateOf(false) }
    // LocalClipboardManager is deprecated in favour of LocalClipboard, whose suspend API needs a
    // ClipEntry — and Compose Multiplatform 1.9.0 offers no common way to build one from text
    // (the text helpers in androidx.compose.foundation.internal are internal), so a migration
    // would mean an expect/actual ClipEntry factory for all six targets. Revisit when CMP
    // publishes a common helper.
    @Suppress("DEPRECATION")
    val clipboardManager = LocalClipboardManager.current
    val timeText = formatMessageTime(message.timestamp)
    val timeFontSize = JamiTheme.typography.labelSmall.fontSize
    // Width the trailing placeholder reserves for the overlay beyond the timestamp itself:
    // a small gap, plus the 12 dp tick box and the row's 2 dp spacing on outgoing messages.
    val overlayReserve = with(LocalDensity.current) {
        (JamiTheme.spacing.xs + if (isOutgoing) 14.dp else 0.dp).toSp()
    }
    val retrySendLabel = stringResource(Res.string.content_desc_retry_send)

    // Incoming messages in a group reserve a column for the author's avatar.
    val hasAvatarGutter = !isOutgoing && isGroup

    Row(
        modifier = Modifier
            .fillMaxWidth()
            // Messages inside one run sit flush against each other; the padding is spent at the
            // two ends of the run instead, which is what makes it read as a block.
            .padding(
                top = if (message.isFirstInSequence) JamiTheme.spacing.xxs else 0.dp,
                bottom = if (message.isLastInSequence) JamiTheme.spacing.xxs else 0.dp,
            )
            .then(
                // Add horizontal padding to create more visual separation
                if (isOutgoing) {
                    // Outgoing: pad left side more to push message to the right
                    Modifier.padding(start = 56.dp, end = 8.dp)
                } else {
                    // Incoming: pad right side more to keep message on the left
                    Modifier.padding(start = 8.dp, end = 56.dp)
                }
            ),
        verticalAlignment = Alignment.Bottom,
    ) {
      if (hasAvatarGutter) {
        // Drawn only on the last message of a run, as the reference does (`ConversationAdapter`,
        // endOfSeq). The earlier messages still occupy the column, so every bubble in the run
        // keeps the same left edge.
        Box(modifier = Modifier.size(JamiTheme.sizes.avatarSmall)) {
            if (message.isLastInSequence) {
                JamiAvatar(
                    displayName = message.author,
                    avatarBytes = authorAvatar,
                    size = AvatarSize.Small,
                    // The name already heads the run; announcing it again on the avatar would
                    // read the author twice.
                    contentDescription = null,
                )
            }
        }
        Spacer(modifier = Modifier.width(JamiTheme.spacing.xs))
      }
      Column(
        modifier = Modifier.weight(1f),
        horizontalAlignment = if (isOutgoing) Alignment.End else Alignment.Start,
      ) {
        // The author's name heads a run, and only in a group: in a 1:1 there is one other
        // person, and repeating their name above every bubble says nothing.
        if (!isOutgoing && isGroup && message.isFirstInSequence && message.author.isNotEmpty()) {
            Text(
                text = message.author,
                style = JamiTheme.typography.labelSmall,
                color = JamiTheme.colors.onSurfaceVariant,
                modifier = Modifier.padding(
                    start = JamiTheme.spacing.m,
                    bottom = JamiTheme.spacing.xxs,
                ),
            )
        }

        Box {
            Surface(
                modifier = Modifier
                    .widthIn(max = 280.dp)
                    .then(
                        if (isHighlighted) Modifier.border(2.dp, JamiTheme.colors.accent, bubbleShape)
                        else Modifier
                    )
                    .combinedClickable(
                        // Tapping only does something on a failed send, so the label is only
                        // offered then — otherwise the tap has no announceable meaning.
                        onClickLabel = if (message.deliveryStatus == DeliveryStatus.FAILED)
                            retrySendLabel else null,
                        onClick = {
                            if (message.deliveryStatus == DeliveryStatus.FAILED) onRetry()
                        },
                        onLongClick = { showMenu = true },
                    ),
                shape = bubbleShape,
                color = bubbleColor,
            ) {
                Column(
                    modifier = Modifier.padding(
                        horizontal = JamiTheme.spacing.m,
                        vertical = JamiTheme.spacing.s,
                    ),
                ) {
                message.replyTo?.let { reply ->
                    ReplyQuote(
                        reply = reply,
                        textColor = textColor,
                        onClick = { onReplyQuoteClick(reply.messageId) },
                        modifier = Modifier.padding(bottom = JamiTheme.spacing.xs),
                    )
                }
                Box {
                    // Message text with an invisible trailing spacer whose width
                    // matches the timestamp (+ checkmark for outgoing) so the last
                    // text line always has room for the overlay next to it.
                    //
                    // The gap and the checkmark are reserved with an inline placeholder, not
                    // with spaces: trailing whitespace is dropped when a line is measured, so
                    // the two spaces that used to stand for the 12 dp tick reserved nothing and
                    // the overlay printed on top of the last word (seen on a device 2026-11-07,
                    // "held-test-064206:43").
                    Text(
                        text = buildAnnotatedString {
                            // Inline Markdown, clickable http(s) URLs (jami-android-client
                            // autolinks message text too) and @mentions of this
                            // conversation's members, all cut by MessageBody in one pass —
                            // Markdown removes its delimiters, so doing the three in sequence
                            // would mean re-deriving every offset twice.
                            for (token in MessageBody.tokenize(message.text, memberNames)) {
                                val style = SpanStyle(
                                    fontWeight = if (token.bold || token.mention) FontWeight.Bold
                                                 else null,
                                    fontStyle = if (token.italic) FontStyle.Italic else null,
                                    fontFamily = if (token.code) FontFamily.Monospace else null,
                                    textDecoration = if (token.strikethrough)
                                        TextDecoration.LineThrough else null,
                                )
                                val url = token.url
                                if (url != null) {
                                    withLink(
                                        LinkAnnotation.Url(
                                            url,
                                            TextLinkStyles(
                                                style.merge(
                                                    SpanStyle(textDecoration = TextDecoration.Underline)
                                                )
                                            ),
                                        )
                                    ) { append(token.text) }
                                } else {
                                    withStyle(style) { append(token.text) }
                                }
                            }
                            withStyle(SpanStyle(color = Color.Transparent, fontSize = timeFontSize)) {
                                append(timeText)
                            }
                            appendInlineContent(OVERLAY_SPACER_ID, " ")
                        },
                        inlineContent = mapOf(
                            OVERLAY_SPACER_ID to InlineTextContent(
                                Placeholder(
                                    width = overlayReserve,
                                    height = timeFontSize,
                                    placeholderVerticalAlign = PlaceholderVerticalAlign.TextBottom,
                                ),
                            ) { },
                        ),
                        style = JamiTheme.typography.bodyMedium,
                        color = textColor,
                        // The transparent trailing spacer is a layout device, but it is still in the
                        // semantics tree — without this the timestamp is read here and again from the
                        // visible overlay below. contentDescription (rather than clearAndSetSemantics)
                        // keeps the link annotations reachable.
                        modifier = Modifier.semantics { contentDescription = message.text },
                    )
                    // Timestamp (+ delivery indicator for outgoing) overlaid at bottom-right.
                    if (isOutgoing) {
                        Row(
                            modifier = Modifier.align(Alignment.BottomEnd),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = timeText,
                                style = JamiTheme.typography.labelSmall,
                                color = timeColor,
                            )
                            DeliveryIndicator(message, timeColor)
                        }
                    } else {
                        Text(
                            text = timeText,
                            style = JamiTheme.typography.labelSmall,
                            color = timeColor,
                            modifier = Modifier.align(Alignment.BottomEnd),
                        )
                    }
                }
                }
            }

            // Context menu (long-press)
            DropdownMenu(
                expanded = showMenu,
                onDismissRequest = { showMenu = false },
            ) {
                if (onReply != null) {
                    DropdownMenuItem(
                        text = { Text(stringResource(Res.string.menu_message_reply)) },
                        onClick = {
                            showMenu = false
                            onReply()
                        },
                    )
                }
                if (canReact) {
                    DropdownMenuItem(
                        text = { Text(stringResource(Res.string.menu_message_react)) },
                        onClick = {
                            showMenu = false
                            showEmojiPicker = true
                        },
                    )
                }
                DropdownMenuItem(
                    text = { Text(stringResource(Res.string.menu_item_copy)) },
                    onClick = {
                        clipboardManager.setText(AnnotatedString(message.text))
                        showMenu = false
                    },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(Res.string.share_label)) },
                    onClick = {
                        showMenu = false
                        shareText("", message.text)
                    },
                )
                if (message.isEdited) {
                    DropdownMenuItem(
                        text = { Text(stringResource(Res.string.menu_message_history)) },
                        onClick = {
                            showMenu = false
                            editHistory = loadEditHistory()
                        },
                    )
                }
                if (isOutgoing && canEdit) {
                    DropdownMenuItem(
                        text = { Text(stringResource(Res.string.menu_item_edit)) },
                        onClick = {
                            showMenu = false
                            onEdit(message.text)
                        },
                    )
                }
                if (canDelete) {
                    DropdownMenuItem(
                        text = { Text(stringResource(Res.string.ic_delete_menu)) },
                        onClick = {
                            showMenu = false
                            onDelete()
                        },
                    )
                }
            }

            if (showFullEmojiPicker) {
                EmojiPickerDialog(
                    onSelect = { emoji ->
                        showFullEmojiPicker = false
                        reactWithFeedback(emoji)
                    },
                    onDismiss = { showFullEmojiPicker = false },
                )
            }

            // Emoji quick-reaction picker
            DropdownMenu(
                expanded = showEmojiPicker,
                onDismissRequest = { showEmojiPicker = false },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    EmojiCatalog.quick.forEach { emoji ->
                        Text(
                            text = emoji,
                            modifier = Modifier
                                .clickable {
                                    RecentEmoji.record(emoji)
                                    reactWithFeedback(emoji)
                                    showEmojiPicker = false
                                }
                                .padding(6.dp),
                            fontSize = 22.sp,
                        )
                    }
                    // The reference client's "more" button: six emoji are a shortcut, not the
                    // vocabulary. Opens the full catalogue, with recents and search.
                    IconButton(
                        onClick = {
                            showEmojiPicker = false
                            showFullEmojiPicker = true
                        },
                    ) {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = stringResource(Res.string.emoji_picker_title),
                        )
                    }
                }
            }
        }

        // "Message history": every version of an edited message, newest first.
        editHistory?.let { versions ->
            AlertDialog(
                onDismissRequest = { editHistory = null },
                title = { Text(stringResource(Res.string.menu_message_history)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(JamiTheme.spacing.s)) {
                        if (versions.isEmpty()) {
                            Text(message.text, style = JamiTheme.typography.bodyMedium)
                        }
                        versions.forEach { (time, body) ->
                            Column {
                                Text(
                                    text = formatMessageTime(time),
                                    style = JamiTheme.typography.labelSmall,
                                    color = JamiTheme.colors.onSurfaceVariant,
                                )
                                Text(text = body, style = JamiTheme.typography.bodyMedium)
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { editHistory = null }) { Text(stringResource(Res.string.notif_dismiss)) }
                },
            )
        }

        // Reaction chip attached to the bubble's bottom edge (jami-android-client reaction_chip)
        if (message.reactions.isNotEmpty()) {
            ReactionChip(
                reactions = message.reactions,
                outlineColor = bubbleColor,
                onReact = onReact,
                onRemoveReaction = onRemoveReaction,
                modifier = Modifier.padding(
                    start = if (isOutgoing) 0.dp else 8.dp,
                    end = if (isOutgoing) 8.dp else 0.dp,
                ),
            )
        }

        // Below the bubble (previously inside its Box, so they were drawn over the bubble).
        // "(edited)" label — shown beneath the bubble when this message has been edited
        if (message.isEdited) {
            Text(
                text = stringResource(Res.string.edited_message_label),
                style = JamiTheme.typography.labelSmall,
                color = JamiTheme.colors.onSurfaceVariant,
                textAlign = if (isOutgoing) TextAlign.End else TextAlign.Start,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp),
            )
        }

        // Link preview card — shown below the bubble when the message contains a URL
        // and the user has link previews enabled
        if (showLinkPreviews && message.type == net.jami.ui.viewmodel.MessageType.Text
            && message.text.isNotEmpty()) {
            val urls = remember(message.text) {
                net.jami.ui.utils.extractUrls(message.text)
            }
            val firstUrl = urls.firstOrNull()
            if (firstUrl != null) {
                var linkPreview by remember(firstUrl) { mutableStateOf<net.jami.ui.utils.LinkPreview?>(null) }
                var previewLoading by remember(firstUrl) { mutableStateOf(true) }

                LaunchedEffect(firstUrl) {
                    linkPreview = net.jami.ui.utils.fetchLinkPreview(firstUrl)
                    previewLoading = false
                }

                if (!previewLoading && linkPreview != null) {
                    LinkPreviewCard(
                        preview = linkPreview!!,
                        bubbleColor = bubbleColor,
                        textColor = textColor,
                        modifier = Modifier
                            .padding(top = JamiTheme.spacing.xxs)
                            .then(if (isOutgoing) Modifier else Modifier),
                    )
                }
            }
        }
      }
    }
}

/** "<who> deleted a message" in place of the message, styled like a system line. */
@Composable
private fun DeletedMessage(message: MessageItem) {
    val who = if (message.isOutgoing || message.author.isBlank()) {
        stringResource(Res.string.conversation_reply_you)
    } else message.author
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = JamiTheme.spacing.s),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(Res.string.conversation_message_deleted, who),
            style = JamiTheme.typography.bodySmall,
            color = JamiTheme.colors.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * System message displayed centered with subdued styling.
 * For contact events (member joined/left/etc.), the localized text is resolved
 * here from [MessageItem.contactEventType] so the ViewModel stays string-free.
 */
@Composable
private fun SystemMessage(message: MessageItem) {
    val displayText = when (message.contactEventType) {
        ContactEvent.Event.ADDED     -> stringResource(Res.string.conversation_contact_added, message.author)
        ContactEvent.Event.INVITED   -> stringResource(Res.string.conversation_contact_invited, message.author)
        ContactEvent.Event.REMOVED   -> stringResource(Res.string.conversation_contact_left, message.author)
        ContactEvent.Event.BLOCKED   -> stringResource(Res.string.conversation_contact_blocked, message.author)
        ContactEvent.Event.UNBLOCKED -> stringResource(Res.string.conversation_contact_unblocked, message.author)
        ContactEvent.Event.INCOMING_REQUEST -> stringResource(Res.string.hist_invitation_received)
        ContactEvent.Event.UNKNOWN, null -> message.text
    }
    if (displayText.isEmpty()) return
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = JamiTheme.spacing.s),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = displayText,
            style = JamiTheme.typography.bodySmall,
            color = JamiTheme.colors.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * Date separator badge shown between messages from different calendar days.
 */
@Composable
private fun DateSeparatorItem(label: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = JamiTheme.spacing.s),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = RoundedCornerShape(JamiTheme.radius.m),
            color = JamiTheme.colors.surfaceVariant,
        ) {
            Text(
                text = label,
                modifier = Modifier.padding(
                    horizontal = JamiTheme.spacing.m,
                    vertical = JamiTheme.spacing.xxs,
                ),
                style = JamiTheme.typography.labelSmall,
                color = JamiTheme.colors.onSurfaceVariant,
            )
        }
    }
}

/**
 * Call history item: centered row with phone icon, direction/missed label, and duration.
 * Missed calls are shown in error (red) colour; answered calls use directional icons.
 */
@Composable
private fun CallMessage(message: MessageItem) {
    val isMissed = message.isMissed
    val isOutgoing = message.isOutgoing

    val icon = when {
        isMissed && !isOutgoing -> Icons.AutoMirrored.Filled.CallMissed
        isMissed && isOutgoing  -> Icons.AutoMirrored.Filled.CallMissedOutgoing
        !isMissed && isOutgoing -> Icons.AutoMirrored.Filled.CallMade
        else                    -> Icons.AutoMirrored.Filled.CallReceived
    }
    val iconColor = when {
        isMissed              -> JamiTheme.colors.error
        !isMissed && isOutgoing -> JamiTheme.colors.primary
        else                  -> JamiTheme.colors.onSurface
    }
    val textColor = if (isMissed) JamiTheme.colors.error else JamiTheme.colors.onSurfaceVariant

    val label = when {
        isMissed && !isOutgoing  -> stringResource(Res.string.notif_missed_incoming_call)
        isMissed && isOutgoing   -> stringResource(Res.string.notif_missed_outgoing_call)
        !isMissed && !isOutgoing -> stringResource(Res.string.notif_incoming_call)
        else                     -> stringResource(Res.string.notif_outgoing_call)
    }
    val durationText = if (message.callDuration > 0L) {
        val totalSecs = message.callDuration / 1000L
        val mins = (totalSecs / 60).toString().padStart(2, '0')
        val secs = (totalSecs % 60).toString().padStart(2, '0')
        " — " + stringResource(Res.string.call_duration, "$mins:$secs")
    } else ""

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = JamiTheme.spacing.xxs),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(JamiTheme.spacing.xs),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconColor,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = "$label$durationText",
                style = JamiTheme.typography.bodySmall,
                color = textColor,
            )
            Text(
                text = formatMessageTime(message.timestamp),
                style = JamiTheme.typography.labelSmall,
                color = JamiTheme.colors.onSurfaceVariant.copy(alpha = 0.7f),
            )
        }
    }
}

/**
 * File transfer card. Mirrors item_conv_file_peer/me.xml from the Android client.
 *
 * Layout (inside a bubble aligned left/right like a text bubble):
 *   [icon]  filename (bold, single line)
 *           size / status text
 *   [download button]        (only for AWAITING_HOST / FILE_AVAILABLE)
 *   ──── progress bar ────   (only during TRANSFER_ONGOING)
 *   timestamp (bottom-end overlay)
 */
@Composable
private fun FileTransferMessage(
    message: MessageItem,
    onAccept: () -> Unit = {},
    onCancel: () -> Unit = {},
    onImageClick: (filePath: String) -> Unit = {},
    onVideoClick: (filePath: String, fileName: String) -> Unit = { _, _ -> },
    onOpen: (filePath: String) -> Unit = {},
    onSave: (filePath: String) -> Unit = {},
    onShare: (filePath: String) -> Unit = {},
    onDeleteFile: () -> Unit = {},
    onDelete: () -> Unit = {},
    onReply: (() -> Unit)? = null,
    onReplyQuoteClick: (String) -> Unit = {},
    onRetry: () -> Unit = {},
    /** True in a group, where an incoming file carries its sender's name and avatar. */
    isGroup: Boolean = false,
    /** The daemon's file-delete grant: false removes "Delete" from the menu. */
    canDelete: Boolean = true,
    /** The sender's avatar, for the group gutter. Null falls back to coloured initials. */
    authorAvatar: ByteArray? = null,
) {
    // Asynchronously load image bytes for completed picture transfers
    // Pictures are drawn by Coil from the file itself: it sizes the decode to the bubble and
    // keeps the result in the app's one bounded cache. This bubble is in a LazyColumn, so it is
    // exactly where a per-item `remember` holding a bitmap accumulated without limit.
    val picturePath = message.destinationPath?.takeIf {
        message.isPicture && message.transferStatus == Interaction.TransferStatus.TRANSFER_FINISHED
    }

    // Asynchronously extract first-frame thumbnail for completed video transfers
    var videoThumbnail by remember(message.destinationPath) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(message.destinationPath, message.transferStatus) {
        if (message.isVideo &&
            message.transferStatus == Interaction.TransferStatus.TRANSFER_FINISHED &&
            message.destinationPath != null) {
            videoThumbnail = extractVideoThumbnail(message.destinationPath)
        } else {
            videoThumbnail = null
        }
    }
    val isOutgoing = message.isOutgoing
    val alignment = if (isOutgoing) Alignment.CenterEnd else Alignment.CenterStart
    val bubbleColor = if (isOutgoing) JamiTheme.colors.messageSent
                      else JamiTheme.colors.messageReceived
    val contentColor = if (isOutgoing) JamiTheme.colors.onMessageSent
                       else JamiTheme.colors.onMessageReceived
    val timeColor = contentColor.copy(alpha = 0.7f)
    val bubbleShape = RoundedCornerShape(
        topStart = JamiTheme.radius.m,
        topEnd = JamiTheme.radius.m,
        bottomStart = if (isOutgoing) JamiTheme.radius.m else JamiTheme.radius.xs,
        bottomEnd = if (isOutgoing) JamiTheme.radius.xs else JamiTheme.radius.m,
    )

    val status = message.transferStatus
    val isError = status.isError
    val isOngoing = status == Interaction.TransferStatus.TRANSFER_ONGOING
    val showDownload = !isOutgoing &&
        (status == Interaction.TransferStatus.TRANSFER_AWAITING_HOST ||
         status == Interaction.TransferStatus.FILE_AVAILABLE)

    // Long-press menu, as in jami-android-client: Open/Save/Share/Delete file once the transfer
    // is complete (sent or received), Delete message on your own messages.
    val completedPath = message.destinationPath
        ?.takeIf { status == Interaction.TransferStatus.TRANSFER_FINISHED }
    val hasMenu = completedPath != null || isOutgoing
    var showMenu by remember { mutableStateOf(false) }
    val openMenu = { if (hasMenu) showMenu = true }
    // Tapping a finished file without an in-app preview opens it in another app (e.g. .mpeg).
    val tapToOpen = completedPath != null && !message.isPicture && !message.isVideo
    // Tapping a failed outgoing transfer re-sends it, mirroring ChatBubble's failed-text retry.
    val tapToRetry = isError && isOutgoing && message.destinationPath != null

    val statusText = when (status) {
        Interaction.TransferStatus.TRANSFER_CREATED        -> stringResource(Res.string.file_transfer_status_created)
        Interaction.TransferStatus.TRANSFER_AWAITING_PEER  -> stringResource(Res.string.file_transfer_status_wait_peer_acceptance)
        Interaction.TransferStatus.TRANSFER_AWAITING_HOST,
        Interaction.TransferStatus.FILE_AVAILABLE          -> stringResource(Res.string.file_transfer_tap_to_download)
        Interaction.TransferStatus.TRANSFER_ONGOING        ->
            "${formatFileSize(message.bytesProgress)} / ${formatFileSize(message.totalSize)}"
        Interaction.TransferStatus.TRANSFER_FINISHED       -> formatFileSize(message.totalSize)
        Interaction.TransferStatus.TRANSFER_CANCELED       -> stringResource(Res.string.file_transfer_status_canceled)
        Interaction.TransferStatus.TRANSFER_ERROR,
        Interaction.TransferStatus.FAILURE                 -> stringResource(Res.string.file_transfer_status_error)
        Interaction.TransferStatus.TRANSFER_UNJOINABLE_PEER -> stringResource(Res.string.file_transfer_status_unjoinable_peer)
        Interaction.TransferStatus.TRANSFER_TIMEOUT_EXPIRED -> stringResource(Res.string.file_transfer_status_timed_out)
        Interaction.TransferStatus.FILE_REMOVED            -> stringResource(Res.string.file_transfer_status_removed)
        else                                               -> ""
    }

    val timeText = formatMessageTime(message.timestamp)

    // A transfer is never part of a run (the reference's `isAlwaysSingleMsg`), so it always
    // carries the sender's name and avatar in a group — the same two rules as a text bubble,
    // applied here so one person's photo and their words are attributed alike.
    val hasAvatarGutter = !isOutgoing && isGroup

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = JamiTheme.spacing.xxs),
        verticalAlignment = Alignment.Bottom,
    ) {
      if (hasAvatarGutter) {
        JamiAvatar(
            displayName = message.author,
            avatarBytes = authorAvatar,
            size = AvatarSize.Small,
            // Named by the label above the bubble; announcing it here would repeat the sender.
            contentDescription = null,
        )
        Spacer(modifier = Modifier.width(JamiTheme.spacing.xs))
      }
      Column(
        modifier = Modifier.weight(1f),
        horizontalAlignment = if (isOutgoing) Alignment.End else Alignment.Start,
      ) {
        if (hasAvatarGutter && message.author.isNotEmpty()) {
            Text(
                text = message.author,
                style = JamiTheme.typography.labelSmall,
                color = JamiTheme.colors.onSurfaceVariant,
                modifier = Modifier.padding(
                    start = JamiTheme.spacing.m,
                    bottom = JamiTheme.spacing.xxs,
                ),
            )
        }
      Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = alignment,
    ) {
        Box {
        Surface(
            modifier = Modifier
                .widthIn(min = 160.dp, max = 280.dp)
                .clip(bubbleShape)
                .combinedClickable(
                    onClick = {
                        if (tapToRetry) onRetry()
                        else if (tapToOpen) completedPath?.let(onOpen)
                    },
                    onLongClick = openMenu,
                ),
            color = bubbleColor,
            shape = bubbleShape,
        ) {
            Column(modifier = Modifier.padding(JamiTheme.spacing.s)) {
                // ── Quoted original, when the file answers a message (same as ChatBubble) ──
                message.replyTo?.let { reply ->
                    ReplyQuote(
                        reply = reply,
                        textColor = contentColor,
                        onClick = { onReplyQuoteClick(reply.messageId) },
                        modifier = Modifier.padding(bottom = JamiTheme.spacing.xs),
                    )
                }
                // ── Main row: icon + info + optional download button ──
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(JamiTheme.spacing.xs),
                ) {
                    Icon(
                        imageVector = if (isError) Icons.Default.Warning else Icons.Default.AttachFile,
                        contentDescription = null,
                        tint = if (isError) JamiTheme.colors.error else contentColor,
                        modifier = Modifier.size(24.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = message.text,
                            style = JamiTheme.typography.bodyMedium,
                            color = contentColor,
                            maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        )
                        if (statusText.isNotEmpty()) {
                            Text(
                                text = statusText,
                                style = JamiTheme.typography.bodySmall,
                                color = contentColor.copy(alpha = 0.8f),
                            )
                        }
                    }
                    if (showDownload) {
                        IconButton(
                            onClick = onAccept,
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.FileDownload,
                                contentDescription = stringResource(Res.string.file_download_button),
                                tint = contentColor,
                            )
                        }
                    }
                }

                // ── Image preview (completed pictures only) — tap to open full-screen viewer ──
                if (picturePath != null) {
                    Spacer(modifier = Modifier.height(JamiTheme.spacing.xs))
                    AsyncImage(
                        model = ImageRequest.Builder(LocalPlatformContext.current)
                            .data(picturePath.toPath())
                            .build(),
                        contentDescription = message.text,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 200.dp)
                            .clip(RoundedCornerShape(JamiTheme.radius.s))
                            // The thumbnail end of the shared-element transition into the
                            // full-screen viewer: keyed on the file, so the viewer's image is
                            // recognised as the same thing and flies out of this bubble.
                            .sharedMediaElement(mediaSharedKey(picturePath))
                            .combinedClickable(
                                onClick = { onImageClick(picturePath) },
                                onLongClick = openMenu,
                            ),
                        contentScale = ContentScale.Crop,
                    )
                }

                // ── Video preview (completed videos only) — tap to open player ──
                if (message.isVideo &&
                    message.transferStatus == Interaction.TransferStatus.TRANSFER_FINISHED &&
                    message.destinationPath != null
                ) {
                    Spacer(modifier = Modifier.height(JamiTheme.spacing.xs))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 200.dp)
                            .clip(RoundedCornerShape(JamiTheme.radius.s))
                            .background(Color.Black)
                            .combinedClickable(
                                onClick = { onVideoClick(message.destinationPath, message.text) },
                                onLongClick = openMenu,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (videoThumbnail != null) {
                            Image(
                                bitmap = videoThumbnail!!,
                                contentDescription = null,
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop,
                            )
                        }
                        // Play icon overlay
                        Box(
                            modifier = Modifier
                                .size(56.dp)
                                .clip(RoundedCornerShape(28.dp))
                                .background(Color.Black.copy(alpha = 0.5f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Default.PlayArrow,
                                contentDescription = stringResource(Res.string.control_play),
                                tint = androidx.compose.ui.graphics.Color.White,
                                modifier = Modifier.size(36.dp),
                            )
                        }
                    }
                }

                // ── Progress bar (TRANSFER_ONGOING only) ──
                if (isOngoing) {
                    Spacer(modifier = Modifier.height(JamiTheme.spacing.xs))
                    if (message.totalSize > 0L) {
                        LinearProgressIndicator(
                            progress = { (message.bytesProgress.toFloat() / message.totalSize.toFloat()).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(),
                            color = contentColor,
                            trackColor = contentColor.copy(alpha = 0.3f),
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            color = contentColor,
                            trackColor = contentColor.copy(alpha = 0.3f),
                        )
                    }
                }

                // ── Timestamp (right-aligned) ──
                Spacer(modifier = Modifier.height(JamiTheme.spacing.xxs))
                Text(
                    text = timeText,
                    style = JamiTheme.typography.labelSmall,
                    color = timeColor,
                    modifier = Modifier.align(Alignment.End),
                )
            }
        }

        DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
            if (onReply != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(Res.string.menu_message_reply)) },
                    onClick = { showMenu = false; onReply() },
                )
            }
            if (completedPath != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(Res.string.menu_file_open)) },
                    onClick = { showMenu = false; onOpen(completedPath) },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(Res.string.menu_file_save)) },
                    onClick = { showMenu = false; onSave(completedPath) },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(Res.string.menu_file_share)) },
                    onClick = { showMenu = false; onShare(completedPath) },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(Res.string.menu_file_delete)) },
                    onClick = { showMenu = false; onDeleteFile() },
                )
            }
            // "Delete file" above removes this device's copy and needs no grant; removing the
            // interaction itself is a commit, and takes the daemon's file-delete grant.
            if (isOutgoing && canDelete) {
                DropdownMenuItem(
                    text = { Text(stringResource(Res.string.menu_message_delete)) },
                    onClick = { showMenu = false; onDelete() },
                )
            }
        }
        }
    }
      }
    }
}

/**
 * Message input bar with text field and send button.
 * Matches jami-android-client appearance with card container and action buttons.
 *
 * **Renders nothing when neither text nor files may be sent** — a follower reading a feed they
 * cannot post to, for instance. It used to keep the card, put "You cannot write in this
 * conversation." in the field as a placeholder, and leave an overflow button whose menu had a
 * single dead entry in it. The reference has no such notice; it takes the composer away:
 * `cvMessageInput.isVisible = ... && (canText || canFile)`, with `msgInputTxt.isVisible = canText`
 * separately, so the `canSendText == false, canSendFile == true` case keeps a composer with no
 * text field. `conversation_read_only` was ours alone — upstream has no equivalent string.
 */
@Composable
private fun MessageInputBar(
    value: String,
    onValueChange: (String) -> Unit,
    onSend: () -> Unit,
    onSendEmoji: () -> Unit = {},
    onTakePicture: () -> Unit = {},
    onSelectMedia: () -> Unit = {},
    onSendFile: () -> Unit = {},
    onShareLocation: () -> Unit = {},
    onStartAudioRecording: () -> Unit = {},
    onRecordVideo: () -> Unit = {},
    onChatExtensionsUnsupported: () -> Unit = {},
    focusRequester: FocusRequester = remember { FocusRequester() },
    /** The daemon's text grant: false leaves the field and send button inert. */
    canSendText: Boolean = true,
    /** The daemon's file grant: false removes the attachment entries from the overflow menu. */
    canSendFile: Boolean = true,
    /** The createDocument grant (swarms only): shows "New document" in the menu. */
    canCreateDocument: Boolean = false,
    /**
     * Whether to offer "Chat extensions" in the overflow menu.
     *
     * The reference's condition is `JamiService.getPluginsEnabled() &&
     * !JamiService.getChatHandlers().isEmpty()`; ours is false because we have no plugin support
     * at all — the entry's only action is a snackbar reading "Plugins not yet supported". It was
     * the one item in this menu with no condition on it, so a follower who could neither write
     * nor attach still got an overflow button holding nothing but that.
     *
     * Not read from the daemon yet on purpose: `getPluginsEnabled`/`getChatHandlers` exist in the
     * Android SWIG bindings but not in the Apple wrapper, whose static library cannot be rebuilt
     * off a Mac, so putting them on `DaemonBridgeApi` today would mean an Apple actual that
     * returns a hardcoded false. When plugins are implemented, this is the one place to change.
     */
    canUseChatExtensions: Boolean = false,
    onNewDocument: () -> Unit = {},
    /** Files pasted with ⌘V / Ctrl+V (see [clipboardFilesForPaste]); only when [canSendFile]. */
    onPasteFiles: (List<String>) -> Unit = {},
    /** Starts speech-to-text; null hides the button (see [rememberSpeechToText]). */
    onDictate: (() -> Unit)? = null,
    /**
     * Overrides the field's hint; null uses "Write message".
     *
     * A feed sets it to "Write a comment" while a post is being replied to. That is the only
     * feed-specific thing about the composer — whether a follower may post at all is already
     * decided by [canSendText], which takes the reply target into account.
     */
    composerHint: String? = null,
) {
    // Nothing can be sent at all: no card, no placeholder, no overflow button.
    if (!canSendText && !canSendFile) return

    var showMenu by remember { mutableStateOf(false) }

    // Outer container with background
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = Color.Transparent,
    ) {
        // Card container matching Android's cvMessageInput
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    horizontal = 16.dp,
                    vertical = 8.dp,
                ),
            shape = RoundedCornerShape(24.dp),
            elevation = CardDefaults.cardElevation(defaultElevation = 4.dp),
            colors = CardDefaults.cardColors(
                containerColor = JamiTheme.colors.surface,
            ),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Menu button (3 dots) with dropdown. Every entry below is conditional, so the
                // button only earns its place when at least one of them will be there; the
                // reference merely disables it, which still leaves an empty menu to open.
                val hasMenuItems = canSendText || canSendFile || canCreateDocument || canUseChatExtensions
                if (hasMenuItems) Box {
                    IconButton(
                        onClick = { showMenu = true },
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.MoreVert,
                            contentDescription = stringResource(Res.string.content_desc_message_options),
                            tint = JamiTheme.colors.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }

                    DropdownMenu(
                        expanded = showMenu,
                        onDismissRequest = { showMenu = false },
                    ) {
                        // Share location sends a message into the conversation, so it
                        // follows the text grant rather than the file one.
                        if (canSendText) {
                            // Share location
                            DropdownMenuItem(
                                text = { Text(stringResource(Res.string.conversation_share_location)) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.LocationOn,
                                        contentDescription = null,
                                    )
                                },
                                onClick = {
                                    showMenu = false
                                    onShareLocation()
                                },
                            )
                        }

                        if (canCreateDocument) {
                            DropdownMenuItem(
                                text = { Text(stringResource(Res.string.collab_new_document)) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Description,
                                        contentDescription = null,
                                    )
                                },
                                onClick = {
                                    showMenu = false
                                    onNewDocument()
                                },
                            )
                        }

                        if (canSendFile) {
                            // Record audio
                            DropdownMenuItem(
                                text = { Text(stringResource(Res.string.conversation_send_audio)) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Mic,
                                        contentDescription = null,
                                    )
                                },
                                onClick = {
                                    showMenu = false
                                    onStartAudioRecording()
                                },
                            )

                            // Record video
                            DropdownMenuItem(
                                text = { Text(stringResource(Res.string.conversation_send_video)) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Videocam,
                                        contentDescription = null,
                                    )
                                },
                                onClick = {
                                    showMenu = false
                                    onRecordVideo()
                                },
                            )

                            // Select media (gallery)
                            DropdownMenuItem(
                                text = { Text(stringResource(Res.string.select_media)) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Photo,
                                        contentDescription = null,
                                    )
                                },
                                onClick = {
                                    showMenu = false
                                    onSelectMedia()
                                },
                            )

                            // Send file
                            DropdownMenuItem(
                                text = { Text(stringResource(Res.string.send_file)) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.AttachFile,
                                        contentDescription = null,
                                    )
                                },
                                onClick = {
                                    showMenu = false
                                    onSendFile()
                                },
                            )
                        }

                        // Chat extensions
                        if (canUseChatExtensions) {
                            DropdownMenuItem(
                                text = { Text(stringResource(Res.string.chat_extensions)) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Extension,
                                        contentDescription = null,
                                    )
                                },
                                onClick = {
                                    showMenu = false
                                    onChatExtensionsUnsupported()
                                },
                            )
                        }
                    }
                }

                // Camera button — a picture is a file transfer, so it follows that grant.
                if (canSendFile) {
                    IconButton(
                        onClick = onTakePicture,
                        // 48dp is the Material minimum touch target; the icon inside stays 20dp.
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.PhotoCamera,
                            contentDescription = stringResource(Res.string.content_desc_take_photo),
                            tint = JamiTheme.colors.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                // Dictation (TV only, plan_tv A3): speaking into the remote instead of typing on an
                // on-screen keyboard. Null on a phone and where there is no recogniser.
                if (onDictate != null && canSendText) {
                    IconButton(onClick = onDictate, modifier = Modifier.size(48.dp)) {
                        Icon(
                            imageVector = Icons.Default.KeyboardVoice,
                            contentDescription = stringResource(Res.string.conversation_input_speech_hint),
                            tint = JamiTheme.colors.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                // Text input field — BasicTextField for full padding control.
                //
                // Hidden outright when text is not granted, as the reference does
                // (`msgInputTxt.isVisible = canText`). Reaching here with canSendText false means
                // files are still allowed, so the bar keeps its attachment and camera buttons and
                // simply has nowhere to type — rather than a field that cannot be typed in
                // wearing a notice explaining itself.
                val writeAMessage = composerHint ?: stringResource(Res.string.write_a_message)
                if (canSendText) {
                // Selection is kept here; text set from outside (an edit fills the composer)
                // gets the cursor at its end. With a plain String value the cursor stayed at
                // the start, so typing went in front of the text being edited.
                var fieldState by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
                val fieldValue = if (fieldState.text == value) fieldState
                    else TextFieldValue(value, TextRange(value.length))
                BasicTextField(
                    value = fieldValue,
                    onValueChange = {
                        fieldState = it
                        if (it.text != value) onValueChange(it.text)
                    },
                    // Read-only rather than removed: the bar keeps its shape, and the
                    // placeholder below says why nothing can be typed.
                    readOnly = !canSendText,
                    modifier = Modifier
                        .weight(1f)
                        .padding(vertical = 8.dp)
                        // The placeholder is drawn in decorationBox and disappears as soon as
                        // there is text, so the field was unnamed exactly while in use.
                        .semantics { contentDescription = writeAMessage }
                        .testTag(TestTags.MESSAGE_INPUT)
                        .focusRequester(focusRequester)
                        // A copied image or file is sent on paste, as in the desktop clients;
                        // text falls through to the field. Platforms without a keyboard paste
                        // of files get an empty list and nothing changes.
                        .onPreviewKeyEvent { event ->
                            if (!canSendFile || event.type != KeyEventType.KeyDown || event.key != Key.V ||
                                !(event.isMetaPressed || event.isCtrlPressed)
                            ) return@onPreviewKeyEvent false
                            val files = clipboardFilesForPaste()
                            if (files.isEmpty()) return@onPreviewKeyEvent false
                            onPasteFiles(files)
                            true
                        },
                    textStyle = JamiTheme.typography.bodyLarge.copy(
                        color = JamiTheme.colors.onSurface,
                    ),
                    cursorBrush = SolidColor(JamiTheme.colors.primary),
                    maxLines = 5,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { onSend() }),
                    decorationBox = { innerTextField ->
                        Box(contentAlignment = Alignment.CenterStart) {
                            if (value.isEmpty()) {
                                Text(
                                    text = writeAMessage,
                                    style = JamiTheme.typography.bodyLarge,
                                    color = JamiTheme.colors.onSurfaceVariant,
                                )
                            }
                            innerTextField()
                        }
                    },
                )
                } else {
                    // Keep the attachment buttons at the ends of the bar where they were, rather
                    // than letting them collapse together into the middle.
                    Spacer(Modifier.weight(1f))
                }

                // Send button or thumbs up emoji button
                if (!canSendText) {
                    // Nothing to offer: no send, and no one-tap emoji either — that is a
                    // message too.
                } else if (value.isNotBlank()) {
                    // Send button (visible when text is present)
                    IconButton(
                        onClick = onSend,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Send,
                            contentDescription = stringResource(Res.string.content_desc_send),
                            tint = JamiTheme.colors.primary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                } else {
                    // Thumbs up emoji button (visible when text is empty)
                    // The label sits on the button: its only child is the emoji glyph, which a
                    // screen reader would otherwise read out as the character's own name.
                    val thumbsUpDesc = stringResource(Res.string.content_desc_send_thumbs_up)
                    IconButton(
                        onClick = onSendEmoji,
                        modifier = Modifier
                            .size(40.dp)
                            .semantics { contentDescription = thumbsUpDesc },
                    ) {
                        Text(
                            text = stringResource(Res.string.conversation_default_emoji),
                            fontSize = 18.sp,
                            lineHeight = 18.sp,
                            modifier = Modifier.clearAndSetSemantics { },
                        )
                    }
                }
            }
        }
    }
}

/**
 * Search results panel shown in place of the message list when search is active.
 *
 * - Empty query → hint to start typing
 * - Non-empty query, no results → "No results found"
 * - Results → scrollable list of tappable message items
 */
@Composable
private fun SearchResultsPanel(
    results: List<MessageItem>,
    query: String,
    modifier: Modifier = Modifier,
    onResultClick: (messageId: String) -> Unit,
) {
    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.TopCenter,
    ) {
        when {
            query.isBlank() -> {
                Text(
                    text = stringResource(Res.string.search_hint_type_to_search),
                    style = JamiTheme.typography.bodyMedium,
                    color = JamiTheme.colors.onSurfaceVariant,
                    modifier = Modifier.padding(JamiTheme.spacing.xl),
                )
            }
            results.isEmpty() -> {
                Text(
                    text = stringResource(Res.string.search_no_results),
                    style = JamiTheme.typography.bodyMedium,
                    color = JamiTheme.colors.onSurfaceVariant,
                    modifier = Modifier.padding(JamiTheme.spacing.xl),
                )
            }
            else -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    reverseLayout = false,
                    verticalArrangement = Arrangement.spacedBy(JamiTheme.spacing.xxs),
                ) {
                    item {
                        Text(
                            text = stringResource(Res.string.search_results_count, results.size),
                            style = JamiTheme.typography.labelMedium,
                            color = JamiTheme.colors.onSurfaceVariant,
                            modifier = Modifier.padding(
                                horizontal = JamiTheme.spacing.l,
                                vertical = JamiTheme.spacing.s,
                            ),
                        )
                    }
                    items(items = results, key = { "sr_${it.id}" }) { message ->
                        SearchResultItem(
                            message = message,
                            query = query,
                            onClick = { onResultClick(message.id) },
                        )
                    }
                }
            }
        }
    }
}

/**
 * Single search result item. Shows the message bubble with the matching
 * text fragment highlighted and a tap-to-navigate handler.
 */
@Composable
private fun SearchResultItem(
    message: MessageItem,
    query: String,
    onClick: () -> Unit,
) {
    val isOutgoing = message.isOutgoing
    val alignment = if (isOutgoing) Alignment.CenterEnd else Alignment.CenterStart
    val bubbleColor = if (isOutgoing) JamiTheme.colors.messageSent else JamiTheme.colors.messageReceived
    val textColor = if (isOutgoing) JamiTheme.colors.onMessageSent else JamiTheme.colors.onMessageReceived
    val timeColor = textColor.copy(alpha = 0.7f)
    val bubbleShape = RoundedCornerShape(JamiTheme.radius.m)
    val timeText = formatMessageTime(message.timestamp)
    val timeFontSize = JamiTheme.typography.labelSmall.fontSize
    // Only a timestamp overlays this bubble; see the main bubble for why this is a placeholder
    // and not spaces.
    val overlayReserve = with(LocalDensity.current) { JamiTheme.spacing.xs.toSp() }
    val highlightColor = JamiTheme.colors.accent.copy(alpha = 0.45f)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = JamiTheme.spacing.l, vertical = JamiTheme.spacing.xxs),
        contentAlignment = alignment,
    ) {
        Surface(
            modifier = Modifier
                .widthIn(max = 280.dp)
                .clickable(onClick = onClick),
            shape = bubbleShape,
            color = bubbleColor,
        ) {
            Box(
                modifier = Modifier.padding(
                    horizontal = JamiTheme.spacing.m,
                    vertical = JamiTheme.spacing.s,
                ),
            ) {
                Text(
                    text = buildAnnotatedString {
                        append(highlightQueryInText(message.text, query, highlightColor))
                        withStyle(SpanStyle(color = Color.Transparent, fontSize = timeFontSize)) {
                            append(timeText)
                        }
                        appendInlineContent(OVERLAY_SPACER_ID, " ")
                    },
                    inlineContent = mapOf(
                        OVERLAY_SPACER_ID to InlineTextContent(
                            Placeholder(
                                width = overlayReserve,
                                height = timeFontSize,
                                placeholderVerticalAlign = PlaceholderVerticalAlign.TextBottom,
                            ),
                        ) { },
                    ),
                    style = JamiTheme.typography.bodyMedium,
                    color = textColor,
                )
                Text(
                    text = timeText,
                    style = JamiTheme.typography.labelSmall,
                    color = timeColor,
                    modifier = Modifier.align(Alignment.BottomEnd),
                )
            }
        }
    }
}

/**
 * Build an [AnnotatedString] with all occurrences of [query] in [text]
 * wrapped in a highlight [SpanStyle].
 */
private fun highlightQueryInText(text: String, query: String, highlightColor: Color): AnnotatedString {
    if (query.isBlank()) return AnnotatedString(text)
    return buildAnnotatedString {
        val lower = text.lowercase()
        val lowerQuery = query.lowercase()
        var cursor = 0
        while (cursor <= text.length) {
            val matchStart = lower.indexOf(lowerQuery, cursor)
            if (matchStart == -1) {
                append(text.substring(cursor))
                break
            }
            append(text.substring(cursor, matchStart))
            withStyle(SpanStyle(background = highlightColor)) {
                append(text.substring(matchStart, matchStart + query.length))
            }
            cursor = matchStart + query.length
        }
    }
}

/**
 * Format a message timestamp for display.
 */
private fun formatMessageTime(timestamp: Long): String {
    if (timestamp <= 0L) return ""
    val dt = Instant.fromEpochMilliseconds(timestamp)
        .toLocalDateTime(TimeZone.currentSystemDefault())
    return "${dt.hour.toString().padStart(2, '0')}:${dt.minute.toString().padStart(2, '0')}"
}

/**
 * Banner showing that a contact is sharing their location.
 * Tapping the banner opens the location sharing screen to view the contact's location.
 */
@Composable
private fun LocationSharingBanner(
    contactName: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        color = JamiTheme.colors.surfaceVariant,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = JamiTheme.spacing.m, vertical = JamiTheme.spacing.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Default.LocationOn,
                contentDescription = null,
                tint = JamiTheme.colors.primary,
                modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.width(JamiTheme.spacing.s))
            Text(
                text = stringResource(Res.string.location_share_contact, contactName),
                style = JamiTheme.typography.bodyMedium,
                color = JamiTheme.colors.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = null,
                tint = JamiTheme.colors.onSurfaceVariant,
                modifier = Modifier
                    .size(16.dp)
                    .graphicsLayer { rotationZ = 180f },
            )
        }
    }
}

/**
 * A small card rendered below a chat bubble showing the title and description
 * extracted from the first URL in the message text.
 */
@Composable
private fun LinkPreviewCard(
    preview: net.jami.ui.utils.LinkPreview,
    bubbleColor: Color,
    textColor: Color,
    modifier: Modifier = Modifier,
) {
    val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current
    Surface(
        onClick = { runCatching { uriHandler.openUri(preview.url) } },
        modifier = modifier.widthIn(max = 280.dp),
        shape = RoundedCornerShape(JamiTheme.radius.s),
        color = bubbleColor,
        border = BorderStroke(1.dp, textColor.copy(alpha = 0.2f)),
    ) {
        Column(modifier = Modifier.padding(JamiTheme.spacing.s)) {
            Text(
                text = preview.url
                    .removePrefix("https://")
                    .removePrefix("http://")
                    .substringBefore("/"),
                style = JamiTheme.typography.labelSmall,
                color = textColor.copy(alpha = 0.6f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = preview.title,
                style = JamiTheme.typography.bodySmall,
                color = textColor,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (!preview.description.isNullOrEmpty()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = preview.description,
                    style = JamiTheme.typography.labelSmall,
                    color = textColor.copy(alpha = 0.75f),
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * All reactions of a message in one chip that overlaps the bottom edge of the bubble, like
 * jami-android-client's `reaction_chip` (item_conv_msg_*.xml: marginTop -4dp, 8dp in from the
 * bubble's start/end, background colour with a 2dp outline in the bubble colour, 5dp corners).
 * Text follows ConversationAdapter.configureReactions: emojis by descending count, the count
 * appended only when above 1 (e.g. "👍3😍").
 *
 * Tapping opens the individual reactions, your own highlighted: picking one of yours removes
 * it (jami-android-client's reaction visualizer), picking another adds that emoji as yours.
 */
@Composable
private fun ReactionChip(
    reactions: List<ReactionGroup>,
    outlineColor: Color,
    onReact: (String) -> Unit,
    onRemoveReaction: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val sorted = remember(reactions) { reactions.sortedByDescending { it.count } }
    val label = remember(sorted) {
        sorted.joinToString("") { if (it.count > 1) "${it.emoji}${it.count}" else it.emoji }
    }
    var expanded by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(5.dp)
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current

    Box(
        modifier = modifier
            // Overlap the bubble by 4dp without leaving a matching gap below (negative margin).
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints)
                val overlap = 4.dp.roundToPx()
                layout(placeable.width, (placeable.height - overlap).coerceAtLeast(0)) {
                    placeable.place(0, -overlap)
                }
            },
    ) {
        Surface(
            onClick = { expanded = true },
            shape = shape,
            color = JamiTheme.colors.surface,
            border = BorderStroke(2.dp, outlineColor),
        ) {
            Text(
                text = label,
                fontSize = 14.sp,
                maxLines = 1,
                color = JamiTheme.colors.onSurface,
                modifier = Modifier.padding(5.dp),
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            sorted.forEach { reaction ->
                DropdownMenuItem(
                    text = {
                        Text(
                            text = if (reaction.count > 1) "${reaction.emoji}  ${reaction.count}" else reaction.emoji,
                            color = if (reaction.isMine) JamiTheme.colors.primary else JamiTheme.colors.onSurface,
                        )
                    },
                    onClick = {
                        expanded = false
                        // Like jami-android-client's reaction visualizer: your own reaction is
                        // removed; someone else's is added as yours.
                        haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.VirtualKey)
                        if (reaction.isMine) onRemoveReaction(reaction.emoji) else onReact(reaction.emoji)
                    },
                )
            }
        }
    }
}

/**
 * The quoted original inside a reply bubble: its author ("You" for own messages) and text.
 * Tapping it scrolls to the original (jami-android-client configureReplyIndicator).
 */
@Composable
private fun ReplyQuote(
    reply: ReplyPreview,
    textColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(JamiTheme.radius.xs)
    Row(
        modifier = modifier
            .clip(shape)
            .background(textColor.copy(alpha = 0.12f))
            .clickable(enabled = reply.isLoaded, onClick = onClick)
            .height(IntrinsicSize.Min),
    ) {
        Box(
            Modifier
                .width(3.dp)
                .fillMaxHeight()
                .background(JamiTheme.colors.accent)
        )
        Column(Modifier.padding(horizontal = JamiTheme.spacing.s, vertical = JamiTheme.spacing.xxs)) {
            Text(
                text = when {
                    !reply.isLoaded -> stringResource(Res.string.in_reply_to)
                    reply.author == null -> stringResource(Res.string.conversation_reply_you)
                    else -> reply.author
                },
                style = JamiTheme.typography.labelSmall,
                color = textColor,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (reply.text.isNotEmpty()) {
                Text(
                    text = reply.text,
                    style = JamiTheme.typography.bodySmall,
                    color = textColor.copy(alpha = 0.8f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Swipe a message towards the end to reply to it (jami-android-client MessageSwipeController).
 * The row follows the finger up to [maxOffset] and springs back; releasing past [threshold]
 * triggers [onReply]. Vertical drags stay with the list.
 *
 * One light tick as the drag crosses [threshold] (and again if it is crossed anew), the
 * reference's HapticFeedbackConstants.KEYBOARD_TAP in ActionHelper: the release will reply.
 */
private fun Modifier.swipeToReply(
    enabled: Boolean,
    threshold: androidx.compose.ui.unit.Dp = 56.dp,
    maxOffset: androidx.compose.ui.unit.Dp = 80.dp,
    onReply: () -> Unit,
): Modifier = if (!enabled) this else composed {
    val offset = remember { androidx.compose.animation.core.Animatable(0f) }
    val scope = rememberCoroutineScope()
    val density = androidx.compose.ui.platform.LocalDensity.current
    val thresholdPx = with(density) { threshold.toPx() }
    val maxPx = with(density) { maxOffset.toPx() }
    val currentOnReply by rememberUpdatedState(onReply)
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    var armed by remember { mutableStateOf(false) }
    this
        .pointerInput(Unit) {
            detectHorizontalDragGestures(
                onDragEnd = {
                    if (offset.value >= thresholdPx) currentOnReply()
                    armed = false
                    scope.launch { offset.animateTo(0f) }
                },
                onDragCancel = {
                    armed = false
                    scope.launch { offset.animateTo(0f) }
                },
            ) { change, dragAmount ->
                change.consume()
                val next = (offset.value + dragAmount).coerceIn(0f, maxPx)
                val pastThreshold = next >= thresholdPx
                if (pastThreshold && !armed) {
                    haptics.performHapticFeedback(
                        androidx.compose.ui.hapticfeedback.HapticFeedbackType.GestureThresholdActivate
                    )
                }
                armed = pastThreshold
                scope.launch { offset.snapTo(next) }
            }
        }
        .offset { IntOffset(offset.value.roundToInt(), 0) }
}

/**
 * The members matching the `@` being typed, as chips above the composer.
 *
 * A row rather than a popup: a popup over the thread hides the message being replied to, and
 * on a phone the keyboard already owns the bottom half of the screen.
 */
@Composable
private fun MentionSuggestions(
    names: List<String>,
    onSelect: (String) -> Unit,
) {
    LazyRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = JamiTheme.spacing.s, vertical = JamiTheme.spacing.xs),
        horizontalArrangement = Arrangement.spacedBy(JamiTheme.spacing.xs),
    ) {
        items(names, key = { it }) { name ->
            SuggestionChip(
                onClick = { onSelect(name) },
                label = { Text(name) },
            )
        }
    }
}

/**
 * "A call is happening here — join it."
 *
 * Deliberately not styled as an error or a warning: it is an invitation, and the one moment the
 * app has to offer it. It sits above the message list so it stays visible while reading back,
 * because a call that scrolled off screen is a call nobody joins.
 */
@Composable
private fun OngoingCallStrip(onJoin: () -> Unit) {
    val joinLabel = stringResource(Res.string.conversation_action_go_to_call)
    Surface(
        color = JamiTheme.colors.primary,
        contentColor = JamiTheme.colors.onPrimary,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                // One tap target spanning the strip, labelled as the action it performs, so a
                // screen reader offers "join call" rather than reading a sentence and a button.
                .clickable(onClick = onJoin)
                .semantics {
                    role = Role.Button
                    contentDescription = joinLabel
                }
                .padding(horizontal = JamiTheme.spacing.m, vertical = JamiTheme.spacing.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Default.Call,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(JamiTheme.spacing.s))
            Text(
                text = stringResource(Res.string.ongoing_call),
                style = JamiTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = stringResource(Res.string.conversation_action_go_to_call),
                style = JamiTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}
