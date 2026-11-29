package gh.shizkmoon.yawworld.data.teacher

import android.content.Context
import androidx.core.content.edit
import gh.shizkmoon.yawworld.data.model.Teacher
import com.google.gson.Gson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Where the binding survives a restart.
 *
 * Split out from [SelectedTeacherStore] so the store itself stays Android-free and unit-testable
 * with an in-memory fake, exactly like [gh.shizkmoon.yawworld.data.run.track.RunTrackStore].
 */
interface TeacherBindingStorage {
    fun read(): String?

    fun write(json: String)

    fun clear()
}

/**
 * The binding lives on this device only: the class it was chosen from is not synced anywhere, and
 * the run records keep the coach name as a snapshot anyway.
 */
class PreferencesTeacherBindingStorage(
    context: Context,
    name: String = PREFS_NAME,
) : TeacherBindingStorage {
    private val preferences = context.getSharedPreferences(name, Context.MODE_PRIVATE)

    override fun read(): String? = preferences.getString(KEY_TEACHER, null)

    override fun write(json: String) {
        preferences.edit { putString(KEY_TEACHER, json) }
    }

    override fun clear() {
        preferences.edit { remove(KEY_TEACHER) }
    }

    companion object {
        const val PREFS_NAME = "teacher_binding"
        private const val KEY_TEACHER = "selected_teacher"
    }
}

/**
 * The currently bound teacher.
 *
 * Written through on every change and re-read at construction, so the run screen and 我的 agree
 * across a process restart. Passing no storage keeps the old in-memory behaviour for unit tests
 * and for wiring that has no Context.
 */
class SelectedTeacherStore(
    private val storage: TeacherBindingStorage? = null,
    private val gson: Gson = Gson(),
) {
    private val _selected = MutableStateFlow(readPersisted())
    val selected: StateFlow<Teacher?> = _selected.asStateFlow()

    fun select(teacher: Teacher) {
        _selected.value = teacher
        storage?.let { target -> runCatching { target.write(gson.toJson(teacher)) } }
    }

    fun clear() {
        _selected.value = null
        storage?.let { target -> runCatching { target.clear() } }
    }

    private fun readPersisted(): Teacher? {
        val json = storage?.read()?.takeIf(String::isNotBlank) ?: return null
        return runCatching { gson.fromJson(json, Teacher::class.java) }
            .getOrNull()
            ?.takeIf { it.id.isNotBlank() && it.name.isNotBlank() }
    }
}
