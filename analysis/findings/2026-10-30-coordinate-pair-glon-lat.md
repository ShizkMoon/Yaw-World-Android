# `lon/lat` 不是 WGS-84：两对坐标的真实关系

日期：2026-10-30。只读分析（既有 probe 产物 + 客户端源码），不碰设备、不新发请求。

## 0. 一句话结论

`glon/glat` 是 GCJ-02，`lon/lat` **不是 WGS-84**——它比 `glon/glat` 稳定偏
`+0.006471°` 经 / `+0.006246°` 纬（约 **962 m**、方位角 **169–171°**），量级同 BD-09
但常数与标准 BD-09 差 35–40 m。旧文档（`docs/24:1022,1037`、`docs/25:183`、
`docs/22:151`、`client/README.md:206,257`）的「`lon/lat` = WGS-84」是错的。
客户端原来的 WGS-84 兜底路径在真机上会偏 **1289 m**，已改成 BD-09 逆变换。

## 1. 证据

### 1.1 两对坐标指同一个位置

样本：`analysis/api/probe-out/` 下 8 个含 `pointsResModels` 的响应，去重后 **17 个不同点位**。
逐点计算「`glat/glon` 相对 `lat/lon` 的位移」，17 个点给出 **同一向量**：

```
点位            残差m       dE       dN   方位角°
主干道1         37.4     -6.9    +36.7    349.3
体育馆旁         39.7     -7.4    +39.0    349.3
田径场4         41.5     -7.6    +40.8    349.4
…（17 个点方位角 349.3–349.7°）
```

残差（相对 BD-09 逆变换后的理论位置）只有 35–41 m，且**方向恒定为 349–350°**——说明
两对坐标描述的是同一点，差异是纯粹的基准偏移，不是「两个不同的坐标」。若两者是不同地点，
17 个点的残差不会落在同一条方位角上。

### 1.2 全量偏移统计

覆盖打卡点 + 围栏顶点共 **257 个点**，其中同时带两套坐标的 **109 个**：

| | 均值 | σ | 换算 | 标准 BD-09 | 偏差 |
| --- | --- | --- | --- | --- | --- |
| `lon − glon` | `+0.0064706` | `4.3e-6` | 0.4 m | `+0.006500` | −3 m |
| `lat − glat` | `+0.0062459` | `2.23e-5` | 2.5 m | `+0.006000` | +27 m |

σ 只有 0.4 m / 2.5 m，是**常数偏移**，不是随机噪声。

### 1.3 WGS-84 假设被直接证否

把 `lon/lat` 当 WGS-84，按标准 `wgs84ToGcj02` 转换，与实测 `glon/glat` 比：

| 假定 | 平均残差 | 范围 |
| --- | --- | --- |
| `lon/lat` = WGS-84，转成 GCJ-02 | **1289.0 m** | 1289.4–1290.5 |
| `glon/glat` = GCJ-02，转回 WGS-84 | 1290.0 m | 同上（互为反函数） |
| 不做任何转换（当 GCJ 直接用） | 962 m | — |

**转成 WGS-84 比不转换还远 326 m**，因为标准 GCJ 偏移在本纬度只有 637 m
（`+0.00548°` 经 / `−0.00269°` 纬，方向还相反），而实测偏移是 962 m。

### 1.4 也不是标准 BD-09

| 变换 | 残差均值 | 范围 |
| --- | --- | --- |
| BD-09 完整逆（含旋转项，标准版） | 38.6 m | 35.1–41.5 |
| BD-09 仅减常数（`−0.0065/−0.006`） | **28.5 m** | 25.3–31.1 |
| BD-09 旋转项取反 | 39.0 m | — |

加旋转项反而更差 → 服务端这一对只做了「常数平移」，没做 BD-09 的极坐标旋转。
剩下的 25–30 m 残差方向恒定（方位 173–174°），说明还差一个近似常数的量
（`lat −0.00027°` 量级），具体生成代码未知。

### 1.5 `glon/glat` 确系 GCJ-02

围栏 `api/v1/getGeoFenceForRun` 的 37 个顶点自带两套坐标，偏移统计与本结论一致
（`dlon` 极差 1.4 m、`dlat` 极差 7.5 m）。把打卡点投到围栏 bbox：

- `glon/glat` `(113.413449, 22.478424)` → **在围栏内**
- `lon/lat` `(113.419915, 22.484687)` → **在围栏外**

官方客户端（`RunSequencePImpl:200`、`RunRandomPImpl`）用的也是 `glon/glat`，
围栏几何、设备定位、地图三者都是 GCJ-02 —— 这一条不变。

## 2. 改动

### 2.1 客户端（原来会偏 1289 m 的真 bug）

真实响应每个点都带 `glon/glat`，所以 **live 路径不受影响**；受影响的是兜底：
服务端若某天只发 `lon/lat`（或未来换端点），旧代码会走 `wgs84ToGcj02`，把点算到
1289 m 之外，**落在围栏外**，表现为「点在地图外、永远到不了」。

| 文件 | 改动 |
| --- | --- |
| `client/app/src/main/java/com/campusrun/client/data/location/CheckpointRepository.kt:374-388` | `gcj02()` 兜底：`wgs84ToGcj02(...WGS84)` → `bd09ToGcj02(...BD09)`；注释写明实测依据 |
| `client/app/src/main/java/com/campusrun/client/data/location/CheckpointRepository.kt:313` | 类注释里的 「`lon/lat` (WGS-84)」 改正 |
| `client/app/src/main/java/com/campusrun/client/data/location/RunFence.kt:104-116` | 键表拆成 `gcjLonKeys/gcjLatKeys` 与 `bdLonKeys/bdLatKeys`；`parsePoint()` 原来把裸坐标打上 `GCJ02` 标签，现在走 `bd09ToGcj02` |
| `client/app/src/test/.../CheckpointParserTest.kt` | 三条断言跟着改：`theGcjPairWinsOverTheBarePair`、`aPointWithoutGlonGlatFallsBackThroughTheBd09Inverse`（新断言：位移落在 900–1020 m 且朝西南）、`legacyPointListKeysStillParse` |

`RunFence` 的旧行为是把裸坐标**直接标成 GCJ-02**（962 m 偏差），比 `CheckpointParser`
的 WGS 转换（1289 m）小，但同样是错的；现在两条路径一致。

### 2.2 文档

| 文件 | 旧 | 新 |
| --- | --- | --- |
| `docs/24-api-reference.md:1022` | 「`lon/lat` 是 WGS-84」 | 写明实测偏移与「不要用于几何计算」 |
| `docs/24-api-reference.md:1036-1038` | 同上 | 新增「坐标系」小节（257 点统计表 + 证否链） |
| `docs/25-run-session-contract.md:183` | 「**WGS-84**（与 `glon/glat` 差约 0.0065°）」 | 同结论，指向 `docs/24` §3.4.7 |
| `docs/22-client-minimal.md:150-151` | 「`lon/lat` 是 WGS-84」 | 改正 |
| `docs/22-client-minimal.md:162-165` | 「若误用另一基准的 `lon/lat`，轨迹会整体偏 600–700 m」 | 600–700 → 约 962 m，并说明裸坐标走 BD-09 逆变换 |
| `client/README.md:206,257` | 「`lon/lat` 是 WGS-84」 | 改正 |

`docs/17:33` 的「BD-09 只是 `SWLatLng.bLat/bLon` 兼容位，跑步链路恒 `-1.0`」是客户端
源码层面的结论（`FivePoint` 构造时 `bLat/bLon` 传 `-1`），与本结论不冲突：
服务端确实下发了 BD-09 量级的另一对，只是官方客户端不读它。

## 3. 测试

```
$ cd client && ./gradlew :app:testDebugUnitTest --console=plain --rerun-tasks
BUILD SUCCESSFUL
43 类 / 331 条 / 0 failures / 0 errors / 0 skipped
2026年 10月 30日 星期五 20:52:11 CST
```

中间一轮红过一次：新断言写成「朝西北」，实际反变换是朝**西南**（BD 相对 GCJ 偏东北，
逆变换自然往西南走）。改的是断言不是实现——数值算出来 `lat` 降、`lon` 降，这就是西南。

## 4. 仍未定论

1. **`lon/lat` 到底是谁产的**。常数量级是 BD-09，缺旋转项，再差 25–30 m。可能来源：
   某个用固定 `0.0065/0.006` 常数做 BD 转换的 SDK、或高德/百度对同一 POI 的两份缓存。
   要定论需要同点位在百度地图 SDK 里的真值做第三方对拍。
2. **`lat` 方向那 27 m 的系统差**。`dlon` 与标准 BD-09 只差 3 m，`dlat` 差 27 m —— 不对称。
   如果哪天拿到 `lon/lat` 的产出侧配置，可以直接验证。
3. **不改 `lon/lat` 就不影响任何现有功能**：live 的每个点都带 `glon/glat`，客户端优先读它。
   本轮修的是「万一只发裸坐标」时的正确性。

## 5. 复现

```bash
# 偏移统计（257 点 / 109 个双坐标点）
python3 - <<'PY'
import re,json,glob,math
pts=[]
for f in sorted(glob.glob('analysis/api/probe-out/*/*.http.txt')):
    t=open(f,encoding='utf-8',errors='replace').read()
    if 'pointsResModels' in t:
        m=re.search(r'"pointsResModels"\s*:\s*(\[.*?\])\s*,',t,re.S)
        if m: pts+=json.loads(m.group(1))
    if '"geoFences"' in t:
        m=re.search(r'"points"\s*:\s*(\[\{.*?\}\])\s*\}',t,re.S)
        if m: pts+=json.loads(m.group(1))
good=[p for p in pts if all(k in p for k in ('lon','lat','glon','glat'))]
dl=[p['lon']-p['glon'] for p in good]; dt=[p['lat']-p['glat'] for p in good]
print(len(pts),'点，其中',len(good),'个双坐标')
print('dlon', sum(dl)/len(dl), 'dlat', sum(dt)/len(dt))
PY
```
