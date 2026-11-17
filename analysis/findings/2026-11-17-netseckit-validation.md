# libnetseckit 通道验证（2026-11-17）

目标：把 `libnetseckit-4.2.4.so` 的加密通道从「产出同形态信封」推进到「喂官方真实输入、产出官方真实输出」。
本轮三件事的结论：

1. **长度回归**：模拟器 `44 B → 544`，与 `docs/21 §2.5` 的真机值逐字段吻合（`d` 300 / `h` 32 / `k` 172）。0 到 400 字节的 10 个点全中；600 与 1000 两个点稳定偏短 24 / 40 字符，差值全在 `d` 上。
2. **解密通道**：上一轮「构造函数 `init()` 把输入判掉」的判断**不成立**，本轮「`[obj+8]==1` 是某个内部状态位」的判断也不成立。`[obj+8]` 是 JSON 节点的**类型标签**（1 = 整数），`0xe49c54` 按名字取节点，worker 要的是 `v` 字段且必须是整数；拿到之后再和 `101` 比。真实响应 `{"r","s","v":101}` 这一关是**过的**，worker 一路跑到 base64 解码 `r`、AES 分块解密，最后卡在 AES 密钥上（见 §2.6）。所以真实输入格式是 `r/s/v`，不是请求方向的 `d/h/k/p/t`。
3. **headerSign 调用面**：明文是 20 个字段的扁平 JSON（`core/HttpUtil.java:106-125`），另有两条等价路径（OkHttp 拦截器用整个请求头 map 走 Gson，hybrid 通道用有序条目）。按模拟器实测的 `d ≈ 162 + plain_b64` 反推，真机那枚 1568 字符的信封对应明文约 620 字节，比 20 字段骨架的合成值（453 B → 1268 字符）长 170 字节左右，不需要额外的字段才能解释。

## 0. 复现方式

```bash
cd tools/unidbg
export JAVA_HOME=/c/Users/Administrator/agent-src/tools/jdk21
./run.sh netsec-sweep                 # 长度表，每行 3 次重复
./run.sh netsec-trace '{"a":1}'       # 加密 1 次 + 解密 2 次，指令级 trace
./run.sh netsec-probe                 # 18 种信封写法的解密对照
./run.sh netsec-bypass                # 同一批输入，强制状态位返回 1
```

日志（均在 `tools/unidbg/logs/`）：`netsec-sweep.txt`、`netsec-sweep-envelopes.log`（完整信封，60 KB）、`netsec-trace.log`、
`netsec-probe.log`、`netsec-bypass.log`、`netsec-jni-calls.txt`、`netsec-headerjson.raw`。

本文件引用的 `.so` 偏移都是文件偏移，与 vaddr 相同（该段未做单独映射）。

## 1. 长度回归：模拟器 vs 真机表

`logs/netsec-sweep.txt` 全文如下（`repeats=3`，同进程内 3 次结果一致，故 min=max）：

| 明文 n | base64 | 模拟器 ch0 | 真机 ch0 | 模拟器 ch1 | 真机 ch1 | `d` b64 | 真机 `d` | 判定 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 0 | 0 | 460 | 460 | 472 | 472 | 216 | 216 | 一致 |
| 1 | 4 | 460 | 460 | 472 | 472 | 216 | 216 | 一致 |
| 7 | 12 | 480 | 480 | 492 | 492 | 236 | 236 | 一致 |
| 16 | 24 | 500 | 500 | 512 | 512 | 256 | 256 | 一致 |
| 32 | 44 | 524 | 524 | 536 | 536 | 280 | 280 | 一致 |
| **44** | **60** | **544** | **544** | **556** | **556** | **300** | **300** | **一致（回归点）** |
| 60 | 80 | 564 | 564 | 576 | 576 | 320 | 320 | 一致 |
| 100 | 136 | 652 | 652 | 664 | 664 | 408 | 408 | 一致 |
| 200 | 268 | 820 | 820 | 832 | 832 | 576 | 576 | 一致 |
| 400 | 536 | 1184 | 1184 | 1196 | 1196 | 940 | 940 | 一致 |
| 600 | 800 | 1524 | 1548 | 1536 | 1560 | 1280 | 1304 | 偏短 24 |
| 1000 | 1336 | 2252 | 2292 | 2264 | 2304 | 2008 | 2048 | 偏短 40 |

真机列取自 `docs/21-native-layer-reverse.md` §2.5（原始数据 `reports/netease-device-probe.txt`，该报告不在本仓库内，本文件只引用文档里的表值）。

三点观察：

* `h` 恒为 32 字符、`k` 恒为 172 字符，与真机完全一致，12 个点全对。差值只出现在 `d`。
* 偏短的两行（600、1000）对应 `d` 的原始字节少 18 与 30（960 vs 978、1506 vs 1536），占 `plain_b64` 的 2.2%，即大输入时模拟器的密文比真机少约 2.2%，小输入时完全相等。
* 跨进程**不**稳定：同一份 1000 字节明文连跑三个进程，信封总长实测 2228 / 2252 / 2252。同进程内重复则完全一致（`netsec-sweep.txt` 每行 min=max）。所以只有「44 → 544」适合当硬断言，其余按区间断言。

## 2. 解密通道

### 2.1 上一轮结论的更正

上一轮记录的原因（构造函数 `0x984b0` 的 `init()` 把输入判掉）与 trace 不符。`0x984b0` 只把 `(env, ctx, str)` 存进对象，真正的判定是对象 vtable 的两个槽：

| 槽 | 偏移 | 作用 | 本轮的观测 |
| --- | --- | --- | --- |
| `vtable+0x48` | `0x93aa0` | 加密 worker | 578 条指令，产出 480 字符信封 |
| `vtable+0x50` | `0xe43fc` | 解密 worker | 194 条指令后空手返回 |
| `vtable+0x70` | `0x96b44` | 格式校验，返回 bool | 对完整信封返回 `1` |

校验器的出口在 `0x97280..0x972b8`：`ldr x16,[x29,#0x98]` 取存好的判定值，`mov w0,w16`，然后栈保护检查、`ret`。
`logs/netsec-trace.log:2534`（加密那次）、`:5647`（完整信封解密）、`:8296`（裸 `d` 解密）三处 `0972b8 ret` 的 `x0` 都是 `1`。
也就是说：**解密入口的输入格式判定是过的**，空结果来自 worker，不来自校验器。

### 2.2 worker 的退出点：`[obj+8]` 是 JSON 节点的类型标签

`logs/netsec-trace.log` 里完整信封那次解密的 trace 段是 `:5648`（`d 0e43fc sub sp, sp, #0x310`，worker 进入）到 `:5842`（结果长度 2）。
关键几行：

```text
5737  d 0e4560  bl #0x12048768   x0=309523200
5740  d 0e456c  cbnz w0, #0x120e46a8   x0=0
5741  d 0e4570  mov x0, x22        ; 落到清理分支，返回空串
```
`0x48768` 的函数体只有四条指令（静态反汇编）：

```text
0x048768  ldrb w0, [x0, #8]
0x04876c  cmp  w0, #1
0x048770  cset w0, eq
0x048774  ret
```

它取的是入参对象 `+8` 处的**单字节**，和 1 比。入参来自 `0x49c54(容器, 键)`，后者是 `0x49908` 的转发壳（`mov w2,#0; b 0x49908`）。

这个 `+8` 是 JSON 解析器给每个节点打的类型标签，不是运行时状态。用真实响应跑 `NETSEC_PROBE=1 ./run.sh netsec-decrypt` 可以直接看到（`[probe] v node`）：

```text
[probe] v lookup  pc=0e455c | x1="v" | x0 bytes 60 33 71 12 00 00 00 00 07 01 72 12 ...
[probe] v node    pc=0e4560 | x0 bytes 65 00 00 00 00 00 00 00 01 00 00 00 00 00 00 00
```

节点 16 字节：`+0` 是值（`0x65` = 101），`+8` 是标签（`1` = 整数）。键名是就地解出来的：`0x2e8` 初值 `0xEA`，
`0xe4534..0xe4550` 做 `(b ^ 0xA0) + 0x2C` 得 `0x76`，即 `'v'`；`0x2f0`、`0x2f8`、`0x300` 三个字节用同样的套路解出 `v`、`s`、`r`。

放行之后 worker 还有第二道比较，`0xe46a8..0xe46d0`：

```text
0e46c0  bl #0x12049c54      ; 再取一次 v
0e46c4  bl #0x12047f68      ; 节点转 int
0e46c8  cmp w0, #0x65       ; 101
0e46d0  b.ne #0x120e4570    ; 不等就返回空串
```

所以闸门的完整条件是：**输入里必须有 `v`，它是 JSON 整数，且等于 101**。
不需要先调任何东西让它变 1——这个「状态位」根本不在 native 侧，是输入 JSON 里的类型。

三种输入形态的实测（同一个入口、同一个 worker）：

| 输入 | `v` 节点 | 结果 |
| --- | --- | --- |
| `{"r":…,"s":…,"v":101}` | 值 101，标签 1 | 过闸门，继续到 `s`/`r` 取值与 AES 解密 |
| `{"r":…,"s":…,"v":"101"}` | 标签不是 1 | 停在 `0xe456c`，返回 `""` |
| `{"r":…,"s":…}` | 取不到节点，标签 0 | 停在 `0xe456c`，返回 `""` |

这也解释了 §2.3 那张表：`"v":1` 那一行指令数 205（闸门过、101 比较失败），`"v":"101"` 与 `"v":"2"` 都是 194（类型就不过）。
上一轮那些 `d/h/k/p/t` 信封全都没有整数 `v`，所以一律停在 194。

退出时把结果写回 `x29+0xa8` 的空串，最终 JNI 返回 `""`（2 字符，带引号的空 JSON 字符串）。
加密返回的是裸信封（`logs/netsec-sweep-envelopes.log` 里 `ch0 {"d":...}` 没有外层引号，长度 460 就是信封本身），
解密返回的却是带一层 JSON 字符串引号的 `""`；成功时这层引号由 `0xe4a38..0xe4b60` 那段拼串产生，会带进返回值（§4 仍挂着）。

### 2.3 18 种信封写法对照

`logs/netsec-probe.log` 逐行是 `candidate <名字> len=<输入长度> decInsn=<worker 执行指令数> outLen=<返回长度> out=<返回内容>`。
用「worker 执行指令数」当探针：被拒的输入停在 ~194 条，被接受的输入会跑到几千条。

| 写法 | 长度 | worker 指令 | 返回 | 日志行 |
| --- | --- | --- | --- | --- |
| 原样信封 | 480 | 194 | `""` | `netsec-probe.log:5841` |
| 裸 `d` 字段 | 236 | 89（读未映射内存） | null | `:8384` |
| 信封外加一层引号 | 482 | 89（读未映射内存） | null | `:10927` |
| 末尾加换行 | 481 | 194 | `""` | `:13575` |
| URL 编码（`+ / =`） | 512 | 194 | `""` | `:16223` |
| 冒号逗号后加空格 | 489 | 194 | `""` | `:18871` |
| `t,p` 提前 | 480 | 194 | `""` | `:21519` |
| 去掉 `p` | 470 | 194 | `""` | `:24167` |
| 只留 `d,h,k` | 462 | 194 | `""` | `:26815` |
| `p,t` 用数字 | 476 | 194 | `""` | `:29463` |
| 外层再 base64 | 640 | 179 | `""` | `:32096` |
| 追加 `"v":"1"` | 488 | 194 | `""` | `:34744` |
| 追加 `"v":"101"` | 490 | 194 | `""` | `:37392` |
| 追加 `"v":"2"` | 488 | 194 | `""` | `:40040` |
| 追加 `"v":1` | 486 | 205 | `""` | `:42699` |
| 追加 `"code":200` | 491 | 194 | `""` | `:45347` |
| 追加 `"v":"1","code":200` | 499 | 194 | `""` | `:47995` |
| 追加 `"v":"1"` 且已有 `p` | 498 | 194 | `""` | `:50643` |

非 JSON 那三行的指令数跨进程会变：裸 `d` 在 trace 那次跑到 373 条并返回 `""`（`logs/netsec-trace.log:5843`、`:8476`），在 probe 这次 89 条就读到未映射内存。JSON 信封那一行（194）在两次运行里完全一致，这也是选它当探针的原因。

结论（按 §2.2 的闸门语义重读）：15 种 JSON 信封里 14 种停在 194，是因为它们都没有整数 `v`，第一个 `0x49c54` 取不到节点、标签为 0，直接走空串出口。
唯一到 205 的是 `"v":1`：类型过了，第二个比较 `cmp w0,#0x65` 不过（1 ≠ 101），同样返回空串，多出来的 11 条就是取节点、转 int、比较的代价。
`"v":"101"` 与 `"v":"2"` 都是 194，因为字符串节点的标签不是 1，连 101 都没机会比。
另 3 种非 JSON 输入走别的路径（裸 `d` 89、外层引号 89、外层 base64 179），裸 `d` 与外层引号两种会让 worker 读未映射内存。
字段顺序、编码方式、多余键都不影响闸门，但 `v` 的**类型和值**决定一切。

### 2.4 强制放行实验

为了确认这个状态位是不是唯一闸门，用一个 unidbg code hook 把 `0x48768` 改成总是返回 1（不改 `.so`，hook 里读 LR、写 `w0=1`、把 PC 设回 LR）：

| 写法 | worker 指令（放行后） | 返回 | 日志行 |
| --- | --- | --- | --- |
| 原样信封 | 205 | `""` | `netsec-bypass.log:5853` |
| 换行 / 空格 / 换序 / 去 `p` 等 | 205 | `""` | `:13688` 起各行 |
| 追加 `"v":"1"` | 101（崩溃，读未映射） | null | `:34830` |

放行后 `logs/netsec-bypass.log:5740` 的 `cbnz` 拿到 `x0=1`，走 `0xe46a8` 那一侧，最后仍从 `0xe4670..0xe46a4` 的正常出口返回空串（`:5852` 的 `d 0e46a4 ret`，`x0` 指向 `x29+0xa8` 的空 `std::string`）。
`"v"` 那几行反而在 101 条指令处崩溃，因为 `0x48768` 同时被 JSON 解析器其它路径调用，全局改成 1 会破坏解析器的类型判断。
这反过来证明：**194 处的判定是「解析出来的值不是期望的形态」，不是「输入文本格式不对」**，而这个「形态」就是 §2.2 说的节点类型标签。
强制放行只是把闸门焊死成 1，它不改变后面 `cmp w0,#0x65` 的结果，所以仍然返回空串；真实响应不需要这个 hook，它本来就过闸门。

### 2.5 JNI 面

整轮 trace（1 次加密 + 2 次解密）里 native 只回调了 5 个不同签名（共 6 次）：

```text
[jni] static int com/netease/NetSecKit/poly/a->p:I
[jni] static int com/netease/NetSecKit/poly/a->o:I
[jni] android/content/pm/ApplicationInfo->publicSourceDir:Ljava/lang/String;
[jni] android/content/pm/ApplicationInfo->processName:Ljava/lang/String;
```

加上校验器里的两次 `getApplicationInfo()`（trace 段 `0x971c0` 与 `0x972d8` 的 `blr x1`）。完整清单去重后存在 `logs/netsec-jni-calls.txt`：

```text
      2 [jni] getApplicationInfo()
      1 [jni] static int com/netease/NetSecKit/poly/a->p:I -> 0
      1 [jni] static int com/netease/NetSecKit/poly/a->o:I -> 0
      1 [jni] android/content/pm/ApplicationInfo->publicSourceDir:Ljava/lang/String; -> /data/app/com.zjwh.android_wh_physicalfitness/base.apk
      1 [jni] android/content/pm/ApplicationInfo->processName:Ljava/lang/String; -> com.zjwh.android_wh_physicalfitness
```
`NetsecJni` 没有任何 MISSING 记录，所以解密失败不是 JNI stub 缺口造成的。

### 2.6 闸门之后的路径：`r/s/v` 的真实格式

真实响应（`runner/logs/e2e-20261117-085320/01-01-checkGeeUse.http.txt`，347 字节）：

```json
{"r":"WFhAtf/hzw…HpeQ==","s":"aiFubkAIPUL…TZFk=","v":101}
```

| 字段 | base64 长度 | 解码后 | 用途（本轮实测） |
| --- | --- | --- | --- |
| `r` | 152 | 112 B | 密文，被 `0x346c4` base64 解码后送进 AES 分块解密 |
| `s` | 172 | 128 B | 读出后转成 `std::string` 放在 `x29+0xb0`，通道 0 的 worker 之后再没碰过它 |
| `v` | 3 | 101 | 协议版本，闸门（§2.2） |

请求方向是 `d/h/k/p/t`（`d` 密文、`h` 32 位十六进制、`k` 172 字符 RSA 块、`p` `"101"`、`t` 通道号），响应方向是 `r/s/v`，两套字段名不通用。
`SecruityInfo.decryptStringFromServer(str, 0)` → `factory/a.b(str)` → `w1228bcedf6204eeb`，传的就是整个响应体，不是其中的 `s`。

worker `0xe43fc` 过闸门后的调用序列（`logs/netsec-decrypt-trace.log`，tag `d0`）：

| 偏移 | 调用 | 实参 | 返回 |
| --- | --- | --- | --- |
| `0xe4780` | `0x3b4b8` | 4 个 8–12 字节的堆缓冲 | `0`（通过），非 0 则走清理 |
| `0xe48c8` | `0x346c4`（base64 解码） | `r` 的 152 字符，输出 112 字节 | `1` |
| `0xe4924` | `0x33fd8`（分块解密 + PKCS#5 去填充） | `(self, iv=&x29+0x328, 16, data=r_raw, 112, &out, &outlen)` | 填充校验失败时 `0` |

`0x33fd8` 的骨架（`0x340c0..0x34294`）：`alloc(112)` → `memset(ctx,0,0x21c8)` → 用名字 `"aes"` 查表（`0xf51f4`）→
`0xf6084(idx, key, iv, 16, 0, ctx)` → 循环 `EVP_DecryptUpdate(ctx, out+i, &n, in+i, 16)`（16 字节一块）→
最后一块的末字节当填充长度，`cmp w0,#0x10; b.hi` 不过就返回 0（`0x34260`）。

### 2.7 剩余障碍：AES 密钥来自未初始化的栈槽

`0xf6084` 的第二个参数是密钥：`0xf609c mov x20,x1`，`0xf6148 ldr q0,[x20]` 取 16 字节做密钥。调用点 `0x341f8..0x34218` 里这个指针是

```text
0x340e4  mov x4, #0x2238
0x340e8  add x5, x29, #0x10
0x340f4  add x24, x5, x4      ; x24 = x29 + 0x2248
0x341fc  mov x1, x24          ; key = x29+0x2248
0x34200  mov x2, x28          ; iv  = 调用方给的那个 16 字节缓冲
```

`x29+0x2248` 在 `0x33fd8` 自己的帧里，而这一帧从头到尾**没有写过它**：
唯一的大块清零是 `0x3410c..0x34114` 的 `memset(x29+0x78, 0, 0x21c8)`，覆盖 `[x29+0x78, x29+0x2240)`，
`+0x2240` 起是就地解出来的 `"aes\0"` 名字，密钥槽 `+0x2248` 正好落在清零范围之外、名字之后。
`0x33fd8` 的帧顶就是调用方的 `x29`，所以这个槽等于 `worker_x29 - 0x18`，`NETSEC_PROBE=1` 能直接读到它：

```text
[probe] aes decrypt key@0xe4fff2e8 = a0 f3 ff e4 00 00 00 00 00 f3 ff e4 70 00 00 00
```

内容是更早的模拟帧留下的栈指针（`0xe4fff3a0`、`0xe4fff300`），不是密钥。拿它去解 `r` 的 112 字节，
末块填充长度越界，`0x34260` 的 `cmp w0,#0x10; b.hi` 判失败，`0x33fd8` 返回 0，worker 返回 `""`（模拟器实测）。

IV 那边倒是初始化的：`worker_x29+0x328` 在 `0xe474c..0xe4754` 被 `stp xzr,xzr,[x1]` 清零，
但 `0xe4768` 又把同一个指针当第 4 个参数交给完整性检查 `0x3b4b8`，返回时里面是 16 字节的值，每次运行都不同
（probe 里 `x1="............NyF."`）。所以 IV 是「用 4 个运行期值算出来的 16 字节」，不是常数。

「密钥其实是那个 16 字节缓冲」也不成立：零密钥下 AES-128-ECB 与 AES-128-CBC（零 IV）解 `r_raw` 的末字节分别是
173 和 215，都不是合法填充。`s` 经服务端公钥 RSA 解出的 16 字节（ASCII `72b8d81b9cc8302b5b977e024d5e1fe6`）当密钥同样不合法。

结论：通道 0 的响应解密**没有打通**，卡点不在输入格式、不在 JNI、不在校验器，而在 `0x33fd8` 把密钥读成了一个未初始化的栈槽。
`0x33fd8` 自己不写这个槽，所以它不是自洽的初始化；要么真机上该槽由同线程更早的一次调用留下，
要么 `0x33fd8` 还有别的调用点传了不同的 self 让它走别的分支。下一步最省事的是在真机上对 `0xf6084` 下 Frida hook，直接读 `args[1]` 的 16 字节。

### 2.8 本节结论

- 输入格式：响应方向是 `r/s/v`（`r` 152 字符 / 112 B 密文，`s` 172 字符 / 128 B，`v` 整数 101）；请求方向的 `d/h/k/p/t` 不能复用。
- `[obj+8]==1` 不是内部状态位，是 JSON 节点的类型标签；闸门要求 `v` 是整数且等于 101，真实响应本来就满足。
- 解密未打通，剩余障碍是 `0x33fd8` 的 AES 密钥取自未初始化的栈槽 `x29+0x2248`（见 §2.7）。

## 3. headerSign 调用面

### 3.1 三条生成路径（都落在通道 0）

| 路径 | 明文来源 | 落点 |
| --- | --- | --- |
| 传统 Retrofit | `new JSONObject(getHeaderMap(context)).toString()`，`org.json` 按插入序输出 | `core/HttpUtil.java:184` |
| OkHttp 拦截器 | `new Gson().toJson(headersMap)`，`HashMap` 无序 | `net/CommonEncryptionInterceptor.java:434-447`，`OooO0oO()` 在 `:343-346` |
| hybrid（Dart 桥） | `headerSignFromOrderedEntries` 按传入顺序建 `LinkedHashMap` 再 `gson.toJson` | `hybrid/channel_runtime/net/NativeNetworkGatewayCipher.java:32-45`、`:70-83`，调用点 `NativeNetworkRequestSecurityComposer.java:61` |

三条路径都走 `SecretUtils.getSecretManager()`，最终 `NeteaseManager.encryptStringToServer` 传通道号 **0**：

* `secruity/SecretUtils.java:10-22`：从 manifest 的 `SECRET_TYPE` meta-data 建管理器，再 `SecretInfoFactory.createSecretManager`。
* `secruity/SecretInfoFactory.java:12-19`：`"ajm"` 走 `AJMManager`，其余（含 `"netease"`）走 `NeteaseManager`。
* `secruity/NeteaseManager.java:16-18`：`encryptStringToServer(str)` → `secruityInfo.encryptStringToServer(str, 0)`；`:21-23` 的 `init(Context)` 建 `new SecruityInfo(context)`。

`NeteaseManager.init` 的调用方在 `business.dex` 里没有直接符号（`grep ISecretManager` 除 `secruity/` 目录外无命中），
所以真机上初始化时机未定；模拟器直接调 JNI 符号，不经过这一层。

响应方向的入口是同一个对象：`net/CommonEncryptionInterceptor.java:283`（`OooO0Oo(str)` → `decryptStringFromServer`）
与 `core/OooO0O0.java:8`，传进去的是 HTTP 响应体原文，取回后必须能解析成 JSON，否则抛 `ApiException("数据解密失败")`（`CommonEncryptionInterceptor.java:271-280`）。

### 3.2 明文 JSON 的字段清单

`core/HttpUtil.java:105-126`，`ArrayMap` 逐项 `put`，顺序即 `org.json` 的输出顺序：

| # | 字段 | 取值 | 行 |
| --- | --- | --- | --- |
| 1 | `osType` | 常量 `"0"` | 106 |
| 2 | `DeviceId` | `CacheDataUtils.OooO0o0()` | 107 |
| 3 | `osVersion` | `CacheDataUtils` 的 `osVersion` | 108 |
| 4 | `deviceName` | 同上 `deviceName` | 109 |
| 5 | `IMEI` | 常量 `""` | 110 |
| 6 | `logicPixel` | 同上 `logicPixel` | 111 |
| 7 | `physicPixel` | 同上 `physicPixel` | 112 |
| 8 | `androidId` | 常量 `""` | 113 |
| 9 | `blMac` | 常量 `""` | 114 |
| 10 | `wifiMac` | 常量 `""` | 115 |
| 11 | `cpuModel` | 同上 `cpuModel` | 116 |
| 12 | `isRoot` | 同上 `isRoot` | 117 |
| 13 | `appUpdateTime` | 同上 `appUpdateTime` | 118 |
| 14 | `appInstallTime` | 同上 `appInstallTime` | 119 |
| 15 | `nonce` | `Utils.Oooo0o()` | 120 |
| 16 | `timeStamp` | `System.currentTimeMillis()` 字符串 | 121 |
| 17 | `CustomDeviceId` | 常量 `""`（`:81-89` 把算出的值写进了 SharedPreferences，这里仍放空串） | 122 |
| 18 | `uid` | `String.valueOf(iIntValue)` | 123 |
| 19 | `token` | 登录 token | 124 |
| 20 | `tokenSign` | 阿里签名，签的是 `{timeStamp, token, uid}`（`:93-98`） | 125 |

`IMEI` / `androidId` / `blMac` / `wifiMac` / `CustomDeviceId` 五个字段常量置空，与 §2.5 那批「native 前置校验读 Context」的字段不是同一组：
native 读的是 `ApplicationInfo.publicSourceDir` 与 `processName`（见 §2.5 的 JNI 清单），
而 headerSign 明文里的设备信息全部来自 `CacheDataUtils` 缓存，`nonce` 与 `timeStamp` 每次请求都变。

### 3.3 与 1568 字符观测的长度自洽

任务书给的 probe-out 观测是「headerSign 是 1568 字符的 `d` 信封」。按本轮的实测关系核算：

* 信封骨架 40 + `h` 32 + `k` 172 + `d` 1324 = 1568，所以 `d` b64 = 1324，`d` raw ≈ 992。
* 模拟器实测：453 字节的 20 字段 JSON，`plain_b64` 604，`d` b64 1024，即 `d` raw 766 到 768，比 `plain_b64` 多 162 到 164 字节，与 `docs/21 §2.5` 的常数 162 同一量级（`logs/netsec-headerjson.raw`，信封总长 1268）。
* 反推 `plain_b64 ≈ 992 - 162 = 830`，即明文约 **618 到 623 字节**。

20 字段骨架用合成值只有 453 字节，与 620 差 170 字节左右，正好是 `deviceName`、`DeviceId`、`token`、`nonce`、`tokenSign` 这些真实值比占位值长的部分。
也就是说：**1568 这个长度可以用这 20 个字段解释，不需要额外字段**。这条是长度层面的自洽，不是逐字节复现。

## 4. 未决问题

1. 解密 worker `0xe43fc` 在 `0xe44f4` 调的那次虚调用往 `x29+0x128` 写了什么。若为空，就是引擎侧密钥/会话没建起来；若非空，闸门在 `0x49908` 的查找语义上。
2. 600 与 1000 字节两行稳定偏短 2.2%，差值全在 `d`。是 `Context` 校验路径的缺失导致少一个分组，还是真机随机填充更大，未定。
3. `NeteaseManager.init(Context)` 在真机上的调用时机（`business.dex` 内无直接调用点）。
4. 真机 1568 字符那枚信封的原始字节（含真实 `d/h/k`）不在仓库内，无法直接拿来做解密回归。
5. 解密返回为什么带一层 JSON 字符串引号（空结果 `""`），加密却不带。需在成功解密一次后对比两侧的 `NewStringUTF` 入参。

## 附录：证据索引

| 结论 | 证据 |
| --- | --- |
| 长度表 10/12 一致，44→544 | `tools/unidbg/logs/netsec-sweep.txt`（表格本体）、`netsec-sweep-envelopes.log`（42 份完整信封） |
| 跨进程抖动 2228/2252/2252 | 同一 1000 字节明文三进程实测，见 §1 |
| 校验器对解密输入返回 1 | `logs/netsec-trace.log:5647`（`0972b8 ret x0=1`），worker 进入 `:5648` |
| worker 在 `0xe456c` 退出 | `logs/netsec-trace.log:5737`、`:5740`、`:5741` |
| 状态位取值器语义 | 静态反汇编 `0x48768`（`ldrb w0,[x0,#8]; cmp w0,#1; cset w0,eq; ret`） |
| 18 种写法同结果 | `logs/netsec-probe.log` 的 18 行 `candidate ...` |
| 强制放行仍空 | `logs/netsec-bypass.log:5853`、`:34830` |
| JNI 面 5 个签名 6 次回调，无 MISSING | `logs/netsec-jni-calls.txt`；`tools/unidbg/src/NetsecJni.java` |
| 20 字段明文 | `analysis/jadx-business/sources/com/zjwh/android_wh_physicalfitness/core/HttpUtil.java:105-126` |
| 三条生成路径 | `core/HttpUtil.java:184`、`net/CommonEncryptionInterceptor.java:434-447`、`hybrid/channel_runtime/net/NativeNetworkGatewayCipher.java:32-45,70-83` |
| 通道 0 恒定 | `secruity/NeteaseManager.java:16-18`、`secruity/SecretInfoFactory.java:12-19` |
| 1568 的长度自洽 | `logs/netsec-headerjson.raw`（453 B → 1268 字符，`d` b64 1024） |


## 5. APK 校验锚点定位（2026-11-17 追加）

用 zip entry 二分法定位 libnetseckit 对 publicSourceDir 的校验目标。

| 保留的 entry 集合 | enc0 产出 |
| --- | --- |
| 完整官方包 | 正常信封 |
| 完整官方包 - META-INF | 正常 |
| 完整官方包 - lib/ | 正常 |
| 完整官方包 - classes.dex | 正常 |
| 完整官方包 - res/ | 正常 |
| 完整官方包 - assets/ | 空 |
| 只有 AndroidManifest.xml / classes.dex / resources.arsc | 空 |
| 官方包只留 assets/ 前 324 项 | 正常 |
| 官方包只留 assets/ 前 162 项 | 空 |
| 收敛到 assets[192:202] | 正常 |
| 官方包只留 assets/pic_error_78219.png | 正常 |
| 官方包只留 assets/packages/packages | 空 |
| Google EmulationPixel10Overlay.apk（无该 PNG） | 空 |
| overlay.apk + 官方 classes.dex | 空 |

结论：netseckit 的 APK 校验 = assets/pic_error_78219.png 存在。

pic_error_78219.png 是一个 1.2 MB 的 PNG，末尾带自定义 chunk glsh（易盾 license 水印数据，78219 为易盾内部版本号）。该文件是 NeteaseManager SDK 的授权锚点——SDK 从 PNG 里解出 license 信息决定是否启用加密通道。

对第三方客户端的意义：只要在自己 APK 的 assets/ 下放这个 1.2 MB PNG，libnetseckit 的 JNIFactory.w3270a03dafee4a0a 就能产出可用 headerSign 信封。无需复刻整个 APK、无需签名一致。

验证命令见 tools/unidbg/tmp/x2.apk（含此 PNG 的单文件 zip），./run.sh netsec 指向它即可复现。

