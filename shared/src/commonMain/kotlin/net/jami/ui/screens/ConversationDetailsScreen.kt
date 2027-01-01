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

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import jami_kmp.shared.generated.resources.Res
import jami_kmp.shared.generated.resources.collab_documents
import jami_kmp.shared.generated.resources.leave_conversation
import jami_kmp.shared.generated.resources.conversation_info_contact_you
import jami_kmp.shared.generated.resources.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import net.jami.ui.components.container.JamiModalSheet
import net.jami.di.getViewModel
import net.jami.model.MemberRole
import net.jami.ui.components.actions.JamiIconButton
import net.jami.ui.components.content.AvatarSize
import net.jami.ui.components.content.ConversationFilesGrid
import net.jami.ui.components.content.JamiAvatar
import net.jami.ui.components.notification.JamiAlertDialog
import net.jami.ui.platform.AppPermission
import net.jami.ui.platform.FilePickerEffect
import net.jami.ui.platform.ImageCaptureEffect
import net.jami.ui.platform.PermissionRequesterEffect
import net.jami.ui.theme.JamiTheme
import net.jami.ui.theme.rememberTvFocusMemory
import net.jami.ui.theme.tvFocusRestorable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import net.jami.ui.viewmodel.AddMemberResult
import net.jami.ui.viewmodel.ContactDetailsViewModel
import net.jami.utils.FileUtils
import net.jami.utils.QRCodeColors
import net.jami.utils.QRCodeUtils
import net.jami.utils.shareText
import org.jetbrains.compose.resources.stringResource

/**
 * Conversation details screen mirroring the official Jami Android client layout.
 *
 * Upper half (this iteration):
 * - Large avatar + display name + username
 * - Audio / Video call action buttons
 * - Tab row: Details | Files
 * - Details tab: identity card (registered username, Jami ID, QR/Share)
 *                + conversation card (Secure P2P, conversation type, Swarm ID)
 * - Files tab: every file shared in the conversation, filtered by kind
 *
 * @param conversationId The conversation ID (raw ring ID / swarm hex) to display.
 * @param onBack Called when the user navigates back.
 * @param onCallClick Called with the callee (peer URI, or the conversation id for a group)
 *   and an `isVideo` flag when a call button is tapped. Shaped like [ChatScreen]'s callback of
 *   the same name so both can hand the navigator the same route.
 * @param onQrClick Called when the QR code button is tapped.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConversationDetailsScreen(
    conversationId: String,
    onBack: () -> Unit,
    onCallClick: (contactId: String, isVideo: Boolean) -> Unit = { _, _ -> },
    onQrClick: () -> Unit = {},
    onOpenDocument: (accountId: String, conversationId: String, documentId: String, name: String) -> Unit = { _, _, _, _ -> },
) {
    val viewModel = getViewModel<ContactDetailsViewModel>()
    val documentsViewModel = getViewModel<net.jami.ui.viewmodel.CollabDocumentsViewModel>()
    val filesViewModel = getViewModel<net.jami.ui.viewmodel.ConversationFilesViewModel>()
    val filesState by filesViewModel.state.collectAsState()
    val state by viewModel.state.collectAsState()
    val detailsFocusMemory = rememberTvFocusMemory()
    var selectedTab by remember { mutableIntStateOf(0) }
    var showQrSheet by remember { mutableStateOf(false) }
    var qrBitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    var showGroupTitleDialog by remember { mutableStateOf(false) }
    var showGroupAvatarPicker by remember { mutableStateOf(false) }
    var showGroupPhotoMenu by remember { mutableStateOf(false) }
    var showGroupCamera by remember { mutableStateOf(false) }
    var requestGroupCamera by remember { mutableStateOf(false) }
    val coroutineScope = androidx.compose.runtime.rememberCoroutineScope()
    val shareSubject = stringResource(Res.string.share_contact_subject)
    val shareBody = stringResource(
        Res.string.share_contact_body,
        state.displayName.ifEmpty { state.identityHash },
        "https://jami.net",
    )
    @Suppress("DEPRECATION")  // LocalClipboardManager: see ChatScreen
    val clipboardManager = LocalClipboardManager.current

    fun copyToClipboard(value: String) {
        clipboardManager.setText(AnnotatedString(value))
    }

    LaunchedEffect(conversationId) {
        viewModel.loadContact(conversationId)
        filesViewModel.load(conversationId)
    }

    // The contact was deleted, blocked, left, or removed from another device: there is nothing
    // left to show here, so leave — the screen used to stay open on a deleted conversation.
    LaunchedEffect(state.isGone) {
        if (state.isGone) onBack()
    }

    // Group / feed avatar — admins only, mirrors AccountSettingsScreen's own-profile avatar flow.
    //
    // Tapping it used to open the gallery and nothing else. The reference serves this case and
    // the account profile from one dialog (`dialog_profile.xml`), which offers gallery, camera
    // and remove; a feed photo taken on the spot was simply not reachable.
    fun useGroupPhoto(path: String?) {
        if (path == null) return
        coroutineScope.launch(Dispatchers.Default) {
            val bytes = FileUtils.readBytes(path)
            // The picker's copy is no longer needed once read (desktop originals are kept).
            net.jami.utils.ScratchFiles.deleteIfScratch(path)
            withContext(Dispatchers.Main) { viewModel.updateGroupAvatar(bytes) }
        }
    }

    FilePickerEffect(show = showGroupAvatarPicker, mimeTypes = listOf("image/*")) { path ->
        showGroupAvatarPicker = false
        useGroupPhoto(path)
    }

    PermissionRequesterEffect(
        permission = AppPermission.Camera,
        request = requestGroupCamera,
        onResult = { granted ->
            requestGroupCamera = false
            if (granted) showGroupCamera = true
        },
    )
    ImageCaptureEffect(show = showGroupCamera) { path ->
        showGroupCamera = false
        useGroupPhoto(path)
    }

    if (showGroupTitleDialog) {
        var titleInput by remember(state.groupTitle) { mutableStateOf(state.groupTitle) }
        AlertDialog(
            onDismissRequest = { showGroupTitleDialog = false },
            title = {
                Text(
                    stringResource(
                        if (state.isFeed) Res.string.feed_name else Res.string.dialogtitle_title
                    )
                )
            },
            text = {
                OutlinedTextField(
                    value = titleInput,
                    onValueChange = { titleInput = it },
                    label = { Text(stringResource(Res.string.dialog_hint_title)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = {
                        viewModel.updateGroupTitle(titleInput.trim())
                        showGroupTitleDialog = false
                    }),
                )
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.updateGroupTitle(titleInput.trim())
                    showGroupTitleDialog = false
                }) { Text(stringResource(Res.string.rename_btn)) }
            },
            dismissButton = {
                TextButton(onClick = { showGroupTitleDialog = false }) {
                    Text(stringResource(Res.string.action_cancel))
                }
            },
        )
    }

    // ── A 1:1 peer's own name and photo, on this device only ───────────────────────────────
    // jami-client-android ConversationDetailsActivity: tapping a 1:1 peer's name renames them,
    // tapping their avatar sets a photo of your own (gallery or camera) or removes it. Both are
    // local: the custom_profile_message_warning in each dialog says the peer never sees them.
    var showContactNameDialog by remember { mutableStateOf(false) }
    var showContactPhotoDialog by remember { mutableStateOf(false) }
    var showContactPhotoPicker by remember { mutableStateOf(false) }
    var requestContactCamera by remember { mutableStateOf(false) }
    var showContactCamera by remember { mutableStateOf(false) }

    fun useContactPhoto(path: String?) {
        if (path == null) return
        coroutineScope.launch(Dispatchers.Default) {
            val bytes = FileUtils.readBytes(path)
            net.jami.utils.ScratchFiles.deleteIfScratch(path)
            // Scaling and the vcf write stay off the main thread; the state flow is thread-safe.
            if (bytes != null) viewModel.setContactAvatar(bytes)
        }
    }

    FilePickerEffect(show = showContactPhotoPicker, mimeTypes = listOf("image/*")) { path ->
        showContactPhotoPicker = false
        useContactPhoto(path)
    }
    PermissionRequesterEffect(
        permission = AppPermission.Camera,
        request = requestContactCamera,
        onResult = { granted ->
            requestContactCamera = false
            if (granted) showContactCamera = true
        },
    )
    ImageCaptureEffect(show = showContactCamera) { path ->
        showContactCamera = false
        useContactPhoto(path)
    }

    if (showContactNameDialog) {
        var nameInput by remember(state.customName, state.displayName) {
            mutableStateOf(state.customName.ifEmpty { state.displayName })
        }
        fun confirmName() {
            viewModel.setContactName(nameInput)
            showContactNameDialog = false
        }
        AlertDialog(
            onDismissRequest = { showContactNameDialog = false },
            title = { Text(stringResource(Res.string.dialog_title_contact)) },
            text = {
                Column {
                    OutlinedTextField(
                        value = nameInput,
                        onValueChange = { nameInput = it },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { confirmName() }),
                    )
                    Spacer(Modifier.height(JamiTheme.spacing.s))
                    Text(
                        text = stringResource(Res.string.custom_profile_message_warning),
                        style = JamiTheme.typography.bodySmall,
                        color = JamiTheme.colors.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                Button(onClick = { confirmName() }) { Text(stringResource(Res.string.rename_btn)) }
            },
            dismissButton = {
                Row {
                    // Back to the name the peer gave themselves; only offered once one is set.
                    if (state.customName.isNotEmpty()) {
                        TextButton(onClick = {
                            viewModel.setContactName(null)
                            showContactNameDialog = false
                        }) { Text(stringResource(Res.string.reset)) }
                    }
                    TextButton(onClick = { showContactNameDialog = false }) {
                        Text(stringResource(Res.string.action_cancel))
                    }
                }
            },
        )
    }

    if (showContactPhotoDialog) {
        AlertDialog(
            onDismissRequest = { showContactPhotoDialog = false },
            text = {
                Column {
                    Text(
                        text = stringResource(Res.string.custom_profile_message_warning),
                        style = JamiTheme.typography.bodyMedium,
                        color = JamiTheme.colors.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(JamiTheme.spacing.m))
                    TextButton(onClick = {
                        showContactPhotoDialog = false
                        showContactPhotoPicker = true
                    }) {
                        Icon(Icons.Default.Image, contentDescription = null)
                        Spacer(Modifier.width(JamiTheme.spacing.s))
                        Text(stringResource(Res.string.open_the_gallery))
                    }
                    TextButton(onClick = {
                        showContactPhotoDialog = false
                        requestContactCamera = true
                    }) {
                        Icon(Icons.Default.CameraAlt, contentDescription = null)
                        Spacer(Modifier.width(JamiTheme.spacing.s))
                        Text(stringResource(Res.string.take_a_photo))
                    }
                    if (state.hasCustomAvatar) {
                        TextButton(onClick = {
                            showContactPhotoDialog = false
                            coroutineScope.launch(Dispatchers.Default) { viewModel.setContactAvatar(null) }
                        }) {
                            Icon(Icons.Default.Delete, contentDescription = null)
                            Spacer(Modifier.width(JamiTheme.spacing.s))
                            Text(stringResource(Res.string.remove_photo))
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showContactPhotoDialog = false }) {
                    Text(stringResource(Res.string.action_cancel))
                }
            },
        )
    }

    // Generate QR code bitmap in background when sheet opens
    LaunchedEffect(showQrSheet, state.contactUri) {
        if (showQrSheet && state.contactUri.isNotEmpty() && qrBitmap == null) {
            val bitmap = withContext(Dispatchers.Default) {
                val qrData = QRCodeUtils.encodeStringAsQRCodeData(
                    state.contactUri,
                    QRCodeColors.BLACK,
                    QRCodeColors.WHITE,
                ) ?: return@withContext null

                val imageBitmap = ImageBitmap(qrData.width, qrData.height)
                val canvas = Canvas(imageBitmap)

                val bgPaint = Paint().apply { color = Color.White }
                canvas.drawRect(
                    androidx.compose.ui.geometry.Rect(
                        0f, 0f, qrData.width.toFloat(), qrData.height.toFloat()
                    ),
                    bgPaint,
                )

                val fgPoints = mutableListOf<Float>()
                for (i in qrData.data.indices) {
                    if (qrData.data[i] != QRCodeColors.WHITE) {
                        fgPoints.add((i % qrData.width) + 0.5f)
                        fgPoints.add((i / qrData.width) + 0.5f)
                    }
                }
                val fgPaint = Paint().apply {
                    color = Color.Black
                    strokeWidth = 1f
                    strokeCap = StrokeCap.Square
                }
                canvas.drawRawPoints(PointMode.Points, fgPoints.toFloatArray(), fgPaint)
                imageBitmap
            }
            qrBitmap = bitmap
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(Res.string.content_desc_back),
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = JamiTheme.colors.surface,
                ),
            )
        },
    ) { padding ->
        val showFilesTab = state.isSwarm && !state.isBlocked
        // The Files tab brings its own scrolling: it is a LazyVerticalGrid, and a lazy list
        // inside a verticalScroll parent is measured with an infinite maximum height, which
        // Compose refuses — it threw `Vertically scrollable component was measured with an
        // infinity maximum height constraints` and took the app down the moment the grid had a
        // row to measure. It went unseen because the grid never got that far: the search behind
        // it never completed (the request token was being narrowed to Int), so the tab sat on a
        // spinner and the two defects hid each other.
        //
        // So: scroll the page for the tabs that need it, and for the Files tab let the grid have
        // the remaining height and scroll itself.
        val filesTabSelected = selectedTab == 1 && showFilesTab
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .then(
                    if (filesTabSelected) Modifier
                    else Modifier.verticalScroll(rememberScrollState())
                ),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(JamiTheme.spacing.l))

            // A 1:1 conversation is a swarm too, so these ask isGroup, not isSwarm. Keyed off
            // isSwarm, a 1:1 showed the *conversation's* picture — which only a group ever has —
            // instead of the peer's, so the person you were looking at was always a letter
            // (seen on a device 2026-11-11), and the admin camera badge offered to set a group
            // photo on a conversation that cannot have one.
            // The daemon's profile grant on top of the local role: editing a group's name or
            // picture is a commit it can refuse.
            val canEditGroup = state.isGroup && state.isAdmin && state.canUpdateProfile
            val headerAvatarBytes = if (state.isGroup) state.groupAvatarBytes else state.avatarBytes
            // Never blank: a nameless peer falls back to its registered name and then to its
            // id, the same chain Contact.displayUsername and the chat header use. The literals
            // "Unknown" and "?" that used to stand in here were untranslated and said nothing
            // about who was being looked at (seen on a device 2026-11-07).
            val headerName = (if (state.isGroup) state.groupTitle.ifEmpty { state.conversationTitle }.ifEmpty { state.displayName } else state.displayName)
                .ifBlank { state.username }
                .ifBlank { state.identityHash }

            // Avatar — tappable for group admins to change the group photo
            Box(contentAlignment = Alignment.BottomEnd) {
                JamiAvatar(
                    displayName = headerName,
                    avatarBytes = headerAvatarBytes,
                    size = AvatarSize.XLarge,
                    modifier = when {
                        canEditGroup -> Modifier.clickable { showGroupPhotoMenu = true }
                        // A 1:1 peer: a photo of your own for them (local only).
                        state.canEditContactProfile -> Modifier.clickable(
                            onClickLabel = stringResource(Res.string.content_desc_profile_photo),
                        ) { showContactPhotoDialog = true }
                        else -> Modifier
                    },
                )
                if (canEditGroup) {
                    Box(
                        modifier = Modifier
                            // Drawn at 28 dp, touched at 48: the badge keeps its size while
                            // the hit area meets the minimum. Found by the touch-target sweep
                            // the 2026-09-30 audit left open.
                            .minimumInteractiveComponentSize()
                            .size(28.dp)
                            .background(JamiTheme.colors.primary, RoundedCornerShape(50))
                            .clickable { showGroupPhotoMenu = true },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Default.CameraAlt,
                            contentDescription = stringResource(Res.string.content_desc_profile_photo),
                            tint = JamiTheme.colors.onPrimary,
                            modifier = Modifier.size(16.dp),
                        )
                        DropdownMenu(
                            expanded = showGroupPhotoMenu,
                            onDismissRequest = { showGroupPhotoMenu = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(Res.string.open_the_gallery)) },
                                leadingIcon = { Icon(Icons.Default.Image, contentDescription = null) },
                                onClick = { showGroupPhotoMenu = false; showGroupAvatarPicker = true },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(Res.string.take_a_photo)) },
                                leadingIcon = { Icon(Icons.Default.CameraAlt, contentDescription = null) },
                                onClick = { showGroupPhotoMenu = false; requestGroupCamera = true },
                            )
                            if (state.groupAvatarBytes != null) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(Res.string.remove_photo)) },
                                    leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null) },
                                    onClick = {
                                        showGroupPhotoMenu = false
                                        viewModel.updateGroupAvatar(null)
                                    },
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(JamiTheme.spacing.m))

            // Display name — tappable for group admins to rename the group
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .padding(horizontal = JamiTheme.spacing.xl)
                    .let {
                        when {
                            canEditGroup -> it.clickable { showGroupTitleDialog = true }
                            // A 1:1 peer: a name of your own for them (local only).
                            state.canEditContactProfile -> it.clickable(
                                onClickLabel = stringResource(Res.string.dialog_title_contact),
                            ) { showContactNameDialog = true }
                            else -> it
                        }
                    },
            ) {
                Text(
                    text = headerName,
                    style = JamiTheme.typography.titleLarge,
                    color = JamiTheme.colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (canEditGroup || state.canEditContactProfile) {
                    Spacer(Modifier.width(JamiTheme.spacing.xs))
                    Icon(
                        imageVector = Icons.Default.Edit,
                        contentDescription = stringResource(
                            if (canEditGroup) {
                                // A feed is a group here, so without this it read "Edit group title".
                                if (state.isFeed) Res.string.feed_name else Res.string.dialogtitle_title
                            } else Res.string.dialog_title_contact
                        ),
                        tint = JamiTheme.colors.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }

            // Registered username (secondary line below name)
            if (state.username.isNotEmpty()) {
                Spacer(Modifier.height(JamiTheme.spacing.xs))
                Text(
                    text = state.username,
                    style = JamiTheme.typography.bodyMedium,
                    color = JamiTheme.colors.onSurfaceVariant,
                )
            }

            // What kind of conversation this is, in the header where it is read at a glance.
            // The precise mode is still a row further down ("Group (invite only)" and the rest);
            // this is the coarse answer to "what am I looking at", which the three kinds make
            // genuinely ambiguous: a feed and a group both show a title and a member list, and a
            // feed's row was BLANK because its mode had no branch in the mapping at all.
            //
            // Deliberately not a badge or a chip: it sits in the same muted secondary line as the
            // registered username, so it adds a fact without competing with the name above it.
            val kindLabel = when {
                state.isFeed -> stringResource(Res.string.conversation_type_feed)
                state.isGroup -> stringResource(Res.string.conversation_type_group)
                state.isSwarm -> stringResource(Res.string.conversation_type_private)
                else -> null
            }
            if (kindLabel != null) {
                Spacer(Modifier.height(JamiTheme.spacing.xs))
                Text(
                    text = kindLabel,
                    style = JamiTheme.typography.labelMedium,
                    color = JamiTheme.colors.onSurfaceVariant,
                )
            }

            Spacer(Modifier.height(JamiTheme.spacing.xl))

            // Action buttons: Audio call + Video call.
            //
            // Not in a feed. A group call is a real thing and keeps its buttons, but a feed is
            // an announcement space: its members are an audience, most of them cannot even post,
            // and ringing them is not an action it offers. Seen offered on a device, 2026-12-28.
            //
            // A 1:1 call is placed to the peer; a group call has no single peer, so the
            // conversation id stands in — the same `ifEmpty` fallback ChatScreen's own call
            // buttons use.
            val calleeId = state.contactUri.ifEmpty { conversationId }
            if (!state.isFeed) Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = JamiTheme.spacing.xxl),
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                CallActionButton(
                    icon = Icons.Default.Call,
                    label = stringResource(Res.string.action_audio),
                    onClick = { onCallClick(calleeId, false) },
                    modifier = Modifier.tvFocusRestorable(detailsFocusMemory, "audio"),
                )
                CallActionButton(
                    icon = Icons.Default.Videocam,
                    label = stringResource(Res.string.action_video),
                    onClick = { onCallClick(calleeId, true) },
                    // TV: start on Video call, as the reference's TV contact screen (doc/plan_tv.md, A2).
                    modifier = Modifier.tvFocusRestorable(detailsFocusMemory, "video", initial = true),
                )
            }

            Spacer(Modifier.height(JamiTheme.spacing.l))

            // A feed has no collaborative documents. The reference is explicit about it:
            // `groupConversationDetailsTabs` ends with
            // `if (mode == Conversation.Mode.Feed) tabs else tabs + Documents`.
            val showDocumentsTab = state.isSwarm && !state.isBlocked && !state.isFeed
            // Tab row
            TabRow(
                selectedTabIndex = when {
                    selectedTab == 1 && !showFilesTab -> 0
                    selectedTab == 2 && !showDocumentsTab -> 0
                    else -> selectedTab
                },
                containerColor = JamiTheme.colors.surface,
                contentColor = JamiTheme.colors.primary,
            ) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = { Text(stringResource(Res.string.details)) },
                )
                // Files live in the swarm's history, so a legacy conversation has none to
                // list, and the reference drops every tab but the details for a blocked
                // contact. Same gate as the documents tab below.
                if (showFilesTab) {
                    Tab(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        text = { Text(stringResource(Res.string.tab_files)) },
                    )
                }
                // Documents exist only in swarms, and the reference drops the tab for a blocked
                // contact along with everything but the details.
                if (showDocumentsTab) {
                    Tab(
                        selected = selectedTab == 2,
                        onClick = { selectedTab = 2 },
                        text = { Text(stringResource(Res.string.collab_documents)) },
                    )
                }
            }

            when (selectedTab) {
                2 -> if (showDocumentsTab) CollabDocumentsTab(
                    viewModel = documentsViewModel,
                    conversationId = conversationId,
                    onOpenDocument = onOpenDocument,
                )
                0 -> DetailsTabContent(
                    state = state,
                    onQrClick = { showQrSheet = true },
                    onShareClick = { shareText(shareSubject, shareBody) },
                    onBlockClick = { viewModel.blockContact() },
                    onDeleteClick = { viewModel.removeContact() },
                    onLeaveConversation = { viewModel.leaveConversation() },
                    onAddMember = { uri -> viewModel.addMember(uri) },
                    onAddMemberHandled = { viewModel.clearAddMemberResult() },
                    onRemoveMember = { uri -> viewModel.removeMember(uri) },
                    onUnbanMember = { uri -> viewModel.unbanMember(uri) },
                    onCopyIdentifier = { copyToClipboard(state.identityHash) },
                    onCopySwarmId = { copyToClipboard(state.swarmId) },
                )
                1 -> if (showFilesTab) ConversationFilesGrid(
                    state = filesState,
                    onFilterChange = { filesViewModel.setFilter(it) },
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // QR Code Bottom Sheet
        if (showQrSheet) {
            JamiModalSheet(
                onDismissRequest = { showQrSheet = false },
                skipPartiallyExpanded = true,
                containerColor = JamiTheme.colors.surface,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = JamiTheme.spacing.xl)
                        .padding(bottom = JamiTheme.spacing.xxl),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    // Header: QR icon + title
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.QrCodeScanner,
                            contentDescription = null,
                            tint = JamiTheme.colors.onSurface,
                        )
                        Spacer(Modifier.width(JamiTheme.spacing.s))
                        Text(
                            text = stringResource(Res.string.show_qr_code),
                            style = JamiTheme.typography.titleMedium,
                            color = JamiTheme.colors.onSurface,
                        )
                    }

                    Spacer(Modifier.height(JamiTheme.spacing.xl))

                    // QR Code image (white background box)
                    Box(
                        modifier = Modifier
                            .size(240.dp)
                            .background(Color.White, RoundedCornerShape(JamiTheme.spacing.m)),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (qrBitmap != null) {
                            Image(
                                bitmap = qrBitmap!!,
                                contentDescription = stringResource(Res.string.show_qr_code),
                                modifier = Modifier
                                    .size(216.dp)
                                    .padding(JamiTheme.spacing.s),
                                contentScale = ContentScale.Fit,
                            )
                        } else {
                            CircularProgressIndicator()
                        }
                    }

                    Spacer(Modifier.height(JamiTheme.spacing.m))

                    // Subtitle
                    Text(
                        text = stringResource(Res.string.qr_scan_instruction),
                        style = JamiTheme.typography.bodyMedium,
                        color = JamiTheme.colors.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )

                    Spacer(Modifier.height(JamiTheme.spacing.xl))

                    // Share button — triggers native system share sheet
                    Button(
                        onClick = { shareText(shareSubject, shareBody) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(50),
                    ) {
                        Text(stringResource(Res.string.share_contact_information))
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailsTabContent(
    state: net.jami.ui.viewmodel.ContactDetailsState,
    onQrClick: () -> Unit,
    onShareClick: () -> Unit,
    onBlockClick: () -> Unit,
    onDeleteClick: () -> Unit,
    onCopyIdentifier: () -> Unit,
    onCopySwarmId: () -> Unit,
    onLeaveConversation: () -> Unit = {},
    onAddMember: (String) -> Unit = {},
    /** Called once the add dialog has shown [ContactDetailsState.addMemberResult] to the user. */
    onAddMemberHandled: () -> Unit = {},
    onRemoveMember: (String) -> Unit = {},
    onUnbanMember: (String) -> Unit = {},
) {
    // Deleting a contact is irreversible and takes the conversation history with it, so it
    // asks first — the same guard the conversation list already puts on its own delete. The
    // button here fired straight through on a device (2026-11-07): one tap, contact gone.
    var showDeleteConfirm by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = JamiTheme.spacing.l),
    ) {
        Spacer(Modifier.height(JamiTheme.spacing.m))

        // Card 1 — Identity info
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = JamiTheme.colors.surfaceVariant,
            ),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                // Registered username row (only shown if non-empty)
                if (state.username.isNotEmpty()) {
                    DetailRow(
                        label = stringResource(Res.string.registered_name),
                        value = state.username,
                    )
                    HorizontalDivider(color = JamiTheme.colors.outline.copy(alpha = 0.3f))
                }

                // Jami ID row
                DetailRow(
                    label = stringResource(Res.string.identifier),
                    value = state.identityHash,
                    onCopy = onCopyIdentifier,
                )

                HorizontalDivider(color = JamiTheme.colors.outline.copy(alpha = 0.3f))

                // QR Code and Share buttons
                Row(
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    TextButton(
                        onClick = onQrClick,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            imageVector = Icons.Default.QrCodeScanner,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(JamiTheme.spacing.xs))
                        Text(stringResource(Res.string.show_qr_code))
                    }
                    Box(
                        modifier = Modifier
                            .width(1.dp)
                            .height(36.dp)
                            .background(JamiTheme.colors.outline.copy(alpha = 0.3f)),
                    )
                    TextButton(
                        onClick = onShareClick,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Share,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(JamiTheme.spacing.xs))
                        Text(stringResource(Res.string.share_label))
                    }
                }
            }
        }

        Spacer(Modifier.height(JamiTheme.spacing.m))

        // Card 2 — Conversation info
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = JamiTheme.colors.surfaceVariant,
            ),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                // Secure P2P connection
                DetailRow(
                    label = stringResource(Res.string.secure_p2p_connection),
                    leadingIcon = Icons.Default.Lock,
                )

                if (state.conversationType.isNotEmpty()) {
                    HorizontalDivider(color = JamiTheme.colors.outline.copy(alpha = 0.3f))
                    DetailRow(
                        label = stringResource(Res.string.swarm_type),
                        value = state.conversationType,
                    )
                }

                if (state.swarmId.isNotEmpty()) {
                    HorizontalDivider(color = JamiTheme.colors.outline.copy(alpha = 0.3f))
                    DetailRow(
                        label = stringResource(Res.string.swarm_id),
                        value = state.swarmId,
                        onCopy = onCopySwarmId,
                    )
                }
            }
        }

        // Group member management (swarm conversations only)
        if (state.isSwarm) {
            Spacer(Modifier.height(JamiTheme.spacing.m))
            GroupMemberSection(
                memberUris = state.memberUris,
                memberRoles = state.memberRoles,
                canAddMember = state.canAddMember,
                canBanUnbanMember = state.canBanUnbanMember,
                canLeave = state.canLeave,
                memberNames = state.memberNames,
                selfMemberUri = state.selfMemberUri,
                isGroup = state.isGroup,
                isFeed = state.isFeed,
                isAdmin = state.isAdmin,
                onLeave = onLeaveConversation,
                onAdd = onAddMember,
                addResult = state.addMemberResult,
                onAddHandled = onAddMemberHandled,
                onRemove = onRemoveMember,
                onUnban = onUnbanMember,
            )
        }

        Spacer(Modifier.height(JamiTheme.spacing.xl))

        // Block / Delete actions — a 1:1 conversation only.
        //
        // These act on state.contactUri, and a group or a feed has no single peer behind it, so
        // for one they acted on a contact that does not exist: nothing happened and the screen
        // closed anyway, which reads as if it had. The way out of a group is "Leave", which
        // GroupMemberSection already offers. A feed is isGroup too, so this one test covers
        // both. Seen on a device on 2026-12-28, on a feed and on an ordinary group alike.
        if (!state.isGroup) Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = JamiTheme.spacing.l),
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                JamiIconButton(
                    icon = Icons.Default.Block,
                    onClick = onBlockClick,
                    contentDescription = if (state.isBlocked)
                        stringResource(Res.string.conversation_action_unblock_this)
                    else
                        stringResource(Res.string.conversation_action_block_this),
                    tint = JamiTheme.colors.warning,
                )
                Text(
                    text = if (state.isBlocked)
                        stringResource(Res.string.conversation_action_unblock_this)
                    else
                        stringResource(Res.string.conversation_action_block_this),
                    style = JamiTheme.typography.labelSmall,
                    color = JamiTheme.colors.onSurfaceVariant,
                )
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                JamiIconButton(
                    icon = Icons.Default.Delete,
                    onClick = { showDeleteConfirm = true },
                    contentDescription = stringResource(Res.string.delete_contact),
                    tint = JamiTheme.colors.error,
                )
                Text(
                    text = stringResource(Res.string.delete_contact),
                    style = JamiTheme.typography.labelSmall,
                    color = JamiTheme.colors.onSurfaceVariant,
                )
            }
        }

        Spacer(Modifier.height(JamiTheme.spacing.xxl))
    }

    if (showDeleteConfirm) {
        JamiAlertDialog(
            title = stringResource(Res.string.conversation_action_remove_this_title),
            body = stringResource(Res.string.conversation_action_remove_this_message),
            confirmText = stringResource(Res.string.ic_delete_menu),
            dismissText = stringResource(Res.string.action_cancel),
            isDestructive = true,
            onConfirm = {
                showDeleteConfirm = false
                onDeleteClick()
            },
            onDismiss = { showDeleteConfirm = false },
        )
    }
}

@Composable
private fun GroupMemberSection(
    memberUris: List<String>,
    memberRoles: Map<String, MemberRole> = emptyMap(),
    /** The daemon's add-member grant; the reference gates this affordance on it alone. */
    canAddMember: Boolean = true,
    /** The daemon's ban/unban grant, required on top of [isAdmin] for remove and unblock. */
    canBanUnbanMember: Boolean = true,
    /** The daemon's leave grant; without it the Leave action is not offered. */
    canLeave: Boolean = true,
    memberNames: Map<String, String> = emptyMap(),
    selfMemberUri: String? = null,
    isGroup: Boolean = true,
    /** A feed is a group here, so the leave wording needs this to say "Feed" and not "group". */
    isFeed: Boolean = false,
    isAdmin: Boolean,
    onLeave: () -> Unit,
    onAdd: (String) -> Unit,
    onRemove: (String) -> Unit,
    onUnban: (String) -> Unit = {},
    /** Outcome of the last [onAdd]; the dialog stays open until it reports success. */
    addResult: AddMemberResult = AddMemberResult.Idle,
    onAddHandled: () -> Unit = {},
) {
    var showAddDialog by remember { mutableStateOf(false) }
    var showRemoveUri by remember { mutableStateOf<String?>(null) }
    var showUnbanUri by remember { mutableStateOf<String?>(null) }
    // Leaving is not undoable from here (a group needs a new invitation), so it asks first, as
    // the reference does and as this screen's own delete already did.
    var showLeaveConfirm by remember { mutableStateOf(false) }
    var newMemberInput by remember { mutableStateOf("") }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = JamiTheme.colors.surfaceVariant),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = JamiTheme.spacing.m, vertical = JamiTheme.spacing.s),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(Res.string.group_members),
                    style = JamiTheme.typography.titleSmall,
                    color = JamiTheme.colors.onSurface,
                )
                // Permission, not role -- and group-ness, which keeps it off a 1:1
                // swarm. This used to read `isAdmin && canAddMember`, which made the
                // daemon's separate `addMember` grant unreachable by anyone but an
                // admin, i.e. pointless. Measured on two phones 2027-01-01: a group
                // MEMBER is granted addMember (and a feed member is not), yet the
                // member's own details screen offered no way to use it. The
                // reference gates on the permission alone
                // (ConversationDetailsActivity.kt:279) and combines with role only
                // where the role is the point (`isUserGroupAdmin() &&
                // canUpdateProfile()`). Re-adding a BANNED member stays admin-only:
                // that is a separate path, routed to the unban vote.
                if (isGroup && canAddMember) {
                    TextButton(onClick = { showAddDialog = true }) {
                        Text(stringResource(Res.string.group_add_member))
                    }
                }
            }
            HorizontalDivider(color = JamiTheme.colors.outline.copy(alpha = 0.3f))
            memberUris.forEach { uri ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = JamiTheme.spacing.m, vertical = JamiTheme.spacing.s),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val name = if (uri == selfMemberUri) stringResource(Res.string.conversation_info_contact_you)
                        else memberNames[uri]
                    Text(
                        text = name ?: uri,
                        style = if (name != null) JamiTheme.typography.bodyMedium else JamiTheme.typography.bodySmall,
                        color = if (name != null) JamiTheme.colors.onSurface else JamiTheme.colors.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                    val role = memberRoles[uri]
                    // Every role but plain MEMBER is labelled: a blocked member is still listed
                    // (the daemon reports banned members too) and must not look like an ordinary
                    // one, or an admin cannot tell a ban took effect.
                    MemberRoleBadge(role)
                    // Never on your own row: blocking yourself from your own group is not an action.
                    if (isAdmin && canBanUnbanMember && uri != selfMemberUri) {
                        if (role == MemberRole.BLOCKED) {
                            TextButton(onClick = { showUnbanUri = uri }) {
                                Text(text = stringResource(Res.string.group_unblock_member))
                            }
                        } else {
                            TextButton(onClick = { showRemoveUri = uri }) {
                                Text(
                                    text = stringResource(Res.string.group_remove_member),
                                    color = JamiTheme.colors.error,
                                )
                            }
                        }
                    }
                }
            }
            HorizontalDivider(color = JamiTheme.colors.outline.copy(alpha = 0.3f))
            // The daemon has a `leave` grant of its own; without it, leaving is refused.
            if (canLeave) {
                TextButton(
                    onClick = { showLeaveConfirm = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = JamiTheme.spacing.s),
                ) {
                    Text(
                        // A 1:1 is a swarm too; "Leave group" read wrong there.
                        text = stringResource(
                            when {
                                isFeed -> Res.string.leave_feed
                                isGroup -> Res.string.swarm_group_action_leave
                                else -> Res.string.leave_conversation
                            }
                        ),
                        color = JamiTheme.colors.error,
                    )
                }
            }
        }
    }

    if (showLeaveConfirm) {
        JamiAlertDialog(
            title = stringResource(
                when {
                    isFeed -> Res.string.leave_feed_title
                    isGroup -> Res.string.swarm_group_action_leave_title
                    else -> Res.string.conversation_action_remove_title
                }
            ),
            body = stringResource(
                when {
                    isFeed -> Res.string.leave_feed_message
                    isGroup -> Res.string.swarm_group_action_leave_message
                    else -> Res.string.conversation_action_remove_message
                }
            ),
            confirmText = stringResource(
                when {
                    isFeed -> Res.string.leave_feed
                    isGroup -> Res.string.swarm_group_action_leave
                    else -> Res.string.leave_conversation
                }
            ),
            isDestructive = true,
            onConfirm = {
                showLeaveConfirm = false
                onLeave()
            },
            onDismiss = { showLeaveConfirm = false },
        )
    }

    if (showAddDialog) {
        val working = addResult == AddMemberResult.Working
        // A name has to go to the name server before the daemon will take it, so the dialog
        // cannot close on the tap any more: it waits for the answer and reports a bad name in
        // place, with what was typed still there to correct. It used to close immediately and
        // discard the input, which is what made the failure invisible.
        val errorText = when (addResult) {
            AddMemberResult.NotFound -> stringResource(Res.string.group_add_member_not_found)
            AddMemberResult.LookupFailed -> stringResource(Res.string.group_add_member_lookup_failed)
            else -> null
        }
        val dismiss = {
            showAddDialog = false
            newMemberInput = ""
            onAddHandled()
        }
        val submit = {
            if (newMemberInput.isNotBlank() && !working) onAdd(newMemberInput.trim())
        }

        LaunchedEffect(addResult) {
            if (addResult == AddMemberResult.Added) dismiss()
        }

        AlertDialog(
            // Dismissing mid-lookup abandons the wait; the add itself is already past
            // recalling, so this only stops the dialog reporting on it.
            onDismissRequest = dismiss,
            title = { Text(stringResource(Res.string.group_add_member)) },
            text = {
                Column {
                    OutlinedTextField(
                        value = newMemberInput,
                        onValueChange = {
                            newMemberInput = it
                            // Editing after a rejection clears it, so the message belongs to
                            // what is in the field rather than to something typed before.
                            if (errorText != null) onAddHandled()
                        },
                        label = { Text(stringResource(Res.string.group_enter_jami_id)) },
                        singleLine = true,
                        enabled = !working,
                        isError = errorText != null,
                        supportingText = errorText?.let { { Text(it) } },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { submit() }),
                    )
                    if (working) {
                        Spacer(Modifier.height(JamiTheme.spacing.s))
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = newMemberInput.isNotBlank() && !working,
                    onClick = submit,
                ) { Text(stringResource(Res.string.bottomSheet_add_participants_btn)) }
            },
            dismissButton = {
                TextButton(onClick = dismiss) {
                    Text(stringResource(Res.string.action_cancel))
                }
            },
        )
    }

    showRemoveUri?.let { uri ->
        AlertDialog(
            onDismissRequest = { showRemoveUri = null },
            title = { Text(stringResource(Res.string.group_remove_member_title)) },
            text = { Text(stringResource(Res.string.group_remove_member_message)) },
            confirmButton = {
                Button(onClick = { onRemove(uri); showRemoveUri = null }) {
                    Text(stringResource(Res.string.group_remove_member))
                }
            },
            dismissButton = {
                TextButton(onClick = { showRemoveUri = null }) {
                    Text(stringResource(Res.string.action_cancel))
                }
            },
        )
    }

    showUnbanUri?.let { uri ->
        AlertDialog(
            onDismissRequest = { showUnbanUri = null },
            title = { Text(stringResource(Res.string.group_unblock_member_title)) },
            text = { Text(stringResource(Res.string.group_unblock_member_message)) },
            confirmButton = {
                Button(onClick = { onUnban(uri); showUnbanUri = null }) {
                    Text(stringResource(Res.string.group_unblock_member))
                }
            },
            dismissButton = {
                TextButton(onClick = { showUnbanUri = null }) {
                    Text(stringResource(Res.string.action_cancel))
                }
            },
        )
    }
}

/** Role chip next to a member's name. Nothing is drawn for an ordinary member. */
@Composable
private fun MemberRoleBadge(role: MemberRole?) {
    val (label, color) = when (role) {
        MemberRole.ADMIN -> stringResource(Res.string.group_admin) to JamiTheme.colors.primary
        MemberRole.BLOCKED -> stringResource(Res.string.group_member_blocked) to JamiTheme.colors.error
        MemberRole.LEFT -> stringResource(Res.string.group_member_left) to JamiTheme.colors.onSurfaceVariant
        MemberRole.INVITED -> stringResource(Res.string.group_member_invited) to JamiTheme.colors.onSurfaceVariant
        else -> return
    }
    Box(
        modifier = Modifier
            .background(color.copy(alpha = 0.15f), RoundedCornerShape(50))
            .padding(horizontal = JamiTheme.spacing.s, vertical = 2.dp),
    ) {
        Text(
            text = label,
            style = JamiTheme.typography.labelSmall,
            color = color,
        )
    }
    Spacer(Modifier.width(JamiTheme.spacing.xs))
}

/**
 * Circular tonal icon button with a text label below, used for call actions.
 */
@Composable
private fun CallActionButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        FilledTonalIconButton(
            onClick = onClick,
            modifier = Modifier.size(56.dp),
        ) {
            Icon(imageVector = icon, contentDescription = label)
        }
        Spacer(Modifier.height(JamiTheme.spacing.xs))
        Text(
            text = label,
            style = JamiTheme.typography.labelSmall,
            color = JamiTheme.colors.onSurfaceVariant,
        )
    }
}

/**
 * A single info row with an optional leading icon, label on the left, and value on the right.
 * When [onCopy] is provided, a copy icon button appears at the trailing edge.
 */
@Composable
private fun DetailRow(
    label: String,
    value: String = "",
    leadingIcon: ImageVector? = null,
    onCopy: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = JamiTheme.spacing.l,
                end = if (onCopy != null) JamiTheme.spacing.xs else JamiTheme.spacing.l,
                top = JamiTheme.spacing.m,
                bottom = JamiTheme.spacing.m,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leadingIcon != null) {
            Icon(
                imageVector = leadingIcon,
                contentDescription = null,
                tint = JamiTheme.colors.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(JamiTheme.spacing.m))
        }
        Text(
            text = label,
            style = JamiTheme.typography.bodyMedium,
            color = JamiTheme.colors.onSurface,
            modifier = Modifier.weight(1f),
        )
        if (value.isNotEmpty()) {
            Spacer(Modifier.width(JamiTheme.spacing.s))
            Text(
                text = value,
                style = JamiTheme.typography.bodyMedium,
                color = JamiTheme.colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 140.dp),
            )
        }
        if (onCopy != null) {
            IconButton(
                onClick = onCopy,
                modifier = Modifier.size(36.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.ContentCopy,
                    contentDescription = stringResource(Res.string.jami_id_copy),
                    tint = JamiTheme.colors.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}
