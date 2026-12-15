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
package net.jami.ui.navigation

/**
 * Sealed class defining all navigation routes in the Jami application.
 *
 * Each screen is represented as a subclass with a unique route string.
 * Screens with parameters use companion objects to define route templates
 * and factory methods for creating parameterized routes.
 */
sealed class Screen(val route: String) {
    data object Welcome : Screen("welcome")
    data object CreateAccount : Screen("create_account")
    data object ImportAccount : Screen("import_account")
    data object LinkDeviceImport : Screen("link_device_import")
    data object ProfileSetup : Screen("profile_setup")
    data object AccountSummary : Screen("account_summary")
    data object Home : Screen("home")
    data object Search : Screen("search")

    data class Chat(val conversationId: String) : Screen("chat/$conversationId") {
        companion object {
            const val ROUTE = "chat/{conversationId}"
            fun createRoute(conversationId: String) = "chat/$conversationId"
        }
    }

    data class ConversationDetails(val conversationId: String) :
        Screen("conversation_details/$conversationId") {
        companion object {
            const val ROUTE = "conversation_details/{conversationId}"
            fun createRoute(conversationId: String) = "conversation_details/$conversationId"
        }
    }

    data class MediaGallery(val conversationId: String) :
        Screen("media_gallery/$conversationId") {
        companion object {
            const val ROUTE = "media_gallery/{conversationId}"
            fun createRoute(conversationId: String) = "media_gallery/$conversationId"
        }
    }

    /**
     * [conversationId] is the swarm conversation the call is placed from, and is what makes a
     * group call possible: the daemon hosts a group call on the conversation itself
     * (`swarm:<id>`), not on a peer, so the call target cannot be derived from [contactId] alone.
     * Empty for a call placed outside a conversation.
     */
    data class Call(
        val contactId: String,
        val isVideo: Boolean,
        val conversationId: String = ""
    ) : Screen("call/$contactId/$isVideo?conversationId=$conversationId") {
        companion object {
            const val ROUTE = "call/{contactId}/{isVideo}?conversationId={conversationId}"
            fun createRoute(contactId: String, isVideo: Boolean, conversationId: String = "") =
                "call/$contactId/$isVideo?conversationId=$conversationId"
        }
    }

    /** View an existing in-progress call by daemon call ID (from notification tap). */
    data class ViewCall(val callId: String) : Screen("call/view/$callId") {
        companion object {
            const val ROUTE = "call/view/{callId}"
            fun createRoute(callId: String) = "call/view/$callId"
        }
    }

    data object ContactPicker : Screen("contact_picker")
    data object NewConversation : Screen("new_conversation")
    data object AccountSettings : Screen("account_settings") {
        /** Optional `open` argument: a sheet to show at once (TV home cards, plan_tv A3). */
        const val OPEN_SHARE = "share"
        const val OPEN_LINK_DEVICE = "link_device"
        const val PATTERN = "account_settings?open={open}"
        fun createRoute(open: String) = "account_settings?open=$open"
    }
    data object AccountSettingsMedia : Screen("account_settings_media")
    data object AccountSettingsMessages : Screen("account_settings_messages")
    data object AccountSettingsAdvanced : Screen("account_settings_advanced")
    data object AccountSettingsAccount : Screen("account_settings_account")
    data object AccountSettingsCertificates : Screen("account_settings_certificates")
    data object AppSettings : Screen("app_settings")
    data object DebugLogs : Screen("debug_logs")
    data object Recordings : Screen("recordings")
    data object About : Screen("about")
    data object BlockedContacts : Screen("blocked_contacts")
    data object PendingRequests : Screen("pending_requests")
    data object QrScan : Screen("qr_scan")

    data class LocationSharing(val conversationId: String) :
        Screen("location_sharing/$conversationId") {
        companion object {
            const val ROUTE = "location_sharing/{conversationId}"
            fun createRoute(conversationId: String) = "location_sharing/$conversationId"
        }
    }

    /**
     * The collaborative editor. The ids are hex and route-safe; the document's name is free text
     * and travels in [CollabEditor.pendingName] rather than through the route.
     */
    data class CollabEditor(val accountId: String, val conversationId: String, val documentId: String) :
        Screen("collab_editor/$accountId/$conversationId/$documentId") {
        companion object {
            const val ROUTE = "collab_editor/{accountId}/{conversationId}/{documentId}"
            fun createRoute(accountId: String, conversationId: String, documentId: String) =
                "collab_editor/$accountId/$conversationId/$documentId"

            /** The name to title the editor with until the daemon's answer; consumed on open. */
            var pendingName: String = ""
        }
    }

    data object MediaViewer : Screen("media_viewer")
    data object VideoPlayer : Screen("video_player")
    data object SharePicker : Screen("share_picker")

    /** Settings → Extensions (doc/plan_plugin_system.md). */
    data object Extensions : Screen("extensions")

    /**
     * One extension's page. Its root path is a file path, slashes included, so it travels in
     * [pendingRootPath] like [CollabEditor.pendingName] rather than through the route.
     */
    data object ExtensionDetails : Screen("extension_details") {
        var pendingRootPath: String = ""
    }
}
