# Phase D 技术决策（2026-11-17）

## 结论：不开源重写 netseckit 白盒加密，用「官方 .so + 授权 PNG」的最小闭源面

用户要求核心复用到鸿蒙/iOS，倾向全开源。调研后确认：

1. **libswsport.so（签名盐/AES/点过滤）完全可开源重写**——全部逻辑已逆向：
   - `getSecretKey(0..8)` 9 个返回值全是编译期常量，直接硬编码
   - `encodeByAES/decodeByAES` = OpenSSL `EVP_aes_128_cbc`，IV 是 16 字节常量 `"20/'610b\sct]]tX"`，key 由调用方给（`getSecretKey(2)` = `SWCampus2019Run_`）
   - `isValidPoint` 约 109 条指令的纯分支逻辑（GPS 状态/速度/点数/半径过滤），可手工移植
   - `md5`、`getBluetoothInfo` 简单拼接
   - 移植成本：~300 行 Rust/Kotlin 代码

2. **libnetseckit-4.2.4.so（headerSign 白盒信封）不可行纯开源重写**：
   - 14 个 native 是网易易盾自家白盒 cipher，d/h/k/p/t 信封内部是自定义 S 盒+RSA 封装的 session key，跨进程输出不稳定（/dev/urandom 参与）
   - 逆向这 1.5 MB .so 到可移植程度 = 周级工作量，且每个版本可能换 S 盒
   - 已定位它的授权锚点 = `assets/pic_error_78219.png`（1.2 MB，内嵌 glsh chunk 的 license 水印）。**我们的 APK 只要在 assets/ 放这一个 PNG，原 .so 的 JNIFactory 就正常工作**——不查签名、不查 classes.dex、不查包名

3. **鸿蒙/iOS 复用路径**：
   - iOS：把 .so 走 Darwin 的 arm64 elf loader 很难；实际做法是 iOS 端调用服务端一个「签名代理」服务（我们自己部署的 unidbg HTTP 服务），客户端只发 (plain) 收 (envelope)。或者干脆放弃 iOS 端本地签名，走 runner→服务端同构。
   - 鸿蒙 Next：ARM64 + ohos，不能跑 Android .so，同样需要签名服务兜底。
   - 结论：**跨端复用的是「协议与轨迹生成」，签名那 3% 仍依赖 Android .so**；为抹平它，做一层 `SignerBackend` 抽象：
     - `NativeSigner`（Android App 内嵌 .so + PNG，零依赖）
     - `UnidbgSigner`（JVM/CLI，debug/服务端代理用）
     - `OpenSigner`（可选，以后逆向 netseckit 的 d/h/k 结构 + S 盒表）

## Phase D 架构

```text
runner/ (Kotlin/JVM CLI，e2e harness)
  RunnerMain.kt
  api/ApiClient.kt           // HTTP + 请求头拼装
  api/UploadChain.kt         // gmttime→credentials→OBS→record 编排
  crypto/TokenSigner.kt      // md5 链 + getSecretKey(5) 常量（开源）
  crypto/AesCipher.kt        // AES-128-CBC + 固定 IV（开源）
  crypto/PointFilter.kt      // isValidPoint 移植（开源）
  signer/SignerBackend.kt    // 抽象
  signer/UnidbgSigner.kt     // 调 tools/unidbg 的 libnetseckit（闭源 .so，Android/iOS 端对应 NativeSigner）
  device/DeviceProfile.kt    // 固定设备画像
  geo/TrackGenerator.kt      // 轨迹 + 配速 + 点位（开源，对齐官方行为）
```

后续 Android App（client/）复用同一组 `crypto/` + `geo/`，把 `SignerBackend` 换成 `NativeSigner`（加载本地 .so），鸿蒙/iOS 端用 `UnidbgSigner` 走服务代理。
