package gh.shizkmoon.yawworld.data.simulator

import android.content.Context
import androidx.core.content.edit
import com.google.gson.Gson

/**
 * The simulator page's custom inputs, as the device remembers them across launches.
 *
 * [distanceKm] is the mileage slider's value, [physio] the physiological sliders' `key → value`.
 * Both halves are nullable so an absent key reads as "not remembered" instead of a fabricated 0
 * — the restoring side falls back to the page's own defaults per half, never wholesale.
 */
data class SimulatorParams(
    /** The mileage slider's value, kilometres; null when the blob predates the field or omits it. */
    val distanceKm: Float? = null,
    /** The physiological sliders' wire keys to their values; unknown keys are ignored on restore. */
    val physio: Map<String, Float>? = null,
)

/** The device-level store the record page's parameters ride across launches; faked in JVM tests. */
interface SimulatorParamsStore {
    fun read(): SimulatorParams?

    fun write(params: SimulatorParams)
}

/** Parses the stored blob; split out from the SharedPreferences shell so JVM tests can pin it. */
internal object SimulatorParamsCodec {
    private val gson = Gson()

    fun encode(params: SimulatorParams): String = gson.toJson(params)

    /**
     * Null for anything the runner would not recognise as their own parameters: a blank entry,
     * a blob Gson cannot read, or one that is not an object. A damaged store degrades to the
     * page's defaults, never to a half-readable plan.
     *
     * Gson builds a `Map<String, Float>` field's values as `Double` (its default for numeric
     * map values without a type adapter), so a bare restore would throw `ClassCastException`
     * at the first unboxing. The physio map is therefore re-typed here, key by key: anything
     * that is not a finite number drops out of the map rather than crashing the restore.
     */
    fun decode(json: String?): SimulatorParams? {
        if (json.isNullOrBlank()) return null
        val raw = runCatching { gson.fromJson(json, SimulatorParams::class.java) }
            .getOrNull() ?: return null
        val physio = raw.physio?.mapValues { (_, value) ->
            runCatching { (value as Number).toFloat() }.getOrNull()
        }?.filterValues { it != null }?.mapValues { (_, value) -> value!! }
        val distance = raw.distanceKm?.let { runCatching { (it as Number).toFloat() }.getOrNull() }
        return SimulatorParams(distanceKm = distance, physio = physio)
            .takeIf { it.distanceKm != null || !physio.isNullOrEmpty() }
    }
}

/**
 * Device-level storage for the record page's custom parameters: one JSON blob in
 * SharedPreferences, next to the session's own store (plain prefs, the same TODO(security)
 * posture as `SessionStore` — nothing here is a credential).
 *
 * Deliberately not keyed by account and not cleared on sign-out (2026-12-10 用户口径：设备级缓存)
 * — the sliders describe the phone owner's body, not the account's.
 */
class SharedPreferencesSimulatorParamsStore(context: Context) : SimulatorParamsStore {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun read(): SimulatorParams? = SimulatorParamsCodec.decode(prefs.getString(KEY_PARAMS, null))

    override fun write(params: SimulatorParams) {
        prefs.edit { putString(KEY_PARAMS, SimulatorParamsCodec.encode(params)) }
    }

    private companion object {
        const val PREFS_NAME = "simulator_params"
        const val KEY_PARAMS = "params"
    }
}
