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
package net.jami

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import jami_kmp.shared.generated.resources.Res
import jami_kmp.shared.generated.resources.app_name
import jami_kmp.shared.generated.resources.menu_hide_app
import jami_kmp.shared.generated.resources.menu_quit_app
import kotlinx.coroutines.runBlocking
import net.jami.di.initKoin
import net.jami.ui.JamiApp
import net.jami.utils.Log
import org.jetbrains.compose.resources.getString
import platform.AppKit.NSApp
import platform.AppKit.NSApplication
import platform.AppKit.NSApplicationActivationPolicy
import platform.AppKit.NSApplicationDelegateProtocol
import platform.AppKit.NSMenu
import platform.AppKit.NSMenuItem
import platform.Foundation.NSNotification
import net.jami.services.IOSNotificationDelegate
import platform.UserNotifications.UNAuthorizationOptionAlert
import platform.UserNotifications.UNAuthorizationOptionBadge
import platform.UserNotifications.UNAuthorizationOptionSound
import platform.UserNotifications.UNUserNotificationCenter
import platform.darwin.NSObject

/**
 * Runs the macOS app: Koin, the daemon, the menu bar and one Compose window. Does not return
 * until the app quits. Called from macos-app's main(); kept here, next to JamiLifecycle on iOS,
 * so the app module stays a thin shell like ios-app.
 *
 * Compose's macOS Window only creates the NSWindow; the application object, its run loop, the
 * menu bar and a ViewModelStoreOwner (which NavHost and viewModel() require) are ours to supply.
 */
fun runJamiMacApp() {
    initKoin()
    startJami()

    val app = NSApplication.sharedApplication()
    app.setActivationPolicy(NSApplicationActivationPolicy.NSApplicationActivationPolicyRegular)
    // NSApplication.delegate is weak: the strong reference is the top-level val below.
    app.delegate = appDelegate
    app.mainMenu = buildMainMenu()
    setUpNotifications()

    val viewModelStoreOwner = object : ViewModelStoreOwner {
        override val viewModelStore = ViewModelStore()
    }
    val title = runBlocking { getString(Res.string.app_name) }
    Window(title = title, size = DpSize(1000.dp, 720.dp)) {
        CompositionLocalProvider(LocalViewModelStoreOwner provides remember { viewModelStoreOwner }) {
            JamiApp()
        }
    }

    app.activateIgnoringOtherApps(true)
    app.run()
}

/**
 * Taps and buttons on notifications, and banners while Jami is in front: the delegate shared
 * with iOS. UNUserNotificationCenter.delegate is weak, hence the top-level val. Without a
 * delegate macOS drops banners for the active app and every button does nothing.
 *
 * Permission is asked at launch, as the official macOS client does; macOS shows its prompt once
 * and remembers the answer (System Settings → Notifications → Jami).
 */
private val notificationDelegate = IOSNotificationDelegate()

private fun setUpNotifications() {
    val center = UNUserNotificationCenter.currentNotificationCenter()
    center.delegate = notificationDelegate
    center.requestAuthorizationWithOptions(
        UNAuthorizationOptionAlert or UNAuthorizationOptionSound or UNAuthorizationOptionBadge
    ) { granted, error ->
        Log.i("MacOSApp", "Notification permission: granted=$granted error=${error?.localizedDescription}")
    }
}

private val appDelegate = object : NSObject(), NSApplicationDelegateProtocol {
    // Closing the window quits for now; staying alive for incoming calls is open decision 2 in
    // doc/plan_macos.md.
    override fun applicationShouldTerminateAfterLastWindowClosed(sender: NSApplication): Boolean = true

    override fun applicationWillTerminate(notification: NSNotification) {
        Log.i("MacOSApp", "applicationWillTerminate: stopping the daemon")
        stopJami()
    }
}

/**
 * The application menu: Hide and Quit with their standard shortcuts. Strings are resolved before
 * any AppKit call — a suspend call inside an Obj-C argument list crashed iOS at launch once
 * (see doc on I11).
 */
@OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
private fun buildMainMenu(): NSMenu {
    val appName = runBlocking { getString(Res.string.app_name) }
    val hideTitle = runBlocking { getString(Res.string.menu_hide_app, appName) }
    val quitTitle = runBlocking { getString(Res.string.menu_quit_app, appName) }

    val appMenu = NSMenu(title = appName)
    appMenu.addItem(NSMenuItem(title = hideTitle, action = platform.objc.sel_registerName("hide:"), keyEquivalent = "h"))
    appMenu.addItem(NSMenuItem.separatorItem())
    appMenu.addItem(NSMenuItem(title = quitTitle, action = platform.objc.sel_registerName("terminate:"), keyEquivalent = "q"))

    val appMenuItem = NSMenuItem()
    appMenuItem.submenu = appMenu
    val mainMenu = NSMenu(title = "")
    mainMenu.addItem(appMenuItem)
    return mainMenu
}
