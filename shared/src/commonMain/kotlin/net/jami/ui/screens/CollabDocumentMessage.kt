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

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Description
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import jami_kmp.shared.generated.resources.Res
import jami_kmp.shared.generated.resources.collab_document_removed
import jami_kmp.shared.generated.resources.collab_editable_document
import jami_kmp.shared.generated.resources.collab_untitled
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import net.jami.ui.theme.JamiTheme
import net.jami.ui.viewmodel.MessageItem
import org.jetbrains.compose.resources.stringResource

/**
 * A document announcement in the chat — the reference's `configureForCollabDocument`.
 *
 * The message carries the name the document was created with; the current one is asked of the
 * daemon when shown, and followed while on screen. A retired document is struck through and
 * stops answering taps, rather than answering them with silence.
 */
@Composable
internal fun CollabDocumentMessage(
    message: MessageItem,
    currentName: suspend (documentId: String) -> String?,
    renames: (documentId: String) -> Flow<String>,
    retirements: (documentId: String) -> Flow<Unit>,
    onOpen: (name: String) -> Unit,
) {
    val documentId = message.documentId ?: return
    val fallback = message.text.ifEmpty { stringResource(Res.string.collab_untitled) }
    var name by remember(documentId) { mutableStateOf(fallback) }
    var removed by remember(documentId, message.isEdited) { mutableStateOf(message.isEdited) }

    LaunchedEffect(documentId) {
        currentName(documentId)?.let { name = it }
        launch { renames(documentId).collect { name = it.ifEmpty { fallback } } }
        retirements(documentId).collect { removed = true }
    }

    val subtitle = stringResource(if (removed) Res.string.collab_document_removed else Res.string.collab_editable_document)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = JamiTheme.spacing.m, vertical = JamiTheme.spacing.xxs),
        contentAlignment = if (message.isOutgoing) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Card(
            onClick = { if (!removed) onOpen(name) },
            enabled = !removed,
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = JamiTheme.colors.surfaceVariant),
            modifier = Modifier
                .widthIn(max = 300.dp)
                .semantics(mergeDescendants = true) { contentDescription = "$name, $subtitle" },
        ) {
            Row(
                modifier = Modifier.padding(JamiTheme.spacing.m),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(JamiTheme.spacing.m),
            ) {
                Icon(
                    Icons.Default.Description,
                    contentDescription = null,
                    tint = JamiTheme.colors.primary,
                    modifier = Modifier.size(32.dp).alpha(if (removed) 0.5f else 1f),
                )
                Column {
                    Text(
                        text = name,
                        style = JamiTheme.typography.bodyLarge,
                        color = JamiTheme.colors.onSurface,
                        textDecoration = if (removed) TextDecoration.LineThrough else null,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.alpha(if (removed) 0.5f else 1f),
                    )
                    Text(
                        text = subtitle,
                        style = JamiTheme.typography.bodySmall,
                        color = JamiTheme.colors.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
