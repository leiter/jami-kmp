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

import android.annotation.SuppressLint
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.core.content.FileProvider
import androidx.tvprovider.media.tv.Channel
import androidx.tvprovider.media.tv.ChannelLogoUtils
import androidx.tvprovider.media.tv.PreviewProgram
import androidx.tvprovider.media.tv.TvContractCompat
import jami_kmp.shared.generated.resources.Res
import jami_kmp.shared.generated.resources.navigation_item_conversation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import net.jami.utils.Log
import org.jetbrains.compose.resources.getString
import java.io.File

/**
 * The "Conversations" channel on the Android TV home screen (doc/plan_tv.md, A6), after the
 * reference's `MainFragment.createHomeChannel` / `buildProgram`: one preview channel, created
 * once and kept by id, with one program per recent conversation. Selecting a program opens the
 * conversation through the same intent as a launcher shortcut
 * ([AndroidConversationShortcuts.conversationIntent]).
 *
 * The posters are the avatars, written to `cache/tv_channel/` and handed to the launcher through
 * the app's FileProvider with a read grant, as the reference does. A conversation without a
 * picture gets no poster; the launcher then shows its title.
 */
class AndroidTvHomeChannel(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private val prefs by lazy { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }

    /** Replaces the channel's programs; a newer call cancels one still running. */
    fun publish(shortcuts: List<ConversationShortcut>) {
        job?.cancel()
        job = scope.launch {
            try {
                val channelId = channelId()
                val resolver = context.contentResolver
                resolver.delete(TvContractCompat.buildPreviewProgramsUriForChannel(channelId), null, null)
                val dir = File(context.cacheDir, "tv_channel").apply { mkdirs() }
                dir.listFiles()?.forEach { it.delete() }
                val launcher = launcherPackage()
                shortcuts.forEachIndexed { index, shortcut ->
                    resolver.insert(
                        TvContractCompat.PreviewPrograms.CONTENT_URI,
                        program(channelId, index, shortcut, dir, launcher).toContentValues(),
                    )
                }
            } catch (e: Exception) {
                // No TV provider (a TV without the home-screen channels) or a refusing launcher:
                // a convenience, never worth a crash.
                Log.w(TAG, "Unable to update the TV home channel", e)
            }
        }
    }

    /** Tests: waits for the last [publish] or [clear] to finish. */
    internal suspend fun awaitIdle() { job?.join() }

    fun clear() {
        job?.cancel()
        job = scope.launch {
            try {
                val channelId = prefs.getLong(KEY_CHANNEL, -1)
                if (channelId != -1L) {
                    context.contentResolver.delete(
                        TvContractCompat.buildPreviewProgramsUriForChannel(channelId), null, null,
                    )
                }
            } catch (e: Exception) {
                Log.w(TAG, "Unable to clear the TV home channel", e)
            }
        }
    }

    private suspend fun channelId(): Long {
        val channel = Channel.Builder()
            .setType(TvContractCompat.Channels.TYPE_PREVIEW)
            .setDisplayName(getString(Res.string.navigation_item_conversation))
            .setAppLinkIntent(context.packageManager.getLaunchIntentForPackage(context.packageName) ?: Intent())
            .build()
        val resolver = context.contentResolver
        val known = prefs.getLong(KEY_CHANNEL, -1)
        if (known != -1L) {
            // Updated rather than recreated: the name follows the app language.
            if (resolver.update(TvContractCompat.buildChannelUri(known), channel.toContentValues(), null, null) > 0) {
                return known
            }
        }
        val uri = requireNotNull(resolver.insert(TvContractCompat.Channels.CONTENT_URI, channel.toContentValues()))
        val id = ContentUris.parseId(uri)
        prefs.edit().putLong(KEY_CHANNEL, id).apply()
        // The logo is decoration: a failure here must not cost the channel its programs.
        runCatching {
            val icon = context.applicationInfo.loadIcon(context.packageManager)
            val bitmap = Bitmap.createBitmap(LOGO_SIZE, LOGO_SIZE, Bitmap.Config.ARGB_8888)
            icon.setBounds(0, 0, LOGO_SIZE, LOGO_SIZE)
            icon.draw(android.graphics.Canvas(bitmap))
            ChannelLogoUtils.storeChannelLogo(context, id, bitmap)
        }.onFailure { Log.w(TAG, "Unable to store the channel logo", it) }
        // The first channel of an app is shown by default; asking keeps the system's own rule.
        TvContractCompat.requestChannelBrowsable(context, id)
        return id
    }

    @SuppressLint("RestrictedApi")
    private fun program(
        channelId: Long,
        index: Int,
        shortcut: ConversationShortcut,
        dir: File,
        launcher: String?,
    ): PreviewProgram {
        val builder = PreviewProgram.Builder()
            .setChannelId(channelId)
            .setType(TvContractCompat.PreviewPrograms.TYPE_CLIP)
            .setTitle(shortcut.title.ifBlank { shortcut.conversationId.take(8) })
            .setIntent(AndroidConversationShortcuts.conversationIntent(context, shortcut))
            .setInternalProviderId(shortcut.conversationId)
            .setWeight(Int.MAX_VALUE - index) // most recent first
        poster(shortcut, dir, launcher)?.let { uri ->
            builder.setPosterArtAspectRatio(TvContractCompat.PreviewPrograms.ASPECT_RATIO_1_1)
                .setPosterArtUri(uri)
        }
        return builder.build()
    }

    private fun poster(shortcut: ConversationShortcut, dir: File, launcher: String?): android.net.Uri? {
        val bytes = shortcut.avatar ?: return null
        return try {
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
            val file = File(dir, "${shortcut.conversationId}.png")
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            if (launcher != null) {
                context.grantUriPermission(launcher, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            uri
        } catch (e: Exception) {
            Log.w(TAG, "Unable to write a channel poster", e)
            null
        }
    }

    private fun launcherPackage(): String? = context.packageManager.resolveActivity(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
        PackageManager.MATCH_DEFAULT_ONLY,
    )?.activityInfo?.packageName

    private companion object {
        const val TAG = "TvHomeChannel"
        const val PREFS = "tv_channels"
        const val KEY_CHANNEL = "conversations"
        const val LOGO_SIZE = 192
    }
}
