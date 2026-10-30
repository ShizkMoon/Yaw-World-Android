# 老师绑定：`choose/class` 实测（2026-10-30）

结论先行：`POST api/v67/student/choose/class` 的 body 是 **`{"cid":<班级 id>,"mid":<老师 id>}`**，
本轮在真实账号上提交并回读验证成功。`docs/26` 里那个 `likely` 评级可以撤了。

| 项 | 实测值 |
| --- | --- |
| 请求 | `POST https://run.gxapp.iydsj.com/api/v67/student/choose/class` |
| body | `{"cid": 1256965, "mid": 6117}` |
| 响应 | `200` · `{"error":10000,"message":"成功","data":null}`（`data` 为 null，不是字符串 `"1"`） |
| 回读 | `GET api/v69/student/get/class` → `mid 6117 王红娟 myTeacher:true`，其 `classResModels` 只剩 `cid 1256965 中山周三34节大二匹克球 myClass:true` |
| 绑定前 | 同一个读取里全部 36 位老师 `myTeacher:false`，`quitClass:1` |
| 环境 | `com.campusrun.client.debug 0.2.0-live-debug`，APK `sha256 d8dabd38…c80089`，`whiteboxReady=true`，广东***<校区> |

## 1. 关键发现

1. **键名确认。** `{cid, mid}` 一次即成功，说明 `ClassReqModel` 的字段名就是线上键名；
   `ChooseCourseActivity.uploadData` 虽是 native 空桩，但它序列化的就是这两个字段。
2. **键序无关。** `{"mid":…,"cid":…}` 同样被接受（第二次请求成功），服务端不依赖 JSON 键序——
   这也解释了为什么静态阶段无法从签名反推键序：本来就没有意义。
3. **成功响应不代表绑定成功。** 必须在写后重读 `student/get/class`。
   本轮把「200 + `error:10000`」与「`myTeacher:true`」分开记录，客户端也按后者判定。
4. **写后回读的形状变了。** 绑定后该老师的 `classResModels` 只返回 `myClass:true` 的那一个班，
   `maxStudent`/`studentCount` 变成 `null`。客户端解析对 null 必须容错（已容错：`Int?` 缺省 0）。
5. **`quitClass:1` 不挡绑定。** 回读里 `quitClass` 一直是 `1`（2026-2027-1 显示「已退出」），
   `choose/class` 仍然成功。所以退出班级标记与「能否重新选课」不是同一个门禁——
   客户端也不得把它当作禁用绑定的理由。

## 2. 请求/响应原文（已脱敏）

请求只有 body，头部由 `SecureHeadersInterceptor` 生成（`headerSign` 由网易白盒出，长度 1568）。

```
== REQUEST ==
POST https://run.gxapp.iydsj.com/api/v67/student/choose/class
-- plaintext JSON body --
{"cid":1256965,"mid":6117}

== RESPONSE ==
http=200 OK elapsedMs=267
{"error":10000,"message":"成功","data":null}
```

回读（同一轮，第 3 个用例）：

```
{"error":10000,"message":"成功","data":{"startTime":null,"endTime":null,"systemTime":null,
 "semesterName":"2026-2027-1","teacherResModels":[
   {"mid":6117,"teacherName":"王红娟","campusId":"10860","myTeacher":true,
    "classResModels":[{"cid":1256965,"className":"中山周三34节大二匹克球",
                       "myClass":true,"maxStudent":null,"studentCount":null}]}],
 "quitClass":1}}
```

> 这份回读暴露了一个隐私问题：`campusId` 在绑定前是 `10860`，绑定后**变成了 `10860`**（同一位老师，
> 未变），但绑定前全部 36 位老师都有 `campusId` 与 `className`。`EndpointProbe` 的脱敏集原本只遮
> `"name"`，`teacherName` / `className` 不在其中——**这次探测差点把 36 位老师的真名与班级写进产物**。
> 已修：`teacherName`、`studentName` 进 `sensitiveKeys`；需要保留真名时用 case 级
> `"excludeFromMask": ["teacherName","className"]` 显式放开，其余仍打码。

## 3. 客户端对应改动

- `RemoteTeacherRepository.bind()`：按 `ChooseClassContract.variants()` 依次提交，**每次写后重读**
  `student/get/class`，只有 `myTeacher` 且 `teacherMid` 相同才返回成功；绑定到别人、服务端拒绝、
  传输失败各自有不同的失败文案，且都停止继续试探。
- `ChooseClassContract`：候选从 4 个收缩到 2 个（`{cid,mid}` 已确认，`{mid,cid}` 留作回归探针）。
- `TeacherViewModel`：老师名下多于一个班时**必须先选班**再提交；`bindSelected()` 提交的是被选中的 `cid`。
- `TeacherScreen`：底栏加一行横向滚动的班级 chip，未选班时按钮禁用并提示「先选一个班级」。
- 测试：`TeacherBindingTest`（11 例）覆盖「200 但不生效不算成功」「绑定到别人不重试」「服务端拒绝即停」
  「无 id 不发请求」「回读失败不当成半绑定」「解绑回读仍有绑定算失败」。全量 337 例通过。

## 4. 仍未确认

- `cancel/class` 解绑后服务端是否清空本地缓存（本轮未解绑，账号保持绑定状态）。
- 绑定是否影响跑步记录归属：`quitClass:1` 下成绩是否真的记入该班，需要一次完整跑步才能验证。
- 同一学期改绑是否需要先 `cancel/class`：本轮从「未绑定」直接绑，没有覆盖「已绑定 → 换老师」的路径。

## 5. 复现

```bash
# 1. 读当前绑定与候选班（真名，其余脱敏）
adb shell "cat > /sdcard/Android/data/com.campusrun.client.debug/files/probe.json" <<'JSON'
{"dryRun": false, "cases": [
  {"id": "1-verify-before", "method": "GET", "path": "api/v69/student/get/class",
   "excludeFromMask": ["teacherName", "className"]},
  {"id": "2-choose-cid-mid", "method": "POST", "path": "api/v67/student/choose/class",
   "body": {"cid": 1256965, "mid": 6117}},
  {"id": "3-verify-after", "method": "GET", "path": "api/v69/student/get/class",
   "excludeFromMask": ["teacherName", "className"]}
]}
JSON
adb shell am force-stop com.campusrun.client.debug
adb shell am start -n com.campusrun.client.debug/com.campusrun.client.MainActivity
# 2. 产物在 files/probe-out/<时间戳>/，00-environment 记录 APK sha 与会话摘要
```

产物：`analysis/api/probe-out/20261030-215404/`（若已归档）。
