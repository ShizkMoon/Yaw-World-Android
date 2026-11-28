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
     * `rowState` / `stepDistance`，见 `core/src/api/track.rs`）。十二列是**生成器**的行，不是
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
     * 与 C ABI 的 `campus_build_run_packet` 同一份实现（模型定义见 `core/src/api/report/mod.rs`）。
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
     * 读一条跑步记录的 OBS 轨迹对象并解成渲染就绪的序列。`requestJson` 是
     * `{"ticket":<obsTicket 的 data>,"objectKey":"run_data/…/uuid.json"}`（或用
     * `{"startTime","uuid","sportType"}` 由 core 构造键），或 legacy 记录的
     * `{"detail":<recordDetail 的 data>}`（jsonFromObs=0，轨迹内联，不联网）。
     * 返回 `{"source","runData":[行],"steps","speeds","laps","segments","fixedPoints",
     * "columnBytes":{列:字节数}}`，或 `{"error":".."}`。规则在 `core/src/api/obs_read.rs`。
     */
    external fun obsRunRead(requestJson: String): String

    /**
     * 一次 Get 票据的 `obs/temporary/url` 请求体。`requestJson` 是
     * `{"startTime":<epoch ms>,"uuid":"..","sportType":1}`（或 `{"objectKey":..}`），返回
     * 请求体字符串（`method:"Get"`、`contentType:"application/json"`）。与写路径的 PUT body
     * 只差这两个字段；随后的票据请求走普通 `obsTicket` 行，回执交给 [obsRunRead]。
     */
    external fun obsReadTicketBody(requestJson: String): String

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
    // 和几何自己派生的（`core/src/api/report/rows.rs`）。不要把这里的十一键和 [genRunTrack]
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

    // ---- 数据层（`core/src/data/`） -----------------------------------------
    //
    // 客户端的 `data/` 纯逻辑：校名归一化与 digest、路网清单与几何解析、逆地理响应取段、
    // 按 key 读写的文件缓存。仍然是一份 JSON 进、一份 JSON 出；路径（缓存根）由调用方给，
    // core 不读平台钟、不选目录。文档不成形时返回 `{"error":..}`，调用方先查字段再取值。

    /**
     * 校名 → digest。`requestJson` 是 `{"name":..}`，返回 `{"normalized","digest"}`：
     * 归一化（NFKC → 去空白与标点 → 小写）是清单的键契约，改它等于让已发布的条目全部失效。
     */
    external fun schoolKey(requestJson: String): String

    /**
     * `campus-nav` 发布的校名 → 路网清单。`requestJson` 是 `{"manifest":<文档>|null}`，
     * 返回 `{"entries":[{"digest","label","url"}]}`；坏文档是空清单，不是异常。
     */
    external fun schoolCatalog(requestJson: String): String

    /**
     * 单校 GeoJSON → 路网。`requestJson` 是 `{"geojson","digest","label","url"}`，返回
     * `{"ok":true,"digest","label","sourceUrl","roads":[{"name","points","excluded"}],
     * "rings":[..],"areas":[{"name","points"}],"frame":{south,west,north,east}|null}`；
     * `points` 是 `[lat,lng]` 的 GCJ-02。画不出任何要素时返回 `{"ok":false}`。
     */
    external fun schoolRoads(requestJson: String): String

    /**
     * 逆地理响应 → 地址段。`requestJson` 是 `{"source":"amap"|"nominatim","response":{..}}`，
     * 返回 `{"province","city","district"}`；高德三段都有，Nominatim 只有 `city`，
     * 取不到时是空串（官方记录的失败态）。
     */
    external fun address(requestJson: String): String

    /** 缓存的坐标键：`{"lat","lng"}` → `{"key":"geo-22479-113417"}` 或 `{"key":null}`。 */
    external fun geocodeKey(requestJson: String): String

    /**
     * 报文里的千卡（整段平均配速那条）。`requestJson` 是 `{"profileWeightKg","male",
     * "distanceMeters","durationSeconds"}`，返回 `{"kcal":N}`。
     */
    external fun calorie(requestJson: String): String

    /**
     * 官方实时链路：每整 10 秒一个 MET。`requestJson` 是 `{"distances":[..],
     * "durationSeconds","profileWeightKg","male"}`，返回 `{"kcal":N}`。
     */
    external fun calorieSegments(requestJson: String): String

    /** 算千卡用的体重，带官方兜底（男 67 kg / 女 54 kg）：`{"profileWeightKg","male"}` → `{"weightKg":N}`。 */
    external fun weight(requestJson: String): String

    /** 底图缓存的键：`{"frame":{"south","west","north","east"}}` → `{"key":..}`。 */
    external fun frameKey(requestJson: String): String

    /**
     * 读一条缓存。`requestJson` 是 `{"root","policy":"slug"|"digest","maxBytes","maxEntries",
     * "key","ttlSecs"?,"nowSecs"?}`，返回 `{"state":"fresh"|"stale"|"missing","text",
     * "dataBase64"}`：命中时两个值字段只填一个，非 UTF-8 的值走 `dataBase64`。
     */
    external fun cacheRead(requestJson: String): String

    /** 写一条缓存并淘汰到 `maxEntries` 以内：同一份文档再加 `"text"` 或 `"dataBase64"`，返回 `{"ok":true}`。 */
    external fun cacheWrite(requestJson: String): String

    /** 只问状态不读字节：输入同 [cacheRead]，返回 `{"state":..}`。 */
    external fun cacheState(requestJson: String): String

    /** 盘上的键：`{"root","policy","maxBytes","maxEntries"}` → `{"keys":[..]}`，已排序。 */
    external fun cacheKeys(requestJson: String): String

    /** 删一条缓存；删不存在的是 `{"ok":true}`。 */
    external fun cacheDelete(requestJson: String): String

    /**
     * 一次高德逆地理。`requestJson` 是 `{"lat","lng","key","timeoutMillis"?}`，返回
     * `{"ok":true,"city":".."}`（高德答不出地名时 `city` 是空串）或 `{"ok":false,"failure":".."}`。
     *
     * **只发一个请求，不做回退。** 回退顺序（先高德后 Nominatim）、共享的四秒截止时间、以及
     * Nominatim 的每秒一次限速都在调用方：前两者要一个时钟，后者是进程级状态，一次 FFI 调用
     * 装不下。理由见 `core/src/source/geocode.rs` 的模块注释。
     */
    external fun sourceAmap(requestJson: String): String

    /**
     * 一次 Nominatim 逆地理。`requestJson` 是 `{"lat","lng","timeoutMillis"?}`，返回形态同
     * [sourceAmap]。每秒一次的礼貌间隔由调用方掐，这里叫了就发。
     */
    external fun sourceNominatim(requestJson: String): String

    /**
     * `campus-nav` 的校内路网清单。`requestJson` 是 `{"url"?,"timeoutMillis"?}`，返回
     * `{"ok":true,"entries":[{"digest","label","url"}]}`，或
     * `{"ok":false,"reason":"empty"|"unreachable","failure"?}`。
     *
     * `empty` 与 `unreachable` 分开是有意的：前者是发布坏了（不能当成「所有学校都下线了」），
     * 后者只是这一次没连上。两者都让调用方下次重试，但界面上说的话不同。
     */
    external fun sourceCatalog(requestJson: String): String

    /**
     * 一所学校的 GeoJSON，原样取回文本。`requestJson` 是 `{"url","timeoutMillis"?}`，返回
     * `{"ok":true,"geojson":"<文档>"}` 或 `{"ok":false,"failure":".."}`。
     *
     * 只下载不解析：解析是 [schoolRoads]，分开之后调用方可以缓存原文而不必解析两次。
     */
    external fun sourceGeojson(requestJson: String): String

    /**
     * 把一次回答的 `data` 成员按端点契约的形状读出来。`requestJson` 是
     * `{"endpoint":"records","shape":"rows"|"object"|"any","data":"<紧凑 JSON>"}`。
     *
     * 返回 `{"ok":true,"kind":"object"|"array"|"scalar"|"absent","rows":[..],"rowCount":N}`，
     * `rows` 在两种带行的形状下都有（无论文档把它放在 `data` 本身还是 `list`/`records` 里）；
     * 契约不符返回 `{"ok":false,"error":".."}`。
     *
     * **空答案与错形状是两件事**：`"[]"` 是「没有记录」，形状不符是「契约变了」。合并这两者
     * 就会把契约变更报成「这个学生没跑过步」。
     */
    external fun entityDecode(requestJson: String): String

    /**
     * 一次网关调用签名用的会话文档，由 `core/src/session/mod.rs` 的 `Session` 自己拼。
     * `requestJson` 是 `{"uid","token","unid","sid","account","server","device":[九个值]}`，
     * `device` 的顺序见 `core/src/session/mod.rs` 的 `DEVICE_FIELDS`（个数不符会被拒）。
     *
     * 返回 `Session` 文档，或 `{"error":".."}`。**这份文档的形状归 core**：客户端以前用两个
     * 手抄的 data class 逐字段镜像 core 的结构体，任一边加字段都会静默丢掉，症状是服务端绑不上
     * 的那个请求头。
     */
    external fun sessionDocument(requestJson: String): String

    /**
     * 跑步中的检查点判定：哪些点已过、下一个是哪个。
     * `requestJson` 是 `{"op":"begin"|"update"|"next"|"rebuild"|"reset","state":[..],"points":[..],
     * "fix":{"lat","lng"},"sequential":..,"radius":..}`，返回 `{"ok":true,"points":[..],"passed":N,
     * "total":N,"next":<点>|null,"newlyPassed":[..]}` 或 `{"error":".."}`。
     *
     * 规则在 `core/src/session/checkpoints.rs`：25 m 闭区间、顺序跑一次只认第一个未过的点、
     * 随机跑认任意半径内的点、已过点不再变回未过。**这份规则以前在 Kotlin 里有两份**——
     * `CheckpointTracker` 与 `RunSessionState.nextCheckpoint` 各写一遍。
     */
    external fun checkpoints(requestJson: String): String

    /** Core library version: `<crate 版本>+<核心源文件集 sha256 前 12 位>`，见 [expectedCoreVersion]。 */
    external fun version(): String

    /**
     * 入库的 `libcampusrun_core.so` 应当报告的 core 版本，形如 `0.1.0+4feb42bd9aec`：crate 包版本
     * 拼上核心源文件集的 sha256 前 12 位，由 `core/build.rs` 在编译期注入（`core/src/ffi.rs` 的
     * `CORE_VERSION`，C ABI 的 `campus_version()` 与 JNI 的 `version()` 是同一个常量）。
     *
     * 为什么需要这个常量：两份 `.so` 是**入库产物**，Gradle 里没有任何 task 会重新编译它们，所以
     * 「APK 里的 core 是哪份源码编出来的」要靠两个钉子共同回答。`jniLibs/SHA256SUMS` 钉字节
     * （`verifyCoreChecksums` 在打包前校验），这个常量钉源码。只重编 `.so` 而不改这里，或者改了
     * core 源码却没重编，[assertCoreVersion] 都会在启动时报出来。
     */
    const val expectedCoreVersion = "0.1.0+e4a887add6f1"

    /**
     * 断言当前加载的 core 就是本仓库编出来的那一份。
     *
     * 不等只有三种原因：`.so` 没按当前源码重编、只重编了部分 ABI、常量没跟着更新。抛
     * `IllegalStateException`，带上两侧的值——这属于装配错误，不该被降级成一条日志。
     */
    fun assertCoreVersion() {
        val actual = version()
        check(actual == expectedCoreVersion) {
            "core 版本不符：期望 $expectedCoreVersion，实际 $actual。" +
                "按 `.agents/knowledge/core-abi-surface.md` 的产物契约重编 .so，再同步 " +
                "jniLibs/SHA256SUMS 与本常量。"
        }
    }
}
