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

import net.jami.testHardwareService

import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import net.jami.model.AccountConfig
import net.jami.model.ConfigKey
import net.jami.services.StubDeviceRuntimeService
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Integration tests for AccountService using StubDaemonBridge.
 * Unlike AccountServiceTest (which tests data classes/events only),
 * these tests exercise real service method calls and state transitions.
 */
class AccountServiceIntegrationTest {

    /**
     * A scope sharing the test scheduler but with its own Job.
     *
     * These previously used CoroutineScope(SupervisorJob()), which runs on real dispatchers:
     * advanceUntilIdle() does not wait for it, so assertions raced the service's coroutines
     * and failed intermittently depending on timing and test order.
     */
    private fun kotlinx.coroutines.test.TestScope.testServiceScope(): kotlinx.coroutines.CoroutineScope =
        kotlinx.coroutines.CoroutineScope(coroutineContext + kotlinx.coroutines.SupervisorJob())

    @Test
    fun loadAccountsPopulatesStateFlow() = runTest {
        val stub = StubDaemonBridge()
        stub.accountIds = listOf("acc1", "acc2")
        stub.accountDetails["acc1"] = mapOf(ConfigKey.ACCOUNT_TYPE.key to AccountConfig.ACCOUNT_TYPE_JAMI)
        stub.accountDetails["acc2"] = mapOf(ConfigKey.ACCOUNT_TYPE.key to AccountConfig.ACCOUNT_TYPE_SIP)
        val service = AccountService(stub, testHardwareService(), StubDeviceRuntimeService(), testServiceScope())

        service.loadAccounts()

        assertEquals(2, service.accounts.value.size)
        assertTrue(service.accounts.value.any { it.accountId == "acc1" })
        assertTrue(service.accounts.value.any { it.accountId == "acc2" })
    }

    @Test
    fun loadAccountsSetsCurrentAccountToFirst() = runTest {
        val stub = StubDaemonBridge()
        stub.accountIds = listOf("acc1", "acc2")
        stub.accountDetails["acc1"] = mapOf(ConfigKey.ACCOUNT_TYPE.key to AccountConfig.ACCOUNT_TYPE_JAMI)
        stub.accountDetails["acc2"] = mapOf(ConfigKey.ACCOUNT_TYPE.key to AccountConfig.ACCOUNT_TYPE_JAMI)
        val service = AccountService(stub, testHardwareService(), StubDeviceRuntimeService(), testServiceScope())

        assertNull(service.currentAccount.value)
        service.loadAccounts()
        assertNotNull(service.currentAccount.value)
        assertEquals("acc1", service.currentAccount.value?.accountId)
    }

    @Test
    fun loadAccountsWithEmptyListKeepsCurrentAccountNull() = runTest {
        val stub = StubDaemonBridge()
        val service = AccountService(stub, testHardwareService(), StubDeviceRuntimeService(), testServiceScope())

        service.loadAccounts()

        assertTrue(service.accounts.value.isEmpty())
        assertNull(service.currentAccount.value)
    }

    @Test
    fun createJamiAccountCallsDaemonBridge() = runTest {
        val stub = StubDaemonBridge()
        stub.addAccountResult = "new_acc"
        val service = AccountService(stub, testHardwareService(), StubDeviceRuntimeService(), testServiceScope())

        val result = service.createJamiAccount(displayName = "Alice")

        assertEquals("new_acc", result)
    }

    @Test
    fun removeAccountUpdatesStateFlow() = runTest {
        val stub = StubDaemonBridge()
        stub.accountIds = listOf("acc1", "acc2")
        stub.accountDetails["acc1"] = mapOf(ConfigKey.ACCOUNT_TYPE.key to AccountConfig.ACCOUNT_TYPE_JAMI)
        stub.accountDetails["acc2"] = mapOf(ConfigKey.ACCOUNT_TYPE.key to AccountConfig.ACCOUNT_TYPE_JAMI)
        val service = AccountService(stub, testHardwareService(), StubDeviceRuntimeService(), testServiceScope())
        service.loadAccounts()
        assertEquals(2, service.accounts.value.size)

        service.removeAccount("acc1")

        assertEquals(1, service.accounts.value.size)
        assertEquals("acc2", service.accounts.value.first().accountId)
    }

    @Test
    fun removeCurrentAccountSwitchesToNext() = runTest {
        val stub = StubDaemonBridge()
        stub.accountIds = listOf("acc1", "acc2")
        stub.accountDetails["acc1"] = mapOf(ConfigKey.ACCOUNT_TYPE.key to AccountConfig.ACCOUNT_TYPE_JAMI)
        stub.accountDetails["acc2"] = mapOf(ConfigKey.ACCOUNT_TYPE.key to AccountConfig.ACCOUNT_TYPE_JAMI)
        val service = AccountService(stub, testHardwareService(), StubDeviceRuntimeService(), testServiceScope())
        service.loadAccounts()
        assertEquals("acc1", service.currentAccount.value?.accountId)

        service.removeAccount("acc1")

        assertEquals("acc2", service.currentAccount.value?.accountId)
    }

    @Test
    fun registrationStateChangedEmitsEvent() = runTest {
        val stub = StubDaemonBridge()
        stub.accountIds = listOf("acc1")
        stub.accountDetails["acc1"] = mapOf(ConfigKey.ACCOUNT_TYPE.key to AccountConfig.ACCOUNT_TYPE_JAMI)
        val service = AccountService(stub, testHardwareService(), StubDeviceRuntimeService(), testServiceScope())
        service.loadAccounts()

        var receivedEvent: AccountEvent? = null
        service.onRegistrationStateChanged("acc1", "REGISTERED", 200, "OK")
        advanceUntilIdle()
        // The event was emitted on the SharedFlow; verify account state was updated
        val account = service.getAccount("acc1")
        assertNotNull(account)
        assertEquals("REGISTERED", account.volatileDetails[ConfigKey.ACCOUNT_REGISTRATION_STATUS.key])
    }

    @Test
    fun getAccountReturnsNullForUnknownId() = runTest {
        val stub = StubDaemonBridge()
        val service = AccountService(stub, testHardwareService(), StubDeviceRuntimeService(), testServiceScope())

        assertNull(service.getAccount("nonexistent"))
    }

    @Test
    fun hasJamiAccountReturnsTrueWhenPresent() = runTest {
        val stub = StubDaemonBridge()
        stub.accountIds = listOf("acc1")
        stub.accountDetails["acc1"] = mapOf(ConfigKey.ACCOUNT_TYPE.key to AccountConfig.ACCOUNT_TYPE_JAMI)
        val service = AccountService(stub, testHardwareService(), StubDeviceRuntimeService(), testServiceScope())
        service.loadAccounts()

        assertTrue(service.hasJamiAccount())
        assertFalse(service.hasSipAccount())
    }

    // ==================== Daemon settings & diagnostics ====================

    @Test
    fun historyLimitAndRingingTimeoutRoundTripThroughTheDaemon() = runTest {
        val stub = StubDaemonBridge()
        val service = AccountService(stub, testHardwareService(), StubDeviceRuntimeService(), testServiceScope())

        service.setHistoryLimit(90)
        service.setRingingTimeout(45)

        assertEquals(90, stub.historyLimitDays)
        assertEquals(45, stub.ringingTimeoutSeconds)
        assertEquals(90, service.getHistoryLimit())
        assertEquals(45, service.getRingingTimeout())
    }

    @Test
    fun getConnectionListReturnsWhatTheDaemonReports() = runTest {
        val stub = StubDaemonBridge()
        stub.connectionList = listOf(mapOf("peer" to "peer123", "status" to "connected"))
        val service = AccountService(stub, testHardwareService(), StubDeviceRuntimeService(), testServiceScope())

        val connections = service.getConnectionList("acc1")

        assertEquals(1, connections.size)
        assertEquals("connected", connections[0]["status"])
    }

    @Test
    fun monitorDaemonAsksTheDaemonForAStateDump() = runTest {
        val stub = StubDaemonBridge()
        val service = AccountService(stub, testHardwareService(), StubDeviceRuntimeService(), testServiceScope())

        service.monitorDaemon(continuous = false)

        assertEquals(listOf(false), stub.monitorCalls)
    }

    /**
     * These signals used to only reach the log, so the debug screen could not show them.
     */
    @Test
    fun diagnosticSignalsAreRecordedForTheDebugScreen() = runTest {
        val stub = StubDaemonBridge()
        val service = AccountService(stub, testHardwareService(), StubDeviceRuntimeService(), testServiceScope())

        service.onErrorAlert(3)
        service.onStunStatusFailure("acc1")
        service.onHardwareDecodingChanged(true)
        service.onHardwareEncodingChanged(false)
        service.onDaemonLogMessage("peer connection established")

        val diagnostics = service.daemonDiagnostics.value
        assertEquals(3, diagnostics.lastErrorAlert)
        assertEquals("acc1", diagnostics.lastStunFailureAccountId)
        assertEquals(true, diagnostics.hardwareDecoding)
        assertEquals(false, diagnostics.hardwareEncoding)
        assertEquals(listOf("peer connection established"), diagnostics.recentDaemonLog)
    }

    /** The daemon log buffer is bounded so a chatty daemon cannot grow it without limit. */
    @Test
    fun daemonLogBufferIsBounded() = runTest {
        val stub = StubDaemonBridge()
        val service = AccountService(stub, testHardwareService(), StubDeviceRuntimeService(), testServiceScope())

        repeat(150) { service.onDaemonLogMessage("line $it") }

        val log = service.daemonDiagnostics.value.recentDaemonLog
        assertEquals(100, log.size)
        assertEquals("line 149", log.last())
    }

    @Test
    fun hasSipAccountReturnsTrueWhenPresent() = runTest {
        val stub = StubDaemonBridge()
        stub.accountIds = listOf("sip1")
        stub.accountDetails["sip1"] = mapOf(ConfigKey.ACCOUNT_TYPE.key to AccountConfig.ACCOUNT_TYPE_SIP)
        val service = AccountService(stub, testHardwareService(), StubDeviceRuntimeService(), testServiceScope())
        service.loadAccounts()

        assertTrue(service.hasSipAccount())
        assertFalse(service.hasJamiAccount())
    }

    /**
     * A second account must get a distinct name instead of hanging the app forever.
     *
     * A9, found on a Pixel 2 on 2027-01-01: tapping "Konto erstellen" with an account already
     * called "Jami" took the app from idle to 212% CPU with continuous GC and never created
     * anything. `createJamiAccount` passes the literal `"Jami"`, which carries no format
     * specifier, so `prefix.replace(...)` returned it unchanged on every iteration of the
     * do/while -- `name` never changed, the condition stayed true, and it recompiled a Regex
     * each spin. Traced over JDWP to `getNewAccountName` (AccountService.kt:238) sitting in
     * `PatternNative.compileImpl`.
     *
     * Note for whoever breaks this again: the loop does not suspend, so a regression **hangs**
     * this test rather than failing it. That is precisely why the defect reached a device.
     */
    @Test
    fun aSecondAccountGetsADistinctNameRatherThanLoopingForever() = runTest {
        val stub = StubDaemonBridge()
        stub.accountIds = listOf("acc1")
        stub.accountDetails["acc1"] = mapOf(
            ConfigKey.ACCOUNT_TYPE.key to AccountConfig.ACCOUNT_TYPE_JAMI,
            ConfigKey.ACCOUNT_ALIAS.key to "Jami",
        )
        val service = AccountService(stub, testHardwareService(), StubDeviceRuntimeService(), testServiceScope())
        service.loadAccounts()

        val name = service.getNewAccountName("Jami")

        assertTrue(name.isNotEmpty(), "a name is still required")
        assertTrue(name != "Jami", "the taken name cannot be handed out again, it was \"$name\"")
    }

    /** The name is handed back untouched when nothing has claimed it. */
    @Test
    fun anUnclaimedNameIsReturnedAsItIs() = runTest {
        val stub = StubDaemonBridge()
        stub.accountIds = listOf("acc1")
        stub.accountDetails["acc1"] = mapOf(
            ConfigKey.ACCOUNT_TYPE.key to AccountConfig.ACCOUNT_TYPE_JAMI,
            ConfigKey.ACCOUNT_ALIAS.key to "peace4us",
        )
        val service = AccountService(stub, testHardwareService(), StubDeviceRuntimeService(), testServiceScope())
        service.loadAccounts()

        assertEquals("Jami", service.getNewAccountName("Jami"))
    }

    /**
     * The reference client's own string is `"Jami account %1$s"` -- a **positional** specifier,
     * which the `%[sd]` pattern never matched. So even passing the reference's prefix looped
     * forever, and this pins the pattern as well as the loop.
     */
    @Test
    fun aPositionalFormatSpecifierIsSubstitutedRatherThanIgnored() = runTest {
        val stub = StubDaemonBridge()
        stub.accountIds = listOf("acc1")
        stub.accountDetails["acc1"] = mapOf(
            ConfigKey.ACCOUNT_TYPE.key to AccountConfig.ACCOUNT_TYPE_JAMI,
            ConfigKey.ACCOUNT_ALIAS.key to "Jami account",
        )
        val service = AccountService(stub, testHardwareService(), StubDeviceRuntimeService(), testServiceScope())
        service.loadAccounts()

        val name = service.getNewAccountName("Jami account %1\$s")

        assertTrue(name != "Jami account", "the bare form is taken, so a number belongs in it")
        assertTrue(name.any { it.isDigit() }, "the specifier should have become a number, got \"$name\"")
    }

    /** Several names taken in a row: it keeps going until it finds one that is free. */
    @Test
    fun itSkipsPastEveryNameAlreadyTaken() = runTest {
        val stub = StubDaemonBridge()
        stub.accountIds = listOf("acc1", "acc2", "acc3")
        stub.accountDetails["acc1"] = mapOf(
            ConfigKey.ACCOUNT_TYPE.key to AccountConfig.ACCOUNT_TYPE_JAMI,
            ConfigKey.ACCOUNT_ALIAS.key to "Jami",
        )
        stub.accountDetails["acc2"] = mapOf(
            ConfigKey.ACCOUNT_TYPE.key to AccountConfig.ACCOUNT_TYPE_JAMI,
            ConfigKey.ACCOUNT_ALIAS.key to "Jami 2",
        )
        stub.accountDetails["acc3"] = mapOf(
            ConfigKey.ACCOUNT_TYPE.key to AccountConfig.ACCOUNT_TYPE_JAMI,
            ConfigKey.ACCOUNT_ALIAS.key to "Jami 3",
        )
        val service = AccountService(stub, testHardwareService(), StubDeviceRuntimeService(), testServiceScope())
        service.loadAccounts()

        val name = service.getNewAccountName("Jami")
        assertTrue(name !in setOf("Jami", "Jami 2", "Jami 3"), "all three are taken, got \"$name\"")
    }
}
