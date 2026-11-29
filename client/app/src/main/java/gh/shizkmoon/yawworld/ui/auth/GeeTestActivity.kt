package gh.shizkmoon.yawworld.ui.auth

import gh.shizkmoon.yawworld.data.diagnostics.DiagnosticsLog
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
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
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewClientCompat
import gh.shizkmoon.yawworld.BuildConfig
import gh.shizkmoon.yawworld.data.auth.GeeTestConfig
import gh.shizkmoon.yawworld.data.auth.GeeTestDrag
import gh.shizkmoon.yawworld.data.auth.GeeTestRetryMachine
import gh.shizkmoon.yawworld.data.auth.GeeTestRetryState
import gh.shizkmoon.yawworld.data.auth.GeeTestSettings
import gh.shizkmoon.yawworld.ui.components.StatusPill
import gh.shizkmoon.yawworld.ui.theme.YawWorldTheme
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.ByteArrayOutputStream

/**
 * Hosts the GeeTest v4 page bundled by the official Android client and drives the slider.
 *
 * The page still owns the challenge UI and posts its result through `JSInterface.gt4Notify`.
 * Automation is split: JS measures the notch inside the page, native injects the drag as real
 * touch events (the SDK ignores untrusted pointer events), and failures reload the page up to
 * [GeeTestRetryState.DEFAULT_MAX_ATTEMPTS] times before the manual slider takes over.
 */
class GeeTestActivity : ComponentActivity() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var activeWebView: WebView? = null
    private val assetLoader by lazy {
        WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()
    }

    private lateinit var settings: GeeTestSettings
    private val retry = GeeTestRetryState()
    private var retryWatchdog: Runnable? = null
    private var solving = false

    private var phase by mutableStateOf(ChallengePhase.Required)
    private var failureMessage by mutableStateOf("")
    private var statusLine by mutableStateOf("")
    private var attemptLabel by mutableStateOf("")
    private var resultSent = false
    private var autoSolve by mutableStateOf(true)

    /** Debug builds can automate the slider; release always leaves the drag to the user. */
    private val autoSolveAvailable: Boolean
        get() = settings.automationAvailable

    private var pageWidthCss = 0f
    private var probeDumpOnReady = false

    /** Latest slice x in page CSS px, streamed by `__gt4auto.watchSlice()` while a drag runs. */
    private var liveSliceX = -1f

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        settings = GeeTestSettings(applicationContext)
        autoSolve = settings.autoSolve.value
        probeDumpOnReady = intent.getBooleanExtra(EXTRA_PROBE_DUMP, false)
        if (!autoSolve) retry.handOverToUser()

        setContent {
            YawWorldTheme {
                GeeTestScreen(
                    phase = phase,
                    failureMessage = failureMessage,
                    statusLine = statusLine,
                    attemptLabel = attemptLabel,
                    autoSolve = autoSolve,
                    autoSolveAvailable = autoSolveAvailable,
                    onToggleAuto = ::applyAutoSolve,
                    onRetry = ::reloadChallenge,
                    onClose = ::finishCancelled,
                    webViewFactory = ::createWebView,
                )
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(): WebView = WebView(this).apply {
        activeWebView = this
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

    private fun applyAutoSolve(enabled: Boolean) {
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

    private fun reloadChallenge() {
        cancelWatchdog()
        solving = false
        phase = ChallengePhase.Required
        failureMessage = ""
        activeWebView?.loadUrl(pageUrl())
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
            "close" -> finishCancelled()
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
        val webView = activeWebView ?: return
        // The box starts closed; open it first, then either drag it ourselves or leave it to the user.
        webView.evaluateJavascript("window.captchaObj && window.captchaObj.showCaptcha()") {
            DiagnosticsLog.i(TAG, "showCaptcha=$it")
        }
        if (step.settled) {
            phase = ChallengePhase.Required
            statusLine = "手动模式：请自己拖动滑块"
            return
        }
        phase = ChallengePhase.Verifying
        statusLine = "正在自动完成滑块"
        if (probeDumpOnReady) {
            probeDumpOnReady = false
            webView.evaluateJavascript(PROBE_SCRIPT) { value ->
                DiagnosticsLog.i("GeeTestWeb", "probe=${decodeJsString(value)}")
            }
        }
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
        setResult(
            Activity.RESULT_OK,
            Intent().putExtra(EXTRA_RESULT_JSON, data.toString()),
        )
        finish()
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
        val webView = activeWebView ?: return
        if (solving) {
            DiagnosticsLog.i(TAG, "solve already running")
            return
        }
        DiagnosticsLog.i(TAG, "solve start attempt=${retry.attempts} auto=$autoSolve")
        solving = true
        loadHelpers(webView) {
            DiagnosticsLog.i(TAG, "helpers loaded")
            // The challenge plays an intro animation (slice parked at the right edge, slides back).
            // The SDK drops pointer input until it ends, so wait for the slice to stop first.
            webView.evaluateJavascript("window.__gt4auto.waitSettled({timeoutMs:12000});\"waiting\"") {
                DiagnosticsLog.i(TAG, "waiting for slice to settle")
            }
        }
    }

    /** Slice stopped moving; the challenge now accepts input, so measure and drag. */
    private fun onSliceSettled() {
        if (!solving) return
        val webView = activeWebView ?: return
        DiagnosticsLog.i(TAG, "slice settled")
        // measure() is async; evaluateJavascript cannot await a Promise, so the page reports
        // through JSInterface.gt4AutoReport once it has an answer.
        webView.evaluateJavascript("window.__gt4auto.measure({timeoutMs:6000});\"started\"") {
            DiagnosticsLog.i(TAG, "measure started")
        }
    }

    private fun onMeasureReported(result: JsonObject) {
        if (!solving) return
        val webView = activeWebView ?: return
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
        val scale = viewScale(webView)
        attemptDrag(webView, result, scale)
    }

    /**
     * Injects one drag using the measured geometry.
     *
     * The SDK nudges the slice by a random few px when the press lands (anti-bot "decoy"), so the
     * drag overshoots by that measured delta and is then brought back onto the notch with a slow
     * settling move. If the drag passes, `onSolved` fires before the correction would.
     */
    private fun attemptDrag(webView: WebView, m: JsonObject, scale: Float) {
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
        webView.evaluateJavascript("window.__gt4auto.watchSlice();\"ok\"", null)
        armWatchdog()
        GeeTestTouchInjector(webView).drag(
            startX = cx,
            startY = cy,
            remainingCss = {
                val left = liveSliceX
                DiagnosticsLog.i(TAG, "approach sliceX=$left target=$targetCss")
                // Negative means the slice overshot; the injector releases instead of pulling back.
                targetCss - left
            },
            scale = viewScale(webView),
        ) {
            // The page may be reloading by now; a failed cleanup must not skip the watchdog.
            webView.evaluateJavascript(
                "window.__gt4auto && window.__gt4auto.stopWatch();\"ok\"",
                null,
            )
        }
    }

    /**
     * Evaluates the local helper assets inline, one after the other. Appending <script> tags would
     * work too, but their load is asynchronous and `measure()` would race ahead of `__gt4auto`.
     */
    private fun loadHelpers(webView: WebView, onLoaded: () -> Unit) {
        val sources = runCatching {
            HELPER_ASSETS.map { name ->
                assets.open(name).bufferedReader().use { it.readText() }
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
            webView.evaluateJavascript(sources[index]) { next() }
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

    private fun viewScale(webView: WebView): Float {
        val cssWidth = pageWidthCss.takeIf { it > 0f } ?: return webView.resources.displayMetrics.density
        return GeeTestDrag.viewScale(webView.width, cssWidth)
    }

    /**
     * Fallback used only when the page cannot read its own images: capture the window with
     * PixelCopy, hand the raw RGBA rows back to the page, and let gt4-measure.js find the notch.
     * No file is written; the only synthesised input is the injected drag itself.
     */
    private fun measureFromScreenshot() {
        val webView = activeWebView ?: return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || webView.width == 0) {
            failAttempt("截图回退不可用")
            return
        }
        val window = window ?: run {
            failAttempt("截图回退不可用")
            return
        }
        val bitmap = Bitmap.createBitmap(webView.width, webView.height, Bitmap.Config.ARGB_8888)
        val location = IntArray(2).also { webView.getLocationInWindow(it) }
        val rect = android.graphics.Rect(
            location[0], location[1], location[0] + webView.width, location[1] + webView.height,
        )
        PixelCopy.request(window, rect, bitmap, { resultCode ->
            if (resultCode != PixelCopy.SUCCESS) {
                bitmap.recycle()
                failAttempt("截图失败（$resultCode）")
                return@request
            }
            val scale = viewScale(webView)
            val payload = bitmap.toRgbaBase64()
            bitmap.recycle()
            // Geometry first: the page reports its rects in CSS px relative to the viewport, which
            // is exactly the region PixelCopy captured, so no scroll offset is needed.
            loadHelpers(webView) {
                webView.evaluateJavascript("JSON.stringify(window.__gt4auto.debug())") { geoRaw ->
                    val geo = decodeJsString(geoRaw)
                    if (geo.isBlank() || geo == "null") {
                        failAttempt("页面未返回滑块几何")
                        return@evaluateJavascript
                    }
                    val geoObject = JsonParser.parseString(geo)
                    webView.evaluateJavascript(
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
                            GeeTestTouchInjector(webView).drag(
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

    private fun finishCancelled() {
        if (resultSent) return
        resultSent = true
        setResult(Activity.RESULT_CANCELED)
        finish()
    }

    override fun onDestroy() {
        cancelWatchdog()
        activeWebView?.let { view ->
            view.removeJavascriptInterface("JSInterface")
            view.stopLoading()
            view.destroy()
        }
        activeWebView = null
        super.onDestroy()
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
        const val EXTRA_RESULT_JSON = "gee_test_result_json"

        /** Debug helper: dump captchaObj keys, DOM shape and the verdict to logcat. */
        const val EXTRA_PROBE_DUMP = "gee_test_probe_dump"

        private val HELPER_ASSETS = listOf("gt4-autosolve.js", "gt4-measure.js")

        private val PROBE_SCRIPT = """
            (function () {
                try {
                    var out = { keys: [], dom: [], hasObj: !!window.captchaObj };
                    var o = window.captchaObj;
                    if (o) {
                        var seen = {};
                        while (o && o !== Object.prototype) {
                            Object.getOwnPropertyNames(o).forEach(function (k) {
                                if (!seen[k]) { seen[k] = 1; out.keys.push(k); }
                            });
                            o = Object.getPrototypeOf(o);
                        }
                    }
                    out.innerWidth = window.innerWidth;
                    var nodes = document.querySelectorAll('[class*="geetest_"]');
                    for (var i = 0; i < nodes.length && i < 80; i++) {
                        var r = nodes[i].getBoundingClientRect();
                        out.dom.push([
                            String(nodes[i].className).split(' ')[0],
                            Math.round(r.left), Math.round(r.top),
                            Math.round(r.width), Math.round(r.height),
                        ]);
                    }
                    return JSON.stringify(out);
                } catch (e) { return JSON.stringify({ error: String(e) }); }
            })()
        """.trimIndent()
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

private enum class ChallengePhase {
    Required,
    Verifying,
    Failed,
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GeeTestScreen(
    phase: ChallengePhase,
    failureMessage: String,
    statusLine: String,
    attemptLabel: String,
    autoSolve: Boolean,
    autoSolveAvailable: Boolean,
    onToggleAuto: (Boolean) -> Unit,
    onRetry: () -> Unit,
    onClose: () -> Unit,
    webViewFactory: () -> WebView,
) {
    BackHandler(onBack = onClose)
    val status = when {
        phase == ChallengePhase.Failed -> "验证失败"
        !autoSolve -> "手动验证"
        else -> if (phase == ChallengePhase.Verifying) "自动验证中" else "需要验证"
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                // A visible way out. The screen used to carry only a `BackHandler`, so the only
                // exit was the system back gesture — a runner who had opened the challenge by
                // accident had to know that.
                navigationIcon = {
                    IconButton(
                        onClick = onClose,
                        modifier = Modifier.testTag("geetest_close"),
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = "关闭")
                    }
                },
                title = {
                    Column {
                        Text(
                            text = "安全验证",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "极验 GeeTest v4",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                actions = {
                    StatusPill(
                        text = status,
                        modifier = Modifier.padding(end = 12.dp),
                        containerColor = when {
                            phase == ChallengePhase.Failed -> MaterialTheme.colorScheme.errorContainer
                            else -> MaterialTheme.colorScheme.primaryContainer
                        },
                        contentColor = when {
                            phase == ChallengePhase.Failed -> MaterialTheme.colorScheme.onErrorContainer
                            else -> MaterialTheme.colorScheme.onPrimaryContainer
                        },
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                ),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .testTag("geetest_screen"),
        ) {
            if (autoSolveAvailable) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 16.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "自动完成滑块",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            text = statusLine.ifBlank {
                                "失败会重试，最多 ${GeeTestRetryState.DEFAULT_MAX_ATTEMPTS} 次"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (attemptLabel.isNotBlank()) {
                        Text(
                            text = attemptLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.testTag("geetest_attempts"),
                        )
                        Spacer(Modifier.width(10.dp))
                    }
                    Switch(
                        checked = autoSolve,
                        onCheckedChange = onToggleAuto,
                        modifier = Modifier.testTag("geetest_auto_switch"),
                    )
                }
            }

            Box(modifier = Modifier.weight(1f)) {
                val webView = remember { webViewFactory() }
                AndroidView(
                    factory = { webView },
                    modifier = Modifier.fillMaxSize(),
                )

                if (phase == ChallengePhase.Failed) {
                    Surface(
                        // The page's own surface, not a 97%-opaque one: a scrim over a web view is a
                        // colour nobody can name, and there is nothing behind it worth seeing
                        // through.
                        color = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(28.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = "验证失败",
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.error,
                            )
                            Spacer(Modifier.height(10.dp))
                            Text(
                                text = failureMessage.ifBlank { "验证码未通过，请重试" },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(22.dp))
                            // One primary, one way out: two equal buttons gave the eye no landing
                            // point on the one screen where the wrong tap costs a whole attempt.
                            Button(
                                onClick = onRetry,
                                modifier = Modifier.testTag("geetest_retry"),
                            ) {
                                Text("再试一次")
                            }
                            Spacer(Modifier.height(8.dp))
                            TextButton(
                                onClick = onClose,
                                modifier = Modifier.testTag("geetest_back"),
                            ) {
                                Text("返回")
                            }
                        }
                    }
                }
            }
        }
    }
}
