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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import net.jami.services.AccountEvent
import net.jami.services.AccountService
import net.jami.services.DaemonLifecycleService
import net.jami.services.DaemonLifecycleState
import net.jami.services.BiometricResult
import net.jami.services.BiometricService
import net.jami.utils.Log
import net.jami.utils.PendingActivityResultTracker
import jami_kmp.shared.generated.resources.Res
import jami_kmp.shared.generated.resources.*
import org.jetbrains.compose.resources.getString

sealed class AppState {
    data object Loading : AppState()
    data object NoAccounts : AppState()
    data object Onboarding : AppState()
    data class HasAccounts(val needsMigration: Boolean = false) : AppState()

    /**
     * The daemon could not be started and has stopped retrying. Without this the app sat on
     * the loading spinner for ever: everything downstream waits on
     * `accountService.daemonAccountsReady`, which a daemon that never starts never fires, and
     * `DaemonLifecycleService` already had the failure — only the debug log read it. Measured
     * on a Huawei BAH-L09 on 2026-12-28, where the native library wanted a `libaaudio.so` the
     * device does not have: five attempts, then silence, with nothing on screen.
     */
    data class DaemonFailed(val reason: String, val attempts: Int) : AppState()
}

class AppViewModel(
    private val accountService: AccountService,
    private val biometricService: BiometricService,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    /**
     * Optional, and last, so the existing test call sites keep working — the same reason
     * PendingActivityResultTracker is an object. Null simply means nothing reports a daemon
     * that will not start, which is the behaviour every test but the daemon ones wants.
     */
    private val daemonLifecycle: DaemonLifecycleService? = null,
) : ViewModel() {
    private val scope = scope
    private val _appState = MutableStateFlow<AppState>(AppState.Loading)
    val appState: StateFlow<AppState> = _appState.asStateFlow()

    private val _isLocked = MutableStateFlow(false)
    val isLocked: StateFlow<Boolean> = _isLocked.asStateFlow()

    // When true, account creation is in progress and we stay in Onboarding
    // instead of switching to HasAccounts. Cleared when the wizard completes.
    private var onboardingInProgress = false

    // Set once the very first Loading -> HasAccounts transition has been evaluated for a
    // biometric lock. Without this, a freshly created process (e.g. after force-stop, or the
    // OS killing the app in the background) would start with _isLocked = false and never
    // re-derive it from the account's biometric setting, bypassing the lock entirely.
    private var initialLockCheckDone = false

    // Set when lockIfNeeded() wants to lock but a system Activity result (file picker, camera
    // capture, ringtone picker, …) is still in flight — applying the lock immediately would
    // dispose the launching composable (and its rememberLauncherForActivityResult) before the
    // result arrives, silently dropping it. See PendingActivityResultTracker's kdoc.
    private var lockPending = false

    /**
     * Try the daemon again after a reported failure, putting the app back to Loading so a
     * success is picked up by the collector below as usual.
     */
    fun retryDaemonStart() {
        val lifecycle = daemonLifecycle ?: return
        _appState.value = AppState.Loading
        scope.launch {
            Log.d(TAG, "retrying daemon start on the user's request")
            lifecycle.ensureRunning()
        }
    }

    init {
        // Apply a deferred lock the moment the in-flight Activity result clears, whether it
        // resolved or was cancelled — never left pending indefinitely.
        scope.launch {
            PendingActivityResultTracker.hasPending.collect { pending ->
                if (!pending && lockPending) {
                    lockPending = false
                    Log.d(TAG, "deferred lockIfNeeded: pending activity result cleared, locking now")
                    _isLocked.value = true
                }
            }
        }

        // A daemon that gives up must say so rather than leave the spinner running. Only while
        // still Loading: once the app is up, a later failure is the connectivity banner's and
        // the retry machinery's business, and throwing the user out of a running app to an
        // error screen would be worse than the lag.
        daemonLifecycle?.let { lifecycle ->
            scope.launch {
                lifecycle.state.collect { daemonState ->
                    if (daemonState is DaemonLifecycleState.Failed &&
                        _appState.value is AppState.Loading
                    ) {
                        Log.w(TAG, "daemon failed to start after ${daemonState.attempts} " +
                                "attempts: ${daemonState.reason}")
                        _appState.value =
                            AppState.DaemonFailed(daemonState.reason, daemonState.attempts)
                    }
                }
            }
        }

        Log.d(TAG, "AppViewModel created, waiting for daemon accounts ready signal")
        scope.launch {
            // Wait for the daemon to fire accountsChanged at least once before
            // evaluating state. This prevents the race where loadAccounts() is called
            // before the daemon has finished loading accounts from disk, which would
            // incorrectly flash the Welcome screen before transitioning to HasAccounts.
            accountService.daemonAccountsReady.filter { it }.first()
            Log.d(TAG, "Daemon accounts ready — starting account state collection")

            accountService.accounts.collect { accountList ->
                val current = _appState.value
                if (accountList.isNotEmpty()) accountService.clearLastAccountRemoved()
                val next = when {
                    onboardingInProgress -> AppState.Onboarding
                    // The user deleted the last account. Checked in this collector, the one
                    // writer that sees the empty list: the AccountRemoved handler below used to
                    // set NoAccounts on its own, and this collector could overwrite it with the
                    // HasAccounts it had read just before (seen on iOS, 2026-11-18).
                    accountList.isEmpty() && accountService.lastAccountRemovedByUser -> AppState.NoAccounts
                    // Keep HasAccounts during transient daemon-driven empty states (e.g. on
                    // reconnect). Deliberate deletions are handled separately via AccountRemoved.
                    accountList.isEmpty() && current is AppState.HasAccounts -> current
                    accountList.isEmpty() -> AppState.NoAccounts
                    accountList.any { it.needsMigration } ->
                        AppState.HasAccounts(needsMigration = true)
                    else -> AppState.HasAccounts()
                }
                Log.d(TAG, "accounts=${accountList.size} onboarding=$onboardingInProgress " +
                        "$current -> $next")

                // On the first transition into HasAccounts after process start, re-derive the
                // lock state from the account's biometric setting instead of trusting the
                // in-memory default (false) — see initialLockCheckDone kdoc.
                if (!initialLockCheckDone && next is AppState.HasAccounts) {
                    initialLockCheckDone = true
                    val accountId = accountService.currentAccount.value?.accountId
                        ?: accountList.firstOrNull()?.accountId
                    if (accountId != null && biometricService.isEnabled(accountId)) {
                        Log.d(TAG, "initial lock check: locking app on startup")
                        _isLocked.value = true
                    }
                }

                _appState.value = next
            }
        }

        // React to deliberate account removals. When the user deletes the last account we
        // must override the transient-empty guard above and navigate to onboarding.
        scope.launch {
            accountService.accountEvents.collect { event ->
                if (event is AccountEvent.AccountRemoved &&
                    accountService.accounts.value.isEmpty()) {
                    Log.d(TAG, "AccountRemoved(${event.accountId}): last account deleted, " +
                            "navigating to NoAccounts")
                    onboardingInProgress = false
                    _appState.value = AppState.NoAccounts
                }
            }
        }
    }

    /**
     * Called when the user starts account creation. Keeps the app in
     * Onboarding state even after the account is created by the daemon.
     */
    fun startOnboarding() {
        Log.d(TAG, "startOnboarding")
        onboardingInProgress = true
        _appState.value = AppState.Onboarding
    }

    /**
     * Called when the user finishes the onboarding wizard (AccountSummary).
     * Allows the reactive account flow to switch to HasAccounts.
     */
    fun finishOnboarding() {
        Log.d(TAG, "finishOnboarding")
        onboardingInProgress = false
        val accountList = accountService.accounts.value
        _appState.value = when {
            accountList.isEmpty() -> AppState.NoAccounts
            accountList.any { it.needsMigration } ->
                AppState.HasAccounts(needsMigration = true)
            else -> AppState.HasAccounts()
        }
    }

    /**
     * Lock the app if the current account has biometric authentication enabled.
     * Called when the app goes to background (ON_STOP lifecycle event).
     *
     * If a system Activity result is currently in flight (file picker, camera capture, ringtone
     * picker, …) — which is exactly what ON_STOP fires for, the instant that Activity comes to
     * the foreground — locking immediately would swap out the launching composable before its
     * result arrives, silently dropping it (see PendingActivityResultTracker's kdoc). Defer in
     * that case; the init block above applies the lock as soon as the result clears.
     */
    fun lockIfNeeded() {
        scope.launch {
            val account = accountService.currentAccount.value ?: return@launch
            if (biometricService.isEnabled(account.accountId)) {
                if (PendingActivityResultTracker.hasPending.value) {
                    Log.d(TAG, "lockIfNeeded: activity result pending, deferring lock")
                    lockPending = true
                } else {
                    Log.d(TAG, "lockIfNeeded: locking app")
                    _isLocked.value = true
                }
            }
        }
    }

    /**
     * Unlock the app after successful biometric authentication.
     */
    fun unlock() {
        Log.d(TAG, "unlock")
        _isLocked.value = false
    }

    /**
     * Trigger biometric authentication for the current account.
     * Returns the result to the caller; call [unlock] on success.
     */
    suspend fun authenticateBiometric(
        promptTitle: String,
        promptDescription: String,
    ): BiometricResult {
        val account = accountService.currentAccount.value
            ?: return BiometricResult.Error(getString(Res.string.error_no_account), false)
        return biometricService.authenticate(account.accountId, promptTitle, promptDescription)
    }

    public override fun onCleared() {
        Log.d(TAG, "onCleared")
        scope.cancel()
    }

    companion object {
        private const val TAG = "AppViewModel"
    }
}
