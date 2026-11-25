---
name: three-geo-datums
description: 围栏/点位 GCJ-02 + BD-09 双写，轨迹 GCJ-02，GeoJSON 是 [lon, lat]
created: 2026-11-23
reviewed: 2026-11-23
---

# 地理坐标有三套基准

| 用途 | 字段 | 基准 |
| --- | --- | --- |
| 围栏 / 打卡点 | `glat/glng` | GCJ-02（客户端画图与判定都用这套） |
| 围栏 / 打卡点 | `lat/lng` | BD-09 |
| 轨迹 | `gLat/gLng` | GCJ-02 |
| GeoJSON 文件 | `[lon, lat]` | 与 app 的 `GeoPoint`（纬度在前）**顺序相反** |

**换轴错误不会报错，只会把整个校园画到别的半球。** 转换只在 `data/map/GeoJsonFeatures.kt` 一处做，并有测试钉住一个已知顶点。

`dumpsys location` 给的设备坐标是 WGS-84，点位 `glat/glon` 是 GCJ-02，两者直接算距离差约 637 m（大于校园尺度）；必须先 `wgs84ToGcj02` 再比。真机联调里 UI 显示的 159 m 只有在转换后才对得上（不换算约 491 m）。

相关：[[third-party-http-stays-okhttp]]
