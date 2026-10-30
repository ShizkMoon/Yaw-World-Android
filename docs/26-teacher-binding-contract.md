# 26 · 选老师 / 绑班级 两条写接口的完整契约

> 对象：`com.zjwh.android_wh_physicalfitness` 7.3.93（versionCode 407）。
> 范围：`POST api/v67/student/choose/class`（选课）、`POST api/v43/student/cancel/class`（退课），
> 以及它们读的 `GET api/v69/student/get/class`、UI 流程、本地状态、与后续请求的关系。
> 方法：**纯静态**（`analysis/jadx-business/`、`analysis/jadx-entity/`、`analysis/apktool/`、
> `analysis/dump/business.dex` 的 DEX 结构与字符串池）。
> 证据：`analysis/findings/2026-10-30-teacher-binding.md`（文件:行、代码片段、负证据）。
>
> 本轮**未碰设备、未发任何请求、未做写操作、未 git commit**；
> 未改动 `client/`、`docs/16`、`docs/21`、`docs/24`、`docs/25`。
>
> **2026-10-30 晚补（实测，推翻上面的 `likely`）**：`POST {"cid":1256965,"mid":6117}` 在真实账号上返回
> `{"error":10000,"message":"成功","data":null}`，随后 `student/get/class` 回读该老师 `myTeacher: true`、
> 该班 `myClass: true`。**键名 `{cid, mid}` 已从 `likely` 升为 confirmed**，键序不影响服务端解析
> （`{"mid":…,"cid":…}` 也成功；两种顺序见 `ChooseClassContract`）。证据与复现见
> `analysis/findings/2026-10-30-teacher-bind-live.md`。下一节的 `likely` 评级保留为当时的静态结论。

---

## 0. 先看结论

| 项 | 结论 | 等级 |
| --- | --- | --- |
| `choose/class` 的方法/路径/参数形态 | `@POST` + 唯一参数 `@Body RequestBody`，`Content-Type: application/json;charset=utf-8` | **confirmed** |
| `choose/class` body 的**键名** | **已实测确认（2026-10-30）：`{cid, mid}`**。下面是当时的静态推断记录：**最佳假设 `{cid, mid}`**，来自 `ClassReqModel` 的两个实例字段（无 `@SerializedName`、无 Gson 命名策略、54 个 `.so` 明文里无其它候选键）。拼 body 的 `ChooseCourseActivity.uploadData` 是 native 空桩，**没有任何一条证据把 `ClassReqModel` 和 `uploadData` 连起来**（该类在 entity dex 里无外部构造点） | **likely**（不可当契约，见 §0.1 与 `analysis/findings/2026-10-30-uploaddata-native-verify.md` §6） |
| `choose/class` 是否带 body 内 `sign` | 不通过 Retrofit 层带；签名是 `headerSign` 头，由 OkHttp 拦截器加 | **confirmed**（无 body 内 sign 是 likely） |
| `choose/class` body 的**键序** | **无证据**。DEX 字段声明序是 `cid → mid`，但 `ClassReqModel.<init>(I,I)V` 的实参序是 **`mid` 先**（`this.mid=p1; this.cid=p2`），两种顺序都无法排除；JSON 对象键无序，只在做签名复算时才重要，而该接口的签名在 `headerSign` 头、不动 body | **unknown** |
| `choose/class` body 是否加密 | 会被 `SecretUtils.encryptStringToServer` 整体加密后发送（`encryptBody=true`） | **confirmed**（代码路径）／实际是否触发取决于 `NativeNetworkEncipherPolicy.isEncipherEnabled()` |
| `cancel/class` 的方法/路径/参数 | `@POST`，**无参数、无 `@Body`、无 `@Query`** | **confirmed** |
| `cancel/class` 服务端是否仍要 body | 客户端不发；服务端是否要求未知 | **unconfirmed** |
| 是「先选老师 → 再选该老师的班 → 提交」还是「直接选班」 | **前者**：`ChooseTeacherActivity` → `ChooseCourseActivity`，两级页面 | **likely**（见 §3） |
| 有没有二次确认 | **有**，两个动作都有确认弹窗 | **confirmed** |
| 绑定后本地存什么 | 本地**没有**可证实的持久化写入；`UserInfo.classId/gradeClass` 属于注册/资料流程，实测值与 v69 的 `cid` 不同域 | **unconfirmed** |
| `TeaClassResModel` 结构 | **只有** `teacherResModels[]`，**没有**顶层 `classResModels[]`；班级在 `TeacherResModel.classResModels[]` | **confirmed**（修正任务描述/旧文档） |
| `mid` / `cid` 谁是老师、谁是班 | `mid`=老师 id，`cid`=班级 id；`myTeacher` / `myClass` 是「当前绑定」标记 | **confirmed** |
| `recordssummary` 的 `sid` 是否是绑定 id | **不是**，`sid` 是学期 id（实测 9617），与绑定无关 | **confirmed** |
| `UserInfo.username` 语义 | 登录账号；本账号上是 5 位学号，但契约上是「账号名」，可为手机号 | **confirmed**（`user/info` 实测） |
| `studentNo` / 学号在哪个接口 | 没有独立字段；学号语义由 `user/info.campusId` 承载（注册时叫 `campusid`） | **confirmed**（实测 + 注册请求体） |

**一句话：** 两条接口的**调用形态**已经钉死，`choose/class` 的**键名**被加固器抽成 native 后静态只能推成
`{cid, mid}`（`likely`），**不能当契约用**；任何写 `{"cid":…,"mid":…}` 的实现都必须先动态验证。

### 0.1 为什么静态到此为止

1. **native 抽空**：拼 body 的 `ChooseCourseActivity.uploadData` 是 `ACC_NATIVE`（`code_off=0`），
   整个类是"部分 native"；`business.dex` 47,111 个方法里 2,391 个 native，无方法体且非 native/abstract 的为 0。
2. **无外部构造点**：`ClassReqModel` 在 `business-entity.dex` 里只有自引用（`<init>`/`equals` 内部），
   `business.dex` 里只残留一个 `method_ids[5025]`，**没有任何指令级调用**（`method_ids` 里 40.2% 的方法都无人调用）。
   所以"native 里 `new ClassReqModel(...)` 再交给 Gson"只是自洽假设，**没有正向证据**。
3. **键序不可证**：构造器实参序（`mid, cid`）与字段声明序（`cid, mid`）相反，Gson 输出键序依赖反射实现；
   静态无法区分，且对实现无影响（签名不在 body）。

**唯一低成本出口**：一次明文抓包。App 自带 `CommonEncryptionInterceptor` 里的
`Log.d("----->>>加密前body " + raw)`，**不需要 root**，`adb logcat -s` 挂在一次真实选课前后的日志上即可一次
同时解决「键名集合 + 键序 + 是否带额外字段」。

> 校验依据：`analysis/findings/2026-10-30-uploaddata-native.md`（原稿，§0 标 `confirmed` 偏高）
> 与 `analysis/findings/2026-10-30-uploaddata-native-verify.md`（独立校验，**以此为准**：5 条论据成立，
> 但整体降为 `likely`；构造器实参序实为 `this.mid=p1; this.cid=p2`；§6.3 列出原稿需改之处）。

---

## 1. 端点定义（Retrofit 层）

### 1.1 `POST api/v67/student/choose/class`

```java
// analysis/jadx-business/sources/.../net/CommonServer.java:801-802
@POST("api/v67/student/choose/class")
@Nullable
Object uploadStudentClass(@Body @NotNull RequestBody requestBody,
                          @NotNull kotlin.coroutines.OooO0OO<? super BasicBean<String>> oooO0OO);
```

| 项 | 值 |
| --- | --- |
| 方法 / 路径 | `POST /api/v67/student/choose/class` |
| base | `https://run.gxapp.iydsj.com`（`CommonServerManager`） |
| 路径参数 | 无 |
| Query | 无 |
| Body | 唯一一个 `RequestBody`，调用点固定用 `MediaType.get("application/json;charset=utf-8")` |
| 响应模型 | `BasicBean<String>`（`data` 是字符串） |
| `@ApiCrypto` | **未声明**（全文件只有 414、589 两行有，不是这两条） |
| Retrofit 层附加头 | 无（`@Header` / `@Headers` 都没有） |

### 1.2 `POST api/v43/student/cancel/class`

```java
// CommonServer.java:185-186
@POST("api/v43/student/cancel/class")
@Nullable
Object cancelChooseTeacher(@NotNull kotlin.coroutines.OooO0OO<? super BasicBean<String>> oooO0OO);
```

| 项 | 值 |
| --- | --- |
| 方法 / 路径 | `POST /api/v43/student/cancel/class` |
| 参数 | **无**：没有 `@Body`、没有 `@Query`、没有 `@Path`、没有 `@Header` |
| Body | 客户端侧**不发**（OkHttp 的 POST 会带 `Content-Length: 0` 的空 body） |
| 响应模型 | `BasicBean<String>` |
| `@ApiCrypto` | 未声明 |

调用点也没有构造任何字符串：

```java
// CommonApiManager$cancelChooseTeacher$1.java:36-38
CommonServer commonServer = CommonServerManager.INSTANCE.getCommonServer();
this.label = 1;
obj = commonServer.cancelChooseTeacher(this);   // 没有 body 参数可传
```

> 语义推断：服务端按 token 认人，撤销「当前学生」的选课。**服务端是否也接受/要求 body 未知**（unconfirmed）。

### 1.3 传输层：签名与加密

两条接口都在同一条 OkHttp 链上（`net/OooO0o.java:21-26`）：

```
超时/错误映射 → 公共头 → [if NativeNetworkEncipherPolicy.isEncipherEnabled()] CommonEncryptionInterceptor
```

`CommonEncryptionInterceptor.intercept()`（`net/CommonEncryptionInterceptor.java`）做三件事：

1. 把**请求头**序列化成 JSON → `encryptStringToServer`（`encryptHeaderSign=true` 时）→ `addHeader("headerSign", …)`；
2. 若 body 的 `Content-Type` 是 `application/json`，把**整个 body 字符串**再加密一次（`OooO0o(str, policy)`，`policy.OooO0O0()`=`encryptBody` 为真时调 `encryptStringToServer`）；
3. 响应按 `decryptResponse` 解密。

策略来自 `@ApiCrypto`，没有注解时走 URL 兜底（`net/OooO00o.java` 的 `OooO0O0(String url)`）：
遍历 `NORMAL_URL` 白名单时 `z` 被循环重置，**循环结束后恒为 `false`**，
所以未注解的 URL（包括这两条）实际拿到 `encryptBody=true, decryptResponse=true, encryptHeaderSign=true`。
`choose/class`、`cancel/class` 都不在 `NORMAL_URL` 里（`CommonServerManager.NORMAL_URL` 只有 datacollection / geetest / ocr / 支付宝等）。

**因此：**

- 客户端如果自己实现，必须复刻 `headerSign`（见 `docs/15`），否则连路由都进不去（实测裸请求 401，见 `docs/16` §4.2/§4.3）；
- body 是**加密后的信封字符串**，不是明文 JSON，抓包看到的也不是字段名；
- **没有** body 内的 `sign` 字段参与签名。

---

## 2. 发起链路（从点击到网络）

### 2.1 选课

```
ChooseCourseAdapter 的「选择」按钮
  └─ ChooseCourseActivity（item 点击，逻辑在 native initRecyclerView 里）
       └─ 弹确认框（BaseDialog）
            └─ OooO00o.onConfirm(BaseDialog)        ChooseCourseActivity.java:72-78
                 └─ ChooseCourseActivity.uploadData(ClassResModel)   :180  ← native，无方法体
                      └─ CommonApiManager.o000o0O0(String body, listener)   CommonApiManager.java:673
                           └─ CommonApiManager$uploadStudentClass$1
                                └─ RequestBody.create(body, "application/json;charset=utf-8")  :42
                                     └─ CommonServer.uploadStudentClass(requestBody, cont)     :44
```

`uploadData` 是唯一把 `ClassResModel` 变成字符串的地方，也正是 body 字段名的唯一来源：

```java
// ChooseCourseActivity.java:179-180
/* JADX INFO: Access modifiers changed from: private */
public final native void uploadData(ClassResModel classResModel);
```

成功回调（**confirmed**，这段有字节码）：

```java
// ChooseCourseActivity.java:118-137
public void onSuccess(String str) {
    o00O0O0.OooO00o.OooO0OO("选课成功！");              // toast
    if (ChooseCourseActivity.this.isFinishing()) return;
    int cid = this.OooO0O0.getCid();                    // 提交的那个 ClassResModel
    String className = this.OooO0O0.getClassName();
    int mid = ChooseCourseActivity.this.teacherResModel.getMid();   // 上一页选中的老师
    String teacherName = ChooseCourseActivity.this.teacherResModel.getTeacherName();
    o0o00o0oOooO0OO.OooOOOO(new ChooseCourseEvt(cid, className, mid, teacherName));  // EventBus 广播
    OooO.OooO00o.OooO00o().postValue(Boolean.TRUE);     // MutableLiveData 置 true
    OooO0O0.OooO00o.OooOOOO(ChooseTeacherActivity.class);   // 从返回栈里踢掉
    OooO0O0.OooO00o.OooOOOO(ChooseCourseActivity.class);
    ChooseCourseActivity.this.finish();
}
```

失败只做 `toast(str)`（`ChooseCourseActivity.java:139-145`），**没有**分支处理业务码。

### 2.2 退

两个同名 native 方法（两份独立实现，都是 `ACC_PRIVATE|ACC_FINAL|ACC_NATIVE` = `0x112`）：

| 类 | 方法 | 证据 | 能看到的唯一线索 |
| --- | --- | --- | --- |
| `ChooseTeacherActivity` | `private final native void cancelClass()` | `:152` | 同类里的成功监听器 `onSuccess(String)`（`:72-76`）会广播 `ChooseCourseEvt(-1, "", -1, "")` 并 `finish()`——**推测**这就是它的回调 |
| `MyCourseActivity` | `private final native void cancelClass()` | `:196` | 成功监听器 `onSuccess(String)`（`:70-72`）→ `getCourseList()` 重刷 v69 |

`MyCourseActivity` 的 UI 入口是确认弹窗：

```java
// MyCourseActivity.java:157-171
public static final class OooO0o implements o0000 {
    public void onConfirm(BaseDialog baseDialog) {
        MyCourseActivity.this.cancelClass();   // ← 退课
        o00Ooo.OooO0Oo(baseDialog);
        baseDialog.dismiss();
    }
    public void onCancel(BaseDialog baseDialog) { o00Ooo.OooO0Oo(baseDialog); baseDialog.dismiss(); }
}
```

`ChooseTeacherActivity.cancelClass()` 的触发点（点空行？点"取消"？）完全在 native 里，
只能确定它和 `onSuccess(String)` 监听器配套存在。**是否真的发 `cancel/class` 属 likely，非 confirmed。**
**能否从"有绑定"直接退、还是必须先进入某个页面，静态不可见。**

---

## 3. UI 流程（文字状态图）

### 3.1 入口

```
首页通知「course_selection」
  └─ HomeFragment.java:1794-1799 → MyCourseActivity.Companion.OooO0O0(Activity)   [native 启动器]
我的 tab → 我的课程 → 同上 MyCourseActivity
```

### 3.2 我的课程页（未绑定态 / 已绑定态）

布局 `activity_course.xml`：

- `clTeacherCourse` 卡片：`tvTeacher`（授课老师）、`tvCourse`（课程班级）、
  `ff_exit` 里两个控件：`ivArrow`（文本"去选课"，默认 visible）与 `iv_exit_class`（退出图标，默认 gone）；
- 卡片下方红字硬编码：`"注：选择后不可更改，请谨慎选择"`；
- 底部 `tvSelectCourseTimeRange1`（选课时间窗提示）。

```
             ┌──────────────────────┐
             │  myTeacher/myClass    │
             │  全 false？（未绑定） │
             └──────────┬───────────┘
                   是   │   否
        ┌───────────────┴───────────────┐
        ▼                               ▼
 「去选课」点击                       显示 tvTeacher/tvCourse + 「退出课程」图标
        │                               │
        ▼                               ▼
 ChooseTeacherActivity            showDialog() → OooO0o.onConfirm → cancelClass()
        │                               │
        ▼                               ▼
 ChooseCourseActivity              cancel/class（无 body）
        │                               │
        ▼                               └→ 成功：getCourseList() 重刷
 选择班级 → 确认弹窗 → choose/class
        │
        ▼
 成功：toast「选课成功！」+ ChooseCourseEvt(cid,className,mid,teacherName)
       + 结束 ChooseTeacherActivity/ChooseCourseActivity 两层
```

（`MyCourseActivity.initView(TeaClassResModel)` / `getCourseList()` 是 native，谁在什么条件下切
`ivArrow` / `iv_exit_class` 的可见性，静态不可见；`docs/24` 推论「`quitClass` 与退课相关」仍属推断。）

### 3.3 选老师页（`activity_choose_teacher.xml` / `ChooseTeacherActivity`）

- `TitleBar` = `choose_teacher`（"选择授课老师"），上方 `etSearch`（hint "请输入教师名字"），`rvTeacher` 列表，底部时间窗；
- 列表 item（`item_teacher.xml` + `ChooseTeacherAdapter.java`）：
  - 第一行 = `teacherName`；
  - 第二行 = `"教职工号 " + campusId`；
  - 右侧 `iv_choose` 的可见性 = `myTeacher`（`ChooseTeacherAdapter.java:50`）；
  - `mid < 0` 的行是**特殊空行**：字色变 hint 色、上下各多 8dp 边距（`:34-42`），搜索框为空时插到列表首（`ChooseTeacherActivity.java:115-117`，bean 由 native `addEmptyTeacherBean()` 造）。它的语义（"不选老师"还是"取消绑定"）见 §10 的 unconfirmed 第 9 条。
- 数据来源：`@Subscribe(sticky=true) getTeaClass(ChooseTeaClassEvent)`（`:160-161`，native 消费者），
  事件体是 `List<TeacherResModel> + hasChooseTeacher`（`ChooseTeaClassEvent.java`）。
  **全树没有找到 post 该事件的地方**（native），最可能是 `MyCourseActivity.initView(TeaClassResModel)` 里顺手 post
  （它拿到的正是 v69 响应）—— 属 **likely**，非 confirmed。

### 3.4 选班页（`activity_choose_course.xml` / `ChooseCourseActivity`）

- `TitleBar` = `choose_course`（"选择课程班级"），`mRecyclerView`，底部时间窗；
- item（`item_course.xml` + `ChooseCourseAdapter.java:32-96`）：
  - 文本 = `className + "(" + studentCount + (isMax ? ")" : "/" + maxStudent + ")")`；
  - 右侧 `tvChoose` 状态机：
    - `time == null` 时：`studentCount == maxStudent` → "已选满"（不可点），否则 "选择"；
    - `time != null` 时：`systemTime <= startTime` → "未开始"；`systemTime >= endTime` → "已结束"；
      容量满 → "已选满"；否则 "选择"。`maxStudent == -1` 单独一条分支（不限容量）。
- 实测 `maxStudent` 全为 `-1`、`start/end/systemTime` 全为 `null` → 真实环境下走
  「`time==null` + `isMax()`」这一路：**显示"名称(人数)"、按钮恒为可点"选择"**。
- 点「选择」→ 确认弹窗（`OooO00o.onConfirm`，`ChooseCourseActivity.java:72-78`）→ `uploadData(item)`。

### 3.5 二次确认（confirmed，两处）

| 动作 | 弹窗回调 | 证据 |
| --- | --- | --- |
| 选课 | `OooO00o.onConfirm` → `if (classResModel != null) uploadData(classResModel)` | `ChooseCourseActivity.java:57-78` |
| 退课 | `OooO0o.onConfirm` → `cancelClass()` + `dismiss()` | `MyCourseActivity.java:159-170` |

弹窗文案在 native（`showDialog()` / 点击装饰逻辑），文本未取到；布局里唯一的硬编码提示是
`"注：选择后不可更改，请谨慎选择"`。

---

## 4. 实体关系：`mid` 与 `cid`，谁是"可选班"谁是"我的班"

### 4.1 `GET api/v69/student/get/class` 的真实结构

```java
// CommonServer.java:658
@GET("api/v69/student/get/class")
Object getStudentClass(@NotNull kotlin.coroutines.OooO0OO<? super BasicBean<TeaClassResModel>> ...);
```

```java
// TeaClassResModel.java —— 注意：没有顶层 classResModels
Long startTime, endTime, systemTime;      // 选课时间窗（实测全 null）
String semesterName;                       // "2026-2027-1"
List<TeacherResModel> teacherResModels;    // 唯一的班级容器
int quitClass;                             // isQuit() == (quitClass == 1)
```

```java
// TeacherResModel.java
int mid;                       // 老师 id
String teacherName;
String campusId;               // 老师工号（string）
boolean myTeacher;             // 是否"我当前绑定的老师"
List<ClassResModel> classResModels;   // 该老师开设的班

// ClassResModel.java
int cid;                       // 班级 id
String className;
boolean myClass;               // 是否"我当前所在的班"
int studentCount;
int maxStudent;                // -1 = 不限
```

### 4.2 字段对应表

| 概念 | 字段 | 类型 | 观测值（2026-10-30 真实账号） | 说明 |
| --- | --- | --- | --- | --- |
| 老师主键 | `teacherResModels[].mid` | int | 36 个，范围 3909–45064 | 客户端 UI 用它判空行（`mid < 0`） |
| 老师姓名 | `.teacherName` | string | 已脱敏 | 选课成功后进 `ChooseCourseEvt.teacherName` |
| 老师工号 | `.campusId` | **string** | 如 `"11942"` | **不是**学生学号；实体字段类型就是 String |
| 我是否选了他 | `.myTeacher` | bool | 全 `false` | 只控制列表里的勾选图标 |
| 班级主键 | `.classResModels[].cid` | int | 255 个，范围 1256926–1296774 | 选课提交的对象 |
| 班名 | `.className` | string | 如 `"周三12节体适能8班中山"` | 进 `ChooseCourseEvt.className` |
| 我是否在这个班 | `.myClass` | bool | 全 `false` | 与 `myTeacher` 独立 |
| 已选人数 | `.studentCount` | int | 0–44 | 与 `maxStudent` 一起算"已选满" |
| 容量 | `.maxStudent` | int | **全 `-1`** | `-1` 走"不限"分支，UI 只显示人数 |
| 选课窗口 | `startTime/endTime/systemTime` | Long? | **全 `null`** | 为 null 时 UI 不看时间，只看容量 |
| 退课标记 | `quitClass` | int | `1` | `isQuit()`；语义未验证 |

**关键点：**

1. **`mid` 与 `cid` 不是同一个命名空间**：实测 `cid`（≈1.25M–1.30M）远大于 `mid`（≈4k–45k）；
   `user/info.classId = 377853` **既不在 `cid` 集合也不在 `mid` 集合**（见 §5.2）。
2. **班级列表挂在老师下面**：同一个 `cid` 不会跨老师出现，`TeacherResModel.classResModels` 是唯一的班列表。
3. 「可选的班」= 该老师 `classResModels[]` 里所有项（容量/时间允许的那些）；
   「我的班」= `myTeacher==true` 且其中 `myClass==true` 的那一项。实测两者全 false → 该账号**当前没有绑定**。
4. `myTeacher` 与 `myClass` 是**冗余标记**，客户端不要用 `cid`/`mid` 本地缓存去比对来推断绑定态——直接读这两个布尔。

---

## 5. 本地状态：绑定后存了什么

### 5.1 已知的本地模型

`UserInfo`（xUtils ORM，`@Table(name="user_info")`，`entity/database/UserInfo.java`）：

| 字段 | 行 | 实测值 |
| --- | --- | --- |
| `username` | 154-155 | 5 位数字字符串（学号形态） |
| `name` | 102 | 姓名 |
| `campusId` | 41-42 | `"2520505235"`（`user/info` 实测；注册请求里叫 `campusid`） |
| `classId` | 50-51 | `377853` |
| `gradeClass` | 77-78 | 班级名字符串 |
| `showClassEnum` | — | `true` |

### 5.2 这个 `classId` **不是**选课绑定

- 写入点只有资料/注册流程：`PersonalInfoViewModel.onClassChanged(classId, className)`（`:272-280`）
  → `userInfo.setClassId(...)` / `setGradeClass(...)` / `setShowClassEnum(true)`，触发者是
  `processIntent(OnClassChanged)`（`:658`，来源是被 native 化的 `OooO0OO` intent）；
  `ChangeMyDepartActivity.java:129` 还会在换院系时 `setClassId(-1)`。
- 数值域对不上：`377853` 不属于 v69 的 `cid` 集合，也不属于 `mid` 集合。
  即 `classId` 是**行政班级 id**（院系-年级-班级），与「体育课选课班级（cid）」是两套编号。
- 选课成功后 `ChooseCourseActivity` 只发了 `ChooseCourseEvt` 与一个 `MutableLiveData<Boolean>`，
  **没有任何 `UserInfo.setXxx` 调用**（`:118-137`）。

### 5.3 结论

| 问题 | 答案 | 等级 |
| --- | --- | --- |
| 绑定后是否写 `UserInfo.classId`？ | 无证据；数值域也不匹配，**大概率不写** | likely |
| 绑定后是否写 SharedPreferences？ | **找不到任何证据**（写点在 native） | unconfirmed |
| 绑定态的唯一可靠来源 | `GET v69/student/get/class` 的 `myTeacher` / `myClass` | confirmed |
| 内存态如何刷新 | `ChooseCourseEvt(cid, className, mid, teacherName)`（EventBus）+ `MutableLiveData` 置 true | confirmed |

`ChooseCourseEvt(-1, "", -1, "")` 是"取消/未选"的哨兵值（`ChooseTeacherActivity.java:73`），
`MyCourseActivity` 的 sticky 订阅者 `updateCourse` 会收到它（`:239-240`，native 实现）。

---

## 6. 与后续请求的关系

| 请求 | 带 `cid`/`mid`？ | 带 `sid`？ | 与绑定态的关系 |
| --- | --- | --- | --- |
| `GET v69/student/get/class` | 否 | 否 | **读取**绑定态（`myTeacher`/`myClass`） |
| `POST v67/student/choose/class` | **是（body）** | 无 | 写入绑定态 |
| `POST v43/student/cancel/class` | 否 | 否 | 清除绑定态 |
| `GET v18/teacher/get/class` | `@Query("sid")` | — | 教师端（本账号 `role=1` 学生，用不上） |
| `POST v43/teacher/get/student` | `{"cid": <int>}` | 无 | 教师端点名册；`cid` 是**教学班**，与选课 `cid` 是否同域未验证 |
| `POST v55/runnings/recordssummary/semester` | 否 | **`{"sid": 9617}`** | `sid` = **学期 id**（来自 `getPersonalSemesterInfo.sid`），**与绑定无关**、**不需要先绑定** |
| `GET v70390/user/info` | 否 | 否 | 返回 `classId`（行政班）、`campusId`（学号），与选课绑定无关 |

`recordssummary` 的 `sid` 已由 `docs/25` 与实测确认为学期 id：`sid=9617` 返回 `semesterDis=6168`，`sid=0` 返回全零对象。

---

## 7. 学号 / `studentNo` / `username`

| 问题 | 答案 | 证据 |
| --- | --- | --- |
| 有没有 `studentNo` 字段？ | **没有**。实体、`user/info` 响应里都没有 `studentNo`/`stuNo`/`studentId` | `UserInfo` 字段表；`user/info` 52 个 key |
| 学号在哪？ | `user/info.campusId`（string）。注册时叫 `campusid` | `campusId="2520505235"`；`BindAccountActivity.java:291` 组装 `{"unid","campusid","name","nickname"}` |
| `username` 是什么？ | **登录账号名**。本账号是 5 位数字（学号形态），但契约上是"账号"，可为手机号 | `user/info` 实测 `15***`；`docs/14` 登录用 `Authorization: Basic base64(username:password)` |
| `name` 是什么？ | 真实姓名 | 实测长度 3 |
| 老师工号是什么字段？ | `TeacherResModel.campusId`（string），UI 显示为"教职工号" | `ChooseTeacherAdapter.java:43-49` |
| 登录表单提示 | `hint_user_name = "学号/手机号"` | `strings.xml` |

即：`username` 在这个账号上**恰好**是学号，但**不能**把它当学号契约用；
`campusId` 才是"学号"这个语义的承载字段（同时它也是老师工号的字段名，看所在实体）。

---

## 8. 客户端要安全地做一次绑定验证，最少需要什么

目标：**在不误写真实教务状态的前提下，确认 `choose/class` 的 body 契约。**

### Phase A —— 只读，随时可做（0 风险）

1. 打通 `headerSign`（`docs/15`）与 body 加解密（`docs/13` 白盒 native），能成功调
   `GET v69/student/get/class`。
2. 从响应里取一个 `myTeacher==false`、`myClass==false` 的候选 `(mid, cid)`，记录
   `semesterName`、`startTime/endTime/systemTime`、`maxStudent`。
3. 用 `GET v70390/user/info` 记录 `classId/campusId/username`，**作为对照值**——
   这一步是为了证明"客户端的 `classId` ≠ 选课 `cid`"，不要拿它去提交。

### Phase B —— 拿到字段名的唯一静态替代：动态观测

静态证据已用尽（见 §9）。要拿到真实 body，只能：

- **Frida hook** `okhttp3.RequestBody` 的构造，或 hook `com.zjwh.android_wh_physicalfitness.net.CommonApiManager.o000o0O0(String, …)`，
  在**真实 app、真实账号、用户自己点一次选课**时打印那个 `String body`（明文 JSON，加密前的）；
  或
- 在 `CommonEncryptionInterceptor` 里抓 `"----->>>加密前body "` 这条日志（代码里就有这条 log，`OooOO0O` / `OooO0O0`）。

这两条都要求**碰设备**，与本轮约束冲突，故列为"M1 之后可做的验证"。

### Phase C —— 真写验证（必须用户明确授权）

- 只对**用户自己的账号**、在**真实选课窗口内**、选一个**用户愿意接受**的班做一次；
- 先记录 `get/class` 基线，写后立刻再拉一次，比对 `myTeacher`/`myClass` 是否翻转；
- 紧接着用 `cancel/class` 回滚，再比对是否恢复；
- **不要**在窗口外、不要对满员班、不要连点。

### 绝对不能做的

- 用 `docs/16` §4.2 / `docs/24` §3.3.2 里那个 `{"cid":…,"mid":…}` 当契约上线——它是**推断**；
- 用 `user/info.classId` 当 `cid` 提交（数值域都对不上）；
- 用 `sid` 当班级 id（它是学期 id）。

---

## 9. 为什么 body 字段名静态拿不到（可复现的负证据）

1. **改写点被 native 化。** `ChooseCourseActivity` 21 个方法里 15 个是 `ACC_NATIVE`（`uploadData`、`initData`、
   `initRecyclerView`、`setBottomTime` 等），DEX 里没有 code item；`ChooseTeacherActivity` 25 个里 16 个；
   `MyCourseActivity` 30 个里 20 个。整个 `business.dex`：8,838 个 class_def、47,111 个方法、
   **2,391 个 native**、313 个"部分 native"类。
2. **所有 dump 的字节码都一样。** 遍历 211 个 dex：`ChooseCourseActivity` 只出现在
   `analysis/dump/business.dex` 与它的两份逐字节相同的内存副本（`class_data_off=0x82eadf` 完全一致）；
   `analysis/dump/classes.dex` / `emu-dex` / `memdex*` 里该类的 method 体全是 native 桩。
3. **字符串池里没有键名。** `business.dex` 的 56,313 条字符串中：
   `cid`/`classId`/`className`/`sid`/`uid` 存在（都是**别处**的字段名或 URL 片段），
   **`"mid"`、`"teacherId"`、`"studentClass"` 不存在**；也没有任何 `{"..."` 形式的 JSON 模板
   （全池只有 3 条 `{` 开头字符串，都是 captcha/短信/`targetPage`）。
   即：即使那段 Java 代码被抽走，字符串常量池里也没留下"要拼 `mid`"的痕迹。
4. **`ClassReqModel` 在 `business.dex` 里是死类型。** `business.dex` 的 type_ids 有
   `L…entity/request/ClassReqModel;`，但**没有任何 proto / method_ids 引用它**——
   没有任何方法以它为参数或返回值。真正的引用（`ClassReqModel(mid=, cid=)` 的 `toString`）在
   `business-entity.dex`，而 entity dex 里没有 `ChooseCourseActivity`。
   所以"`uploadData` 里 `new ClassReqModel(mid,cid)` 再转 JSON"是**合理但不可证实**的猜测。

---

## 10. 未确认清单（写死在这里，别当契约）

| # | 未确认项 | 为什么静态推不出来 |
| --- | --- | --- |
| 1 | `choose/class` body 的**字段名集合**（`cid`? `mid`? `classId`? `sid`? `uid`? 组合？） | 拼 body 的 `uploadData` 是 native；字符串池无键名 |
| 2 | 上述字段的**类型**（int / string） | 同上 |
| 3 | `choose/class` 是否还带 `uid`/`campusId`/`semesterId` 等附加字段 | 同上 |
| 4 | `cancel/class` 服务端是否要求 body（客户端确定不发） | 客户端侧无参可发；服务端契约未验 |
| 5 | `cancel/class` 是"清空所有绑定"还是"清空当前学期的绑定" | native + 无文档 |
| 6 | 选课窗口不满足时服务端返回什么业务码 | 客户端 `onError` 只有 toast，无分支 |
| 7 | 满员/重复选课/未绑定/跨学期的业务码 | 同上 |
| 8 | 绑定成功后是否写 SharedPreferences / 是否更新 `UserInfo` | 写点 native；`classId` 数值域不符 |
| 9 | `ChooseTeacherActivity.addEmptyTeacherBean()`（`mid<0`）的确切语义 | native；只能看到它被插到列表首位、样式特殊 |
| 10 | `TeaClassResModel.quitClass` 的确切语义（`1`=已退过？=可以退？） | `isQuit()` 只做 `==1`；实测 `1` 但 `myTeacher` 全 false，两者矛盾 |
| 11 | `ChooseTeacherActivity` 与 `ChooseCourseActivity` 之间的 `TeacherResModel` 传递方式 | 两个 `Companion.OooO00o(Activity)` 都是 native |
| 12 | `myTeacher`/`myClass` 是否在 `choose/class` 后立刻翻转 | 响应只有 `BasicBean<String>`，无绑定模型；需动态验证 |
| 13 | `username` 是否在所有学校都是学号 | 登录可能用手机号（`hint_user_name`），账号类型不固定 |

---

## 11. 对既有文档的修正（不改原文件，仅在此记录）

| 文档 | 原文 | 修正 |
| --- | --- | --- |
| `docs/16` §4.2 | curl 示例 `-d '{"cid":<cid>,"mid":<mid>}'` | 这是推断；本轮补充：`mid` 甚至不在业务 dex 字符串池里，**没有任何编译期证据** |
| `docs/24` §3.3.2 | "`cid`/`mid` … 推断自 `ClassResModel.cid` / `TeacherResModel.mid`" | 方向对，但仍属推断；本文 §9 给出了为什么"不可再进一步" |
| 任务描述 / 早期摘要 | `TeaClassResModel{teacherResModels[], classResModels[]}` | **`TeaClassResModel` 没有顶层 `classResModels`**；班级在 `TeacherResModel.classResModels[]` |
| `docs/24` §3.3.1 | `username` = "账号名" | 补充：本账号是 5 位学号，但语义是账号名，学号在 `campusId` |
