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

import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import net.jami.ui.viewmodel.ExtensionsEvent
import net.jami.ui.viewmodel.ExtensionsViewModel
import net.jami.viewmodel.TEST_ACCOUNT_ID
import net.jami.viewmodel.makeTestServiceStack
import net.jami.viewmodel.prepareAccountInService
import net.jami.viewmodel.viewModelScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Extensions on top of the stub daemon (doc/plan_plugin_system.md): the list, switching one on
 * and off, preferences, chat handlers, and carrying a bundled extension over to a new install.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ExtensionsServiceTest {

    private val bundleNow = "/containers/NEW/Jami.app/JamiExtensions/AutoAnswer"
    private val bundleBefore = "/containers/OLD/Jami.app/JamiExtensions/AutoAnswer"

    private fun bridge() = StubDaemonBridge().apply {
        extensionsSupported = true
        fakePluginsEnabled = true
        pluginDetails[bundleNow] = mapOf(
            "id" to "AutoAnswer", "name" to "AutoAnswer", "version" to "2.0.0",
            "description" to "Answers with a given text.", "iconPath" to "$bundleNow/data/icon.svg",
        )
        pluginPreferences[bundleNow] = listOf(
            mapOf("key" to "answer", "type" to "EditText", "title" to "Answer", "defaultValue" to "Hello"),
            mapOf("key" to "mode", "type" to "List", "title" to "Mode", "defaultValue" to "a",
                "entries" to "First,Second", "entryValues" to "[a, b]"),
        )
    }

    private fun TestScopeHolder.service(bridge: StubDaemonBridge, bundled: List<String> = listOf(bundleNow)) =
        ExtensionsService(bridge, { bundled }, dispatcher)

    private class TestScopeHolder(val dispatcher: kotlinx.coroutines.CoroutineDispatcher)

    @Test
    fun bundledExtensionsAreListedWithTheirDetails() = runTest {
        val holder = TestScopeHolder(StandardTestDispatcher(testScheduler))
        val service = holder.service(bridge())
        service.refresh()

        val only = service.extensions.value.single()
        assertEquals("AutoAnswer", only.name)
        assertEquals("2.0.0", only.version)
        assertEquals("$bundleNow/data/icon.png", only.iconPath, "the SVG is swapped for the PNG beside it")
        assertTrue(only.bundled)
        assertFalse(only.loaded)
        assertTrue(service.enabled.value)
    }

    @Test
    fun aBundledExtensionFromAnEarlierInstallIsCarriedOver() = runTest {
        val holder = TestScopeHolder(StandardTestDispatcher(testScheduler))
        val bridge = bridge().apply {
            fakeLoadedPlugins += bundleBefore            // remembered by the daemon, path now gone
            fakeLoadedPlugins += "/data/plugins/Other"   // installed from a file: not to be touched
        }
        holder.service(bridge).start()

        assertEquals(listOf("/data/plugins/Other", bundleNow), bridge.fakeLoadedPlugins)
        assertTrue(holder.service(bridge).let { it.refresh(); it.extensions.value.single().loaded })
    }

    @Test
    fun switchingOnReportsAFailedLoad() = runTest {
        val holder = TestScopeHolder(StandardTestDispatcher(testScheduler))
        val bridge = bridge()
        val service = holder.service(bridge)

        assertTrue(service.setLoaded(bundleNow, true))
        assertTrue(service.extensions.value.single().loaded)
        assertTrue(service.setLoaded(bundleNow, false))
        assertFalse(service.extensions.value.single().loaded)

        bridge.failingPlugins += bundleNow
        assertFalse(service.setLoaded(bundleNow, true))
        assertFalse(service.extensions.value.single().loaded)
    }

    @Test
    fun preferencesFallBackToTheirDefaultsAndSplitTheirChoices() = runTest {
        val holder = TestScopeHolder(StandardTestDispatcher(testScheduler))
        val bridge = bridge()
        val service = holder.service(bridge)

        val before = service.preferences(bundleNow, TEST_ACCOUNT_ID)
        assertEquals("Hello", before.first { it.key == "answer" }.value)
        val mode = before.first { it.key == "mode" }
        assertEquals(listOf("First", "Second"), mode.entries)
        assertEquals(listOf("a", "b"), mode.entryValues)

        assertTrue(service.setPreference(bundleNow, TEST_ACCOUNT_ID, "answer", "Away"))
        assertEquals("Away", service.preferences(bundleNow, TEST_ACCOUNT_ID).first { it.key == "answer" }.value)
        assertEquals("Hello", service.preferences(bundleNow, "").first { it.key == "answer" }.value, "the general value is separate")

        service.resetPreferences(bundleNow, TEST_ACCOUNT_ID)
        assertEquals("Hello", service.preferences(bundleNow, TEST_ACCOUNT_ID).first { it.key == "answer" }.value)
    }

    @Test
    fun chatHandlersFollowTheSwitchAndTheConversation() = runTest {
        val holder = TestScopeHolder(StandardTestDispatcher(testScheduler))
        val bridge = bridge()
        val service = holder.service(bridge)
        service.setLoaded(bundleNow, true)

        val handler = service.chatHandlers(TEST_ACCOUNT_ID, "conv-1").single()
        assertEquals("AutoAnswer", handler.name)
        assertFalse(handler.active)

        service.setChatHandler(TEST_ACCOUNT_ID, "conv-1", handler.handlerId, true)
        assertTrue(service.chatHandlers(TEST_ACCOUNT_ID, "conv-1").single().active)
        assertFalse(service.chatHandlers(TEST_ACCOUNT_ID, "conv-2").single().active, "per conversation")

        service.setEnabled(false)
        assertTrue(service.chatHandlers(TEST_ACCOUNT_ID, "conv-1").isEmpty(), "nothing while extensions are off")
    }

    @Test
    fun withoutExtensionsNothingReachesTheDaemon() = runTest {
        val holder = TestScopeHolder(StandardTestDispatcher(testScheduler))
        val bridge = bridge().apply { extensionsSupported = false }
        val service = holder.service(bridge)

        service.start()
        service.setEnabled(true)
        assertFalse(service.isSupported)
        assertTrue(service.extensions.value.isEmpty())
        assertFalse(service.setLoaded(bundleNow, true))
        assertTrue(bridge.fakeLoadedPlugins.isEmpty())
    }

    @Test
    fun theViewModelOpensAnExtensionWithTheCurrentAccountsPreferences() = runTest {
        val scope = viewModelScope()
        val stack = makeTestServiceStack(scope = scope)
        prepareAccountInService(stack.stub, stack.accountService)
        val bridge = bridge()
        val service = ExtensionsService(bridge, { listOf(bundleNow) }, StandardTestDispatcher(testScheduler))
        val viewModel = ExtensionsViewModel(service, stack.accountService, scope)
        advanceUntilIdle()

        viewModel.open(bundleNow)
        advanceUntilIdle()
        assertEquals(TEST_ACCOUNT_ID, viewModel.state.value.accountId)
        assertEquals("AutoAnswer", viewModel.state.value.selected?.name)
        assertEquals(2, viewModel.state.value.accountPreferences.size)

        viewModel.setPreference(forAccount = true, key = "answer", value = "Back soon")
        advanceUntilIdle()
        assertEquals("Back soon", bridge.getPluginPreferencesValues(bundleNow, TEST_ACCOUNT_ID)["answer"])

        val events = mutableListOf<ExtensionsEvent>()
        val collector = scope.launch { viewModel.events.collect { events += it } }
        bridge.failingPlugins += bundleNow
        viewModel.setLoaded(viewModel.state.value.selected!!, true)
        advanceUntilIdle()
        assertEquals(listOf<ExtensionsEvent>(ExtensionsEvent.LoadFailed("AutoAnswer")), events)
        collector.cancel()
    }
}
