package net.jami.services

import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import net.jami.testHardwareService
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/**
 * TestFlight build 61 aborted at launch: the daemon's registration-state and volatile-details
 * callbacks ran side by side on the shared pool and grew the same account HashMap at once
 * (Kotlin/Native: "Have object hashCodes changed?"). The JVM's HashMap rarely shows that race,
 * so instead of hoping to corrupt a map, this checks the guarantee itself: account-state
 * callbacks never run at the same time, even with a multi-threaded scope.
 */
class AccountStateLaneTest {

    /** Counts how many account updates are inside the daemon call at once. */
    private class ConcurrencyProbe(private val stub: StubDaemonBridge) : DaemonBridgeApi by stub {
        private val inFlight = atomic(0)
        private val peak = atomic(0)
        val calls = atomic(0)
        val maxInFlight: Int get() = peak.value

        override fun getVolatileAccountDetails(accountId: String): Map<String, String> {
            val now = inFlight.incrementAndGet()
            while (true) {
                val p = peak.value
                if (now <= p || peak.compareAndSet(p, now)) break
            }
            // Hold the call open long enough for a parallel callback to overlap it.
            val start = TimeSource.Monotonic.markNow()
            while (start.elapsedNow() < 2.milliseconds) { /* spin */ }
            inFlight.decrementAndGet()
            calls.incrementAndGet()
            return stub.getVolatileAccountDetails(accountId)
        }
    }

    @Test
    fun accountCallbacksRunOneAtATime() = runTest {
        val stub = StubDaemonBridge().apply { accountIds = listOf(ACCOUNT) }
        val probe = ConcurrencyProbe(stub)
        val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val service = AccountService(probe, testHardwareService(), StubDeviceRuntimeService(), serviceScope)
            service.loadAccounts()
            val before = probe.calls.value

            // Each name-registration callback re-reads the volatile details from the daemon:
            // exactly the kind of account-map write that crashed.
            repeat(CALLBACKS) { service.onNameRegistrationEnded(ACCOUNT, 0, "name$it") }

            withContext(Dispatchers.Default) {
                withTimeout(20_000) {
                    while (probe.calls.value - before < CALLBACKS) delay(5)
                }
            }
            assertEquals(1, probe.maxInFlight, "account callbacks overlapped")
        } finally {
            serviceScope.cancel()
        }
    }

    private companion object {
        const val ACCOUNT = "acc-lane"
        const val CALLBACKS = 40
    }
}
