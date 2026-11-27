---
name: geo-datums
description: 地理坐标三套基准：围栏/点位 GCJ-02+BD-09 双写、轨迹 GCJ-02、GeoJSON 是 [lon, lat]
updated: 2026-11-28
---

# 地理坐标有三套基准

| 用途 | 字段 | 基准 |
| --- | --- | --- |
| 围栏 / 打卡点 | `glat/glng` | GCJ-02（客户端画图与判定都用这套） |
| 围栏 / 打卡点 | `lat/lng` | BD-09 量级（读错偏约 962 m，见下） |
| 轨迹 | `gLat/gLng` | GCJ-02 |
| GeoJSON 文件 | `[lon, lat]` | 与 app 的 `GeoPoint`（纬度在前）**顺序相反** |

**换轴错误不会报错，只会把整个校园画到别的半球。**

- 转换只在 `data/map/GeoJsonFeatures.kt` 一处做，core 侧唯一一处 `[lon, lat]` → 纬度在前在 `school_roads::point_of`，各有测试钉住。
- `dumpsys location` 给的设备坐标是 WGS-84，点位 `glat/glon` 是 GCJ-02，两者直接算距离差约 637 m（大于校园尺度）；必须先 `wgs84ToGcj02` 再比。真机联调里 UI 显示的距离只有转换后才对得上。

## 取点响应两对坐标的实测结论

打卡点/围栏顶点都带 `glon/glat` 与 `lon/lat` 两对，描述**同一个位置**但相差约 962 m：

- **`glon/glat` 就是 GCJ-02**——客户端只用这一对。
- **`lon/lat` 不是 WGS-84**：把它当 WGS-84 转成 GCJ-02 反而更远（1289 m）。实测偏移落在 BD-09 量级（方位角 169–171°），但与标准 BD-09 常数差 35–40 m，加上标准 BD-09 旋转项反而更差——来源（哪个 SDK 产出）静态不可确认。**实践上不要用 `lon/lat` 做任何几何计算。**
- 官方实体 `FivePoint.lat/lon` 是百度系（`SWFixedPoint` 构造时与 `glat/glon` 两两错位传参），围栏顶点键是 `lon/lat/glon/glat`（不是 `lng/glng`）。
- AMap 链路上的 `bLat/bLng` 恒为 `-1` 哨兵（百度坐标无写入点）；`coorType`（`getCoordType().toLowerCase()`）**随点上送**，服务端可据此判基准。
