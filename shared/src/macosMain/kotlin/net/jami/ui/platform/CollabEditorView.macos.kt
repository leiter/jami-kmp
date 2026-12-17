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
@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package net.jami.ui.platform

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.useContents
import kotlinx.cinterop.usePinned
import net.jami.utils.Log
import platform.AppKit.NSApp
import platform.AppKit.NSPrintInfo
import platform.AppKit.NSView
import platform.AppKit.NSWindow
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSData
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSNumber
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequest
import platform.Foundation.create
import platform.Foundation.setValue
import platform.WebKit.WKNavigationAction
import platform.WebKit.WKNavigationActionPolicy
import platform.WebKit.WKNavigationDelegateProtocol
import platform.WebKit.WKNavigationTypeLinkActivated
import platform.WebKit.WKScriptMessage
import platform.WebKit.WKScriptMessageHandlerProtocol
import platform.WebKit.WKURLSchemeHandlerProtocol
import platform.WebKit.WKURLSchemeTaskProtocol
import platform.WebKit.WKUserContentController
import platform.WebKit.WKUserScript
import platform.WebKit.WKUserScriptInjectionTime
import platform.WebKit.WKWebView
import platform.WebKit.WKWebViewConfiguration
import platform.darwin.NSObject

private const val TAG = "CollabEditorView"
private const val HANDLER = "JamiBridge"

/** As on iOS: `window.JamiBridge` and the attachment address, defined before the bundle runs. */
private val BOOTSTRAP = """
    (function () {
      var h = window.webkit.messageHandlers.$HANDLER;
      function post(fn, arg) { h.postMessage({ fn: fn, arg: arg === undefined ? '' : String(arg) }); }
      window.JAMI_ATTACHMENT_BASE = '${CollabEditorAssets.APPLE_ORIGIN}${CollabEditorAssets.ATTACHMENT_PATH}';
      window.JamiBridge = {
        onReady: function () { post('onReady'); },
        onUpdate: function (b) { post('onUpdate', b); },
        onAwareness: function (s) { post('onAwareness', s); },
        onSelection: function (j) { post('onSelection', j); },
        onLog: function (m) { post('onLog', m); }
      };
    })();
""".trimIndent()

/**
 * The editor page in a WKWebView, as on iOS. Compose for macOS has no `UIKitView` counterpart,
 * so the web view is added to the window's content view, above the Compose canvas, and kept on
 * the rectangle this composable occupies (doc/plan_macos.md → M7). Being on top of everything
 * Compose draws, it is hidden while [obscured] — a menu or dialog is over the editor.
 */
@Composable
actual fun CollabEditorView(
    assets: CollabEditorAssets,
    host: CollabEditorHost,
    onPage: (CollabEditorPage?) -> Unit,
    modifier: Modifier,
    obscured: Boolean,
) {
    val schemeHandler = remember(assets, host) { SchemeHandler(assets, host) }
    val messageHandler = remember(host) { MessageHandler(host) }
    val navDelegate = remember(host) { NavigationDelegate(host) }
    val density = LocalDensity.current.density
    var bounds by remember { mutableStateOf<Rect?>(null) }

    val webView = remember {
        val controller = WKUserContentController()
        controller.addUserScript(
            WKUserScript(
                source = BOOTSTRAP,
                injectionTime = WKUserScriptInjectionTime.WKUserScriptInjectionTimeAtDocumentStart,
                forMainFrameOnly = true,
            )
        )
        controller.addScriptMessageHandler(messageHandler, name = HANDLER)
        val configuration = WKWebViewConfiguration().apply {
            userContentController = controller
            setURLSchemeHandler(schemeHandler, forURLScheme = CollabEditorAssets.APPLE_SCHEME)
        }
        WKWebView(frame = CGRectMake(0.0, 0.0, 0.0, 0.0), configuration = configuration).apply {
            // Transparent like the iOS view, so the page sits on the app's own background.
            runCatching { setValue(NSNumber(bool = false), forKey = "drawsBackground") }
            navigationDelegate = navDelegate
            setHidden(true)
        }
    }

    DisposableEffect(webView) {
        val window = composeWindow()
        val content = window?.contentView
        if (content == null) {
            Log.w(TAG, "no window to put the editor in")
        } else {
            content.addSubview(webView)
            onPage(MacEditorPage(webView))
            val url = NSURL.URLWithString("${CollabEditorAssets.APPLE_ORIGIN}${CollabEditorAssets.ASSET_PATH}editor.html")!!
            webView.loadRequest(NSURLRequest.requestWithURL(url))
        }
        onDispose {
            onPage(null)
            // The content controller retains its handler; break that before letting go.
            webView.configuration.userContentController.removeScriptMessageHandlerForName(HANDLER)
            webView.navigationDelegate = null
            webView.stopLoading()
            webView.removeFromSuperview()
        }
    }

    LaunchedEffect(bounds, obscured, density) {
        val rect = bounds
        val content = webView.superview
        if (rect == null || content == null || rect.width <= 0f || rect.height <= 0f) {
            webView.setHidden(true)
            return@LaunchedEffect
        }
        webView.setFrame(toViewFrame(rect, density, content))
        webView.setHidden(obscured)
        if (obscured && webView.window?.firstResponder == webView) webView.window?.makeFirstResponder(null)
    }

    // The space the page covers; what the user sees there is the web view above it.
    Box(modifier.onGloballyPositioned { bounds = it.boundsInWindow() })
}

/** Compose's window: the key one, else the main one, else the first the app has. */
private fun composeWindow(): NSWindow? {
    val app = NSApp ?: return null
    return app.keyWindow ?: app.mainWindow ?: app.windows.firstOrNull() as? NSWindow
}

/**
 * Compose's window coordinates are pixels from the top left; an NSView frame is points in its
 * superview, from the bottom left unless the view is flipped.
 */
private fun toViewFrame(rect: Rect, density: Float, content: NSView) = run {
    val x = rect.left / density.toDouble()
    val top = rect.top / density.toDouble()
    val width = rect.width / density.toDouble()
    val height = rect.height / density.toDouble()
    val contentHeight = content.bounds.useContents { size.height }
    val y = if (content.isFlipped()) top else contentHeight - top - height
    CGRectMake(x, y, width, height)
}

/** Answers every request of the page from memory; anything not the editor's is refused. */
private class SchemeHandler(
    private val assets: CollabEditorAssets,
    private val host: CollabEditorHost,
) : NSObject(), WKURLSchemeHandlerProtocol {

    @ObjCSignatureOverride
    override fun webView(webView: WKWebView, startURLSchemeTask: WKURLSchemeTaskProtocol) {
        val url = startURLSchemeTask.request.URL ?: return
        val path = url.path.orEmpty()
        val answer: Pair<String, ByteArray>? = when {
            url.host != "app" -> null
            path.startsWith(CollabEditorAssets.ASSET_PATH) -> {
                val name = path.removePrefix(CollabEditorAssets.ASSET_PATH)
                val mime = assets.mimeTypeOf(name)
                val bytes = assets.files[name]
                if (mime != null && bytes != null) mime to bytes else null
            }
            path.startsWith(CollabEditorAssets.ATTACHMENT_PATH) -> {
                val id = url.lastPathComponent.orEmpty()
                host.attachment(id)?.let { guessImageMimeType(it) to it }
            }
            else -> null
        }
        val (status, mime, bytes) = if (answer != null) Triple(200L, answer.first, answer.second)
        else Triple(403L, "text/plain", ByteArray(0))
        val response = NSHTTPURLResponse(
            uRL = url,
            statusCode = status,
            HTTPVersion = "HTTP/1.1",
            headerFields = mapOf<Any?, Any?>(
                "Content-Type" to (if (mime.startsWith("text/")) "$mime; charset=utf-8" else mime),
                "Content-Length" to bytes.size.toString(),
            ),
        )
        try {
            startURLSchemeTask.didReceiveResponse(response)
            startURLSchemeTask.didReceiveData(bytes.toNSData())
            startURLSchemeTask.didFinish()
        } catch (e: Throwable) {
            // A task stopped by WebKit throws on use; there is nobody left to answer.
            Log.w(TAG, "scheme task: ${e.message}")
        }
    }

    @ObjCSignatureOverride
    override fun webView(webView: WKWebView, stopURLSchemeTask: WKURLSchemeTaskProtocol) {
        // Every answer is synchronous; nothing is in flight to stop.
    }
}

private class MessageHandler(private val host: CollabEditorHost) : NSObject(), WKScriptMessageHandlerProtocol {
    override fun userContentController(userContentController: WKUserContentController, didReceiveScriptMessage: WKScriptMessage) {
        val body = didReceiveScriptMessage.body as? Map<*, *> ?: return
        val arg = body["arg"] as? String ?: ""
        when (body["fn"] as? String) {
            "onReady" -> host.onReady()
            "onUpdate" -> host.onUpdate(arg)
            "onAwareness" -> host.onAwareness(arg)
            "onSelection" -> host.onSelection(arg)
            "onLog" -> host.onLog(arg)
        }
    }
}

/** Links in a document open outside the editor, and only if they are links. */
private class NavigationDelegate(private val host: CollabEditorHost) : NSObject(), WKNavigationDelegateProtocol {
    @ObjCSignatureOverride
    override fun webView(
        webView: WKWebView,
        decidePolicyForNavigationAction: WKNavigationAction,
        decisionHandler: (WKNavigationActionPolicy) -> Unit,
    ) {
        val url = decidePolicyForNavigationAction.request.URL
        if (url?.scheme == CollabEditorAssets.APPLE_SCHEME) {
            decisionHandler(WKNavigationActionPolicy.WKNavigationActionPolicyAllow)
            return
        }
        if (url != null &&
            decidePolicyForNavigationAction.navigationType == WKNavigationTypeLinkActivated &&
            url.scheme in CollabEditorAssets.OPENABLE_SCHEMES
        ) {
            url.absoluteString?.let(host::openExternal)
        }
        decisionHandler(WKNavigationActionPolicy.WKNavigationActionPolicyCancel)
    }
}

private class MacEditorPage(private val view: WKWebView) : CollabEditorPage {
    override fun call(function: String, vararg args: String) {
        view.evaluateJavaScript("window.JamiEditor.$function(${args.joinToString(",")})", completionHandler = null)
    }

    // Stringified in the page so every platform answers the same JSON (see the iOS view).
    override fun ask(function: String, vararg args: String, then: (String?) -> Unit) {
        view.evaluateJavaScript("JSON.stringify(window.JamiEditor.$function(${args.joinToString(",")}))") { result, error ->
            if (error != null) {
                Log.w(TAG, "ask $function: ${error.localizedDescription}")
                then(null)
            } else {
                then(result as? String ?: "null")
            }
        }
    }

    /** The system print panel, whose PDF button is the export. */
    override fun print(jobName: String): Boolean {
        val window = view.window ?: return false
        val operation = view.printOperationWithPrintInfo(NSPrintInfo.sharedPrintInfo)
        operation.jobTitle = jobName
        // WKWebView prints blank pages unless the operation's view has a size of its own.
        operation.view?.setFrame(view.bounds)
        operation.runOperationModalForWindow(window, delegate = null, didRunSelector = null, contextInfo = null)
        return true
    }
}

private fun ByteArray.toNSData(): NSData =
    if (isEmpty()) NSData() else usePinned { NSData.create(bytes = it.addressOf(0), length = size.toULong()) }
