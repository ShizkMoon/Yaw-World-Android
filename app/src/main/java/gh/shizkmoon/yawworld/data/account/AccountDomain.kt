package gh.shizkmoon.yawworld.data.account

import gh.shizkmoon.yawworld.data.diagnostics.DiagnosticsLog
import gh.shizkmoon.yawworld.data.model.Teacher
import gh.shizkmoon.yawworld.data.session.SessionRepository
import gh.shizkmoon.yawworld.data.session.UserSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * The account domain's one entry point: watches the session's uid and owns everything that must
 * switch with it (2026-12-06 用户口径：一个账号域持有者管资料与老师绑定).
 *
 * Two jobs:
 *
 * - **Load** the uid's [AccountProfile] on session arrival and keep the current one in memory
 *   ([profile]); writers go through [update]. A session without an account clears it.
 * - **Clear on switch** the process-wide holders that belong to the previous account: the
 *   checkpoint board and anything registered via [onSwitch]. Sign-out and a server-rejected
 *   session both funnel through [clearCurrent] (the session itself is cleared by the auth layer;
 *   this drops the in-memory profile and the holders).
 *
 * The class holds no Android types and no network face; what it watches is the session flow the
 * auth layer already maintains.
 */
class AccountDomain(
    private val sessionRepository: SessionRepository,
    private val store: AccountStore,
    private val scope: CoroutineScope,
    /** Holders to reset when the account switches or signs out; the board is the first member. */
    private val onSwitch: List<() -> Unit> = emptyList(),
    private val wallClock: () -> Long = System::currentTimeMillis,
) {
    private var watchJob: Job? = null

    @Volatile
    private var current: AccountProfile? = null

    /**
     * The semester's teacher binding as the pages read it. The store's [Teacher]-shaped face: the
     * binding itself lives in [AccountProfile.Enrolment] (a snapshot of the server's facts), this
     * flow mirrors it for the run console, 我的 and the teacher page (2026-12-06 账号域整改：
     * SelectedTeacherStore 退役，绑定随个人资料一起缓存).
     */
    private val _selectedTeacher = MutableStateFlow<Teacher?>(null)
    val selectedTeacher: StateFlow<Teacher?> = _selectedTeacher.asStateFlow()

    /** The signed-in account's cached profile, or null before it loads / after a sign-out. */
    val profile: AccountProfile?
        get() = current

    /**
     * The uid the current profile belongs to; -1 when none. Readers that sign facts with an
     * owner (the run records' `ownerUid`) use this rather than re-deriving the session.
     */
    val ownerUid: Int get() = current?.uid ?: -1

    /** Starts watching; every session emission (restored, switched, cleared) drives the state. */
    fun start() {
        if (watchJob?.isActive == true) return
        watchJob = scope.launch {
            sessionRepository.session.collect { session -> onSession(session) }
        }
    }

    /**
     * The profile of [uid], from memory when it is the current one, else straight from the store.
     * Upload-retry paths that hold a record's [AccountProfile.ownerUid][owner] ask here instead
     * of trusting the signed-in session.
     */
    suspend fun profileOf(uid: Int): AccountProfile? {
        current?.takeIf { it.uid == uid }?.let { return it }
        return runCatching { store.read(uid) }.getOrNull()
    }

    /**
     * Merges [facts] into [uid]'s profile and persists it. A cold account is minted from the
     * current session's fields first; a session whose uid differs from [uid] is refused — the
     * writer that holds facts the store does not (the teacher page after a bind, the profile
     * read after `user/info`) calls this.
     */
    suspend fun update(sessionUid: Int, facts: (AccountProfile) -> AccountProfile) {
        val session = sessionRepository.session.value?.takeIf { it.uid == sessionUid } ?: return
        val base = profileOf(sessionUid) ?: AccountProfile(
            uid = sessionUid,
            savedAtMillis = wallClock(),
            unid = session.unid,
            campusName = session.school,
            displayName = session.displayName,
            studentNo = session.studentNo.orEmpty(),
        )
        val next = facts(base).copy(savedAtMillis = wallClock())
        current = next
        runCatching { store.write(next) }.onFailure { error ->
            DiagnosticsLog.w(TAG, "profile write failed: ${error.message}")
        }
        // 会话的 school 是 mod 链的查找键，而它在登录时冻结：服务端改过校区名（或旧登录存下
        // 旧拼写）后，恢复的会话一直拿旧名算 hash——「本校暂无可用 mod」直到档案读带回新名。
        // 上面的 facts 携带服务端现在用的 campusName；与会话不一致时会话跟着走（2026-12-10
        // 实机：旧登录会话拿 7 字符旧名查 mod，清单查无此校）。displayName 同理跟随。同 uid
        // 重发只会触发 onSession 的同 uid 早退，不构成循环。日志只记长度，不落校名。
        val schoolFollows = next.campusName.isNotBlank() && next.campusName != session.school
        val nameFollows = next.displayName.isNotBlank() && next.displayName != session.displayName
        if (schoolFollows || nameFollows) {
            DiagnosticsLog.i(
                TAG,
                "session follows the server's facts " +
                    "(school ${session.school.length} -> ${if (schoolFollows) next.campusName.length else session.school.length} chars, " +
                    "name ${session.displayName.length} -> ${if (nameFollows) next.displayName.length else session.displayName.length} chars)",
            )
            sessionRepository.save(
                session.copy(
                    school = if (schoolFollows) next.campusName else session.school,
                    displayName = if (nameFollows) next.displayName else session.displayName,
                ),
            )
        }
    }

    /** The [update] overload that takes the session object directly. */
    suspend fun update(session: UserSession?, facts: (AccountProfile) -> AccountProfile) {
        session ?: return
        update(sessionUid = session.uid, facts = facts)
    }

    /**
     * A server-rejected session or a sign-out: the auth layer cleared the session; this drops the
     * in-memory profile and resets the registered holders. The on-disk profile stays — the same
     * account signs back in and the cache hits.
     */
    fun clearCurrent() {
        current = null
        _selectedTeacher.value = null
        resetHolders()
    }

    /**
     * Records the binding the teacher page just proved (a bind, an unbind, or a re-read that
     * found the mirror stale). The [Teacher] row carries the ids the snapshot needs; null clears
     * it (the unbind path).
     */
    suspend fun selectTeacher(sessionUid: Int, teacher: Teacher?) {
        update(sessionUid = sessionUid) { profile ->
            profile.copy(
                enrolment = teacher?.let {
                    AccountProfile.Enrolment(
                        mid = it.teacherMid ?: 0,
                        cid = it.classId ?: 0,
                        teacherName = it.name,
                        className = it.className,
                        myTeacher = true,
                        quitClass = false,
                        semesterName = profile.enrolment?.semesterName,
                    )
                },
            )
        }
        _selectedTeacher.value = teacher
    }

    private suspend fun onSession(session: UserSession?) {
        val uid = session?.uid ?: run {
            if (current != null) {
                DiagnosticsLog.i(TAG, "session gone; dropping the in-memory profile")
                clearCurrent()
            }
            return
        }
        if (current?.uid == uid) return
        val loaded = runCatching { store.read(uid) }.getOrNull()
        if (current != null) resetHolders()
        current = loaded
        _selectedTeacher.value = loaded?.enrolment?.let { enrolment ->
            if (enrolment.myTeacher && !enrolment.quitClass) {
                Teacher(
                    id = "mid-${enrolment.mid}",
                    name = enrolment.teacherName,
                    title = gh.shizkmoon.yawworld.data.teacher.TeacherMapping.UNKNOWN_TITLE,
                    className = enrolment.className,
                    tags = listOfNotNull(enrolment.className.takeIf(String::isNotBlank)),
                    classId = enrolment.cid.takeIf { it > 0 },
                    teacherMid = enrolment.mid.takeIf { it > 0 },
                    isBound = true,
                )
            } else {
                null
            }
        }
        DiagnosticsLog.i(TAG, "account domain: uid $uid, profile ${if (loaded != null) "cached" else "cold"}")
    }

    private fun resetHolders() {
        onSwitch.forEach { action ->
            runCatching { action() }.onFailure { error ->
                DiagnosticsLog.w(TAG, "holder reset failed: ${error.message}")
            }
        }
    }

    private companion object {
        const val TAG = "AccountDomain"
    }
}
