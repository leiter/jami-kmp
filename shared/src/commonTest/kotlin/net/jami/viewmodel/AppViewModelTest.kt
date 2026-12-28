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
package net.jami.viewmodel

import net.jami.testBiometricService

import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import net.jami.model.ConfigKey
import net.jami.services.BiometricService
import net.jami.services.StubDaemonBridge
import net.jami.services.DaemonLifecycleService
import net.jami.services.NoOpDaemonCallbacks
import net.jami.ui.viewmodel.AppState
import net.jami.ui.viewmodel.AppViewModel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

open class AppViewModelTest {

    @Test
    fun initialStateIsLoading() = runTest {
        val stub = StubDaemonBridge()
        val accountService = makeAccountService(stub, this)
        // Do NOT advance — state should still be Loading before coroutines run
        val vm = AppViewModel(accountService, testBiometricService(), viewModelScope())
        assertIs<AppState.Loading>(vm.appState.value)
    }

    /**
     * A daemon that will not start must say so. Before `AppState.DaemonFailed` the app sat on
     * the loading spinner indefinitely: everything downstream waits on `daemonAccountsReady`,
     * which a daemon that never starts never fires, and the failure was known all along —
     * `DaemonLifecycleState.Failed` carried it, and only the debug log read it. Seen on a
     * Huawei BAH-L09 on 2026-12-28, whose native library wanted a `libaaudio.so` the device
     * does not have: five attempts, then silence.
     */
    @Test
    fun aDaemonThatWillNotStartIsReportedInsteadOfSpinningForEver() = runTest {
        val stub = StubDaemonBridge()
        stub.initThrows = true
        val accountService = makeAccountService(stub, this)
        val lifecycle = DaemonLifecycleService(stub, NoOpDaemonCallbacks, this)
        val vm = AppViewModel(
            accountService, testBiometricService(), viewModelScope(), daemonLifecycle = lifecycle
        )

        lifecycle.ensureRunning()
        advanceUntilIdle()

        val state = vm.appState.value
        assertIs<AppState.DaemonFailed>(state)
        // The daemon's own words reach the screen: on the device this was the whole diagnosis.
        assertTrue(
            state.reason.contains("native library not loaded"),
            "the failure reason must survive to the UI, was: ${state.reason}",
        )
    }

    /** A daemon that starts normally must never show the failure screen. */
    @Test
    fun aDaemonThatStartsIsNotReportedAsFailed() = runTest {
        val stub = StubDaemonBridge()
        val accountService = makeAccountService(stub, this)
        val lifecycle = DaemonLifecycleService(stub, NoOpDaemonCallbacks, this)
        val vm = AppViewModel(
            accountService, testBiometricService(), viewModelScope(), daemonLifecycle = lifecycle
        )

        lifecycle.ensureRunning()
        advanceUntilIdle()

        assertIs<AppState.Loading>(vm.appState.value)
    }

    /**
     * Only while still Loading. Throwing the user out of a running app onto an error screen
     * would be worse than the lag a later failure causes.
     */
    @Test
    fun aFailureAfterTheAppIsUpDoesNotReplaceTheRunningApp() = runTest {
        val stub = StubDaemonBridge()
        stub.accountIds = listOf(TEST_ACCOUNT_ID)
        stub.accountDetails[TEST_ACCOUNT_ID] = mapOf(ConfigKey.ACCOUNT_TYPE.key to "RING")
        val accountService = makeAccountService(stub, this)
        val lifecycle = DaemonLifecycleService(stub, NoOpDaemonCallbacks, this)
        val vm = AppViewModel(
            accountService, testBiometricService(), viewModelScope(), daemonLifecycle = lifecycle
        )
        accountService.loadAccountsFromDaemon(isConnected = true)
        advanceUntilIdle()
        assertIs<AppState.HasAccounts>(vm.appState.value)

        stub.stop()
        stub.initThrows = true
        lifecycle.ensureRunning()
        advanceUntilIdle()

        assertIs<AppState.HasAccounts>(vm.appState.value)
    }

    @Test
    fun emptyAccountListTransitionsToNoAccounts() = runTest {
        val stub = StubDaemonBridge()
        // accountIds defaults to empty list
        val accountService = makeAccountService(stub, this)
        val vm = AppViewModel(accountService, testBiometricService(), viewModelScope())
        // AppViewModel deliberately waits for the daemon to report accounts ready before
        // leaving Loading — it prevents the Welcome screen flashing before HasAccounts on a
        // cold start. loadAccounts() alone does not signal that; loadAccountsFromDaemon does.
        accountService.loadAccountsFromDaemon(isConnected = true)
        advanceUntilIdle()
        assertIs<AppState.NoAccounts>(vm.appState.value)
    }

    @Test
    fun oneAccountTransitionsToHasAccounts() = runTest {
        val stub = StubDaemonBridge()
        stub.accountIds = listOf(TEST_ACCOUNT_ID)
        stub.accountDetails[TEST_ACCOUNT_ID] = mapOf(
            ConfigKey.ACCOUNT_TYPE.key to "RING"
        )
        val accountService = makeAccountService(stub, this)
        val vm = AppViewModel(accountService, testBiometricService(), viewModelScope())
        // AppViewModel deliberately waits for the daemon to report accounts ready before
        // leaving Loading — it prevents the Welcome screen flashing before HasAccounts on a
        // cold start. loadAccounts() alone does not signal that; loadAccountsFromDaemon does.
        accountService.loadAccountsFromDaemon(isConnected = true)
        advanceUntilIdle()
        assertIs<AppState.HasAccounts>(vm.appState.value)
    }

    @Test
    fun removingTheLastAccountGoesToNoAccounts() = runTest {
        val stub = StubDaemonBridge()
        stub.accountIds = listOf(TEST_ACCOUNT_ID)
        stub.accountDetails[TEST_ACCOUNT_ID] = mapOf(ConfigKey.ACCOUNT_TYPE.key to "RING")
        val accountService = makeAccountService(stub, this)
        val vm = AppViewModel(accountService, testBiometricService(), viewModelScope())
        accountService.loadAccountsFromDaemon(isConnected = true)
        advanceUntilIdle()
        assertIs<AppState.HasAccounts>(vm.appState.value)

        stub.accountIds = emptyList()
        accountService.removeAccount(TEST_ACCOUNT_ID)
        // The daemon's AccountsChanged after a removal re-publishes the empty list; it must not
        // bring HasAccounts back.
        accountService.loadAccountsFromDaemon(isConnected = true)
        advanceUntilIdle()
        assertIs<AppState.NoAccounts>(vm.appState.value)
    }

    @Test
    fun hasAccountsWithoutMigrationFlagFalse() = runTest {
        val stub = StubDaemonBridge()
        stub.accountIds = listOf(TEST_ACCOUNT_ID)
        stub.accountDetails[TEST_ACCOUNT_ID] = mapOf(
            ConfigKey.ACCOUNT_TYPE.key to "RING",
            ConfigKey.ACCOUNT_REGISTRATION_STATUS.key to "REGISTERED"
        )
        val accountService = makeAccountService(stub, this)
        val vm = AppViewModel(accountService, testBiometricService(), viewModelScope())
        // AppViewModel deliberately waits for the daemon to report accounts ready before
        // leaving Loading — it prevents the Welcome screen flashing before HasAccounts on a
        // cold start. loadAccounts() alone does not signal that; loadAccountsFromDaemon does.
        accountService.loadAccountsFromDaemon(isConnected = true)
        advanceUntilIdle()
        val state = vm.appState.value
        assertIs<AppState.HasAccounts>(state)
        assertEquals(false, state.needsMigration)
    }

    @Test
    fun multipleAccountsAllTransitionToHasAccounts() = runTest {
        val stub = StubDaemonBridge()
        val ids = listOf("acc1", "acc2", "acc3")
        stub.accountIds = ids
        ids.forEach { id ->
            stub.accountDetails[id] = mapOf(ConfigKey.ACCOUNT_TYPE.key to "RING")
        }
        val accountService = makeAccountService(stub, this)
        val vm = AppViewModel(accountService, testBiometricService(), viewModelScope())
        // AppViewModel deliberately waits for the daemon to report accounts ready before
        // leaving Loading — it prevents the Welcome screen flashing before HasAccounts on a
        // cold start. loadAccounts() alone does not signal that; loadAccountsFromDaemon does.
        accountService.loadAccountsFromDaemon(isConnected = true)
        advanceUntilIdle()
        assertIs<AppState.HasAccounts>(vm.appState.value)
    }

    @Test
    fun onClearedDoesNotThrow() = runTest {
        val stub = StubDaemonBridge()
        val accountService = makeAccountService(stub, this)
        val vm = AppViewModel(accountService, testBiometricService(), disposableScope())
        vm.onCleared()
    }
}
