package net.jami.ui.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import platform.AppKit.NSModalResponseOK
import platform.AppKit.NSOpenPanel
import platform.UniformTypeIdentifiers.UTType

/**
 * NSOpenPanel, filtered by [mimeTypes] the same way the iOS document picker is.
 *
 * The picked file's own path is returned, not a copy: under the App Sandbox the panel grants
 * this process access to the file for as long as it runs, and every caller copies what it keeps
 * (ConversationFacade.sendFile copies a file that is not in our scratch dirs). Returning the
 * original also keeps its real name, which sendFile sends as the display name.
 */
@Composable
actual fun FilePickerEffect(
    show: Boolean,
    mimeTypes: List<String>,
    onFilePicked: (path: String?) -> Unit,
) {
    val currentOnFilePicked by rememberUpdatedState(onFilePicked)

    LaunchedEffect(show) {
        if (!show) return@LaunchedEffect
        val panel = NSOpenPanel.openPanel()
        panel.canChooseFiles = true
        panel.canChooseDirectories = false
        panel.allowsMultipleSelection = false
        panel.allowedContentTypes = contentTypesFor(mimeTypes)
        val path = if (panel.runModal() == NSModalResponseOK) panel.URL?.path else null
        currentOnFilePicked(path)
    }
}

private fun contentTypesFor(mimeTypes: List<String>): List<UTType> {
    val resolved = mutableListOf<UTType>()
    for (raw in mimeTypes) {
        val mime = raw.trim().lowercase()
        if (mime.isEmpty()) continue
        val type = when {
            mime == "*" || mime == "*/*" -> UTType.typeWithIdentifier("public.item")
            mime.endsWith("/*") -> when (mime.substringBefore('/')) {
                "image" -> UTType.typeWithIdentifier("public.image")
                "video" -> UTType.typeWithIdentifier("public.movie")
                "audio" -> UTType.typeWithIdentifier("public.audio")
                "text" -> UTType.typeWithIdentifier("public.text")
                else -> UTType.typeWithIdentifier("public.item")
            }
            // No slash: this is a UTI, not a MIME type.
            !mime.contains('/') -> UTType.typeWithIdentifier(raw)
            else -> UTType.typeWithMIMEType(raw)
        }
        val identifier = type?.identifier ?: continue
        // Dynamic types match nothing on disk; skip them rather than filter everything out.
        if (identifier.startsWith("dyn.")) continue
        if (resolved.none { it.identifier == identifier }) resolved += type
    }
    // Nothing usable in the filter is "show me everything", never "show me nothing".
    if (resolved.isEmpty()) UTType.typeWithIdentifier("public.item")?.let { resolved += it }
    return resolved
}
