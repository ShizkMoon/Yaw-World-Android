# core 的目标是「模拟后端」，但现在方向是反的

owner 的说明：core 是**一个专门模拟《运动世界》的后端实现，不涉及任何前端**。

**今天它是个「客户端协议替身」**——只会发请求，不会接请求：

| 后端该有的 | 现状 |
| --- | --- |
| 监听端口 / 接请求 | 零。没有 `TcpListener`、没有 server 框架；`ureq` 是纯客户端库 |
| 验签（`tokenSign` / `headerSign`） | 只会**造**，不会**验**（`headers.rs:157`） |
| 解开请求信封 | 没有。只会封（`encrypt_envelope`），解需要私钥 |
| 造 `{r,s,v}` 响应 | 没有。`envelope.rs:48` 只有 `parse_response`（读） |
| 账号 / 会话 / 跑区 / 记录的状态 | 没有。`session.rs` 只是 JSON 结构体 |

所以**不要**把仓库里现有的 `campus-zones.json` 演示模式当成「模拟后端」——那是**假客户端**，只能证明自己自洽；假服务器才能验证客户端的协议实现对不对。

## 一个硬卡点：没有 RSA 私钥

请求的 `k` 用真服务器的公钥加密（`crypto.rs:277`），响应的 `s` 是私钥运算结果、客户端用公钥反推（`crypto.rs:532`）。仓库里**没有任何私钥**，也推不出来。

所以模拟后端第一阶段应当**回明文 JSON**：客户端 `interpret` 本来就有这条分支（`call.rs:472`），只需给 `prepare()` 加一个「别封」的开关。自己造 dev 密钥对是第二阶段——那会让客户端和真服务器不一致。

## 四条约束

1. 种子数据**必须虚构**。`campus-nav` 的 `fence_gcj02.geojson` 是真实校区（37 顶点、id 1421），不能搬进来。见 [[desensitize-school-names]]。
2. `assets/campus-zones.json` 的「演示兜底」语义要删——core 成为唯一后端后它是第二个真相源，和 [[school-roads-manifest-single-copy]] 同一个理由。
3. 明文 HTTP 要放行：`AndroidManifest.xml` 是 `usesCleartextTraffic="false"`，需要 `network-security-config` 只放行模拟器地址。
4. Rust 服务端要有工具链才能验：`ShizkMoon` 的机器上 cargo 已装（见 [[cargo-toolchain-is-installed]]），`demoliisher` 的机器上没有。**先确认自己在哪台机器上**，再决定是「跑一遍再写」还是「如实说没验」。

相关：[[core-kotlin-seam]]、[[run-fence-geojson-sources]]
