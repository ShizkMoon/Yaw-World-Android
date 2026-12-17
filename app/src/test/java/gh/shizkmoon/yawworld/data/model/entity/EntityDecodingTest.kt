package gh.shizkmoon.yawworld.data.model.entity

import com.google.gson.Gson
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Decoding pins for the four entity families the client reads, built from the field tables in
 * ``.agents/knowledge/api-endpoint-contracts.md`` §9 (recovered from `entity.database.UserInfo`,
 * `entity.mine.BaseUserInfoEntity`, `entity.homepage.SemesterInfo`, `entity.SingleSemesterRunInfo`,
 * `entity.TeaClassResModel`, `entity.sport.RunHistoryBean`).
 *
 * Samples are fictional. They exist to prove that every column in the table survives Gson, that
 * the `@SerializedName` alternates still work, and that the JSON keys are the Java field names.
 */
class EntityDecodingTest {
    private val gson = Gson()

    private fun <T> decode(json: String, type: Class<T>): T = gson.fromJson(json, type)

    /** `POST api/v77/home/page` trimmed to the two blocks the client reads (names masked). */
    private val HOME_PAGE_JSON = """
        {"semesterInfoModel":{"sid":9617,"sname":"2026-2027-1","semesterGoal":100000.0,
          "semesterGoalCount":0,"goalMethod":0,"morningSemesterGoal":0.0},
         "runModel":{"totalDis":6.168},
         "semesterInfo":[{"sid":9617,"sname":"20***"},{"sid":9029,"sname":"20***"}]}
    """.trimIndent()

    // ---- UserInfo ---------------------------------------------------------

    /** All 57 fields from `.agents/knowledge/api-endpoint-contracts.md` §9, with the values chosen so a wrong mapping is visible. */
    private val userInfoJson = """
        {
          "accountBinding": 2,
          "activateEmail": true,
          "alias": "小四",
          "bIcon": "https://example.invalid/bicon.png",
          "bindingQQ": false,
          "bindingWechat": true,
          "birthday": "2003-04-05",
          "campusId": "C-01",
          "campusName": "东湖校区",
          "canUploadVideo": true,
          "classId": 401,
          "completeType": 1,
          "creditScore": 87,
          "depart": "体育学院",
          "departmentId": 12,
          "departmentSecret": 0,
          "email": "student@example.invalid",
          "endTime": 1769875200000,
          "enrollmentYear": 2023,
          "given": false,
          "grade": "2023",
          "gradeClass": "1 班",
          "hasEnum": true,
          "headPendantUrl": "https://example.invalid/pendant.png",
          "height": 170.5,
          "homePicture": "https://example.invalid/home.png",
          "icon": "https://example.invalid/icon.png",
          "infoComplete": true,
          "logout": false,
          "name": "李四",
          "nameSecret": 1,
          "nick": "小李",
          "nickname": "李四同学",
          "privilegeUser": false,
          "psign": "跑就完了",
          "psw": "",
          "registed": true,
          "role": 1,
          "roleName": "学生",
          "showClassEnum": true,
          "showCreditScore": true,
          "specialUser": false,
          "startTime": 1756684800000,
          "talent": false,
          "timestamp": 1759000000000,
          "token": "test-token-not-real",
          "uid": 4321,
          "unid": 77,
          "userTag": "晨跑",
          "username": "20230001",
          "yearSecret": 0,
          "sex": 1,
          "weight": 65.5,
          "adVisible": false,
          "recommendEnable": true,
          "creationEnable": true,
          "isDialogShowEnable": false
        }
    """.trimIndent()

    @Test
    fun userInfoDecodesEveryColumnFromTheFieldTable() {
        val user = decode(userInfoJson, UserInfo::class.java)

        assertEquals(2, user.accountBinding)
        assertTrue(user.activateEmail)
        assertEquals("小四", user.alias)
        assertEquals("https://example.invalid/bicon.png", user.bIcon)
        assertFalse(user.bindingQQ)
        assertTrue(user.bindingWechat)
        assertEquals("2003-04-05", user.birthday)
        assertEquals("C-01", user.campusId)
        assertEquals("东湖校区", user.campusName)
        assertTrue(user.canUploadVideo)
        assertEquals(401, user.classId)
        assertEquals(1, user.completeType)
        assertEquals(87, user.creditScore)
        assertEquals("体育学院", user.depart)
        assertEquals(12, user.departmentId)
        assertEquals(0, user.departmentSecret)
        assertEquals("student@example.invalid", user.email)
        assertEquals(1769875200000L, user.endTime)
        assertEquals(2023, user.enrollmentYear)
        assertEquals("2023", user.grade)
        assertEquals("1 班", user.gradeClass)
        assertTrue(user.hasEnum)
        assertEquals("https://example.invalid/pendant.png", user.headPendantUrl)
        assertEquals(170.5f, user.height, 0.001f)
        assertEquals("https://example.invalid/home.png", user.homePicture)
        assertEquals("https://example.invalid/icon.png", user.icon)
        assertTrue(user.infoComplete)
        assertFalse(user.logout)
        assertEquals("李四", user.name)
        assertEquals(1, user.nameSecret)
        assertEquals("小李", user.nick)
        assertEquals("李四同学", user.nickname)
        assertFalse(user.privilegeUser)
        assertEquals("跑就完了", user.psign)
        assertTrue(user.registed)
        assertEquals(1, user.role)
        assertEquals("学生", user.roleName)
        assertTrue(user.showClassEnum)
        assertTrue(user.showCreditScore)
        assertEquals(false, user.specialUser)
        assertEquals(1756684800000L, user.startTime)
        assertEquals(1759000000000L, user.timestamp)
        assertEquals("test-token-not-real", user.token)
        assertEquals("4321", user.uid)
        assertEquals(77, user.unid)
        assertEquals("晨跑", user.userTag)
        assertEquals("20230001", user.username)
        assertEquals(0, user.yearSecret)
        assertEquals(1, user.sex)
        assertEquals(65.5f, user.weight, 0.001f)
        assertFalse(user.adVisible)
        assertTrue(user.recommendEnable)
        assertTrue(user.creationEnable)
        assertFalse(user.isDialogShowEnable)
    }

    @Test
    fun userInfoAcceptsTheSerializedNameAlternates() {
        val lowerBicon = decode("""{"uid": 1, "bicon": "b.png"}""", UserInfo::class.java)
        assertEquals("b.png", lowerBicon.bIcon)

        val camelNick = decode("""{"uid": 1, "nickName": "阿昵"}""", UserInfo::class.java)
        assertEquals("阿昵", camelNick.nickname)

        val snakeNick = decode("""{"uid": 1, "nick_name": "阿昵2"}""", UserInfo::class.java)
        assertEquals("阿昵2", snakeNick.nickname)
    }

    @Test
    fun userInfoDefaultsMatchTheOriginalClass() {
        val user = decode("""{"uid": 9}""", UserInfo::class.java)

        assertEquals("9", user.uid)
        // Entity defaults: sex = -1, weight = 0, adVisible/recommendEnable = false.
        assertEquals(-1, user.sex)
        assertEquals(0f, user.weight, 0.0f)
        assertFalse(user.adVisible)
        assertFalse(user.recommendEnable)
        // accountBinding is Integer and the original getter returns 2 when it is null.
        assertNull(user.accountBinding)
    }

    /**
     * The live API sends `uid` as a string. The decompiled entity had `int`, which worked only
     * while the value happened to be an `int`-sized number; a non-numeric or over-int id would
     * have failed the whole `user/info` payload.
     */
    @Test
    fun uidIsKeptAsTheStringTheServerSends() {
        val user = decode(
            """{"uid":"14865409","username":"20231234"}""",
            UserInfo::class.java,
        )
        assertEquals("14865409", user.uid)
        assertEquals("20231234", user.username)

        val nonNumeric = decode("""{"uid":"student-9527"}""", UserInfo::class.java)
        assertEquals("student-9527", nonNumeric.uid)

        val missing = decode("""{"nickname":"阿七"}""", UserInfo::class.java)
        assertNull(missing.uid)

        val base = decode("""{"uid":"14865409"}""", BaseUserInfoEntity::class.java)
        assertEquals("14865409", base.uid)
    }

    @Test
    fun homePagePageCarriesTheSemesterGoalInMetresAndItsSid() {
        val page = decode(HOME_PAGE_JSON, HomePageInfo::class.java)

        val model = page.semesterInfoModel!!
        assertEquals(9617, model.sid)
        assertEquals(100000.0, model.semesterGoal, 1e-9)
        assertEquals(0, model.goalMethod)
        assertEquals("2026-2027-1", model.sname)
        // The extra keys of the real payload (`runModel`, `configModel`, …) are ignored.
        assertEquals(2, page.semesterInfo!!.size)
    }

    // ---- BaseUserInfoEntity -----------------------------------------------

    @Test
    fun baseUserInfoDecodesTheMineTabFields() {
        val base = decode(
            """
            {
              "authorType": 1,
              "bicon": "b.png",
              "campusName": "东湖校区",
              "departmentName": "体育学院",
              "enrollmentYear": 2023,
              "gender": 1,
              "icon": "i.png",
              "name": "李四",
              "perSign": "跑就完了",
              "uid": 4321
            }
            """.trimIndent(),
            BaseUserInfoEntity::class.java,
        )

        assertEquals("4321", base.uid)
        assertEquals("李四", base.name)
        assertEquals("东湖校区", base.campusName)
        assertEquals("体育学院", base.departmentName)
        assertEquals(2023, base.enrollmentYear)
        assertEquals(1, base.gender)
        assertEquals("跑就完了", base.perSign)
    }

    // ---- SemesterInfo / SingleSemesterRunInfo -----------------------------

    @Test
    fun semesterInfoDecodesDatesAsEpochMilliseconds() {
        val semester = decode(
            """{"endDate": 1769875200000, "sid": 15, "sname": "2026-2027 学年第一学期", "startDate": 1756684800000, "viewType": 2}""",
            SemesterInfo::class.java,
        )

        assertEquals(15, semester.sid)
        assertEquals("2026-2027 学年第一学期", semester.sname)
        assertEquals(1756684800000L, semester.startDate)
        assertEquals(1769875200000L, semester.endDate)
        assertEquals(2, semester.viewType)
    }

    @Test
    fun singleSemesterRunInfoDecodesTheFiveFields() {
        val info = decode(
            """{"semesterCount": 18, "semesterDis": 42300, "semesterValidCount": 15, "semesterValidDis": 38600, "sname": "2026-2027 学年第一学期"}""",
            SingleSemesterRunInfo::class.java,
        )

        assertEquals(18, info.semesterCount)
        assertEquals(42300, info.semesterDis)
        assertEquals(15, info.semesterValidCount)
        assertEquals(38600, info.semesterValidDis)
        assertEquals("2026-2027 学年第一学期", info.sname)
    }

    // ---- Teacher / class models ------------------------------------------

    @Test
    fun teacherClassModelsDecodeTheBindingList() {
        // `TeaClassResModel` 不再被生产代码解码（成表在 core 的 `teacherList`）， Gson 仍要能
        // 吃下整张字段表——实体类是官方响应的字段对照，删除即失去核对基准。
        val root = decode(
            """
            {
              "endTime": 1769875200000,
              "quitClass": 0,
              "semesterName": "2026-2027 学年第一学期",
              "startTime": 1756684800000,
              "systemTime": 1761000000000,
              "teacherResModels": [
                {
                  "campusId": "C-01",
                  "classResModels": [
                    {"cid": 401, "className": "2024 级体育 1 班", "maxStudent": 50, "myClass": true, "studentCount": 42}
                  ],
                  "mid": 9001,
                  "myTeacher": true,
                  "teacherName": "林知夏"
                }
              ]
            }
            """.trimIndent(),
            TeaClassResModel::class.java,
        )

        assertEquals("2026-2027 学年第一学期", root.semesterName)
        assertEquals(0, root.quitClass)
        val row = root.teacherResModels!!.single()
        assertEquals(9001, row.mid)
        assertEquals("林知夏", row.teacherName)
        assertEquals("C-01", row.campusId)
        assertTrue(row.myTeacher)
        val clazz = row.classResModels!!.single()
        assertEquals(401, clazz.cid)
        assertEquals("2024 级体育 1 班", clazz.className)
        assertTrue(clazz.myClass)
        assertEquals(42, clazz.studentCount)
        assertEquals(50, clazz.maxStudent)
    }

    @Test
    fun studentSideClassAndRosterModelsDecode() {
        val stuClass = decode(
            """{"cid": 401, "className": "2024 级体育 1 班", "studentNum": 42}""",
            StuClassResModel::class.java,
        )
        assertEquals(401, stuClass.cid)
        assertEquals("2024 级体育 1 班", stuClass.className)
        assertEquals(42, stuClass.studentNum)

        val student = decode(
            """
            {
              "campusId": "C-01",
              "currentExerciseCount": 3,
              "currentRunCount": 5,
              "iconUrl": "i.png",
              "sex": 1,
              "studentName": "王五",
              "totalExerciseCount": 30,
              "totalRunCount": 44,
              "uid": 4322
            }
            """.trimIndent(),
            StudentResModel::class.java,
        )
        assertEquals(4322, student.uid)
        assertEquals("王五", student.studentName)
        assertEquals(5, student.currentRunCount)
        assertEquals(44, student.totalRunCount)
    }

    // ---- Run history ------------------------------------------------------

    @Test
    fun runHistoryBeanDecodesTheListContract() {
        val bean = decode(
            """
            {
              "appealStatus": 1,
              "complete": true,
              "flag": 1759000000000,
              "isUpload": true,
              "prize": 0,
              "prizeName": "",
              "recordId": 88001,
              "recordUrl": "https://example.invalid/record.json",
              "rrid": 77001,
              "speed": 2.35,
              "sportType": 1,
              "startTime": 1761800000,
              "status": 1,
              "stopTime": 1761801800,
              "themeImg": "https://example.invalid/theme.png",
              "totalDis": 2480,
              "totalTime": 1122,
              "type": 1,
              "uuid": "uuid-77001",
              "validDis": 2400,
              "validTime": 1100
            }
            """.trimIndent(),
            RunHistoryBean::class.java,
        )

        assertEquals(77001, bean.rrid)
        assertEquals(88001, bean.recordId)
        assertEquals("uuid-77001", bean.uuid)
        assertEquals(2480, bean.totalDis)
        assertEquals(1122L, bean.totalTime)
        assertEquals(2400, bean.validDis)
        assertEquals(1761800000L, bean.startTime)
        assertEquals(1761801800L, bean.stopTime)
        assertEquals(2.35, bean.speed, 0.0)
        assertEquals(1, bean.sportType)
        assertEquals(1, bean.type)
        assertTrue(bean.complete)
        assertTrue(bean.isUpload)
        assertEquals(1, bean.appealStatus)
    }

    @Test
    fun runHistoryDetailBeanCarriesTheDetailOnlyFields() {
        val detail = decode(
            """
            {
              "address": "东湖环线 3 号门",
              "avgPower": 120,
              "avgStepFreq": 168,
              "calorie": 145,
              "canAppeal": 1,
              "isCheat": 0,
              "rrid": 77001,
              "speed": 2.2,
              "statusInfo": "成绩有效",
              "totalDis": 2480,
              "totalSteps": 3120,
              "totalTime": 1122,
              "uuid": "uuid-77001",
              "validDis": 2400
            }
            """.trimIndent(),
            RunHistoryDetailBean::class.java,
        )

        assertEquals("东湖环线 3 号门", detail.address)
        assertEquals(145, detail.calorie)
        assertEquals(3120, detail.totalSteps)
        assertEquals(168, detail.avgStepFreq)
        assertEquals("成绩有效", detail.statusInfo)
        assertEquals(1, detail.canAppeal)
        assertEquals(77001, detail.rrid)
    }

    @Test
    fun runHistoryBeanIgnoresUnknownServerFields() {
        val bean = decode(
            """{"rrid": 1, "startTime": 1761800000, "aFieldFromTheFuture": {"nested": true}}""",
            RunHistoryBean::class.java,
        )

        assertEquals(1, bean.rrid)
        assertEquals(0, bean.totalDis)
    }

    @Test
    fun jsonRoundTripKeepsTheFieldNamesGsonWrites() {
        val user = decode(userInfoJson, UserInfo::class.java)
        val encoded = gson.toJson(user)
        val again = JsonParser.parseString(encoded).asJsonObject

        // Written under the @SerializedName key, not the Java field name.
        assertEquals("https://example.invalid/bicon.png", again.get("bIcon").asString)
        assertEquals("李四同学", again.get("nickname").asString)
        assertEquals("4321", again.get("uid").asString)
    }
}
