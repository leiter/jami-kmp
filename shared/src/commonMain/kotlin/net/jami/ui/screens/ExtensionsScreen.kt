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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import jami_kmp.shared.generated.resources.Res
import jami_kmp.shared.generated.resources.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.jami.di.getViewModel
import net.jami.services.ExtensionInfo
import net.jami.services.ExtensionPreference
import net.jami.ui.components.content.JamiSectionTitle
import net.jami.ui.components.content.JamiToggle
import net.jami.ui.components.inputs.JamiInputText
import net.jami.ui.components.notification.JamiAlertDialog
import net.jami.ui.theme.JamiTheme
import net.jami.ui.utils.toImageBitmap
import net.jami.ui.viewmodel.ExtensionsEvent
import net.jami.ui.viewmodel.ExtensionsViewModel
import net.jami.utils.FileUtils
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

/**
 * Settings → Extensions: the extensions the daemon knows, each with its on/off switch, after the
 * reference's `ExtensionsListSettingsFragment`. Installing from a file is not offered: iOS cannot
 * run downloaded code, so its extensions come bundled with the app.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExtensionsScreen(
    onBack: () -> Unit,
    onOpenExtension: (rootPath: String) -> Unit,
) {
    val viewModel = getViewModel<ExtensionsViewModel>()
    val state by viewModel.state.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    ExtensionEventsEffect(viewModel, snackbar)
    LaunchedEffect(Unit) { viewModel.refresh() }

    Scaffold(
        topBar = { ExtensionsTopBar(stringResource(Res.string.menu_item_extension_list), onBack) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        when {
            state.loading -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            state.extensions.isEmpty() -> Box(
                Modifier.fillMaxSize().padding(padding).padding(JamiTheme.spacing.xl),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(Res.string.extensions_list_empty),
                    style = JamiTheme.typography.bodyMedium,
                    color = JamiTheme.colors.onSurfaceVariant,
                )
            }
            else -> LazyColumn(Modifier.fillMaxSize().padding(padding)) {
                items(state.extensions, key = { it.rootPath }) { extension ->
                    ExtensionRow(
                        extension = extension,
                        onClick = { onOpenExtension(extension.rootPath) },
                        onToggle = { on -> viewModel.setLoaded(extension, on) },
                    )
                    HorizontalDivider()
                }
            }
        }
    }
}

@Composable
private fun ExtensionRow(extension: ExtensionInfo, onClick: () -> Unit, onToggle: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = JamiTheme.spacing.l, vertical = JamiTheme.spacing.m),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(JamiTheme.spacing.m),
    ) {
        ExtensionIcon(extension.iconPath, size = 40)
        Column(Modifier.weight(1f)) {
            Text(extension.name, style = JamiTheme.typography.bodyLarge, color = JamiTheme.colors.onSurface)
            if (extension.description.isNotBlank()) {
                Text(
                    extension.description,
                    style = JamiTheme.typography.bodySmall,
                    color = JamiTheme.colors.onSurfaceVariant,
                    maxLines = 2,
                )
            }
        }
        val onLabel = stringResource(Res.string.load_success, extension.name)
        val offLabel = stringResource(Res.string.unload_success, extension.name)
        Switch(
            checked = extension.loaded,
            onCheckedChange = onToggle,
            modifier = Modifier.semantics {
                contentDescription = extension.name
                stateDescription = if (extension.loaded) onLabel else offLabel
            },
        )
    }
}

/**
 * One extension: its description, on/off switch, and preferences, general and for the current
 * account, after the reference's `ExtensionSettingsFragment` (which shows the two on separate
 * pages linked by "Open Account/General Extension Settings").
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExtensionDetailsScreen(
    rootPath: String,
    onBack: () -> Unit,
) {
    val viewModel = getViewModel<ExtensionsViewModel>()
    val state by viewModel.state.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    ExtensionEventsEffect(viewModel, snackbar)
    LaunchedEffect(rootPath) { viewModel.open(rootPath) }
    val extension = state.selected?.takeIf { it.rootPath == rootPath }
    var confirmReset by remember { mutableStateOf<Boolean?>(null) } // true: account, false: general

    Scaffold(
        topBar = { ExtensionsTopBar(extension?.name ?: "", onBack) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        if (extension == null) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            return@Scaffold
        }
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(JamiTheme.spacing.l),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(JamiTheme.spacing.m),
            ) {
                ExtensionIcon(extension.iconPath, size = 56)
                Column(Modifier.weight(1f)) {
                    Text(extension.name, style = JamiTheme.typography.titleMedium, color = JamiTheme.colors.onSurface)
                    if (extension.version.isNotBlank()) {
                        Text(extension.version, style = JamiTheme.typography.bodySmall, color = JamiTheme.colors.onSurfaceVariant)
                    }
                }
            }
            if (extension.description.isNotBlank()) {
                Text(
                    extension.description,
                    style = JamiTheme.typography.bodyMedium,
                    color = JamiTheme.colors.onSurface,
                    modifier = Modifier.padding(horizontal = JamiTheme.spacing.l),
                )
            }
            JamiToggle(
                label = stringResource(Res.string.action_load_extension),
                checked = extension.loaded,
                onCheckedChange = { viewModel.setLoaded(extension, it) },
            )
            PreferenceSection(
                title = stringResource(Res.string.extension_general_settings),
                preferences = state.globalPreferences,
                onSet = { key, value -> viewModel.setPreference(forAccount = false, key, value) },
                onReset = { confirmReset = false },
            )
            PreferenceSection(
                title = stringResource(Res.string.extension_account_settings),
                preferences = state.accountPreferences,
                onSet = { key, value -> viewModel.setPreference(forAccount = true, key, value) },
                onReset = { confirmReset = true },
            )
            Spacer(Modifier.height(JamiTheme.spacing.xxl))
        }
    }

    confirmReset?.let { forAccount ->
        JamiAlertDialog(
            title = stringResource(Res.string.extension_reset_preferences),
            body = stringResource(
                if (forAccount) Res.string.extension_reset_account_preferences_ask
                else Res.string.extension_reset_preferences_ask
            ),
            onConfirm = {
                confirmReset = null
                viewModel.resetPreferences(forAccount)
            },
            onDismiss = { confirmReset = null },
        )
    }
}

@Composable
private fun PreferenceSection(
    title: String,
    preferences: List<ExtensionPreference>,
    onSet: (key: String, value: String) -> Unit,
    onReset: () -> Unit,
) {
    if (preferences.isEmpty()) return
    HorizontalDivider()
    JamiSectionTitle(title = title)
    for (preference in preferences) {
        ExtensionPreferenceRow(preference, onSet)
    }
    TextButton(onClick = onReset, modifier = Modifier.padding(horizontal = JamiTheme.spacing.s)) {
        Text(stringResource(Res.string.extension_reset_preferences))
    }
}

/**
 * One preference by its declared type. Text and choices open a dialog, as the reference's
 * EditText/List preferences do; the rest of the reference's types (Path, SeekBar,
 * MultiSelectList) have no bundled extension using them yet and show as read-only rows.
 */
@Composable
private fun ExtensionPreferenceRow(preference: ExtensionPreference, onSet: (String, String) -> Unit) {
    var editing by remember(preference.key) { mutableStateOf(false) }
    when (preference.type) {
        "Switch", "CheckBox" -> JamiToggle(
            label = preference.title,
            description = preference.summary.ifBlank { null },
            checked = preference.value == "1" || preference.value.equals("true", ignoreCase = true),
            onCheckedChange = { onSet(preference.key, if (it) "1" else "0") },
        )
        else -> {
            val editable = preference.type in setOf("EditText", "List", "DropDown")
            val shown = when (preference.type) {
                "List", "DropDown" -> preference.entryValues.indexOf(preference.value)
                    .takeIf { it >= 0 }?.let { preference.entries.getOrNull(it) } ?: preference.value
                else -> preference.value
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (editable) Modifier.clickable(role = Role.Button) { editing = true } else Modifier)
                    .padding(horizontal = JamiTheme.spacing.l, vertical = JamiTheme.spacing.m),
            ) {
                Text(preference.title, style = JamiTheme.typography.bodyLarge, color = JamiTheme.colors.onSurface)
                if (shown.isNotBlank()) {
                    Text(shown, style = JamiTheme.typography.bodyMedium, color = JamiTheme.colors.primary)
                }
                if (preference.summary.isNotBlank()) {
                    Text(preference.summary, style = JamiTheme.typography.bodySmall, color = JamiTheme.colors.onSurfaceVariant)
                }
            }
        }
    }
    if (editing) {
        when (preference.type) {
            "EditText" -> TextPreferenceDialog(preference, onDone = { value ->
                editing = false
                if (value != null) onSet(preference.key, value)
            })
            else -> ChoicePreferenceDialog(preference, onDone = { value ->
                editing = false
                if (value != null) onSet(preference.key, value)
            })
        }
    }
}

@Composable
private fun TextPreferenceDialog(preference: ExtensionPreference, onDone: (String?) -> Unit) {
    var text by remember { mutableStateOf(preference.value) }
    AlertDialog(
        onDismissRequest = { onDone(null) },
        title = { Text(preference.title) },
        text = { JamiInputText(value = text, onValueChange = { text = it }, singleLine = false) },
        confirmButton = { TextButton(onClick = { onDone(text) }) { Text(stringResource(Res.string.action_ok)) } },
        dismissButton = { TextButton(onClick = { onDone(null) }) { Text(stringResource(Res.string.action_cancel)) } },
    )
}

@Composable
private fun ChoicePreferenceDialog(preference: ExtensionPreference, onDone: (String?) -> Unit) {
    AlertDialog(
        onDismissRequest = { onDone(null) },
        title = { Text(preference.title) },
        text = {
            Column {
                preference.entryValues.forEachIndexed { index, value ->
                    Text(
                        text = preference.entries.getOrNull(index) ?: value,
                        style = JamiTheme.typography.bodyLarge,
                        color = if (value == preference.value) JamiTheme.colors.primary else JamiTheme.colors.onSurface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(role = Role.RadioButton) { onDone(value) }
                            .padding(vertical = JamiTheme.spacing.m),
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = { onDone(null) }) { Text(stringResource(Res.string.action_cancel)) } },
    )
}

/**
 * The chat's "Chat extensions" list: the chat handlers of the switched-on extensions, each on
 * or off for this conversation (the reference's `ExtensionHandlersListFragment`).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatExtensionsSheet(viewModel: ExtensionsViewModel, conversationId: String, onDismiss: () -> Unit) {
    val state by viewModel.state.collectAsState()
    LaunchedEffect(conversationId) { viewModel.loadChatHandlers(conversationId) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState()) {
        JamiSectionTitle(title = stringResource(Res.string.chat_extensions))
        if (state.chatHandlers.isEmpty()) {
            Text(
                text = stringResource(Res.string.chat_extensions_empty),
                style = JamiTheme.typography.bodyMedium,
                color = JamiTheme.colors.onSurfaceVariant,
                modifier = Modifier.padding(JamiTheme.spacing.l),
            )
        }
        for (handler in state.chatHandlers) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = JamiTheme.spacing.l, vertical = JamiTheme.spacing.s),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(JamiTheme.spacing.m),
            ) {
                ExtensionIcon(handler.iconPath, size = 32)
                Text(handler.name, style = JamiTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                Switch(
                    checked = handler.active,
                    onCheckedChange = { viewModel.setChatHandler(conversationId, handler, it) },
                    modifier = Modifier.semantics { contentDescription = handler.name },
                )
            }
        }
        Spacer(Modifier.height(JamiTheme.spacing.xl))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExtensionsTopBar(title: String, onBack: () -> Unit) {
    TopAppBar(
        title = { Text(title, style = JamiTheme.typography.titleMedium) },
        navigationIcon = {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(Res.string.content_desc_back))
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = JamiTheme.colors.surface,
            titleContentColor = JamiTheme.colors.onSurface,
        ),
    )
}

/** The extension's PNG icon, or a generic one; decorative, the name is always next to it. */
@Composable
private fun ExtensionIcon(path: String?, size: Int) {
    var bitmap by remember(path) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(path) {
        bitmap = path?.let { withContext(Dispatchers.Default) { FileUtils.readBytes(it)?.toImageBitmap() } }
    }
    val image = bitmap
    if (image != null) {
        Image(bitmap = image, contentDescription = null, modifier = Modifier.size(size.dp))
    } else {
        Icon(Icons.Default.Extension, contentDescription = null, modifier = Modifier.size(size.dp), tint = JamiTheme.colors.primary)
    }
}

@Composable
private fun ExtensionEventsEffect(viewModel: ExtensionsViewModel, snackbar: SnackbarHostState) {
    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            snackbar.showSnackbar(
                when (event) {
                    is ExtensionsEvent.Loaded -> getString(Res.string.load_success, event.name)
                    is ExtensionsEvent.Unloaded -> getString(Res.string.unload_success, event.name)
                    is ExtensionsEvent.LoadFailed -> getString(Res.string.unable_to_load, event.name)
                    ExtensionsEvent.PreferencesReset -> getString(Res.string.extension_reset_preferences_summary)
                }
            )
        }
    }
}
