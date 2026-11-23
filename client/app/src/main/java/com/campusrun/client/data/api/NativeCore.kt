package com.campusrun.client.data.api

/** JNI bridge to the Rust campusrun-core library. */
object NativeCore {
    init {
        System.loadLibrary("campusrun_core")
    }

    /**
     * Encrypt body -> `{"wrapper":..,"envelope":..}` JSON. The wrapper holds the
     * keyData strings the server reuses to key its {r,s,v} response; keep it and
     * pass it back to [decryptEnvelopeWithKey].
     */
    external fun encryptEnvelope(body: String, channel: String): String

    /**
     * Decrypt a {r,s,v} response using the request wrapper's keyData. `requestJson`
     * is `{"response":<rsv envelope>,"wrapper":<encrypt wrapper>}`; returns
     * `{"ok":..,"plaintext":..}` — plaintext is the response body when ok.
     */
    external fun decryptEnvelopeWithKey(requestJson: String): String

    /**
     * 生成一条跑步轨迹。`inputJson` 为 `{"distanceMeters":8000,"durationSeconds":3360,
     * "startMillis":<epoch ms>,"checkpoints":[[lat,lng],...],"polygon":[[lat,lng],...],
     * "pathWaypoints":[[lat,lng],...]}`，坐标全部 GCJ-02；`polygon` 是围栏内缩环，
     * `pathWaypoints` 可为空数组（空则按必经点闭环自由走线）。
     *
     * 返回 `{"samples":[{"lat","lng","alt","acc","speed","sats","type","t","bdG",
     * "locType","rowState","stepDistance"}]}`：GCJ-02 坐标、海拔米、精度米、m/s、卫星数、行类型
     * （5 起跑 / 0 正常 / 6 收尾）、epoch millis，外加报文行要的四列（`bdG` / `locType` /
     * `rowState` / `stepDistance`，见 `core/src/track.rs:360`）。十二列是**生成器**的行，不是
     * `buildRunPacket` 的入参：那里的一份采样是十一键，`bdG` 与 `speed` 由 packet 层自己派生。
     * 计划不合法（里程 < 100 m、时长 < 30 s、围栏不足三个顶点）时返回 `{"error":..}`，
     * 调用方必须先查 `error` 再读 `samples`。
     */
    external fun genRunTrack(inputJson: String): String

    /** MD5 hex digest. */
    external fun md5Hex(input: String): String

    /** SHA-256 hex digest. */
    external fun sha256Hex(input: String): String

    /**
     * 生成一次跑步的上传包体，`requestJson` 是 `{"rrid":..,"salt5":..,"input":<ReportInput>}`，
     * 与 C ABI 的 `campus_build_run_packet` 同一份实现（模型定义见 `core/src/report/mod.rs`）。
     *
     * 返回 `{"body","envelope","objectKey","runData","stepsPerTenSec","speedPerTenSec",
     * "laps","segments","fivePointJson","locJson","signFields","originalSign","signature",
     * "distanceMeters","durationSeconds","steps","calorie","speed","avgStepFreq",
     * "totalAscent","useMobilityTools","status"}`；输入不是一份报告时返回 `{"error":..}`，
     * 调用方必须先查 `error`。
     */
    external fun buildRunPacket(requestJson: String): String

    /**
     * 发一次网关请求，请求与响应都在 core 里成形。
     *
     * `requestJson` 是 `{"endpoint":<行名>,"params":<体文本>,"vars":{..},"session":<会话文档>}`；
     * 方法、路径、23 个公共头 + `Authorization` + `headerSign`、包体信封与响应信封都由
     * `core/src/api/call.rs` 决定。返回 `{"endpoint","ok","status","error","message","dataJson",
     * "raw","decrypted"}`：`status` 为 0 表示请求没发出去，`decrypted` 是解开信封后的明文。
     * 输入不成形（行名不认识、占位符没值）时返回 `{"error":..}`。
     */
    external fun apiCall(requestJson: String): String

    /**
     * 一次密码登录。`requestJson` 是 `{"session":<匿名会话>,"account":..,"password":..,
     * "loginType":..,"uuid":..}`，返回 `{"request","result","session","sessionError"}`；
     * 登录包体、`Authorization` 头与两层信封都由 core 生成，Kotlin 不拼。`result` 是
     * `apiCall` 的同一份结果文档，`session` 只在 `error == 10000` 且带 token/uid 时存在。
     */
    external fun login(requestJson: String): String

    /**
     * 一次预签名 OBS PUT。`requestJson` 是 `{"url":..,"headers":{..},"body":..}`，返回
     * `{"status","body","location","failure"}`；`status` 为 0 表示请求没发出去，原因在 `failure`。
     * 签名在 URL 查询串里，所以不跟随重定向。
     */
    external fun obsPut(requestJson: String): String

    /**
     * 跑域请求体签名：`md5((origin + path).replace("https","http") + salt5)`。
     * `requestJson` 是 `{"path":..,"origin":?,"salt":?}`，返回 `{"sign":..}`。
     */
    external fun pathSign(requestJson: String): String

    /**
     * 一点的 haversine 距离，按 f64 位比较。`requestJson` 是
     * `{"from":[lat,lng],"to":[lat,lng]}`，返回 `{"meters":..,"bits":"0x…"}`。
     * 只有 androidTest 的三角位级用例调它，App 自己的几何走 genRunTrack/buildRunPacket。
     */
    external fun haversineBits(requestJson: String): String

    // ---- 跑步采集引擎（`core/src/collect/mod.rs`） -------------------------
    //
    // 判定层在 Rust：Kotlin 只推事件，引擎持跑步状态并回答。八个入口一一对应
    // `Collector::begin/restore/fix/tick/screen_state/pause/resume/finish`，全部是
    // 「一个 JSON 文档进、一个 JSON 文档出」；钟（`nowElapsedMillis` = `SystemClock.elapsedRealtime`，
    // `nowWallMillis` = `System.currentTimeMillis`）由调用方传，引擎不读平台钟。
    //
    // 出口的每一行是报文里的十一键（`lat`/`lng`/`timestampMillis`/`accuracyMeters?`/
    // `altitudeMeters?`/`satellites`/`rowType`/`startsNewSegment`/`locType`/`rowState`/
    // `stepDistance`），**没有** `bdG` 与 `speed`：那两列是报文层从 `locType` + `satellites`
    // 和几何自己派生的（`core/src/report/rows.rs:79-110`）。不要把这里的十一键和 [genRunTrack]
    // 的十二列混为一谈。文档不成形时返回 `{"error":..}`。

    /** 起跑：`{"nowElapsedMillis","nowWallMillis","timeIntervalSeconds"?,"fence"?}` 进，快照出。 */
    external fun collectorBegin(requestJson: String): String

    /** 进程死亡后重建：持久化的会话 + `samples`/`stepRows`/`speedRows` + 两个钟进，快照出。 */
    external fun collectorRestore(requestJson: String): String

    /** 一个定位点：坐标已是 GCJ-02，返回这一行、`appended`、拒绝原因与 `addedMeters`。 */
    external fun collectorFix(requestJson: String): String

    /** 计时器一拍：推进跑步钟，必要时结一个 10 秒窗口（`row.steps` / `row.speed`）。 */
    external fun collectorTick(requestJson: String): String

    /** 屏幕亮/灭广播：`{"screenOff":bool,"nowWallMillis":..}`。行里的 `rowState` 只进不退。 */
    external fun collectorScreenState(requestJson: String): String

    /** 暂停：`{"nowElapsedMillis":..}` 进，快照出；暂停的那段不进跑步钟。 */
    external fun collectorPause(requestJson: String): String

    /** 继续：恢复后的第一个有效点会写成 8 行、不加距离。 */
    external fun collectorResume(requestJson: String): String

    /** 收尾：返回最终快照（`distanceMeters` 与跑步钟就是落库记录引用的那两个数）。 */
    external fun collectorFinish(requestJson: String): String

    /** Core library version. */
    external fun version(): String
}
