---
name: native-so-boundaries
description: 官方三个 .so 的边界与契约：libswsport salt 表、libnetseckit 白盒行为、compose() 字节级签名契约、两条链不可互换
updated: 2026-11-26
---

# 官方三个 `.so` 的边界与契约

## 三库互不调用

`libapp`（Flutter）只编排不持密钥；`libswsport` 只产 tokenSign salt + AES/md5；`libnetseckit` 是白盒信封生成器。**三者互不 dlopen / 调用。**

## `libswsport`：salt 来源

- **6 个纯静态 JNI 导出**（无 RegisterNatives），`getSecretKey(0..6)` 跳转表（基址 0x737b8）全表值见 [[api-contract-basics]]——index 5 是主 salt。
- salt 是「编译期密文 + `.init_array` 加载期原地解码」，逐块不同常数、**无闭式公式，换版本必须重跑**。
- `.data` 段换算：`file = vaddr − 0x10000`（纠正旧记的 −0x1000）。
- `encodeByAES/decodeByAES` = AES-128-CBC，key 来自调用方，**IV 固定 = `.data+0x10` = `getSecretKey(3)` 同址两用**。

## `libnetseckit`：白盒行为

- 唯一 JNI 入口 `JNI_OnLoad`；14 个方法**运行期** RegisterNatives（表磁盘全 0，静态看不到）。初始化只需 JNIEnv，「license APK + sourceDir」全在 Java 层（[[netease-licence]]）。
- 调用契约 `encryptStringToServer/decryptStringFromServer(str, 0|1)`：**输入必须是 Base64 文本**，失败返回空串；**解密失败回退原文当明文**（表现为 JSON 解析失败而非解密失败——排查时别误判成解析器 bug）。
- 应用层只用通道 0（`t:"0"`）。**不联网**（无 socket/send/recv/getaddrinfo）——白盒密钥本地算，`p/h` 给业务服务器验证用。
- 反调试只计数不自杀（SIGTRAP/SIGINT handler 仅计数器 +1）；「二次加载」实为 dlopen libc 读系统属性，与密钥无关。
- 信封长度：44 B 明文 → 544 B 密文（唯一确定点，可作回归断言）；`d_b64 = 4·⌈raw/3⌉`；无精确通式，**不要硬编码长度**。密文长度有运行间波动（同一明文复测见过 588/608 等）——变体对拍看明文长度，不能对密文长度做固定断言。
- **`k` 字段 = RSA-1024 / EME-PKCS1-v1_5 包装 16 字节会话密钥**：`k = base64(pow(00||02||PS(109 非零随机)||00||session_key, 65537, N))`。**运行期模数 N = `b9a6a953…`（堆上拼出，不在 .so 明文；`.rodata 0x171990` 那把不是它的钥匙；文件偏移 0x171990 ↔ vaddr 0x181990）**。PS 每次从 `/dev/urandom` 读 109 字节、零字节逐个重抽；会话密钥走另一路熵。core 的 `RSA_MODULUS`（`core/src/crypto.rs`）就是这把 N；参考实现在 `tools/verify-k-wrap.py`。IV 一次运行内固定、跨进程才变。解密方向输入格式是 `r/s/v` 不是 `d/h/k/p/t`（[[unidbg-and-sign]]）。

## `compose()` 字节级签名契约（Flutter hybrid 链）

头合并顺序：Flutter headers → 23 个公共头 → Content-Length（**参与签名但发送前删除**）→ headerSign。`headerSign` 明文 = Gson(LinkedHashMap) 插入序、value 保留原类型。Retrofit 链用 HashMap 桶序——**两条链签名明文顺序不同，密文不可互换**。

## 三条不交叉的旁路

1. Retrofit/OkHttp（原生登录/老师/跑步）；
2. Flutter hybrid（`native_network_channel`）；
3. lite/verify 明文路径（`&wh2016_swcampus` 只用于此与 native 异常 fallback）。

tokenSign 两条链 salt 同为 `getSecretKey(5)`。89 端点 0 个命中 NORMAL_URL（is_normal 全 false）；仅 `/api/obs/temporary/url` body 只 trim、`/api/v4/upload/image/2` 不加密。
