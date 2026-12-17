/*
 *  Copyright (C) 2004-2026 Savoir-faire Linux Inc.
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
package net.jami.ui.platform

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.print.PrintAttributes
import android.print.PrintManager
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import net.jami.utils.Log

private const val TAG = "CollabEditorView"

/**
 * The editor page in a WebView, as the reference's `CollabEditorActivity.setUpWebView` does it:
 * served from `https://appassets.androidplatform.net` — the host WebViewAssetLoader reserves,
 * which resolves to nothing, so a request that escapes interception fails instead of leaving
 * the device — with every request answered here.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
actual fun CollabEditorView(
    assets: CollabEditorAssets,
    host: CollabEditorHost,
    onPage: (CollabEditorPage?) -> Unit,
    modifier: Modifier,
    obscured: Boolean,
) {
    val holder = remember { arrayOfNulls<WebView>(1) }
    DisposableEffect(Unit) {
        onDispose {
            onPage(null)
            holder[0]?.destroy()
            holder[0] = null
        }
    }
    AndroidView(
        modifier = modifier,
        factory = { context ->
            // Lets the page be inspected from a desktop Chrome over adb, in a debuggable build.
            if (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
                WebView.setWebContentsDebuggingEnabled(true)
            }
            WebView(context).apply {
                holder[0] = this
                // Compose gives a view it hosts wrap-content layout params. A WebView reads those
                // as "size yourself to your content" and then lays the page out in a viewport of
                // height zero, however tall the view itself is: `height: 100%` and `vh` both
                // resolve to 0, and the editor — a container with `overflow: hidden` — clips its
                // whole text away. The page is as tall as the view, so say so.
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                // A tap must be able to give the page focus, so that the keyboard opens.
                isFocusable = true
                isFocusableInTouchMode = true
                // An editor that shows nothing and takes no taps had no size: say what it got.
                addOnLayoutChangeListener { v, l, t, r, b, ol, ot, or, ob ->
                    if (r - l != or - ol || b - t != ob - ot) Log.d(TAG, "editor laid out ${v.width}x${v.height}")
                }
                configure(this, assets, host)
                onPage(AndroidEditorPage(this))
                loadUrl("https://${CollabEditorAssets.ANDROID_HOST}${CollabEditorAssets.ASSET_PATH}editor.html")
            }
        },
    )
}

@SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
private fun configure(view: WebView, assets: CollabEditorAssets, host: CollabEditorHost) {
    view.settings.apply {
        javaScriptEnabled = true
        // The page is bundled and reaches nothing else. What stops it going anywhere is
        // shouldInterceptRequest below; blockNetworkLoads is not used for that, because it
        // also refuses the requests this application serves.
        allowFileAccess = false
        allowContentAccess = false
        domStorageEnabled = false
        setSupportZoom(false)
        textZoom = 100
    }
    view.setBackgroundColor(Color.TRANSPARENT)
    view.isVerticalScrollBarEnabled = true
    view.addJavascriptInterface(Bridge(host), "JamiBridge")

    view.webViewClient = object : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
            val url = request.url
            if (url.host != CollabEditorAssets.ANDROID_HOST) return denied()
            val path = url.path.orEmpty()
            return when {
                path.startsWith(CollabEditorAssets.ATTACHMENT_PATH) -> serveAttachment(host, url.lastPathSegment)
                path.startsWith(CollabEditorAssets.ASSET_PATH) -> serveAsset(assets, path.removePrefix(CollabEditorAssets.ASSET_PATH))
                else -> null
            } ?: denied()
        }

        override fun onPageFinished(view: WebView, url: String) {
            Log.d(TAG, "editor page finished: $url")
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            Log.e(TAG, "editor ${request.url}: ${error.errorCode} ${error.description}")
        }

        // A document can hold a link to anywhere. Following one inside the editor would leave
        // the user typing into a web page; it belongs to the browser, and only if it is a link.
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val url = request.url
            if (url.host == CollabEditorAssets.ANDROID_HOST) return false
            if (request.isForMainFrame && url.scheme in CollabEditorAssets.OPENABLE_SCHEMES) {
                host.openExternal(url.toString())
            }
            return true
        }
    }
    view.webChromeClient = object : WebChromeClient() {
        override fun onConsoleMessage(message: ConsoleMessage): Boolean {
            Log.d(TAG, "editor: ${message.message()} (${message.lineNumber()})")
            return true
        }
    }
}

/** The answer to anything this application does not serve; null would let the WebView fetch it. */
private fun denied() = WebResourceResponse("text/plain", "utf-8", 403, "Forbidden", emptyMap(), ByteArray(0).inputStream())

/** Only the editor's own files, named explicitly — never a path the page makes up. */
private fun serveAsset(assets: CollabEditorAssets, name: String): WebResourceResponse? {
    val mimeType = assets.mimeTypeOf(name) ?: return null
    val bytes = assets.files[name] ?: return null
    return WebResourceResponse(mimeType, if (mimeType.startsWith("text/")) "utf-8" else null, bytes.inputStream())
}

/** Called on a WebView thread, so the blocking read is on purpose. */
private fun serveAttachment(host: CollabEditorHost, attachmentId: String?): WebResourceResponse? {
    if (attachmentId.isNullOrEmpty()) return null
    val data = host.attachment(attachmentId) ?: return null
    return WebResourceResponse(
        guessImageMimeType(data), null, 200, "OK",
        mapOf("Cache-Control" to "max-age=31536000"),
        data.inputStream(),
    )
}

/** What the page may call. Every method runs on a WebView thread. */
private class Bridge(private val host: CollabEditorHost) {
    @JavascriptInterface fun onReady() {
        Log.d(TAG, "page says it is ready")
        host.onReady()
    }
    @JavascriptInterface fun onUpdate(base64: String) = host.onUpdate(base64)
    @JavascriptInterface fun onAwareness(state: String) = host.onAwareness(state)
    @JavascriptInterface fun onSelection(json: String) = host.onSelection(json)
    @JavascriptInterface fun onLog(message: String) = host.onLog(message)
}

private class AndroidEditorPage(private val view: WebView) : CollabEditorPage {
    private val main = Handler(Looper.getMainLooper())

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    override fun call(function: String, vararg args: String) {
        val script = "window.JamiEditor.$function(${args.joinToString(",")})"
        onMain { view.evaluateJavascript(script, null) }
    }

    // evaluateJavascript already answers with the JSON encoding of the returned value.
    override fun ask(function: String, vararg args: String, then: (String?) -> Unit) {
        val script = "window.JamiEditor.$function(${args.joinToString(",")})"
        onMain { view.evaluateJavascript(script) { then(it) } }
    }

    override fun print(jobName: String): Boolean = try {
        val printManager = view.context.getSystemService(Context.PRINT_SERVICE) as PrintManager
        printManager.print(jobName, view.createPrintDocumentAdapter(jobName), PrintAttributes.Builder().build())
        true
    } catch (e: Exception) {
        Log.e(TAG, "print", e)
        false
    }
}
