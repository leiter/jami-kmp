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
package net.jami.robolectric

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import androidx.tvprovider.media.tv.TvContractCompat
import kotlinx.coroutines.runBlocking
import net.jami.ensureComposeResourceContext
import net.jami.robolectricApplication
import net.jami.services.AndroidConversationShortcuts
import net.jami.services.AndroidTvHomeChannel
import net.jami.services.ConversationShortcut
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The TV home-screen channel (doc/plan_tv.md, A6) against a stand-in for the system's TV
 * provider, which Robolectric does not have: one channel, created once; one program per
 * conversation that opens it; the old programs removed before the new ones go in.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RobolectricTvHomeChannelTest {

    /** Records what the channel writes to `android.media.tv`. */
    class FakeTvProvider : ContentProvider() {
        val inserts = mutableListOf<Pair<Uri, ContentValues>>()
        val deletes = mutableListOf<Uri>()
        private var nextId = 1L
        override fun onCreate() = true
        override fun insert(uri: Uri, values: ContentValues?): Uri {
            inserts += uri to ContentValues(values)
            return Uri.withAppendedPath(uri, (nextId++).toString())
        }
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
            deletes += uri
            return 0
        }
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) =
            if (uri.pathSegments.firstOrNull() == "channel") 1 else 0
        override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
        override fun getType(uri: Uri): String? = null
    }

    private val context get() = requireNotNull(robolectricApplication())

    private fun shortcut(id: String, title: String) = ConversationShortcut("acc", id, title, avatar = null)

    @Test
    fun publishesOneChannelAndAProgramPerConversation() = runBlocking {
        ensureComposeResourceContext() // the channel name comes from Res.string
        val provider = Robolectric.buildContentProvider(FakeTvProvider::class.java)
            .create(TvContractCompat.AUTHORITY).get()
        val channel = AndroidTvHomeChannel(context)

        channel.publish(listOf(shortcut("c1", "Alice"), shortcut("c2", "Bob")))
        channel.awaitIdle()

        val channels = provider.inserts.filter { it.first == TvContractCompat.Channels.CONTENT_URI }
        val programs = provider.inserts.filter { it.first == TvContractCompat.PreviewPrograms.CONTENT_URI }
        assertEquals(1, channels.size)
        assertEquals(listOf("Alice", "Bob"), programs.map { it.second.getAsString(TvContractCompat.PreviewPrograms.COLUMN_TITLE) })
        val opens = Intent.parseUri(
            programs[1].second.getAsString(TvContractCompat.PreviewPrograms.COLUMN_INTENT_URI), Intent.URI_INTENT_SCHEME,
        )
        assertEquals("c2", opens.getStringExtra(AndroidConversationShortcuts.EXTRA_CONVERSATION_ID))
        assertEquals(context.packageName, opens.`package`)

        // Again: the known channel is reused, and its old programs go first.
        provider.inserts.clear()
        channel.publish(listOf(shortcut("c2", "Bob")))
        channel.awaitIdle()
        assertTrue(provider.inserts.none { it.first == TvContractCompat.Channels.CONTENT_URI })
        assertEquals(1, provider.inserts.size)
        assertTrue(provider.deletes.isNotEmpty())
    }
}
