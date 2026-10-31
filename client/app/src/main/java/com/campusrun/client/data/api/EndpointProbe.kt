package com.campusrun.client.data.api

import com.campusrun.client.data.diagnostics.DiagnosticsLog
import android.content.Context
import com.campusrun.client.BuildConfig
import com.campusrun.client.data.session.SessionStore
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.util.concurrent.TimeUnit

/**
 * Debug-only endpoint probe.
 *
 * Drop `probe.json` into `Android/data/<pkg>/files/` and every launch replays the listed requests
 * through the exact production interceptor stack (SecureHeadersInterceptor + CryptoBodyInterceptor)
 * using the session already stored by the login screen. Results land in
 * `Android/data/<pkg>/files/probe-out/<run>/<case>.http.txt`.
 *
 * The probe exists so endpoint contracts can be captured on a real logged-in account without a
 * separate APK, without re-authenticating, and without typing credentials anywhere. It never runs
 * outside a debug build and it deletes `/files/probe.json` once the run finishes so a stale spec
 * cannot fire on the next launch.
 *
 * Spec format:
 * ```json
 * {
 *   "dryRun": false,
 *   "cases": [
 *     {"id": "home_base", "method": "GET",  "path": "api/v76/user/homePageBaseUserInfo",
 *      "query": {"uid": "14689001"}},
 *     {"id": "run_history", "method": "POST", "path": "api/v70230/runnings/records",
 *      "body": {"pageNum": 1, "pageSize": 20, "sid": 0, "type": 1}}
 *   ]
 * }
 * ```
 * `dryRun: true` only prints the request that *would* be sent (no network), which is how the
 * header/body shape is verified before spending a server-side call.
 */
object EndpointProbe {
    private const val TAG = "EndpointProbe"
    private const val SPEC = "probe.json"
    private const val OUT_DIR = "probe-out"

    /** Keys whose values are masked in the written artifact. Field names are kept. */
    private val sensitiveKeys = setOf(
        "token", "accessToken", "access_token", "tokenSign", "Authorization",
        "uid", "username", "account", "password", "studentNo", "stuNo", "studentId",
        "nickname", "nickName", "realName", "name", "phone", "mobile", "deviceId",
        // A teacher's or a student's name identifies a real person just as well as a nickname
        // does; probing `student/get/class` would otherwise write 36 real names into the artifact.
        "teacherName", "studentName",
        "DeviceId", "nonce", "uuid", "openId", "openid", "idCard", "idcard",
    )

    @Volatile
    private var started = false

    fun maybeLaunch(context: Context, sessionStore: SessionStore, deviceIdentity: DeviceIdentity, cipher: NeteaseCipher?) {
        if (!BuildConfig.DEBUG || started) return
        val spec = File(context.getExternalFilesDir(null), SPEC)
        if (!spec.isFile) return
        started = true
        Thread { run(context, spec, sessionStore, deviceIdentity, cipher) }
            .apply { name = "endpoint-probe"; isDaemon = true }
            .start()
    }

    private fun run(
        context: Context,
        specFile: File,
        sessionStore: SessionStore,
        deviceIdentity: DeviceIdentity,
        cipher: NeteaseCipher?,
    ) {
        val root = context.getExternalFilesDir(null) ?: return
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val outDir = File(root, "$OUT_DIR/$stamp").apply { mkdirs() }
        val session = sessionStore.session.value
        val base = BuildConfig.SPORTS_WORLD_API_BASE_URL.trimEnd('/') + "/"

        val spec = runCatching {
            JsonParser.parseString(specFile.readText()).asJsonObject
        }.getOrElse {
            write(outDir, "00-spec-error", "probe.json 解析失败: ${it.message}")
            return
        }
        val dryRun = spec.get("dryRun")?.takeIf { it.isJsonPrimitive }?.asBoolean == true
        val cases = spec.getAsJsonArray("cases") ?: run {
            write(outDir, "00-spec-error", "probe.json 缺少 cases 数组")
            return
        }
        // Per-case salt/body overrides are written to overrides.json, which every interceptor
        // re-reads before each request, so one probe run can sweep several header variants.
        val overridesFile = File(root, "overrides.json")
        var previousOverrides = overridesFile.takeIf { it.isFile }?.readText()

        fun applyOverrides(caseObj: JsonObject) {
            val text = caseObj.get("overrides")?.takeIf { it.isJsonObject }?.toString()
                ?: previousOverrides
                ?: ""
            if (text.isBlank()) overridesFile.delete() else overridesFile.writeText(text)
        }

        write(
            outDir,
            "00-environment",
            buildString {
                appendLine("time=$stamp")
                appendLine("device=${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
                appendLine("android=${android.os.Build.VERSION.RELEASE} (sdk ${android.os.Build.VERSION.SDK_INT})")
                appendLine("package=${context.packageName} version=${BuildConfig.VERSION_NAME}")
                appendLine("apkSha256=${apkSha(context)}")
                appendLine("baseUrl=$base")
                appendLine("dryRun=$dryRun")
                appendLine(
                    "session=" + if (session == null) {
                        "none"
                    } else {
                        "uid=${mask(session.uid.toString())} account=${mask(session.account)} " +
                            "school=${session.school} server=${session.server} " +
                            "tokenLen=${session.token.length}"
                    },
                )
                appendLine("whiteboxReady=${cipher != null}")
                appendLine("cases=${cases.size()}")
            },
        )

        val client = OkHttpClient.Builder()
            .addInterceptor(SecureHeadersInterceptor(sessionStore, deviceIdentity, cipher))
            .addInterceptor(CryptoBodyInterceptor(cipher, null))
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()

        cases.forEachIndexed { index, element ->
            val obj = element.asJsonObject
            val id = obj.get("id")?.asString ?: "case-$index"
            val caseNo = "%02d".format(index + 1)
            try {
                applyOverrides(obj)
                executeCase(client, base, obj, dryRun, outDir, "${caseNo}-${id}")
            } catch (error: Exception) {
                write(
                    outDir,
                    "${caseNo}-${id}",
                    "请求异常: ${error.javaClass.simpleName}: ${error.message}\n\n" +
                        error.stackTraceToString().lines().take(12).joinToString("\n"),
                )
            }
        }

        runCatching {
            if (previousOverrides != null) overridesFile.writeText(previousOverrides) else overridesFile.delete()
        }
        write(outDir, "99-done", "所有用例执行完毕，产物目录: ${outDir.absolutePath}")
        // Remove the spec so the next cold start does not replay it.
        specFile.delete()
        DiagnosticsLog.i(TAG, "probe done -> ${outDir.absolutePath}")
    }

    private fun executeCase(
        client: OkHttpClient,
        base: String,
        obj: JsonObject,
        dryRun: Boolean,
        outDir: File,
        name: String,
    ) {
        val method = obj.get("method")?.asString?.uppercase(Locale.US) ?: "POST"
        val path = obj.get("path")?.asString ?: error("case 缺少 path")
        val query = obj.get("query")?.takeIf { it.isJsonObject }?.asJsonObject
        val bodyElement = obj.get("body")?.takeUnless { it.isJsonNull }
        val headers = obj.get("headers")?.takeIf { it.isJsonObject }?.asJsonObject

        val url = buildString {
            append(base)
            append(path.trimStart('/'))
            if (query != null && query.size() > 0) {
                append('?')
                append(
                    query.entrySet().joinToString("&") { (k, v) ->
                        "$k=" + java.net.URLEncoder.encode(v.asString, "UTF-8")
                    },
                )
            }
        }

        val bodyText = when {
            bodyElement == null -> null
            bodyElement.isJsonObject || bodyElement.isJsonArray -> bodyElement.toString()
            else -> bodyElement.asString
        }

        val builder = Request.Builder().url(url)
        headers?.entrySet()?.forEach { (k, v) -> builder.header(k, v.asString) }
        if (bodyText != null) {
            builder.method(method, bodyText.toRequestBody("application/json;charset=utf-8".toMediaType()))
        } else {
            builder.method(method, null)
        }
        val request = builder.build()

        if (dryRun) {
            write(
                outDir,
                name,
                buildString {
                    appendLine("== REQUEST (dry run, not sent) ==")
                    appendLine("$method $url")
                    appendLine("plainBodyLen=${bodyText?.length ?: 0}")
                    appendLine(maskJson(bodyText ?: ""))
                },
            )
            return
        }

        val started = System.nanoTime()
        client.newCall(request).execute().use { response ->
            val elapsed = (System.nanoTime() - started) / 1_000_000
            val raw = response.body?.string().orEmpty()
            write(
                outDir,
                name,
                buildString {
                    appendLine("== REQUEST ==")
                    appendLine("$method $url")
                    appendLine()
                    appendLine("-- plaintext JSON body (this is what the interceptors consume) --")
                    appendLine(maskJson(bodyText ?: "<empty>"))
                    appendLine()
                    appendLine("-- headers as signed (values masked) --")
                    response.request.headers.names().sorted().forEach { key ->
                        val value = response.request.header(key).orEmpty()
                        val shown = when {
                            key.equals("headerSign", true) -> "<len=${value.length}>"
                            sensitiveKeys.any { it.equals(key, ignoreCase = true) } -> mask(value)
                            else -> value
                        }
                        appendLine("$key: $shown")
                    }
                    appendLine()
                    appendLine("== RESPONSE ==")
                    appendLine("http=${response.code} ${response.message} elapsedMs=$elapsed")
                    appendLine("content-type=${response.header("Content-Type")}")
                    appendLine("bodyLen=${raw.length}")
                    appendLine()
                    appendLine(responseArtifact(raw, obj))
                },
            )
            DiagnosticsLog.i(TAG, "$name -> ${response.code} len=${raw.length} ${elapsed}ms")
        }
    }

    private fun write(dir: File, name: String, text: String) {
        runCatching {
            File(dir, "$name.http.txt").writeText(text)
        }.onFailure { DiagnosticsLog.w(TAG, "write $name failed", it) }
    }

    /**
     * The artifact for a response, written without the identifying names that were not the point
     * of the probe.
     *
     * `name` semantics are suspended for one probe case at most, and only through
     * `"excludeFromMask": ["teacherName"]` in the case. The names not asked about are still
     * masked — including the nine other entries of the mask set whose *values* can be a name —
     * so a 36-row teacher list lands on disk with one real name and 35 stars.
     */
    private fun responseArtifact(raw: String, caseObj: JsonObject): String {
        val unmasked = caseObj.getAsJsonArray("excludeFromMask")
            ?.mapNotNull { it.takeIf(JsonElement::isJsonPrimitive)?.asString }
            .orEmpty()
        return maskJson(raw, only = unmasked.toSet())
    }

    private fun maskJson(json: String, only: Set<String>? = null): String {
        if (json.isBlank()) return json
        return runCatching {
            val element: JsonElement = JsonParser.parseString(json)
            maskElement(element, only).toString()
        }.getOrElse { json }
    }

    private fun maskElement(element: JsonElement, only: Set<String>?): JsonElement = when {
        element.isJsonObject -> JsonObject().apply {
            element.asJsonObject.entrySet().forEach { (k, v) ->
                // `only` is the *exclusion* list: keys in it keep their value. Everything else
                // in [sensitiveKeys] stays masked, including the other names on the page.
                val masked = sensitiveKeys.any {
                    it.equals(k, true) && (only == null || it !in only)
                }
                add(k, if (masked) maskValue(v) else maskElement(v, only))
            }
        }

        element.isJsonArray -> com.google.gson.JsonArray().apply {
            element.asJsonArray.forEach { add(maskElement(it, only)) }
        }

        else -> element
    }

    private fun maskValue(element: JsonElement): JsonElement {
        if (element.isJsonNull) return element
        val text = if (element.isJsonPrimitive) element.asJsonPrimitive.asString else element.toString()
        return com.google.gson.JsonPrimitive(mask(text))
    }

    /** Keeps the shape of the value (length, prefix, suffix) but drops the identifying middle. */
    private fun mask(value: String): String = when {
        value.isEmpty() -> value
        value.length <= 4 -> "***"
        value.length <= 12 -> value.take(2) + "***"
        else -> value.take(4) + "***" + value.takeLast(3) + " (len=${value.length})"
    }

    private fun apkSha(context: Context): String = runCatching {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        context.packageManager.getPackageInfo(context.packageName, 0).applicationInfo!!
        val apk = File(context.packageManager.getPackageInfo(context.packageName, 0).applicationInfo!!.sourceDir)
        digest.digest(apk.readBytes()).joinToString("") { "%02x".format(it) }
    }.getOrDefault("<unavailable>")
}
