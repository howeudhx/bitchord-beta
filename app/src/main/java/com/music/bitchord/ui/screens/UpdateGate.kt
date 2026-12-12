package com.music.bitchord.ui.screens

import android.content.Context
import android.text.format.Formatter
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.update.ReleaseChannel
import com.music.bitchord.data.update.UpdateCenter
import com.music.bitchord.data.update.UpdateFeed
import com.music.bitchord.data.update.UpdateRelease
import com.music.bitchord.ui.icons.SfIcons
import com.music.bitchord.ui.theme.SystemBarIcons
import kotlin.math.roundToInt

/**
 * The update, in the app: read from the live document, downloaded here, checked
 * here, installed here.
 *
 * One screen per release, and the four of them share nothing but the actions —
 * the version decides which one (see [UpdateFeed.stageOf]), so no two releases
 * arrive looking the same. It sits above the app like the other gates, and a
 * `forceUpdate: true` release takes the back gesture and the close button away.
 */
@Composable
internal fun UpdateGate() {
    val context = LocalContext.current
    val state by UpdateCenter.state.collectAsStateWithLifecycle()
    val reduceMotion by AppSettings.reduceAnimation.collectAsStateWithLifecycle()

    // Entering the app asks the document again, whatever the ten-minute
    // throttle says: a rollout published between two uses should not wait.
    // Both of these fire on one launch; the entry floor inside refresh folds
    // them into one request.
    LaunchedEffect(Unit) { UpdateCenter.refresh(context, onOpen = true) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        // Coming back from the installer is the one moment the truth about an
        // install is knowable, so a return to the app always reads the live
        // document.
        UpdateCenter.onForeground(context)
        UpdateCenter.refresh(context, onOpen = true)
    }

    val current = state ?: return
    val release = current.release
    val forced = release.forceUpdate
    val stage = remember(release.version) { UpdateStage.of(UpdateFeed.stageOf(release)) }

    Dialog(
        onDismissRequest = { if (!forced) UpdateCenter.later(context) },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            dismissOnBackPress = !forced,
            dismissOnClickOutside = false,
        ),
    ) {
        SystemBarIcons(dark = false)
        val view = LocalView.current
        SideEffect {
            (view.parent as? DialogWindowProvider)?.window?.apply {
                // The screen fades in over the app: a window background would
                // flash white for the first frames of that fade.
                setDimAmount(0f)
                setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
            }
        }
        UpdateSurface(
            state = current,
            release = release,
            stage = stage,
            reduceMotion = reduceMotion,
            onDownload = { UpdateCenter.download(context) },
            onStop = { UpdateCenter.cancel(context) },
            onLater = { UpdateCenter.later(context) },
            onInstall = { UpdateCenter.install(context) },
            onRetry = { UpdateCenter.retry(context) },
        )
    }
}

private class UpdateActions(
    val download: () -> Unit,
    val stop: () -> Unit,
    val later: () -> Unit,
    val install: () -> Unit,
    val retry: () -> Unit,
)

@Composable
private fun UpdateSurface(
    state: UpdateCenter.State,
    release: UpdateRelease,
    stage: UpdateStage,
    reduceMotion: Boolean,
    onDownload: () -> Unit,
    onStop: () -> Unit,
    onLater: () -> Unit,
    onInstall: () -> Unit,
    onRetry: () -> Unit,
) {
    val palette = remember(stage) { paletteOf(stage) }
    val actions = UpdateActions(onDownload, onStop, onLater, onInstall, onRetry)
    val motion = rememberMotion(reduceMotion, stage)

    val enter = remember { Animatable(if (reduceMotion) 1f else 0f) }
    LaunchedEffect(Unit) {
        if (enter.value < 1f) enter.animateTo(1f, tween(460, easing = FastOutSlowInEasing))
    }
    val pulse = remember { Animatable(1f) }
    val ready = state is UpdateCenter.State.Ready
    LaunchedEffect(ready) {
        if (ready && !reduceMotion) {
            pulse.snapTo(1f)
            pulse.animateTo(1.07f, tween(170, easing = FastOutSlowInEasing))
            pulse.animateTo(1f, tween(280, easing = FastOutSlowInEasing))
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(palette.base),
    ) {
        StageBackdrop(stage, palette, motion)
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    alpha = enter.value
                    translationY = (1f - enter.value) * 30.dp.toPx()
                    scaleX = pulse.value
                    scaleY = pulse.value
                },
        ) {
            when (stage) {
                UpdateStage.AURORA -> AuroraLayout(state, release, palette, reduceMotion, actions)
                UpdateStage.ORBIT -> OrbitLayout(state, release, palette, reduceMotion, actions)
                UpdateStage.GRID -> GridLayout(state, release, palette, reduceMotion, actions)
                UpdateStage.TAPE -> TapeLayout(state, release, palette, reduceMotion, actions)
            }
        }
    }
}

/** 0..1 loop for the backdrop; held still when the system or the user asks for less motion. */
@Composable
private fun rememberMotion(reduceMotion: Boolean, stage: UpdateStage): Float {
    if (reduceMotion) return 0.32f
    val transition = rememberInfiniteTransition(label = "update-$stage")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(if (stage == UpdateStage.TAPE) 5200 else 9000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "update-phase",
    )
    return phase
}

// ---- Shared pieces ---------------------------------------------------------

@Composable
private fun ChannelBadge(release: UpdateRelease, palette: UpdatePalette, mono: Boolean = false) {
    val label = when (release.releaseChannel) {
        ReleaseChannel.STABLE -> R.string.update_badge_stable
        ReleaseChannel.BETA -> R.string.update_badge_beta
        ReleaseChannel.NIGHTLY -> R.string.update_badge_nightly
    }
    val forced = release.forceUpdate
    val text = if (forced) stringResource(R.string.update_required) else stringResource(label)
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(palette.accent.copy(alpha = 0.14f))
            .border(1.dp, palette.accent.copy(alpha = 0.45f), CircleShape)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = if (forced) SfIcons.Lock else SfIcons.AutoAwesome,
            contentDescription = null,
            tint = palette.accent,
            modifier = Modifier.size(13.dp),
        )
        Spacer(Modifier.width(7.dp))
        Text(
            text = text.uppercase(),
            color = palette.accent,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 1.4.sp,
            fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default,
        )
    }
}

@Composable
private fun CloseButton(palette: UpdatePalette, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(palette.ink.copy(alpha = 0.07f))
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = SfIcons.Close,
            contentDescription = stringResource(R.string.later),
            tint = palette.ink.copy(alpha = 0.75f),
            modifier = Modifier.size(15.dp),
        )
    }
}

/** The few lines the document put under `notes`, one row each. */
@Composable
private fun NotesBlock(
    release: UpdateRelease,
    palette: UpdatePalette,
    textColor: Color,
    modifier: Modifier = Modifier,
    mono: Boolean = false,
    maxHeight: Dp = 200.dp,
) {
    val lines = release.noteLines
    Column(modifier) {
        Text(
            text = stringResource(R.string.whats_new).uppercase(),
            color = palette.accent.copy(alpha = 0.85f),
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.8.sp,
            fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default,
        )
        Spacer(Modifier.height(10.dp))
        Column(
            modifier = Modifier
                .heightIn(max = maxHeight)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (lines.isEmpty()) {
                Text(
                    text = release.title.ifBlank { stringResource(R.string.software_update) },
                    color = textColor.copy(alpha = 0.82f),
                    fontSize = 14.sp,
                    lineHeight = 21.sp,
                )
            }
            lines.forEach { line ->
                Row(verticalAlignment = Alignment.Top) {
                    Box(
                        Modifier
                            .padding(top = 7.dp)
                            .size(5.dp)
                            .clip(CircleShape)
                            .background(palette.accent.copy(alpha = 0.8f)),
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = line,
                        color = textColor.copy(alpha = 0.86f),
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                        fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default,
                    )
                }
            }
        }
    }
}

/** Download progress where there is no room for a bar: the ring around the mark. */
@Composable
private fun ProgressRing(
    value: Float?,
    palette: UpdatePalette,
    reduceMotion: Boolean,
    diameter: Dp,
    icon: ImageVector,
    done: Boolean,
) {
    val shown by animateFloatAsState(
        targetValue = value ?: 0f,
        animationSpec = if (reduceMotion) snap() else tween(320),
        label = "ring",
    )
    val spin = rememberMotion(reduceMotion && !done, UpdateStage.ORBIT)
    Box(Modifier.size(diameter), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = 3.dp.toPx()
            drawCircle(palette.ink.copy(alpha = 0.10f), size.minDimension / 2 - stroke, style = Stroke(stroke))
            val sweep = when {
                done -> 360f
                value == null -> 76f
                else -> 360f * shown.coerceIn(0f, 1f)
            }
            val start = if (value == null && !done) spin * 360f else -90f
            drawArc(
                brush = Brush.sweepGradient(listOf(palette.accent, palette.secondary, palette.warm)),
                startAngle = start,
                sweepAngle = sweep,
                useCenter = false,
                topLeft = Offset(stroke / 2, stroke / 2),
                size = Size(size.width - stroke, size.height - stroke),
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
        }
        Icon(
            imageVector = if (done) SfIcons.Check else icon,
            contentDescription = null,
            tint = if (done) palette.accent else palette.ink.copy(alpha = 0.9f),
            modifier = Modifier.size(diameter * 0.36f),
        )
    }
}

@Composable
private fun StageBar(
    value: Float?,
    palette: UpdatePalette,
    reduceMotion: Boolean,
    ticks: Boolean,
    modifier: Modifier = Modifier,
) {
    val shown by animateFloatAsState(
        targetValue = value ?: 0f,
        animationSpec = if (reduceMotion) snap() else tween(320),
        label = "bar",
    )
    val sweep = rememberMotion(reduceMotion, UpdateStage.GRID)
    Canvas(modifier.fillMaxWidth().height(10.dp)) {
        val radius = size.height / 2
        drawRoundRect(
            color = palette.ink.copy(alpha = 0.10f),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(radius, radius),
        )
        val fraction = when {
            value == null -> 0.22f
            else -> shown.coerceIn(0f, 1f)
        }
        val left = if (value == null) (size.width - size.width * fraction) * sweep else 0f
        drawRoundRect(
            brush = Brush.horizontalGradient(listOf(palette.accent, palette.secondary, palette.warm)),
            topLeft = Offset(left, 0f),
            size = Size(size.width * fraction, size.height),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(radius, radius),
        )
        if (ticks) {
            var x = size.width / 10f
            while (x < size.width) {
                drawLine(
                    color = palette.base.copy(alpha = 0.55f),
                    start = Offset(x, 0f),
                    end = Offset(x, size.height),
                    strokeWidth = 1.dp.toPx(),
                )
                x += size.width / 10f
            }
        }
    }
}

@Composable
private fun PrimaryAction(
    label: String,
    palette: UpdatePalette,
    enabled: Boolean,
    shape: RoundedCornerShape,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .height(54.dp)
            .clip(shape)
            .background(
                if (enabled) {
                    Brush.horizontalGradient(listOf(palette.accent, palette.secondary))
                } else {
                    Brush.horizontalGradient(listOf(palette.ink.copy(alpha = 0.10f), palette.ink.copy(alpha = 0.10f)))
                },
            )
            .then(if (enabled) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (enabled) palette.base else palette.ink.copy(alpha = 0.55f),
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.2.sp,
        )
    }
}

@Composable
private fun GhostAction(
    label: String,
    palette: UpdatePalette,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .height(54.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = palette.ink.copy(alpha = 0.66f),
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

/** The line under the buttons: what the state wants the user to know, or nothing. */
@Composable
private fun StatusLine(state: UpdateCenter.State, release: UpdateRelease, palette: UpdatePalette) {
    val text = when (state) {
        is UpdateCenter.State.Downloading ->
            if (state.running) {
                stringResource(R.string.update_background_note)
            } else {
                stringResource(R.string.download_now)
            }

        is UpdateCenter.State.Verifying -> stringResource(R.string.update_verifying)
        is UpdateCenter.State.Ready -> when (state.prompt) {
            UpdateCenter.ReadyPrompt.MISSED -> stringResource(R.string.update_not_installed)
            UpdateCenter.ReadyPrompt.PERMISSION -> stringResource(R.string.update_install_hint)
            UpdateCenter.ReadyPrompt.NONE -> stringResource(R.string.update_ready_title)
        }

        is UpdateCenter.State.Failed ->
            if (state.reason == "installer") {
                stringResource(R.string.update_install_hint)
            } else {
                stringResource(R.string.update_corrupt)
            }

        is UpdateCenter.State.Available ->
            if (release.forceUpdate) stringResource(R.string.update_required_body) else ""

        is UpdateCenter.State.Installing -> stringResource(R.string.update_not_installed)
    }
    if (text.isBlank()) return
    Text(
        text = text,
        color = palette.ink.copy(alpha = 0.6f),
        fontSize = 12.sp,
        lineHeight = 17.sp,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth(),
    )
}

/** The numbers under the version line: how big the download is, and where it got to. */
@Composable
private fun MetaRow(state: UpdateCenter.State, palette: UpdatePalette) {
    val context = LocalContext.current
    val parts = buildList {
        when (state) {
            is UpdateCenter.State.Downloading -> {
                if (state.total > 0) {
                    add("${percentOf(state)}%")
                    add("${formatBytes(context, state.bytes)} / ${formatBytes(context, state.total)}")
                } else if (state.bytes > 0) {
                    add(formatBytes(context, state.bytes))
                }
            }

            is UpdateCenter.State.Ready -> add(formatBytes(context, state.file.length()))
            else -> Unit
        }
    }
    if (parts.isEmpty()) return
    Text(
        text = parts.joinToString("  ·  "),
        color = palette.ink.copy(alpha = 0.5f),
        fontSize = 11.sp,
        letterSpacing = 0.6.sp,
        fontFamily = FontFamily.Monospace,
    )
}

private fun percentOf(state: UpdateCenter.State.Downloading): Int =
    if (state.total <= 0) 0 else ((state.bytes.toDouble() / state.total) * 100).roundToInt().coerceIn(0, 100)

private fun formatBytes(context: Context, bytes: Long): String =
    Formatter.formatShortFileSize(context, bytes)

private fun fractionOf(state: UpdateCenter.State): Float? = when (state) {
    is UpdateCenter.State.Downloading -> if (state.total > 0) {
        (state.bytes.toFloat() / state.total).coerceIn(0f, 1f)
    } else {
        null
    }

    is UpdateCenter.State.Verifying -> null
    is UpdateCenter.State.Ready, is UpdateCenter.State.Installing -> 1f
    is UpdateCenter.State.Available, is UpdateCenter.State.Failed -> 0f
}

private fun primaryLabel(state: UpdateCenter.State): Int = when (state) {
    is UpdateCenter.State.Available -> R.string.download_now
    is UpdateCenter.State.Failed -> R.string.try_again
    is UpdateCenter.State.Ready -> R.string.install_now
    is UpdateCenter.State.Downloading -> if (state.running) R.string.update_downloading else R.string.download_now
    is UpdateCenter.State.Verifying -> R.string.update_verifying
    is UpdateCenter.State.Installing -> R.string.install_now
}

// ---- Stage layouts ---------------------------------------------------------

@Composable
private fun AuroraLayout(
    state: UpdateCenter.State,
    release: UpdateRelease,
    palette: UpdatePalette,
    reduceMotion: Boolean,
    actions: UpdateActions,
) {
    val forced = release.forceUpdate
    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            ChannelBadge(release, palette)
            Spacer(Modifier.weight(1f))
            if (!forced) CloseButton(palette, actions.later)
        }
        Spacer(Modifier.weight(1f))
        Column(
            modifier = Modifier
                .widthIn(max = 460.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(30.dp))
                .background(palette.ink.copy(alpha = 0.055f))
                .border(1.dp, palette.accent.copy(alpha = 0.22f), RoundedCornerShape(30.dp))
                .padding(20.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ProgressRing(
                    value = fractionOf(state),
                    palette = palette,
                    reduceMotion = reduceMotion,
                    diameter = 66.dp,
                    icon = SfIcons.Download,
                    done = state is UpdateCenter.State.Ready || state is UpdateCenter.State.Installing,
                )
                Spacer(Modifier.width(16.dp))
                Column {
                    Text(
                        text = release.title.ifBlank { stringResource(R.string.software_update) },
                        color = palette.ink,
                        fontSize = 21.sp,
                        fontWeight = FontWeight.SemiBold,
                        lineHeight = 26.sp,
                    )
                    Spacer(Modifier.height(4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "v" + release.version,
                            color = palette.accent,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            fontFamily = FontFamily.Monospace,
                        )
                        Spacer(Modifier.width(10.dp))
                        MetaRow(state, palette)
                    }
                }
            }
            Spacer(Modifier.height(18.dp))
            NotesBlock(release, palette, palette.ink, maxHeight = 150.dp)
            Spacer(Modifier.height(18.dp))
            PrimaryAction(
                label = stringResource(primaryLabel(state)),
                palette = palette,
                enabled = actionsEnabled(state),
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.fillMaxWidth(),
                onClick = primaryAction(state, actions),
            )
            if (state is UpdateCenter.State.Downloading && state.running) {
                Spacer(Modifier.height(6.dp))
                GhostAction(
                    label = stringResource(R.string.update_cancel_download),
                    palette = palette,
                    onClick = actions.stop,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else if (!forced) {
                Spacer(Modifier.height(6.dp))
                GhostAction(
                    label = stringResource(R.string.later),
                    palette = palette,
                    onClick = actions.later,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Spacer(Modifier.height(6.dp))
            StatusLine(state, release, palette)
        }
    }
}

@Composable
private fun OrbitLayout(
    state: UpdateCenter.State,
    release: UpdateRelease,
    palette: UpdatePalette,
    reduceMotion: Boolean,
    actions: UpdateActions,
) {
    val forced = release.forceUpdate
    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 24.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.width(44.dp))
            Spacer(Modifier.weight(1f))
            ChannelBadge(release, palette)
            Spacer(Modifier.weight(1f))
            if (!forced) CloseButton(palette, actions.later) else Spacer(Modifier.width(44.dp))
        }
        Spacer(Modifier.height(26.dp))
        Box(contentAlignment = Alignment.Center) {
            ProgressRing(
                value = fractionOf(state),
                palette = palette,
                reduceMotion = reduceMotion,
                diameter = 214.dp,
                icon = SfIcons.AutoAwesome,
                done = state is UpdateCenter.State.Ready || state is UpdateCenter.State.Installing,
            )
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = release.version,
                    color = palette.ink,
                    fontSize = 52.sp,
                    fontWeight = FontWeight.Light,
                    letterSpacing = (-1).sp,
                )
                Text(
                    text = stringResource(R.string.software_update).uppercase(),
                    color = palette.ink.copy(alpha = 0.55f),
                    fontSize = 10.sp,
                    letterSpacing = 2.4.sp,
                )
            }
        }
        Spacer(Modifier.height(22.dp))
        Text(
            text = release.title.ifBlank { stringResource(R.string.software_update) },
            color = palette.ink,
            fontSize = 19.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
            lineHeight = 25.sp,
        )
        Spacer(Modifier.height(6.dp))
        MetaRow(state, palette)
        Spacer(Modifier.height(16.dp))
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .widthIn(max = 460.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(palette.ink.copy(alpha = 0.05f))
                .padding(horizontal = 18.dp, vertical = 16.dp),
        ) {
            NotesBlock(release, palette, palette.ink)
        }
        Spacer(Modifier.height(16.dp))
        PrimaryAction(
            label = stringResource(primaryLabel(state)),
            palette = palette,
            enabled = actionsEnabled(state),
            shape = CircleShape,
            modifier = Modifier
                .widthIn(max = 460.dp)
                .fillMaxWidth(),
            onClick = primaryAction(state, actions),
        )
        Row(
            modifier = Modifier.widthIn(max = 460.dp).fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
        ) {
            when {
                state is UpdateCenter.State.Downloading && state.running -> GhostAction(
                    stringResource(R.string.update_cancel_download), palette, actions.stop,
                )

                !forced -> GhostAction(stringResource(R.string.later), palette, actions.later)
            }
        }
        StatusLine(state, release, palette)
    }
}

@Composable
private fun GridLayout(
    state: UpdateCenter.State,
    release: UpdateRelease,
    palette: UpdatePalette,
    reduceMotion: Boolean,
    actions: UpdateActions,
) {
    val forced = release.forceUpdate
    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 22.dp, vertical = 16.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "UPDATE",
                color = palette.accent,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 3.sp,
                fontFamily = FontFamily.Monospace,
            )
            Spacer(Modifier.weight(1f))
            if (!forced) CloseButton(palette, actions.later)
        }
        Spacer(Modifier.height(28.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                text = release.version,
                color = palette.ink,
                fontSize = 64.sp,
                fontWeight = FontWeight.Medium,
                fontFamily = FontFamily.Monospace,
                letterSpacing = (-2).sp,
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.padding(bottom = 8.dp)) {
                ChannelBadge(release, palette, mono = true)
            }
        }
        Text(
            text = release.title.ifBlank { stringResource(R.string.software_update) },
            color = palette.ink.copy(alpha = 0.8f),
            fontSize = 16.sp,
            lineHeight = 23.sp,
            fontFamily = FontFamily.Monospace,
        )
        Spacer(Modifier.height(22.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StageBar(
                value = fractionOf(state),
                palette = palette,
                reduceMotion = reduceMotion,
                ticks = true,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(14.dp))
            Text(
                text = when (state) {
                    is UpdateCenter.State.Downloading -> "${percentOf(state)}%"
                    is UpdateCenter.State.Ready, is UpdateCenter.State.Installing -> "100%"
                    else -> "--"
                },
                color = palette.accent,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = FontFamily.Monospace,
            )
        }
        Spacer(Modifier.height(8.dp))
        MetaRow(state, palette)
        Spacer(Modifier.height(24.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(palette.ink.copy(alpha = 0.10f)),
        )
        Spacer(Modifier.height(22.dp))
        Box(Modifier.weight(1f, fill = false)) {
            NotesBlock(release, palette, palette.ink, mono = true)
        }
        Spacer(Modifier.height(18.dp))
        PrimaryAction(
            label = stringResource(primaryLabel(state)).uppercase(),
            palette = palette,
            enabled = actionsEnabled(state),
            shape = RoundedCornerShape(4.dp),
            modifier = Modifier.widthIn(max = 520.dp).fillMaxWidth(),
            onClick = primaryAction(state, actions),
        )
        Row(
            modifier = Modifier.widthIn(max = 520.dp).fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            when {
                state is UpdateCenter.State.Downloading && state.running -> GhostAction(
                    stringResource(R.string.update_cancel_download).uppercase(), palette, actions.stop,
                )

                !forced -> GhostAction(stringResource(R.string.later).uppercase(), palette, actions.later)
            }
        }
        StatusLine(state, release, palette)
    }
}

@Composable
private fun TapeLayout(
    state: UpdateCenter.State,
    release: UpdateRelease,
    palette: UpdatePalette,
    reduceMotion: Boolean,
    actions: UpdateActions,
) {
    val forced = release.forceUpdate
    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(top = 14.dp, bottom = 14.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ChannelBadge(release, palette)
            Spacer(Modifier.weight(1f))
            if (!forced) CloseButton(palette, actions.later)
        }
        Spacer(Modifier.height(18.dp))
        Column(
            Modifier
                .weight(1f)
                .padding(horizontal = 20.dp),
        ) {
            Text(
                text = "v" + release.version,
                color = palette.accent,
                fontSize = 78.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = (-4).sp,
                lineHeight = 82.sp,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = release.title.ifBlank { stringResource(R.string.software_update) },
                color = palette.ink,
                fontSize = 19.sp,
                fontWeight = FontWeight.Bold,
                lineHeight = 25.sp,
            )
            Spacer(Modifier.height(14.dp))
            MetaRow(state, palette)
            Spacer(Modifier.height(16.dp))
            Box(Modifier.weight(1f, fill = false)) {
                NotesBlock(release, palette, palette.ink)
            }
            Spacer(Modifier.height(18.dp))
            StageBar(
                value = fractionOf(state),
                palette = palette,
                reduceMotion = reduceMotion,
                ticks = false,
            )
        }
        Spacer(Modifier.height(16.dp))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp))
                .background(palette.ink.copy(alpha = 0.06f))
                .padding(horizontal = 20.dp, vertical = 16.dp),
        ) {
            PrimaryAction(
                label = stringResource(primaryLabel(state)),
                palette = palette,
                enabled = actionsEnabled(state),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.widthIn(max = 520.dp).fillMaxWidth(),
                onClick = primaryAction(state, actions),
            )
            Row(
                modifier = Modifier.widthIn(max = 520.dp).fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
            ) {
                when {
                    state is UpdateCenter.State.Downloading && state.running -> GhostAction(
                        stringResource(R.string.update_cancel_download), palette, actions.stop,
                    )

                    !forced -> GhostAction(stringResource(R.string.later), palette, actions.later)
                }
            }
            StatusLine(state, release, palette)
        }
    }
}

private fun actionsEnabled(state: UpdateCenter.State): Boolean = when (state) {
    is UpdateCenter.State.Available, is UpdateCenter.State.Failed, is UpdateCenter.State.Ready -> true
    is UpdateCenter.State.Downloading -> !state.running
    is UpdateCenter.State.Verifying, is UpdateCenter.State.Installing -> false
}

private fun primaryAction(state: UpdateCenter.State, actions: UpdateActions): () -> Unit = when (state) {
    is UpdateCenter.State.Available -> actions.download
    is UpdateCenter.State.Failed -> actions.retry
    is UpdateCenter.State.Ready -> actions.install
    is UpdateCenter.State.Downloading -> actions.download
    else -> ({})
}
