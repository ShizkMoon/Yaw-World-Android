package gh.shizkmoon.yawworld.data.campus

import gh.shizkmoon.yawworld.data.diagnostics.DiagnosticsLog
import gh.shizkmoon.yawworld.data.schoolroads.SchoolModNotPublishedException
import gh.shizkmoon.yawworld.data.schoolroads.SchoolModPick
import gh.shizkmoon.yawworld.data.schoolroads.SchoolModRepository
import gh.shizkmoon.yawworld.data.schoolroads.SchoolKey
import gh.shizkmoon.yawworld.data.run.RunPolicy
import gh.shizkmoon.yawworld.data.runarea.RunFence
import gh.shizkmoon.yawworld.data.run.RunPolicyRepository
import gh.shizkmoon.yawworld.data.runarea.RunFenceRepository

/**
 * The campus-level scheduler: one [CampusDocument] per school, assembled from whatever sources
 * answer, cached on disk, and served whole to every reader.
 *
 * Fill order per segment, cheapest first:
 *
 * - **roads** — the school mod ([SchoolModRepository]) is the only source; a school with no
 *   published mod simply has no roads segment, and the simulation page then has no network to
 *   plan through. The mod's ref rides the stamp.
 * - **policy / fence** — stored first; a stale or missing segment comes from the school mod
 *   (stamped `"mod"`); only when the mod carries no usable segment does the official chain
 *   ([RunPolicyRepository] / [RunFenceRepository]) answer, stamped `"server"` (2026-12-07 用户
 *   口径：先缓存后 mod 最后官方). Staleness follows [MAX_AGE_MILLIS], the same 一学期 rule the
 *   run-zone cache kept (2026-12-05 用户口径：fence/rules 是准常量).
 *
 * The caller hands in the school string as the session spells it; the digest is computed here so
 * there is exactly one place the two key rules meet. Failures of one segment never erase the
 * others: the returned document carries what it has, and the page states the gap.
 */
class CampusRepository(
    private val store: CampusStore,
    private val mods: SchoolModRepository,
    private val runPolicyRepository: RunPolicyRepository,
    private val runFenceRepository: RunFenceRepository,
    /** The campus id (`selectedUnid`) the policy request needs; -1 when unknown. */
    private val selectUnid: () -> Int = { -1 },
    private val wallClock: () -> Long = System::currentTimeMillis,
) {

    /**
     * The campus document for [school], filled as far as the sources allow.
     *
     * Roads are refreshed when [force] is set (the ref-switch path passes it) — otherwise a
     * stored roads segment is kept without asking the mod repository again. Policy/fence follow
     * the staleness rule regardless: the official chain is consulted whenever the stored stamps
     * are older than [MAX_AGE_MILLIS] or the segment is missing.
     */
    suspend fun load(school: String, force: Boolean = false): CampusDocument {
        val digest = SchoolKey.digestOf(school)
        val existing = if (digest.isNotBlank()) store.read(digest) else null
        var document = existing ?: CampusDocument(
            school = school,
            digest = digest,
            savedAtMillis = wallClock(),
        )
        if (document.school.isBlank()) document = document.copy(school = school)

        // One mod read serves roads (the only source) and the stored-first policy/fence fallback.
        var modPick: SchoolModPick? = null
        var modLoaded = false
        suspend fun loadMod(): SchoolModPick? {
            if (!modLoaded) {
                modLoaded = true
                modPick = try {
                    mods.load(school, force).getOrThrow()
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (notPublished: SchoolModNotPublishedException) {
                    // A configuration gap, not an error: the mod segments stay absent.
                    DiagnosticsLog.i(TAG, "no published mod for the campus; mod segments stay absent")
                    null
                } catch (error: Exception) {
                    DiagnosticsLog.w(TAG, "mod unavailable: ${error.message}")
                    null
                }
            }
            return modPick
        }
        suspend fun modDocument(): CampusDocument? =
            loadMod()?.let { pick -> CampusDocument.fromJson(pick.text, digest, school) }

        // ---- roads: the mod is the only source -----------------------------------------------
        if (document.roads == null || force) {
            val pick = loadMod()
            if (pick != null) {
                val parsed = runCatching {
                    com.google.gson.JsonParser.parseString(pick.text).asJsonObject
                        .getAsJsonObject("roads")
                }.getOrNull()
                if (parsed != null) {
                    document = document.copy(
                        roads = parsed,
                        roadsStamp = CampusDocument.Stamp(at = wallClock(), from = pick.ref),
                    )
                }
            }
        }

        // ---- policy / fence: stored → mod → official ------------------------------------------
        // A server-stamped policy is the official chain's half fold (no pace floor, no windows):
        // when the mod carries the full folded object it replaces the server's, even un-staled —
        // the sim's preview judgement reads this document and must judge by the same rule the
        // history page does (2026-12-16：store() 曾把 mod 完整 policy 盖成半份，漏判 11'40"/km).
        val serverHalfPolicy = document.policyStamp?.from == CampusDocument.FROM_SERVER
        if (document.policyStamp == null || stale(document.policyStamp) || !document.hasPolicy || serverHalfPolicy) {
            val mod = modDocument()
            if (mod != null && mod.hasPolicy) {
                document = document.copy(
                    policy = mod.policy,
                    policyStamp = CampusDocument.Stamp(at = wallClock(), from = CampusDocument.FROM_MOD),
                )
            } else if (!serverHalfPolicy) {
                runPolicyRepository.fetch(selectUnid = selectUnid())
                    .onSuccess { policy ->
                        document = document.copy(
                            policy = policyFold(policy),
                            policyStamp = CampusDocument.Stamp(at = wallClock(), from = CampusDocument.FROM_SERVER),
                        )
                    }
                    .onFailure { error ->
                        DiagnosticsLog.w(TAG, "policy unavailable: ${error.message}")
                    }
            }
            // A server half fold with no mod policy stands: re-asking the official chain would
            // return the same half shape, one network round trip for nothing.
        }
        if (document.fenceStamp == null || stale(document.fenceStamp) || !document.hasFence) {
            val mod = modDocument()
            if (mod != null && mod.hasFence) {
                document = document.copy(
                    fenceId = mod.fenceId,
                    fence = mod.fence,
                    fenceStamp = CampusDocument.Stamp(at = wallClock(), from = CampusDocument.FROM_MOD),
                )
            } else {
                runFenceRepository.load()
                    .onSuccess { set ->
                        // One campus, one ring: the fence set is the server's full list for the
                        // account; keep the ring the run chain would pick — the area's own ids
                        // when the policy names them, else the set's first. The pick logic lives
                        // with the chain; here the first usable ring is the standing configuration.
                        val fence = set.fences.firstOrNull { it.boundary.size >= 3 }
                        if (fence != null) {
                            document = document.copy(
                                fenceId = fence.id,
                                fence = fence.boundary,
                                fenceStamp = CampusDocument.Stamp(at = wallClock(), from = CampusDocument.FROM_SERVER),
                            )
                        }
                    }
                    .onFailure { error ->
                        DiagnosticsLog.w(TAG, "fence unavailable: ${error.message}")
                    }
            }
        }

        if (document != existing) store.write(document)
        return document
    }

    /**
     * The stored document for [digest], without touching any source. Readers that only want what
     * is already on disk (the simulator request builder, the fence painter) ask here.
     */
    suspend fun document(digest: String): CampusDocument? =
        if (digest.isBlank()) null else store.read(digest)

    /**
     * The fence and policy of the stored document as the run pages' (fence, policy) pair.
     * Null policy when the document carries none — the caller falls back to the chain, the same
     * way [gh.shizkmoon.yawworld.data.runarea.ModRunZoneParser] refuses.
     */
    fun storedZone(document: CampusDocument): Pair<RunFence, RunPolicy>? {
        val fence = document.toRunFence() ?: return null
        val policy = document.toRunPolicy(1) ?: return null
        if (policy.minDistance <= 0) return null
        return fence to policy
    }

    /**
     * Records a live chain answer's fence and policy into the campus document (fresher stamps
     * than the stored ones, same segments). The points never enter the document — they are the
     * server's per-request answer and are never cached (2026-12-06 用户口径：打卡点不缓存).
     *
     * Only a complete answer (fence + usable policy) is recorded: a partial one would overwrite
     * a stored fence with nothing. The digest pins the file; a blank one (no session yet) skips.
     *
     * The policy segment is written only when the stored one is not the mod's: the mod's folded
     * object is the full rule (pace floor, windows, season) the judgements read, and the official
     * chain's fold is the half shape without them — letting it overwrite the mod's silently
     * unjudged every later record (2026-12-16). The fence stays the live answer's: geometry, not
     * a rule source, and the two chains answer the same ring.
     */
    suspend fun store(zone: gh.shizkmoon.yawworld.data.runarea.RunZoneData, digest: String, atMillis: Long) {
        if (digest.isBlank()) return
        val fence = zone.fence?.takeIf { it.boundary.size >= 3 } ?: return
        val policy = zone.policy.takeIf { it.minDistance > 0 } ?: return
        val existing = store.read(digest) ?: CampusDocument(
            school = zone.fence?.name.orEmpty(),
            digest = digest,
            savedAtMillis = atMillis,
        )
        val keepModPolicy = existing.policyStamp?.from == CampusDocument.FROM_MOD
        val updated = existing.copy(
            fenceId = fence.id,
            fence = fence.boundary,
            fenceStamp = CampusDocument.Stamp(at = atMillis, from = CampusDocument.FROM_SERVER),
            policy = if (keepModPolicy) existing.policy else policyFold(policy),
            policyStamp = if (keepModPolicy) {
                existing.policyStamp
            } else {
                CampusDocument.Stamp(at = atMillis, from = CampusDocument.FROM_SERVER)
            },
        )
        store.write(updated)
    }

    /**
     * Applies one freshly downloaded mod document to the stored campus file.
     *
     * This is the explicit version switch (and the same-ref re-download): the runner chose that
     * document, so the segments the mod carries replace the stored ones — roads always (the mod
     * is their only source), policy and fence when the mod has a usable segment. A segment the
     * mod does not carry is left as stored. No network is touched: the caller already holds the
     * text.
     *
     * Without this write the 我的 dialog would update the mod cache while the campus file the map
     * and the record generator read kept the previous version's roads.
     */
    suspend fun applyModDocument(school: String, text: String, ref: String) {
        val digest = SchoolKey.digestOf(school)
        if (digest.isBlank()) return
        val mod = CampusDocument.fromJson(text, digest, school) ?: return
        val existing = store.read(digest) ?: CampusDocument(
            school = school,
            digest = digest,
            savedAtMillis = wallClock(),
        )
        val now = wallClock()
        var document = existing.copy(
            school = existing.school.ifBlank { school },
            savedAtMillis = now,
        )
        mod.roads?.let { roads ->
            document = document.copy(
                roads = roads,
                roadsStamp = CampusDocument.Stamp(
                    at = now,
                    from = ref.ifBlank { CampusDocument.FROM_MOD },
                ),
            )
        }
        if (mod.hasPolicy) {
            document = document.copy(
                policy = mod.policy,
                policyStamp = CampusDocument.Stamp(at = now, from = CampusDocument.FROM_MOD),
            )
        }
        if (mod.hasFence) {
            document = document.copy(
                fenceId = mod.fenceId,
                fence = mod.fence,
                fenceStamp = CampusDocument.Stamp(at = now, from = CampusDocument.FROM_MOD),
            )
        }
        store.write(document)
    }

    private fun stale(stamp: CampusDocument.Stamp): Boolean {
        if (stamp.from == CampusDocument.FROM_MOD) return false
        return wallClock() - stamp.at >= MAX_AGE_MILLIS
    }

    /**
     * The official [RunPolicy] as the mod's folded policy object (the same shape a mod writes,
     * so one reader serves both sources). One fetched policy serves both sexes: the official
     * chain answers the account's own rule, and the two distance bands mirror it until a mod
     * replaces the policy — the same reading the old two-slot write had. The fields the
     * official chain does not carry (a pace floor, windows, the season) stay absent, which
     * every reader treats as "no threshold".
     */
    private fun policyFold(policy: RunPolicy): com.google.gson.JsonObject {
        fun num(value: Number) = com.google.gson.JsonPrimitive(value)
        fun band(first: Number, second: Number) = com.google.gson.JsonArray().apply {
            add(num(first)); add(num(second))
        }
        val slot = com.google.gson.JsonObject()
        slot.add("paceBand", band(policy.speedTop, 0))
        slot.add("cadenceBand", band(policy.stepBottom, policy.stepTop))
        val band = band(policy.minDistance, policy.dayGoal)
        slot.add("distanceBandBySex", com.google.gson.JsonArray().apply {
            add(band); add(band.deepCopy())
        })
        slot.addProperty("minRunSeconds", policy.minRunTime)
        slot.addProperty("segmentSeconds", policy.timeInterval)
        slot.addProperty("unqualifiedRate", policy.unqualifiedRate)
        slot.addProperty("intervalStepModel", policy.intervalStepModel)
        slot.addProperty("speedStandard", policy.speedStandard)
        slot.addProperty("runMode", policy.policy)
        slot.addProperty("allowOutsideFence", policy.freedomElectronicFence)
        return slot
    }

    private companion object {
        const val TAG = "CampusRepository"

        /**
         * 一学期（约 4 个月）: the same freshness rule the run-zone cache kept (2026-12-05
         * 用户口径：fence/rules 准常量). Roads carry no freshness — the ref is their version.
         */
        const val MAX_AGE_MILLIS = 120L * 24L * 60L * 60L * 1000L
    }
}
