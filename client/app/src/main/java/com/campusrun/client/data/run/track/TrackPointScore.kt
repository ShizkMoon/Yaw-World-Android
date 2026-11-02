package com.campusrun.client.data.run.track

/**
 * 官方 `SportJniUtils.isValidPoint`（`libswsport.so` arm64 `0x10e84`）的加权打分制，纯函数、无
 * Android 依赖，判定口径逐条来自 `analysis/findings/2026-11-02-native-point-filter.md` §3 与
 * `analysis/findings/2026-11-02-point-filter-scoring-plan.md` §6 阶段 2。
 *
 * 官方把四个维度相加，`score > 65` 才收点（严格大于，65 本身被拒）：
 *
 * | 维度 | 官方的值 | 取值 → 分 |
 * | --- | --- | --- |
 * | 卫星数 `count` | `AMapLocation.getSatellites()` | `<3 / 3–4 / 5–7 / 8–14 / >=15` → `0 / 5 / 15 / 25 / 30` |
 * | GPS 状态 `bdG` | `AMapLocation.getGpsAccuracyStatus()` | `1 / 2 / 其它` → `30 / 20 / 15` |
 * | 精度 `radius` | `AMapLocation.getAccuracy()`（米） | `<10 / [10,50) / [50,100) / >=100` → `30 / 20 / 10 / 0` |
 * | 速度 `bdS` | `AMapLocation.getSpeed()`（m/s） | `>0` → `10`，否则 `0` |
 *
 * 硬条件另有两条：`locationType == 1`（GPS）与「坐标与上一点完全相等则拒」。它们不在分数里，
 * 由 [com.campusrun.client.data.run.track.RunTrack.append] 与 [isGps] 判。
 *
 * **四个维度里只有三个能如实拿到**：
 *
 * - `satellites` 来自 `GnssStatus.usedInFix` 的计数（与官方 `getSatellites()` 是同类量，
 *   但不是同一个来源）；
 * - `accuracy` 来自 `Location.getAccuracy()`；
 * - `speed` 来自 `Location.getSpeed()`（m/s，与官方同单位）。
 *
 * `bdG` **拿不到等价物**：高德 `getGpsAccuracyStatus()` 的值在 dex 里只有 setter、没有任何调用点
 * （`analysis/findings/2026-11-02-point-filter-scoring-plan.md` §1.2），平台 API 也没有「GPS 质量
 * 等级」这种量。这里按「**未知按最差算**」固定给它该维度的**最低档 15 分**（官方 `其它` 分支），
 * 不用精度派生、不猜 1/2 —— 那等于把精度重复计进第二个维度，是编数据。代价是同一组三真维下
 * 我们永远比官方少最多 15 分，所以**只会更严，不会把官方拒的点收进来**。
 *
 * 两个必须知道的风险（如实写在这里，不美化）：
 *
 * 1. **`satellites == 0` 会落 `<3` 一档、给 0 分。** 官方拿的是高德 `getSatellites()`，我们拿
 *    `GnssStatus.usedInFix` 的最近一次计数；[com.campusrun.client.data.location.AndroidLocationSource]
 *    在无 GNSS 硬件、只有网络定位、演示夹具、以及冷启动尚未收到 GNSS 回调时都会报 0。打分制上线
 *    后这类点即使精度好、在动，也最多 `0 + 15 + 30 + 10 = 55` —— **全部被拒（行 `-1`）**。
 *    这是「未知按最差」的直接后果，不是 bug；上传行里的 `count` 也是 0，官方在那个场景同样无从
 *    填出真实卫星数。
 * 2. **`speed` 为 `NaN` 时给 0 分。** `Float.NaN > 0f` 为 `false`，自然落到 0 分档，与「未知按
 *    最差」一致。不要为了「未知也放行」加 `isNaN() ||` 特判成 10 分。
 */
internal object TrackPointScore {
    /** 官方 `cmp w8, 0x41` 之后 `cset hi`：**严格大于** 65 才收点。 */
    const val ACCEPT_THRESHOLD = 65

    /**
     * `bdG` 维度的固定分：官方 `其它`（既非 GOOD=1 也非 BAD=2）档取 15，是本客户端唯一诚实的
     * 取值。见类注释。
     */
    const val GPS_STATUS_POINTS = 15

    /**
     * `locationType == 1` 的**近似**：平台 `Location.getProvider()` 返回 `"gps"`。
     *
     * 官方 `1` 是高德自己的判定，包含「GPS 为主 + 网络/缓存补偿」的结果；`provider` 只说明这条
     * fix 由哪个 provider 产出。两者在正常跑步时高度重叠、弱信号下会分叉。这是近似，不是等价
     * （`analysis/findings/2026-11-02-point-filter-scoring-plan.md` §1.4）。
     */
    const val GPS_PROVIDER = "gps"

    /** `0x10e88`：`satellites < 3` → 0；`<5` → 5；`<8` → 15；`<15` → 25；否则 30。 */
    fun satellitePoints(satellites: Int): Int = when {
        satellites < 3 -> 0
        satellites < 5 -> 5
        satellites < 8 -> 15
        satellites < 15 -> 25
        else -> 30
    }

    /**
     * `0x10f18` 起的浮点分支：`< 10` → 30；`[10, 50)` → 20；`[50, 100)` → 10；`>= 100` → 0。
     *
     * `NaN`（平台没报精度）走 `< 10f` 的否定分支直到最后，与「`>=100`」同档给 **0 分**：官方
     * 对 NaN 也是 0 分（`fcmp` 与任何数比较都不成立），所以这里既与 native 一致，也符合「未知按
     * 最差算」。不要给 NaN 折中一个 20 或 30。
     */
    fun accuracyPoints(accuracyMeters: Float): Int = when {
        accuracyMeters < 10f -> 30
        accuracyMeters < 50f -> 20
        accuracyMeters < 100f -> 10
        else -> 0
    }

    /** `0x10fcc`：`speed > 0` → 10，否则 0。`0.0`、负值、`NaN` 都是 0 分。 */
    fun speedPoints(speedMetersPerSecond: Float): Int =
        if (speedMetersPerSecond > 0f) 10 else 0

    /** 三个真维之和 + `bdG` 的固定下界。 */
    fun score(satellites: Int, accuracyMeters: Float, speedMetersPerSecond: Float): Int =
        satellitePoints(satellites) + GPS_STATUS_POINTS +
            accuracyPoints(accuracyMeters) + speedPoints(speedMetersPerSecond)

    fun accepts(score: Int): Boolean = score > ACCEPT_THRESHOLD

    /** `locationType == 1` 的近似，见 [GPS_PROVIDER]。 */
    fun isGps(provider: String): Boolean = provider == GPS_PROVIDER
}
