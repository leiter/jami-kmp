/*
 *  Copyright (C) 2004-2026 Savoir-faire Linux Inc.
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

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.FormatAlignLeft
import androidx.compose.material.icons.automirrored.filled.FormatAlignRight
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.FontDownload
import androidx.compose.material.icons.filled.FormatAlignCenter
import androidx.compose.material.icons.filled.FormatAlignJustify
import androidx.compose.material.icons.filled.FormatBold
import androidx.compose.material.icons.filled.FormatClear
import androidx.compose.material.icons.filled.FormatItalic
import androidx.compose.material.icons.filled.FormatListNumbered
import androidx.compose.material.icons.filled.FormatSize
import androidx.compose.material.icons.filled.FormatStrikethrough
import androidx.compose.material.icons.filled.FormatUnderlined
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Title
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.background
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import jami_kmp.shared.generated.resources.Res
import jami_kmp.shared.generated.resources.action_cancel
import jami_kmp.shared.generated.resources.action_ok
import jami_kmp.shared.generated.resources.collab_document_name_hint
import jami_kmp.shared.generated.resources.collab_document_removed
import jami_kmp.shared.generated.resources.collab_document_removed_locally
import jami_kmp.shared.generated.resources.collab_document_removed_locally_message
import jami_kmp.shared.generated.resources.collab_document_removed_message
import jami_kmp.shared.generated.resources.collab_editing_alone
import jami_kmp.shared.generated.resources.collab_editing_others
import jami_kmp.shared.generated.resources.collab_format_align_center
import jami_kmp.shared.generated.resources.collab_format_align_justify
import jami_kmp.shared.generated.resources.collab_format_align_left
import jami_kmp.shared.generated.resources.collab_format_align_right
import jami_kmp.shared.generated.resources.collab_format_alignment
import jami_kmp.shared.generated.resources.collab_format_bold
import jami_kmp.shared.generated.resources.collab_format_bullet_list
import jami_kmp.shared.generated.resources.collab_format_choice
import jami_kmp.shared.generated.resources.collab_format_clear
import jami_kmp.shared.generated.resources.collab_format_default_font
import jami_kmp.shared.generated.resources.collab_format_default_size
import jami_kmp.shared.generated.resources.collab_format_font
import jami_kmp.shared.generated.resources.collab_format_h1
import jami_kmp.shared.generated.resources.collab_format_h2
import jami_kmp.shared.generated.resources.collab_format_h3
import jami_kmp.shared.generated.resources.collab_format_italic
import jami_kmp.shared.generated.resources.collab_format_link
import jami_kmp.shared.generated.resources.collab_format_normal_text
import jami_kmp.shared.generated.resources.collab_format_ordered_list
import jami_kmp.shared.generated.resources.collab_format_paragraph_style
import jami_kmp.shared.generated.resources.collab_format_size
import jami_kmp.shared.generated.resources.collab_format_strike
import jami_kmp.shared.generated.resources.collab_format_underline
import jami_kmp.shared.generated.resources.collab_format_unavailable_font
import jami_kmp.shared.generated.resources.collab_link_add
import jami_kmp.shared.generated.resources.collab_link_hint
import jami_kmp.shared.generated.resources.collab_link_remove
import jami_kmp.shared.generated.resources.collab_link_title
import jami_kmp.shared.generated.resources.collab_open_error
import jami_kmp.shared.generated.resources.collab_redo
import jami_kmp.shared.generated.resources.collab_rename
import jami_kmp.shared.generated.resources.collab_send_error
import jami_kmp.shared.generated.resources.collab_undo
import jami_kmp.shared.generated.resources.collab_untitled
import jami_kmp.shared.generated.resources.content_desc_back
import jami_kmp.shared.generated.resources.menu_overflow
import jami_kmp.shared.generated.resources.conversation_info_contact_you
import jami_kmp.shared.generated.resources.collab_history
import jami_kmp.shared.generated.resources.collab_no_history
import jami_kmp.shared.generated.resources.collab_version_leave
import jami_kmp.shared.generated.resources.collab_version_shown
import jami_kmp.shared.generated.resources.collab_version_restore
import jami_kmp.shared.generated.resources.collab_version_restored
import jami_kmp.shared.generated.resources.collab_version_unchanged
import jami_kmp.shared.generated.resources.collab_version_restore_error
import jami_kmp.shared.generated.resources.collab_version_by
import jami_kmp.shared.generated.resources.collab_version_deltas
import jami_kmp.shared.generated.resources.collab_export
import jami_kmp.shared.generated.resources.collab_export_pdf
import jami_kmp.shared.generated.resources.collab_export_html
import jami_kmp.shared.generated.resources.collab_export_markdown
import jami_kmp.shared.generated.resources.collab_export_text
import jami_kmp.shared.generated.resources.collab_export_missing_images
import jami_kmp.shared.generated.resources.collab_export_anyway
import jami_kmp.shared.generated.resources.collab_export_error
import jami_kmp.shared.generated.resources.collab_image_error
import jami_kmp.shared.generated.resources.collab_image_too_large
import jami_kmp.shared.generated.resources.collab_format_image
import jami_kmp.shared.generated.resources.collab_format_image_delete
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import net.jami.di.getViewModel
import net.jami.ui.platform.FilePickerEffect
import net.jami.ui.utils.toImageBitmap
import net.jami.ui.viewmodel.ExportFormat
import net.jami.utils.FileUtils
import net.jami.utils.shareFile
import net.jami.ui.platform.CollabEditorAssets
import net.jami.ui.platform.CollabEditorView
import net.jami.ui.theme.JamiTheme
import net.jami.ui.viewmodel.CollabEditorMessage
import net.jami.ui.viewmodel.CollabEditorViewModel
import net.jami.ui.viewmodel.EditorFormats
import net.jami.utils.Log
import org.jetbrains.compose.resources.ExperimentalResourceApi
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

private val HEADINGS = listOf(
    Res.string.collab_format_normal_text,
    Res.string.collab_format_h1,
    Res.string.collab_format_h2,
    Res.string.collab_format_h3,
)

private data class AlignmentChoice(val style: String, val label: StringResource, val icon: ImageVector)

private val ALIGNMENTS = listOf(
    AlignmentChoice("", Res.string.collab_format_align_left, Icons.AutoMirrored.Filled.FormatAlignLeft),
    AlignmentChoice("center", Res.string.collab_format_align_center, Icons.Default.FormatAlignCenter),
    AlignmentChoice("right", Res.string.collab_format_align_right, Icons.AutoMirrored.Filled.FormatAlignRight),
    AlignmentChoice("justify", Res.string.collab_format_align_justify, Icons.Default.FormatAlignJustify),
)

private val TEXT_SIZES = listOf(8, 9, 10, 11, 12, 14, 16, 18, 20, 24, 28, 36, 48, 72)

/** Read the bundled page once. Null until read; an unreadable bundle is logged and stays null. */
@OptIn(ExperimentalResourceApi::class)
@Composable
private fun rememberEditorAssets(): CollabEditorAssets? {
    val assets by produceState<CollabEditorAssets?>(null) {
        value = try {
            CollabEditorAssets(CollabEditorAssets.MIME_TYPES.keys.associateWith { Res.readBytes("files/collab/$it") })
        } catch (e: Exception) {
            Log.e("CollabEditorScreen", "editor bundle", e)
            null
        }
    }
    return assets
}

/**
 * The collaborative editor — the reference's `CollabEditorActivity`: a native top bar and
 * format bar over the bundled Quill page.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CollabEditorScreen(
    accountId: String,
    conversationId: String,
    documentId: String,
    initialName: String,
    onBack: () -> Unit,
) {
    val viewModel = getViewModel<CollabEditorViewModel>()
    val state by viewModel.state.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    val uriHandler = LocalUriHandler.current
    val assets = rememberEditorAssets()
    var showRename by remember { mutableStateOf(false) }
    var showLink by remember { mutableStateOf(false) }
    var showMenu by remember { mutableStateOf(false) }
    var showExport by remember { mutableStateOf(false) }
    var pickImage by remember { mutableStateOf(false) }
    var pickedImage by remember { mutableStateOf<String?>(null) }
    // Menus of the format bar open right now (each Chooser reports its own).
    var openChoosers by remember { mutableStateOf(0) }

    LaunchedEffect(documentId) { viewModel.start(accountId, conversationId, documentId, initialName) }

    val texts = mapOf(
        CollabEditorMessage.SendFailed to stringResource(Res.string.collab_send_error),
        CollabEditorMessage.NoHistory to stringResource(Res.string.collab_no_history),
        CollabEditorMessage.VersionRestored to stringResource(Res.string.collab_version_restored),
        CollabEditorMessage.VersionUnchanged to stringResource(Res.string.collab_version_unchanged),
        CollabEditorMessage.RestoreFailed to stringResource(Res.string.collab_version_restore_error),
        CollabEditorMessage.ImageTooLarge to stringResource(Res.string.collab_image_too_large),
        CollabEditorMessage.ImageFailed to stringResource(Res.string.collab_image_error),
        CollabEditorMessage.ExportFailed to stringResource(Res.string.collab_export_error),
    )
    LaunchedEffect(viewModel) {
        viewModel.messages.collect { message ->
            when (message) {
                is CollabEditorMessage.ShareFile -> runCatching { shareFile(message.path) }
                else -> texts[message]?.let { snackbarHostState.showSnackbar(it) }
            }
        }
    }

    FilePickerEffect(show = pickImage, mimeTypes = listOf("image/*")) { path ->
        pickImage = false
        pickedImage = path
    }
    LaunchedEffect(pickedImage) {
        val path = pickedImage ?: return@LaunchedEffect
        val image = withContext(Dispatchers.Default) { readImage(path) }
        if (image == null) viewModel.imageUnreadable()
        else viewModel.attachImage(image.bytes, image.width, image.height)
        // Cleared last: clearing the key first would restart this effect and cancel the read.
        pickedImage = null
    }
    LaunchedEffect(viewModel) {
        viewModel.externalLinks.collect { url -> runCatching { uriHandler.openUri(url) } }
    }
    DisposableEffect(viewModel) { onDispose { viewModel.attachPage(null) } }

    val title = state.documentName.ifEmpty { stringResource(Res.string.collab_untitled) }
    val subtitle = if (state.othersEditing == 0) stringResource(Res.string.collab_editing_alone)
    else pluralStringResource(Res.plurals.collab_editing_others, state.othersEditing, state.othersEditing)

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (!state.isLoading && !state.openFailed) {
                            Text(subtitle, style = JamiTheme.typography.bodySmall, color = JamiTheme.colors.onSurfaceVariant)
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(Res.string.content_desc_back))
                    }
                },
                actions = {
                    if (!state.isLoading && !state.openFailed) {
                        Box {
                            IconButton(onClick = { showMenu = true }) {
                                Icon(Icons.Default.MoreVert, contentDescription = stringResource(Res.string.menu_overflow))
                            }
                            DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                                if (state.canRename) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(Res.string.collab_rename)) },
                                        leadingIcon = { Icon(Icons.Default.Edit, null) },
                                        onClick = { showMenu = false; showRename = true },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text(stringResource(Res.string.collab_history)) },
                                    leadingIcon = { Icon(Icons.Default.History, null) },
                                    onClick = { showMenu = false; viewModel.showHistory() },
                                )
                                // A past version is shown over the document, which is what would
                                // be written: exporting then would not be what is on screen.
                                if (state.shownVersion == null) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(Res.string.collab_export)) },
                                        leadingIcon = { Icon(Icons.Default.Share, null) },
                                        onClick = { showMenu = false; showExport = true },
                                    )
                                }
                            }
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            val shown = state.shownVersion
            if (shown != null) {
                VersionBar(
                    label = stringResource(Res.string.collab_version_shown, formatVersionTime(shown.timestamp)),
                    onLeave = viewModel::leaveVersion,
                    onRestore = viewModel::restoreVersion,
                )
                HorizontalDivider()
            } else if (!state.isLoading && !state.openFailed) {
                FormatBar(
                    formats = state.formats,
                    fonts = state.fonts,
                    selectedImage = state.selectedImage,
                    viewModel = viewModel,
                    onLink = { showLink = true },
                    onImage = { pickImage = true },
                    onMenu = { open -> openChoosers = (openChoosers + if (open) 1 else -1).coerceAtLeast(0) },
                )
                HorizontalDivider()
            }
            Box(Modifier.fillMaxSize()) {
                if (assets != null) {
                    CollabEditorView(
                        assets = assets,
                        host = viewModel,
                        onPage = viewModel::attachPage,
                        // Kept composed so the page can start and report ready; hidden under the
                        // cover below until the document is in it. Not by alpha: an Android
                        // WebView under a graphics layer drew nothing and took no taps.
                        modifier = Modifier.fillMaxSize(),
                        // On macOS the page is a native view above everything Compose draws.
                        obscured = state.isLoading || state.openFailed || showMenu || showExport ||
                            showRename || showLink || openChoosers > 0 || state.history != null ||
                            state.missingImages > 0 || state.removedEverywhere != null,
                    )
                }
                if (state.isLoading || state.openFailed) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(JamiTheme.colors.background)
                            // Taps stay on the cover rather than reaching the page beneath.
                            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } },
                    )
                }
                when {
                    state.openFailed -> Text(
                        stringResource(Res.string.collab_open_error),
                        modifier = Modifier.align(Alignment.Center).padding(JamiTheme.spacing.l),
                        color = JamiTheme.colors.onSurfaceVariant,
                    )
                    state.isLoading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                }
            }
        }
    }

    // Says what happened, then closes: closing alone would make the screen vanish mid-sentence;
    // staying would leave the user typing into something no longer backed by anything.
    state.removedEverywhere?.let { everywhere ->
        AlertDialog(
            onDismissRequest = {},
            title = {
                Text(stringResource(if (everywhere) Res.string.collab_document_removed else Res.string.collab_document_removed_locally))
            },
            text = {
                Text(
                    stringResource(
                        if (everywhere) Res.string.collab_document_removed_message else Res.string.collab_document_removed_locally_message,
                        title,
                    )
                )
            },
            confirmButton = { TextButton(onClick = onBack) { Text(stringResource(Res.string.action_ok)) } },
        )
    }

    state.history?.let { versions ->
        val you = stringResource(Res.string.conversation_info_contact_you)
        AlertDialog(
            onDismissRequest = viewModel::dismissHistory,
            title = { Text(stringResource(Res.string.collab_history)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    versions.forEach { version ->
                        val time = formatVersionTime(version.timestamp)
                        val who = if (version.isMe) you else version.authorName
                        val label = when {
                            who == null -> time
                            version.deltas > 0 -> stringResource(Res.string.collab_version_deltas, who, time, version.deltas)
                            else -> stringResource(Res.string.collab_version_by, who, time)
                        }
                        TextButton(onClick = { viewModel.showVersion(version) }, modifier = Modifier.fillMaxWidth()) {
                            Text(label, modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = viewModel::dismissHistory) { Text(stringResource(Res.string.action_cancel)) } },
        )
    }

    if (showExport) {
        val choices = listOf<Pair<StringResource, () -> Unit>>(
            Res.string.collab_export_pdf to viewModel::exportToPdf,
            Res.string.collab_export_html to { viewModel.export(ExportFormat.HTML) },
            Res.string.collab_export_markdown to { viewModel.export(ExportFormat.MARKDOWN) },
            Res.string.collab_export_text to { viewModel.export(ExportFormat.TEXT) },
        )
        AlertDialog(
            onDismissRequest = { showExport = false },
            title = { Text(stringResource(Res.string.collab_export)) },
            text = {
                Column {
                    choices.forEach { (label, action) ->
                        TextButton(onClick = { showExport = false; action() }, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(label), modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { showExport = false }) { Text(stringResource(Res.string.action_cancel)) } },
        )
    }

    if (state.missingImages > 0) {
        AlertDialog(
            onDismissRequest = viewModel::cancelExport,
            title = { Text(stringResource(Res.string.collab_export)) },
            text = { Text(pluralStringResource(Res.plurals.collab_export_missing_images, state.missingImages, state.missingImages)) },
            confirmButton = { TextButton(onClick = viewModel::exportAnyway) { Text(stringResource(Res.string.collab_export_anyway)) } },
            dismissButton = { TextButton(onClick = viewModel::cancelExport) { Text(stringResource(Res.string.action_cancel)) } },
        )
    }

    if (showRename) {
        TextPromptDialog(
            title = stringResource(Res.string.collab_rename),
            hint = stringResource(Res.string.collab_document_name_hint),
            initial = state.documentName,
            confirm = stringResource(Res.string.action_ok),
            onConfirm = { showRename = false; viewModel.rename(it) },
            onDismiss = { showRename = false },
        )
    }

    if (showLink) {
        TextPromptDialog(
            title = stringResource(Res.string.collab_link_title),
            hint = stringResource(Res.string.collab_link_hint),
            initial = state.formats.link,
            confirm = stringResource(Res.string.collab_link_add),
            onConfirm = { showLink = false; viewModel.setLink(it) },
            onDismiss = { showLink = false },
            neutral = if (state.formats.link.isNotEmpty()) stringResource(Res.string.collab_link_remove) else null,
            onNeutral = { showLink = false; viewModel.setLink("") },
        )
    }
}

@Composable
private fun TextPromptDialog(
    title: String,
    hint: String,
    initial: String,
    confirm: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
    neutral: String? = null,
    onNeutral: () -> Unit = {},
) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text(hint) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            )
        },
        confirmButton = { TextButton(onClick = { onConfirm(text) }) { Text(confirm) } },
        dismissButton = {
            Row {
                if (neutral != null) TextButton(onClick = onNeutral) { Text(neutral) }
                TextButton(onClick = onDismiss) { Text(stringResource(Res.string.action_cancel)) }
            }
        },
    )
}

/** The native format bar; it drives the page and lights up what is under the caret. */
@Composable
private fun FormatBar(
    formats: EditorFormats,
    fonts: List<net.jami.ui.viewmodel.DocumentFont>,
    /** The picture the caret is on, if it is on one: the bar then acts on it. */
    selectedImage: net.jami.ui.viewmodel.SelectedImage?,
    viewModel: CollabEditorViewModel,
    onLink: () -> Unit,
    onImage: () -> Unit,
    /** A menu of the bar opened (true) or closed (false). */
    onMenu: (Boolean) -> Unit = {},
) {
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // A picture is taken out from here: on a touch screen there is no key for it, and the
        // alignment below anchors it, so what the bar acts on follows the caret.
        if (selectedImage != null) {
            Action(Icons.Default.DeleteOutline, Res.string.collab_format_image_delete) { viewModel.deleteImage() }
            VerticalDivider(Modifier.height(JamiTheme.spacing.l))
        }
        // Paragraph style
        val heading = stringResource(HEADINGS[formats.header.coerceIn(HEADINGS.indices)])
        Chooser(
            icon = Icons.Default.Title,
            description = stringResource(Res.string.collab_format_choice, stringResource(Res.string.collab_format_paragraph_style), heading),
            items = HEADINGS.map { stringResource(it) },
            checked = formats.header,
            onMenu = onMenu,
            onChosen = viewModel::setHeader,
        )
        // Font: the editor's own first, then every font a document may name. Nothing is ticked
        // for a font this client does not know — it is not the editor's own font either.
        val font = fonts.find { it.id == formats.font }
        val fontLabel = when {
            formats.font.isEmpty() -> stringResource(Res.string.collab_format_default_font)
            font != null -> font.family
            else -> stringResource(Res.string.collab_format_unavailable_font)
        }
        Chooser(
            icon = Icons.Default.FontDownload,
            description = stringResource(Res.string.collab_format_choice, stringResource(Res.string.collab_format_font), fontLabel),
            items = listOf(stringResource(Res.string.collab_format_default_font)) + fonts.map { it.family },
            checked = if (formats.font.isEmpty()) 0 else fonts.indexOfFirst { it.id == formats.font }.let { if (it < 0) -1 else it + 1 },
            onMenu = onMenu,
            onChosen = { viewModel.setFont(if (it == 0) "" else fonts[it - 1].id) },
        )
        // Size
        val size = if (formats.size > 0) formats.size else formats.defaultSize.toDouble()
        val sizeLabel = if (size > 0) formatPoints(size) else stringResource(Res.string.collab_format_default_size)
        Chooser(
            icon = Icons.Default.FormatSize,
            description = stringResource(Res.string.collab_format_choice, stringResource(Res.string.collab_format_size), sizeLabel),
            items = listOf(stringResource(Res.string.collab_format_default_size)) + TEXT_SIZES.map { it.toString() },
            checked = if (formats.size > 0) TEXT_SIZES.indexOfFirst { it.toDouble() == formats.size }.let { if (it < 0) -1 else it + 1 } else 0,
            onMenu = onMenu,
            onChosen = { viewModel.setSize(if (it == 0) 0 else TEXT_SIZES[it - 1]) },
        )
        Toggle(Icons.Default.FormatBold, Res.string.collab_format_bold, formats.bold) { viewModel.toggle("bold") }
        Toggle(Icons.Default.FormatItalic, Res.string.collab_format_italic, formats.italic) { viewModel.toggle("italic") }
        Toggle(Icons.Default.FormatUnderlined, Res.string.collab_format_underline, formats.underline) { viewModel.toggle("underline") }
        Toggle(Icons.Default.FormatStrikethrough, Res.string.collab_format_strike, formats.strike) { viewModel.toggle("strike") }
        val alignment = ALIGNMENTS.find { it.style == formats.align } ?: ALIGNMENTS.first()
        Chooser(
            icon = alignment.icon,
            description = stringResource(Res.string.collab_format_choice, stringResource(Res.string.collab_format_alignment), stringResource(alignment.label)),
            items = ALIGNMENTS.map { stringResource(it.label) },
            checked = ALIGNMENTS.indexOf(alignment),
            onMenu = onMenu,
            onChosen = { viewModel.setAlign(ALIGNMENTS[it].style) },
        )
        Toggle(Icons.AutoMirrored.Filled.FormatListBulleted, Res.string.collab_format_bullet_list, formats.list == "bullet") { viewModel.setList("bullet") }
        Toggle(Icons.Default.FormatListNumbered, Res.string.collab_format_ordered_list, formats.list == "ordered") { viewModel.setList("ordered") }
        Toggle(Icons.Default.Link, Res.string.collab_format_link, formats.link.isNotEmpty()) { onLink() }
        Action(Icons.Default.Image, Res.string.collab_format_image) { onImage() }
        Action(Icons.Default.FormatClear, Res.string.collab_format_clear) { viewModel.clearFormat() }
        Action(Icons.AutoMirrored.Filled.Undo, Res.string.collab_undo) { viewModel.undo() }
        Action(Icons.AutoMirrored.Filled.Redo, Res.string.collab_redo) { viewModel.redo() }
    }
}

@Composable
private fun Toggle(icon: ImageVector, label: StringResource, active: Boolean, onClick: () -> Unit) {
    IconToggleButton(checked = active, onCheckedChange = { onClick() }) {
        Icon(icon, contentDescription = stringResource(label), modifier = Modifier.alpha(if (active) 1f else INACTIVE_ALPHA))
    }
}

@Composable
private fun Action(icon: ImageVector, label: StringResource, onClick: () -> Unit) {
    IconButton(onClick = onClick) { Icon(icon, contentDescription = stringResource(label)) }
}

/** A button opening a menu of exclusive choices; [checked] -1 ticks none. */
@Composable
private fun Chooser(
    icon: ImageVector,
    description: String,
    items: List<String>,
    checked: Int,
    onMenu: (Boolean) -> Unit,
    onChosen: (Int) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    if (open) DisposableEffect(Unit) { onMenu(true); onDispose { onMenu(false) } }
    Box {
        IconButton(onClick = { open = true }) { Icon(icon, contentDescription = description) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            items.forEachIndexed { index, item ->
                DropdownMenuItem(
                    text = { Text(if (index == checked) "✓ $item" else item) },
                    onClick = { open = false; onChosen(index) },
                )
            }
        }
    }
}

private const val INACTIVE_ALPHA = 0.55f

private fun formatPoints(size: Double): String =
    if (size % 1.0 == 0.0) size.toInt().toString() else ((size * 10).toInt() / 10.0).toString()

/** In place of the format bar while a past version is read: what it is, and the two ways out. */
@Composable
private fun VersionBar(label: String, onLeave: () -> Unit, onRestore: () -> Unit) {
    // The label above the buttons: side by side, the long "back" label left the date no room.
    Column(Modifier.fillMaxWidth().padding(horizontal = JamiTheme.spacing.m, vertical = JamiTheme.spacing.xs)) {
        Text(label, style = JamiTheme.typography.bodyMedium)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onLeave) { Text(stringResource(Res.string.collab_version_leave)) }
            TextButton(onClick = onRestore) { Text(stringResource(Res.string.collab_version_restore)) }
        }
    }
}

private fun formatVersionTime(millis: Long): String {
    if (millis <= 0L) return ""
    val t = Instant.fromEpochMilliseconds(millis).toLocalDateTime(TimeZone.currentSystemDefault())
    fun two(n: Int) = n.toString().padStart(2, '0')
    return "${t.year}-${two(t.monthNumber)}-${two(t.dayOfMonth)} ${two(t.hour)}:${two(t.minute)}"
}

private class PickedImage(val bytes: ByteArray, val width: Int, val height: Int)

/** The picked file's bytes and size; null when it cannot be read or is not an image. */
private fun readImage(path: String): PickedImage? {
    val bytes = FileUtils.readBytes(path) ?: return null
    // Too large is the view model's to say, and decoding 16 MB to learn it would be waste.
    if (bytes.size > CollabEditorViewModel.MAX_ATTACHMENT_BYTES) return PickedImage(bytes, 0, 0)
    val bitmap = bytes.toImageBitmap() ?: return null
    return PickedImage(bytes, bitmap.width, bitmap.height)
}
