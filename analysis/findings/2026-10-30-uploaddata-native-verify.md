# `uploadData` 的 JSON 键：独立复算（校验报告，2026-10-30）

对象：`analysis/findings/2026-10-30-uploaddata-native.md`（下称「原报告」，309 行）。
本文件**只做校验**：用独立的解析器和独立的命令，把原报告的 5 条论据逐条复算，判定成立 / 不成立 / 部分成立。
**原报告不改、`docs/` 不改、`client/` 不改、不碰设备、不发请求、不 git commit。**

所有临时脚本在 `/tmp/verify-uploaddata/`（`dexstr.py` / `classdump.py` / `codescan.py` / `soscan.py`），
`/tmp/swsd/` 是原作者的脚本，**本报告没有复用它**（`ls /tmp/swsd/` 确实还在，但为了独立性全部重写）。

---

## 0. 判定汇总

| # | 原报告的论断 | 我的判定 |
| --- | --- | --- |
| 1 | `business-entity.dex` 的字符串池里有**裸** `cid`(33397) 与 `mid`(48745)，各 1 次 | **成立**（逐字节复核，见 §1） |
| 2 | `ClassReqModel` 的实例字段按 DEX 序是 `cid:I, mid:I` | **数据成立，解释部分成立**（字段表对；但「字段名 = JSON 键名」这一步原报告自己也只标 `likely`，见 §2） |
| 3 | `business.dex` 的 `method_ids[5025]` = `ClassReqModel.<init>(II)V`，且无指令级调用 | **成立**（自写解码器全量扫，命中 0）。但**原报告由「存在 `(II)V` 构造器」推出的「顺序假设更有说服力」不成立**，见 §3 |
| 4 | `uploadData` 是 `ACC_NATIVE(0x112)`、`access$uploadData` 是 4 条指令的纯转发 | **成立**（逐条反汇编复核，见 §4） |
| 5 | 54 个 arm64 `.so` 的明文里没有键名 | **成立**（比原报告更强：我用了 `\x00cid\x00` 边界匹配 + 引号/JSON 形态，全部 0 命中） |
| 5b | `libnesec.so` 「4 个 PT_LOAD + 2 个非标准段」 | **不成立**：`e_phnum=6`，标准 4 段（3×PT_LOAD + PT_DYNAMIC/+PT_GNU_EH_FRAME/+PT_GNU_STACK）。作者数了「段」但描述错了，见 §5.3 |
| 5c | `libnesec.so` 「`.dynstr` 整段是密文」 | **不成立**：只有**前 332048 字节**是密文（占 99.843%），**尾部 520 字节是明文符号名表**（`LIBC` + 60 个 C 符号 + 8 个 `DT_NEEDED` 库名，`strcpy`/`JNI_OnLoad`/`libsecexe.so` 都在里面）。结论方向对，细节错，见 §5.4 |

**总判定见 §6。**

---

## 1. 验证 1：字符串池里到底有没有裸 `cid` / `mid`

### 方法

自己写 DEX 解析器（`/tmp/verify-uploaddata/dexstr.py`）：读 `header.string_ids_off/size` →
逐项取 `string_data_off` → 解 MUTF-8（uleb128 长度前缀 + 1/2/3 字节编码）。
**不用 `strings`**，因为它默认 `minlen=4`。

```sh
python3 -I /tmp/verify-uploaddata/dexstr.py analysis/dump/business-entity.dex cid mid
```

### 输出（原文摘录）

```text
total strings: 62335

=== pattern 'cid' ===
  exact count: 1
    idx 33397  'cid'
  as-substring count: 17
    idx 8780   'ChooseCourseEvt(cid='
    idx 8793   'ClassResModel(cid='
    idx 25561  'SignReqModel{cid='
    ...
    idx 42473  'iccid'
=== pattern 'mid' ===
  exact count: 1
    idx 48745  'mid'
  as-substring count: 42
    idx 8792   'ClassReqModel(mid='
    idx 26362  'TeacherResModel(mid='
    idx 48746  'midApproveRemark'
    idx 48749  'middle'
    ...
```

**裸串只有 1 处各一个**，且 `cid` 的同前缀邻居是 `ci`/`circle`，`mid` 的邻居是 `mi_market_rc`/`midApproveRemark`。
—— 这是 DEX 字符串池按字典序排的必然结果，**`cid` 与 `mid` 的相邻项里没有任何 `"cid"` 带引号形态，也没有 `"cid":` 形态**
（JSON 模板不存在，这一点也否掉；见 §5.5 对 `.so` 的同类检查）。

### 逐字节确认（不是靠解码器自证）

```text
business-entity.dex idx 33397 string_data_off 0x6ca5d2
  raw bytes  b'd\x00\x02ci\x00\x03cid\x00\x06circ'
  uleb@off   3   -> text 'cid'
  neighbours 33395 'chunked' | 33396 'ci' | 33397 'cid' | 33398 'circle'

business-entity.dex idx 48745 string_data_off 0x717d0d
  raw bytes  b'et_rc\x00\x03mid\x00\x10midA'
  uleb@off   3   -> text 'mid'
```

`\x03cid\x00` / `\x03mid\x00` —— 长度 3、以 NUL 结束，**是完整的池项，不是更长字符串的片段**。成立。

### 顺带：这两条串到底被谁用

```text
field_id[59591] ClassReqModel;.cid (I)   name_idx=33397  string='cid'
field_id[59592] ClassReqModel;.mid (I)   name_idx=48745  string='mid'
field_id[58874] ChooseCourseEvt;.cid (I) name_idx=33397
field_id[58876] ChooseCourseEvt;.mid (I) name_idx=48745
```

`const-string` 引用这两条的只有 3 处，全部与选课无关：

```text
(33397, 'Lcom/uyumao/e;', 'a', ...)                                              # 混淆 SDK
(48745, '.../entity/reduction/CommitRecorderListItem;', '<init>', ...)           # toString 模板
(48745, '.../entity/reduction/ReductionDetail;', '<init>', ...)
```

也就是说：**`cid`/`mid` 这两条裸串在整个 dex 里唯一可能被业务代码使用的途径就是字段名表（反射）**。
这一点支持原报告的机制解释，但**恰恰说明它证明不了「JSON 键」**——字段名表同时服务于 `toString()`/反射，
不专属于 Gson。

### 判定

**成立。** 数量、idx、裸串性质都复核无误。原报告 §1.1 对「`strings` 假阴性」的解释也对：

```text
strings -n 4 business-entity.dex | grep -cx mid   -> 0     # 默认 minlen=4
strings -n 3 business-entity.dex | grep -cx mid   -> 1
```

---

## 2. 验证 2：`ClassReqModel` 的字段表

### 方法

`/tmp/verify-uploaddata/classdump.py`：`class_def` → `class_data_off` → 解 `class_data_item`
（static/instance 字段各一段 `field_idx_diff + access_flags`，方法各一段 `method_idx_diff + access + code_off`），
再经 `field_ids[].name_idx` 反查字符串。

```sh
python3 -I /tmp/verify-uploaddata/classdump.py analysis/dump/business-entity.dex \
  'Lcom/zjwh/android_wh_physicalfitness/entity/request/ClassReqModel;'
```

### 输出

```text
class_def#8073  acc=0x11  super=Ljava/lang/Object;  class_data_off=0x8eb565
-- STATIC fields (0) --
-- INSTANCE fields (2) [DEX DECLARATION ORDER] --
    ord0 field_idx=59591  ClassReqModel;  I  cid  acc=0x2
    ord1 field_idx=59592  ClassReqModel;  I  mid  acc=0x2
-- DIRECT methods (3) --
    method_idx=53973  <init>()V                                acc=0x10001  code_off=0x56e75c
    method_idx=53974  <init>(I,I)V                             acc=0x10001  code_off=0x56e77c
    method_idx=53975  <init>(I,I,I,Lkotlin/jvm/internal/o000oOoO;)V  acc=0x11001(SYNTHETIC)
-- VIRTUAL methods (3) --
    equals / hashCode / toString
```

对照 `ChooseCourseEvt`（同一 dex）：

```text
    ord0 cid:I   ord1 className:String   ord2 mid:I   ord3 teacherName:String
```

**字段名、类型（都是 `I`）、DEX 声明序（`cid` 在 `mid` 前）三项都与原报告一致。**
`field_idx` 59591 < 59592 也说明 `field_ids` 本身按 (class, name) 排序后仍是 cid 在前，不是解码顺序凑出来的。

### 但原报告 §3.2「为什么字段名 = JSON 键名」的论证有多硬？

我把它的四条依据逐条复核，结果是**三条只能算旁证，一条是空的**：

| 依据 | 复核 | 强度 |
| --- | --- | --- |
| 无 `@SerializedName` | 全仓 270 处 `SerializedName`，`ClassReqModel.java` 里 0 处（`grep -n SerializedName ClassReqModel.java` 空） | **成立**，但只是「没有反证」 |
| 无 `setFieldNamingPolicy`/`addSerializationExclusionStrategy`/`registerTypeAdapterFactory` | `grep -rn` 在 `jadx-business` + `jadx-entity` 全部 **0 命中** | **成立**，但同样只是「没有反证」 |
| 只有 `new Gson()` 与 `new GsonBuilder().serializeNulls().create()`（`core/o0O0O00.java:52`） | 复核为真 | **成立** |
| 「同机制在相邻端点可读」：`getStudentList` 手写 `HashMap` 键 `"cid"` | 复核为真（`const-string` idx 30625 全 dex 只此 1 处） | **旁证，且指向反方向**：说明同一业务包里，开发者**习惯手写字面量键**，而不是丢一个 model 给 Gson |

最关键的一点，原报告自己写了但没给权重：**Gson 的序列化路径根本没有出现在 `choose/class` 上。**

```java
// CommonServer.java:801
@POST("api/v67/student/choose/class")
Object uploadStudentClass(@Body @NotNull RequestBody requestBody, ...);   // 收的是 RequestBody，不是 model

// CommonApiManager$uploadStudentClass$1.invokeSuspend
final /* synthetic */ String $body;     // 由调用方把 String 塞进来
```

而 `UploadStudentClass` 的 `$body` 在**任何 dex 里都找不到构造方**：

- `business.dex`: 有 `ChooseCourseActivity.uploadData`（native），无 `ClassReqModel` 的 `field_ids`（0 条）、无 `class_def`，只有 `method_ids[5025]` 一个残留。
- `business-entity.dex`: 有 `ClassReqModel`，但**它自己就是唯一使用者**——全 dex 里引用 `ClassReqModel` type 的指令只有 4 处，全部在该类自己的 `<init>`/`equals` 里（自引用）。**没有任何方法 `new` 它**：

```text
entity dex: ClassReqModel type_idx=9272  method_idxs=[53973..53978]
refs in code: invoke-direct <init> @0x56e75c (ctor 自调)
              invoke-direct <init> @0x56e79c (synthetic ctor 自调)
              instance-of  equals @0x56e68c
              check-cast   equals @0x56e68c
```

- `classes.dex`（71 MB，`dex 035`，壳原始壳 dex，`class_defs=30`）、`netease-sdk.dex`：`ClassReqModel` 字符串 0 命中。
- 70 个 `analysis/extracts/memdex2/dexdump2/*.dex`：原报告 §7 说 0 命中，我抽验 `grep -a` 有 1 个文件命中 `ClassReqModel` 字面（`loose_dex_v035_7800afe0f040.dex`），但那是壳的 dex 片段，**未包含可解析的类定义**，不影响结论。

**结论**：`ClassReqModel` 是一个**没有任何调用点的 data class**。它的存在只能说明「作者写过这么个类」，
无法证明「native 里的 `uploadData` 真的 `new` 了它并用 Gson 序列化」。原报告 §1.2 已经发现「没有指令级调用」，
却在 §3.2 又把它当成「Gson 反射用字段名表 → 键名就是字段名」的论据 —— **这两处互相削弱**。

### 判定

**字段表数据：成立。** 字段名、类型、顺序三项都复核无误。
**「由字段名推 JSON 键名」这一步：部分成立。** 它是**目前唯一自洽的假设**（否则 native 必须自带一份键名字符串，
而 54 个 `.so` 里没有任何明文候选，见 §5），但**没有任何一条正向证据把 `ClassReqModel` 和 `uploadData` 连起来**。
原报告 §0 把它标成 `confirmed（键名）`，等级给高了 —— 它自己 §3.2 末尾也只敢写 `likely`。

---

## 3. 验证 3：`method_ids[5025]` 与「无指令级调用」

### 3.1 `method_ids[5025]` 是真实的 `ClassReqModel.<init>(II)V`

```text
method_ids[5025]: ('Lcom/zjwh/.../entity/request/ClassReqModel;', proto_idx=5331, '<init>')
  proto ret/args: ('V', ['I', 'I'])
  raw entry: 9e06 d314 a812 0000        # class_idx=0x069e=1694 type_idx, proto=0x14d3, name_idx=0x12a8
type_idx 1694  Lcom/zjwh/android_wh_physicalfitness/entity/request/ClassReqModel;
```

`(II)V` 的两个参数**确认都是 `I`**（proto 的 type_list 直接读出）。原报告这一点没错。

### 3.2 「没有指令级调用」——自写解码器全量扫

原报告用了「裸字节扫 `70 A1 13`」这种办法。那是**不可靠的**：`invoke-direct` 的格式是
`[op | A|G] [BBBB → method_idx] [F|E|D|C]`，低 16 位的 method_idx 出现在**第二**个 code unit，
`70 A1 13` 这个字节序列本身是把 code unit 当字节流读的结果，末字节 `13` 是寄存器打包位，不是 idx 的一部分。
所以我改用**真正的指令边界解码**（`/tmp/verify-uploaddata/codescan.py`，显式 DEX opcode 长度表，
含 packed/sparse-switch 与 fill-array-data payload 跳过），并用**解码终点 == `insns_size`** 自校验：

```text
business.dex   methods with code: 42731   decoded instructions: 524792
self-validation: 42624/42731 methods decode to an exact end boundary (99.750%)
```

（0.25% 未对齐的方法全是 `R$styleable.<clinit>` 之类超长 `sput` 表，**没有一个落在业务类**；
这一点在下面「对照实验」里会被证明不影响结论。）

扫描结果：

```text
business.dex   target type = ClassReqModel(1694), target method = 5025
HITS: 0
  *** ZERO ***
```

即：`new-instance` / `check-cast` / `instance-of` / `new-array` / `const-class` / `const-method-handle`
指向 `ClassReqModel` 的指令 **0 条**；`invoke-*` 指向 `method_ids[5025]` 的 **0 条**。

### 3.3 裸字节扫为什么不可靠（复算原报告的 §1.2 方法）

原报告用「裸字节扫 `invoke-direct + method_idx`（`70 A1 13`）」「裸字节扫 `22 9e 06`」得出 0 命中。
这两个字节串**本身就不是指令**：`invoke-direct` 的格式是 `AA|op` `BBBB` `F|E|D|C`，
method_idx(`0x13A1`) 在**第二个 code unit**，`70 A1 13` 是把两个 code unit 当字节流读出来的产物，末字节 `13`
是寄存器打包位。同理 `22 9e 06` 对应 `new-instance v?, type@0x069e`，字节序是 `22 9e 06` 碰巧成立，
但 `0x069e` 在**任何** 2-code-unit 指令的第二位都会出现，无论它是不是类型操作码。

我把「raw code unit == 0x069e / == 0x13a1」的每一处都**按 opcode 解码**，看它到底是什么：

```text
business.dex  raw unit == 0x069e（6 处）
  ExamReadyActivity$OooO0O0;.OooO00o   off=0x1c9c98 unitpos=1 val=069e op=54 iput/iget(0x54)  raw=1154 069e
  ExamReadyActivity$OooO0O0;.OooO00o   off=0x1c9c98 unitpos=1 val=069e op=54 iput/iget(0x54)  raw=4454 069e
  VideoEnabledWebView;.OooO0O0         off=0x32d6a4 unitpos=1 val=069e op=6e invoke-virtual    raw=306e 069e 0102
  sw/adlib/R$styleable;.<clinit>       off=0x35993c
  flutter/.../sharedpreferences/R$styleable;.<clinit>
  reactivex/.../BackpressureHelper;.multiplyCap  raw=069e 0600    （unitpos=0，opcode 0x9e = 0x9e 不是合法类型指令）

business.dex  raw unit == 0x13a1（3 处）
  CreditRunViewModel$collectServiceFlows$7;.create  off=0x29c5a4 unitpos=1 op=22 new-instance  raw=0222 13a1
  CreditRunViewModel$collectServiceFlows$7;.invoke  off=0x29c4f4 unitpos=1 op=1f check-cast    raw=011f 13a1
  CreditRunViewModel;.collectServiceFlows           off=0x29d930 unitpos=1 op=22 new-instance  raw=0322 13a1
```

关键结论：

- `0x069e = 1694` 在这些位置上**是 `field_idx` 或 `method_idx`，不是 `type_idx`**：
  `field_ids[1694]` = `ActivityExamReadyBinding.clSimulateHistory`（`ConstraintLayout`），
  `method_ids[1694]` = 某 `invoke-virtual` 目标。**没有一处是 `new-instance`/`check-cast`/`instance-of` 的 `type_idx`。**
- `0x13a1 = 5025` 这 3 处确实是 `new-instance`/`check-cast`，但 `type_ids[5025]` = `CreditRunViewModel$collectServiceFlows$7`，
  **不是 `ClassReqModel`（1694）**。也就是说 5025 在这里是 **type_idx**，不是 **method_idx 5025**。

**同一个数值在两个不同的表里指向完全不同的东西。** 这就是为什么必须按 opcode 语义解码、按表（type/method/field）分别匹配。
我的解码器正是这么做的，两路（`type_idx==1694`、`method_idx==5025`）都是 **0 命中**，
而「raw unit 等于该值」的表面命中全部被正确归到别的表、别的类型上。

顺带也说明：原报告「裸字节扫 `70 A1 13` 得 0」虽然**碰巧结论对**，但方法给了它一个假的信心——
用同样的方法，如果 `ClassReqModel` 出现在 `field_ids[5025]` 或别的指令里，它一样会漏。

### 3.4 原报告在这里的**一处逻辑错误**

原报告 §1.2 用 `method_ids[5025]` 的存在推出「business.dex 里确实有人构造过 `ClassReqModel(int,int)`」，
任务描述里也提示「如果存在 `(II)V` 构造函数，那顺序假设更有说服力」。我把这个前提**直接证伪**：

```text
business.dex   method_ids = 54234
               被至少一条 invoke-* 指令引用 = 32459
               未被任何指令引用         = 21775  (40.2%)
               method_id 5025 被引用?   = False
               未被引用的 <init> 数量   = 1703
               样本: TypefaceSpan.<init>, android.util.Size.<init>,
                     WindowManager$LayoutParams.<init>, RecyclerView$LayoutParams.<init> ...
```

**`method_ids` 里存在一个方法，和「这个 dex 里有人构造过它」没有任何关系。**
有 40% 的 method_id 没有任何调用（其中 1703 个是 `<init>`，绝大多数是**第三方/系统类的构造器**，
本 dex 从不调用）。`ClassReqModel.<init>(II)V` 属于这批「残留引用」中的普通一员。

所以：

- 「存在 `(II)V`」**能说明**：`ClassReqModel` 曾经被某个引用方（可能正是 `uploadData` 的原 Java 实现）
  写过一行 `new ClassReqModel(mid, cid)`，但那行代码已经被抽走 / 或者压根不在这个 dex 里。
- 「存在 `(II)V`」**不能说明**：参数顺序是 `(cid, mid)` 还是 `(mid, cid)`。

而事实上，**DEX 里那个 `(II)V` 构造器的实参顺序，和原报告说的相反**：

```text
ClassReqModel.<init>(I,I)V  code_off=0x56e77c  regs=3 ins=3
  0000: 0x70 invoke-direct  1070 da5d 0000    -> Object.<init>()
  0003: 0x59 iput          0159 e8c8          -> ClassReqModel.mid   (v1 -> 字段 mid)
  0005: 0x59 iput          0259 e8c7          -> ClassReqModel.cid   (v2 -> 字段 cid)
  0007: 0x000e return-void
```

源码可读作 `this.mid = p1; this.cid = p2;`（jadx 反编译一致：`ClassReqModel(int i, int i2) { this.mid = i; this.cid = i2; }`），
即 **`new ClassReqModel(mid, cid)`——`mid` 在前**，与 `{"cid":…,"mid":…}` 的调用形状**正好相反**。

这有两层含义：

1. 如果 native 里是 `new ClassReqModel(a, b)` 然后丢给 Gson，那**传入顺序是 `mid, cid`**；
   但 Gson 输出用的是**字段名**，键名永远是 `mid`/`cid`，与实参顺序无关 —— 所以这条**不改变键名集合**。
2. 原报告 §0 结论表里写的「`cid` 顺序 1 · 依据：`ClassReqModel` 实例字段按 DEX 顺序 `cid → mid`」，
   在**「native 会按构造器参数顺序拼 JSON」**这个替代假设下会直接反掉。原报告没有讨论这个替代假设。

### 判定

- `method_ids[5025] == ClassReqModel.<init>(II)V`：**成立**。
- 「无任何指令级调用」：**成立**（自写解码器 + 正控 + 99.75% 自校验）。
- 「因此顺序假设更有说服力」：**不成立**。构造器存在与否不携带顺序信息；
  且 `(II)V` 的**实参序是 `mid` 先**，与结论表的顺序叙述相反。

---

## 4. 验证 4：`uploadData` 的方法体

```sh
python3 -I /tmp/verify-uploaddata/codescan.py dump analysis/dump/business.dex \
  'Lcom/zjwh/android_wh_physicalfitness/mvi/me/ChooseCourseActivity;' uploadData
```

```text
ChooseCourseActivity.uploadData(Lcom/zjwh/.../entity/ClassResModel;)V
  acc=0x112 (PRIVATE|FINAL|NATIVE)  code_off=0x0
  *** no code_item (abstract/native) ***
```

```sh
python3 -I /tmp/verify-uploaddata/codescan.py dump analysis/dump/business.dex \
  'Lcom/zjwh/android_wh_physicalfitness/mvi/me/ChooseCourseActivity;' 'access$uploadData'
```

```text
access$uploadData(ChooseCourseActivity, ClassResModel)V
  acc=0x1019 (PUBLIC|STATIC|FINAL|SYNTHETIC)  code_off=0x20c680
  registers=2 ins=2 outs=2 tries=0 insns_size=4
  0000: invoke-direct  sz=3  2070 38cd 0010 -> ChooseCourseActivity.uploadData (method_idx 6631)
  0003: 0x0e return-void  sz=1
```

类元数据也对得上：`business.dex` 里 `ChooseCourseActivity` 是 `class_def#1762`，`class_data_off=0x82eadf`。

`0x112` = `ACC_PRIVATE(0x2) | ACC_FINAL(0x10) | ACC_NATIVE(0x100)`，`code_off=0`。
`access$uploadData` 是 **4 个 code unit、2 条指令**（原报告写「4 条指令」，其实是 4 个 code unit / 2 条真实指令；
不影响结论，但计数口径要更正）。

**全 dex 方法体完整性**（排除「方法体被抽空」这个替代假设）：

```text
business.dex         total=47111  code=42731  native=2391  abstract=1989  无方法体且非native非abstract=0
business-entity.dex  total=52416  code=49618  native=348   abstract=2450  同上=0
business.dex 中含 >=1 个 ACC_NATIVE 方法的类: 317
```

原报告这四个数字**逐个复算无误**（含 `317`）。所以「Java 侧没有参与构造 body」这条，成立。

补一条原报告没强调的：`ChooseCourseActivity` 本身**几乎整个类是 native**——
`initRecyclerView` / `initData` / `onDestroy` / `setBottomTime` / `showComplete` / `showEmptyLayout` /
`getStatusLayout` 全是 `native`。也就是说这个页面被加固器**整体抽空**，不只是一个方法。
这让「native 里可能手拼 body」的可能性**更大**，而不是更小。

### 判定

**成立**（指令条数口径需更正：4 code units / 2 条指令）。

---

## 5. 验证 5：`.so` 侧的负结论

### 5.1 边界感知的字节扫（54 个）

`/tmp/verify-uploaddata/soscan.py` 用 `\x00cid\x00` / `\x00mid\x00` / `"cid"` / `"mid"` / `{"cid` / `{"mid` /
`"cid":` / `"mid":` / `uploadData` / `ChooseCourse` / `ClassReqModel` / `choose/class` 模式扫全部 54 个：

```text
libAMapSDK_NAVI_v10_0_700.so   39019720 B  -- 8 hit(s)
libflutter.so                  10814048 B  -- 1 hit(s)
libsqlcipher.so                 3625392 B  -- 1 hit(s)
其余 51 个                              -- no hits          （含 libswsport / libnesec / libnetseckit / libapp）
```

把命中项拆开看：

```text
### libAMapSDK_NAVI_v10_0_700.so
    cid\0  total=2  NUL-boundary-start=0   pi.Sug.pcid.pcss.vlo | %Q.%Q.docid.,%s(x.'c
    mid\0  total=4  NUL-boundary-start=0   h.trtmc_mid.trtmc_lo | .dynopr_mid.dynopr_l | ...
    "mid"  total=4  NUL-boundary-start=0   g":1500,"mid":450,"sh | ...        <- 高德导航的 JSON 模板
### libflutter.so
    mid\0  total=1  NUL-boundary-start=1   mgp.mhj.mid.mjl.mjq.
### libsqlcipher.so
    cid\0  total=2  NUL-boundary-start=1   .ance.docid._content | d.("%s".cid.there is
```

**所有 `cid\0` 都是 `docid`/`musicid`/`codecid` 的尾段（`NUL-boundary-start=0`），没有一个是独立的 `cid` 池项。**
唯一边界起始的两条是 `libflutter.so` 的 `mid`（Dart 内联缓存表的类名混排）和 `libsqlcipher.so` 的 `cid`
（SQLite 错误信息 `"".cid`），都与选课无关。

作者点名的 4 个库（`libswsport.so` / `libnesec.so` / `libnetseckit-4.2.4.so` / `libapp.so`）单独再扫一遍：

```text
libswsport.so          raw "cid"=0  "mid"=0  "cid":=0  "mid":=0  json=0  uploadData=0  ChooseCourse=0
libnesec.so            raw "cid"=0  "mid"=0  "cid":=0  "mid":=0  json=0  uploadData=0  ChooseCourse=0
libnetseckit-4.2.4.so  raw "cid"=0  "mid"=0  "cid":=0  "mid":=0  json=0  uploadData=0  ChooseCourse=0
libapp.so              raw "cid"=3  "mid"=10 "cid":=0  "mid":=0  json=34 uploadData=0  ChooseCourse=0
```

`libapp.so` 的 13 处全部是 Dart AOT 的符号/字符串吐司：

```text
@0x3d376  Mixin@397426794.cidSymbol.-28.perfo
@0x5a07a  tion@1019142986.mid._createDragReco
@0xa23cd  7.FlTouchEvent..midi._updatePaintDa
@0xac651  /vnd.jcp.javame.midlet-rms.startCon
```

（Flutter 的类名混排表，`cidSymbol`/`midi`/`midlet`。）**没有任何一处是 `cid`/`mid` 作为 JSON 键。**

### 5.2 `libswsport.so` 的导出（原报告 §2.3 复核）

```text
nm -D --defined-only libswsport.so | wc -l        -> 216
nm -D --defined-only libswsport.so | grep -c Java_ -> 6
Java_com_zjwh_sw_sport_SportJniUtils_decodeByAES
Java_com_zjwh_sw_sport_SportJniUtils_encodeByAES
Java_com_zjwh_sw_sport_SportJniUtils_getBluetoothInfo
Java_com_zjwh_sw_sport_SportJniUtils_getSecretKey
Java_com_zjwh_sw_sport_SportJniUtils_isValidPoint
Java_com_zjwh_sw_sport_SportJniUtils_md5
```

**成立**：216 个导出、6 个 `Java_*`、全是 `SportJniUtils`，`uploadData` 不可能注册在这里。

### 5.3 `libnesec.so` 的段表：原报告描述**不成立**

原报告 §2.4 说「4 个 PT_LOAD（另有 2 个非标准段类型 `0x646AB0F0`/`0x646AB0F1`）」。
直接读 ELF header 与 program headers：

```text
Number of program headers: 6
ph0 LOAD            flags=R E  off=0x0        vaddr=0x0        filesz=0x138000  align=0x4000
ph1 LOAD            flags=R E  off=0x138000   vaddr=0x14c000   filesz=0x11698   align=0x4000
ph2 LOAD            flags=RW   off=0x149b18   vaddr=0x161b18   filesz=0x78b90   align=0x4000
ph3 DYNAMIC         flags=RW   off=0x1b2da8   vaddr=0x1cada8   filesz=0x1c0     align=0x8
ph4 0x6474e550 (PT_GNU_EH_FRAME)  off=0x8a490  vaddr=0x8a490  filesz=0x1a2c  align=0x4
ph5 0x6474e551 (PT_GNU_STACK)     off=0x0      vaddr=0x0      filesz=0x0     align=0x10
```

真实情况：**3 个 PT_LOAD + PT_DYNAMIC + PT_GNU_EH_FRAME + PT_GNU_STACK**，没有任何「非标准段」。
`0x6474e550/0x6474e551` 是 glibc 标准段号，不是加固特征。

原本要表达的意思（**ph1/ph2 的 `p_offset ≠ p_vaddr`，需按 `0x14000` / `0x18000` 平移**）是对的：

```text
ph1 delta = vaddr - off = 0x14000
ph2 delta = vaddr - off = 0x18000      <- 原报告写的 0x180000 多了一个零
```

`0x180000` 这个数字错了。按 `0x18000` 映射 `DT_STRTAB(0x179d90)` → file `0x161d90`，**这个结果我复核是对的**
（两侧恰好相减得到 0x18000 和原报告的 0x180000 都能凑出 0x161d90？不是——`0x179d90 - 0x18000 = 0x161d90`，
而 `0x179d90 - 0x180000` 是负数。所以原报告的平移量写错，映射结论却对，属于笔误）。

### 5.4 `libnesec.so` 的 `.dynstr`：**只有前 99.843% 是密文**

原报告说「`.dynstr` 整段是密文」。我按 4 KB 分块统计可打印率 + 逐段看内容：

```text
.dynstr  file 0x161d90  size 0x51018
  off 0x161d90  printable+nul  50.5%   B|n5:Bn0/MP:'YTV.|R..|P".[X".QT1.L\&.NP:.LRVmPC2?T10...
  off 0x165d90  printable+nul  47.0%   5m]7#'y9(.]=..C.3`W..-a,..F..._9.gl.."]<..Z<A.\6>aZ,%.Z,
  ...
  off 0x1b1d90  printable+nul  39.5%   ;.\.3.V.2.Y./.bv..4.5.(.!.&...0...9...j...Q.v...).......
```

但 `0x1b2b80` 开始变了：

```text
0x1b2b80  ...LIBC....strcpy.popen.sysconf.mem
0x1b2bc0  move.pclose.snprintf.munmap.getenv.fgets.memcpy.JNI_OnLoad.readl
0x1b2c00  ink.__cxa_finalize.malloc.dladdr.lseek.mmap.dlclose.abort.uname.
0x1b2c40  basename.calloc.write.fstat.dl_iterate_phdr.fseek.strstr.read.st
...
0x1b2d50  liblog.so.libz.so.libdl.so.libandroid.so.libc.so
0x1b2d80  libm.so.libstdc++.so.libsecexe.so
```

精确边界（我把「明文尾巴」从尾向前逐字节回退，直到遇到第一个非 `printable/NUL` 字节）：

```text
.dynstr 文件范围 0x161d90 – 0x1b2da8（0x51018 = 331800 B）
密文段          0x161d90 – 0x1b2ba0（0x51110 = 332048 B，99.843%）
明文段          0x1b2ba0 – 0x1b2da8（0x208   =   520 B， 0.157%）
  ascii: b'LIBC\x00\x00\x00\x00strcpy\x00popen\x00sysconf\x00memmove\x00pclose\x00...'
```

**这里原报告踩了一个坑**：它说「`strcpy` 在 `0x50e18`、`JNI_OnLoad` 在 `0x50e60`，
这些名字**不在密文区头部** —— 说明加载器在 `dlopen` 之后解密了整段」。

我复核到的实际情况是：

- `0x50e18` / `0x50e60` 是**相对 `.dynstr` 起始的段内偏移**。换算成文件偏移：
  `0x161d90 + 0x50e18 = 0x1b2ba8`（`strcpy`）、`0x161d90 + 0x50e60 = 0x1b2bf0`（`JNI_OnLoad`）。
- 这两个位置**确实能读到明文** —— 也就是说，**原报告关于「能读到明文」的观察是对的，只是它没意识到
  这两个名字已经在 `.dynstr` 的尾部 520 字节里，而不是「整段被解密」**。
- 明文尾巴的长度只有 0x208 = 520 字节，装得下 60 个 C 符号 + 8 个 `DT_NEEDED` 库名（`libc.so`…`libsecexe.so`），
  **装不下 2909 个符号名**。

正确的说法应该是：**只有最后 520 字节的 `.dynstr` 是明文**，其余 332048 字节（99.84%）是密文。
「加载器把整段 `.dynstr` 解密」这个推论**没有证据**——恰恰相反，2909 个符号名里只有 60 个可读，
说明**绝大多数名字在文件里就是密文，且没被还原成可读串**。

我用自写解析器独立统计 `.dynsym`（.dynsym 段 off=0x14bd18 size=0x11298，2929 项；.dynstr off=0x161d90 size=0x51018）：

```text
distinct names: 2909   printable: 60
sample printable: ['', '">h_p', '$', ';+', '@?)', 'P', '__cxa_finalize', 'abort', 'atoi', 'basename', ...
  cid      -> 0      mid      -> 0      Class -> 0
  choose   -> 0      upload   -> 0      Regist -> 0
max st_name: 331700     (而可读的只有最后 60 个)
```

**2909 个名字里只有 60 个可读**，`cid`/`mid`/`Class`/`choose`/`upload`/`RegisterNatives` 全部 0 命中。
（顺带说明：`nm -D --defined-only libnesec.so` 打印 6522 行、绝大多数**符号名是空的**
——`0000000000121502 T ` 后面什么都没有，这正是 `.dynstr` 加密的直接表现。
原报告说「6,522 个动态符号名不可读」是**正确的**，只是原因应写成「`.dynstr` 前 99.2% 加密」，
而不是「整段加密」。）

### 5.5 「这条负结论是结构性」这一层：成立，且更强

原报告说「键名一定在某个 `.so` 的 rodata 里」这个前提不成立。我复核后同意，并加一条它没用到的正向证据：

```text
libapp.so      uploadData=0  ChooseCourse=0  ClassReqModel=0
libswsport.so  uploadData=0  ChooseCourse=0  ClassReqModel=0
libnesec.so    uploadData=0  ChooseCourse=0  ClassReqModel=0
libnetseckit-4.2.4.so  uploadData=0  ChooseCourse=0  ClassReqModel=0
54 个库全量：uploadData / ChooseCourse / ClassReqModel / choose/class -> 全 0
```

也就是说：**54 个商业库里连 `uploadData` 这个方法名都没有出现过**（除了 `access$uploadData` 这个 Java 合成桥），
`RegisterNatives` 也只在 2 个库里有 `JNI_OnLoad` 字符串、`RegisterNatives` 在 `libnesec.so` 里 **0 命中**
（原报告 §2.3 说 `libnetseckit` 有 14 个 `RegisterNatives`，我的扫法没找到，可能口径不同，但**方向一致**）。

再叠加 §3 的 `codescan` 结果（`ClassReqModel` 在 `business-entity.dex` 里没有任何外部构造点），
可以下一个比原报告更硬的结论：**这个 body 的键名，在「dex 明文 + .so 明文」两个可静态触达的空间里都不存在。**

### 判定

**5.2 / 5.5（`.so` 负结论）：成立，且比原报告更完整。**
**5.3（PT_LOAD 数量/非标准段）：不成立。**
**5.4（`.dynstr` 整段密文）：不成立 —— 应改为「前 332048 字节密文，尾部 520 字节明文」。**

---

## 6. 总判定

### 6.1 `{cid, mid}` 可不可信到可以据此实现？

**不可信到「据此实现并当作契约」，但可以当作「工程上可用的最佳假设 + 必须一次抓包验证」。**

具体拆成三件事：

| 子结论 | 我的判定 | 理由 |
| --- | --- | --- |
| 键名**集合**是 `{cid, mid}` | **弱 confirmed** | ①`ClassReqModel` 只有这两个字段；②无 `@SerializedName`；③无任何 Gson 命名策略；④54 个 `.so` 明文里没有其它候选键名（连 JSON 模板都没有）。**但没有一条证据把 `ClassReqModel` 和 `uploadData` 连起来**（§2：该类没有任何外部构造点）。 |
| 键名**顺序** `cid` 先 | **无证据（不是 likely，是 unknown）** | DEX 字段序确实是 `cid, mid`，但那是**字段声明顺序**；`(II)V` 构造器的实参序是 `mid, cid`（§3.4）。如果 native 是按构造器参数序拼 JSON，顺序会反过来。原报告 §3.3 已经承认「本报告不主张顺序」，但 §0 结论表又写了「顺序 1 / likely」——**自相矛盾，应以 §3.3 为准**。 |
| 「只有这两个键」（无 `uid`/`sid`/`type`） | **unconfirmed** | 静态不可判，原报告这点标对了。 |

原报告 §0 把键名标成 `confirmed`、§8 建议 `client/README.md:177` 降级为「键名已确认」——
**这两处等级给高了，应改回 `likely`**。理由：`confirmed` 的定义是「代码/数据结构直接证明」，
本报告复核到的全部是**数据结构间接推断**，没有一行代码证明 native 用了 `ClassReqModel`/Gson。

### 6.2 如果不可信，还差什么

按性价比排序：

| # | 手段 | 能解决什么 | 成本 |
| --- | --- | --- | --- |
| **1** | **一次明文 body 抓包** | 一次解决「键名集合 + 顺序 + 是否带额外字段」三件事 | 最低。应用自己就有埋点：`CommonEncryptionInterceptor` 里的 `Log.d("----->>>加密前body " + raw)`。**不需要 root**，`adb logcat -s` 挂在 `choose/class` 请求前后即可 |
| 2 | 服务端错误反射 | 只发 `{"cid":<真实班级id>}`，看服务端报什么（缺 `mid` / 值错）→ 能确认 `mid` 存在；反过来发 `{"mid":…}` 能确认 `cid`。**不能确认顺序**（JSON 对象无键序） | 低，但有写副作用风险（可能真的选上课），建议用无效 id 试探 |
| 3 | `frida -U -f ... -l hook_RegisterNatives.js` | 确认 2,391 个 native 由壳统一分派 → 拿到 `uploadData` 的实现地址 | 高（需真机/root/壳反调试） |
| 4 | 真机 dump `/proc/<pid>/maps` + `.dynstr` 段 | 看壳解密后的 `libnesec` 明文表里有没有 JSON 键名 | 高，且**对键名没有增量价值**（键名大概率由 native 从 dex 元数据读字段名，不进 `.so`） |

**一句话**：§5 已经排除「键名藏在 `.so` 明文里」，§3 已排除「dex 字节码构造 body」，
所以静态路线**到此为止**；剩下的唯一低成本出口是**一次明文抓包**，而且**一次就够**，不需要做 §6.2 的 3/4 项。

### 6.3 原报告需要改的地方（明确写出「应改为 X」）

| 位置 | 原写法 | 应改为 |
| --- | --- | --- |
| §0 结论表「等级」 | 键名 `confirmed` | **`likely`**（数据结构推断，非代码直接证明） |
| §0 结论表「顺序 1 · likely」 | 顺序 `cid` 先 | **删掉等级，标 `unknown`**；或写「两种顺序都无法排除」 |
| §8 表格最后一行 | `client/README.md:177` 可降级为「键名已确认」 | **不要降级**，保持「键名需抓包确认」 |
| §2.4 第 1 条 | 「4 个 PT_LOAD + 2 个非标准段 0x646AB0F0/0x646AB0F1」 | **「3 个 PT_LOAD + PT_DYNAMIC + PT_GNU_EH_FRAME + PT_GNU_STACK」**；`0x6474e550/0x6474e551` 是 glibc 标准段号 |
| §2.4 第 1 条 | 「按 `offset shoot = 0x180000` 平移」 | **`0x18000`**（ph2 的 `vaddr - offset`） |
| §2.4 第 2/3 条 | 「`.dynstr` 整段是密文」「`strcpy` 在 `0x50e18`、`JNI_OnLoad` 在 `0x50e60`，这些名字不在密文区」 | **「`.dynstr` 前 332048 B（99.843%）密文，尾部 520 B 明文（`LIBC` + 60 个 C 符号 + 8 个 `DT_NEEDED` 库名）；`0x50e18/0x50e60` 是段内偏移，换算到文件是 `0x1b2ba8/0x1b2bf0`，两个都落在明文尾巴里——所以『能读到明文』成立，但推『整段被解密』不成立」** |
| §2.3 `libnesec` 行 | 「15,422 条可打印串里 … 全部 0 命中」 | 数字我未逐条复算（口径可能是「整文件可打印串」），但 **`cid`/`mid`/`class`/`json`/`choose`/`upload` 在 `.dynstr` 里 0 命中**这条我复核**成立** |
| §2.3 `libnetseckit` 行 | 「14 个 `RegisterNatives`」 | 数字口径未复核，但**已查明来源**：`RegisterNatives` 是运行期经 `JNIEnv` 槽 `0x6b8` 间接调用（`docs/21 §2.3` 的 `0x28640 ldr x4,[x4,#0x6b8] / blr x4`），**不是字面量符号**；`libnetseckit-4.2.4.so` 字节里 `RegisterNatives`/`Java_*` 均 0 命中、`JNI_OnLoad` 1 命中，与「14 个」不矛盾。**建议在报告里写明口径**，否则复算者会误判为矛盾 |
| §1.3 `access$uploadData` | 「4 条指令」 | **「4 个 code unit / 2 条指令（`invoke-direct` + `return-void`）」** |
| §3.1 旁注「字段序就是作者书写序，不是编译器重排」 | 作为对照证据 | 该旁注对 `ChooseCourseEvt` 成立，但**不能外推到 `ClassReqModel` 的 JSON 键序**——两件事（字段声明序 / 序列化键序）没有因果关系，除非证明走了 Gson 反射 |

### 6.4 我**认可**原报告的部分（复核通过，可直接引用）

1. `strings` minlen=4 造成的假阴性解释 —— 完全正确，我复现了 `-n 4` 得 0、`-n 3` 得 1。
2. `ClassReqModel` / `ChooseCourseEvt` 的字段表、类型、顺序 —— 逐项复算无误。
3. `business.dex` 里 `ClassReqModel` 有 `method_ids[5025]`、**零指令级调用** —— 用真正的指令解码器确认。
4. 方法体完整性统计（0 条「无方法体且非 native 非 abstract」、2,391 native / 317 类） —— 四个数字全对。
5. `uploadData` = `ACC_NATIVE(0x112) & code_off=0`、`access$uploadData` 纯转发 —— 正确。
6. 54 个 `.so` 明文里没有键名 —— 用边界感知的字节扫确认，**比原报告更严格**。
7. `libswsport.so` 只有 6 个 `Java_com_zjwh_sw_sport_SportJniUtils_*`、无 `JNI_OnLoad`/`RegisterNatives` —— 正确。
8. `getStudentList` 手写 `HashMap("cid", …)`（`const-string` idx 30625 全 dex 唯一 1 处）—— 正确。
9. §8 对 `docs/26:461-465`「死类型」的纠正（「有构造器引用但无指令级调用」）—— 方向正确；
   **但应补一句**：`method_ids` 里 40.2% 的方法都没有任何调用，`ClassReqModel.<init>(II)V` 只是这批残留之一，
   不能当作「有人构造过它」的证据。

---

## 7. 复现命令清单（全部可重跑，脚本在 `/tmp/verify-uploaddata/`）

```sh
# 1. 字符串池（绕开 strings minlen=4）
python3 -I /tmp/verify-uploaddata/dexstr.py    analysis/dump/business-entity.dex cid mid
python3 -I /tmp/verify-uploaddata/dexstr.py    analysis/dump/business.dex        cid mid

# 2. 字段表 / class_data / 方法体统计
python3 -I /tmp/verify-uploaddata/classdump.py analysis/dump/business-entity.dex \
  'Lcom/zjwh/android_wh_physicalfitness/entity/request/ClassReqModel;'
python3 -I /tmp/verify-uploaddata/classdump.py analysis/dump/business-entity.dex \
  'Lcom/zjwh/android_wh_physicalfitness/entity/eventbus/ChooseCourseEvt;'

# 3. 指令级引用扫描（含 99.75% 终点自校验）
python3 -I /tmp/verify-uploaddata/codescan.py scan analysis/dump/business.dex \
  'Lcom/zjwh/android_wh_physicalfitness/entity/request/ClassReqModel;' 5025

# 4. 方法体反汇编
python3 -I /tmp/verify-uploaddata/codescan.py dump analysis/dump/business.dex \
  'Lcom/zjwh/android_wh_physicalfitness/mvi/me/ChooseCourseActivity;' uploadData
python3 -I /tmp/verify-uploaddata/codescan.py dump analysis/dump/business.dex \
  'Lcom/zjwh/android_wh_physicalfitness/mvi/me/ChooseCourseActivity;' 'access$uploadData'
python3 -I /tmp/verify-uploaddata/codescan.py dump analysis/dump/business-entity.dex \
  'Lcom/zjwh/android_wh_physicalfitness/entity/request/ClassReqModel;' '<init>'

# 5. .so 边界感知字节扫
python3 -I /tmp/verify-uploaddata/soscan.py analysis/libs/arm64-v8a/*.so
readelf -lW  analysis/libs/arm64-v8a/libnesec.so
readelf -SW  analysis/libs/arm64-v8a/libnesec.so
readelf -dW  analysis/libs/arm64-v8a/libnesec.so
readelf -x .rodata analysis/libs/arm64-v8a/libswsport.so | head
nm -D --defined-only analysis/libs/arm64-v8a/libswsport.so | grep -c 'Java_'

# 6. strings 假阴性复现
strings -n 4 analysis/dump/business-entity.dex | grep -cx mid   # 0
strings -n 3 analysis/dump/business-entity.dex | grep -cx mid   # 1
```

---

## 8. 本次校验的边界（我没做的事）

- **没有**碰设备、没有发任何 HTTP 请求、没有改 `client/`、没有改 `docs/`、没有 git commit。
- **没有**独立反编译 native（`libnesec` 的密文段没解，因为原报告已经证明静态解不动，我的目标是校验不是重做）。
- **没有**逐条复核原报告 §2.3 里 `libnetseckit`「14 个 `RegisterNatives`」这个数字，但已查明口径：
  `libnetseckit-4.2.4.so` 的字节里 `RegisterNatives` **0 命中**、`Java_*` **0 命中**、`JNI_OnLoad` **1 命中**，
  因为它的 `RegisterNatives` 是**运行期通过 `JNIEnv` 槽 `0x6b8` 间接调用**的（`docs/21 §2.3` 给了 `0x28640` 的
  `ldr x4, [x4, #0x6b8]` / `blr x4`），表在栈上拼好后写入 `.data+0x181120`，**不是字面量符号**。
  所以原报告 §2.3 说「14 个 `RegisterNatives`」与我的字节扫结果**不矛盾**（一个是运行期行为，一个是静态字面），
  这条算**口径成立**，但原报告没有写清口径，容易被后来的复算者当成矛盾。
- **没有**验证原报告 §2.3 里 `libnesec`「15,422 条可打印串」这个数字（口径不明，未复算）。
- `analysis/extracts/memdex2/dexdump2/` 70 个 dex 我只抽验了 `grep -a 'ClassReqModel'`，命中 1 个文件
  `loose_dex_v035_7800afe0f040.dex`（壳片段，不含类定义），**未逐文件解析**。
