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

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.PhonelinkErase
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import jami_kmp.shared.generated.resources.Res
import jami_kmp.shared.generated.resources.action_cancel
import jami_kmp.shared.generated.resources.collab_create
import jami_kmp.shared.generated.resources.collab_create_error
import jami_kmp.shared.generated.resources.collab_created_by
import jami_kmp.shared.generated.resources.collab_document_name_hint
import jami_kmp.shared.generated.resources.collab_new_document
import jami_kmp.shared.generated.resources.collab_no_documents
import jami_kmp.shared.generated.resources.collab_not_on_this_device
import jami_kmp.shared.generated.resources.collab_remove
import jami_kmp.shared.generated.resources.collab_remove_error
import jami_kmp.shared.generated.resources.collab_remove_locally_error
import jami_kmp.shared.generated.resources.collab_remove_locally_message
import jami_kmp.shared.generated.resources.collab_remove_locally_title
import jami_kmp.shared.generated.resources.collab_remove_message
import jami_kmp.shared.generated.resources.collab_remove_title
import jami_kmp.shared.generated.resources.collab_untitled
import kotlinx.datetime.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import net.jami.ui.components.notification.JamiAlertDialog
import net.jami.ui.theme.JamiTheme
import net.jami.ui.viewmodel.CollabDocumentRow
import net.jami.ui.viewmodel.CollabDocumentsEvent
import net.jami.ui.viewmodel.CollabDocumentsViewModel
import org.jetbrains.compose.resources.stringResource

/**
 * The Documents tab of conversation details — the reference's `CollabDocumentsFragment`.
 *
 * Not lazy: it sits inside the details screen's own vertical scroll.
 */
@Composable
internal fun CollabDocumentsTab(
    viewModel: CollabDocumentsViewModel,
    conversationId: String,
    onOpenDocument: (accountId: String, conversationId: String, documentId: String, name: String) -> Unit,
) {
    val state by viewModel.state.collectAsState()
    var showNewDialog by remember { mutableStateOf(false) }
    var pendingRemoval by remember { mutableStateOf<Pair<CollabDocumentRow, Boolean>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val createError = stringResource(Res.string.collab_create_error)
    val removeError = stringResource(Res.string.collab_remove_error)
    val removeLocallyError = stringResource(Res.string.collab_remove_locally_error)

    // Read again each time the tab is shown: a document created on another device arrives as a
    // commit, not as a list change.
    LaunchedEffect(conversationId) { viewModel.load(conversationId) }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is CollabDocumentsEvent.OpenEditor ->
                    onOpenDocument(event.accountId, event.conversationId, event.documentId, event.name)
                CollabDocumentsEvent.CreateFailed -> error = createError
                is CollabDocumentsEvent.RemoveFailed -> error = if (event.everywhere) removeError else removeLocallyError
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = JamiTheme.spacing.m),
    ) {
        if (state.canCreate) {
            FilledTonalButton(
                onClick = { showNewDialog = true },
                modifier = Modifier
                    .padding(horizontal = JamiTheme.spacing.l)
                    .fillMaxWidth(),
            ) {
                Icon(Icons.Default.Add, contentDescription = null)
                Spacer(Modifier.width(JamiTheme.spacing.s))
                Text(stringResource(Res.string.collab_new_document))
            }
            Spacer(Modifier.height(JamiTheme.spacing.s))
        }

        when {
            state.isLoading -> Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            state.documents.isEmpty() -> Box(
                Modifier.fillMaxWidth().height(160.dp).padding(horizontal = JamiTheme.spacing.l),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(Res.string.collab_no_documents),
                    style = JamiTheme.typography.bodyMedium,
                    color = JamiTheme.colors.onSurfaceVariant,
                )
            }
            else -> state.documents.forEach { row ->
                CollabDocumentItem(
                    row = row,
                    onOpen = { viewModel.open(row) },
                    onRemoveLocally = { pendingRemoval = row to false },
                    onRemoveEverywhere = { pendingRemoval = row to true },
                )
            }
        }
    }

    if (showNewDialog) {
        NewCollabDocumentDialog(
            onCreate = { name ->
                showNewDialog = false
                viewModel.create(name)
            },
            onDismiss = { showNewDialog = false },
        )
    }

    pendingRemoval?.let { (row, everywhere) ->
        val named = row.name.ifEmpty { stringResource(Res.string.collab_untitled) }
        JamiAlertDialog(
            title = stringResource(if (everywhere) Res.string.collab_remove_title else Res.string.collab_remove_locally_title),
            body = stringResource(
                if (everywhere) Res.string.collab_remove_message else Res.string.collab_remove_locally_message,
                named,
            ),
            confirmText = stringResource(Res.string.collab_remove),
            isDestructive = everywhere,
            onConfirm = {
                pendingRemoval = null
                viewModel.remove(row, everywhere)
            },
            onDismiss = { pendingRemoval = null },
        )
    }

    error?.let { message ->
        JamiAlertDialog(title = message, body = "", dismissText = null, onConfirm = { error = null }, onDismiss = { error = null })
    }
}

@Composable
private fun CollabDocumentItem(
    row: CollabDocumentRow,
    onOpen: () -> Unit,
    onRemoveLocally: () -> Unit,
    onRemoveEverywhere: () -> Unit,
) {
    val name = row.name.ifEmpty { stringResource(Res.string.collab_untitled) }
    val date = formatDocumentDate(row.timestamp)
    val created = row.authorName?.let { stringResource(Res.string.collab_created_by, it) + " · " + date } ?: date
    // A document not held here stays open-able — opening it is what brings it back — so it is
    // told apart rather than dimmed.
    val subtitle = if (row.storedLocally) created else created + " · " + stringResource(Res.string.collab_not_on_this_device)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClickLabel = name, onClick = onOpen)
            .padding(horizontal = JamiTheme.spacing.l, vertical = JamiTheme.spacing.s),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(JamiTheme.spacing.m),
    ) {
        Icon(
            Icons.Default.Description,
            contentDescription = null,
            tint = JamiTheme.colors.primary,
            modifier = Modifier.size(28.dp),
        )
        Column(Modifier.weight(1f)) {
            Text(name, style = JamiTheme.typography.bodyLarge, color = JamiTheme.colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = JamiTheme.typography.bodySmall, color = JamiTheme.colors.onSurfaceVariant, maxLines = 2)
        }
        if (row.storedLocally) {
            IconButton(onClick = onRemoveLocally) {
                Icon(Icons.Default.PhonelinkErase, contentDescription = stringResource(Res.string.collab_remove_locally_title))
            }
        }
        if (row.canRemoveEverywhere) {
            IconButton(onClick = onRemoveEverywhere) {
                Icon(
                    Icons.Default.DeleteForever,
                    contentDescription = stringResource(Res.string.collab_remove_title),
                    tint = JamiTheme.colors.error,
                )
            }
        }
    }
}

/**
 * Ask for a new document's name — the reference's `CollabDocuments.promptNew`, used from the
 * Documents tab and from the chat's attachment menu. A blank name becomes "Untitled document".
 */
@Composable
internal fun NewCollabDocumentDialog(
    onCreate: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf("") }
    val untitled = stringResource(Res.string.collab_untitled)
    val submit = { onCreate(name.trim().ifEmpty { untitled }) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(Res.string.collab_new_document)) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(stringResource(Res.string.collab_document_name_hint)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { submit() }),
            )
        },
        confirmButton = { TextButton(onClick = submit) { Text(stringResource(Res.string.collab_create)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(Res.string.action_cancel)) } },
    )
}

/** yyyy-MM-dd in the device's time zone; common code has no locale-aware medium date. */
private fun formatDocumentDate(millis: Long): String {
    if (millis <= 0L) return ""
    val d = Instant.fromEpochMilliseconds(millis).toLocalDateTime(TimeZone.currentSystemDefault()).date
    return "${d.year}-${d.monthNumber.toString().padStart(2, '0')}-${d.dayOfMonth.toString().padStart(2, '0')}"
}
