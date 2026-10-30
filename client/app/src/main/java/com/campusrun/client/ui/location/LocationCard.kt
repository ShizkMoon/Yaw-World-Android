package com.campusrun.client.ui.location

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.LocationOff
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.campusrun.client.data.location.CampusLocator
import com.campusrun.client.data.location.CoordinateSystem
import com.campusrun.client.data.location.FixQuality
import com.campusrun.client.data.location.GeoMath
import com.campusrun.client.data.location.LocationFix
import com.campusrun.client.data.location.LocationPermission
import com.campusrun.client.data.location.LocationSafety
import com.campusrun.client.data.location.LocationState
import com.campusrun.client.data.location.RunCheckpoint
import com.campusrun.client.data.location.ZoneMatch
import com.campusrun.client.data.location.quality
import com.campusrun.client.ui.components.Hairline
import com.campusrun.client.ui.components.HorizontalStats
import com.campusrun.client.ui.components.StatusPill
import java.util.Locale
import kotlin.math.roundToInt

/**
 * "我在哪 / 离校园区多远 / 定位有没有问题" card. Reads the platform location through
 * [LocationViewModel] and never renders a fix it has not validated.
 */
@Composable
fun LocationCard(
    viewModel: LocationViewModel,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        val fine = result[Manifest.permission.ACCESS_FINE_LOCATION] == true
        val coarse = result[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        viewModel.onPermissionResult(
            when {
                fine -> LocationPermission.GRANTED
                coarse -> LocationPermission.GRANTED_COARSE
                else -> LocationPermission.DENIED
            },
        )
    }

    // Resolve the current grant (or start immediately if it was granted before) and re-check when
    // the user comes back from system settings.
    LaunchedEffect(Unit) {
        val fine = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        viewModel.onPermissionResult(
            when {
                fine -> LocationPermission.GRANTED
                coarse -> LocationPermission.GRANTED_COARSE
                else -> LocationPermission.NOT_REQUESTED
            },
        )
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) viewModel.refresh()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val active = state.location as? LocationState.Active
    val accent = when {
        active?.fix?.isMock == true -> MaterialTheme.colorScheme.error
        active != null -> qualityColor(
            quality = active.fix.quality(),
            error = MaterialTheme.colorScheme.error,
            primary = MaterialTheme.colorScheme.primary,
            muted = MaterialTheme.colorScheme.secondary,
        )

        state.location is LocationState.Failed ||
            state.location == LocationState.ServiceDisabled -> MaterialTheme.colorScheme.secondary
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        modifier = modifier.fillMaxWidth().testTag("location_card"),
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.MyLocation,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = accent,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "当前位置",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                StatusPill(
                    text = state.statusLabel,
                    containerColor = accent.copy(alpha = 0.14f),
                    contentColor = accent,
                )
            }

            Spacer(Modifier.height(12.dp))

            when (val location = state.location) {
                LocationState.PermissionMissing, LocationState.Idle -> PermissionRow(
                    onRequest = {
                        permissionLauncher.launch(
                            arrayOf(
                                Manifest.permission.ACCESS_FINE_LOCATION,
                                Manifest.permission.ACCESS_COARSE_LOCATION,
                            ),
                        )
                    },
                )

                LocationState.ServiceDisabled -> ServiceRow(
                    onOpenSettings = {
                        context.startActivity(
                            Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    },
                )

                LocationState.Acquiring -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = "正在获取 GPS 信号，走到室外会更快",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                is LocationState.Failed -> Text(
                    text = location.reason,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                is LocationState.Active -> ActiveFix(
                    fix = location.fix,
                    match = state.match,
                    zonesError = state.zonesError,
                    zonesLoading = state.zonesLoading,
                    onRetryZones = viewModel::reloadZones,
                )
            }
        }
    }
}

@Composable
private fun PermissionRow(onRequest: () -> Unit) {
    Column {
        Text(
            text = "记录轨迹需要「精确位置」。只在跑步页面使用，不上传额外信息。",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))
        Button(
            onClick = onRequest,
            modifier = Modifier.testTag("location_permission_button"),
        ) {
            Icon(Icons.Rounded.MyLocation, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("允许定位")
        }
    }
}

@Composable
private fun ServiceRow(onOpenSettings: () -> Unit) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Rounded.LocationOff,
                contentDescription = null,
                modifier = Modifier.size(17.dp),
                tint = MaterialTheme.colorScheme.secondary,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = "系统定位开关是关的",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(10.dp))
        OutlinedButton(
            onClick = onOpenSettings,
            modifier = Modifier.testTag("location_settings_button"),
        ) {
            Text("打开系统定位设置")
        }
    }
}

@Composable
private fun ActiveFix(
    fix: LocationFix,
    match: ZoneMatch,
    zonesError: String?,
    zonesLoading: Boolean,
    onRetryZones: () -> Unit,
) {
    val gcj = fix.gcj02
    Column {
        Text(
            text = formatCoordinates(gcj.latitude, gcj.longitude),
            style = MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Monospace),
            modifier = Modifier.testTag("location_coords"),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = "GCJ-02 · ${coordinateSourceLabel(gcj.system)}",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Spacer(Modifier.height(12.dp))
        val now = System.currentTimeMillis()
        val verdict = LocationSafety.assess(fix, now)
        HorizontalStats(
            items = listOfNotNull(
                accuracyLabel(fix) to "精度",
                providerLabel(fix.provider) to "来源",
                ageLabel(fix.ageMillis(now)) to "更新",
                // The official app forwards this count to `SportJniUtils.isValidPoint`; showing it
                // makes "why is my track rejected" answerable without a debugger.
                if (fix.satellites > 0) fix.satellites.toString() to "卫星" else null,
            ),
        )

        if (fix.isMock) {
            Spacer(Modifier.height(12.dp))
            WarningRow("检测到模拟位置，本次跑步不会被计入有效成绩。")
        } else if (!verdict.usableForTrack) {
            Spacer(Modifier.height(12.dp))
            verdict.issues.firstOrNull()?.let { WarningRow(it) }
        }

        Spacer(Modifier.height(12.dp))
        Hairline()
        Spacer(Modifier.height(12.dp))

        when (match) {
            ZoneMatch.NoFix -> Unit

            ZoneMatch.NoZones -> Text(
                text = if (zonesLoading) "正在加载校园区…" else "还没有可用的校园区数据",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            is ZoneMatch.Inside -> InsideZone(match)

            is ZoneMatch.Outside -> OutsideZone(match)
        }

        if (zonesError != null) {
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = zonesError,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onRetryZones) { Text("重试") }
            }
        }
    }
}

@Composable
private fun InsideZone(match: ZoneMatch.Inside) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            Icons.Rounded.Place,
            contentDescription = null,
            modifier = Modifier.size(17.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = "已在「${match.zone.name}」内",
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.testTag("location_zone"),
        )
    }
    CheckpointRow(match.nearestCheckpoint, match.checkpointDistanceMeters)
}

@Composable
private fun OutsideZone(match: ZoneMatch.Outside) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            Icons.Rounded.Explore,
            contentDescription = null,
            modifier = Modifier.size(17.dp),
            tint = MaterialTheme.colorScheme.secondary,
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = "距「${match.zone.name}」${CampusLocator.formatDistance(match.distanceMeters)}",
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.testTag("location_zone"),
        )
    }
    Spacer(Modifier.height(4.dp))
    Text(
        text = CampusLocator.walkingHint(match.distanceMeters)
            ?.let { "往${GeoMath.compassLabel(match.bearingDegrees)}方向$it" }
            ?: "不在本校区附近",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    CheckpointRow(match.nearestCheckpoint, match.checkpointDistanceMeters)
}

@Composable
private fun CheckpointRow(checkpoint: RunCheckpoint?, distanceMeters: Double) {
    if (checkpoint == null) return
    Spacer(Modifier.height(8.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            Icons.Rounded.Flag,
            contentDescription = null,
            modifier = Modifier.size(15.dp),
            tint = MaterialTheme.colorScheme.tertiary,
        )
        Spacer(Modifier.width(7.dp))
        Text(
            text = buildString {
                append("最近打卡点 ")
                append(checkpoint.name)
                when {
                    distanceMeters.isNaN() -> Unit
                    distanceMeters <= checkpoint.radiusMeters -> append(" · 已到达")
                    // A checkpoint in another city is not "1 091 km away", it is simply irrelevant.
                    distanceMeters > MAX_CHECKPOINT_DISPLAY_METERS -> Unit
                    else -> {
                        append(" · ")
                        append(CampusLocator.formatDistance(distanceMeters))
                    }
                }
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("location_checkpoint"),
        )
    }
}

@Composable
private fun WarningRow(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            Icons.Rounded.WarningAmber,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
            tint = MaterialTheme.colorScheme.error,
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
        )
    }
}

/** Beyond this the checkpoint belongs to a different campus and the number is noise. */
private const val MAX_CHECKPOINT_DISPLAY_METERS = 5_000.0

/** Five decimals is ~1 m; more would imply precision the hardware does not have. */
internal fun formatCoordinates(latitude: Double, longitude: Double): String =
    String.format(Locale.ROOT, "%.5f, %.5f", latitude, longitude)

internal fun coordinateSourceLabel(system: CoordinateSystem): String = when (system) {
    CoordinateSystem.WGS84 -> "WGS-84"
    CoordinateSystem.GCJ02 -> "高德系"
    CoordinateSystem.BD09 -> "百度系"
}

internal fun accuracyLabel(fix: LocationFix): String {
    if (fix.accuracyMeters.isNaN()) return "未知"
    return String.format(Locale.ROOT, "±%.0f m", fix.accuracyMeters)
}

internal fun providerLabel(provider: String): String = when (provider) {
    "gps" -> "GPS"
    "network" -> "网络"
    "fused" -> "融合"
    "passive" -> "被动"
    else -> provider
}

internal fun ageLabel(ageMillis: Long): String = when {
    ageMillis < 3_000 -> "刚刚"
    ageMillis < 60_000 -> "${(ageMillis / 1000.0).roundToInt()} 秒前"
    ageMillis < 3_600_000 -> "${ageMillis / 60_000} 分钟前"
    else -> ">1 小时"
}

internal fun qualityColor(quality: FixQuality, error: Color, primary: Color, muted: Color): Color =
    when (quality) {
        FixQuality.EXCELLENT -> primary
        FixQuality.GOOD -> primary
        FixQuality.FAIR -> muted
        FixQuality.POOR -> muted
        FixQuality.MOCK -> error
    }
