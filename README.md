<div align="center">

  <h1>偏航世界 · Yaw World</h1>

  <p>《运动世界校园》（官方现名「运动世界」）的第三方安卓客户端，配套一个 Rust 协议核心库</p>

</div>

## 关于本项目

名字里的 yaw 是飞行姿态的偏航角。开发公司是浙江万航信息科技有限公司（官方包名 `zjwh` 即其拼音缩写），中文名「偏航世界」对着「万航」说一句导航软件的话：您已偏[航](https://www.baidu.com/s?wd=%E6%B5%99%E6%B1%9F%E4%B8%87%E8%88%AA%E4%BF%A1%E6%81%AF%E7%A7%91%E6%8A%80%E6%9C%89%E9%99%90%E5%85%AC%E5%8F%B8)，已为您重新规划路线。yaw 又与 your 同音，Your World，打卡省下的时间还给你。

本仓库是安卓客户端；协议核心是独立的姊妹仓库 [yaw-world-protocol](https://github.com/demoliisher/yaw-world-protocol)，轨迹生成器是另一个独立仓库 [yaw-world-running-simulator](https://github.com/demoliisher/yaw-world-running-simulator)。

- **安卓客户端**（本仓库，`app/`）— Kotlin + Jetpack Compose，界面基于 Material Design 3 Expressive，地图引擎为 MapLibre。支持运动世界的跑步记录与成绩上传、老师绑定（成绩归属）、个人信息读取与历史成绩查看。没有广告、统计、推送与社交。
- **[yaw-world-protocol](https://github.com/demoliisher/yaw-world-protocol)** — Rust 协议核心库 `yaw-world-protocol`。承载与官方服务交互的全部协议行为：请求信封与响应解密、密钥派生、采集判定引擎、上传包体，通过 C ABI 与 JNI 两层导出。core 不依赖 Android，目标是可移植到任意平台的客户端。
- **[yaw-world-running-simulator](https://github.com/demoliisher/yaw-world-running-simulator)** — Rust 轨迹生成库 `simulator`。读取学校模组的路网、围栏与规则，按生理模型生成一条可上传的跑步轨迹，通过自己的 JNI 库供客户端调用。

客户端的界面与交互全部落在 Kotlin 侧；所有网络请求都由 core 发出，Kotlin 只做编排。

## 技术构成

<details>
<summary>客户端（app/）</summary>
<br>

- Kotlin + Jetpack Compose（Material Design 3 Expressive）
- MapLibre Android — 地图与轨迹渲染
- 协程与 ViewModel — 状态管理
- Gson — 对 core 返回正文的最外层 JSON 解包

</details>

<details>
<summary>协议核心（yaw-world-protocol）</summary>
<br>

- Rust 1.88（crate 名 `yaw-world-protocol`）
- rustls + 内置根证书 — TLS
- C ABI 导出 + JNI 桥接（`--features jni-bridge`）
- arm64-v8a 一份预编译 `libprotocol.so` 随本仓库分发（core crate 名 `protocol`）

</details>

<details>
<summary>轨迹生成器（yaw-world-running-simulator）</summary>
<br>

- Rust（crate 名 `simulator`）
- JNI 桥接（`--features jni-bridge`），入口 `simRun` 与 `version`
- arm64-v8a 一份预编译 `libsimulator.so` 随本仓库分发

</details>

## APP 使用介绍

客户端是登录页加三个底部标签：跑步、记录、我的。

### 登录

- 使用官方账号体系的账号密码登录。
- 触发风控验证时自动完成极验滑块：应用内 WebView 承载官方验证组件，原生手势注入拖动，通过后自动继续登录。

### 跑步（首页标签）

- 地图展示「有效运动范围」圈（服务端下发的围栏）与本校校内路网。
- 未绑定老师时，开始按钮上方显示可忽略的提示与「去绑定」入口；绑定只决定成绩归属，不阻断起跑。
- 开始后进入「暂停 / 结束」控制；「放弃本次」只在暂停状态下出现，防止误触丢掉真实成绩。
- 跑步中实时记录轨迹与步数；结束后按官方链路上传成绩。
- 取不到围栏时直接报错，地图上没有圈——应用不会在无围栏时假装能跑。

### 模拟（标签）

- 地图展示「有效运动范围」圈、本校校内路网与服务器打卡点；在围栏内点一下选起点，顶栏「重选起点」可重来。
- 滑条调目标里程与拟真参数；「生成」按当前输入画一条完整轨迹，只预览、不写任何存储，每次生成都是新路线。
- 六格预览给出实跑、配速、步频、计入、用时与始时；配速、步频越出规则带，或开跑时刻不在有效时段与计分学期内时，对应数字标红。
- 「上传」把预览的这条记录按官方链路直接发出，不落盘、不进上传队列；记录不合规（计入为 0）时按钮置灰显示「不可上传」，传输失败页面内自动重试两次，仍失败可点「重试上传」。
- 输入一变预览即失效，防止生成与上传不一致。
- 按账号所属校区自动叠加校内路网（数据来自该校区在学校模组仓库发布的 mod 文件，取一次后离线缓存）。

### 我的（标签）

- 个人信息读取与展示。
- 老师绑定与解绑（二级页）：决定成绩归属到哪个班。
- 历史成绩（二级页）：列表分页、按学期分组、无效记录标红，点整张卡片进入详情；详情含轨迹地图、六格总览、每公里分段表与配速、步频、海拔三条曲线。

## 构建与运行

### 前置要求

- JDK 21 与 Android SDK（或 Android Studio）。
- **另需 Rust 1.88+ 与 Android NDK r27**：`libprotocol.so` 与 `libsimulator.so` 不入库，构建前要自己编（见下）。源码在 [yaw-world-protocol](https://github.com/demoliisher/yaw-world-protocol) 与 [yaw-world-running-simulator](https://github.com/demoliisher/yaw-world-running-simulator) 两个仓库。

### 构建原生库（必须先做）

协议核心在 [yaw-world-protocol](https://github.com/demoliisher/yaw-world-protocol) 仓库里，轨迹生成器在 `yaw-world-running-simulator` 仓库里，两个仓库各用同一条命令，产物落到同一个目录：

```bash
cargo ndk -t arm64-v8a \
  -o <本仓库>/app/src/main/jniLibs build --release --features jni-bridge
```

缺库时 `./gradlew assembleDebug` 会在 `checkNativeLibraries` 处直接失败并打印上面这条命令。重编后必须同步对应的版本常量（漏改启动即报错）：`libprotocol.so` 对应 `NativeCore.expectedCoreVersion`，`libsimulator.so` 对应 `NativeSimulator.expectedSimulatorVersion`。JVM 单测打真 core 另需设环境变量 `YAW_WORLD_PROTOCOL_HOME` 指向 yaw-world-protocol 的 checkout。

### 构建客户端

```bash
./gradlew assembleDebug
```

- 运行单元测试：`./gradlew :app:testDebugUnitTest`

## Roadmap

进行中与计划中的事项见 [TODO.md](TODO.md)。

## 仓库结构

```text
app/        安卓客户端工程（Kotlin + Compose + MapLibre）
.agents/    协作工作区：knowledge/（技术知识库）
```

协议核心在姊妹仓库 [yaw-world-protocol](https://github.com/demoliisher/yaw-world-protocol)（Rust：信封、解密、KDF、判定引擎），轨迹生成器在 [yaw-world-running-simulator](https://github.com/demoliisher/yaw-world-running-simulator)（Rust：路网上的拟真跑步轨迹）。

`.scratch/`、`apk/` 等本地目录不入仓库。

## 参与贡献

- 问题与功能建议请开 issue。
- 代码改动直接提交 `main` 分支：本项目没有 fork 流程与 CI，提交前以本地实跑为准。

## 许可协议

采用 [PolyForm Noncommercial 1.0.0](https://polyformproject.org/licenses/noncommercial/1.0.0)：允许非商业目的的使用、修改与再发行（含基于本项目的二次开发 APP）；商业用途不在许可范围内。全文见根目录 LICENSE。

## 致谢

- [MapLibre](https://maplibre.org/) — 地图引擎
- [yaw-world-school-modules](https://github.com/demoliisher/yaw-world-school-modules) — 学校模组数据源（校内路网、规则带与有效时段）
- [awesome-readme-template](https://github.com/Louis3797/awesome-readme-template) — 本 README 的排版模板
