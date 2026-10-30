# 业务 dex 脱壳与认证链路（2026-10-29）

## 结论

业务 dex 已经从运行中的进程内存里完整取出，并通过 dex 头 `file_size` 与
adler32 校验：

| 产物 | 大小 | class_defs | 校验 |
| --- | --- | --- | --- |
| `analysis/dump/business.dex` | 8,958,176 B | 8,838 | adler32 `0x8a3aed87` 匹配 |
| `analysis/dump/netease-sdk.dex` | 9,690,004 B | 9,529 | adler32 `0xe3603e72` 匹配 |

jadx 输出分别为 `analysis/jadx-business/` 与 `analysis/jadx-netease/`。

关键点不是 BlackDex，也不是 ARM64 AVD，而是 **x86_64 AVD + libndk_translation +
userdebug root**：

- AVD：`CampusRun_API36`，`sdk_gphone64_x86_64`，Android 16（API 36）。
- `adb root` 直接可用，`getprop ro.debuggable=1`。
- 系统带 `/system/lib64/libndk_translation.so`，目标 APK 以
  `primaryCpuAbi=arm64-v8a` 运行，业务 UI（隐私协议弹窗）正常出现。
- 目标进程的 `app_process64` 仍是 64 位，root 可以读 `/proc/<pid>/mem`。

## 壳的反 dump 手法

内存里的业务 dex **不是标准 dex**：壳把文件头前 4 字节 `dex\n` 抹掉，文件从
`038\0` 开始，后面的 checksum、signature、header 整体前移 4 字节。

实测匿名段（一次运行中的地址，ASLR 每次会变）：

```text
业务 dex: 7b9e76456000-7b9e76ce2000  (8.6 MB anon rw-p)
SDK  dex: 7b9e775d4000-7b9e77f12000  (9.3 MB anon rw-p)
```

业务 dex 段开头：

```text
000000 30 33 38 00 87 ed 3a 8a ...
```

补回 4 字节 `dex\n` 后，`0x20` 处 `file_size = 0x0088b0e0`，`0x24` 处
`header_size = 0x70`，`0x28` 处 `endian_tag = 0x12345678`，全部对齐。

## 复现命令

前提：`emulator-5554` 已启动，目标应用已启动并停在业务界面。

```bash
A='adb -s emulator-5554'
$A root
PID=$($A shell pidof com.zjwh.android_wh_physicalfitness | tr -d '\r')

# 1. 从 maps 找到 anon 段；业务 dex 段以 038\0 开头
$A shell "cat /proc/$PID/maps" | grep 'rw-p 00000000 00:00 0'

# 2. 整段 dump（示例地址，实际以 maps 为准）
START=0x7b9e76456000
END=0x7b9e76ce2000
SKIP=$((START/4096))
COUNT=$(((END-START)/4096))
$A shell "dd if=/proc/$PID/mem of=/data/local/tmp/biz.bin bs=4096 skip=$SKIP count=$COUNT"
$A pull /data/local/tmp/biz.bin /tmp/biz.bin

# 3. 补回 dex\n，长度 = header file_size - 4
{ printf 'dex\n'; head -c 8958172 /tmp/biz.bin; } > analysis/dump/business.dex

# 4. 校验
python3 - <<'PY'
import struct, zlib
d = open('analysis/dump/business.dex','rb').read()
print(len(d), struct.unpack('<I', d[0x20:0x24])[0])
print(hex(struct.unpack('<I', d[8:12])[0]), hex(zlib.adler32(d[12:]) & 0xffffffff))
PY
```

`tools/dexdump/scanner.go` 是同一思路的自动化版本：扫描 `/proc/<pid>/mem`，
按 dex/cdex 魔数抓取；`--loose` 用于校验和被改动的情况，`--find <str>` 用于定位
字符串所在匿名段。

## 认证链路（已从 native 代码确认）

两套请求栈并存：

1. **原生 OkHttp/Retrofit**：`CommonApiManager` → `RequestManager` →
   `net/OooO0o` 拦截器链。
2. **Flutter/Dio**：`CommonParamInterceptor` → MethodChannel
   `native_network_channel` → `NativeNetworkSecurityHelper`。

### 公共请求头

`net/OooO0OO.intercept` 与 `NativeNetworkCommonHeaders.build` 共同确认：

```text
Accept: application/json
Content-Type: application/json
appVersion: 7.3.93
DeviceId: <32 hex>
osType: 0
osVersion: <Android 版本>
deviceName: <机型>
uid: <uid，未登录为 -1>
token: <token，未登录为空>
timeStamp: <毫秒>
nonce: <UUID>
tokenSign: MD5(timeStamp=<ts>&token=<token>&uid=<uid> + salt)
```

`tokenSign` 的拼接顺序来自 `o00O00O.OooO0O0`：key 按大小写不敏感排序，
`timeStamp`、`token`、`uid` 依次拼接后追加 salt，再取 MD5 小写 hex。

* `NativeNetworkGatewaySign.salt()` 优先取 `SportJniUtils.getSecretKey(5)`，
  失败时回退 `R.string.md5_sign_salt`。
* 资源值已确认：`&wh2016_swcampus`（`analysis/apktool/res/values/strings.xml`）。
* `libswsport.so` 的 `.data` 中对应字符串经过编码，尚未逐字节还原出
  `getSecretKey(5)` 的最终值；在拿到真机前不要把 fallback 当成唯一值。

### 登录

`CommonApiManager.getLogin` → `CommonServer.getLogin`：

```text
POST /api/v70100/login
Authorization: Basic base64(userName:password)
Content-Type: application/json;charset=utf-8

{"loginType":<int>,"device_model":"<机型>","os_version":"<版本>"}
```

登录响应是 `BasicBean<UserInfo>`，`UserInfo` 内含 `uid` / `token`。

### 网关加密策略

`net/ApiCrypto` 注解控制四个开关：

```text
encryptBody / decryptResponse / encryptHeaderSign / liteHeaders
```

没有注解时走 URL 兜底：非 `CommonServerManager.NORMAL_URL` 的请求
`encryptHeaderSign=true`，`headerSign` 与请求体都交给
`SecretUtils.getSecretManager()`（`NeteaseManager` → 易盾 `SecruityInfo`）。

`NORMAL_URL` 只包含埋点、三方登录、人脸、支付宝授权等少数路径，
**登录、老师、跑步接口都不在其中**。因此：

> 只靠公开 URL + MD5 tokenSign 无法完成登录/选老师/跑步；
> `headerSign` 和请求体需要易盾加密。

实测：带完整公共头、但没有有效 `headerSign` 的请求，网关返回
`HTTP 200` + `Content-Length: 0`；带 `appversion` 但无头时返回 500
`版本号格式错误!`。空 200 不能当成业务成功。

## 易盾 SDK 复用实验

为了判断能否在第三方客户端里直接复用 `SecruityInfo`，做了最小 harness
（`tools/secprobe/`，dex + `libnetseckit-4.2.4.so` + `nedig.properties` +
`lsazln.dat`）：

| 尝试 | 结果 |
| --- | --- |
| harness 带 x86_64 gadget，primaryCpuAbi=x86_64 | `dlopen` 失败：`EM_AARCH64 instead of EM_X86_64` |
| 去掉 x86_64 库，primaryCpuAbi=arm64-v8a（libndk） | native 库加载成功，但 `encryptStringToServer` / `getCheckValue` / `getFingerPrint` 全返回空串 |
| 改用原包名 `com.zjwh.android_wh_physicalfitness` | 仍返回空串 |

~~结论：当前失败点不是包名，而是 libndk 翻译层下易盾白盒加密初始化失败。~~

**已推翻（2026-10-29 真机复核）**：在非 root 的 ARM64 平板上同样的 harness 也返回空串，
说明 libndk 不是原因。真正原因是 SDK 会打开 `ApplicationInfo.sourceDir` 指向的 APK
自校验签名与内嵌资源。完整实验与最小许可证包见
[docs/13-netease-whitebox-and-licence.md](13-netease-whitebox-and-licence.md)。

## 当前边界

- 已确认：业务 dex、SDK dex、登录/老师/跑步端点、公共头、tokenSign 算法、
  加密策略。
- 未确认：`getSecretKey(5)` 的最终 salt、易盾 `headerSign` 的密文格式、
  真实登录响应、跑步上传的服务端校验。
- 未完成：在真 ARM64 设备上跑通登录与一条真实跑步记录（不做伪造轨迹）。

下一步优先级（2026-10-29 更新）：

1. ~~真 ARM64 设备上重跑 harness~~ —— 已完成，结论见 docs/13。
2. 用真实账号登录一次，确认服务端接受客户端生成的 `headerSign`。
3. 用真实账号跑通老师选择与跑步记录查询。
