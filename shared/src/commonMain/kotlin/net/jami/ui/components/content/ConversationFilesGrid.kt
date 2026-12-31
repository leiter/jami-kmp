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
package net.jami.ui.components.content

import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import jami_kmp.shared.generated.resources.Res
import jami_kmp.shared.generated.resources.content_desc_media_thumbnail
import jami_kmp.shared.generated.resources.content_desc_scroll_to_top
import jami_kmp.shared.generated.resources.files_tab_empty
import jami_kmp.shared.generated.resources.files_tab_no_match
import jami_kmp.shared.generated.resources.filter_all
import jami_kmp.shared.generated.resources.filter_audio
import jami_kmp.shared.generated.resources.filter_documents
import jami_kmp.shared.generated.resources.filter_images
import jami_kmp.shared.generated.resources.filter_videos
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.jami.ui.components.actions.JamiFilterChip
import net.jami.ui.theme.JamiTheme
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import okio.Path.Companion.toPath
import net.jami.ui.utils.extractVideoThumbnail
import net.jami.ui.viewmodel.ConversationFileItem
import net.jami.ui.viewmodel.ConversationFilesState
import net.jami.ui.viewmodel.FileKind
import net.jami.utils.FileUtils
import net.jami.utils.formatFileSize
import net.jami.ui.utils.toImageBitmap
import org.jetbrains.compose.resources.stringResource

/** After this many items the grid is long enough that getting back to the top is a chore. */
private const val SCROLL_TO_TOP_THRESHOLD = 12

/**
 * Every file shared in a conversation, as a 3-span grid with a kind filter — the reference's
 * `ConversationGalleryFragment` and `ConversationMediaGalleryAdapter`, which mixes picture, video,
 * audio and generic-file cells in one grid of the same span count.
 *
 * Used by the details screen's Files tab for contacts, groups and feeds alike: they are one
 * screen, so they were one empty placeholder and are now one grid.
 */
@Composable
fun ConversationFilesGrid(
    state: ConversationFilesState,
    onFilterChange: (FileKind) -> Unit,
    modifier: Modifier = Modifier,
    onFileClick: (ConversationFileItem) -> Unit = {},
) {
    val gridState = rememberLazyGridState()
    val coroutineScope = rememberCoroutineScope()

    Column(modifier = modifier.fillMaxWidth()) {
        // A LazyRow, not a Row: five chips do not fit across a phone, and a fixed Row squeezes
        // the last one into an unreadable sliver instead of letting it overflow — measured on
        // the home screen's own five chips, 2026-12-28. The horizontal inset is contentPadding
        // so it scrolls with the content rather than clipping the first and last chip.
        val kinds = state.availableKinds
        if (state.files.isNotEmpty()) {
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = JamiTheme.spacing.xs),
                contentPadding = PaddingValues(horizontal = JamiTheme.spacing.l),
                horizontalArrangement = Arrangement.spacedBy(JamiTheme.spacing.s),
            ) {
                item {
                    JamiFilterChip(
                        text = stringResource(Res.string.filter_all),
                        selected = state.filter == FileKind.All,
                        onClick = { onFilterChange(FileKind.All) },
                    )
                }
                // A kind that nothing in this conversation has is not offered — a chip that can
                // only ever select an empty grid is noise. The active one stays even if the last
                // file of its kind disappears, or the row would reshuffle under the finger.
                for (kind in FILTER_ORDER) {
                    if (kind !in kinds && state.filter != kind) continue
                    item {
                        JamiFilterChip(
                            text = stringResource(kind.label()),
                            selected = state.filter == kind,
                            onClick = { onFilterChange(kind) },
                        )
                    }
                }
            }
        }

        val visible = state.visibleFiles
        Box(modifier = Modifier.fillMaxWidth()) {
            when {
                state.isLoading && state.files.isEmpty() -> FilesPlaceholder {
                    CircularProgressIndicator()
                }
                visible.isEmpty() -> FilesPlaceholder {
                    Text(
                        text = stringResource(
                            // "Nothing shared yet" and "nothing of this kind" are different
                            // facts, and telling someone who filtered to Audio that the
                            // conversation has no files at all would be a lie.
                            if (state.files.isEmpty()) Res.string.files_tab_empty
                            else Res.string.files_tab_no_match
                        ),
                        style = JamiTheme.typography.bodyMedium,
                        color = JamiTheme.colors.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
                else -> LazyVerticalGrid(
                    columns = GridCells.Fixed(3),
                    state = gridState,
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(2.dp),
                ) {
                    items(visible, key = { it.id }) { item ->
                        FileTile(item = item, onClick = { onFileClick(item) })
                    }
                }
            }

            // Scroll to top. Appears only once there is a meaningful distance to travel, and
            // deliberately does not fire on a filter change: moving the viewport out from under
            // someone who is narrowing the list is worse than leaving them where they were.
            val showScrollToTop by remember {
                derivedStateOf { gridState.firstVisibleItemIndex > SCROLL_TO_TOP_THRESHOLD }
            }
            // Fully qualified: inside this Box the enclosing Column's receiver is still in
            // scope, and the ColumnScope overload wins the implicit-receiver resolution.
            androidx.compose.animation.AnimatedVisibility(
                visible = showScrollToTop,
                enter = fadeIn() + scaleIn(initialScale = 0.8f),
                exit = fadeOut() + scaleOut(targetScale = 0.8f),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(JamiTheme.spacing.l),
            ) {
                FilledTonalIconButton(
                    onClick = { coroutineScope.launch { gridState.animateScrollToItem(0) } },
                ) {
                    Icon(
                        imageVector = Icons.Default.ArrowUpward,
                        contentDescription = stringResource(Res.string.content_desc_scroll_to_top),
                    )
                }
            }
        }
    }
}

/** The chip order, which is also the order the reference's cell types appear in. */
private val FILTER_ORDER = listOf(FileKind.Images, FileKind.Videos, FileKind.Audio, FileKind.Other)

private fun FileKind.label() = when (this) {
    FileKind.All -> Res.string.filter_all
    FileKind.Images -> Res.string.filter_images
    FileKind.Videos -> Res.string.filter_videos
    FileKind.Audio -> Res.string.filter_audio
    FileKind.Other -> Res.string.filter_documents
}

@Composable
private fun FilesPlaceholder(content: @Composable BoxScope.() -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(200.dp)
            .padding(JamiTheme.spacing.l),
        contentAlignment = Alignment.Center,
        content = content,
    )
}

/**
 * One cell. A picture or video that is on this device shows itself; everything else — a document,
 * an audio file, or a transfer that was never downloaded — shows an icon with its name and size,
 * as `item_media_file` does.
 */
@Composable
private fun FileTile(item: ConversationFileItem, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .padding(2.dp)
            .background(if (item.hasPreview) Color.Black else JamiTheme.colors.surfaceVariant)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        val path = item.localPath
        if (item.hasPreview && path != null) {
            if (item.kind == FileKind.Images) {
                // Coil sizes the decode from this tile's own constraints and holds the result in
                // one bounded, evicting cache, so a long grid cannot accumulate bitmaps the way
                // a per-tile `remember` did.
                AsyncImage(
                    model = ImageRequest.Builder(LocalPlatformContext.current)
                        .data(path.toPath())
                        .build(),
                    contentDescription = stringResource(Res.string.content_desc_media_thumbnail),
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            } else {
                // A video frame needs the platform's metadata retriever, which Coil does not
                // cover in common code, so this one still decodes by hand.
                var bitmap by remember(path) { mutableStateOf<ImageBitmap?>(null) }
                LaunchedEffect(path) {
                    bitmap = withContext(Dispatchers.Default) { extractVideoThumbnail(path) }
                }
                bitmap?.let { bmp ->
                    Image(
                        bitmap = bmp,
                        contentDescription = stringResource(Res.string.content_desc_media_thumbnail),
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    )
                }
            }
            // A video reads as a video even before its first frame is decoded, and a picture
            // that is still loading shows black rather than a flash of icon.
            if (item.kind == FileKind.Videos) {
                Icon(
                    imageVector = Icons.Default.PlayCircle,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(40.dp),
                )
            }
        } else {
            // The whole cell is spoken as one label: the icon, name and size are three parts of
            // a single thing, and a screen reader stopping at each of them three times is worse
            // than one description that says what the file is.
            val sizeText = if (item.totalSize > 0L) formatFileSize(item.totalSize) else ""
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(JamiTheme.spacing.s)
                    .clearAndSetSemantics {
                        contentDescription = listOf(item.displayName, sizeText)
                            .filter { it.isNotEmpty() }
                            .joinToString(", ")
                    },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(
                    imageVector = when (item.kind) {
                        FileKind.Images -> Icons.Default.Image
                        FileKind.Videos -> Icons.Default.PlayCircle
                        FileKind.Audio -> Icons.Default.AudioFile
                        else -> Icons.Default.Description
                    },
                    contentDescription = null,
                    tint = JamiTheme.colors.onSurfaceVariant,
                    modifier = Modifier.size(32.dp),
                )
                Text(
                    text = item.displayName,
                    style = JamiTheme.typography.labelSmall,
                    color = JamiTheme.colors.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = JamiTheme.spacing.xs),
                )
                if (sizeText.isNotEmpty()) {
                    Text(
                        text = sizeText,
                        style = JamiTheme.typography.labelSmall,
                        color = JamiTheme.colors.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
