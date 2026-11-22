# OEM 自适应设计系统 · 五包风格方案

日期：2026-11-17。适用范围：client/（Kotlin Compose）。本文是 OEM 自适应界面的设计决策
与实现规范，和 .design/run-shell-spec.md 并列——后者定信息架构和布局，本文定控件形态。

五包：HYPER（小米）、ONE（三星）、ORIGIN（vivo/iQOO）、COLOR（OPPO/一加/realme）、MATERIAL（默认）。
HARMONY 和 iOS 不在本期——HarmonyOS 不跑 Android APK，iOS 用 SwiftUI 重写。

设计目标：同一套 Compose 代码，在小米上像 HyperOS、在三星上像 One UI、在 vivo 上像
OriginOS、在 OPPO 上像 ColorOS、在其他设备上是干净的 MD3 Expressive。不换包、不编译分支。

## 0. 核心原则

**功能不变，只换皮肤。** 所有 OEM 差异只在控件形态（形状、圆角、描边、阴影、动效时长），
信息架构、布局结构、数据流不动一行。跑屏的「零滚动 + 4 大数字 + 地图占满」不变。

**检测是隐式的。** 用户装了应用就该看到自己系统的设计语言，不给设置项。
调试构建里暴露强制切换（BuildConfig.OEM_STYLE_OVERRIDE）方便 A/B。

**语义组件层，不是平台模拟层。** 不复制 miuix 或 OneUI_Kit——那些库维护成本高，
而且每个都假设自己是全应用主题。只抽跑屏需要的少数控件令牌。

## 1. OEM 检测

`Build.MANUFACTURER` 做主判定，`SystemProperties` 辅助确认（hidden API 拦截风险，
判定失败默认 MATERIAL）：

| 风格族 | 主判定 | 辅助确认 |
| --- | --- | --- |
| HYPER | `manufacturer` lowercase 含 `xiaomi` | `ro.miui.ui.version.name` 非空 |
| ONE | 含 `samsung` | `ro.build.version.oneui` 非空 |
| ORIGIN | 含 `vivo` | `ro.vivo.os.version` 非空 |
| COLOR | 含 `oppo` / `oneplus` / `realme` | `ro.oplus.version` 非空 |
| MATERIAL | 其他所有设备 | — |

## 2. 风格空间

风格空间 = `StyleTokens` 数据类 + `CompositionLocal`。
每族定义一组令牌，只包含与 MD3 默认不同的维度：

```kotlin
data class StyleTokens(
    val mapCornerRadius: Dp,        // 地图容器圆角（当前硬编码 24dp）
    val panelTopRadius: Dp,         // 底部面板圆角，四角同一值（当前硬编码 24dp）
    val buttonShape: Shape,         // 主按钮形状（当前 MaterialTheme.shapes.large）
    val dialogCornerRadius: Dp,     // 对话框圆角
    val listItemCornerRadius: Dp,   // 列表行圆角
    val borderWidth: Dp,            // 卡片描边宽度（0 = 无描边）
    val panelElevation: Dp,         // 底部面板阴影高度（当前 8dp）
    val cardGap: Dp,                // 悬浮卡片之间的间距（原硬编码 18dp）
    val cardShadow: Dp,             // 悬浮卡片的静态阴影（原为 0，卡片平贴页面）
    val motionScale: Float,         // 动效时长缩放
    val metricFontWeight: FontWeight, // 数字指标字重
)
```

注入：`ui/theme/CampusStyle.kt` 定义 `LocalCampusStyle`，`CampusRunTheme` 里
`detect()` → 选 tokens → `CompositionLocalProvider`。

控件层替换规则：

| 当前代码 | 替换为 |
| --- | --- |
| `clip(RoundedCornerShape(24.dp))` 地图 | `clip(RoundedCornerShape(style.mapCornerRadius))` |
| `PanelShape = RoundedCornerShape(topStart=24.dp, topEnd=24.dp)` | `RoundedCornerShape(style.panelTopRadius)`，四角都圆 |
| `Button(shape = MaterialTheme.shapes.large)` | `Button(shape = style.buttonShape)` |
| `shadowElevation = 8.dp` 底部面板 | `shadowElevation = style.floatingPanelElevation`（= `panelElevation × 1.5`） |
| 列表行/对话框圆角 | `style.listItemCornerRadius` / `style.dialogCornerRadius` |
| 卡片间距 `spacedBy(18.dp)` | `spacedBy(style.cardGap)` |
| 卡片 `shadowElevation = 0.dp` | `shadowElevation = style.cardShadow` |

悬浮规则：面板不贴屏幕底边。面板下边留 `PANEL_FLOAT_GAP`（16dp，应用自己的值，与手势条
占位相加），上边与地图间距用 `cardGap`，左右跟着页面 16dp 装订线；卡片与页面边缘、卡片之间
同样用 `cardGap` 和 16dp 装订线。阴影值除以皮肤原有排序外不做别的区分：面板乘 1.5，卡片用
`cardShadow`。

### HYPER（小米 HyperOS 2/3）

大圆角 + 胶囊按钮 + 无描边 + 浅阴影。

| 令牌 | 值 |
| --- | --- |
| mapCornerRadius | 28.dp |
| panelTopRadius | 28.dp |
| buttonShape | `RoundedCornerShape(50)`（胶囊） |
| dialogCornerRadius | 28.dp |
| listItemCornerRadius | 16.dp |
| borderWidth | 0.dp |
| panelElevation | 1.dp |
| cardGap | 10.dp |
| cardShadow | 2.dp |
| motionScale | 0.85f |
| metricFontWeight | SemiBold |

### ONE（三星 One UI 7/8）

26dp 圆角矩形 + 0.75dp 描边 + 中等阴影，强调拇指可达性。地图卡片与面板同圆角。

| 令牌 | 值 |
| --- | --- |
| mapCornerRadius | 26.dp |
| panelTopRadius | 26.dp |
| buttonShape | `RoundedCornerShape(24.dp)` |
| dialogCornerRadius | 26.dp |
| listItemCornerRadius | 12.dp |
| borderWidth | 0.75.dp |
| panelElevation | 4.dp |
| cardGap | 12.dp |
| cardShadow | 4.dp |
| motionScale | 1.0f |
| metricFontWeight | Medium |

### ORIGIN（vivo OriginOS 4/5）

OriginOS 的设计语言：**圆润卡片 + 轻微渐变 + 中等圆角按钮**。比 HyperOS 收敛，
比 One UI 圆润；OriginOS 4 之后卡片圆角统一到 16dp，按钮 20dp。

| 令牌 | 值 |
| --- | --- |
| mapCornerRadius | 24.dp |
| panelTopRadius | 24.dp |
| buttonShape | `RoundedCornerShape(20.dp)` |
| dialogCornerRadius | 20.dp |
| listItemCornerRadius | 16.dp |
| borderWidth | 0.dp |
| panelElevation | 2.dp |
| cardGap | 12.dp |
| cardShadow | 3.dp |
| motionScale | 0.9f |
| metricFontWeight | Medium |

### COLOR（OPPO ColorOS 15/16）

ColorOS 的设计语言：**卡片 + 轻圆角 + 微阴影**。ColorOS 15 起卡片圆角 16dp，
按钮是圆角矩形（18dp），整体比 OriginOS 更方正。地图卡片与面板同圆角。

| 令牌 | 值 |
| --- | --- |
| mapCornerRadius | 22.dp |
| panelTopRadius | 22.dp |
| buttonShape | `RoundedCornerShape(18.dp)` |
| dialogCornerRadius | 20.dp |
| listItemCornerRadius | 12.dp |
| borderWidth | 0.dp |
| panelElevation | 2.dp |
| cardGap | 10.dp |
| cardShadow | 2.dp |
| motionScale | 0.95f |
| metricFontWeight | Medium |

### MATERIAL（默认 MD3 Expressive）

| 令牌 | 值 |
| --- | --- |
| mapCornerRadius | 24.dp |
| panelTopRadius | 24.dp |
| buttonShape | `MaterialTheme.shapes.large` |
| dialogCornerRadius | 28.dp |
| listItemCornerRadius | 12.dp |
| borderWidth | 0.dp |
| panelElevation | 8.dp |
| cardGap | 12.dp |
| cardShadow | 6.dp |
| motionScale | 1.0f |
| metricFontWeight | SemiBold |

## 3. 实现拆法

新建 `ui/theme/OemStyle.kt`（~70 行）：`enum class OemStyle` + `detect()`。
新建 `ui/theme/CampusStyle.kt`（~100 行）：`StyleTokens` + `LocalCampusStyle` + 五套令牌常量。
改 `ui/theme/Theme.kt`（~10 行）：`CampusRunTheme` 加 `CompositionLocalProvider`。

改控件调用点：

1. `ui/run/RunScreen.kt:229` — `clip(RoundedCornerShape(24.dp))` → `style.mapCornerRadius`
2. `ui/run/RunScreen.kt:279` — `shape = PanelShape` → `style.panelTopRadius`
3. `ui/run/RunScreen.kt:286` — `shadowElevation = 8.dp` → `style.panelElevation`
4. `ui/run/components/RunControls.kt:374` — `Button(shape = MaterialTheme.shapes.large)` → `style.buttonShape`
5. `ui/run/components/RunDialogs.kt` — AlertDialog shape → `style.dialogCornerRadius`
6. `ui/profile/ProfileScreen.kt` — 列表行 → `style.listItemCornerRadius`
7. `ui/teacher/TeacherScreen.kt` — 同上
8. `ui/components/Common.kt` — 通用卡片 → `style.listItemCornerRadius` + `style.borderWidth`
9. `ui/components/StateViews.kt` — 状态卡片 → 同上
10. `ui/theme/Motion.kt` — CampusMotion stiffness × `style.motionScale`

预估改动量：新建 2 文件 ~170 行，改 ~10 处控件调用点 ~30 行净变更。

## 4. 不换的东西

- 颜色（ColorScheme）——五包共享同一套色板
- 字体（CampusTypography）——只有字重微调，字体族不变
- 图标——MD3 Rounded 在五包里都不违和
- 布局结构——IA 和零滚动不变
- 底部导航——NavigationBar 各 OEM 差异小

## 5. 后续

- **HARMONY**：ArkUI 重写或兼容层
- **iOS**：SwiftUI 重写，Apple HIG
- **手表**：Wear OS Compose，Google 设计语言
