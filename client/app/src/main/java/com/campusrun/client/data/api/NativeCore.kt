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
     * 返回 `{"samples":[{"lat","lng","alt","acc","speed","sats","type","t"}]}`：
     * GCJ-02 坐标、海拔米、精度米、m/s、卫星数、行类型（5 起跑 / 0 正常 / 6 收尾）、epoch millis。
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

    /** Core library version. */
    external fun version(): String
}
