# `.agents/knowledge/` · 知识库

**最新的技术描述**：跨会话仍然成立的技术事实与现行设计，每篇只保留**当前状态**，不带决策历史。和相邻层的分工：

| 放哪 | 放什么 |
| --- | --- |
| `AGENTS.md` | **会改变行为的硬性规则**。写错了会做错事的那些 |
| `.agents/knowledge/`（本目录） | **最新的技术事实**。协议契约、逆向结论、架构现状、环境实测、已删清单——只留最新事实，不记「什么时候定的」 |
| 工作区根 `.agents/memory/`（纯本地不入库） | **决策日志**。按日记录决策的变动、谁拍的板、为什么改（一一日一文件）。2026-12-01 起从本仓库迁出到工作区根 |
| 工作区根 `.scratch/`（纯本地不入库） | **过程产物草稿**。逆向现场、探针原文、机器输出、一次性脚本；结论吸收进本目录后草稿可删。曾入库的 analysis/ 内容已全部吸收进本目录后删除，原文随 git 历史可考，探针批次的实验设计见 [[api-endpoint-contracts]]「探针批次地图」 |

**一个事实两个维度的分法**：它**现在是什么** → 本目录；它**怎么变成这样的**（决策过程、反转、来由）→ memory 日志。知识必须自洽，不需要读日志就能照着做。

## 约定

- **一个文件一个主题**，文件名 kebab-case 主题词。主题可聚合多条相关事实——查一个主题只来一个地方。
- **正文只描述现状**。写「为什么」指的是仍然成立的设计理由；决策来龙去脉归 memory 日志。
- **更新时改写正文、刷新 `updated`，不追加**。
- 链接其他知识用 `[[name]]`；逆向过程产物在本地 `.scratch/`（不入库），逆向结论不指 `analysis/`（已退役），直接引对应知识条目。
- frontmatter 带 `name` / `description` / `updated`：`updated` 由 knowledge-rotate 滚动复查刷新（`AGENTS.md` §7）。
- **不写**：git 提交号、任务进度、密钥与任何凭据、真实校名、dex/jadx 的 file:line（反编译产物本地重建后行号会漂，结论按知识表述；确需出处时写类名与方法名）。

## 索引

### 官方协议契约

| 文件 | 一句话 |
| --- | --- |
| [[api-contract-basics]] | 四域基址、BasicBean 信封、错误码表、23 个公共头、tokenSign/headerSign 算法与双 salt、body 加密规则、路由探测判据 |
| [[api-endpoint-contracts]] | 89 条端点全景表 + 逐端点实测字段表（类型/单位/陷阱）+ 跨端点关系 + absent 端点 + 写操作禁令 |
| [[login-flow-contract]] | 登录三步同一 uuid、body 字段序、错误码、GeeTest 衔接 |
| [[run-session-contract]] | policy 链、取点七字段与离线 sign、isValidPoint 权重表、打卡判定（25 m/顺序/终点收尾）、上传链与 gmttime 反直觉语义、签名键集合与字段单位表 |
| [[submit-chain-door]] | 四步上传编排收进 core 的 submitChain 门（请求/应答形状、validTime 上传时重判、start 规则）、门注入点、建包门 RunContext.rules 规则快照十值一交 |
| [[server-behavior]] | 点集不稳定必须冻结、取点限流、官方包体必须保留的「怪」、网关空 200 行为 |
| [[session-coexistence]] | 单活跃会话模型、token 不绑 DeviceId、官版→偏航世界凭证导入依据、mitmproxy+adb reverse 提取官版凭据法 |
| [[geo-datums]] | 三套坐标基准、换轴唯一处、`glon/glat` 与 `lon/lat` 的实测结论 |

### core（[yaw-world-core](https://github.com/demoliisher/yaw-world-core)，workspace 仓库）与自家客户端

| 文件 | 一句话 |
| --- | --- |
| [[core-migration-target]] | core/Kotlin 边界现状：五层、归 Kotlin 三样、session/ 待建边界与 RunSessionController 不搬的理由 |
| [[core-artifact-contract]] | arm64 两份 `.so`（`libprotocol.so`、`libsimulator.so`）不入库，由 Gradle 在打包时经 cargo-ndk 从兄弟目录的两个 Rust 仓库编译；仓库位置、NDK、增量判定、打包前的 JNI 契约核对与版本串诊断 |
| [[core-abi-surface]] | core 的 JNI 面（六个 `Native*` object；轨迹生成入口在 simulator 自己的 `.so`）、客户端的消费方式、登录链三特例、位级一致性事实 |
| [[collect-engine]] | 采集判定引擎唯一规则文档：八入口、11 键出口、拒因顺序、十秒窗口、恢复语义 |
| [[third-party-http]] | 第三方 HTTP 在 `source/` 层；core 只发单个请求，编排留 Kotlin |
| [[client-architecture]] | 客户端现状：core 全责/Kotlin 前端分层契约、模型属性名与官方键同名、历史页两页读服务端、data 层按域分包、无 OEM 皮肤层 |
| [[client-data-mappings]] | 页面↔端点↔实体映射：EntityCodec、Profile/Teacher/RunHistory 映射与回退链 |
| [[record-generate-upload]] | 模拟页生成只画不写、上传内存直发；六状态机；每次生成换种子 |
| [[run-gate-and-abandon]] | 起跑门禁与放弃本次的现行设计 |
| [[unidbg-and-sign]] | 签名归 core、JNI 符号钉包名；曾经的 unidbg 外部仲裁已退役 |
| [[maplibre-dasharray]] | MapLibre 丢弃带 dasharray 的整层；虚线用几何切段 |
| [[test-writing-discipline]] | 协程 ticker 不能 advanceUntilIdle、断言要证明自己有效 |
| [[client-build-constraints]] | 一键检查 `utils/check.py`、服务域名内置为常量（无需域名参数）、单步命令、DLL 要 jni-bridge |

### 逆向结论

| 文件 | 一句话 |
| --- | --- |
| [[analysis-target]] | 分析对象身份、跟进目标口径（以最新客户端版本为准）、版本谱、壳解剖与 dex 镜像结构、外部参照对拍结论 |
| [[android-layer-map]] | 官方原生层网络栈：拦截器链、@ApiCrypto 兜底死逻辑、错误码映射、登录状态机 |
| [[flutter-aot-map]] | 官方 Flutter 层：native_network_channel 委派、加密闸门布尔式、负证据清单 |
| [[native-so-boundaries]] | 三个 `.so` 边界、salt 表、netseckit 白盒行为、compose() 字节契约 |
| [[netease-licence]] | 白盒放行条件、677 KB 许可证包、身份伪装六项、服务端接受度 |
| [[unpack-failed-routes]] | 脱壳失败路线与成功路线（零注入 dump） |
| [[parser-discipline]] | 解析器被真实响应钉住、失败不许静默假兜底、契约置信度纪律 |

### 流程与环境

| 文件 | 一句话 |
| --- | --- |
| [[repo-collaboration]] | 无 CI、上游 force-push 后逐条核对、squash、daemon 治理、Markdown 不折行 |
| [[cargo-toolchain]] | 两台机器的工具链路径与目标，结论不可互换 |
| [[emulator-debugging]] | 官方单通道与登录、白盒边界、真机验收坑、并发 Gradle 隔离 |
| [[real-device-iqoo-debug]] | iQOO 真机取代模拟器（2026-12-06 起）：arm64-only、无网共享（adb reverse + core 显式代理）、mod 缓存坑 |
| [[geetest-automation]] | 滑块自动化（客户端内）：透明浮层、必须原生注入、缺口定位、闭环拖动；开关在「我的」页 |
| [[official-sample-distribution]] | 真机样本分布：同期 cohort 规则、生成器常量依据、只记档的四条 |
| [[sensitive-data-hygiene]] | 位置指纹、凭据文件、文案不吃响应体、按路径 add、环境标账号 |
| [[school-roads-manifest]] | 路网清单单源、取数缓存链、traverse 语义与图层分组 |
| [[campus-cache-account-domain]] | 2026-12-06 缓存大合并：校级 files/campus/<digest>.json（mod 形状+yaw 记账）、账号级 files/account/<uid>.json（选课与老师一起缓存）、SavedRun.ownerUid |
| [[credited-mileage-daily-cap]] | 计入里程按日累计封顶（服务端口径、历史页与模拟页共用 CreditedMileage）、学期有效次数从 records 数且随 mod 窗口到位重读 |

### 边界与历史边界

| 文件 | 一句话 |
| --- | --- |
| [[desensitize-school-names]] | 真实校名不进仓库，摘要单向不可逆 |
| [[reverse-scope]] | 逆向归仓库主，`apk/` 不随仓库走，过程产物/结果判据，分析对象元数据 |
| [[deleted-things]] | 已删清单：底图链、CampusMap、演示模式、OEM 皮肤层、归档目录、tools/ 废弃档、地图规划路线图层、深色配色方案、道路的 random_exclude 标记与自行随机取点 |
| [[out-of-scope]] | 范围红线：去广告、改原 app、假数据代跑、未授权写操作、桌面端、刷跑 |
| [[track-humanlike-roadmap]] | 轨迹拟真远期 TODO 三批 |
