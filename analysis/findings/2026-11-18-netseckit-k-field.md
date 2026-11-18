# netseckit 4.2.4 的 `k` 字段：RSA-1024 / EME-PKCS1-v1_5 包装 16 字节会话密钥

样本：`analysis/libs/lib/arm64-v8a/libnetseckit-4.2.4.so`（7.4.01）。
结论日期：2026-11-18。

## 结论

`k` 是**会话密钥本体的 RSA-1024 公钥加密**，padding 是 `EME-PKCS1-v1_5` 的 block type 2（随机非零填充），指数 65537：

```
block   = 00 || 02 || PS(109 B 非零随机) || 00 || session_key(16 B)
k_bytes = pow(block_as_bigendian_int, 65537, N).to_bytes(128, "big")
k       = base64(k_bytes)            # 172 字符，末尾 '='
```

`N`（1024 位，128 字节，运行期由 .so 在堆上拼出，文件中无明文）：

```
b9a6a953cec18d664d51c611f83b8c7724d4c357b15b547eba98f7d6e6fd6d9c
8cb8b72ef1bfc0c6306e199ff4efb2dc252567983800c7762f2e176d6525a06f
cef3ed5448627c75d9abcdb97c8f61198b43a1a55098237f35fb3674a9adf3d5
c3ae1b65dd26713ba4ee98e09342dfb9a2a8c5d89a37a3562d900c86ce36899f
```

三件事因此定了：被加密的明文是 16 字节密钥本身（不是 JSON，不是拼接串）；padding 是标准 v1.5 type 2，PS 全非零且定长 109；公钥不是 `.rodata` 里那把。

## `k` 不是密钥的纯函数

`PS` 每次加密现取，所以 `k = f(session_key, PS)`。同一进程内密钥与 `PS` 都相同则 `k` 逐字节相同；换密钥或换 `PS` 则 `k` 全变。这一点决定了服务端只能解出密钥后自己比对，也决定了 Rust 侧复现必须自带 109 字节随机源。

随机源行为（unidbg 拦截 `/dev/urandom` 后逐次记录）：

1. 每次 `encryptStringToServer` 打开一次 `/dev/urandom`，读 **109** 字节（`128 - 3 - 16`），作为 `PS`。
2. `PS` 中出现 `0x00` 时，为每个零字节**再打开一次** `/dev/urandom` 读 1 字节替换；替换值仍为 0 就继续，直到非零。
3. `PS` 长度恒为 109，不做截断、不做跳过。

seed 9 的实测：109 字节里有 3 个零（偏移 36、82、103），随后发生 3 次独立的 `open` + 1 字节 `read`。日志里三次读回都是 `e1`，因为我们的 LCG 每次 `open` 从同一状态起跑；真机上三次值互不相同。这个细节只影响填充字节的来源，不影响结构。seed 9 的 `k` 用重建后的 `PS` 正向算出并命中，这同时证明了零字节确实被替换：若原生保留 `0x00`，`PS` 段含零，算出的 `k` 不可能对上。

样本规模：3 个独立进程、4 个不同会话密钥、6 次 `encryptStringToServer`。

会话密钥本身**不来自**这条 `/dev/urandom` 流：固定该流（同 seed）两次进程得到的密钥仍然不同，说明密钥走的是另一路熵（未被拦截的 `getrandom`）。所以库侧要复现 `k`，必须把密钥和 `PS` 都当输入。

## 验证（6 组，正向可判定）

RSA 公钥操作是正向可验的：已知 `PS` 和密钥就能算出 `k` 并逐字节比对。全部 6 组使用同一把运行期模数，全部 MATCH；用 `.rodata` 那把模数则 0 组命中。

| seed | run | session_key（16 字符 ASCII） | 109 字节中零的个数 | k 前 12 hex | 结论 |
|---|---|---|---|---|---|
| 1 | 0 | `uPsP$!=E:ti"RO=y` | 0 | `743a645364f7` | MATCH |
| 1 | 1 | `uPsP$!=E:ti"RO=y` | 0 | `743a645364f7` | MATCH（同进程重复调用，逐字节相同） |
| 4 | 0 | `OXjg~)'7{cj.\C\|M` | 0 | `606bfce229a3` | MATCH |
| 4 | 1 | `OXjg~)'7{cj.\C\|M` | 0 | `606bfce229a3` | MATCH |
| 9 | 0 | `Ee*NqGHf,$`{o;S#` | 3（偏移 36/82/103） | `13c364a984ad` | MATCH |
| 9 | 1 | `6}mm!$e7xFC\|\o^>` | 3（同偏移，同一流） | `53bc29db838d` | MATCH（同 PS、不同密钥 → k 不同） |

seed 9 两行同时证明了 message 就是密钥：`PS` 一模一样，只换了 16 字节明文，`k` 整块改变。

`PS`（重建后，即 `block[2:111]`）与 `k` 原值，全部来自 `tools/unidbg/logs/netsec-k-rand-seed{1,4,9}.txt`：

```
seed 1  PS  59cce65af39af629bafbf27c20ba0c1a1fd4356b8dde623db024a051a09f121c
            c58e5aca6adc1dffe48ab8cd16f4052fa2aae87cc21d28d6b377064916ec3567
            9fb378a227a21df1ac8784e946af0581abb742127138f3387e9618ff5641e275
            441b2029e09e4a0e3d14f3ee6c
seed 1  k   dDpkU2T3Qny3lmlYNVxC6E+OLznMf+fNi2PF+llj6vSwpMgKzq/82timnDJBqbeF
            eW4nRWZ/YtL+5xddJeIdJKhovnHGgg6VLFaZLXsoBkPXfeGqZwkFNyHn8ZvyQoXoMe/
            MrkT2/pE2MufUt87T3HoQRxqVDFZORcG3uV3FOQQ=

seed 4  PS  4cfe3b21fb41850218ff52dec84bd78c49806a22970a4a4d103e3d8b88c358e1
            68d637f162e042be3e556dfcffaa53c0f60fa3c46fbcfa4baa15f974fd0fd521
            14c3950de5a6211cd70828971e4cde154d0cc91258ad6373c02a5caecc4df4ec
            981c3ff52ba153297c83a592a1
seed 4  k   YGv84imjxA3X5BjWVJSwVLFaDcw85TEasppLA2jkq44RhIOUaHBCpJNzVp7KVJuaZ
            40f8QJY528HRBRMnSUew+Yyz9dVjtXS5F6JVQusM4dGCAyNZvQAr8vE1l4NuXkePli
            5/BZlYa7VT/v0+wGiGf0yydzQGzJMMXQEFrsiimY=

seed 9  PS  e1a874c3b3ac736bb55bf32c36e97e9e8f9fc252525322bd5bbfec41b555212ac
            df85089e13cd6fd2851f04b83d9d40882b730938f6eadb8ef1ce211d5a033572
            c341c1476acd3b776dee51085de9b0b5beee1bcdac6c92c85ca247d3c5fbd5d7
            9c81e48fefd62e190e879f950
seed 9  k0  E8NkqYStoJFDNQ1Xyv+Yz1RQZ/U5ZrvklLqJVqlN9TrA933kViEr+IwTMrI84Tk8L
            bfi+Sm1ZjyhTds/8sumY0Px2uyuWKAy5GLfrExlYmw8AFTu840xKLQoKXzU/1osC9gy
            4nPKO8r/KdUSMEyALFU1uZwN+otNheY9AZCnE3A=
seed 9  k1  U7wp24ONxbJZ5FxQ7E9UUq2vC4hHPHi251fFsztBcT0wIUamZ1ltYIhWk1OOiavC
            0Gh0hZioHZE0AFT8JgKZ1sNwNiDigD6yowYNkIYzNczsyi77VzhVteU6MqFXsiOIWp
            MzEjjZzvxreNDWh3ik2KBYY6ZpkPMkpQyb5NJt1bc=
```

（换行只为排版，实际每串是一条 172 字符 base64。）

## Python 参考实现

```python
import base64
import secrets

N = int(
    "b9a6a953cec18d664d51c611f83b8c7724d4c357b15b547eba98f7d6e6fd6d9c"
    "8cb8b72ef1bfc0c6306e199ff4efb2dc252567983800c7762f2e176d6525a06f"
    "cef3ed5448627c75d9abcdb97c8f61198b43a1a55098237f35fb3674a9adf3d5"
    "c3ae1b65dd26713ba4ee98e09342dfb9a2a8c5d89a37a3562d900c86ce36899f",
    16,
)
E = 65537


def make_k(session_key: bytes) -> str:
    """envelope.k for a 16-byte ASCII session key."""
    assert len(session_key) == 16
    ps = bytearray(secrets.token_bytes(109))
    for i, b in enumerate(ps):
        while b == 0:                                  # 原生行为：每个零字节单独重取
            b = secrets.token_bytes(1)[0]
        ps[i] = b
    block = b"\x00\x02" + bytes(ps) + b"\x00" + session_key
    value = pow(int.from_bytes(block, "big"), E, N)
    return base64.b64encode(value.to_bytes(128, "big")).decode()
```

`tools/verify-k-wrap.py` 是同一算法的可执行版本，读 NetsecKRand 日志复算并比对（`--selftest` 内含 seed 1 的固定向量，用于防止模数抄错）。

## Rust 复现

只需 `num-bigint`（或 `crypto-bigint`）加任意 CSPRNG。用 `rsa` crate 的 `RsaPublicKey::encrypt` 配 `Pkcs1v15Encrypt` 也能直接出结果，但它内部同样会生成 109 字节非零 PS，等价：

```rust
use num_bigint::BigUint;
use rand::RngCore;

const N_HEX: &str = concat!(
    "b9a6a953cec18d664d51c611f83b8c7724d4c357b15b547eba98f7d6e6fd6d9c",
    "8cb8b72ef1bfc0c6306e199ff4efb2dc252567983800c7762f2e176d6525a06f",
    "cef3ed5448627c75d9abcdb97c8f61198b43a1a55098237f35fb3674a9adf3d5",
    "c3ae1b65dd26713ba4ee98e09342dfb9a2a8c5d89a37a3562d900c86ce36899f",
);

pub fn wrap_session_key(key: &[u8; 16], rng: &mut impl RngCore) -> [u8; 128] {
    let mut block = [0u8; 128];
    block[1] = 0x02;
    let mut ps = [0u8; 109];
    rng.fill_bytes(&mut ps);
    for b in ps.iter_mut() {
        while *b == 0 {
            let mut one = [0u8; 1];
            rng.fill_bytes(&mut one);
            *b = one[0];
        }
    }
    block[2..111].copy_from_slice(&ps);
    block[111] = 0x00;
    block[112..].copy_from_slice(key);

    let n = BigUint::parse_bytes(N_HEX.as_bytes(), 16).expect("N is valid hex");
    let c = BigUint::from_bytes_be(&block).modpow(&BigUint::from(65537u32), &n);
    let raw = c.to_bytes_be();
    let mut out = [0u8; 128];
    out[128 - raw.len()..].copy_from_slice(&raw);
    out
}
```

`out` 走标准 base64 就是 envelope 的 `k`。服务端能解出来靠的是配套私钥，客户端不需要。

## 前两轮结论的更正

**`pow(k, e, N)` 不是验证手段。** 上一轮用公钥对官方 `k` 做 `modpow` 得到"垃圾"，据此怀疑"真模数不是这两把，或 k 不是教科书 RSA"。方向错了：`k` 是用公钥加密的密文，只有私钥能解，公钥再作用一次只会把密文打散。正确判据是正向 `pow(pad(key), e, N) == k`，而它要求知道 `PS`，这正是必须先 hook 随机源的原因。

**`.rodata` 的公钥不是 `k` 的钥匙。** 文件偏移 `0x171990` 处是一段 162 字节 SPKI：

```
30819f 300d 06092a864886f70d010101 0500 03818d00 308189 02818100 <128 B N> 020301000001
```

模数 `ccb3a6c585be65ad...a5c2d3c59`，指数 65537。用它做正向包装，6 组全不匹配。它在这条链路上不起作用（`analysis/dump/netsec-key-recovery.md` 里"k 是 0x171990 公钥包装"的说法作废）。

顺带修正地址混淆：该 SPKI 的文件偏移是 `0x171990`，虚拟地址是 `0x181990`（`.so` 的第二个 PT_LOAD 文件偏移 `0x16cb20`、虚拟地址 `0x17cb20`，差 `0x10000`）。上一轮拿 `0x171990` 当 vaddr 去查 xref，所以查不到引用；运行期实测该 DER 落在 `0x1274199c`（模块基址 `0x125c0000` + `0x18199c`），与 `0x181990` 一致。

**运行期模数是堆上拼出来的。** `b9a6a953...` 在全部分析样本（`analysis/libs` 下所有文件）里没有明文出现。运行期观测到 162 字节 DER 位于 `0x129ce09c`，前缀 `0x8c`（140 = `RSAPublicKey` 的 DER 长度），紧跟 `30 81 89 02 81 81 00 <N> 02 03 01 00 01`。同一把模数也是 `poly.a.f` 校验响应 `s` 时用的公钥，并在 3 个独立进程里保持一致。

## 复跑

```bash
export JAVA_HOME=/c/Users/Administrator/agent-src/tools/jdk21
cd tools/unidbg
NETSEC_RAND_SEED=9 NETSEC_RAND_VARY=1 ./run.sh netsec-k-rand > logs/netsec-k-rand-seed9.txt
cd ../..
python tools/verify-k-wrap.py --selftest
python tools/verify-k-wrap.py tools/unidbg/logs/netsec-k-rand-seed{1,4,9}.txt
```

期望输出：`selftest: ok`，随后 6 行 `MATCH`，每行跟着 `runtime modulus: matches`，最后 `all logs verified: True`。

`netsec-k-rand` 模式由 `tools/unidbg/src/NetsecKRand.java` 实现：用可复现 LCG 顶替 `/dev/urandom`（`state = state * 6364136223846793005 + 1442695040888963407`，取 `>>> 33` 低 8 位），记录每次 `open`/`read`，从 guest 内存抓 `key` 与 `k`，并按零字节重抽规则重建 `PS`。`NetsecEmu.java` 里为此新增了 `static IOResolver<AndroidFileIO> urandomResolver;`，在 `boot()` 的 `resolve()` 最前面优先询问。

## 未确认

- 执行 `modpow` 的具体函数未定位。已知 `0xf6084` 是 AES 的 init（`x1=iv, x2=key`）、`0xf2db8` 是 block 函数、`0x93aa0` 是加密 worker，RSA 路径不在这几处。
- 运行期模数的来源未确认：不在任何样本的明文里，堆上以完整 DER 出现，可能由资产里的密文解出或由 Java 侧传入。
- 服务端响应是否用同一把钥匙加密未验证（`s` 的验签用同一把公钥，加密方向未测）。
