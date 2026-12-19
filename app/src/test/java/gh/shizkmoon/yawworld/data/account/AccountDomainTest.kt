package gh.shizkmoon.yawworld.data.account

import gh.shizkmoon.yawworld.data.session.SessionRepository
import gh.shizkmoon.yawworld.data.session.UserSession
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private fun session(uid: Int) = UserSession(
    token = "t",
    uid = uid,
    account = "a",
    displayName = "跑者",
    school = "Demo University Main Campus",
    unid = "18401",
)

private class RecordingSession : SessionRepository {
    private val flow = MutableStateFlow<UserSession?>(session(777))
    /** Every save() the domain made, for tests that watch the sync. */
    val saves = mutableListOf<UserSession>()
    override val session: MutableStateFlow<UserSession?> = flow
    override fun save(session: UserSession) {
        saves.add(session)
        flow.value = session
    }
    override fun clear() {
        flow.value = null
    }
}

private class MemoryStore : AccountStore {
    val files = mutableMapOf<Int, AccountProfile>()
    override suspend fun read(uid: Int): AccountProfile? = files[uid]
    override suspend fun write(profile: AccountProfile) {
        files[profile.uid] = profile
    }
}

class AccountCodecTest {
    @Test
    fun theProfileRoundTripsThroughItsOwnJson() {
        val profile = AccountProfile(
            uid = 42,
            savedAtMillis = 7L,
            unid = "18401",
            campusName = "Demo University Main Campus",
            displayName = "跑者",
            studentNo = "12345",
            sex = 1,
            weight = 67.0,
            enrolment = AccountProfile.Enrolment(
                mid = 9,
                cid = 301,
                teacherName = "林知夏",
                className = "田径教研室",
                quitClass = true,
                semesterName = "2026-2027-1",
            ),
        )
        val parsed = AccountCodec.decode(AccountCodec.encode(profile))
        assertEquals(profile, parsed)
        assertFalse("quitClass=true is not a live binding", parsed!!.isBound)
    }

    @Test
    fun anUnboundProfileRoundTripsWithNullEnrolment() {
        val profile = AccountProfile(uid = 43, sex = 0, weight = null)
        val parsed = AccountCodec.decode(AccountCodec.encode(profile))
        assertEquals(profile, parsed)
        assertNull(parsed!!.enrolment)
        assertFalse(parsed.isBound)
        assertTrue("a non-enrolment profile still carries sex/weight", parsed.sex == 0)
    }

    @Test
    fun aForeignSchemaOrGarbageIsNotAProfile() {
        assertNull(AccountCodec.decode(null))
        assertNull(AccountCodec.decode(""))
        assertNull(AccountCodec.decode("not json"))
        assertNull(AccountCodec.decode("""{"schemaVersion":9,"uid":1}"""))
        assertNull("uid missing", AccountCodec.decode("""{"schemaVersion":1}"""))
    }
}

class AccountDomainTest {

    @Test
    fun theRestoredSessionLoadsItsCachedProfile() = runTest {
        val sessionRepository = RecordingSession()
        val store = MemoryStore()
        store.files[777] = AccountProfile(uid = 777, sex = 0, weight = 54.0)
        val resets = mutableListOf<String>()
        val domain = AccountDomain(
            sessionRepository = sessionRepository,
            store = store,
            scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
            onSwitch = listOf({ resets.add("board") }),
        )
        domain.start()
        assertEquals("the cached profile loaded", 0, domain.profile?.sex)
        assertEquals(54.0, domain.profile!!.weight!!, 0.001)
        assertTrue(resets.isEmpty())
    }

    @Test
    fun aSwitchResetsTheHoldersAndLoadsTheNewProfile() = runTest {
        val sessionRepository = RecordingSession()
        val store = MemoryStore()
        store.files[777] = AccountProfile(uid = 777, sex = 1)
        store.files[888] = AccountProfile(uid = 888, sex = 0)
        val resets = mutableListOf<String>()
        val domain = AccountDomain(
            sessionRepository = sessionRepository,
            store = store,
            scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
            onSwitch = listOf({ resets.add("board") }),
        )
        domain.start()
        assertEquals(1, domain.profile?.sex)

        sessionRepository.save(session(888))
        assertEquals(0, domain.profile?.sex)
        assertEquals("the holders reset exactly once per switch", listOf("board"), resets)
    }

    @Test
    fun aSignOutDropsTheInMemoryProfileAndKeepsTheDiskCopy() = runTest {
        val sessionRepository = RecordingSession()
        val store = MemoryStore()
        store.files[777] = AccountProfile(uid = 777, sex = 1)
        val domain = AccountDomain(
            sessionRepository = sessionRepository,
            store = store,
            scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        domain.start()
        org.junit.Assert.assertNotNull("the cached profile loaded", domain.profile)

        sessionRepository.clear()
        assertNull(domain.profile)
        assertEquals("the on-disk profile survives the sign-out", 1, store.files.size)
        assertEquals(-1, domain.ownerUid)
    }

    @Test
    fun aSignOutRunsTheOnSwitchHolders() = runTest {
        val sessionRepository = RecordingSession()
        val store = MemoryStore()
        store.files[777] = AccountProfile(uid = 777, sex = 1)
        val resets = mutableListOf<String>()
        val domain = AccountDomain(
            sessionRepository = sessionRepository,
            store = store,
            scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
            onSwitch = listOf({ resets.add("run") }),
        )
        domain.start()
        assertTrue(resets.isEmpty())

        sessionRepository.clear()
        assertEquals(listOf("run"), resets)
    }

    @Test
    fun updateMergesIntoTheCachedProfileAndPersistsIt() = runTest {
        val sessionRepository = RecordingSession()
        val store = MemoryStore()
        val domain = AccountDomain(
            sessionRepository = sessionRepository,
            store = store,
            scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        domain.start()

        domain.update(sessionUid = 777) { profile ->
            profile.copy(sex = 1, weight = 67.0, studentNo = "12345")
        }
        val stored = store.files[777]!!
        assertEquals(1, stored.sex)
        assertEquals(67.0, stored.weight!!, 0.001)
        assertEquals("12345", stored.studentNo)
        assertEquals("the session's own fields minted the cold profile", "18401", stored.unid)
    }

    @Test
    fun aRenamedCampusRefreshesTheSessionSchool() = runTest {
        val sessionRepository = RecordingSession()
        val domain = AccountDomain(
            sessionRepository = sessionRepository,
            store = MemoryStore(),
            scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        domain.start()

        // The facts carry the campus name (and nickname) the server uses now; the session was
        // signed in under older spellings (the login-time strings the restored session froze).
        // The update makes the session follow both — the mod chain hashes exactly the session's
        // school.
        domain.update(sessionUid = 777) { profile ->
            profile.copy(campusName = "Demo University South Campus", displayName = "Runner")
        }
        assertEquals(
            "the session follows the server's current spelling",
            "Demo University South Campus",
            sessionRepository.session.value!!.school,
        )
        assertEquals("the nickname follows too", "Runner", sessionRepository.session.value!!.displayName)
        assertEquals(1, sessionRepository.saves.size)

        // A same-name update saves nothing: the session is already the server's spelling.
        domain.update(sessionUid = 777) { profile -> profile.copy(sex = 1) }
        assertEquals("no sync when the spelling already matches", 1, sessionRepository.saves.size)
    }

    @Test
    fun selectTeacherWritesTheEnrolmentAndMirrorsTheFlow() = runTest {        val sessionRepository = RecordingSession()
        val domain = AccountDomain(
            sessionRepository = sessionRepository,
            store = MemoryStore(),
            scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        domain.start()

        val teacher = gh.shizkmoon.yawworld.data.model.Teacher(
            id = "mid-9", name = "林知夏", title = "讲师", className = "周三 12 节体适能",
            classId = 301, teacherMid = 9, isBound = true,
        )
        domain.selectTeacher(sessionUid = 777, teacher = teacher)
        assertEquals("林知夏", domain.selectedTeacher.value?.name)
        val profile = domain.profile!!
        assertEquals(9, profile.enrolment!!.mid)
        assertEquals(301, profile.enrolment!!.cid)
        assertTrue(profile.isBound)

        domain.selectTeacher(sessionUid = 777, teacher = null)
        assertNull(domain.selectedTeacher.value)
        assertNull(domain.profile!!.enrolment)
    }

}
