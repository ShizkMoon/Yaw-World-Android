# `uploadData` 的 JSON 键：native 侧复查（2026-10-30）

对象：`com.zjwh.android_wh_physicalfitness` 7.3.93（versionCode 407）。
任务：从 `.so` 里挖出 `ChooseCourseActivity.uploadData` 拼出的 body 键名。
方法：**纯静态**。`nm -D` / `readelf -d/-R/S/W` / 字节级 grep / 自写 DEX 结构解析器 /
Unicorn 跑 `.init_array`。未碰设备、未发请求、未做写操作、未改动 `docs/26` 与 `client/`。

结论先行：**键名集合可以定到 `{cid, mid}`（cid 在前）**，但**不是**在 `.so` 里找到的 ——
是在 dex 里找到的，并且顺带推翻了 `docs/26 §0` 与本文件同目录旧稿的三处负证据。
`.so` 侧给出的是**为什么静态拿不到**的确定答案（壳的字符串表整体加密）。

---

## 0. 结论表：`choose/class` 的 body

| # | 键 | 类型 | 取值来源 | 等级 | 依据 |
| --- | --- | --- | --- | --- | --- |
| 1 | `cid` | int | `ClassResModel.getCid()`（`ChooseCourseActivity` 点击项） | **confirmed（键名）** / likely（顺序 1） | `business-entity.dex` 中 `ClassReqModel` 的实例字段按 DEX 顺序为 `cid` → `mid`（见 §3.1）；`business-entity.dex` 字符串池含裸 `"cid"`（idx 33397，`...\0cid\0...`） |
| 2 | `mid` | int | `teacherResModel.getMid()`（上一页选中的老师，`ChooseCourseActivity.java:150`） | **confirmed（键名）** / likely（顺序 2） | 同上；`ClassReqModel` 字段 `mid:I` |

**「按这个键名拼 `{"cid":…,"mid":…}` 是否还要别的字段」**

- **从 dex 侧能看到的全部信息：不需要。** `ClassReqModel` 只有这两个实例字段（§3.1 权威 dump）。
- `sid` / `uid` / `type` **没有任何证据**进入这个 body。注意 `sid` 的语义是学期 id（`recordssummary` 实测 9617），
  与选课无关（`docs/26` 已确认），不应塞进来。
- 但 `uploadData` 是 native，**native 里是否额外手拼字段无法用静态方法排除** → 整体仍留 `unconfirmed`，
  只差一次明文抓包即可终结（§6.2）。
- 另外：这个 body 在 `CommonEncryptionInterceptor` 里会被**整体加密**再发出（`encryptBody=true`），
  所以「拼明文 JSON」之后还要过 `encryptStringToServer`，抓包看不到明文键名（`docs/26 §1.3`）。

等级说明沿用 `docs/16`：`confirmed` = 代码/数据结构直接证明；`likely` = 多条间接证据一致；
`unconfirmed` = 静态不可判。

---

## 1. 先纠正三处既有负证据

这三条会直接影响 `docs/26 §0` 的结论，请 owner 以本文件为准修订（本文件不改 `docs/26`）。

### 1.1 「56,313 条字符串里没有 `mid`」——工具假阴性

旧结论来自 `strings`，而 `strings` **默认最小长度 4**，`mid` / `cid` 都是 3 字符，**必然被过滤**。
改用 DEX 结构直接读字符串池（`string_ids` → MUTF-8），结果：

```text
analysis/dump/business.dex          56313 strings   mid:(无)  cid=30625  sid=51432  uid=53610  type=53588
analysis/dump/business-entity.dex   62335 strings   mid=48745 cid=33397 className=33453 teacherName=57605
```

- `business.dex` 里确实**没有** `mid` —— 但这不是「键名不存在」的证据，而恰好是**键名由反射得来**的证据（§3.2）。
- `business-entity.dex` 里 `mid`、`cid` 都在，且都是裸字符串（`\0cid\0`、`\0mid\0`），
  来源是 `ClassReqModel` / `ChooseCourseEvt` 的**字段名表**。

复现：

```sh
python3 -I /tmp/swsd/pool.py analysis/dump/business-entity.dex mid,cid,uid,sid
```

### 1.2 「`ClassReqModel` 在 business.dex 里是死类型」——不成立

`docs/26:461-465` 与同目录旧稿 §5.1 说「没有任何 proto / method_ids 引用它」。
实测（`method_ids` 表第 5025 项）：

```text
type_idx 1694  Lcom/zjwh/android_wh_physicalfitness/entity/request/ClassReqModel;
METHOD(owner)  ClassReqModel.<init> (II)V        ← 在 business.dex 的 method_ids 里真实存在
proto referencing ClassReqModel as param/return : 无
field_ids 引用（business.dex 内）                : 无
```

即 **`business.dex` 里确实有人构造过 `ClassReqModel(int,int)`** —— 否则这个 method_id 不会被写进本 dex。
但继续追指令时得到的是干净的负结果：

| 扫描方式 | 对 `ClassReqModel` | 对照：对 `ClassResModel.getCid()`（已知存在调用） |
| --- | --- | --- |
| `code_item` 全量扫 `invoke-*`（op 0x6e–0x72 / 0x74–0x78） | 0 处 | 1 处（code_off `0x20c558`） |
| 裸字节扫 `invoke-direct + method_idx`（`70 A1 13`，method 5025 = 0x13A1） | 0 处 | — |
| 裸字节扫 `new-instance`（`22 <type_lo> <type_hi>` = `22 9e 06`） | 0 处 | — |
| 裸字节扫 `const-class` / `new-array` 同 type_idx | 0 处 | — |

**解释**：`ChooseCourseActivity.uploadData` 是 `ACC_NATIVE`，它的调用点是 `access$uploadData`，
而后者的字节码只有一个 `invoke-direct ChooseCourseActivity.uploadData`（`code_off 0x20c680`，
4 条指令，见 §4）。也就是说 —— **构造 `ClassReqModel` 的代码从未存在于 dex 字节码里**，
它正是被搬进 native 的那部分。残留的 method_id 是 AOT/编译期符号，不是漏网的方法体。

补充口径（对全 dex 的方法体完整性做了量化，排除「方法体被抽空」这个假设）：

```text
business.dex         total=47111  code=42731  native=2391  abstract=1989  无方法体且非native非abstract = 0
business-entity.dex  total=52416  code=49618  native=348   abstract=2450   同上 = 0
```

→ **不存在 dex 级「方法体抽取」**；2,391 个 native 分散在 **317 个类**里，是真正的 `native` 声明。

### 1.3 `uploadData` 本身的复核（未变）

`class_def#1762`、`class_data_off=0x82eadf`：

```text
direct   acc=0x112 code_off=0     uploadData        ← ACC_NATIVE | ACC_PRIVATE, 无 code_item
direct   acc=0x1019 code_off=0x20c680  access$uploadData   ← 4 条指令，纯转发
```

`access$uploadData` 反汇编（`0x20c680`）：

```text
0000: invoke-direct  Lcom/.../ChooseCourseActivity;.uploadData  v2
0001: return-wide   (misparsed tail)
0002: return-void
```

→ 没有任何字节码参与构造请求体，`ClassResModel` 的三个字段（`cid`/`className`/`myClass`/`studentCount`/`maxStudent`）
只有 `cid` 在 native 之外被用（做题成功后的 `ChooseCourseEvt`）。`mid` 来自 `teacherResModel` 字段，
连 Java 侧都没有读取点（getter 调用也在 native 里）。

---

## 2. native 侧：扫了什么、没找到什么

### 2.1 覆盖范围

`analysis/libs/arm64-v8a/*.so` 共 **54** 个（APK 里 arm64 全部 `lib/*.so`；`apk/base.apk` 只有
`classes.dex` 一个 dex 条目，业务类由壳在运行期解密后 dump 出来的就是 `analysis/dump/*.dex`）。

### 2.2 字节级 grep（绕开 `strings` 的 minlen，直接按字节匹配）

```text
patterns: mid\0  cid\0  "mid"  "cid"  \"mid\"  uploadData  ClassReqModel  ChooseCourseEvt  {"cid  {"mid
```

命中全部落在第三方 SDK 的内部标识符上，**没有任何一处 JSON 模板或业务类名**：

| 文件 | 命中 |
| --- | --- |
| `libAMapSDK_NAVI_v10_0_700.so` | `mid\0`×4, `cid\0`×2, `"mid"`×4（高德导航内部字段） |
| `libflutter.so` | `mid\0`, `cid\0` 各 1 |
| `libijkffmpeg.so` / `librxffmpeg-core.so` / `libxmediaplayerv8.so` / `libttmplayer_lite.so` / `librtmp-jni.so` | `cid\0`（多媒体 codec id） |
| `libsqlcipher.so` / `libneonui_shared.so` / `librxffmpeg-invoke.so` | 同上 |

`ChooseCourse` / `uploadData` / `zjwh` **在 54 个 .so 里零命中**（`libswsport.so` 有 `zjwh`，
但它是 `com_zjwh_sw_sport_SportJniUtils_*` 的 6 个导出，与本类无关）。

### 2.3 逐个库的定向排查

| 库 | 检查 | 结果 |
| --- | --- | --- |
| `libswsport.so` (637,568 B) | `nm -D --defined-only`；`JNI_OnLoad`/`RegisterNatives` 字符串 | 216 个动态符号，只有 6 个 `Java_com_zjwh_sw_sport_SportJniUtils_*`；**无 `JNI_OnLoad`、无 `RegisterNatives`** → 不可能注册 `ChooseCourseActivity` 的方法。与 `docs/21 §1.1` 一致 |
| `libnesec.so` (1,846,096 B) | 符号表、字符串、`.dynstr`、`init_array` | 有 `JNI_OnLoad` 字符串；**`.dynstr` 整段是密文**（见 §2.4）；6,522 个动态符号名不可读；15,422 条可打印串里 `mid`/`cid`/`class`/`Class`/`json`/`JSON`/`choose`/`upload` **全部 0 命中** |
| `libnetseckit-4.2.4.so` | 同上 | 14 个 `RegisterNatives`（`docs/21 §2.3` 已列出），全部属于 `SecruityInfo`/NetSecKit 自身，无业务类 |
| `libijiami_1011.so` (156,960 B) | 字符串、导出 | 2 个 `JNI_OnLoad` 字符串，无 `zjwh`/`ChooseCourse`；该库是**死代码**（`docs/20 §7.3`：业务侧只 `System.loadLibrary`，无实际调用） |
| `libzxprotect.so` (538,680 B) | 导出 | 89 个 `Java_com_zx_a_I8b7_*`（中国移动第三方认证 SDK），无 `zjwh` 业务类 |

### 2.4 为什么在 native 里必然找不到：`libnesec` 的字符串表整体加密

这是本轮最硬的一条负证据，它是**结构性**的，不是「扫得不够」：

1. `libnesec.so` 是 **4 个 PT_LOAD**（另有 2 个非标准段类型 `0x646AB0F0`/`0x646AB0F1`），
   且 `ph2` 的 `p_offset(0x149b18) ≠ p_vaddr(0x161b18)`。
   这意味着 **file offset ≠ vaddr**，按 `offsetshoot = 0x180000` 平移。
2. 按正确映射取 `.dynstr`（`DT_STRTAB` vaddr `0x179d90` → file `0x161d90`，`DT_STRSZ=331800`）
   得到的是 `42 7c 6e 35 3a 42 6e 30 2f 4d 50 3a ...` —— 一个 **base64 字符集上的密文**
   （单字节 XOR 全部试过，最高可打印率 2776/4096，不成立）。
3. 但 `readelf -s` 能正常打印 `strcpy` / `popen` / `memmove` / `getenv` 这些导入名，
   且这些名字**不在上面那段密文区的头部**（`strcpy` 在 `0x50e18`、`JNI_OnLoad` 在 `0x50e60`）——
   说明加载器在 `dlopen` 之后、`dlsym` 解析符号之前，把整段 `.dynstr` 在内存里解密了。
4. 三个构造函数由 `.init_array`（`0x161b18`，经 RELA `R_AARCH64_RELATIVE` 重定位）挂载：
   `0x14d464` / `0x14d508` / `0x14dbf4`。前两个形状完全一样：
   `mov x0,#0x94` / `mov x0,#0xa5` → `bl 0x1578d0`（`(a & 0xfff) * (b & 0xfff)` 的变体）
   → `bl 0x1578b0`（`mvn` 序列，等价于减常数）→ 把结果当指针用。
   `x1` 是 **0x94 / 0xa5** 这样的**小立即数**，不是地址 —— 即「取表的第 N 项」，
   键/长度都来自编译器折叠后的常数。
5. 用 Unicorn 跑这三个构造函数：`0x14d464`、`0x14d508` 立刻 `UC_ERR_EXCEPTION`，
   `0x14dbf4` `UC_ERR_READ_UNMAPPED`（缺运行时环境，不是可复现的解密路径）。

**推论（unconfirmed，但只有这一种解释能同时满足全部事实）：**

- 2,391 个 native 方法、317 个类，**没有任何 .so 导出它们**（54 个库全扫过）；
- `libnesec.so` 在 `attachBaseContext` 里被加载，且它的字符串/符号表整体加密；
- 因此「业务方法的 native 实现」最可能是**易盾 NIS 的统一分派器**：由壳在运行期用
  `RegisterNatives` 把全部 `ACC_NATIVE` 方法指向壳内的解释器，方法体以加密字节码形式存在，
  **不存在可字符串化的 Java 方法名 → 实现地址的映射**。

这一点本轮**未能实证**（根因：没有运行期内存映像，见 §5）。它对本次任务的直接影响是：
**「键名一定在某个 .so 的 rodata 里」这个前提在本题上不成立**，键名不在任何 .so 的明文里。

---

## 3. 键名是怎么定下来的

### 3.1 权威字段序（DEX `field_ids` + `class_data`，不是 jadx 的行序）

```sh
python3 -I /tmp/swsd/fields.py analysis/dump/business-entity.dex \
  'Lcom/zjwh/android_wh_physicalfitness/entity/request/ClassReqModel;'
```

```text
instance fields (dex order = reflection order):
   cid  : I
   mid  : I
```

（`ChooseCourseEvt` 作对照：`cid, className, mid, teacherName` —— 多了两个 UI 用字段，
说明这两个 data class 的字段序就是作者书写序，不是编译器重排。）

### 3.2 为什么「字段名 = JSON 键名」

- `ClassReqModel` 是 `@Metadata` data class，**无 `@SerializedName`**（全仓库 `SerializedName` 只出现在
  第三方广告 SDK 的模型上，`com/yfanads/...`）。
- 全仓库**没有** `registerTypeAdapterFactory` / `addSerializationExclusionStrategy` /
  `excludeFieldsWithModifiers` / `setFieldNamingPolicy` 生效于业务 request 包
  （唯一相关配置是 `core/o0O0O00.java:52` 的 `serializeNulls()`，与该模型无关：两个字段都是 `int` 无 null）。
- **旁证**：同机制在相邻端点上是可读的 —— `CommonApiManager$getStudentList$1.invokeSuspend`
  手写构造 `HashMap` 键 `"cid"`（`invokeSuspend:45`），`CommonApiManager$uploadStudentClass$1`
  则是**接收一个现成的 `String body`**（`this.$body` → `RequestBody.create(body, "application/json")`），
  说明「拼 body」这一步被完全搬进了 native，和 `uploadData` 的形态吻合。
- **反证成立**：如果审计人员去找 `"mid"` 的 `const-string`，`business.dex` 里找不到任何一条 ——
  因为 Gson 反射用的是**字段名表**（在 `business-entity.dex` 里，且没有引号包裹），
  不是 `"mid"` 字面量。旧结论正是被这一点误导。

### 3.3 关于顺序

- 字段声明序 `cid, mid`：**confirmed**（§3.1）。
- Gson 输出键序 = 声明序：**likely**（Gson 默认反射按 `getDeclaredFields()` 的 JVM 序，HotSpot 与
  DEX 的字段声明序一致；但这依赖 Gson 版本 + 是否走 linked tree 而非直接反射，本轮未做运行期验证）。
- **本报告不主张顺序**。对服务端而言 JSON 对象键无序，顺序只在「做签名/复算 hash」时才重要 ——
  而 `choose/class` 的签名是 `headerSign` 头，**不动 body 键序**（`docs/26 §1.3`），所以顺序不影响实现。

---

## 4. 交付给 `client/` 的实现口径（供 owner 参考，本文件不改 `client/`）

```text
POST /api/v67/student/choose/class
Body(明文): {"cid": <ClassResModel.cid>, "mid": <TeacherResModel.mid>}
```

- 键名 `cid` / `mid`：**confirmed**（dex 字段表 + 无任何重命名机制）。
- 「只有这两个键」：**likely**（模型中只有两个字段；native 是否追加字段 unconfirmed）。
- `sid` / `uid` / `type`：**不应添加**。`cancel/class` 无 body 也能退课，说明服务端按 token 认人。
- 发送前还需 `headerSign`（`docs/15`）+ 整包加密（`encryptBody=true`），否则路由 401（`docs/16 §4.2/§4.3`）。

---

## 5. 仍然确定不了的 & 需要什么

| # | 缺什么 | 卡在哪 | 最短动态方案 |
| --- | --- | --- | --- |
| 1 | native 是否追加 `uid`/`sid`/`type` | `uploadData` 无字节码；实现疑似在壳分派器里，无明文符号 | 抓一次 `choose/class` 的**明文** body（`CommonEncryptionInterceptor` 里有 `Log.d("----->>>加密前body " + raw)` 现成的埋点，`docs/26 §10` 已写明） |
| 2 | 键序是否 `cid` 先 | 依赖 Gson 反射顺序 | 同上，一次抓包即得 |
| 3 | 壳分派器是否真的接管 2,391 个 native | 无运行期内存映像；`libnesec` 的 `.dynstr`/构造函数在 Unicorn 下不可复现 | 真机 `frida -U -f com.zjwh... -l hook_registernatives.js`，打印 class/method/address；再看 `ChooseCourseActivity.uploadData` 落到的地址属于哪个 module |
| 4 | 壳解密后的 `.dynstr` 明文 | 同上（`UC_ERR_EXCEPTION`） | 真机读 `/proc/<pid>/maps` 找到 `libnesec.so` 基址后 dump 对应段 |

第 1、2 条**只需要一次抓包**，且不需要 root（应用自身 `Log.d` 就会打印）。第 3、4 条需要真机，成本高且对本任务的键名没有增量价值。

---

## 6. 复现命令

```sh
# 6.1 DEX 字符串池（绕开 strings 的 minlen=4）
python3 -I /tmp/swsd/pool.py analysis/dump/business.dex mid,cid,uid,sid
python3 -I /tmp/swsd/pool.py analysis/dump/business-entity.dex mid,cid,className,teacherName

# 6.2 字段序 / class_data / 方法体统计
python3 -I /tmp/swsd/fields.py    analysis/dump/business-entity.dex 'Lcom/zjwh/android_wh_physicalfitness/entity/request/ClassReqModel;'
python3 -I /tmp/swsd/classinfo.py analysis/dump/business.dex 'Lcom/zjwh/android_wh_physicalfitness/mvi/me/ChooseCourseActivity;'
python3 -I /tmp/swsd/stat2.py     analysis/dump/business.dex

# 6.3 类型引用（proto / field / method / 指令）
python3 -I /tmp/swsd/typerefs.py  analysis/dump/business.dex 'Lcom/zjwh/android_wh_physicalfitness/entity/request/ClassReqModel;'

# 6.4 字节级扫 .so
python3 -I /tmp/swsd/bytescan.py 'analysis/libs/arm64-v8a/*.so'

# 6.5 libnesec 的 .init_array 与 .dynstr
python3 -I -c "…"   # 见 §2.4：DT_RELA 解析 + init_array 三个构造 0x14d464/0x14d508/0x14dbf4
analysis/native/work/venv/bin/python -I /tmp/swsd/nesec/emu_init.py \
  analysis/libs/arm64-v8a/libnesec.so 0x14d464 0x14d508 0x14dbf4
```

（`/tmp/swsd/*.py` 是本轮临时脚本，逻辑已在此报告里写全，可直接照 §6 重建。）

---

## 7. 扫过的文件与段（负结论的边界）

| 类别 | 清单 | 扫描内容 |
| --- | --- | --- |
| arm64 .so | `analysis/libs/arm64-v8a/` 全部 **54** 个 | 字节级 grep；`nm -D`；`JNI_OnLoad`/`RegisterNatives` 字符串；`readelf -d/-R/-S` |
| 其它 ABI | `analysis/recon/zip-list.txt` 里 armeabi-v7a / armeabi 的 `.so` 名（`libcocklogic-1.1.3.so` 等） | 仅列名，未解包分析（本机只解出了 arm64） |
| dex | `analysis/dump/*.dex`（business / business-entity / classes / netease-sdk） | 字符串池、type_ids、proto_ids、field_ids、method_ids、class_data、code_item 指令 |
| dex（内存 dump） | `analysis/extracts/memdex2/dexdump2/*.dex`（70 个）、`analysis/dump/emu-dex/*.dex` | 全部尝试解析找 `ChooseCourseActivity` → **0 命中**（这批 dump 是壳自己的 dex 片段，不含业务类） |
| 运行期内存 | `analysis/dump/qemu-2026-10-29/`（12G：分区镜像 + userdata） | **没有内存快照**，无从还原 `libnesec` 解密后的字符串 |
| jadx 产物 | `analysis/jadx-*/sources/`（business / entity / netease） | `ClassReqModel` / `ChooseCourseEvt` / `uploadStudentClass` / `getStudentList` / Gson 配置 |
| 额外重跑 | `jadx -d /tmp/swsd/jadx --no-res analysis/dump/business.dex`（2,870 类） | 交叉验证 method_id 残留不是 jadx 漏读 → jadx 同样看不到调用点 |

---

## 8. 与既有文档的关系

| 文档 | 需要改的地方 |
| --- | --- |
| `docs/26 §0` 第 2 行「body 的字段名 → unconfirmed」 | 改为 **键名 confirmed / 集合与顺序 likely**，指向本文件 §0、§3 |
| `docs/26:461-465`「`ClassReqModel` 是死类型，没有 method_ids 引用」 | **错误**：`method_ids[5025]` 就是 `ClassReqModel.<init>(II)V`；正确表述是「有构造器引用，但**无任何指令级调用**」（§1.2） |
| 旧稿「56,313 条字符串里没有 `mid`」 | 假阴性（`strings` minlen=4）；`business.dex` 确实没有，`business-entity.dex` 有（§1.1） |
| `docs/21` | 不需要改；本文件补充了 `libnesec.so` 的 `.dynstr` 加密与 5 段 PT_LOAD 映射（§2.4） |
| `client/README.md:177`「字段名仍需抓包确认」 | 可降级为「键名已确认，仅剩『是否附带额外字段』需抓包」 |
