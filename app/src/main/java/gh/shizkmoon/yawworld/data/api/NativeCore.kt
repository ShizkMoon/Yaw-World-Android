package gh.shizkmoon.yawworld.data.api

/**
 * JNI 桥到 Rust core（yaw-world-core 的单 crate `core`，产物 `libcore.so`）。对外面按层拆成七个 object，object 名直接编进 JNI 符号，
 * 调用点一眼可见归属哪层；对应的 Rust 门面表见 core 的 `src/ffi/mod.rs`，JNI 符号分组的
 * Rust 侧文档见 `src/jni.rs`：
 *
 * | object | 入口 | 层 |
 * | --- | --- | --- |
 * | [NativeProtocol] | apiCall / login / pathSign / buildRunPacket / obsPut / obsRunRead / obsReadTicketBody | 官方协议（底层，其余各层都建在它上面） |
 * | [NativeRun] | begin / restore / fix / tick / screenState / pause / resume / finish | 跑步判定引擎 |
 * | [NativeData] | schoolKey / schoolRoads / calorie / weight / cache* | 纯数据语义（调用方持路径） |
 * | [NativeSource] | geojson | 第三方 HTTP |
 * | [NativeSession] | sessionDocument / checkpoints / schoolMod* | 会话与跑步形状的文档 |
 * | [NativeSim] | simRun / simPreview / simRecord | 跑步记录生成器（core::sim） |
 * | [NativeCore] | version / setHttpProxy | 版本串与进程级传输配置 |
 *
 * 七个 object 各自 [System.loadLibrary]（同一份 `libcore.so`，重复加载是无操作）。
 */
object NativeCore {
    init {
        System.loadLibrary("core")
    }

    /** Core library version: `<crate 版本>+<核心源文件集 sha256 前 12 位>`，由 core 仓库的 `build.rs` 在编译期注入。 */
    external fun version(): String

    /**
     * 设置 core 全部 HTTP 调用走的代理（ureq 层，Java 网络栈看不到）。`""` 清除。
     * 返回 `{"ok":true}`，URL 解析失败返回 `{"error":".."}`。
     *
     * 为什么存在：Android 的全局代理（`settings put global http_proxy`）只对 Java 网络栈生效，
     * 应用进程拿不到，core 的 ureq 读不到任何环境变量——无网真机联调靠 adb reverse + 这里显式传入。
     */
    external fun setHttpProxy(url: String): String
}

/** 官方协议门（底层）：端点、签名、信封、OBS 通道、上传包。这层的调用方必须懂协议。 */
object NativeProtocol {
    init {
        System.loadLibrary("core")
    }

    /**
     * 发一次网关请求，请求与响应都在 core 里成形。
     *
     * `requestJson` 是 `{"endpoint":<行名>,"params":<体文本>,"vars":{..},"session":<会话文档>}`；
     * 方法、路径、23 个公共头 + `Authorization` + `headerSign`、包体信封与响应信封都由
     * `yaw-world-core/protocol/src/api/call.rs` 决定。返回 `{"endpoint","ok","status","error","message","dataJson",
     * "raw","decrypted"}`：`status` 为 0 表示请求没发出去，`decrypted` 是解开信封后的明文。
     * 输入不成形（行名不认识、占位符没值）时返回 `{"error":..}`。
     */
    external fun apiCall(requestJson: String): String

    /**
     * 一次密码登录。`requestJson` 是 `{"session":<匿名会话>,"account":..,"password":..,
     * "loginType":..,"uuid":..}`，返回 `{"request","result","session","sessionError"}`；
     * 登录包体、`Authorization` 头与两层信封都由 core 生成，Kotlin 不拼。`result` 是
     * [apiCall] 的同一份结果文档，`session` 只在 `error == 10000` 且带 token/uid 时存在。
     */
    external fun login(requestJson: String): String

    /**
     * 跑域请求体签名：`md5((origin + path).replace("https","http") + salt5)`。
     * `requestJson` 是 `{"path":..,"origin":?,"salt":?}`，返回 `{"sign":..}`。
     */
    external fun pathSign(requestJson: String): String

    /**
     * 生成一次跑步的上传包体，`requestJson` 是 `{"rrid":..,"salt5":..,"input":<ReportInput>}`，
     * 与 ffi 辅助层的 `build_run_packet_json` 同一份实现（模型定义见 `yaw-world-core/protocol/src/api/report/mod.rs`）。
     *
     * 返回 `{"body","envelope","objectKey","runData","stepsPerTenSec","speedPerTenSec",
     * "laps","segments","fivePointJson","locJson","signFields","originalSign","signature",
     * "distanceMeters","durationSeconds","steps","calorie","speed","avgStepFreq",
     * "totalAscent","useMobilityTools","status"}`；输入不是一份报告时返回 `{"error":..}`，
     * 调用方必须先查 `error`。
     */
    external fun buildRunPacket(requestJson: String): String
    /**
     * 存档跑步（`TrackStore` 落盘的 `StoredRun` 文档原样）→ 上传包体，一次调用。`requestJson`
     * 是 `{"savedRun":<StoredRun 原样 JSON>,"context":{uid,unauthorized,address,
     * zoneOffsetSeconds,selDistance,policy,selMinRunTimeSeconds,timeInterval,unqualifiedRate,
     * stepBottom,intervalStepModel,speedStandard,speedTop,stepTop,teacherName,weightKg,male,
     * "uuid"?,"nowMillis"?},"rrid","salt5"}`。
     *
     * 返回 `buildRunPacket` 的同一份包体文档外带 `"reportInput"`（包体由它算出，诊断导出读）
     * 与 `"snapshot"`：存档没有快照时 core 按官方口径铸造一份（`startTime` 校准回退、
     * `stopTime` 的旧记录 `endedAt` 兼容路径、`flag` 的确定性抖动）并随答带出，调用方持久化；
     * 已有快照的原样复用（`snapshot` 为 `null`）。返回 `{"error":..}`：存档没有样本、缺
     * `uuid`、或字段不成形。存档里的 NaN 字面量按「缺测」宽容读。
     */
    external fun savedRunPacket(requestJson: String): String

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
     * "columnBytes":{列:字节数}}`，或 `{"error":".."}`。规则在 `yaw-world-core/protocol/src/api/obs_read.rs`。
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
     * 写路径的预签名 PUT 票据体。`requestJson` 是 `{"objectKey":..}`，返回请求体字符串
     * （`bucketName` 为写路径常量、`method:"Put"`、`contentType:"text/plain"`）。与读路径的
     * [obsReadTicketBody] 只差这两处。
     */
    external fun obsPutTicketBody(requestJson: String): String
    /**
     * `obs/temporary/url` 的 `data` → 票据。`requestJson` 是 `{"data":<data 原文>}`，返回
     * `{"ticket":{"signedUrl","headers":[{name,value}…]}|null,"note":".."}`：对象形状要带
     * 头（没有它签名就缺在请求里），裸 URL 形状只在无查询串时接受。
     */
    external fun obsTicketParse(requestJson: String): String
}

/**
 * 跑步判定引擎（`yaw-world-core/protocol/src/collect/mod.rs`）：Kotlin 只推事件，引擎持跑步状态并回答。
 * 判定层在 Rust，进程内单会话。八个入口一一对应 `Collector::begin/restore/fix/tick/screen_state/
 * pause/resume/finish`（旧名 `NativeCore.collector*` 的前缀由 object 名承担），全部是
 * 「一个 JSON 文档进、一个 JSON 文档出」；钟（`nowElapsedMillis` = `SystemClock.elapsedRealtime`，
 * `nowWallMillis` = `System.currentTimeMillis`）由调用方传，引擎不读平台钟。
 *
 * 出口的每一行是报文里的十一键（`lat`/`lng`/`timestampMillis`/`accuracyMeters?`/
 * `altitudeMeters?`/`satellites`/`rowType`/`startsNewSegment`/`locType`/`rowState`/
 * `stepDistance`），**没有** `bdG` 与 `speed`：那两列是报文层从 `locType` + `satellites`
 * 和几何自己派生的（`yaw-world-core/protocol/src/api/report/rows.rs`）。文档不成形时返回
 * `{"error":..}`。
 */
object NativeRun {
    init {
        System.loadLibrary("core")
    }

    /** 起跑：`{"nowElapsedMillis","nowWallMillis","timeIntervalSeconds"?,"fence"?}` 进，快照出。 */
    external fun begin(requestJson: String): String

    /** 进程死亡后重建：持久化的会话 + `samples`/`stepRows`/`speedRows` + 两个钟进，快照出。 */
    external fun restore(requestJson: String): String

    /** 一个定位点：坐标已是 GCJ-02，返回这一行、`appended`、拒绝原因与 `addedMeters`。 */
    external fun fix(requestJson: String): String

    /** 计时器一拍：推进跑步钟，必要时结一个 10 秒窗口（`row.steps` / `row.speed`）。 */
    external fun tick(requestJson: String): String

    /** 屏幕亮/灭广播：`{"screenOff":bool,"nowWallMillis":..}`。行里的 `rowState` 只进不退。 */
    external fun screenState(requestJson: String): String

    /** 暂停：`{"nowElapsedMillis":..}` 进，快照出；暂停的那段不进跑步钟。 */
    external fun pause(requestJson: String): String

    /** 继续：恢复后的第一个有效点会写成 8 行、不加距离。 */
    external fun resume(requestJson: String): String

    /** 收尾：返回最终快照（`distanceMeters` 与跑步钟就是落库记录引用的那两个数）。 */
    external fun finish(requestJson: String): String
}

/**
 * 数据层（`yaw-world-core/protocol/src/data/`）：客户端 `data/` 的纯逻辑——校名归一化与 digest、
 * 路网清单与几何解析、按 key 读写的文件缓存。仍然是一份 JSON 进、一份 JSON 出；
 * 路径（缓存根）由调用方给，core 不读平台钟、不选目录。文档不成形时返回 `{"error":..}`，
 * 调用方先查字段再取值。
 */
object NativeData {
    init {
        System.loadLibrary("core")
    }

    /**
     * 校名 → digest。`requestJson` 是 `{"name":..}`，返回 `{"normalized","digest"}`：
     * 归一化（NFKC → 去空白与标点 → 小写）是缓存键的契约，改它等于让已缓存的条目全部失效。
     */
    external fun schoolKey(requestJson: String): String

    /**
     * 单校 GeoJSON → 路网。`requestJson` 是 `{"geojson","digest","label","url"}`，返回
     * `{"ok":true,"digest","label","sourceUrl","roads":[{"name","points"}],
     * "rings":[..],"areas":[{"name","points"}],"frame":{south,west,north,east}|null}`；
     * `points` 是 `[lat,lng]` 的 GCJ-02。画不出任何要素时返回 `{"ok":false}`。
     */
    external fun schoolRoads(requestJson: String): String

    /**
     * 报文里的千卡（整段平均配速那条）。`requestJson` 是 `{"profileWeightKg","male",
     * "distanceMeters","durationSeconds"}`，返回 `{"kcal":N}`。
     */
    external fun calorie(requestJson: String): String

    /** 算千卡用的体重，带官方兜底（男 67 kg / 女 54 kg）：`{"profileWeightKg","male"}` → `{"weightKg":N}`。 */
    external fun weight(requestJson: String): String

    /**
     * 读一条缓存。`requestJson` 是 `{"root","policy":"slug"|"digest","maxBytes","maxEntries",
     * "key","ttlSecs"?,"nowSecs"?}`，返回 `{"state":"fresh"|"stale"|"missing","text",
     * "dataBase64"}`：命中时两个值字段只填一个，非 UTF-8 的值走 `dataBase64`。
     */
    external fun cacheRead(requestJson: String): String

    /** 写一条缓存并淘汰到 `maxEntries` 以内：同一份文档再加 `"text"` 或 `"dataBase64"`，返回 `{"ok":true}`。 */
    external fun cacheWrite(requestJson: String): String

    /** 盘上的键：`{"root","policy","maxBytes","maxEntries"}` → `{"keys":[..]}`，已排序。 */
    external fun cacheKeys(requestJson: String): String

    /** 删一条缓存；删不存在的是 `{"ok":true}`。 */
    external fun cacheDelete(requestJson: String): String
    /**
     * 历史页的逐条计入统计：整个已加载的记录列表进，每条的计入里程与服务端是否认账出。
     * `requestJson` 是 `{"records":[{"id","complete","startMillis","validDistanceMeters"}…],
     * "mod":"<mod 原文>","sex":<0|1>,"zoneOffsetSeconds":<设备 UTC 偏移秒>}`，返回
     * `{"rows":{"<id>":{"credited":<米>,"invalid":<bool>}},"creditedTotal":<米>}` 或
     * `{"error":".."}`。
     *
     * 口径在 `yaw-world-core/protocol/src/data/credited.rs`：单条先过起计线（`minDistance`），
     * 同一自然日（设备时区）的有效跑按开跑时刻依次共用每日上限（`dayGoal`）；无效记录
     * （`complete == false` 或开跑时刻不在 mod 的 `validTime` 窗内）记 0 且不占当日额度。
     * mod 文本缺失或解析不了时不截断、只按 `complete` 判——与 Kotlin 原实现加载 mod 前的读法一致。
     */
    external fun historyTable(requestJson: String): String
    /**
     * 「今天已被服务端计入的里程」总数（模拟页预览扣每日上限用）。请求文档与返回形状同
     * [historyTable]（`records` 只传今天的记录，调用方读 `creditedTotal`）。
     */
    external fun creditedToday(requestJson: String): String
    /**
     * 记录详情成表。`requestJson` 是 `{"detail":<recordDetail 的 data>}`，返回
     * `{"record":{uuid,rrid,startedAtMillis,distanceMeters,validDistanceMeters,durationSeconds,
     * calorieKcal,totalSteps,avgStepFreq,paceSecondsPerKm,statusInfo,appealStatus,canAppeal,
     * totalAscentMeters,averagePowerWatts,complete}|null}`：`startTime` 缺失时 `record` 为
     * `null`（调用方按「没有详情」渲染）；`speed` 是分/公里，×60 归一成秒/公里。
     */
    external fun recordDetailForm(requestJson: String): String
    /**
     * 历史列表成表 + 逐条计入判定，一次调用。`requestJson` 是
     * `{"records":[<records 的 bean>…],"mod":<mod 原文>,"sex":<0|1>,"zoneOffsetSeconds":<偏移秒>}`，
     * 返回 `{"rows":[{id,startedAtMillis,distanceMeters,validDistanceMeters,durationMillis,
     * complete,rrid,credited,invalid}…],"creditedTotal":<米>}` 或 `{"error":".."}`，行序保持
     * 调用方顺序；`startTime` 缺失的行被丢弃（调用方按「该行不可渲染」处理）。计入与
     * [historyTable] 同一引擎（起计线 + 同日依次扣上限）。
     */
    external fun historyForm(requestJson: String): String
    /**
     * 学期卡成表。`requestJson` 是
     * `{"homePageData":<home/page 的 data>|null,"personalData":<v41 的 data>|null,
     * "summaryData":<recordssummary 的 data>|null,"records":[<records 行>…]?,"mod"?,"sex"?,
     * "zoneOffsetSeconds"?,"nowMillis"}`，返回
     * `{"homePage":{sid,goalKm,sname,hasAnyUsefulField}|null,"homeNote"?,"personal":{sid,sname}|null,
     * "personalNote"?,"summary":{distanceKm,goalKm,progressPercent,validKm,sname,semesterCount,
     * semesterValidCount}|null,"summaryAllZero":bool,"window":{startDay,endDay,fraction}|null,
     * "counts":{count,valid}|null}`。计数从 records 自己数（服务端计数键恒 0），开跑在
     * `validTime` 窗外的不计——与 [historyTable] 同一窗口判定。`window` 是日期条的学期窗：
     * mod 的 `validDate` 优先，缺时官方学期起止（`semesterInfo` 按 sid 取行 / v41 的
     * `startDate`/`endDate`，epoch 毫秒）。编排（哪个端点、要不要重试）与错误话术留给调用方。
     */
    external fun semesterCard(requestJson: String): String
    /**
     * 进展页成表。`requestJson` 是
     * `{"records":[<records 的 bean>…],"mod":<mod 原文>,"sex":<0|1>,
     * "zoneOffsetSeconds":<偏移秒>,"nowMillis":<墙钟>}`，返回
     * `{"totalDistanceMeters":<米>,"weekDistanceMeters":<米>,
     * "calendar":[{epochDay,dayOfMonth,isToday,ran}×7（周一→周日）],
     * "best":{"week":{longestDistanceMeters,longestDurationSeconds,bestPaceSecondsPerKm},
     * "month":{…}}}` 或 `{"error":".."}`。累计/本周跑量按 `totalDis` 求和；日历 `ran` 与
     * best 按计入引擎判定的有效记录（`credited > 0`），与 [historyForm] 同一口径。
     */
    external fun progressForm(requestJson: String): String
    /**
     * 老师绑定读成表。`requestJson` 是 `{"data":<student/get/class 的 data>}`，返回
     * `{"teachers":[{id,name,title,className,staffNo,tags,classId,teacherMid,classes,isBound}…],
     * "quitClass":<bool>,"semesterName":<string>|null,"boundTeacher":<id>|null}` 或
     * `{"error":".."}`：`classes` 里每班是 `{cid,className,myClass,maxStudent,studentCount}`
     * （绑定老师的班上两个计数键为 null），`boundTeacher` 是 `myTeacher` 那行（多行取第一行），
     * 全 false 时为 null——退学期读法的形状。行按 `mid` 去重（首行保留）；`mid` 为 0 或名字
     * 空白的行被丢弃。口径在 `yaw-world-core/protocol/src/api/forms.rs` 的 `teacher_list`。
     */
    external fun teacherList(requestJson: String): String
    /**
     * 跑步收尾判定。`requestJson` 是
     * `{"durationSeconds","distanceMeters","checkpoints"?:[{"isPass","isFixed","position"}…],
     * "selDistanceMeters"?,"selRunTimeSeconds"?,"policy"?,"destinationDistanceMeters"?}`：
     * `checkpoints` 缺省时只答 `{"uploadable":<bool>}`（官方 30 s / 100 m 上传门）；给了
     * `checkpoints` 就按服务端 `policy` 选状态机（0/未知→随机、1→顺序、2→终点），补出
     * `{"complete":<bool>,"unCompleteReason":<int>}`。`destinationDistanceMeters` 不是数字
     * （Kotlin 无法序列化 NaN）读作「没有最后一钉」。口径在
     * `yaw-world-core/protocol/src/data/verdict.rs`，含 BigDecimal HALF_UP 千米圆整。
     */
    external fun runVerdict(requestJson: String): String
}

/**
 * 第三方 HTTP（`yaw-world-core/protocol/src/source/`）：**只发一个请求**，预算由调用方传
 * （`timeoutMillis`）。运行时逆地理（高德/Nominatim）自 2026-12-14 退役：上传 `address` 读
 * mod 的 `meta.address`（官方记录页地址原文），不再有每次跑步的第三方调用。
 */
object NativeSource {
    init {
        System.loadLibrary("core")
    }

    /**
     * 一份第三方文档（URL 由调用方持有），原样取回文本。`requestJson` 是
     * `{"url","timeoutMillis"?}`，返回 `{"ok":true,"geojson":"<文档>"}` 或
     * `{"ok":false,"failure":".."}`。school mod 有自己的下载入口（[NativeSession.schoolModDownload]，
     * 带解析）；本入口留给 debug 覆盖文档这类调用方自己持 URL 的抓取。
     */
    external fun geojson(requestJson: String): String
}

/**
 * 会话与跑步形状的文档（`yaw-world-core/protocol/src/session/`）：调用方交进服务器或自己缓存已给的
 * 内容，读回一份「形状即产品」的文档——没有端点、没有信封、没有要签的东西。
 */
object NativeSession {
    init {
        System.loadLibrary("core")
    }

    /**
     * 检查 mod 清单：一所学校在 `yaw-world-school-modules` manifest 里的 ref 列表（文档序，
     * 旧在前**新在后**）。`requestJson` 是 `{"school":"..","timeoutMillis"?}`，返回
     * `{"ok":true,"hash":"<7 位>","refs":[..]}`、`{"ok":false,"notPublished":true,"failure":..}`
     * （清单里没有这所学校）或 `{"ok":false,"failure":..}`（清单没取到）。
     *
     * 客户端用 refs 展示切换列表并自己决定要不要下载（有现成缓存就只调 [schoolModParse]）。
     */
    external fun schoolModManifest(requestJson: String): String

    /**
     * 下载 mod 文件并**自动读取**：清单查最新 ref（或按 `"ref"` 指定，供切换），下载后解析，
     * 两个结果一起回。`requestJson` 是 `{"school":"..","ref"?:"..","timeoutMillis"?}`，返回
     * `{"ok":true,"hash","ref","text":"<文档原文>","doc":{school,policy:[两槽展开的规则带],
     * validTime,fencePoints,roads,updatedAt,address}}`——调用方缓存 `text`，属性直接读 `doc`；
     * `{"ok":false,"notPublished":true}`、`{"ok":false,"parseFailed":true,"failure":<缺哪段>}`
     * 或 `{"ok":false,"failure":..}`。
     */
    external fun schoolModDownload(requestJson: String): String

    /**
     * 读取缓存的 mod 文本（**无网络**）：解析为与 [schoolModDownload] 的 `doc` 相同的属性。
     * `requestJson` 是 `{"text":"<mod 原文>"}`；文档缺段时返回 `{"error":"mod 缺少 <段>"}`。
     * 同一份文本永远解析出同一份属性，客户端有可用缓存时只走这里。
     */
    external fun schoolModParse(requestJson: String): String
    /**
     * mod 的两个准入判定：一次开跑时刻是否落在 `timeWindows` 窗内、是否落在 `semesterWindows[0]`
     * 学期内。`requestJson` 是 `{"text":<mod 原文>,"startMillis":<开跑时刻>,"zoneOffsetSeconds":<UTC 偏移秒>}`，
     * 返回 `{"inValidTime":<bool|null>,"inValidDate":<bool|null>}`（`null` = 规则没带该阈值）
     * 或 `{"error":".."}`（窗口或学期字段残缺，与客户端原读法一致）。
     *
     * 这是窗口/学期判定的唯一实现：历史页徽章（[historyTable]）、模拟页预览（经
     * [NativeSim.simPreview] 的 `inValidTime`/`inValidDate` 传入）与我的页都读它。
     */
    external fun modCovers(requestJson: String): String

    /**
     * 一次网关调用签名用的会话文档，由 `yaw-world-core/protocol/src/session/mod.rs` 的 `Session` 自己拼。
     * `requestJson` 是 `{"uid","token","unid","sid","account","server","device":[九个值]}`，
     * `device` 的顺序见 `yaw-world-core/protocol/src/session/mod.rs` 的 `DEVICE_FIELDS`（个数不符会被拒）。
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
     * 规则在 `yaw-world-core/protocol/src/session/checkpoints.rs`：25 m 闭区间、顺序跑一次只认第一个未过的点、
     * 随机跑认任意半径内的点、已过点不再变回未过。**这份规则以前在 Kotlin 里有两份**——
     * `CheckpointTracker` 与 `RunSessionState.nextCheckpoint` 各写一遍。
     */
    external fun checkpoints(requestJson: String): String
    /**
     * 点位请求 + 应答成表，一次调用。`requestJson` 是
     * `{"session":<会话文档>,"longitude","latitude","selectedUnid","runAreaId","distance","uuid"}`，
     * body 与 `sign`（`md5((origin + path).replace("https","http") + salt5)`）都由 core 拼——
     * 这是最后一个还在 Kotlin 拼 body 的请求。返回该次调用的结果文档外带 `"points"`：
     * `[{id,name,gcj02:{latitude,longitude},radiusMeters,isFixed}…]`（`glon/glat` 优先，裸对走
     * BD-09 反变换；解析宽容，认不出的形状答空表，调用方报「没有点位」）。
     */
    external fun fivePoint(requestJson: String): String
    /**
     * `runModePolicy` 读取 + 规则表。`requestJson` 是
     * `{"session":<会话文档>,"selectUnid":<校区 unid>}`，返回结果文档外带
     * `"policy":{policy,minDistance,dayGoal,minRunTime,timeInterval,unqualifiedRate,stepBottom,
     * intervalStepModel,speedStandard,speedTop,stepTop,freedomElectronicFence,areas[...],
     * geoFenceUpdateTime,message}`，或 `{"error":".."}`（业务错误码除 0/10000、缺 `policy`）。
     */
    external fun runPolicy(requestJson: String): String
    /**
     * 围栏环 → `SportRecord.geoFencesJson` 的 blob。`requestJson` 是
     * `{"fences":[{id,name,points:[{latitude,longitude}],"barePoints"?:[...]}]}`，返回
     * `{"geoFencesJson":"[{distance,id,name,points[{glat,glng,lat,lng}]}]"}`：顶点带双基准，
     * 服务端自带的裸对原样引用，GCJ-only 的环用 `gcj02ToBd09` 补齐。
     */
    external fun geoFencesJson(requestJson: String): String
    /**
     * 一份草稿的整条提交链，一次调用。`requestJson` 是
     * `{"session":<会话文档>,"draft":<Draft>,"validTime"?:[["HH:mm:ss","HH:mm:ss"],…]}`。
     * Draft 的 `input` 是包体的 camelCase 字段文档（与 `savedRunPacket` 的 `reportInput`
     * 同形状，外加 `salt5`/`rrid`），`now_millis`/`duration_seconds`/`fallback_seed` 是
     * 链的三项时钟输入；`validTime` 缺席即拒绝（`NoWindow`），不发送。
     *
     * 准入拒绝返回 `{"refusal":"NoWindow"|"StartOutsideWindow{..}"|"StopOutsideWindow{..}"}`
     * （无包体、无请求发出——start 的选取与 last-hour 回落由 core 按 TODO 定稿规则做）；
     * 否则返回 `{"steps":[{state:"accepted"|"stopped"|"failed",result|reason}…]}`（gmttime →
     * obsTicket → OBS PUT → save/record 官方顺序，重复 10304 记 accepted、验签失败重发一次
     * originalSign 后停）外带 `{"packet":{body,envelope,objectKey,signature},"startMillis",
     * "stopMillis"}`。`{"error":".."}`：会话/草稿不成形。
     */
    external fun submitChain(requestJson: String): String
}
