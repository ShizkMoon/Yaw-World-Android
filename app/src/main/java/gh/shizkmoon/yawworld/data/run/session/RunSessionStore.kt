package gh.shizkmoon.yawworld.data.run.session

import android.content.Context
import androidx.core.content.edit
import com.google.gson.GsonBuilder

/**
 * Where an in-progress run lives between process lifetimes.
 *
 * Only one run can be in progress, so this is a single slot. [clear] runs when a run is finished,
 * abandoned, or found unusable (wrong schema) — a stale slot must never resurrect a run.
 */
interface RunSessionStateStore {
    fun load(): RunSessionState?

    fun save(state: RunSessionState)

    fun clear()
}

/**
 * SharedPreferences-backed slot, one JSON blob.
 *
 * JSON is written on every accepted fix (throttled by the controller) and on every status change,
 * so a process death loses at most a few seconds. `serializeSpecialFloatingPointValues` is
 * required for the same reason as in `TrackCodec`: a fix with no reported accuracy is NaN, and
 * checkpoint distances are NaN until the first judgement.
 */
class PreferencesRunSessionStore(
    context: Context,
    name: String = PREFS_NAME,
) : RunSessionStateStore {
    private val preferences = context.applicationContext.getSharedPreferences(name, Context.MODE_PRIVATE)

    override fun load(): RunSessionState? {
        val json = preferences.getString(KEY_STATE, null) ?: return null
        return runCatching { RunSessionCodec.decode(json) }.getOrNull()
    }

    override fun save(state: RunSessionState) {
        preferences.edit { putString(KEY_STATE, RunSessionCodec.encode(state)) }
    }

    override fun clear() {
        preferences.edit { remove(KEY_STATE) }
    }

    companion object {
        const val PREFS_NAME = "run_session_state"
        private const val KEY_STATE = "session"
    }
}

/** The same slot in memory, for JVM tests and for view models built without a Context. */
class InMemoryRunSessionStore(initial: RunSessionState? = null) : RunSessionStateStore {
    var stored: RunSessionState? = initial
        private set

    override fun load(): RunSessionState? = stored

    override fun save(state: RunSessionState) {
        stored = state
    }

    override fun clear() {
        stored = null
    }
}

/** JSON (de)serialisation for [RunSessionState], split out so the round trip is testable. */
internal object RunSessionCodec {
    private val gson = GsonBuilder().serializeSpecialFloatingPointValues().create()

    fun encode(state: RunSessionState): String = gson.toJson(state)

    /** A blob from another schema version is not guessed at; the run it described is gone. */
    fun decode(json: String): RunSessionState? {
        if (json.isBlank()) return null
        val state = runCatching { gson.fromJson(json, RunSessionState::class.java) }.getOrNull()
            ?: return null
        return state.takeIf { it.schemaVersion == RunSessionState.SCHEMA_VERSION }
    }
}
