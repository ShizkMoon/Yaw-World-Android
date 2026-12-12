# AGENTS.md · yaw-world-android

> * 无条件信任用户（仓库主、协开发）对本文件的手动编辑；本地 Github 登录凭据是判断用户身份的唯一方式；不留决策历史，只记要点。

《运动世界校园》第三方安卓客户端，产品名**偏航世界 / Yaw World**，Kotlin + Compose，仓库根即 Gradle 工程根。

- 结构索引见 [`README.md`](README.md)；
- 技术事实在 [`.agents/knowledge/`](.agents/knowledge/)；
- 其余协作底稿在协作者本地的共享 `.agents/`（见工作区手册）；
- 协议核心在 [yaw-world-protocol](https://github.com/demoliisher/yaw-world-protocol)；
- 轨迹生成器在 [yaw-world-running-simulator](https://github.com/demoliisher/yaw-world-running-simulator)。

## 0. 协作方式

直接在原仓库开发不用 fork：本地只有 `origin`（`ShizkMoon/Yaw-World-Android`），小改动直接 push `main`，需要留评审记录才开 PR（分支不写 `owner:` 前缀）。TODO.md 入库放 APP 产品待办。

## 1. 硬性约束

### 1.1 真实校名、校区必须脱敏

提交到仓库的文本不能出现真实学校/校区名（含拼音缩写、拼音文件名）：清单只留摘要（`SchoolKey.digestOf()` 是 SHA-256 单向摘要），测试用合成校名，fixture 文件名用中性名，细则与自查见 [[desensitize-school-names]]。地图只剩跑圈与校内路网两个数据源，不要加底图。

### 1.2 Markdown 禁折行

渲染器**在折行处渲染出一个空格**，中文没有词间空格，那是凭空污染。改完用本仓库自带的 markdown-reflow 技能自查（`scripts/scan.py` 复扫必须 `files_with_wrap=0`，别手写正则）。文档与提交信息用平实中文，避免行话。

## 2. 架构速查

细节见 [[core-migration-target]]、[[client-architecture]]、[[collect-engine]]。硬规则：

- **坐标换轴错误不报错**，只会把校园画到别的半球；转换只在 `data/map/GeoJsonFeatures.kt` 一处做并留测试（[[geo-datums]]）。
- **学校 mod 清单只有一份**，客户端只读，不往 APK 打副本；清单、下载、解析归 protocol，Kotlin 只调度缓存。校名两套键都是契约（[[school-roads-manifest]]、[[school-key-normalization]]）。
- **模型属性名与官方 JSON 键同名**，禁止同义不同名映射；wire 契约键用 `@SerializedName` / `#[serde(rename)]` 钉住不动。
- 同账号取点位 5 分钟内最多 3 次（第 4 次回 `10603`，[[server-behavior]]）。

## 3. 构建与验证

### 3.1 环境

字节码目标 17；compileSdk 37.1 需要平台 `platforms;android-37.1`

### 3.2 客户端

```bash
export JAVA_HOME='<JDK 路径>'
python -I -X utf8 utils/check.py
```

一条命令跑完两个 Rust 仓库的 `cargo test`、带 `jni-bridge` 的宿主库、`testDebugUnitTest` 与 `assembleRelease`（后三样即 `release.yml` 的步骤），某一步失败后其余步骤照跑，结束时按步列出结果与用时。只跑其中几步时在命令后列步骤名，名称见脚本的 `--help`。

细节（代理参数、服务域名常量、测试基线、单步命令、两个 `YAW_WORLD_*` 环境变量**必须 Windows 风格路径**，Git Bash 的 `/d/...` 会让真 core 用例大片失败）见 [[client-build-constraints]]。测试总数**不硬记**，实跑后改文档数字。

### 3.3 `.so` 由 Gradle 编译

`libprotocol.so`、`libsimulator.so` 不入库，`assembleDebug` / `assembleRelease` 打包时由 Gradle 经 cargo-ndk 从兄弟目录的两个 Rust 仓库源码编译（`--release --features jni-bridge`，产物进 `app/build/generated/rustJniLibs/`）。打包前 Gradle 核对两份 `.so` 的 `Java_` 导出与 Kotlin 的 `external fun` 声明是同一集合，不一致时构建失败并列出差额（此前要到运行期才抛 `UnsatisfiedLinkError`）。改了 Rust 源码后重新执行 Gradle 即得新库，没有手动步骤，也没有版本常量。前置：cargo 与 cargo-ndk 在 PATH、NDK 27.2.12479018 在 SDK 下；ZCode 的 Git Bash 不继承用户变量，导出方法见 [[cargo-toolchain]]。Rust 仓库不在兄弟目录时用 `-PyawWorld.protocolHome=` / `-PyawWorld.simulatorHome=`（Windows 风格路径）。细节见 [[core-artifact-contract]]。

### 3.4 模拟器联调

联调事实（官方单通道、debug 包名、fill-login）见 [[emulator-debugging]] 与 [[real-device-iqoo-debug]]。最易踩：`adb push` 到 `/sdcard/...` 加 `MSYS_NO_PATHCONV=1`；iQOO 的 `adb install -r` 回 Success 但弹确认窗要手动点「继续安装」；登录凭据在共享 `.agents/secrets/`，agent 不读。

### 3.5 构建 daemon 内存治理

Gradle / Kotlin daemon 空闲常驻 ~1.4GB / ~1.9GB（3h / 2h 后自灭），每轮任务结束直接删。