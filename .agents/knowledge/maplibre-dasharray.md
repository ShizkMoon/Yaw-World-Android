---
name: maplibre-dasharray
description: MapLibre 11.13.0 丢弃带 line-dasharray 的整层（不是降级实线）；虚线要用几何切段画
updated: 2026-11-26
---

# MapLibre 丢弃带 `line-dasharray` 的整个图层

**`org.maplibre.gl:android-sdk:11.13.0` 不认 `line-dasharray`，并且不是降级成实线，是把整个图层丢掉。** 模拟器实测。

## 症状与排查链

跑步页地图上校内路网的**跑道环、环岛、校门虚线全不显示**，同一批数据里的实线道路正常。看起来像「多边形画不出来」，实际是「虚线图层不渲染」。排查每一步排掉一个假设：数据（core 解析真实 GeoJSON 得 25 路 + 2 环 + 1 广场，`cargo test` 直连验证）→ JNI（四个 source 均 `GeoJsonSource isGeo=true`）→ 图层（style 里四层都在）→ 颜色（按 palette 混色公式数像素：`schoolRoad` 21841、`schoolRing` **0**）。

## 决定性实验

给**确定能渲染**的 `school-road` 加 `line-dasharray` → 21841 像素变 **0**。给 `school-ring` 删掉 → 0 变 3572。一一对应，没有别的变量。

## 正确做法

虚线用**几何**画：折线按弧长切成 dash 段，输出 `MultiLineString`。实现在 `client/.../data/map/GeoJsonFeatures.kt` 的 `dashedLine()`：

- 切点按**弧长绝对位置**算（`[0,dash]`、`[stride, stride+dash]`…）。**不要写 per-hop 相位状态机**——第一版那样写出来 4778 段、每段 2 点，因为 stride 忘了乘总长。
- `dash`/`gap` 是**总长的比例**（0.06/0.04），短环与长围墙得到同样**条数**，顶点数不随长度爆炸。
- 下限 `MIN_DASH_METERS = 2.0`：再短就是噪点，此时把图案**放粗**而不是继续细分。

## 同一次搜索查到的相关坑（未逐一验证）

- `GeoJsonSource` 设 `lineMetrics: true` 会让虚线失效（本仓库没设）。
- dash 长度按 `line-width` 缩放；width 若按 zoom 插值到接近 0，虚线会消失。
- Native 的 C++ style parser 比 GL JS 的 TS 校验器严：JS 接受的 zoom-`step` dasharray，Android 可能整层拒绝。
