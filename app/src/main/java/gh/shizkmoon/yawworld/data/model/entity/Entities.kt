package gh.shizkmoon.yawworld.data.model.entity

import com.google.gson.annotations.SerializedName

/**
 * Response models copied field-for-field from the decompiled business dex tree at
 * `.scratch/jadx-entity/sources/com/zjwh/android_wh_physicalfitness/entity/`.
 *
 * These are plain Kotlin classes, not the original sources: the original classes carry xutils
 * `@Column`, umeng/third-party constants in table names and Chinese view-layer helpers, none of
 * which this client uses. What matters is preserved exactly:
 *
 *  - **class and field names** — they are the JSON keys (Gson maps by name unless @SerializedName
 *    says otherwise, `.agents/knowledge/api-endpoint-contracts.md` §9);
 *  - **field types** — so a payload that sends a string where the app expects an int fails loudly
 *    instead of being coerced;
 *  - **@SerializedName alternates** — kept where the original had them (`UserInfo.bIcon`,
 *    `UserInfo.nickname`).
 *
 * Gson also needs a no-arg constructor; `private` fields are populated by reflection. Fields are
 * `internal` where a repository in the same module reads them.
 */

/** `entity.database.UserInfo` — the 57-field user record. Returned by `api/v70100/login` and `api/v70400/user/info`. */
class UserInfo {
    var accountBinding: Int? = null
    var activateEmail: Boolean = false
    var alias: String? = null
    @SerializedName(value = "bIcon", alternate = ["bicon"])
    var bIcon: String? = null
    var bindingQQ: Boolean = false
    var bindingWechat: Boolean = false
    var birthday: String? = null
    var campusId: String? = null
    var campusName: String? = null
    var canUploadVideo: Boolean = false
    var classId: Int = 0
    var completeType: Int = 0
    var creditScore: Int = 0
    var depart: String? = null
    var departmentId: Int = 0
    var departmentSecret: Int = 0
    var email: String? = null
    var endTime: Long = 0
    var enrollmentYear: Int = 0
    var given: Boolean = false
    var grade: String? = null
    var gradeClass: String? = null
    var hasEnum: Boolean = false
    var headPendantUrl: String? = null
    var height: Float = 0f
    var homePicture: String? = null
    var icon: String? = null
    var infoComplete: Boolean = false
    var logout: Boolean = false
    var name: String? = null
    var nameSecret: Int = 0
    var nick: String? = null
    @SerializedName(value = "nickname", alternate = ["nickName", "nick_name"])
    var nickname: String? = null
    var privilegeUser: Boolean = false
    var psign: String? = null
    var psw: String? = null
    var registed: Boolean = false
    var role: Int = 0
    var roleName: String? = null
    var showClassEnum: Boolean = false
    var showCreditScore: Boolean = false
    var specialUser: Boolean? = null
    var startTime: Long = 0
    var talent: Boolean = false
    var timestamp: Long = 0
    var token: String? = null

    /**
     * The live API sends `uid` as a string (`"14865409"`); the decompiled entity had `int`.
     * `String` here so a non-numeric or over-`int` id cannot break decoding.
     */
    var uid: String? = null
    var unid: Int = 0
    var userTag: String? = null
    var username: String? = null
    var yearSecret: Int = 0
    var sex: Int = -1
    var weight: Float = 0f
    var adVisible: Boolean = false
    var recommendEnable: Boolean = false
    var creationEnable: Boolean = false
    var isDialogShowEnable: Boolean = false
}

/** `entity.mine.BaseUserInfoEntity` — the subset shown on the 我的 tab (`api/v76/user/homePageBaseUserInfo`). */
class BaseUserInfoEntity {
    var authorType: Int? = null
    var bicon: String? = null
    var campusName: String? = null
    var departmentName: String? = null
    var enrollmentYear: Int = 0
    var gender: Int = 0
    var icon: String? = null
    var name: String? = null
    var perSign: String? = null
    /** String on the wire, same as [UserInfo.uid]. */
    var uid: String? = null
}

/**
 * `entity.homepage.SemesterInfo` — one entry of `HomePageInfo.semesterInfo`.
 *
 * `startDate`/`endDate` are epoch millis (mxParser's `OooO0o(long)` setter and the `OooO0Oo()`
 * getter are used as directly as `mSemesterBeginTime`, see `RunHistoryPImpl.addSemesterData`).
 */
class SemesterInfo {
    var endDate: Long = 0
    var sid: Int = 0
    var sname: String? = null
    var startDate: Long = 0
    var viewType: Int = 2
}

/**
 * `entity.SingleSemesterRunInfo` — `api/v55/runnings/recordssummary/semester`.
 *
 * The request carries the semester: `{"sid":<current semester>}`. `{"sid":0}` is not a
 * "all semesters" view — the live server answers it with this object all zeros and an empty
 * `sname` (2026-10-30 live probe §6).
 */
class SingleSemesterRunInfo {
    var semesterCount: Int = 0
    var semesterDis: Int = 0
    var semesterValidCount: Int = 0
    var semesterValidDis: Int = 0
    var sname: String? = null
}

/** `entity.TeacherResModel` — one teacher row inside `TeaClassResModel.teacherResModels`. */
class TeacherResModel {
    var campusId: String? = null
    var classResModels: List<ClassResModel>? = null
    var mid: Int = 0
    var myTeacher: Boolean = false
    var teacherName: String? = null
}

/** `entity.TeaClassResModel` — `api/v69/student/get/class`. */
class TeaClassResModel {
    var endTime: Long? = null
    var quitClass: Int = 0
    var semesterName: String? = null
    var startTime: Long? = null
    var systemTime: Long? = null
    var teacherResModels: List<TeacherResModel>? = null
}

/** `entity.ClassResModel` — one class a teacher may be bound through. */
class ClassResModel {
    var cid: Int = 0
    var className: String? = null
    var maxStudent: Int = 0
    var myClass: Boolean = false
    var studentCount: Int = 0
}

/** `entity.StuClassResModel` — a class on the student side. */
class StuClassResModel {
    var cid: Int = 0
    var className: String? = null
    var studentNum: Int = 0
}

/** `entity.StudentResModel` — a student row inside `StudentBean.studentInfo` (teacher-side endpoint). */
class StudentResModel {
    var campusId: String? = null
    var currentExerciseCount: Int = 0
    var currentRunCount: Int = 0
    var iconUrl: String? = null
    var sex: Int = 0
    var studentName: String? = null
    var totalExerciseCount: Int = 0
    var totalRunCount: Int = 0
    var uid: Int = 0
}

/** `entity.sport.RunHistoryBean` — one element of `api/v70230/runnings/records`. */
class RunHistoryBean {
    var appealStatus: Int = 0
    var complete: Boolean = false
    var flag: Long = 0
    var isUpload: Boolean = false
    var prize: Int? = null
    var prizeName: String? = null
    var recordId: Int = 0
    var recordUrl: String? = null
    var rrid: Int = 0
    var speed: Double = 0.0
    var sportType: Int = 0
    var startTime: Long = 0
    var status: Int = 0
    var stopTime: Long = 0
    var themeImg: String? = null
    var totalDis: Int = 0
    var totalTime: Long = 0
    var type: Int = 0
    var uuid: String? = null
    var validDis: Int = 0
    var validTime: Long = 0
}

/**
 * `entity.sport.RunHistoryDetailBean` — `api/v70320/runnings/get_one_record`.
 *
 * Declared standalone rather than extending [RunHistoryBean] the way the original does: Gson
 * flattens superclass fields into the same JSON object, and a standalone copy keeps the two
 * contracts independent when a test pins one of them.
 */
class RunHistoryDetailBean {
    var address: String? = null
    var allLocJson: String? = null
    var appealStatus: Int = 0
    var appealStatusInfo: String? = null
    var avgPower: Int = 0
    var avgStepFreq: Int = 0
    var badgeId: String? = null
    var badgeURL: String? = null
    var calorie: Int = 0
    var canAppeal: Int = 0
    var checkInterval: Int? = null
    var clickLinkNew: String? = null
    var complete: Boolean = false
    var errorCode: Int = 0
    var faceCheck: Int = 0
    var fivePointJson: String? = null
    var geeToken: String? = null
    var getPrize: Boolean = false
    var goalId: Int? = null
    var goalType: Int? = null
    var goalValue: Int? = null
    var homeAirdropImage: String? = null
    var isCheat: Int = 0
    var isUpload: Boolean = false
    var jsonFromObs: Int = 0
    var more: Boolean = true
    var policy: Int = 0
    var prize: Int? = null
    var prizeName: String? = null
    var recordId: Int = 0
    var recordUrl: String? = null
    var roomId: Int = 0
    var rrid: Int = 0
    var segmentJson: String? = null
    var selDistance: Int = 0
    var selMinRunTime: Int = 0
    var selectedUnid: Int = 0
    var signature: String? = null
    var speed: Double = 0.0
    var speedBottom: Double = 0.0
    var speedTop: Double = 0.0
    var sportType: Int = 0
    var startTime: Long = 0
    var status: Int = 0
    var statusInfo: String? = null
    var stepBottom: Int = 0
    var stepFreqStatus: Int = 0
    var stepTop: Int = 0
    var stopTime: Long = 0
    var themeImg: String? = null
    var timeInterval: Int = 0
    var totalAscent: Int = 0
    var totalDis: Int = 0
    var totalSteps: Int = 0
    var totalTime: Long = 0
    var type: Int = 0
    var uid: Int = 0
    var unCompleteReason: Int = 0
    var unauthorized: Int = 0
    var unqualifiedRate: Int = 0
    var useMobilityTools: Int = 0
    var uuid: String? = null
    var validDis: Int = 0
    var validTime: Long = 0
}

/** `entity.AllSemesterRunInfo` — `api/v37/runnings/recordssummary/all`. */
class AllSemesterRunInfo {
    var totalCount: Int = 0
    var totalDays: Int = 0
    var totalDis: Int = 0
}

/**
 * `HomePageInfo` — `api/v77/home/page`, body `{}`. Only the semester block is modelled: it is the
 * one place the live account reports the current semester and a non-zero goal.
 *
 * These are plain classes decoded with Gson, which tolerates the many extra keys in `data`.
 */
class HomePageInfo {
    var semesterInfoModel: HomeSemesterInfoModel? = null
    var semesterInfo: List<SemesterInfo>? = null
}

/**
 * `semesterInfoModel` of `api/v77/home/page`.
 *
 * Units differ from the sister endpoints and are the reason this class exists:
 *  - `semesterGoal` is **metres** (100000.0 = 100 km), while `v41`'s same-named field is 0;
 *  - `sid` is the semester the goal belongs to — the value `recordssummary` needs.
 */
class HomeSemesterInfoModel {
    var sid: Int = 0
    var sname: String? = null
    var semesterGoal: Double = 0.0
    var goalMethod: Int = -1
}
