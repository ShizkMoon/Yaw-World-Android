package gh.shizkmoon.yawworld.data.runarea

import gh.shizkmoon.yawworld.data.api.ApiErrorText
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException

/** Campus zones + checkpoints, from `POST api/v1/getGeoFenceForRun`. */
interface CampusZoneRepository {
    suspend fun loadZones(): Result<List<CampusZone>>
}


/**
 * Live source: the polygons of `POST api/v1/getGeoFenceForRun`.
 *
 * `GET api/v61101/campus/zonelist` is **not** the zone source: it returns campus identities only
 * (`name`/`unid`/`allowChange`), and parsing it as geometry produced 0 zones — the reason the run
 * screen used to have nothing to draw (`.agents/knowledge/client-architecture.md` §4.2). The fences carry a real ring in `glon/glat`,
 * which is what [RunFenceParser] reads.
 *
 * A failure stays a failure with a readable sentence ("服务端暂时不可用（401），拿不到跑区围栏"):
 * never an empty list pretending the campus has no area, and never a raw HTTP status line.
 */
class RemoteCampusZoneRepository(
    private val fences: RunFenceRepository,
) : CampusZoneRepository {
    override suspend fun loadZones(): Result<List<CampusZone>> = try {
        fences.load().fold(
            onSuccess = { set ->
                val zones = set.fences.map { fence ->
                    CampusZone(
                        id = fence.id,
                        name = fence.name.ifBlank { "跑区 ${fence.id}" },
                        boundary = fence.boundary,
                    )
                }
                if (zones.isEmpty()) {
                    Result.failure(RunChainUnavailable("服务端没有返回跑区围栏", RunChainStage.FENCE))
                } else {
                    Result.success(zones)
                }
            },
            onFailure = { error ->
                Result.failure(
                    RunChainUnavailable(
                        ApiErrorText.forDisplay(error, "跑区围栏"),
                        RunChainStage.FENCE,
                        error,
                    ),
                )
            },
        )
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Result.failure(
            RunChainUnavailable(ApiErrorText.forDisplay(error, "跑区围栏"), RunChainStage.FENCE, error),
        )
    }
}
