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
package net.jami.services

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import net.jami.model.Account
import net.jami.model.AccountConfig
import net.jami.model.AccountCredentials
import net.jami.model.ConfigKey
import net.jami.model.Contact
import net.jami.model.ContactLocation
import net.jami.model.ContactLocationEntry
import net.jami.model.Conversation
import net.jami.model.ConversationPermission
import net.jami.model.Interaction
import net.jami.model.MemberRole
import net.jami.model.SwarmMessage
import net.jami.model.TrustRequest
import net.jami.model.Uri
import net.jami.services.expect.HardwareService
import net.jami.utils.Log

/**
 * Service for managing Jami accounts.
 *
 * Ported from: jami-client-android/jami-android/libjamiclient/src/main/kotlin/net/jami/services/AccountService.kt
 *
 * Key changes from original:
 * - RxJava Observable/Subject → Kotlin Flow/StateFlow
 * - Dagger injection → Koin or constructor injection
 * - Synchronous daemon calls remain, but callbacks use Flow
 */
class AccountService(
    private val daemonBridge: DaemonBridgeApi,
    private val hardwareService: HardwareService,
    private val deviceRuntimeService: DeviceRuntimeService,
    private val scope: CoroutineScope
) {
    // ==================== State Flows ====================

    private val _accounts = MutableStateFlow<List<Account>>(emptyList())

    /**
     * True from the moment the user removes their last account until an account exists again.
     * Lets [net.jami.ui.viewmodel.AppViewModel] tell that empty list from a transient one.
     */
    @kotlin.concurrent.Volatile
    var lastAccountRemovedByUser: Boolean = false
        private set

    fun clearLastAccountRemoved() {
        lastAccountRemovedByUser = false
    }
    val accounts: StateFlow<List<Account>> = _accounts.asStateFlow()

    private val _currentAccount = MutableStateFlow<Account?>(null)
    val currentAccount: StateFlow<Account?> = _currentAccount.asStateFlow()

    private val _accountEvents = MutableSharedFlow<AccountEvent>()

    /**
     * A collector that attaches after an account has already reached its current registration
     * state would otherwise miss that transition forever: [_accountEvents] has no replay, and
     * the daemon can carry an already-provisioned account through `UNREGISTERED`→`TRYING`→
     * `REGISTERED` within milliseconds of daemon startup — often before any UI/service
     * subscriber has attached (confirmed via harness hardware testing, 2026-08-17, restoring a
     * fixture with an existing account: the daemon logged a full registration burst inside the
     * same ~300ms as daemon init, well before `HarnessAgent`'s listener launched, and the
     * transition was silently lost).
     *
     * On subscription, replay each known account's **current** registration state (read from
     * [_accounts], which [onRegistrationStateChanged] always updates synchronously before
     * emitting) as a synthetic [AccountEvent.RegistrationStateChanged] — closing that race for
     * every collector, harness or real UI. Deliberately narrow: only this one state-representable
     * event type is backfilled, not the whole event stream — replaying one-shot events (contact
     * requests, name-registration results, …) to a late subscriber would be actively wrong.
     */
    val accountEvents: Flow<AccountEvent> = _accountEvents.asSharedFlow()
        .onSubscription {
            for (account in _accounts.value) {
                val state = account.volatileDetails[ConfigKey.ACCOUNT_REGISTRATION_STATUS.key]
                if (!state.isNullOrEmpty()) {
                    emit(
                        AccountEvent.RegistrationStateChanged(
                            account.accountId,
                            state,
                            account.volatileDetails[ConfigKey.ACCOUNT_REGISTRATION_STATE_CODE.key]?.toIntOrNull() ?: 0,
                            account.volatileDetails[ConfigKey.ACCOUNT_REGISTRATION_STATE_DESC.key] ?: "",
                        )
                    )
                }
            }
        }

    private val _incomingMessages = MutableSharedFlow<IncomingMessage>()
    val incomingMessages: SharedFlow<IncomingMessage> = _incomingMessages.asSharedFlow()

    private val _locationUpdates = MutableSharedFlow<LocationUpdate>()
    val locationUpdates: SharedFlow<LocationUpdate> = _locationUpdates.asSharedFlow()

    // Contact location tracking per account
    private val contactLocations = mutableMapOf<String, MutableMap<String, ContactLocationState>>()

    // Structured RegisteredName results for findRegistrationByName / findRegistrationByAddress
    private val _registeredNames = MutableSharedFlow<RegisteredName>(extraBufferCapacity = 64)

    // Task ID -> deferred for loadSwarmUntil results
    private val loadingTasks = mutableMapOf<Long, CompletableDeferred<List<SwarmMessage>>>()

    // Task ID -> SharedFlow for searchConversation streaming results
    // A Channel, not a SharedFlow, for two reasons the Files tab turned up. A SharedFlow drops
    // whatever it emits before anyone subscribes, and the daemon call that starts a search has to
    // happen before the returned flow can be collected (the task id it returns is the key), so
    // early batches raced the collector. And a SharedFlow cannot complete, so a collector waited
    // for an end that never came — the reference completes its own subject here. A channel
    // buffers from the moment it exists and carries a terminator (null).
    private val conversationSearches = mutableMapOf<Long, Channel<ConversationSearchResult?>>()

    private val accountsMap = mutableMapOf<String, Account>()

    /**
     * One lane for every daemon callback that changes account state ([accountsMap] and each
     * account's details / volatileDetails / devices maps). Those are plain HashMaps, and the
     * callbacks used to run side by side on the shared pool: at startup the daemon fires the
     * registration-state and volatile-details callbacks within microseconds, and two putAll
     * calls growing the same map aborted TestFlight build 61 with Kotlin/Native's "Have object
     * hashCodes changed?" (AccountService.onVolatileAccountDetailsChanged, 2026-12-17).
     * Run on the scope's own dispatcher so tests on a test dispatcher stay deterministic.
     */
    private val accountStateLane: CoroutineDispatcher =
        (scope.coroutineContext[CoroutineDispatcher] ?: Dispatchers.Default).let { base ->
            runCatching { base.limitedParallelism(1) }.getOrElse { base }
        }

    /** Launch [block] on [accountStateLane], so account-state changes run one at a time. */
    private fun launchAccountUpdate(block: suspend CoroutineScope.() -> Unit) =
        scope.launch(accountStateLane, block = block)

    // Set to true after the daemon fires accountsChanged at least once.
    // AppViewModel waits for this before deciding whether to show onboarding or main.
    private val _daemonAccountsReady = MutableStateFlow(false)
    val daemonAccountsReady: StateFlow<Boolean> = _daemonAccountsReady.asStateFlow()

    // Account ids explicitly deactivated via setAccountActive(id, false), tracked synchronously so
    // it stays authoritative regardless of coroutine ordering or a stale isActive read. A future
    // background proxy-deactivation/restore path must consult this before reactivating an account,
    // so a battery-saving deactivation cannot resurrect one the user turned off on purpose.
    // In-memory only — the in-process daemon resets every account to active on (re)load, so
    // persisting ids would only produce stale state. Ported from libjamiclient AccountService.kt.
    private val explicitlyDeactivatedAccounts = mutableSetOf<String>()

    init {
        // Subscribe to connectivity changes - activate/deactivate accounts for DHT sync.
        // Everything this collector reaches must be declared *above* this block:
        // connectivityState is a StateFlow, so it emits its current value as soon as the
        // collector attaches, and Kotlin runs property initialisers and init blocks in
        // declaration order. explicitlyDeactivatedAccounts used to be declared 300 lines below
        // and was therefore still null when setAccountsActive() cleared it, which surfaced as
        // an intermittent NullPointerException in CallServiceTest. Only an eager dispatcher
        // makes it reliable enough to see, which is why it looked like a flaky test.
        scope.launch {
            hardwareService.connectivityState.collect { isConnected ->
                Log.d(TAG, "Network connectivity changed: $isConnected")
                setAccountsActive(isConnected)
            }
        }
    }

    // ==================== Account Queries ====================

    /**
     * Check if there's at least one SIP account.
     */
    fun hasSipAccount(): Boolean = accountsMap.values.any { it.isSip }

    /**
     * Check if there's at least one Jami account.
     */
    fun hasJamiAccount(): Boolean = accountsMap.values.any { it.isJami }

    /**
     * Get an account by ID.
     */
    fun getAccount(accountId: String): Account? = accountsMap[accountId]

    /**
     * Get a new unique account name with the given prefix.
     * The prefix can contain %s or %d which will be replaced with a number.
     */
    fun getNewAccountName(prefix: String): String {
        val base = FORMAT_SPECIFIER.replace(prefix, "").trim()
        if (accountsMap.values.none { it.alias == base }) return base

        // The substitution is not allowed to be the only thing standing between this and an
        // endless loop. A prefix carrying no specifier -- `createJamiAccount` passes the literal
        // "Jami" -- comes back from `replace` unchanged, so the candidate never moved, the name
        // stayed taken, and this span forever at 212% CPU, recompiling a Regex each turn
        // (A9, traced on a Pixel 2 on 2027-01-01). So the number is appended when substituting
        // did not place it, and the search is bounded either way.
        for (num in 2..MAX_ACCOUNT_NAME_ATTEMPTS) {
            val substituted = FORMAT_SPECIFIER.replace(prefix, num.toString()).trim()
            val candidate = if (substituted == base) "$base $num" else substituted
            if (accountsMap.values.none { it.alias == candidate }) return candidate
        }
        // Unreachable short of a thousand accounts sharing a name; still not a loop.
        return "$base ${MAX_ACCOUNT_NAME_ATTEMPTS + 1}"
    }

    // ==================== Account Loading ====================

    /**
     * Load all accounts from the daemon.
     */
    fun loadAccounts() {
        val accountIds = daemonBridge.getAccountList()
        Log.d(TAG, "loadAccounts: daemon returned ${accountIds.size} account(s): $accountIds")
        val loadedAccounts = accountIds.map { accountId ->
            val details = daemonBridge.getAccountDetails(accountId)
            val volatileDetails = daemonBridge.getVolatileAccountDetails(accountId)
            val credentials = daemonBridge.getCredentials(accountId)

            accountsMap[accountId]?.apply {
                this.details.putAll(details)
                this.volatileDetails.putAll(volatileDetails)
            } ?: Account(
                accountId = accountId,
                details = details.toMutableMap(),
                volatileDetails = volatileDetails.toMutableMap(),
                credentials = credentials.map { AccountCredentials.fromMap(it) }.toMutableList()
            )
        }

        accountsMap.clear()
        loadedAccounts.forEach { accountsMap[it.accountId] = it }
        _accounts.value = loadedAccounts

        // Verify DHT proxy and TURN are enabled for Jami accounts (critical for NAT traversal)
        for (account in loadedAccounts) {
            if (!account.isJami) continue
            var changed = false
            if (!account.isDhtProxyEnabled) {
                Log.w(TAG, "DHT proxy disabled for account ${account.accountId} - enabling it (required for sync)")
                account.isDhtProxyEnabled = true
                changed = true
            }
            val turnEnabled = account.details[ConfigKey.TURN_ENABLE.key]?.toBoolean() ?: false
            if (!turnEnabled) {
                Log.w(TAG, "TURN disabled for account ${account.accountId} - enabling it (required for cross-network calls)")
                account.details[ConfigKey.TURN_ENABLE.key] = "true"
                // Use Jami's public TURN server if none is configured
                if (account.details[ConfigKey.TURN_SERVER.key].isNullOrEmpty()) {
                    account.details[ConfigKey.TURN_SERVER.key] = "turn.jami.net"
                    account.details[ConfigKey.TURN_USERNAME.key] = "ring"
                    account.details[ConfigKey.TURN_PASSWORD.key] = "ring"
                }
                changed = true
            }
            if (changed) daemonBridge.setAccountDetails(account.accountId, account.details)
        }

        val current = _currentAccount.value
        when {
            // No current account yet — pick the first loaded one.
            current == null && loadedAccounts.isNotEmpty() ->
                _currentAccount.value = loadedAccounts.first()
            // Current account was removed (e.g. failed import rollback) — update to
            // the first remaining account, or null if the list is now empty.
            current != null && loadedAccounts.none { it.accountId == current.accountId } -> {
                Log.d(TAG, "loadAccounts: currentAccount ${current.accountId} no longer present, updating")
                _currentAccount.value = loadedAccounts.firstOrNull()
            }
        }
    }

    /**
     * Load accounts from daemon with initial connection state.
     */
    fun loadAccountsFromDaemon(isConnected: Boolean) {
        loadAccounts()
        Log.d(TAG, "loadAccountsFromDaemon: accounts=${_accounts.value.size}, signalling daemonAccountsReady")
        _daemonAccountsReady.value = true
        setAccountsActive(isConnected)
    }

    // ==================== Account Creation ====================

    /**
     * Delete the picker's copy of an imported account archive once the daemon no longer needs it.
     * The archive holds the account's private keys, so it must not linger in the app cache — but
     * the daemon reads and decrypts it asynchronously after addAccount(), so it is only deleted
     * once [accountId] has left INITIALIZING (archive loaded), or has been removed again (failed
     * import), or after [IMPORT_ARCHIVE_CLEANUP_TIMEOUT_MS]. Runs on the service scope so it
     * survives the import screen closing. Paths outside the app cache/temp dirs are never touched.
     */
    fun deleteImportArchiveWhenLoaded(accountId: String, archivePath: String) {
        if (!net.jami.utils.ScratchFiles.isScratch(archivePath, deviceRuntimeService)) return
        scope.launch {
            val alreadyLoaded = getAccount(accountId)?.registrationState?.let {
                it != Account.RegistrationState.INITIALIZING
            } == true
            if (!alreadyLoaded) {
                withTimeoutOrNull(IMPORT_ARCHIVE_CLEANUP_TIMEOUT_MS) {
                    accountEvents.first { event ->
                        (event is AccountEvent.RegistrationStateChanged &&
                            event.accountId == accountId && event.state != "INITIALIZING") ||
                            (event is AccountEvent.AccountsChanged && getAccount(accountId) == null)
                    }
                }
            }
            net.jami.utils.ScratchFiles.deleteIfScratch(archivePath, deviceRuntimeService)
        }
    }

    /**
     * Get the default template for an account type.
     */
    fun getAccountTemplate(accountType: String): Map<String, String> {
        return daemonBridge.getAccountTemplate(accountType)
    }

    /**
     * Create a new account with the given details.
     */
    fun addAccount(details: Map<String, String>): String {
        return daemonBridge.addAccount(details)
    }

    /**
     * Create a new Jami account.
     */
    /**
     * Create a new Jami account, matching the official jami-android-client flow:
     * start from the daemon's account template so all defaults are present,
     * then override specific keys.
     */
    fun createJamiAccount(
        displayName: String,
        username: String = "",
        password: String = "",
        pin: String? = null,
        archivePath: String? = null
    ): String {
        val details = daemonBridge.getAccountTemplate(AccountConfig.ACCOUNT_TYPE_JAMI).toMutableMap()
        details[ConfigKey.VIDEO_ENABLED.key] = "true"
        details[ConfigKey.ACCOUNT_DTMF_TYPE.key] = "sipinfo"
        details[ConfigKey.ACCOUNT_ALIAS.key] = displayName.ifEmpty { getNewAccountName("Jami") }
        details[ConfigKey.ACCOUNT_UPNP_ENABLE.key] = "true"
        // Enable DHT proxy for NAT traversal and cross-device sync
        details[ConfigKey.ACCOUNT_PROXY_ENABLED.key] = "true"
        // Enable TURN relay for cross-network calls (NAT traversal when UPnP fails)
        details[ConfigKey.TURN_ENABLE.key] = "true"
        if (details[ConfigKey.TURN_SERVER.key].isNullOrEmpty()) {
            details[ConfigKey.TURN_SERVER.key] = "turn.jami.net"
            details[ConfigKey.TURN_USERNAME.key] = "ring"
            details[ConfigKey.TURN_PASSWORD.key] = "ring"
        }
        if (username.isNotEmpty()) details[ConfigKey.ACCOUNT_REGISTERED_NAME.key] = username
        if (password.isNotEmpty()) details[ConfigKey.ACCOUNT_ARCHIVE_PASSWORD.key] = password
        pin?.let { details[ConfigKey.ACCOUNT_ARCHIVE_PIN.key] = it }
        archivePath?.let { details[ConfigKey.ACCOUNT_ARCHIVE_PATH.key] = it }
        return daemonBridge.addAccount(details)
    }

    /**
     * Create a new SIP account.
     */
    fun createSipAccount(
        alias: String,
        hostname: String,
        username: String,
        password: String
    ): String {
        val details = mutableMapOf(
            ConfigKey.ACCOUNT_TYPE.key to AccountConfig.ACCOUNT_TYPE_SIP,
            ConfigKey.ACCOUNT_ALIAS.key to alias,
            ConfigKey.ACCOUNT_HOSTNAME.key to hostname,
            ConfigKey.ACCOUNT_USERNAME.key to username,
            ConfigKey.ACCOUNT_PASSWORD.key to password
        )

        return daemonBridge.addAccount(details)
    }

    /**
     * Remove an account.
     *
     * Calls the daemon bridge synchronously, updates local state, then emits an
     * [AccountEvent.AccountRemoved] event so that [AppViewModel] can navigate to onboarding
     * when the last account is deleted — distinguishing a deliberate removal from a transient
     * daemon-driven empty account list.
     */
    fun removeAccount(accountId: String) {
        daemonBridge.removeAccount(accountId)
        accountsMap.remove(accountId)
        // Set before the empty list is published, so the AppViewModel collector that sees it
        // already knows the emptiness is the user's doing (not a transient daemon state).
        lastAccountRemovedByUser = accountsMap.isEmpty()
        _accounts.value = accountsMap.values.toList()

        if (_currentAccount.value?.accountId == accountId) {
            _currentAccount.value = _accounts.value.firstOrNull()
        }

        scope.launch {
            _accountEvents.emit(AccountEvent.AccountRemoved(accountId))
        }
    }

    // ==================== Account Settings ====================

    /**
     * Set the current active account.
     */
    fun setCurrentAccount(account: Account) {
        if (_accounts.value.isEmpty() || _accounts.value[0] === account) return

        // Reorder accounts list with selected account first
        val orderedAccountIds = mutableListOf(account.accountId)
        for (a in _accounts.value) {
            if (a.accountId != account.accountId) {
                orderedAccountIds.add(a.accountId)
            }
        }
        setAccountOrder(orderedAccountIds)
        _currentAccount.value = account
    }

    /**
     * Make the account with [accountId] the current one, by id rather than by instance.
     *
     * An account that has just been created is not in [accounts] yet — the list is rebuilt when
     * the daemon's account-added signal arrives — so the list is reloaded once before giving up.
     * Without this, everything that writes to "the current account" (profile setup, first of
     * all) keeps writing to the account that was selected before.
     *
     * @return true when the account was found and is now current.
     */
    fun setCurrentAccountById(accountId: String): Boolean {
        val account = getAccount(accountId) ?: run {
            loadAccounts()
            getAccount(accountId)
        }
        if (account == null) {
            Log.w(TAG, "setCurrentAccountById: no account $accountId after reload")
            return false
        }
        setCurrentAccount(account)
        _currentAccount.value = account
        return true
    }

    /**
     * Set the order of accounts.
     */
    fun setAccountOrder(accountIds: List<String>) {
        val order = accountIds.joinToString("/")
        daemonBridge.setAccountsOrder(order)
    }

    /**
     * Enable or disable an account (registration).
     */
    fun setAccountEnabled(accountId: String, enabled: Boolean) {
        daemonBridge.sendRegister(accountId, enabled)
    }

    private val _daemonDiagnostics = MutableStateFlow(DaemonDiagnostics())

    /**
     * Daemon-reported diagnostics collected from signals that otherwise only reach the log
     * (error alerts, STUN failures, hardware codec state, the daemon's own log lines).
     * Surfaced by the debug screen.
     */
    val daemonDiagnostics: StateFlow<DaemonDiagnostics> = _daemonDiagnostics.asStateFlow()

    /** Account ids the user has explicitly deactivated via [setAccountActive]. */
    val deactivatedAccounts: Set<String> get() = explicitlyDeactivatedAccounts.toSet()

    /**
     * Activate or deactivate an account.
     */
    fun setAccountActive(accountId: String, active: Boolean) {
        // Record the explicit intent before the (possibly async) daemon call.
        if (active) explicitlyDeactivatedAccounts.remove(accountId)
        else explicitlyDeactivatedAccounts.add(accountId)
        daemonBridge.setAccountActive(accountId, active)
    }

    /**
     * Activate or deactivate all accounts.
     *
     * Proxy-enabled accounts are kept active regardless of [active] — they rely on the proxy for
     * connectivity. A bulk reactivation (network restored, foreground return) is treated as an
     * explicit "everything on" and clears the per-account deactivation markers; a bulk
     * deactivation marks every non-proxy account so a later background restore can tell these
     * apart from user-driven ones.
     */
    /**
     * Daemon-level error alert (libjami Alert codes, e.g. no network, codec failure).
     * Mirrors the reference client, which logs it without surfacing a dialog.
     */
    internal fun onErrorAlert(alert: Int) {
        Log.w(TAG, "daemon errorAlert: $alert")
        _daemonDiagnostics.update { it.copy(lastErrorAlert = alert) }
    }

    /** An audio device volume was changed daemon-side. */
    internal fun onVolumeChanged(device: String, value: Int) {
        Log.d(TAG, "volumeChanged: $device = $value")
    }

    /**
     * STUN resolution failed for this account: NAT traversal falls back to TURN/relay, so calls
     * may still work but connect more slowly.
     */
    internal fun onStunStatusFailure(accountId: String) {
        Log.w(TAG, "stun status failure: $accountId")
        _daemonDiagnostics.update { it.copy(lastStunFailureAccountId = accountId) }
    }

    /** The daemon's call-history store changed. jami-kmp keeps history in SQLDelight. */
    internal fun onHistoryChanged() {
        Log.d(TAG, "daemon historyChanged")
    }

    /** Hardware video decoding was enabled/disabled by the daemon. */
    internal fun onHardwareDecodingChanged(enabled: Boolean) {
        Log.d(TAG, "hardware decoding ${if (enabled) "enabled" else "disabled"}")
        _daemonDiagnostics.update { it.copy(hardwareDecoding = enabled) }
    }

    /** Hardware video encoding was enabled/disabled by the daemon. */
    internal fun onHardwareEncodingChanged(enabled: Boolean) {
        Log.d(TAG, "hardware encoding ${if (enabled) "enabled" else "disabled"}")
        _daemonDiagnostics.update { it.copy(hardwareEncoding = enabled) }
    }

    /** Forgets the daemon log lines kept for the debug screen ("Clear logs"). */
    fun clearRecentDaemonLog() {
        _daemonDiagnostics.update { it.copy(recentDaemonLog = emptyList()) }
    }

    /** A log line emitted by libjami itself — routed into the app log so bug reports carry it. */
    internal fun onDaemonLogMessage(message: String) {
        Log.d(TAG, "[daemon] $message")
        _daemonDiagnostics.update { current ->
            val lines = current.recentDaemonLog + message
            current.copy(
                recentDaemonLog = if (lines.size > DAEMON_LOG_LINES) lines.takeLast(DAEMON_LOG_LINES)
                                  else lines
            )
        }
    }

    /**
     * Ask the daemon to dump its internal state (connections, channels, sockets). The dump lands
     * in the daemon's own log, which reaches [daemonDiagnostics]'s `recentDaemonLog` through the
     * messageSend signal, as well as the platform log.
     */
    fun monitorDaemon(continuous: Boolean = false) {
        daemonBridge.monitor(continuous)
    }

    /** Active peer connections for an account, optionally narrowed to one conversation. */
    fun getConnectionList(accountId: String, conversationId: String = ""): List<Map<String, String>> =
        daemonBridge.getConnectionList(accountId, conversationId)

    /** Call-history retention in days; 0 keeps everything. */
    fun getHistoryLimit(): Int = daemonBridge.getHistoryLimit()

    fun setHistoryLimit(days: Int) {
        daemonBridge.setHistoryLimit(days)
    }

    /** Outgoing-call ringing timeout in seconds. */
    fun getRingingTimeout(): Int = daemonBridge.getRingingTimeout()

    fun setRingingTimeout(seconds: Int) {
        daemonBridge.setRingingTimeout(seconds)
    }

    fun setAccountsActive(active: Boolean) {
        if (active) {
            explicitlyDeactivatedAccounts.clear()
        } else {
            for (account in accountsMap.values) {
                if (!account.isDhtProxyEnabled) explicitlyDeactivatedAccounts.add(account.accountId)
            }
        }
        for (account in accountsMap.values) {
            daemonBridge.setAccountActive(account.accountId, active || account.isDhtProxyEnabled)
        }
    }

    /**
     * Update account details.
     */
    fun setAccountDetails(accountId: String, details: Map<String, String>) {
        daemonBridge.setAccountDetails(accountId, details)
        accountsMap[accountId]?.details?.putAll(details)
    }

    /**
     * Enable or disable video for all accounts.
     */
    fun setAccountsVideoEnabled(isEnabled: Boolean) {
        for (account in accountsMap.values) {
            account.details[ConfigKey.VIDEO_ENABLED.key] = isEnabled.toString()
        }
    }

    // ==================== Credentials ====================

    /**
     * Get credentials for an account.
     */
    fun getCredentials(accountId: String): List<Map<String, String>> {
        return daemonBridge.getCredentials(accountId)
    }

    /**
     * Set credentials for an account.
     */
    fun setCredentials(accountId: String, credentials: List<Map<String, String>>) {
        daemonBridge.setCredentials(accountId, credentials)
    }

    // ==================== Device Management ====================

    /**
     * Get known devices for an account.
     */
    fun getKnownRingDevices(accountId: String): Map<String, String> {
        return daemonBridge.getKnownRingDevices(accountId)
    }

    /**
     * Revoke a device.
     */
    fun revokeDevice(accountId: String, deviceId: String, scheme: String, password: String) {
        daemonBridge.revokeDevice(accountId, deviceId, scheme, password)
    }

    /**
     * Initiate linking a new device using its device-request URI.
     * Progress is reported via [AccountEvent.AddDeviceStateChanged].
     */
    fun addDevice(accountId: String, uri: String): Long =
        daemonBridge.addDevice(accountId, uri)

    /**
     * Confirm the peer identity during the export-side add-device handshake.
     * Call this when the user taps "Yes, this is the correct device".
     */
    fun confirmAddDevice(accountId: String, opId: Long) {
        daemonBridge.confirmAddDevice(accountId, opId)
    }

    /**
     * Cancel an in-progress add-device operation (export side).
     */
    fun cancelAddDevice(accountId: String, opId: Long) {
        daemonBridge.cancelAddDevice(accountId, opId)
    }

    /**
     * Provide authentication (password) to unlock the account being imported on this device.
     * Pass an empty string when no password is required.
     */
    fun provideAccountAuthentication(accountId: String, password: String) {
        val scheme = if (password.isEmpty()) "" else "password"
        daemonBridge.provideAccountAuthentication(accountId, password, scheme)
    }

    /**
     * Rename a device.
     */
    fun renameDevice(accountId: String, newName: String) {
        val details = daemonBridge.getAccountDetails(accountId).toMutableMap()
        details[ConfigKey.ACCOUNT_DEVICE_NAME.key] = newName
        daemonBridge.setAccountDetails(accountId, details)
        accountsMap[accountId]?.details?.set(ConfigKey.ACCOUNT_DEVICE_NAME.key, newName)
    }

    // ==================== Profile ====================

    /**
     * Update account profile with display name and avatar.
     * @param flag 0 = path, 1 = base64, 2 = clear avatar
     */
    fun updateProfile(accountId: String, displayName: String, avatar: String = "", fileType: String = "", flag: Int = 0) {
        daemonBridge.updateProfile(accountId, displayName, avatar, fileType, botOwner = "", flag)
    }

    /**
     * Suspends until the daemon has finished initializing [accountId]: it has reported a
     * registration state other than `INITIALIZING`. Returns false on timeout.
     *
     * A freshly created account is unusable for some calls until then. libjami's
     * `JamiAccount::updateProfile` dereferences `accountManager_->getInfo()` unchecked, and that
     * is null until initialization (key generation) completes — so onboarding's profile save,
     * issued seconds after `addAccount`, crashed the app with SIGSEGV whenever it won that race
     * (2 of ~8 two-simulator onboardings on 2026-11-14).
     *
     * Reads the raw status, not [Account.registrationState]: an absent status parses as
     * UNREGISTERED, which would look initialized before the daemon has said anything.
     */
    suspend fun awaitInitialized(accountId: String, timeoutMs: Long = 60_000): Boolean {
        fun initialized(): Boolean {
            val status = accountsMap[accountId]?.volatileDetails?.get(ConfigKey.ACCOUNT_REGISTRATION_STATUS.key)
            return !status.isNullOrEmpty() && status != "INITIALIZING"
        }
        if (initialized()) return true
        return withTimeoutOrNull(timeoutMs) {
            // accountEvents replays each account's current state on subscription, so a
            // transition between the check above and this collect is not missed.
            accountEvents.first { it is AccountEvent.RegistrationStateChanged && it.accountId == accountId && initialized() }
            true
        } ?: false
    }

    // ==================== Export/Import ====================

    /**
     * Export account to file.
     */
    fun exportToFile(accountId: String, path: String, scheme: String, password: String): Boolean {
        return daemonBridge.exportToFile(accountId, path, scheme, password)
    }

    /**
     * Change account password.
     */
    fun changeAccountPassword(accountId: String, oldPassword: String, newPassword: String): Boolean {
        return daemonBridge.changeAccountPassword(accountId, oldPassword, newPassword)
    }

    // ==================== Name Service ====================

    /**
     * Register a username on the name server (fire-and-forget).
     * Result arrives via [onNameRegistrationEnded] callback → [AccountEvent.NameRegistrationEnded].
     */
    fun registerName(accountId: String, name: String, scheme: String = "", password: String = "") {
        accountsMap[accountId]?.let { account ->
            if (account.registeringUsername) return
            account.registeringUsername = true
        }
        daemonBridge.registerName(accountId, name, scheme, password)
    }

    /**
     * Look up a registered name (low-level, fire-and-forget).
     * Prefer [findRegistrationByName] for an awaitable result.
     */
    fun lookupName(accountId: String, name: String): Boolean {
        Log.d(TAG, "lookupName: accountId='$accountId' name='$name'")
        return daemonBridge.lookupName(accountId, "", name)
    }

    /**
     * Look up an address on the name server (low-level, fire-and-forget).
     * Prefer [findRegistrationByAddress] for an awaitable result.
     */
    fun lookupAddress(accountId: String, address: String): Boolean {
        return daemonBridge.lookupAddress(accountId, "", address)
    }

    /**
     * Look up a username and suspend until the daemon responds.
     * Mirrors Android's AccountService.findRegistrationByName().
     */
    suspend fun findRegistrationByName(accountId: String, nameserver: String, name: String): RegisteredName {
        if (name.isEmpty()) return RegisteredName(accountId, name, name)
        return _registeredNames
            .onSubscription { daemonBridge.lookupName(accountId, nameserver, name) }
            .filter { (accountId.isEmpty() || it.accountId == accountId) && it.query == name }
            .first()
    }

    /**
     * Look up an address and suspend until the daemon responds.
     * Mirrors Android's AccountService.findRegistrationByAddress().
     */
    suspend fun findRegistrationByAddress(accountId: String, nameserver: String, address: String): RegisteredName {
        require(address.isNotEmpty()) { "Address cannot be empty" }
        return _registeredNames
            .onSubscription { daemonBridge.lookupAddress(accountId, nameserver, address) }
            .filter { (accountId.isEmpty() || it.accountId == accountId) && it.query == address }
            .first()
    }

    /**
     * Search for users.
     */
    fun searchUser(accountId: String, query: String): Boolean {
        return daemonBridge.searchUser(accountId, query)
    }

    // ==================== Conversation History ====================

    /**
     * Load more messages from a swarm conversation.
     *
     * Suspends until the daemon callback ([onSwarmLoaded]) resolves the in-flight deferred.
     * Concurrent callers receive the same deferred (deduplication).
     */
    suspend fun loadMore(conversation: Conversation, count: Int = 32): Conversation {
        if (conversation.mode == Conversation.Mode.Syncing ||
            conversation.mode == Conversation.Mode.Request
        ) return conversation

        val deferred = conversation.loadingMutex.withLock { conversation.startLoading() }
        if (!deferred.isCompleted) {
            // Explicitly pass the ID of the oldest message we've loaded to get the next batch.
            val oldestId = conversation.getOldestMessageId() ?: ""
            Log.d(TAG, "loadMore: requesting $count older than '$oldestId'")
            daemonBridge.loadConversation(
                conversation.accountId,
                conversation.uri.rawRingId,
                oldestId,
                count
            )
        }

        // Bounded, because this deferred has exactly one completion path — resolveSwarmLoaded,
        // and only when the callback's conversationId still resolves to a cached swarm. A
        // callback that never arrives, or that arrives after the account was switched or the
        // conversation dropped from the cache, used to leave this awaiting forever, which the
        // chat screen showed as a loading spinner that never stopped. Returning the conversation
        // unchanged instead reports "no new page", and the caller's `hasMoreHistory` stays true,
        // so scrolling up again retries.
        val loaded = withTimeoutOrNull(LOAD_HISTORY_TIMEOUT_MS) { deferred.await() }
        if (loaded != null) return loaded

        Log.w(
            TAG,
            "loadMore: no conversationLoaded within ${LOAD_HISTORY_TIMEOUT_MS}ms for " +
                "${conversation.uri.rawRingId}; abandoning this page"
        )
        conversation.loadingMutex.withLock { conversation.abandonLoading(deferred) }
        return conversation
    }

    /**
     * Load messages between two message IDs (inclusive).
     * Suspends until the daemon callback resolves.
     */
    suspend fun loadUntil(
        conversation: Conversation,
        from: String = "",
        until: String = ""
    ): List<SwarmMessage> {
        if (conversation.mode == Conversation.Mode.Syncing ||
            conversation.mode == Conversation.Mode.Request
        ) return emptyList()

        val deferred = CompletableDeferred<List<SwarmMessage>>()
        val taskId = daemonBridge.loadSwarmUntil(
            conversation.accountId,
            conversation.uri.rawRingId,
            from,
            until
        )
        loadingTasks[taskId] = deferred
        return deferred.await()
    }

    /**
     * Search within a conversation.
     * Returns a [Flow] that emits batches of results and completes when the search is done.
     */
    fun searchConversation(
        accountId: String,
        conversationUri: Uri,
        query: String,
        author: String = "",
        type: String = "",
        lastId: String = "",
        after: Long = 0,
        before: Long = 0,
        maxResult: Long = 0
    ): Flow<ConversationSearchResult> {
        val channel = Channel<ConversationSearchResult?>(capacity = Channel.UNLIMITED)
        val taskId = daemonBridge.searchConversation(
            accountId, conversationUri.rawRingId, author, lastId, query, type, after, before, maxResult, 0
        )
        conversationSearches[taskId] = channel
        return flow {
            try {
                for (batch in channel) {
                    if (batch == null) break   // the daemon says the search is done
                    emit(batch)
                }
            } finally {
                // Also removed by the terminator in onMessagesFound; a collector that gives up
                // early (the screen closed) has to clean up after itself too.
                conversationSearches.remove(taskId)
            }
        }
    }

    /**
     * Resolve swarm history loading tasks and update pagination cursor.
     * Should be called AFTER messages have been added to the model.
     */
    /**
     * Resolve swarm history loading tasks.
     * Should be called AFTER messages have been added to the model.
     */
    internal fun resolveSwarmLoaded(id: Long, accountId: String, conversationId: String, messages: List<SwarmMessage>) {
        val task = loadingTasks.remove(id)
        val conversation = getAccount(accountId)?.getSwarm(conversationId)
        if (conversation != null) {
            // Update the session cursor for pagination to the oldest message currently in history.
            conversation.lastElementLoaded = conversation.getOldestMessageId()
            conversation.stopLoading()?.complete(conversation)
        }
        task?.complete(messages)
        scope.launch {
            _accountEvents.emit(AccountEvent.SwarmLoaded(accountId, conversationId, messages))
        }
    }

    /**
     * Called when search results arrive from daemon.
     * Emits to the matching search Flow; completes the Flow when conversationId is empty.
     */
    internal fun onMessagesFound(id: Long, accountId: String, conversationId: String, messages: List<Map<String, String>>) {
        // An empty conversationId is the daemon's end-of-search marker, not a result.
        if (conversationId.isEmpty()) {
            conversationSearches.remove(id)?.trySend(null)
            return
        }
        if (messages.isNotEmpty()) {
            // trySend, not an emit from a coroutine: the channel is unbounded, so this cannot
            // suspend, and the batches keep the order the daemon sent them in.
            conversationSearches[id]?.trySend(ConversationSearchResult(messages))
        }
    }

    // ==================== Contact Operations ====================

    /**
     * Add a contact and invite them.
     *
     * The daemon's addContact only records the peer locally (and creates the 1:1 conversation);
     * the invitation itself goes out through sendTrustRequest, as in the official clients.
     * Without it the peer never hears of us. A contact who already accepted is not re-invited.
     */
    fun addContact(accountId: String, uri: String) {
        if (getAccount(accountId)?.isOwn(uri) == true) {
            Log.w(TAG, "addContact: refusing the account's own id")
            return
        }
        daemonBridge.addContact(accountId, uri)
        val peer = Uri.fromString(uri).rawRingId
        if (daemonBridge.getContactDetails(accountId, peer)["confirmed"] == "true") return
        daemonBridge.sendTrustRequest(accountId, peer, localProfilePayload(accountId))
    }

    /** Our profile vCard, sent with an invitation so the peer sees our name and photo. */
    private fun localProfilePayload(accountId: String): ByteArray {
        val dataPath = deviceRuntimeService.getDataPath()
        if (dataPath.isEmpty()) return ByteArray(0)
        val vcard = net.jami.utils.FileUtils.readBytes("$dataPath/$accountId/profile.vcf")
            ?: return ByteArray(0)
        // The daemon drops a payload this large anyway; the request must still go out.
        return if (vcard.size >= 64000) ByteArray(0) else vcard
    }

    /**
     * Remove a contact.
     */
    fun removeContact(accountId: String, uri: String, block: Boolean = false) {
        daemonBridge.removeContact(accountId, uri, block)
    }

    /**
     * Get contacts for an account.
     */
    fun getContacts(accountId: String): List<Map<String, String>> {
        return daemonBridge.getContacts(accountId)
    }

    /**
     * Subscribe to buddy presence.
     */
    fun subscribeBuddy(accountId: String, uri: String, subscribe: Boolean) {
        daemonBridge.subscribeBuddy(accountId, uri, subscribe)
    }

    // ==================== Trust Requests ====================

    /**
     * Get trust requests for an account.
     */
    fun getTrustRequests(accountId: String): List<Map<String, String>> {
        return daemonBridge.getTrustRequests(accountId)
    }

    /**
     * Accept a trust request.
     */
    fun acceptTrustRequest(accountId: String, from: Uri) {
        if (from.isSwarm) {
            daemonBridge.acceptConversationRequest(accountId, from.rawRingId)
        } else {
            daemonBridge.acceptTrustRequest(accountId, from.rawRingId)
        }
    }

    /**
     * Discard (refuse) a trust request.
     */
    fun discardTrustRequest(accountId: String, contactUri: Uri): Boolean {
        return if (contactUri.isSwarm) {
            daemonBridge.declineConversationRequest(accountId, contactUri.rawRingId)
            true
        } else {
            daemonBridge.discardTrustRequest(accountId, contactUri.rawRingId)
            true
        }
    }

    /**
     * Send a trust request.
     */
    fun sendTrustRequest(accountId: String, to: Uri, payload: ByteArray = ByteArray(0)) {
        if (getAccount(accountId)?.isOwn(to) == true) return
        daemonBridge.sendTrustRequest(accountId, to.rawRingId, payload)
    }

    // ==================== Conversation Operations ====================

    /**
     * Get conversation requests for an account.
     */
    fun getConversationRequests(accountId: String): List<Map<String, String>> {
        return daemonBridge.getConversationRequests(accountId)
    }

    /**
     * Start a new conversation.
     */
    fun startConversation(accountId: String): String {
        return daemonBridge.startConversation(accountId)
    }

    /**
     * Start a conversation with initial members.
     */
    fun startConversation(accountId: String, initialMembers: Collection<String>): String {
        val conversationId = daemonBridge.startConversation(accountId)
        for (member in initialMembers) {
            daemonBridge.addConversationMember(accountId, conversationId, member)
        }
        return conversationId
    }

    /**
     * Create a feed — an announcement space — and return its conversation id.
     *
     * Throws rather than returning a blank id, because every caller has to tell the user
     * something and a blank id is not a conversation. The reference does the same, as
     * `AccountService.startFeedConversation`.
     *
     * @throws IllegalArgumentException for a SIP account, which has no swarms at all.
     * @throws IllegalStateException when the daemon declines, or has no feed support — the
     *   desktop and Apple bridges are stubs that return a blank id (see [DaemonBridgeApi]).
     */
    /** Whether this platform's bridge can create a feed; see `DaemonBridgeApi`. */
    val supportsFeedCreation: Boolean get() = daemonBridge.supportsFeedCreation

    fun startFeedConversation(accountId: String): String {
        val account = getAccount(accountId)
            ?: throw IllegalStateException("startFeedConversation: unknown account $accountId")
        require(!account.isSip) { "Feeds require a Jami account" }
        val conversationId = daemonBridge.startFeedConversation(accountId)
        check(conversationId.isNotEmpty()) { "Daemon failed to create a feed for $accountId" }
        return conversationId
    }

    /**
     * Remove a conversation.
     */
    fun removeConversation(accountId: String, conversationUri: Uri) {
        daemonBridge.removeConversation(accountId, conversationUri.rawRingId)
    }

    /**
     * Send a message to a conversation.
     */
    fun sendConversationMessage(accountId: String, conversationUri: Uri, message: String, replyTo: String? = null, flag: Int = 0) {
        requireSendPermission(accountId, conversationUri, message, replyTo, flag)
        daemonBridge.sendMessage(accountId, conversationUri.rawRingId, message, replyTo ?: "", flag)
    }

    /**
     * The conversation [conversationUri] names, looked up the way a swarm actually indexes.
     *
     * [Account.getByUri] alone is not enough: [Account.newSwarm] only files a swarm under its
     * id, and [Account.conversationStarted] is what later puts it in the URI map — so between
     * those two a live swarm is invisible to `getByUri`, and a permission check that relied on
     * it would wave the operation through. The swarm id is tried first for that reason.
     */
    private fun resolveConversation(accountId: String, conversationUri: Uri): Conversation? {
        val account = getAccount(accountId) ?: return null
        return account.getSwarm(conversationUri.rawRingId) ?: account.getByUri(conversationUri)
    }

    /**
     * The last line of defence before a send reaches the daemon, mirroring the reference's
     * `sendConversationMessage`. The UI should already have hidden whatever is refused here, so
     * a throw from this marks a client bug rather than a user error.
     *
     * The daemon's message flags: 0 = new message, 1 = edit (or delete, when the text is empty),
     * 2 = reaction. An unknown conversation is left to the daemon to reject — this is a
     * permission check, not a validity check, and the reference's `checkNotNull` there turned a
     * stale screen into a crash.
     */
    private fun requireSendPermission(
        accountId: String, conversationUri: Uri, message: String, replyTo: String?, flag: Int,
    ) {
        val conversation = resolveConversation(accountId, conversationUri) ?: return
        when (flag) {
            0 -> conversation.requirePermission(
                if (replyTo.isNullOrEmpty()) ConversationPermission.Text
                else ConversationPermission.TextReply
            )
            1 -> {
                val targetType = replyTo?.let(conversation::getMessage)?.type
                if (message.isEmpty())
                    conversation.requireMessageDeletion(targetType)
                // An edition of a document announcement is the document's own business (its
                // retirement, or its rename), governed by the document keys rather than by the
                // message-edit grant — as in the reference's AccountService.
                else if (targetType != net.jami.model.Interaction.InteractionType.COLLAB_DOC)
                    conversation.requirePermission(ConversationPermission.Edit)
            }
            2 -> conversation.requirePermission(ConversationPermission.Reaction)
        }
    }

    /**
     * Delete a conversation message.
     */
    fun deleteConversationMessage(accountId: String, conversationUri: Uri, messageId: String) {
        sendConversationMessage(accountId, conversationUri, "", messageId, 1)
    }

    /**
     * Edit a conversation message.
     */
    fun editConversationMessage(accountId: String, conversationUri: Uri, message: String, messageId: String) {
        sendConversationMessage(accountId, conversationUri, message, messageId, 1)
    }

    /**
     * Send a reaction to a message.
     */
    fun sendConversationReaction(accountId: String, conversationUri: Uri, emoji: String, replyTo: String) {
        sendConversationMessage(accountId, conversationUri, emoji, replyTo, 2)
    }

    // ==================== Geolocation ====================

    /**
     * Geolocation message type.
     */
    enum class GeolocationType {
        Position, Stop
    }

    /**
     * Send a geolocation position update to a conversation.
     *
     * @param accountId The account ID
     * @param conversationId The conversation ID
     * @param latitude Latitude in degrees
     * @param longitude Longitude in degrees
     * @param altitude Altitude in meters (optional)
     * @param timestamp Timestamp in milliseconds
     */
    fun sendGeolocationPosition(
        accountId: String,
        conversationId: String,
        latitude: Double,
        longitude: Double,
        altitude: Double? = null,
        timestamp: Long = kotlin.time.Clock.System.now().toEpochMilliseconds(),
    ) {
        val json = buildString {
            append("{")
            append("\"type\":\"${GeolocationType.Position}\"")
            append(",\"lat\":$latitude")
            append(",\"long\":$longitude")
            if (altitude != null) append(",\"alt\":$altitude")
            append(",\"time\":$timestamp")
            append("}")
        }
        daemonBridge.sendAccountTextMessage(
            accountId,
            conversationId,
            mapOf(MIME_GEOLOCATION to json),
            1 // flag = 1 for transient messages
        )
    }

    /**
     * Send a stop sharing geolocation message to a conversation.
     *
     * @param accountId The account ID
     * @param conversationId The conversation ID
     */
    fun sendGeolocationStop(accountId: String, conversationId: String) {
        val json = buildString {
            append("{")
            append("\"type\":\"${GeolocationType.Stop}\"")
            append(",\"time\":${Long.MAX_VALUE}")
            append("}")
        }
        daemonBridge.sendAccountTextMessage(
            accountId,
            conversationId,
            mapOf(MIME_GEOLOCATION to json),
            1 // flag = 1 for transient messages
        )
    }

    /**
     * Send a file in a conversation.
     */
    fun sendFile(accountId: String, conversationId: String, filePath: String, displayName: String = "", parent: String = "") {
        getAccount(accountId)?.getSwarm(conversationId)?.requirePermission(
            if (parent.isEmpty()) ConversationPermission.File else ConversationPermission.FileReply
        )
        daemonBridge.sendFile(accountId, conversationId, filePath, displayName, parent)
    }

    /**
     * Cancel a data transfer.
     */
    fun cancelDataTransfer(accountId: String, conversationId: String, fileId: String) {
        daemonBridge.cancelDataTransfer(accountId, conversationId, fileId)
    }

    /**
     * Download/accept a file transfer.
     */
    fun downloadFile(accountId: String, conversationId: String, interactionId: String, fileId: String, path: String) {
        daemonBridge.downloadFile(accountId, conversationId, interactionId, fileId, path)
    }

    /**
     * Get file transfer progress info.
     */
    fun fileTransferInfo(accountId: String, conversationId: String, fileId: String): FileTransferInfo? {
        return daemonBridge.fileTransferInfo(accountId, conversationId, fileId)
    }

    /**
     * Set message as displayed.
     */
    fun setMessageDisplayed(accountId: String, conversationUri: Uri, messageId: String) {
        daemonBridge.setMessageDisplayed(accountId, conversationUri.uri, messageId, 3)
    }

    /**
     * Update conversation info (title, description, avatar).
     */
    fun updateConversationInfo(accountId: String, conversationId: String, info: Map<String, String>) {
        // A 1:1 is not permission-gated here: canUpdateProfile() grants it outright.
        getAccount(accountId)?.getSwarm(conversationId)?.let { conversation ->
            if (!conversation.canUpdateProfile())
                conversation.requirePermission(ConversationPermission.UpdateProfile)
        }
        daemonBridge.updateConversationInfo(accountId, conversationId, info)
    }

    /**
     * Set conversation preferences.
     */
    fun setConversationPreferences(accountId: String, conversationId: String, prefs: Map<String, String>) {
        daemonBridge.setConversationPreferences(accountId, conversationId, prefs)
    }

    /**
     * What this account may do in the given swarm, or null when the daemon does not report it.
     */
    fun getConversationPermissions(accountId: String, conversationId: String): List<String>? =
        try {
            daemonBridge.getConversationPermissions(accountId, conversationId)
        } catch (e: Exception) {
            Log.w(TAG, "getConversationPermissions failed for $conversationId", e)
            null
        }

    /**
     * Get conversation preferences.
     */
    fun getConversationPreferences(accountId: String, conversationId: String): Map<String, String> {
        return daemonBridge.getConversationPreferences(accountId, conversationId)
    }

    /**
     * Add members to a conversation.
     */
    fun addConversationMembers(accountId: String, conversationId: String, uris: List<Uri>) {
        val account = getAccount(accountId)
        val conversation = account?.getSwarm(conversationId)
        // Re-adding a blocked member is an unban, a different grant from adding a new one. Both
        // are checked up front, for every uri, so a partial add cannot happen.
        if (conversation != null) {
            uris.map { uri ->
                if (conversation.roles[uri.uri] == MemberRole.BLOCKED) ConversationPermission.BanUnbanMember
                else ConversationPermission.AddMember
            }.distinct().forEach(conversation::requirePermission)
        }
        for (uri in uris) {
            if (account?.isOwn(uri) == true) continue
            daemonBridge.addConversationMember(accountId, conversationId, uri.rawRingId)
        }
    }

    /**
     * Remove a member from a conversation.
     */
    fun removeConversationMember(accountId: String, conversationId: String, uri: Uri) {
        getAccount(accountId)?.getSwarm(conversationId)
            ?.requirePermission(ConversationPermission.BanUnbanMember)
        daemonBridge.removeConversationMember(accountId, conversationId, uri.rawRingId)
    }

    // ==================== Codec Operations ====================

    /**
     * Get codec list.
     */
    fun getCodecList(): List<Long> {
        return daemonBridge.getCodecList()
    }

    /**
     * Get active codec list for an account.
     */
    fun getActiveCodecList(accountId: String): List<Long> {
        return daemonBridge.getActiveCodecList(accountId)
    }

    /**
     * Set active codec list for an account.
     */
    fun setActiveCodecList(accountId: String, codecs: List<Long>) {
        daemonBridge.setActiveCodecList(accountId, codecs)
    }

    /**
     * Get codec details.
     */
    fun getCodecDetails(accountId: String, codecId: Long): Map<String, String> {
        return daemonBridge.getCodecDetails(accountId, codecId)
    }

    // ==================== Push Notifications ====================

    /**
     * Set push notification token.
     */
    fun setPushNotificationToken(token: String) {
        daemonBridge.setPushNotificationToken(token)
    }

    /**
     * Set push notification config.
     */
    fun setPushNotificationConfig(token: String = "", topic: String = "", platform: String = "") {
        daemonBridge.setPushNotificationConfig(mapOf(
            "token" to token,
            "topic" to topic,
            "platform" to platform
        ))
    }

    /**
     * Handle received push notification.
     */
    fun pushNotificationReceived(from: String, data: Map<String, String>) {
        daemonBridge.pushNotificationReceived(from, data)
    }

    // ==================== Proxy Settings ====================

    /**
     * Enable or disable DHT proxy for all Jami accounts.
     */
    fun setProxyEnabled(enabled: Boolean) {
        for (account in accountsMap.values) {
            if (account.isJami && account.isDhtProxyEnabled != enabled) {
                account.isDhtProxyEnabled = enabled
                val details = daemonBridge.getAccountDetails(account.accountId).toMutableMap()
                details[ConfigKey.ACCOUNT_PROXY_ENABLED.key] = if (enabled) "true" else "false"
                daemonBridge.setAccountDetails(account.accountId, details)
            }
        }
    }

    // ==================== Callback Handlers ====================

    internal fun onAccountsChanged() {
        Log.d(TAG, "onAccountsChanged: dispatching loadAccounts")
        launchAccountUpdate {
            loadAccounts()
            Log.d(TAG, "onAccountsChanged: loadAccounts complete, accounts=${_accounts.value.size}, signalling daemonAccountsReady")
            _daemonAccountsReady.value = true
            _accountEvents.emit(AccountEvent.AccountsChanged)
        }
    }

    internal fun onRegistrationStateChanged(
        accountId: String,
        state: String,
        code: Int,
        detail: String
    ) {
        launchAccountUpdate {
            accountsMap[accountId]?.let { account ->
                val oldState = account.registrationState
                val newState = Account.RegistrationState.fromString(state)

                // First transition out of INITIALIZING: the archive is decrypted and the daemon has
                // its real config now. Re-hydrate details / credentials / devices / volatile details
                // so the model doesn't keep carrying the pre-registration snapshot (mirrors
                // libjamiclient AccountService.registrationStateChanged).
                if (oldState == Account.RegistrationState.INITIALIZING &&
                    newState != Account.RegistrationState.INITIALIZING
                ) {
                    runCatching {
                        account.details.putAll(daemonBridge.getAccountDetails(accountId))
                        account.credentials.clear()
                        account.credentials.addAll(
                            daemonBridge.getCredentials(accountId).map { AccountCredentials.fromMap(it) }
                        )
                        account.devices.clear()
                        account.devices.putAll(daemonBridge.getKnownRingDevices(accountId))
                        account.volatileDetails.putAll(daemonBridge.getVolatileAccountDetails(accountId))
                    }.onFailure { Log.w(TAG, "onRegistrationStateChanged: re-hydrate failed for $accountId", it) }
                }

                account.volatileDetails[ConfigKey.ACCOUNT_REGISTRATION_STATUS.key] = state
                account.volatileDetails[ConfigKey.ACCOUNT_REGISTRATION_STATE_CODE.key] = code.toString()
                account.volatileDetails[ConfigKey.ACCOUNT_REGISTRATION_STATE_DESC.key] = detail

                _accounts.value = accountsMap.values.toList()
                _accountEvents.emit(
                    AccountEvent.RegistrationStateChanged(accountId, state, code, detail)
                )
            }
        }
    }

    internal fun onAccountDetailsChanged(accountId: String, details: Map<String, String>) {
        launchAccountUpdate {
            accountsMap[accountId]?.details?.putAll(details)
            _accounts.value = accountsMap.values.toList()
            _accountEvents.emit(AccountEvent.DetailsChanged(accountId, details))
        }
    }

    internal fun onVolatileAccountDetailsChanged(accountId: String, details: Map<String, String>) {
        launchAccountUpdate {
            accountsMap[accountId]?.volatileDetails?.putAll(details)
            _accounts.value = accountsMap.values.toList()
            _accountEvents.emit(AccountEvent.VolatileDetailsChanged(accountId, details))
        }
    }

    internal fun onKnownDevicesChanged(accountId: String, devices: Map<String, String>) {
        launchAccountUpdate {
            accountsMap[accountId]?.devices?.clear()
            accountsMap[accountId]?.devices?.putAll(devices)
            _accountEvents.emit(AccountEvent.KnownDevicesChanged(accountId, devices))
        }
    }

    internal fun onDeviceRevocationEnded(accountId: String, deviceId: String, state: Int) {
        launchAccountUpdate {
            if (state == 0) {
                accountsMap[accountId]?.devices?.remove(deviceId)
            }
            _accountEvents.emit(AccountEvent.DeviceRevocationEnded(accountId, deviceId, state))
        }
    }

    internal fun onDeviceAuthStateChanged(accountId: String, state: Int, details: Map<String, String>) {
        Log.d(TAG, "onDeviceAuthStateChanged: $accountId state=$state")
        scope.launch {
            _accountEvents.emit(AccountEvent.DeviceAuthStateChanged(accountId, state, details))
        }
    }

    internal fun onAddDeviceStateChanged(accountId: String, opId: Long, state: Int, details: Map<String, String>) {
        scope.launch {
            _accountEvents.emit(AccountEvent.AddDeviceStateChanged(accountId, opId, state, details))
        }
    }

    fun migrateAccount(accountId: String, password: String) {
        scope.launch {
            val details = daemonBridge.getAccountDetails(accountId).toMutableMap()
            details[ConfigKey.ACCOUNT_ARCHIVE_PASSWORD.key] = password
            daemonBridge.setAccountDetails(accountId, details)
        }
    }

    internal fun onMigrationEnded(accountId: String, state: String) {
        scope.launch {
            _accountEvents.emit(AccountEvent.MigrationEnded(accountId, state))
        }
    }

    internal fun onNameRegistrationEnded(accountId: String, state: Int, name: String) {
        launchAccountUpdate {
            accountsMap[accountId]?.registeringUsername = false
            accountsMap[accountId]?.let { account ->
                // Refresh all volatile details from daemon (may include registered name + status)
                account.volatileDetails.putAll(daemonBridge.getVolatileAccountDetails(accountId))
                if (state == 0) {
                    // Also persist the name in permanent account details to survive restart
                    account.details[ConfigKey.ACCOUNT_REGISTERED_NAME.key] = name
                    _accounts.value = accountsMap.values.toList()
                }
            }
            _accountEvents.emit(AccountEvent.NameRegistrationEnded(accountId, state, name))
        }
    }

    internal fun onRegisteredNameFound(
        accountId: String,
        state: Int,
        address: String,
        name: String,
        query: String = ""
    ) {
        Log.d(TAG, "onRegisteredNameFound: query=$query name=$name address=$address state=$state")
        // state 0 = success: update the cached contact's username so the UI shows the registered name
        if (state == 0 && name.isNotEmpty() && address.isNotEmpty()) {
            getAccount(accountId)?.getContactFromCache(Uri.fromString(address))?.let { contact ->
                if (contact.username.isNullOrEmpty()) {
                    contact.username = name
                }
            }
        }
        val registeredName = RegisteredName(
            accountId = accountId,
            query = query.ifEmpty { name },
            name = name,
            address = address,
            state = LookupState.fromInt(state)
        )
        scope.launch {
            _registeredNames.emit(registeredName)
            _accountEvents.emit(AccountEvent.RegisteredNameFound(accountId, state, address, name, query))
        }
    }

    internal fun onUserSearchEnded(accountId: String, state: Int, query: String, results: List<Map<String, String>>) {
        scope.launch {
            _accountEvents.emit(AccountEvent.UserSearchEnded(accountId, state, query, results))
        }
    }

    /**
     * Proactively registers the 1:1 swarm conversation locally the moment a contact is
     * confirmed, instead of relying solely on `ConversationReady` firing afterward. Ports
     * `jami-android-client`'s `AccountService.contactAdded()` — the reference implementation
     * never depends on `ConversationReady` for this case either. Needed because, in this port,
     * `ConversationReady` doesn't reliably fire on the *sender's* own device after the peer
     * accepts (confirmed via harness reproduction, `doc/TODO.md`'s 2026-08-14 "Bug Findings"),
     * leaving the sender's `Account` with no local conversation object to send into even though
     * the daemon is confirmed to be delivering real swarm traffic for it. `Conversation.Mode
     * .Syncing` is a placeholder state — if `ConversationReady` does fire later, its existing
     * `account.getByUri(...) ?: account.newSwarm(...)` guard treats this as already-present and
     * just proceeds, no special-casing needed there.
     */
    internal fun onContactAdded(accountId: String, uri: String, confirmed: Boolean) {
        launchAccountUpdate {
            accountsMap[accountId]?.let { account ->
                val details = daemonBridge.getContactDetails(accountId, uri)
                val contact = account.getContactFromCache(Uri.fromString(uri))
                details[CONTACT_CONVERSATION_ID]?.takeIf { it.isNotEmpty() }?.let { conversationId ->
                    contact.setConversationUri(Uri(Uri.SWARM_SCHEME, conversationId))
                }
                val conversationUri = contact.conversationUri.value
                // newSwarmIfAbsent, not newSwarm: onConversationReady may be setting up this very
                // swarm concurrently (indexed, not yet in the URI map getByUri searches), and
                // newSwarm would downgrade it to Syncing for good. See Account.newSwarmIfAbsent.
                val placeholder = if (conversationUri.isSwarm && account.getByUri(conversationUri) == null) {
                    account.newSwarmIfAbsent(conversationUri.rawRingId, Conversation.Mode.Syncing)
                } else {
                    null
                }
                placeholder?.let { conversation ->
                    conversation.addContact(contact, MemberRole.MEMBER)
                    // newSwarm() alone only indexes into the swarm-id map; conversationStarted()
                    // is what actually adds it to the URI-keyed map that getByUri()/getByContact()
                    // (and so ConversationFacade.startConversation()) search — see
                    // ConversationFacade.onConversationReady() for the identical two-step pattern.
                    account.conversationStarted(conversation)
                }
            }
            _accountEvents.emit(AccountEvent.ContactAdded(accountId, uri, confirmed))
        }
    }

    internal fun onContactRemoved(accountId: String, uri: String, banned: Boolean) {
        scope.launch {
            _accountEvents.emit(AccountEvent.ContactRemoved(accountId, uri, banned))
        }
    }

    internal fun onIncomingTrustRequest(accountId: String, conversationId: String, from: String, payload: ByteArray, receivedTime: Long) {
        scope.launch {
            val conversationUri = if (conversationId.isNotEmpty()) {
                Uri(Uri.SWARM_SCHEME, conversationId)
            } else {
                Uri.fromString(from)
            }
            val request = TrustRequest(
                accountId = accountId,
                from = Uri.fromString(from),
                timestamp = receivedTime,
                conversationUri = conversationUri,
                mode = if (conversationId.isNotEmpty()) Conversation.Mode.OneToOne else Conversation.Mode.Request
            )
            _accountEvents.emit(AccountEvent.IncomingTrustRequest(accountId, request))

            // Notification for incoming trust request handled at app layer via AccountEvent observer
        }
    }

    internal fun onIncomingAccountMessage(accountId: String, messageId: String?, callId: String?, from: String, messages: Map<String, String>) {
        scope.launch {
            _incomingMessages.emit(IncomingMessage(accountId, messageId, callId, from, messages))

            // Check for geolocation message
            val geoJson = messages[MIME_GEOLOCATION]
            if (geoJson != null) {
                parseAndEmitLocation(accountId, from, geoJson)
            }
        }
    }

    /**
     * Parse a geolocation JSON payload and emit the appropriate location update.
     * JSON format: {"type": "Position"|"Stop", "lat": double, "long": double, "time": long}
     */
    private suspend fun parseAndEmitLocation(accountId: String, from: String, geoJson: String) {
        try {
            val json = Json.parseToJsonElement(geoJson).jsonObject
            val timestamp = json["time"]?.jsonPrimitive?.long ?: return
            val type = json["type"]?.jsonPrimitive?.content?.lowercase() ?: "position"

            // Find conversation for this contact
            val account = getAccount(accountId) ?: return
            val contactUri = Uri.fromId(from)
            val conversation = account.getByContact(contactUri) ?: return
            val conversationId = conversation.uri.rawRingId

            when (type) {
                "position" -> {
                    val lat = json["lat"]?.jsonPrimitive?.double ?: return
                    val lon = json["long"]?.jsonPrimitive?.double ?: return

                    val location = ContactLocation(
                        latitude = lat,
                        longitude = lon,
                        timestamp = timestamp,
                    )

                    // Update contact location state
                    val accountLocations = contactLocations.getOrPut(accountId) { mutableMapOf() }
                    val contact = account.getContactFromCache(contactUri)
                    accountLocations[from] = ContactLocationState(contact, conversationId, location)

                    _locationUpdates.emit(
                        LocationUpdate.Position(accountId, conversationId, from, location)
                    )
                    Log.d(TAG, "Received location from $from: $lat, $lon")
                }
                "stop" -> {
                    // Remove contact location state
                    contactLocations[accountId]?.remove(from)

                    _locationUpdates.emit(
                        LocationUpdate.Stop(accountId, conversationId, from)
                    )
                    Log.d(TAG, "Contact $from stopped sharing location")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to parse geolocation message: $e")
        }
    }

    /**
     * Get all active contact locations for a conversation.
     */
    fun getContactLocations(accountId: String, conversationId: String): Map<String, ContactLocation> {
        val accountLocations = contactLocations[accountId] ?: return emptyMap()
        return accountLocations
            .filter { it.value.conversationId == conversationId }
            .mapValues { it.value.location }
    }

    @OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)
    internal fun onAccountProfileReceived(accountId: String, name: String, photo: String) {
        scope.launch {
            // Save to disk so it's persistent and live-updateable via loadAccount()
            try {
                val dataPath = deviceRuntimeService.getDataPath()
                if (dataPath.isNotEmpty()) {
                    val photoBytes = if (photo.isNotEmpty()) {
                        try {
                            kotlin.io.encoding.Base64.decode(photo)
                        } catch (e: Exception) {
                            Log.w(TAG, "Failed to decode photo base64: ${e.message}")
                            null
                        }
                    } else null

                    val vcard = net.jami.utils.VCardUtils.writeData(accountId, name, photoBytes)
                    net.jami.utils.VCardUtils.vcardToString(vcard)?.let { vcardString ->
                        val dir = "$dataPath/$accountId"
                        val path = "$dir/profile.vcf"
                        net.jami.utils.FileUtils.mkdirs(dir)
                        net.jami.utils.FileUtils.writeText(path, vcardString)
                        Log.d(TAG, "Saved profile for $accountId to $path")
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to save received profile: ${e.message}")
            }
            _accountEvents.emit(AccountEvent.ProfileReceived(accountId, name, photo))
        }
    }

    companion object {
        private const val TAG = "AccountService"

        /**
         * A printf specifier, positional form included.
         *
         * The old pattern was `%[sd]`, which never matched the reference client's own string
         * (`"Jami account %1${'$'}s"`), so even its prefix would have substituted nothing.
         * Compiled once: recompiling it per iteration is what turned a loop into a CPU fire.
         */
        private val FORMAT_SPECIFIER = Regex("""%(\d+\${'$'})?[sd]""")

        /** Bound on the search in [getNewAccountName]: a name search must terminate. */
        private const val MAX_ACCOUNT_NAME_ATTEMPTS = 1000

        /** How many daemon log lines the diagnostics buffer keeps. */
        private const val DAEMON_LOG_LINES = 100

        /** Upper bound on waiting for an imported archive to be loaded before deleting it. */
        private const val IMPORT_ARCHIVE_CLEANUP_TIMEOUT_MS = 120_000L

        /**
         * Upper bound on waiting for the daemon's `conversationLoaded` callback for one page of
         * history. Generous, because fetching a swarm page can mean reaching a peer over the DHT;
         * the point is only that a lost callback cannot strand the loading spinner for good.
         */
        private const val LOAD_HISTORY_TIMEOUT_MS = 30_000L
        const val ACCOUNT_SCHEME_NONE = ""
        const val ACCOUNT_SCHEME_PASSWORD = "password"
        const val ACCOUNT_SCHEME_KEY = "key"
        const val MIME_GEOLOCATION = "application/geo"

        /** Key into [DaemonBridgeApi.getContactDetails]'s result map for the contact's swarm conversation id. */
        private const val CONTACT_CONVERSATION_ID = "conversationId"
    }
}

/**
 * Incoming message from daemon.
 */
data class IncomingMessage(
    val accountId: String,
    val messageId: String?,
    val callId: String?,
    val from: String,
    val messages: Map<String, String>
)

/**
 * Events emitted by AccountService.
 */
/**
 * Daemon-reported diagnostics that have no other home in the UI.
 *
 * These come from signals the daemon emits for troubleshooting rather than for state: an error
 * alert, a failed STUN resolution, hardware codec availability, and the daemon's own log lines.
 */
data class DaemonDiagnostics(
    /** Last libjami Alert code, or null if none was reported this session. */
    val lastErrorAlert: Int? = null,
    /** Account whose STUN resolution last failed — NAT traversal fell back to TURN/relay. */
    val lastStunFailureAccountId: String? = null,
    /** Hardware-accelerated video decoding, as last reported by the daemon. */
    val hardwareDecoding: Boolean? = null,
    /** Hardware-accelerated video encoding, as last reported by the daemon. */
    val hardwareEncoding: Boolean? = null,
    /** Tail of the daemon's own log lines, oldest first. */
    val recentDaemonLog: List<String> = emptyList(),
)

sealed class AccountEvent {
    data object AccountsChanged : AccountEvent()

    /**
     * Emitted when [AccountService.removeAccount] is called deliberately by the user.
     * Unlike the daemon-driven [AccountsChanged], this event signals an intentional removal so
     * that [AppViewModel] can navigate to onboarding when the last account is deleted.
     */
    data class AccountRemoved(val accountId: String) : AccountEvent()

    data class RegistrationStateChanged(
        val accountId: String,
        val state: String,
        val code: Int,
        val detail: String
    ) : AccountEvent()

    data class DetailsChanged(
        val accountId: String,
        val details: Map<String, String>
    ) : AccountEvent()

    data class VolatileDetailsChanged(
        val accountId: String,
        val details: Map<String, String>
    ) : AccountEvent()

    data class KnownDevicesChanged(
        val accountId: String,
        val devices: Map<String, String>
    ) : AccountEvent()

    data class DeviceRevocationEnded(
        val accountId: String,
        val deviceId: String,
        val state: Int
    ) : AccountEvent()

    /** Linking progress on the device being linked (daemon DeviceAuthStateChanged). */
    data class DeviceAuthStateChanged(
        val accountId: String,
        val state: Int,
        val details: Map<String, String>
    ) : AccountEvent()

    data class AddDeviceStateChanged(
        val accountId: String,
        val opId: Long,
        val state: Int,
        val details: Map<String, String>
    ) : AccountEvent()

    data class MigrationEnded(
        val accountId: String,
        val state: String
    ) : AccountEvent()

    data class NameRegistrationEnded(
        val accountId: String,
        val state: Int,
        val name: String
    ) : AccountEvent()

    data class RegisteredNameFound(
        val accountId: String,
        val state: Int,
        val address: String,
        val name: String,
        val query: String = ""
    ) : AccountEvent()

    data class UserSearchEnded(
        val accountId: String,
        val state: Int,
        val query: String,
        val results: List<Map<String, String>>
    ) : AccountEvent()

    data class ContactAdded(
        val accountId: String,
        val uri: String,
        val confirmed: Boolean
    ) : AccountEvent()

    data class ContactRemoved(
        val accountId: String,
        val uri: String,
        val banned: Boolean
    ) : AccountEvent()

    data class IncomingTrustRequest(
        val accountId: String,
        val request: TrustRequest
    ) : AccountEvent()

    data class ProfileReceived(
        val accountId: String,
        val name: String,
        val photo: String
    ) : AccountEvent()

    data class SwarmLoaded(
        val accountId: String,
        val conversationId: String,
        val messages: List<SwarmMessage>
    ) : AccountEvent()
}

/**
 * Auth state machine shared by both sides of the add-device protocol.
 * Mirrors AccountService.AuthState in jami-client-android.
 */
enum class AuthState(val value: Int) {
    INIT(0),
    TOKEN_AVAILABLE(1),
    CONNECTING(2),
    AUTHENTICATING(3),
    IN_PROGRESS(4),
    DONE(5);

    companion object {
        fun fromInt(value: Int): AuthState = entries.getOrElse(value) { DONE }
    }
}

/**
 * Terminal error codes for the add-device protocol (state DONE with error).
 */
enum class AuthError {
    NETWORK,
    AUTHENTICATION,
    TIMEOUT,
    CANCELED,
    UNKNOWN;

    companion object {
        fun fromString(value: String): AuthError = when (value) {
            "network"    -> NETWORK
            "auth_error" -> AUTHENTICATION
            "timeout"    -> TIMEOUT
            "canceled"   -> CANCELED
            else         -> UNKNOWN
        }
    }
}

/**
 * Parsed result of an [AccountEvent.AddDeviceStateChanged] event.
 */
data class AuthResult(
    val accountId: String,
    val state: AuthState,
    val details: Map<String, String> = emptyMap(),
    val operationId: Long? = null
)

/**
 * A batch of search results from [AccountService.searchConversation].
 */
data class ConversationSearchResult(val messages: List<Map<String, String>>)

/**
 * Result of a name-server lookup (name ↔ address).
 * Mirrors Android's AccountService.RegisteredName data class.
 */
data class RegisteredName(
    val accountId: String,
    val query: String,
    val name: String,
    val address: String = "",
    val state: LookupState = LookupState.Success
)

/**
 * Lookup state for name registration.
 */
enum class LookupState(val value: Int) {
    Success(0),
    Invalid(1),
    NotFound(2),
    NetworkError(3);

    companion object {
        fun fromInt(state: Int): LookupState = entries.getOrElse(state) { NetworkError }
    }
}

/**
 * Location update received from a contact.
 */
sealed class LocationUpdate {
    abstract val accountId: String
    abstract val conversationId: String
    abstract val contactUri: String

    data class Position(
        override val accountId: String,
        override val conversationId: String,
        override val contactUri: String,
        val location: ContactLocation,
    ) : LocationUpdate()

    data class Stop(
        override val accountId: String,
        override val conversationId: String,
        override val contactUri: String,
    ) : LocationUpdate()
}

/**
 * Internal state for tracking a contact's location sharing session.
 */
internal data class ContactLocationState(
    val contact: Contact,
    val conversationId: String,
    var location: ContactLocation,
)
