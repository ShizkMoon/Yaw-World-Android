# 选老师 / 绑班级 两条写接口：静态证据（2026-10-30）

对象：`com.zjwh.android_wh_physicalfitness` 7.3.93 (versionCode 407)。
范围：`POST api/v67/student/choose/class`、`POST api/v43/student/cancel/class`，
以及读侧 `GET api/v69/student/get/class`、UI 链路、本地模型、后续请求的关联。
方法：**纯静态**。输入只有 `analysis/jadx-business/sources/`、`analysis/jadx-entity/sources/`、
`analysis/apktool/`、`analysis/dump/*.dex`（用 `tools/dexparse/dexparse.py` 直接读 DEX 结构 + 字符串池）。

本文件只放证据与推理链，结论表在 `docs/26-teacher-binding-contract.md`。

证据等级沿用 `docs/16` 的轴：`confirmed`（代码/实测直接证明）/ `likely`（多条间接证据）/ `unconfirmed`。

> 未改动：`client/`、`docs/16`、`docs/21`、`docs/24`、`docs/25`。
> 未碰设备、未发任何请求、未做写操作、未 git commit。

---

## 1. Retrofit 层：两条接口的签名（confirmed）

`analysis/jadx-business/sources/com/zjwh/android_wh_physicalfitness/net/CommonServer.java`

```java
// :183-186
@POST("api/v43/student/cancel/class")
@Nullable
Object cancelChooseTeacher(@NotNull kotlin.coroutines.OooO0OO<? super BasicBean<String>> oooO0OO);

// :799-802
@POST("api/v67/student/choose/class")
@Nullable
Object uploadStudentClass(@Body @NotNull RequestBody requestBody,
                          @NotNull kotlin.coroutines.OooO0OO<? super BasicBean<String>> oooO0OO);
```

读侧：

```java
// :656-659
@GET("api/v69/student/get/class")
@Nullable
Object getStudentClass(@NotNull kotlin.coroutines.OooO0OO<? super BasicBean<TeaClassResModel>> oooO0OO);
```

`@ApiCrypto` 在 `CommonServer.java` 只出现两次，都不在这三条上：

```
414:    @ApiCrypto(decryptResponse = false, encryptBody = false)
589:    @ApiCrypto(decryptResponse = false, encryptBody = false)
```

其它相关声明（用于 §9 对照）：

```
185:    @POST("api/v43/student/cancel/class")
461:    @GET("api/v18/teacher/get/class")          // @Query("sid")，教师端
658:    @GET("api/v69/student/get/class")
662:    @POST("api/v43/teacher/get/student")        // @Body，{"cid":…}
801:    @POST("api/v67/student/choose/class")
```

---

## 2. 调用链：谁发起、body 在哪被拼（关键）

### 2.1 `CommonApiManager` 的两个入口

`analysis/jadx-business/sources/.../net/CommonApiManager.java`

```java
// :40-42
public final OooO OooO(com.zjwh.android_wh_physicalfitness.httpmanager.net.OooO0O0 oooO0O0) {
    return RequestManager.OooO0o0(RequestManager.OooO00o,
        new CommonApiManager$cancelChooseTeacher$1(null), oooO0O0, 0, 4, null);
}

// :672-674
public final OooO o000o0O0(String body, com.zjwh.android_wh_physicalfitness.httpmanager.net.OooO0O0 oooO0O0) {
    o00Ooo.OooO0oO(body, "body");
    return RequestManager.OooO0o0(RequestManager.OooO00o,
        new CommonApiManager$uploadStudentClass$1(body, null), oooO0O0, 0, 4, null);
}
```

`o000o0O0(String, …)` 是 `choose/class` 的唯一入口，**全树没有任何 `.o000o0O0(` 调用点**
（`grep -rn "\.o000o0O0(" analysis/jadx-business/sources` 无结果）——因为调用它的
`uploadData` 是 native，字节码被抽走。

### 2.2 两个 suspend lambda 都只做透传

`CommonApiManager$uploadStudentClass$1.java:36-49`：

```java
CommonServer commonServer = CommonServerManager.INSTANCE.getCommonServer();
RequestBody requestBodyCreate = RequestBody.Companion.create(
    this.$body, MediaType.Companion.get("application/json;charset=utf-8"));
this.label = 1;
obj = commonServer.uploadStudentClass(requestBodyCreate, this);
```

`CommonApiManager$cancelChooseTeacher$1.java:34-40`：

```java
CommonServer commonServer = CommonServerManager.INSTANCE.getCommonServer();
this.label = 1;
obj = commonServer.cancelChooseTeacher(this);     // 无 body 可传
```

即：`choose/class` 的 body **只能是 `String $body`**，其内容在别处（native）生成；
`cancel/class` 在 Retrofit 层**不可能带 body**。

### 2.3 body 的唯一来源是 native 方法

`analysis/jadx-business/sources/.../mvi/mine/ChooseCourseActivity.java`

```java
// :179-180
/* JADX INFO: Access modifiers changed from: private */
public final native void uploadData(ClassResModel classResModel);
```

DEX 侧核对（`tools/dexparse`，`business.dex`）：

```
L.../ChooseCourseActivity;   class_data_off=0x82eadf  methods=21 native=15 code=6
    access$uploadData (?)                                                    0x1019  code
    uploadData (L.../entity/ClassResModel;)V                                 0x112   NATIVE
    initData   ()V                                                           0x101   NATIVE
    initView   ()V                                                           0x1     code
```

`0x112 = ACC_PRIVATE|ACC_FINAL|ACC_NATIVE`，无 code item；`0x101 = ACC_PUBLIC|ACC_NATIVE`。

---

## 3. 三个 Activity 的 native 化程度（确认"为什么看不到"）

`business.dex` 全量统计（`dexparse` 遍历 8,838 个 class_def）：

| 指标 | 值 |
| --- | --- |
| class_defs | 8,838 |
| 有方法的类 | 8,614 |
| 方法总数 | 47,111 |
| `ACC_NATIVE` 方法 | **2,391** |
| 非 native 方法 | 44,720 |
| 全 native 类 | 4 |
| 部分 native 类 | 313 |

三个相关类：

```
L.../ChooseCourseActivity;   methods=21 native=15 code=6   class_data_off=0x82eadf
L.../ChooseTeacherActivity;  methods=25 native=16 code=9   class_data_off=0x82ec35
L.../MyCourseActivity;       methods=30 native=20 code=10  class_data_off=0x82fff0
```

关键 native 方法（jadx 侧可见）：

```java
// ChooseTeacherActivity.java:150-152
public final native TeacherResModel addEmptyTeacherBean();
private final native void cancelClass();

// MyCourseActivity.java:196,203,206,208,210
public final native void cancelClass();
public final native void initView(TeaClassResModel teaClassResModel);
public final native void showDialog();
private final native void updateCourseData(ChooseCourseEvt chooseCourseEvt);
public final native void getCourseList();
```

对照：`ChooseTeacherActivity.initData()` 在 jadx 里是**空实现**（`:163-164`，`public void initData() {}`）；
`ChooseCourseActivity` 的 21 个方法里只有 6 个留着字节码——`<init>`、`Oooo0`、两个 `access$…`
和 `initView ()V`；其余 15 个（含 `initRecyclerView`、`uploadData`、`initData`、`setBottomTime`、
所有 `show*` UI 方法）全是 `ACC_NATIVE`。`ChooseCourseActivity` 里唯一有字节码的业务逻辑
就是 §6.2/§6.3 那两个内部类（`OooO00o`/`OooO0OO`），它们的方法在**另一个** class_def 里。

完整方法表（`dexparse`，`business.dex`）：

```
L.../ChooseCourseActivity;   <init> code | Oooo0 code | access$getTeacherResModel$p code
  access$setExit$p code | access$uploadData code
  initRecyclerView NATIVE | initRecyclerView$lambda$0 NATIVE | uploadData NATIVE
  getStatusLayout NATIVE | initData NATIVE | initView code | onDestroy NATIVE
  setBottomTime NATIVE | showComplete NATIVE | showEmptyLayout×2 NATIVE
  showError×2 NATIVE | showLayout×2 NATIVE | showLoading NATIVE

L.../ChooseTeacherActivity;  <clinit>/<init> code | Oooo0 code
  access$addEmptyTeacherBean code | access$getBinding code | access$getMAdapter$p code
  access$getMShowList$p code | access$getTeacherResModels$p code
  addEmptyTeacherBean NATIVE | cancelClass NATIVE | initView$lambda$0 NATIVE
  getStatusLayout NATIVE | getTeaClass NATIVE | initData code（空体） | initView NATIVE
  onDestroy NATIVE | setBottomTime NATIVE | show* NATIVE
```

---

## 4. 字节码是否在别处？—— 211 个 dex 全部扫过（负证据）

脚本：对每个文件先校验 `dex\n` 魔数，再用 `dexparse.Dex(...).class_names()` 读 class_def 列表。

| 文件 | 大小 | 类数 | 含 `ChooseCourseActivity` | 含 `ClassReqModel` |
| --- | --- | --- | --- | --- |
| `analysis/dump/business.dex` | 8,958,176 | 8,838 | ✅ | ❌（type 在，method 不引用） |
| `analysis/dump/business-entity.dex` | 9,370,148 | 8,388 | ❌ | ✅ |
| `analysis/dump/classes.dex` | 71,061,232 | 30 | ❌（仅壳类引用字符串） | ❌ |
| `analysis/dump/netease-sdk.dex` | 9,690,004 | — | ❌ | ❌ |
| `analysis/extracts/memdex5/…/carve_780085956f20_038.dex` | 8,958,176 | 8,838 | ✅（与 business.dex 同字节） | ❌ |
| `analysis/extracts/memdex5/…/carve_7800850645d0_038.dex` | 9,370,148 | 8,388 | ❌ | ✅（与 business-entity.dex 同字节） |
| 其余 ~205 个 dex（memdex2/memdex5/emu-dex） | — | 1–9,529 | ❌ | ❌ |

`ChooseCourseActivity` 的 `class_data_off` 在主文件与内存副本中**一致（0x82eadf）**，
说明抓下来的就是同一个（已被 native 化的）产物，没有"另一份原始字节码"。

`classes.dex` 只是**壳**：命中 `L.../ChooseCourseActivity;` 的那一处位于字符串池
（`.../ChooseCourseActivity$initData$1;\x00A Lcom/.../ChooseCourseActivity;`），
该 dex 只有 30 个 class_def（`a/auu/a`、`com/netease/nis/wrapper/*` 等）。

---

## 5. 字符串池：body 字段名不在任何 dex 里（最强负证据）

`business.dex` 字符串池共 **56,313** 条。直接判定：

| 字符串 | 在池中 | 说明 |
| --- | --- | --- |
| `cid` | ✅ | `analysis/.../ClassResModel.kt` 字段名、`api/v4/{cid}/get/today/attendance`、`$cid`、`extra_cid` 等 |
| `classId` | ✅ | 资料/注册流程（`ChooseClassViewModel`、`QCompleteUserInfo`） |
| `className` | ✅ | 实体字段名 |
| `sid` | ✅ | 学期 id（`recordssummary` 等） |
| `uid` | ✅ | 用户 id |
| `"mid"`（带引号，JSON 键形态） | ❌ | **不存在** |
| `mid`（裸字符串，不带引号） | ❌ | **不存在**；`getMid` 存在（getter 名，来自引用 `TeacherResModel` 的别处代码），但不构成键名证据 |
| `"teacherId"` / `"classid"` / `"studentClass"` / `studentNo` / `stuNo` | ❌ | 不存在 |

JSON 模板扫描：以 `{` 开头的字符串全池只有 **3** 条，且都与选课无关：

```
{"code":"-1","msg":"captchaId 未…
{"method": "POST", "url": "https://id6.me/gw/preuniq.do", "header": {"Charset": …
{"targetPage":…
```

跨树 `put("…")` 扫描（`analysis/jadx-business` + `analysis/jadx-entity`）：

```
mvi/choose/ChooseClassViewModel.java:197   jSONObject.put("classId", bean.OooO00o());   // v23/gradeclass/updateclass
com/uyumao/e.java:500,540,574,615,649       jSONObject.put("cid", cid);                  // 第三方 umeng/uyumao SDK 定位上报，无关
```

**没有任何一处 `put("mid", …)`，没有任何一处拼 `{"cid":…,"mid":…}`。**

### 5.1 `ClassReqModel` 是 `business.dex` 里的死类型（强负证据）

`analysis/jadx-entity/sources/.../entity/request/ClassReqModel.java`：

```java
public final /* data */ class ClassReqModel {
    private int cid;
    private int mid;
    public String toString() { return "ClassReqModel(mid=" + this.mid + ", cid=" + this.cid + ")"; }
}
```

直接读 `business.dex` 的 `type_ids` / `proto_ids` / `method_ids`：

```
type_idx 1694 Lcom/zjwh/android_wh_physicalfitness/entity/request/ClassReqModel;
type_ids 11455  proto 11467  method_ids 54234
protos referencing ClassReqModel: []          ← 没有任何方法原型用这个类型
method_ids: []                                ← 没有任何方法签名提到它
```

也就是说：`business.dex` 只保留了"这个类存在"的类型条目（很可能是类初始化/反射擦除留下的残留），
**没有任何代码以它为参数、局部变量或返回值**。真正的 `toString()`/构造代码在
`business-entity.dex`，而那个 dex 里没有 `ChooseCourseActivity`。

> 推论（**unconfirmed**）：`uploadData(ClassResModel)` 很可能就是 `new ClassReqModel(mid, cid)` → Gson → String。
> 但这条链上**没有一步**能在现有产物里看到，所以字段名仍然不能钉死。

---

## 6. UI 链路证据

### 6.1 入口

```java
// mvi/home/fragment/HomeFragment.java:1793-1799
if (strOooO00o.equals("course_selection")) {
    MyCourseActivity.Companion companion = MyCourseActivity.INSTANCE;
    companion.OooO0O0(HomeFragment.this.requireActivity());   // Companion.OooO0O0 = native
}
```

`MyCourseActivity$Companion`（`:50-62`）两个方法都是 native：

```java
public final native MutableLiveData OooO00o();
public final native void OooO0O0(Activity activity);
```

`ChooseTeacherActivity$Companion`（`:54-62`）：

```java
public final native void OooO00o(Activity activity);
```

⚠️ `ChooseTeacherActivity` **不 import** `ChooseCourseActivity`；两页之间的跳转（谁启动谁）
埋在这两个 native 启动器或 `initRecyclerView` 的点击处理里，静态看不到。见 §12 第 8 条。

### 6.2 二次确认：选课

```java
// ChooseCourseActivity.java:57-78
public static final class OooO00o implements o0000 {
    public final /* synthetic */ ClassResModel OooO00o;
    public final /* synthetic */ ChooseCourseActivity OooO0O0;
    ...
    public void onCancel(BaseDialog baseDialog) { o0000.OooO00o.OooO00o(this, baseDialog); }
    public void onConfirm(BaseDialog baseDialog) {
        ClassResModel classResModel = this.OooO00o;
        if (classResModel != null) {
            this.OooO0O0.uploadData(classResModel);
        }
    }
}
```

### 6.3 选课成功回调

```java
// ChooseCourseActivity.java:109-137
public static final class OooO0OO implements com.zjwh...httpmanager.net.OooO0O0 {
    public final /* synthetic */ ClassResModel OooO0O0;
    public OooO0OO(ClassResModel classResModel) { this.OooO0O0 = classResModel; }

    public void onSuccess(String str) {
        o00O0O0.OooO00o.OooO0OO("选课成功！");
        if (ChooseCourseActivity.this.isFinishing()) return;
        o0O00O0o o0o00o0oOooO0OO = o0O00O0o.OooO0OO();
        int cid = this.OooO0O0.getCid();
        String className = this.OooO0O0.getClassName();
        TeacherResModel teacherResModel = ChooseCourseActivity.this.teacherResModel;
        int mid = teacherResModel.getMid();
        String teacherName = teacherResModel2.getTeacherName();
        o0o00o0oOooO0OO.OooOOOO(new ChooseCourseEvt(cid, className, mid, teacherName));
        OooO.OooO00o.OooO00o().postValue(Boolean.TRUE);              // MutableLiveData<Boolean> → true
        OooO0O0.OooO00o.OooOOOO(ChooseTeacherActivity.class);       // 出栈
        OooO0O0.OooO00o.OooOOOO(ChooseCourseActivity.class);
        ChooseCourseActivity.this.finish();
    }

    public void onError(int i, String str, String str2) {          // :139-145
        if (ChooseCourseActivity.this.isFinishing()) return;
        o00O0O0.OooO00o.OooO0OO(str);                              // 只 toast，不看业务码
    }
    public void onFinished() { ChooseCourseActivity.this.dismissLoadingDialog(); }
}
```

`OooO` 是 `o00OoOO0.OooO`（`analysis/jadx-business/sources/o00OoOO0/OooO.java`）：
一个单例，持有 9 个 `MutableLiveData`；`OooO00o()` 返回 `OooO0Oo`（`Boolean.FALSE` 初值），
`postValue(Boolean.TRUE)` 的作用是让其它观察者刷新，**与绑定持久化无关**。

### 6.4 二次确认：退课

```java
// MyCourseActivity.java:157-171
public static final class OooO0o implements o0000 {
    public void onCancel(BaseDialog baseDialog) { o00Ooo.OooO0Oo(baseDialog); baseDialog.dismiss(); }
    public void onConfirm(BaseDialog baseDialog) {
        MyCourseActivity.this.cancelClass();
        o00Ooo.OooO0Oo(baseDialog);
        baseDialog.dismiss();
    }
}
```

退课成功回调：

```java
// MyCourseActivity.java:65-73
public static final class OooO0O0 implements ...OooO0O0 {
    public void onSuccess(String str) { MyCourseActivity.this.getCourseList(); }   // 重新拉 v69
}
```

拉取回调：

```java
// MyCourseActivity.java:105-142
public void onSuccess(TeaClassResModel teaClassResModel) {
    binding.clTeacherCourse.setVisibility(0);
    MyCourseActivity.this.teaClassResModel = teaClassResModel;
    myCourseActivity.initView(teaClassResModel2);      // native
    MyCourseActivity.this.showComplete();
}
public void onError(int i, String str, String str2) {
    if (i == 11101) {                                 // "暂无课程"
        showEmptyLayout(ContextCompat.getDrawable(r2, R.drawable.empty_class_icon),
                        getString(R.string.nocourse));
    } else { showError(null, str == null ? "" : str, new OooO00o(myCourseActivity)); }
}
```

`R.string.nocourse = "暂无任何课程数据"`（`analysis/apktool/res/values/strings.xml:1006`）。
`11101` 的具体含义（"没有绑定"还是"没有课程数据"）**unconfirmed**。

### 6.5 选老师页的搜索与空行

```java
// ChooseTeacherActivity.java:88-130（TextWatcher.afterTextChanged）
String strValueOf = String.valueOf(binding.etSearch.getText());
... StringUtils.trim ...
if (ChooseTeacherActivity.this.teacherResModels != null) {
    if (TextUtils.isEmpty(string)) {
        mShowList.add(addEmptyTeacherBean());                      // :115-117
    }
    for (TeacherResModel teacherResModel : teacherResModels) {
        if (StringsKt.contains$default(teacherName, string, false, 2, null)) {  // 按名字 contains
            mShowList.add(teacherResModel);
        }
        mAdapter.notifyDataSetChanged();
    }
}
```

空行的样式（`analysis/jadx-entity/.../utils/ChooseTeacherAdapter.java:34-50`）：

```java
if (item.getMid() < 0) {                             // 上下各 8dp 边距
    layoutParams.topMargin = DensityUtil.dip2px(8.0f);
    layoutParams.bottomMargin = DensityUtil.dip2px(8.0f);
}
holder.setTextColor(R.id.tv_teachername, ... item.getMid() < 0 ? text_color_hint : text_color_major);
holder.setText(R.id.tv_teachername, item.getTeacherName());
holder.setText(R.id.tv_teachernumber, "教职工号 " + item.getCampusId());   // campusId 是老师工号
holder.setVisible(R.id.iv_choose, item.getMyTeacher());                     // 勾选图标 = 我的老师
holder.setVisible(R.id.line, holder.getPosition() != items.size() - 1);
```

### 6.6 选班页的按钮状态机

`analysis/jadx-entity/.../utils/ChooseCourseAdapter.java:32-96`（要点）：

```java
if (item.isMax())  holder.setText(R.id.tvCourse, className + "(" + studentCount + ")");
else               holder.setText(R.id.tvCourse, className + "(" + studentCount + "/" + maxStudent + ")");

if (times == null) {
    if (studentCount == maxStudent) { tvChoose = "已选满"; itemView.setClickable(false); }
    else                            { tvChoose = "选择";   shape_item_course_bg_blue; }
} else if (studentCount < maxStudent) {
    if (systemTime <= startTime)  "未开始" / 不可点
    else if (systemTime >= endTime) "已结束" / 不可点
    else "选择"
} else if (maxStudent == -1) {
    // 不限容量：只看时间窗
} else {
    // 满员 + 时间窗
}
```

`isMax()` = `maxStudent == -1`（`ClassResModel.java:122`）。
实测 v69 的 255 个班 `maxStudent` **全部为 -1**，`start/end/systemTime` **全部 null** →
真实 UI 恒走 `times == null` + `isMax()` 分支：显示"名称(人数)"、按钮恒为"选择"。

### 6.7 布局

`analysis/apktool/res/layout/activity_course.xml`：

- `app:title="@string/title_my_course"`（"我的课程"）
- `ff_exit` 内：`ivArrow`（`android:text="去选课"`，visible）+ `iv_exit_class`（`src=@drawable/ic_coures_exit`，gone）
- `tv_class_tip` 硬编码 `"注：选择后不可更改，请谨慎选择"`

`activity_choose_teacher.xml`：`@string/choose_teacher`、`etSearch`、`rvTeacher`、`tvSelectCourseTimeRange`。
`activity_choose_course.xml`：`@string/choose_course`、`mRecyclerView`、`tvSelectCourseTimeRange`。
`item_teacher.xml`：`tv_teachername`、`tv_teachernumber`、`iv_choose`（gone，`teacher_select_icon`）、`line`。
`item_course.xml`：`tvCourse`、`tvChoose`（默认 `android:text="选择"`）、`line`。

---

## 7. 实体与线上实测对齐

实体（`analysis/jadx-entity/sources/.../entity/`）：

```java
// TeaClassResModel.java:16-30（私有字段）
private Long startTime, endTime, systemTime;
private String semesterName;
private List<TeacherResModel> teacherResModels;
private int quitClass;
public final boolean isQuit() { return this.quitClass == 1; }     // :161-162

// TeacherResModel.java
private int mid;  private String teacherName;  private String campusId;
private boolean myTeacher;  private List<ClassResModel> classResModels;

// ClassResModel.java
private int cid;  private String className;  private boolean myClass;
private int studentCount;  private int maxStudent;
public final boolean isMax() { return this.maxStudent == -1; }    // :122

// eventbus/ChooseCourseEvt.java
private int cid;  private String className;  private int mid;  private String teacherName;

// eventbus/ChooseTeaClassEvent.java
private List<TeacherResModel> teacherResModels;  private boolean hasChooseTeacher;

// eventbus/CourseBottomTime.java
startTime / endTime / systemTime
```

线上实测（`analysis/api/probe-out/20261030-055551/03-p3-student-class.http.txt`，HTTP 200 / 10000）：

```
top keys: startTime, endTime, systemTime, semesterName, teacherResModels, quitClass
teachers 36, classes 255
cid range 1256926 … 1296774
mid range 3909 … 45064
maxStudent histogram: {-1: 255}（唯一值）
startTime/endTime/systemTime: null / null / null
semesterName: 2026-2027-1      quitClass: 1
teachers with >0 classes: 36    classes per teacher: 4 … 10
```

样例（脱敏）：

```
mid=17530 campusId=11942 myTeacher=False
    cid=1257037 "周三12节体适能8班中山" myClass=False studentCount=6  maxStudent=-1
    cid=1257038 "周三34节大二篮球中山"   myClass=False studentCount=18 maxStudent=-1
```

→ **修正**：任务描述与早期摘要里的 `TeaClassResModel{teacherResModels[], classResModels[]}` 不成立；
`TeaClassResModel` 只有 `teacherResModels`，班在 `TeacherResModel.classResModels`。

---

## 8. 本地状态证据

### 8.1 `UserInfo`（`entity/database/UserInfo.java`）

```java
@Table(name = "user_info")                       // :16
@Column(name = "campusId")  private String campusId;    // :41-42
@Column(name = "classId")   private int classId;        // :50-51
@Column(name = "gradeClass") private String gradeClass; // :77-78
private String name;                                    // :102
@Column(name = "username")  private String username;    // :154-155
```

**没有 `studentNo` 字段。**

### 8.2 `classId` 的写入点（共 3 处，全是资料/注册流程）

```java
// mvi/mine/personalinfo/PersonalInfoViewModel.java:272-288
private final void onClassChanged(int classId, String className) {
    UserInfo userInfoOooO0Oo = o00O0O0O.OooO00o().OooO0Oo();
    if (userInfoOooO0Oo == null) return;
    userInfoOooO0Oo.setClassId(classId);
    userInfoOooO0Oo.setGradeClass(className);
    userInfoOooO0Oo.setShowClassEnum(true);
    o00O0O0O.OooO00o().OooOO0(userInfoOooO0Oo);   // 写库
    updateState(...);
}
// 触发点 :658
onClassChanged(oooO0o.OooO00o(), oooO0o.OooO0O0());   // processIntent(OnClassChanged intents)
```

```java
// mvi/mine/ChangeMyDepartActivity.java:129
userInfo.setClassId(-1);                              // 换院系时清空
```

```java
// mvi/register/BindAccountActivity.java:369,405
BindAccountActivity.this.mClassId = userInfo.getClassId();
userInfo10.setClassId(userInfo.getClassId());         // 注册流程搬运，不是选课
```

### 8.3 `classId` 与 v69 的 `cid` 不同域（实测）

```
user/info.classId = 377853
v69 cid 集合     = 1256926 … 1296774      → 不含 377853
v69 mid 集合     =    3909 …   45064      → 不含 377853
```

（`analysis/api/probe-out/20261030-055551/02-p2-user-info.http.txt` 与 `03-p3-student-class.http.txt`）

→ `UserInfo.classId` 是**行政班级**（院系-年级-班级），不是体育课 `cid`。选课成功后
`ChooseCourseActivity.onSuccess` 里**没有任何** `UserInfo` 写操作（`:118-137` 全文见 §6.3）。

### 8.4 SharedPreferences

`http_token` / `http_uid` 存在 `share_date` 是历史结论（见 `docs/12`/`docs/14`），
但**本轮没有找到任何把 `cid`/`mid` 写进 SharedPreferences 的代码**；写点若存在也在 native 里。

---

## 9. 后续请求的关联

| 请求 | 参数 | 证据 |
| --- | --- | --- |
| `GET v69/student/get/class` | 无 | `CommonServer.java:658`，token 认人 |
| `POST v67/student/choose/class` | `@Body RequestBody`（内容 unconfirmed） | `:801` |
| `POST v43/student/cancel/class` | 无 | `:185` |
| `GET v18/teacher/get/class` | `@Query("sid")` | `:461`，返回 `BasicBean<ClassInfoBean>`，教师端 |
| `POST v43/teacher/get/student` | `{"cid": <int>}` | `CommonApiManager$getStudentList$1.java:45`，教师端名单；`cid` 是否与选课 `cid` 同域未验证 |
| `POST v55/runnings/recordssummary/semester` | `{"sid": 9617}` | 实测：`sid=9617`→`semesterDis=6168`；`sid=0`→全零空对象（`analysis/findings/2026-10-30-client-live-e2e.md:146-149,172-177`） |
| `GET v70390/user/info` | 无 | 返回 `classId/campusId/username/gradeClass`（同上 `:147`） |

结论：**`recordssummary` 的 `sid` 是学期 id，不是班级绑定 id，也不需要先绑定**。
`sid` 的来源是 `POST v41/running/getPersonalSemesterInfo` 的 `sid` 或 `home/page.semesterInfoJson` 的 `semesterInfoModel.sid`。

---

## 10. 学号 / `username` 证据

```java
// entity/request/QCompleteUserInfo.java  —— 完善资料请求体
private String campusId;        // :7   学号
private int classId;            // :9
@SerializedName("nickName") private String nickName;
private int type;  private long unid;
```

```java
// mvi/register/BindAccountActivity.java:291 —— 注册时拼的参数名是 campusid
o0000O00.OooOO0o(
    Pair("unid", mUnId), Pair("campusid", this.$campusId),
    Pair("name", this.$name), Pair("nickname", this.$nickName));
```

```xml
<!-- analysis/apktool/res/layout/layout_bindaccount_dialog.xml -->
<TextView android:text="@string/hint_campus" .../>        <!-- 校区 -->
<TextView android:id="@id/tv_dg_school_num" .../>          <!-- 学号 -->
<!-- activity_personal_info.xml:25 -->
<SettingBar android:id="@id/tv_campus_id" app:bar_leftText="@string/hint_school_num" .../>
```

`strings.xml`：`hint_school_num=学号`、`msg_invalid_campus_id=请填写有效的学号`、`hint_user_name=学号/手机号`。

线上实测（`02-p2-user-info.http.txt`）：

```
uid="14***"  username="15***"  name="***"
campusId="<campusId>"  campusName="广东***(len=11)"  campusId 线上是 string
classId=377853  gradeClass="数字***(len=11)"  showClassEnum=true
role=1  unid=18402  departmentId=86703  depart="医药***(len=8)"  enrollmentYear=2025
```

→ `username` = **登录账号**（本账号恰好是 5 位学号）；学号语义在 `campusId`；
`TeacherResModel.campusId`（老师工号）与 `UserInfo.campusId`（学生学号）**同名字段、不同语义**，按所在实体验证。

---

## 11. 传输层证据（签名与加密）

```java
// net/OooO0o.java:21-26 —— 拦截器链
builder.addInterceptor(new OooO0O0());     // 超时/错误映射
builder.addInterceptor(new OooOOOO());     // ?
builder.addInterceptor(new OooO0OO());     // 公共头
if (NativeNetworkEncipherPolicy.INSTANCE.isEncipherEnabled()) {
    builder.addInterceptor(new CommonEncryptionInterceptor());
}
```

```java
// net/CommonEncryptionInterceptor.java —— intercept()
Request request = chain.request();
OooO00o policy = OooO00o.OooO0o0.OooO00o(request);           // 读 @ApiCrypto，否则 URL 兜底
HashMap map = new HashMap();
for (Pair pair : request.headers()) map.put(pair.getFirst(), pair.getSecond());
String json = new Gson().toJson(map);
String signed = policy.OooO0OO() ? OooO0oO(json) : trim(json);   // encryptHeaderSign
Request out = OooO0o0(request, policy).addHeader("headerSign", signed).build();
Response resp = chain.proceed(out);
... OooO0O0(resp, policy)  // decryptResponse
```

```java
// 同文件 OooO0o0(request, policy) —— body 分支
if (OooO0oo(requestBody.contentType())) {           // "application/json"
    String raw = buffer.readString(Charset.defaultCharset());
    log("----->>>加密前body " + raw);                // ← 动态验证的抓手
    RequestBody encrypted = OooO0o(raw, policy);     // encryptBody=true → encryptStringToServer
    log("----->>>加密后body " + encrypted);
}
```

```java
// net/OooO00o.java —— 无注解时的 URL 兜底（存在逻辑缺陷）
public final OooO00o OooO0O0(String url) {
    boolean z;
    ArrayList<String> normal_url = CommonServerManager.INSTANCE.getNORMAL_URL();
    if (normal_url == null || !normal_url.isEmpty()) {
        Iterator<T> it = normal_url.iterator();
        while (it.hasNext()) {
            if (StringsKt.Oooo0oo(url, it.next(), false, 2, null)) { z = true; }
        }
        z = false;                                   // ← 循环结束后无条件重置
    } else { z = false; }
    return new OooO00o(!z, !z, true, /*liteHeaders*/ url contains "api/v76/datacollection/verify");
}
```

→ 未声明 `@ApiCrypto` 且不在 `NORMAL_URL` 的 URL（含这两条写接口）实际策略：
`encryptBody=true, decryptResponse=true, encryptHeaderSign=true`。
**没有 body 内 `sign` 字段**；签名只有 `headerSign` 头（`docs/15` 已有格式与 salt 讨论）。

---

## 12. 静态推不出来的部分（与 docs/26 §10 对应）

| # | 缺什么 | 具体卡在哪 |
| --- | --- | --- |
| 1 | `choose/class` body 字段名/类型 | `ChooseCourseActivity.uploadData` native（`0x112`，无 code item）；`"mid"` 不在 56,313 条字符串里；无 JSON 模板 |
| 2 | 是否附加 `uid`/`campusId`/`semesterId` | 同上 |
| 3 | `cancel/class` 服务端是否要 body | 客户端确定不发（`CommonApiManager$cancelChooseTeacher$1:38`）；服务端契约未验 |
| 4 | 业务码语义（重复选课/满员/窗口外/未绑定） | `ChooseCourseActivity.onError` 只 toast，无码分支；`MyCourseActivity` 只特殊处理 `11101` |
| 5 | 绑定后是否有本地持久化 | 写点 native；`classId` 数值域不符；无 SharedPreferences 证据 |
| 6 | `mid<0` 空行语义 | `addEmptyTeacherBean()` native；只能看到样式与插入时机 |
| 7 | `quitClass` 语义 | `isQuit()` 只做 `==1`；实测 `1` 且 `myTeacher` 全 false，两者关系不明 |
| 8 | 两页之间的 `TeacherResModel` 传递 | 两个 `Companion` 启动器均 native；`ChooseTeacherActivity` 不 import `ChooseCourseActivity` |
| 9 | `myTeacher/myClass` 是否写后立即翻转 | 响应 `BasicBean<String>` 无绑定模型 |
| 10 | `username` 是否恒为学号 | 登录接受"学号/手机号" |

**唯一的静态替代方案**（需要设备，本轮不做）：
在 `CommonEncryptionInterceptor` 的 `"----->>>加密前body "` 日志处、或 `CommonApiManager.o000o0O0(String, …)`
的入参处下 Frida hook，让用户自己在真机上点一次选课，打印那个明文 JSON。
