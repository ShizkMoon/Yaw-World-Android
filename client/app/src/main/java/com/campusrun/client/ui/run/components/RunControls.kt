package com.campusrun.client.ui.run.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.campusrun.client.data.location.LocationPermission
import com.campusrun.client.data.location.LocationState
import com.campusrun.client.data.model.RunStatus
import com.campusrun.client.data.model.Teacher
import com.campusrun.client.ui.run.RunUiState
import com.campusrun.client.ui.run.RunViewModel
import com.campusrun.client.ui.theme.CampusMotion
import com.campusrun.client.ui.theme.LocalCampusStyle
import com.campusrun.client.ui.theme.MotionBudget
import com.campusrun.client.ui.theme.longPressThresholdMs
import com.campusrun.client.util.UploadCopy
import kotlinx.coroutines.delay

/**
 * The fixed bottom control block: one dominant action, then at most one quiet line under it.
 *
 * The line answers exactly one question — "what should I do next that the button cannot do?"
 * — and when nothing needs saying it does not render at all. The old build spent 40 dp on two
 * `< 12 sp` statements plus a text button, shown simultaneously, each contradicting the other.
 *
 * 结束 and 放弃 are not down here. 结束 is a hold on the primary button (see [HoldToFinishButton]);
 * 放弃 lives only inside the finish dialog, one confirmation away from anything a thumb can hit.
 */
@Composable
internal fun RunControls(
    state: RunUiState,
    teacher: Teacher?,
    onStart: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onFinish: () -> Unit,
    onReset: () -> Unit,
    onBindTeacher: () -> Unit,
    onOpenUploadSheet: () -> Unit,
    onRequestPermission: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        PrimaryControl(
            state = state,
            onStart = onStart,
            onPause = onPause,
            onResume = onResume,
            onFinish = onFinish,
            onReset = onReset,
        )

        // The hold is a gesture with no face: the button says 暂停 and does exactly that.
        // `stateDescription` carries it for TalkBack, and this slot carries it once per live run
        // for a sighted first-timer. A snackbar for the same duration was missed every time it
        // mattered — it lands while the runner is watching the map open.
        var holdHintShown by remember { mutableStateOf(false) }
        var holdHintExpired by remember { mutableStateOf(false) }
        LaunchedEffect(state.status) {
            when (state.status) {
                RunStatus.RUNNING, RunStatus.PAUSED -> holdHintShown = true
                RunStatus.IDLE, RunStatus.FINISHED -> {
                    holdHintShown = false
                    holdHintExpired = false
                }
            }
        }
        // Keyed on the flag, not on the status: a pause 3 s in must not cancel the sentence's
        // clock, and a new run must restart it.
        LaunchedEffect(holdHintShown) {
            if (!holdHintShown) return@LaunchedEffect
            delay(MotionBudget.HOLD_HINT_MS)
            holdHintExpired = true
        }

        // A blocker outranks the hint: it is the one thing a tap can fix, and the two must never
        // share the slot. The hint then simply does not appear that run.
        val holdHint = if (holdHintShown && !holdHintExpired) {
            SecondaryNotice(SecondaryNotice.Kind.HOLD_HINT, SecondaryNotice.HOLD_HINT)
        } else {
            null
        }
        val notice = secondaryNotice(state, teacher) ?: holdHint
        if (notice != null) {
            Spacer(Modifier.height(4.dp))
            // The slot is exactly one line tall. Without the height the AnimatedContent below fills
            // whatever the column has left, and the map's weight(1f) gets nothing to divide.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(SECONDARY_SLOT_HEIGHT)
                    .testTag("secondary_slot"),
            ) {
                AnimatedContent(
                    targetState = notice,
                    transitionSpec = {
                        fadeIn(CampusMotion.effects()) togetherWith fadeOut(CampusMotion.fastEffects())
                    },
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.CenterStart,
                    contentKey = { it.kind },
                    label = "secondary_slot",
                ) { line ->
                    NoticeLine(
                        notice = line,
                        onBindTeacher = onBindTeacher,
                        onOpenUploadSheet = onOpenUploadSheet,
                        onRequestPermission = onRequestPermission,
                        onOpenSettings = onOpenSettings,
                    )
                }
            }
        }
    }
}

/** Height of the secondary area, fixed so the primary control has a stable floor above it. */
internal val SECONDARY_SLOT_HEIGHT = 40.dp

/** The one thing under the button, or nothing. See [secondaryNotice] and [RunControls]. */
internal data class SecondaryNotice(
    val kind: Kind,
    val text: String,
    val actionLabel: String? = null,
) {
    enum class Kind { BIND_TEACHER, PERMISSION, SERVICE_OFF, UPLOAD, HOLD_HINT }

    companion object {
        const val UNBOUND = "未绑定老师，本次成绩不计入课程"
        const val PERMISSION = "需要定位权限"
        const val PERMISSION_SETTINGS = "定位权限已被永久拒绝"
        const val SERVICE_OFF = "系统定位已关闭"
        const val HOLD_HINT = "按住「暂停」可结束本次跑步"
    }
}

/**
 * Which single sentence may sit under the button, and why nothing else may join it.
 *
 * Precedence, highest first: the upload result on a finished run; then the one blocker a tap can
 * fix (permission, or the system location switch); then the teacher note while the button is live
 * but unbound. Everything else — a zone that failed to load, a mock fix, an accuracy reading — is
 * [RunStatusStrip]'s business, and that strip only exists when its tone is not NORMAL.
 *
 * The teacher note is suppressed while a blocker is on screen: two statements about different
 * things, stacked 40 dp apart, was the layout this replaces. 未绑定 never disables the button.
 */
internal fun secondaryNotice(state: RunUiState, teacher: Teacher?): SecondaryNotice? = when {
    state.status == RunStatus.FINISHED -> {
        val upload = uploadPresentation(state)
        SecondaryNotice(
            kind = SecondaryNotice.Kind.UPLOAD,
            text = upload.text,
            actionLabel = if (upload.showRetry) "点击重试" else null,
        )
    }
    state.status != RunStatus.IDLE -> null
    state.permission == LocationPermission.DENIED_PERMANENTLY ->
        SecondaryNotice(SecondaryNotice.Kind.PERMISSION, SecondaryNotice.PERMISSION_SETTINGS, "去设置")
    !state.permission.granted ->
        SecondaryNotice(SecondaryNotice.Kind.PERMISSION, SecondaryNotice.PERMISSION, "去允许")
    state.locationState == LocationState.ServiceDisabled ->
        SecondaryNotice(SecondaryNotice.Kind.SERVICE_OFF, SecondaryNotice.SERVICE_OFF, "去设置")
    // Anything else that stops 开始 is already on the strip; adding the teacher note next to it
    // would put two answers to two different questions in the same 40 dp.
    !RunViewModel.canStart(state) -> null
    teacher == null -> SecondaryNotice(SecondaryNotice.Kind.BIND_TEACHER, SecondaryNotice.UNBOUND, "去绑定")
    else -> null
}

@Composable
private fun NoticeLine(
    notice: SecondaryNotice,
    onBindTeacher: () -> Unit,
    onOpenUploadSheet: () -> Unit,
    onRequestPermission: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val upload = if (notice.kind == SecondaryNotice.Kind.UPLOAD) notice else null
    val clickable = upload?.actionLabel != null
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(SECONDARY_SLOT_HEIGHT)
            .then(if (clickable) Modifier.clickable { onOpenUploadSheet() } else Modifier)
            .testTag(if (upload != null) "upload_status" else "secondary_notice"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (upload != null) {
            Icon(
                imageVector = uploadIcon(upload.text),
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text = notice.text,
            // bodySmall, not bodyMedium: this is the one subordinate sentence on the console and it
            // must never compete with the numbers above it.
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (upload?.actionLabel != null) {
            Spacer(Modifier.width(8.dp))
            Text(
                text = upload.actionLabel,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        when (notice.kind) {
            SecondaryNotice.Kind.HOLD_HINT -> Unit
            SecondaryNotice.Kind.BIND_TEACHER -> TextButton(
                onClick = onBindTeacher,
                modifier = Modifier.testTag("bind_teacher_cta"),
            ) { Text(notice.actionLabel ?: "去绑定") }
            SecondaryNotice.Kind.PERMISSION -> TextButton(
                onClick = if (notice.actionLabel == "去设置") onOpenSettings else onRequestPermission,
                modifier = Modifier.testTag("secondary_permission"),
            ) { Text(notice.actionLabel ?: "去允许") }
            SecondaryNotice.Kind.SERVICE_OFF -> TextButton(
                onClick = onOpenSettings,
                modifier = Modifier.testTag("secondary_settings"),
            ) { Text("去设置") }
            SecondaryNotice.Kind.UPLOAD -> Unit
        }
    }
}

private fun uploadIcon(text: String): ImageVector = when (text) {
    UploadCopy.STATUS_UPLOADED -> Icons.Rounded.Check
    UploadCopy.STATUS_NO_TRACK -> Icons.Rounded.Route
    UploadCopy.STATUS_LOCAL_ONLY -> Icons.Rounded.Smartphone
    UploadCopy.STATUS_FAILED -> Icons.Rounded.ErrorOutline
    else -> Icons.Rounded.CloudUpload
}

/**
 * The one dominant control, swapped per state.
 *
 * The four states render the same 56 dp filled button. IDLE and FINISHED are plain taps; RUNNING
 * and PAUSED are the same button with a hold attached — tap still means 暂停 / 继续, and holding it
 * past the long-press threshold is the way to 结束本次.
 */
@Composable
private fun PrimaryControl(
    state: RunUiState,
    onStart: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onFinish: () -> Unit,
    onReset: () -> Unit,
) {
    // Position may overshoot (a spring on `scaleIn`), alpha may not — hence two different families.
    val enter = fadeIn(animationSpec = CampusMotion.effects()) +
        scaleIn(animationSpec = CampusMotion.fastSpatial(), initialScale = 0.94f)
    val exit = fadeOut(animationSpec = CampusMotion.fastEffects())
    Box(modifier = Modifier.fillMaxWidth().height(56.dp)) {
        AnimatedContent(
            targetState = state.status,
            transitionSpec = { enter togetherWith exit },
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
            label = "primary_control",
        ) { status ->
            when (status) {
                RunStatus.IDLE -> PrimaryButton(
                    label = "开始跑步",
                    tag = "run_start",
                    icon = Icons.Rounded.PlayArrow,
                    enabled = canStart(state),
                    onClick = onStart,
                )
                RunStatus.RUNNING -> HoldToFinishButton(
                    label = "暂停",
                    tag = "run_pause",
                    icon = Icons.Rounded.Pause,
                    stateDescription = "暂停，按住可结束本次跑步",
                    onClick = onPause,
                    onLongPress = onFinish,
                )
                RunStatus.PAUSED -> HoldToFinishButton(
                    label = "继续",
                    tag = "run_resume",
                    icon = Icons.Rounded.PlayArrow,
                    stateDescription = "继续，按住可结束本次跑步",
                    onClick = onResume,
                    onLongPress = onFinish,
                )
                RunStatus.FINISHED -> PrimaryButton(
                    label = "开始下一次",
                    tag = "run_reset",
                    icon = Icons.Rounded.Check,
                    onClick = onReset,
                )
            }
        }
    }
}

@Composable
private fun PrimaryButton(
    label: String,
    tag: String,
    icon: ImageVector,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    val haptics = LocalHapticFeedback.current
    // The skin owns the shape, and the hold bar below reads the same token: a 56 dp control a thumb
    // has already found must not change silhouette when 开始 becomes 暂停.
    val style = LocalCampusStyle.current
    Button(
        onClick = {
            // 开始/暂停/继续/完成 are the four decisions this screen is for; a confirm tick marks
            // the moment they land. Nothing else on the run console vibrates.
            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
            onClick()
        },
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().height(56.dp).testTag(tag),
        shape = style.buttonShape,
        // The skin's own elevation, so a button floating on a card looks lifted in HyperOS light
        // and MD3 deep. The hold bar below reads the same token: 开始, 暂停 and 继续 are one
        // silhouette, shadow included.
        elevation = ButtonDefaults.buttonElevation(defaultElevation = style.panelElevation),
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(9.dp))
        Text(label, style = MaterialTheme.typography.titleMedium)
    }
}

/** The phases a hold passes through; each one owns the sweep's animation. */
private enum class HoldPhase {
    /** Nothing held: the sweep is empty. */
    Idle,

    /** Finger down, below the threshold: the sweep fills from the left. */
    Charging,

    /** Threshold reached: full sweep, the label says what releasing will do. */
    Armed,
}

/**
 * The primary button for a live run: tap pauses or resumes, hold ends the run.
 *
 * Both gestures come from a single [awaitEachGesture]. A separate `combinedClickable` would give
 * the button two independent clickables, and every long press would also deliver a click when the
 * finger came up — pausing the run on the way to the finish dialog.
 *
 * The hold is armed only after the platform's long-press timeout (floored at 800 ms so a firm tap
 * cannot arm it), announced by one [HapticFeedbackType.LongPress]. The label then reads 松开结束
 * in the same colours the button always has: a large button turning red trains a thumb to panic,
 * and this is a deliberate two-step, not an emergency. Discoverability is a one-shot snackbar from
 * the screen the first time a run goes RUNNING; the console itself spends no line on it.
 *
 * The ripple is disabled because it races the sweep: a tap's ripple is still expanding when a
 * 800 ms hold arms, and the finger lifts inside the sweep's 80 ms arm window, so a 3–8% white
 * flash covers the whole bar right as 结束 is about to open. The sweep is this button's press
 * feedback; the label change and the haptic carry the commit.
 *
 * TalkBack never performs a raw pointer hold, so the gesture is also published as an
 * `onLongClick` semantics action — otherwise ending a run would be impossible without sight.
 */
@Composable
private fun HoldToFinishButton(
    label: String,
    tag: String,
    icon: ImageVector,
    stateDescription: String,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val thresholdMs = longPressThresholdMs(LocalViewConfiguration.current.longPressTimeoutMillis)
    val sweep = remember { Animatable(0f) }
    var phase by remember { mutableStateOf(HoldPhase.Idle) }

    // One animator drives the sweep so a cancelled hold always retracts from wherever it was.
    // Charging and armed are linear on purpose: they report a fraction of a threshold, not motion.
    // Only the retract is a movement, and it is a spring.
    LaunchedEffect(phase, thresholdMs) {
        when (phase) {
            HoldPhase.Idle -> sweep.animateTo(0f, CampusMotion.fastSpatial())
            HoldPhase.Charging -> {
                delay(MotionBudget.LONG_PRESS_SWEEP_DELAY_MS.toLong())
                sweep.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(
                        durationMillis = (thresholdMs - MotionBudget.LONG_PRESS_SWEEP_DELAY_MS)
                            .toInt()
                            .coerceAtLeast(1),
                        easing = LinearEasing,
                    ),
                )
            }
            HoldPhase.Armed -> sweep.animateTo(1f, tween(SWEEP_ARM_MS, easing = LinearEasing))
        }
    }

    val armed = phase == HoldPhase.Armed
    // Same token as the idle button above: 开始, 暂停 and 继续 must not change silhouette under a
    // thumb that has already found the bar, shadow included.
    val style = LocalCampusStyle.current
    val shape = style.buttonShape
    // Resolved in composition: colours are a theme read, not something `drawBehind` may do.
    val sweepColor = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.16f)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            // The shadow is drawn before the clip, so it spreads outside the capsule instead of
            // being trimmed away by it. `clip = false` keeps the following background from being
            // rounded twice, which would halve the corner's own anti-aliasing.
            .shadow(elevation = style.panelElevation, shape = shape, clip = false)
            .clip(shape)
            .background(MaterialTheme.colorScheme.primary)
            .semantics {
                role = Role.Button
                this.stateDescription = stateDescription
                onClick(label = if (armed) "松开结束本次跑步" else label) {
                    onClick()
                    true
                }
                onLongClick(label = "结束本次跑步") {
                    onLongPress()
                    true
                }
            }
            .pointerInput(thresholdMs) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    phase = HoldPhase.Charging
                    var earlyUp = false
                    var consumedElsewhere = false
                    try {
                        // `withTimeoutOrNull` cannot tell "timed out" from "the pointer was
                        // consumed by someone else" — both come back null — and the two need
                        // opposite outcomes. The pointer-scoped `withTimeout` reports the timeout
                        // by throwing, which is exactly the distinction a hold needs.
                        withTimeout(thresholdMs) {
                            val up = waitForUpOrCancellation()
                            if (up != null) earlyUp = true else consumedElsewhere = true
                        }
                    } catch (_: PointerEventTimeoutCancellationException) {
                        // Held long enough: armed below.
                    }

                    if (earlyUp || consumedElsewhere) {
                        phase = HoldPhase.Idle
                        if (earlyUp) onClick()
                        return@awaitEachGesture
                    }

                    phase = HoldPhase.Armed
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    // Commit only on release. A cancel here (finger dragged away, gesture taken
                    // by a parent) leaves the run exactly as it was.
                    val up = waitForUpOrCancellation()
                    phase = HoldPhase.Idle
                    if (up != null) {
                        onLongPress()
                    }
                }
            }
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        // The sweep is painted directly, not scaled: a `graphicsLayer` scale on a child of this
        // Box measured against nothing (the refit ran before the pixel size was known), so the
        // band filled the whole button at once. Drawing a rectangle whose width is a fraction of
        // the button is exact, solves the RTL mirroring for free, and still touches only the draw
        // phase — the label is measured and placed independently.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawBehind {
                    if (sweep.value > 0f) {
                        drawRect(
                            color = sweepColor,
                            size = Size(width = size.width * sweep.value, height = size.height),
                        )
                    }
                },
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(22.dp),
                tint = MaterialTheme.colorScheme.onPrimary,
            )
            Spacer(Modifier.width(9.dp))
            AnimatedContent(
                targetState = if (armed) "松开结束" else label,
                transitionSpec = {
                    fadeIn(CampusMotion.effects()) togetherWith fadeOut(CampusMotion.fastEffects())
                },
                label = "hold_label",
            ) { text ->
                Text(
                    text = text,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onPrimary,
                )
            }
        }
    }
}

/** How fast the sweep tops up once the hold is armed (it is usually already almost full). */
private const val SWEEP_ARM_MS = 80

/** Whether 开始跑步 is live; the gate itself lives in the ViewModel so tests pin it there. */
private fun canStart(state: RunUiState): Boolean = RunViewModel.canStart(state)
