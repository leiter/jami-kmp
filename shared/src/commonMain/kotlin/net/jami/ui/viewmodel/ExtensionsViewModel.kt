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
package net.jami.ui.viewmodel

import androidx.lifecycle.ViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import net.jami.services.AccountService
import net.jami.services.ChatHandlerInfo
import net.jami.services.ExtensionInfo
import net.jami.services.ExtensionPreference
import net.jami.services.ExtensionsService

data class ExtensionsState(
    /** False on platforms without extensions: the settings entry and chat item stay hidden. */
    val supported: Boolean = false,
    val enabled: Boolean = false,
    val extensions: List<ExtensionInfo> = emptyList(),
    val loading: Boolean = true,
    /** The extension whose page is open, with its preferences. */
    val selected: ExtensionInfo? = null,
    val globalPreferences: List<ExtensionPreference> = emptyList(),
    val accountPreferences: List<ExtensionPreference> = emptyList(),
    /** The account the account preferences belong to (the current one). */
    val accountId: String = "",
    /** Chat handlers for the conversation of the open chat sheet. */
    val chatHandlers: List<ChatHandlerInfo> = emptyList(),
)

/** One-shot results for a snackbar, as the reference's toasts. */
sealed class ExtensionsEvent {
    data class Loaded(val name: String) : ExtensionsEvent()
    data class Unloaded(val name: String) : ExtensionsEvent()
    data class LoadFailed(val name: String) : ExtensionsEvent()
    data object PreferencesReset : ExtensionsEvent()
}

/**
 * The extension screens: the switch and list (reference `ExtensionsListSettingsFragment`), one
 * extension's page with its general and account preferences (`ExtensionSettingsFragment`), and
 * the chat handlers of a conversation (`ExtensionHandlersListFragment`).
 */
class ExtensionsViewModel(
    private val extensions: ExtensionsService,
    private val accountService: AccountService,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) : ViewModel() {
    private val scope = scope

    private val _state = MutableStateFlow(ExtensionsState(supported = extensions.isSupported))
    val state: StateFlow<ExtensionsState> = _state.asStateFlow()

    private val _events = Channel<ExtensionsEvent>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    init {
        refresh()
    }

    fun refresh() {
        if (!extensions.isSupported) {
            _state.update { it.copy(loading = false) }
            return
        }
        scope.launch {
            extensions.refresh()
            _state.update {
                it.copy(
                    enabled = extensions.enabled.value,
                    extensions = extensions.extensions.value,
                    loading = false,
                    selected = it.selected?.let { open -> extensions.extensions.value.find { e -> e.rootPath == open.rootPath } },
                )
            }
        }
    }

    fun setEnabled(on: Boolean) {
        scope.launch {
            extensions.setEnabled(on)
            _state.update { it.copy(enabled = extensions.enabled.value, extensions = extensions.extensions.value) }
        }
    }

    fun setLoaded(extension: ExtensionInfo, on: Boolean) {
        scope.launch {
            val ok = extensions.setLoaded(extension.rootPath, on)
            _state.update {
                it.copy(
                    extensions = extensions.extensions.value,
                    selected = it.selected?.let { open -> extensions.extensions.value.find { e -> e.rootPath == open.rootPath } },
                )
            }
            _events.send(
                when {
                    !on -> ExtensionsEvent.Unloaded(extension.name)
                    ok -> ExtensionsEvent.Loaded(extension.name)
                    else -> ExtensionsEvent.LoadFailed(extension.name)
                }
            )
        }
    }

    /** Opens one extension's page: its general preferences and the current account's. */
    fun open(rootPath: String) {
        scope.launch {
            if (extensions.extensions.value.none { it.rootPath == rootPath }) extensions.refresh()
            val extension = extensions.extensions.value.find { it.rootPath == rootPath } ?: return@launch
            val accountId = accountService.currentAccount.value?.accountId ?: ""
            _state.update {
                it.copy(
                    selected = extension,
                    accountId = accountId,
                    globalPreferences = extensions.preferences(rootPath, ""),
                    accountPreferences = if (accountId.isEmpty()) emptyList() else extensions.preferences(rootPath, accountId),
                )
            }
        }
    }

    /** Sets a preference of the open extension; [forAccount] picks the account's over the general one. */
    fun setPreference(forAccount: Boolean, key: String, value: String) {
        val extension = _state.value.selected ?: return
        val accountId = if (forAccount) _state.value.accountId else ""
        scope.launch {
            extensions.setPreference(extension.rootPath, accountId, key, value)
            reloadPreferences(extension.rootPath)
        }
    }

    fun resetPreferences(forAccount: Boolean) {
        val extension = _state.value.selected ?: return
        val accountId = if (forAccount) _state.value.accountId else ""
        scope.launch {
            extensions.resetPreferences(extension.rootPath, accountId)
            reloadPreferences(extension.rootPath)
            _events.send(ExtensionsEvent.PreferencesReset)
        }
    }

    private suspend fun reloadPreferences(rootPath: String) {
        val accountId = _state.value.accountId
        _state.update {
            it.copy(
                globalPreferences = extensions.preferences(rootPath, ""),
                accountPreferences = if (accountId.isEmpty()) emptyList() else extensions.preferences(rootPath, accountId),
            )
        }
    }

    /** Loads the chat handlers for a conversation of the current account. */
    fun loadChatHandlers(conversationId: String) {
        scope.launch {
            val accountId = accountService.currentAccount.value?.accountId ?: return@launch
            _state.update { it.copy(accountId = accountId, chatHandlers = extensions.chatHandlers(accountId, conversationId)) }
        }
    }

    fun setChatHandler(conversationId: String, handler: ChatHandlerInfo, on: Boolean) {
        val accountId = _state.value.accountId.ifEmpty { accountService.currentAccount.value?.accountId ?: return }
        scope.launch {
            extensions.setChatHandler(accountId, conversationId, handler.handlerId, on)
            _state.update { it.copy(chatHandlers = extensions.chatHandlers(accountId, conversationId)) }
        }
    }

    override fun onCleared() {
        super.onCleared()
        scope.cancel()
    }
}
