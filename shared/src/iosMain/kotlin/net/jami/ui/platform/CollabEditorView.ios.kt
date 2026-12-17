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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.interop.UIKitView
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCSignatureOverride
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import net.jami.utils.Log
import platform.Foundation.NSData
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequest
import platform.Foundation.create
import platform.UIKit.UIColor
import platform.UIKit.UIPrintInteractionController
import platform.UIKit.UIPrintInfo
import platform.UIKit.UIPrintInfoOutputType
import platform.UIKit.viewPrintFormatter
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

/**
 * Defines what the Android WebView gets from `addJavascriptInterface`, before the bundle runs:
 * `window.JamiBridge` with the reference's five methods, each forwarded to the message handler,
 * and the attachment address under this platform's own scheme (WKWebView cannot intercept https).
 * A user script is injected by WebKit itself, so the page's `script-src 'self'` does not apply.
 */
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
    val holder = remember { arrayOfNulls<WKWebView>(1) }

    DisposableEffect(Unit) {
        onDispose {
            onPage(null)
            holder[0]?.let { view ->
                // The content controller retains its handler; break that before letting go.
                view.configuration.userContentController.removeScriptMessageHandlerForName(HANDLER)
                view.navigationDelegate = null
                view.stopLoading()
            }
            holder[0] = null
        }
    }

    UIKitView(
        modifier = modifier,
        factory = {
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
            WKWebView(frame = platform.CoreGraphics.CGRectMake(0.0, 0.0, 0.0, 0.0), configuration = configuration).apply {
                holder[0] = this
                setOpaque(false)
                backgroundColor = UIColor.clearColor
                scrollView.backgroundColor = UIColor.clearColor
                this.navigationDelegate = navDelegate
                onPage(IosEditorPage(this))
                val url = NSURL.URLWithString("${CollabEditorAssets.APPLE_ORIGIN}${CollabEditorAssets.ASSET_PATH}editor.html")!!
                loadRequest(NSURLRequest.requestWithURL(url))
            }
        },
    )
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

private class IosEditorPage(private val view: WKWebView) : CollabEditorPage {
    override fun call(function: String, vararg args: String) {
        view.evaluateJavaScript("window.JamiEditor.$function(${args.joinToString(",")})", completionHandler = null)
    }

    // WKWebView hands back native objects, Android hands back JSON text: stringify in the page
    // so both platforms answer the same JSON.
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

    override fun print(jobName: String): Boolean {
        val controller = UIPrintInteractionController.sharedPrintController
        controller.printInfo = UIPrintInfo.printInfo().apply {
            setJobName(jobName)
            setOutputType(UIPrintInfoOutputType.UIPrintInfoOutputGeneral)
        }
        controller.printFormatter = view.viewPrintFormatter()
        controller.presentAnimated(true, completionHandler = null)
        return true
    }
}

private fun ByteArray.toNSData(): NSData =
    if (isEmpty()) NSData() else usePinned { NSData.create(bytes = it.addressOf(0), length = size.toULong()) }
