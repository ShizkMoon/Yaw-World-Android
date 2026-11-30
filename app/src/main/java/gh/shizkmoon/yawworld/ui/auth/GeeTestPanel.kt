package gh.shizkmoon.yawworld.ui.auth

import gh.shizkmoon.yawworld.data.diagnostics.DiagnosticsLog
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.PixelCopy
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewClientCompat
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import gh.shizkmoon.yawworld.BuildConfig
import gh.shizkmoon.yawworld.data.auth.GeeTestConfig
import gh.shizkmoon.yawworld.data.auth.GeeTestDrag
import gh.shizkmoon.yawworld.data.auth.GeeTestOutcome
import gh.shizkmoon.yawworld.data.auth.GeeTestRetryMachine
import gh.shizkmoon.yawworld.data.auth.GeeTestRetryState
import gh.shizkmoon.yawworld.data.auth.GeeTestSettings
import java.io.ByteArrayOutputStream

/**
 * The GeeTest v4 challenge floating over the login screen: the dialog hosts only the captcha
 * widget itself, the way the official SDK's `bind` product presents it — no outer card, no title
 * bar, no embedded switch. The dialog surface is transparent and the touch-outside area keeps
 * the login screen visible behind it.
 *
 * The page still owns the challenge UI and posts its result through `JSInterface.gt4Notify`.
 * Automation is split: JS measures the notch inside the page, native injects the drag as real
 * touch events (the SDK ignores untrusted pointer events), and failures reload the page up to
 * [GeeTestRetryState.DEFAULT_MAX_ATTEMPTS] times before the manual slider takes over. The
 * automation switch lives on the 我的 page ([GeeTestSettings]); a challenge here is never
 * accompanied by in-panel controls.
 *
 * The panel opens only while the login chain is waiting for the challenge (see
 * [GeeTestLauncher]); its outcome — solved, failed, dismissed — completes that wait exactly
 * once. Tapping outside cancels the pending login, the same exit the old activity's back
 * gesture offered.
 */
@Composable
internal fun GeeTestPanel(
    settings: GeeTestSettings,
    onOutcome: (GeeTestOutcome) -> Unit,
) {
    val appContext = LocalContext.current.applicationContext
    val holder = remember { GeeTestPanelHolder(appContext, settings) }
    Dialog(
        onDismissRequest = { holder.reportCancelled() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnClickOutside = true,
        ),
    ) {
        // The theme this dialog window is created with enables the platform background dim
        // (`FloatingDialogWindowTheme` → `backgroundDimEnabled`), and stacked over the page's own
        // mask it produced a twice-dark screen with a hard rectangle edge where the WebView ended.
        // One dim is enough and the page owns it, so clear the platform's.
        val dialogWindow = (LocalView.current.parent as? DialogWindowProvider)?.window
        DisposableEffect(dialogWindow) {
            val previous = dialogWindow?.attributes?.dimAmount ?: 0f
            if (dialogWindow != null) {
                dialogWindow.setDimAmount(0f)
                dialogWindow.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            }
            onDispose {
                if (dialogWindow != null) {
                    dialogWindow.setDimAmount(previous)
                }
            }
        }
        // Full-screen and transparent: the page's own mask now covers the whole window, so what
        // the user sees is exactly what the official bind product shows.
        Box(
            modifier = Modifier.fillMaxSize().testTag("geetest_screen"),
            contentAlignment = Alignment.Center,
        ) {
            GeeTestChallengeView(holder = holder, onOutcome = onOutcome)
        }
    }
}

@Composable
private fun GeeTestChallengeView(
    holder: GeeTestPanelHolder,
    onOutcome: (GeeTestOutcome) -> Unit,
) {
    holder.onOutcome = onOutcome

    // First composition only: attach() resets the retry state and reloads the challenge, so it
    // must not run again on the recompositions the status line and attempt label cause.
    LaunchedEffect(Unit) { holder.attach() }
    DisposableEffect(Unit) { onDispose { holder.releaseWebView() } }

    AndroidView(
        factory = { holder.webViewFactory() },
        modifier = Modifier.fillMaxSize(),
    )
}

/**
 * Everything the challenge needs that must survive recomposition: the WebView itself, the retry
 * state and the mutable UI fields the WebView callbacks write. Compose state fields let the
 * panel body read them; plain fields back the non-UI bookkeeping.
 *
 * Lives as long as the login screen's composition. `attach()` on first composition and
 * `releaseWebView()` on `onDisposed` of the launcher bracket the panel's lifetime.
 */
internal class GeeTestPanelHolder(private val context: Context, private val settings: GeeTestSettings) {
    private val retry = GeeTestRetryState()

    var phase by mutableStateOf(ChallengePhase.Required)
    var failureMessage by mutableStateOf("")
    var statusLine by mutableStateOf("")
    var attemptLabel by mutableStateOf("")
    var autoSolve by mutableStateOf(settings.autoSolve.value)

    var onOutcome: ((GeeTestOutcome) -> Unit)? = null

    val webViewFactory: () -> WebView = { createWebView() }

    private var resultSent = false
    private var solving = false
    private var retryWatchdog: Runnable? = null
    private var pageWidthCss = 0f
    private var liveSliceX = -1f
    private val mainHandler = Handler(Looper.getMainLooper())
    private var webView: WebView? = null

    /** Debug builds can automate the slider; release always leaves the drag to the user. */
    val autoSolveAvailable: Boolean
        get() = settings.automationAvailable

    private val assetLoader by lazy {
        WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(context))
            .build()
    }

    /** Runs once per visible panel; a challenge that was left mid-flight starts over. */
    fun attach() {
        resultSent = false
        retry.reset()
        autoSolve = settings.autoSolve.value
        if (!autoSolve) retry.handOverToUser()
        reloadChallenge()
    }

    fun releaseWebView() {
        cancelWatchdog()
        webView?.let { view ->
            view.removeJavascriptInterface("JSInterface")
            view.stopLoading()
            view.destroy()
        }
        webView = null
    }

    /** The only exit that does not hand a result back: cancel the pending login. */
    fun reportCancelled() {
        if (!resultSent) {
            resultSent = true
            onOutcome?.invoke(GeeTestOutcome.Cancelled)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(): WebView = WebView(context).apply {
        webView = this
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.loadsImagesAutomatically = true
        settings.builtInZoomControls = false
        settings.displayZoomControls = false
        settings.javaScriptCanOpenWindowsAutomatically = false
        settings.setSupportMultipleWindows(false)
        if (BuildConfig.DEBUG) {
            WebView.setWebContentsDebuggingEnabled(true)
        }
        // Transparent: the login screen shows through around the widget box, like the official
        // bind product. The page's own body margin is 0, so nothing else paints here.
        setBackgroundColor(Color.TRANSPARENT)
        // 去掉默认 UA 里的 "; wv" 标记，避免 GeeTest 将 WebView 识别为裸 WebView。
        settings.userAgentString = settings.userAgentString
            ?.replace("; wv", "")
            ?.replace(" wv", "")
        webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                DiagnosticsLog.i(
                    "GeeTestWeb",
                    "${message.message()} @ ${message.sourceId()}:${message.lineNumber()}",
                )
                return true
            }
        }
        webViewClient = object : WebViewClientCompat() {
            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest,
            ): WebResourceResponse? = assetLoader.shouldInterceptRequest(request.url)

            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest,
            ): Boolean = false
        }
        addJavascriptInterface(Bridge(), "JSInterface")

        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
        loadUrl(pageUrl())
    }

    private fun pageUrl(): String {
        val config = JsonObject().apply {
            addProperty("captchaId", GeeTestConfig.CAPTCHA_ID)
            addProperty("product", "bind")
            addProperty("language", GeeTestConfig.LANGUAGE)
            addProperty("timeout", GeeTestConfig.TIMEOUT_MILLIS)
            // No bundled spinner — the page's own placeholder shows while the challenge loads.
        }
        return "https://appassets.androidplatform.net/assets/gt4-index.html" +
            "?x=${Uri.encode(config.toString())}"
    }

    fun applyAutoSolve(enabled: Boolean) {
        autoSolve = enabled
        settings.setAutoSolve(enabled)
        if (!enabled) {
            retry.handOverToUser()
            statusLine = "手动模式：请自己拖动滑块"
            updateAttemptLabel()
            reloadChallenge()
        } else {
            retry.reset()
            statusLine = "自动模式：正在重试"
            updateAttemptLabel()
            reloadChallenge()
        }
    }

    fun reloadChallenge() {
        cancelWatchdog()
        solving = false
        phase = ChallengePhase.Required
        failureMessage = ""
        webView?.loadUrl(pageUrl())
    }

    private fun handleBridgeMessage(raw: String) {
        if (resultSent) return
        val message = runCatching {
            JsonParser.parseString(raw).asJsonObject
        }.getOrNull() ?: return
        when (message.stringValue("type")) {
            "get" -> Unit
            "ready" -> onChallengeReady()
            "result" -> onChallengeSolved(message.getAsJsonObject("data"))
            "close" -> reportCancelled()
            "error", "fail" -> onChallengeFailed(describeFailure(message.getAsJsonObject("data")))
        }
    }

    private fun onChallengeReady() {
        // The SDK fires onReady again after a refresh/box reset within the same page load; that is
        // not a new attempt, it just re-opens the panel for the challenge we are already solving.
        val step = if (solving) {
            GeeTestRetryMachine.Step(reload = false, settled = false)
        } else {
            GeeTestRetryMachine.onChallengeReady(retry, autoSolve)
        }
        updateAttemptLabel()
        val view = webView ?: return
        // The box starts closed; open it first, then either drag it ourselves or leave it to the user.
        view.evaluateJavascript("window.captchaObj && window.captchaObj.showCaptcha()") {
            DiagnosticsLog.i(TAG, "showCaptcha=$it")
        }
        if (step.settled) {
            phase = ChallengePhase.Required
            statusLine = "手动模式：请自己拖动滑块"
            return
        }
        phase = ChallengePhase.Verifying
        statusLine = "正在自动完成滑块"
        if (!solving) startAutoSolve()
    }

    private fun onChallengeSolved(data: JsonObject?) {
        if (data == null) {
            phase = ChallengePhase.Failed
            failureMessage = "验证码未返回结果"
            return
        }
        cancelWatchdog()
        solving = false
        phase = ChallengePhase.Verifying
        resultSent = true
        statusLine = "验证通过"
        DiagnosticsLog.i(TAG, "solved; attempts=${retry.attempts}")
        onOutcome?.invoke(GeeTestOutcome.Completed(data.toString()))
    }

    private fun onChallengeFailed(reason: String) {
        if (resultSent) return
        DiagnosticsLog.i(TAG, "attempt ${retry.attempts} rejected: $reason auto=$autoSolve")
        cancelWatchdog()
        solving = false
        val step = GeeTestRetryMachine.onAttemptFailed(retry, autoSolve)
        updateAttemptLabel()
        if (step.reload) {
            statusLine = "自动验证未通过，正在重试（$reason）"
            reloadChallenge()
        } else {
            phase = ChallengePhase.Failed
            failureMessage = if (retry.isManual) {
                reason
            } else {
                "自动验证失败，请手动拖动滑块（$reason）"
            }
        }
    }

    private fun startAutoSolve() {
        val view = webView ?: return
        if (solving) {
            DiagnosticsLog.i(TAG, "solve already running")
            return
        }
        DiagnosticsLog.i(TAG, "solve start attempt=${retry.attempts} auto=$autoSolve")
        solving = true
        loadHelpers(view) {
            DiagnosticsLog.i(TAG, "helpers loaded")
            // The challenge plays an intro animation (slice parked at the right edge, slides back).
            // The SDK drops pointer input until it ends, so wait for the slice to stop first.
            view.evaluateJavascript("window.__gt4auto.waitSettled({timeoutMs:12000});\"waiting\"") {
                DiagnosticsLog.i(TAG, "waiting for slice to settle")
            }
        }
    }

    /** Slice stopped moving; the challenge now accepts input, so measure and drag. */
    private fun onSliceSettled() {
        if (!solving) return
        val view = webView ?: return
        DiagnosticsLog.i(TAG, "slice settled")
        // measure() is async; evaluateJavascript cannot await a Promise, so the page reports
        // through JSInterface.gt4AutoReport once it has an answer.
        view.evaluateJavascript("window.__gt4auto.measure({timeoutMs:6000});\"started\"") {
            DiagnosticsLog.i(TAG, "measure started")
        }
    }

    private fun onMeasureReported(result: JsonObject) {
        if (!solving) return
        val view = webView ?: return
        if (!result.bool("ok")) {
            val reason = result.stringValue("reason") ?: "measure-failed"
            DiagnosticsLog.i(
                TAG,
                "measure unsupported: $reason shape=${result.float("score")}" +
                    " gap=${result.float("gapX").toInt()},${result.float("gapY").toInt()}" +
                    " expectedY=${result.float("expectedY")} fill=${result.float("fill")}",
            )
            when (reason) {
                "canvas-tainted", "no-image-url" -> measureFromScreenshot()
                else -> failAttempt("无法定位缺口（$reason）")
            }
            return
        }
        attemptDrag(view, result, viewScale(view))
    }

    /**
     * Injects one drag using the measured geometry.
     *
     * The SDK nudges the slice by a random few px when the press lands (anti-bot "decoy"), so the
     * drag overshoots by that measured delta and is then brought back onto the notch with a slow
     * settling move. If the drag passes, `onSolved` fires before the correction would.
     */
    private fun attemptDrag(view: WebView, m: JsonObject, scale: Float) {
        // measure() reports the handle centre in CSS px (btnX/btnY are already the centre).
        val cx = m.float("btnX") * scale
        val cy = m.float("btnY") * scale
        if (m.float("btnW") <= 0f) {
            failAttempt("页面未返回滑块位置")
            return
        }
        // Absolute page-CSS x the slice's left edge has to reach: the notch the SDK cut out of the
        // background. (gapX alone is an image-pixel offset and is not comparable to element x.)
        val targetCss = if (m.float("bgX") > 0f && m.float("scale") > 0f) {
            GeeTestDrag.notchTargetCss(
                bgLeftCss = m.float("bgX"),
                imageScale = m.float("scale"),
                notchImageX = m.float("gapX"),
            )
        } else {
            // Older page reports only carry the absolute notch position.
            m.float("notchLeft")
        }
        val dx = GeeTestDrag.dragDistanceTo(targetCss, m.float("sliceX"), scale)
        DiagnosticsLog.i(
            TAG,
            "attempt=${retry.attempts} gap=${m.float("gapX").toInt()},${m.float("gapY").toInt()}" +
                " expectedY=${m.float("expectedY")} shape=${m.float("score")}" +
                " fill=${m.float("fill")} notch=${m.float("notchLeft")} sliceX=${m.float("sliceX")} " +
                "target=${"%.1f".format(targetCss)} dx=${dx.toInt()} " +
                "scale=$scale start=$cx,$cy",
        )
        statusLine = "自动拖动中（第 ${retry.attempts} 次）"
        liveSliceX = m.float("sliceX")
        view.evaluateJavascript("window.__gt4auto.watchSlice();\"ok\"", null)
        armWatchdog()
        GeeTestTouchInjector(view).drag(
            startX = cx,
            startY = cy,
            remainingCss = {
                val left = liveSliceX
                DiagnosticsLog.i(TAG, "approach sliceX=$left target=$targetCss")
                // Negative means the slice overshot; the injector releases instead of pulling back.
                targetCss - left
            },
            scale = viewScale(view),
        ) {
            // The page may be reloading by now; a failed cleanup must not skip the watchdog.
            view.evaluateJavascript(
                "window.__gt4auto && window.__gt4auto.stopWatch();\"ok\"",
                null,
            )
        }
    }

    /**
     * Evaluates the local helper assets inline, one after the other. Appending <script> tags would
     * work too, but their load is asynchronous and `measure()` would race ahead of `__gt4auto`.
     */
    private fun loadHelpers(view: WebView, onLoaded: () -> Unit) {
        val sources = runCatching {
            HELPER_ASSETS.map { name ->
                context.assets.open(name).bufferedReader().use { it.readText() }
            }
        }.getOrElse { error ->
            DiagnosticsLog.e(TAG, "helper asset read failed: ${error.message}")
            onLoaded()
            return
        }
        var index = 0
        fun next() {
            if (index >= sources.size) {
                onLoaded()
                return
            }
            view.evaluateJavascript(sources[index]) { next() }
            index += 1
        }
        next()
    }

    /** Watchdog: a drag that never produces a result must not leave the page stuck. */
    private fun armWatchdog() {
        cancelWatchdog()
        val runnable = Runnable {
            DiagnosticsLog.i(TAG, "attempt ${retry.attempts} timed out")
            failAttempt("自动拖动未通过")
        }
        retryWatchdog = runnable
        mainHandler.postDelayed(runnable, GeeTestRetryState.DEFAULT_TIMEOUT_MILLIS)
    }

    private fun cancelWatchdog() {
        retryWatchdog?.let { mainHandler.removeCallbacks(it) }
        retryWatchdog = null
    }

    private fun failAttempt(reason: String) {
        DiagnosticsLog.i(TAG, "attempt ${retry.attempts} failed: $reason")
        onChallengeFailed(reason)
    }

    private fun updateAttemptLabel() {
        attemptLabel = when (retry.status) {
            GeeTestRetryState.Status.Idle -> ""
            GeeTestRetryState.Status.Manual -> "手动"
            GeeTestRetryState.Status.Exhausted -> "已用 ${retry.attempts}/${retry.maxAttempts} 次"
            else -> "第 ${retry.attempts}/${retry.maxAttempts} 次"
        }
    }

    private fun viewScale(view: WebView): Float {
        val cssWidth = pageWidthCss.takeIf { it > 0f } ?: return view.resources.displayMetrics.density
        return GeeTestDrag.viewScale(view.width, cssWidth)
    }

    /**
     * Fallback used only when the page cannot read its own images: capture the window with
     * PixelCopy, hand the raw RGBA rows back to the page, and let gt4-measure.js find the notch.
     * No file is written; the only synthesised input is the injected drag itself.
     *
     * Never reached in the dialog so far (the page's canvas stayed untainted on every device),
     * and a dialog window is not an activity window, so when it is reached without an activity
     * context the attempt simply fails into the manual path instead of crashing.
     */
    private fun measureFromScreenshot() {
        val view = webView ?: return
        val activityWindow = (view.context as? android.app.Activity)?.window
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || view.width == 0 || activityWindow == null) {
            failAttempt("截图回退不可用")
            return
        }
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        val location = IntArray(2).also { view.getLocationInWindow(it) }
        val rect = android.graphics.Rect(
            location[0], location[1], location[0] + view.width, location[1] + view.height,
        )
        PixelCopy.request(activityWindow, rect, bitmap, { resultCode ->
            if (resultCode != PixelCopy.SUCCESS) {
                bitmap.recycle()
                failAttempt("截图失败（$resultCode）")
                return@request
            }
            val scale = viewScale(view)
            val payload = bitmap.toRgbaBase64()
            bitmap.recycle()
            // Geometry first: the page reports its rects in CSS px relative to the viewport, which
            // is exactly the region PixelCopy captured, so no scroll offset is needed.
            loadHelpers(view) {
                view.evaluateJavascript("JSON.stringify(window.__gt4auto.debug())") { geoRaw ->
                    val geo = decodeJsString(geoRaw)
                    if (geo.isBlank() || geo == "null") {
                        failAttempt("页面未返回滑块几何")
                        return@evaluateJavascript
                    }
                    val geoObject = JsonParser.parseString(geo)
                    view.evaluateJavascript(
                        "window.__gt4measure.measureFromFull(${payload.width}, ${payload.height}, " +
                            "'${payload.base64}', $scale, JSON.stringify($geoObject))",
                    ) { value ->
                        val parsed = runCatching {
                            JsonParser.parseString(decodeJsString(value)).asJsonObject
                        }.getOrNull()
                        if (parsed == null || !parsed.bool("ok")) {
                            val reason = parsed?.stringValue("reason") ?: "unknown"
                            failAttempt("截图定位缺口失败（$reason）")
                        } else {
                            DiagnosticsLog.i(TAG, "screenshot dx=${parsed.float("dx").toInt()}")
                            if (parsed.float("btnW") <= 0f) {
                                failAttempt("截图未返回滑块位置")
                                return@evaluateJavascript
                            }
                            // Screenshot-derived geometry moves the pointer in one go.
                            val shotDx = parsed.float("dx")
                            GeeTestTouchInjector(view).drag(
                                startX = parsed.float("btnX") + parsed.float("btnW") / 2,
                                startY = parsed.float("btnY") + parsed.float("btnH") / 2,
                                remainingCss = { shotDx },
                                scale = 1f,
                            ) { armWatchdog() }
                        }
                    }
                }
            }
        }, mainHandler)
    }

    private fun Bitmap.toRgbaBase64(): RgbaPayload {
        val buffer = ByteArrayOutputStream(width * height * 4)
        val pixels = IntArray(width * height)
        getPixels(pixels, 0, width, 0, 0, width, height)
        for (pixel in pixels) {
            buffer.write(Color.red(pixel))
            buffer.write(Color.green(pixel))
            buffer.write(Color.blue(pixel))
            buffer.write(Color.alpha(pixel))
        }
        return RgbaPayload(width, height, Base64.encodeToString(buffer.toByteArray(), Base64.NO_WRAP))
    }

    private data class RgbaPayload(val width: Int, val height: Int, val base64: String)

    private fun describeFailure(data: JsonObject?): String {
        val msg = data?.stringValue("msg")
            ?: data?.stringValue("message")
            ?: "验证码加载失败"
        val code = data?.get("code")?.takeIf { it.isJsonPrimitive }?.asString
        return if (code.isNullOrBlank()) msg else "$msg（$code）"
    }

    private inner class Bridge {
        @JavascriptInterface
        fun gt4Notify(message: String) {
            mainHandler.post { handleBridgeMessage(message) }
        }

        @JavascriptInterface
        fun gt4AutoReport(message: String) {
            DiagnosticsLog.i("GeeTestAuto", message)
            val parsed = runCatching { JsonParser.parseString(message).asJsonObject }.getOrNull()
                ?: return
            when (parsed.stringValue("type")) {
                "measure" -> {
                    pageWidthCss = parsed.float("innerWidth")
                    mainHandler.post { onMeasureReported(parsed) }
                }
                "slice" -> liveSliceX = parsed.float("x")
                "settled" -> {
                    parsed.float("innerWidth").takeIf { it > 0f }?.let { pageWidthCss = it }
                    val ok = parsed.bool("ok")
                    DiagnosticsLog.i(TAG, "settled ok=$ok x=${parsed.float("x")}")
                    mainHandler.post { onSliceSettled() }
                }
            }
        }
    }

    companion object {
        private const val TAG = "GeeTestWeb"

        private val HELPER_ASSETS = listOf("gt4-autosolve.js", "gt4-measure.js")
    }
}

private fun JsonObject.float(key: String): Float =
    get(key)?.takeIf { it.isJsonPrimitive }?.asFloat ?: 0f

private fun JsonObject.bool(key: String): Boolean =
    get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean ?: false

private fun JsonObject.stringValue(key: String): String? = get(key)
    ?.takeIf { it.isJsonPrimitive }
    ?.asString

/** evaluateJavascript returns a JSON-quoted string; unwrap when the value is one. */
private fun decodeJsString(raw: String?): String {
    val value = raw?.trim() ?: return ""
    if (value.length >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
        return runCatching { JsonParser.parseString(value).asString }.getOrDefault(value.trim('"'))
    }
    return value
}

internal enum class ChallengePhase {
    Required,
    Verifying,
    Failed,
}
