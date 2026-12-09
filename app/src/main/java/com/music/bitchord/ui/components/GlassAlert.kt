package com.music.bitchord.ui.components

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.data.settings.AppSettings

/**
 * One alert, as the app shows them: a title, a sentence, and the two ways out.
 * Raised through [GlassAlerts] and drawn by [GlassAlertHost], so it carries the
 * bar's liquid glass rather than the platform dialog's opaque slab.
 */
class GlassAlert(
    val title: String?,
    val message: String,
    val confirmLabel: String,
    val dismissLabel: String?,
    val onConfirm: () -> Unit,
    /** Work in progress: a spinner where the buttons would be, and no way out. */
    val busy: Boolean = false,
)

object GlassAlerts {
    var current by mutableStateOf<GlassAlert?>(null)
        private set

    fun show(alert: GlassAlert) {
        current = alert
    }

    fun dismiss() {
        current = null
    }
}

/**
 * Mounted once near the app root: the alert has to sit above whatever raised it
 * and sample the same backdrop the bar does, which a `Dialog` in a window of its
 * own cannot — it has no backdrop of ours to capture.
 */
@Composable
fun GlassAlertHost(modifier: Modifier = Modifier) {
    val alert = GlassAlerts.current
    // The card outlives the state by one animation, or it would vanish instead
    // of leaving.
    var held by remember { mutableStateOf<GlassAlert?>(null) }
    if (alert != null) held = alert
    val visible = alert != null

    val reduceAnimation by AppSettings.reduceAnimation.collectAsStateWithLifecycle()
    val reduceDynamicBlur by AppSettings.reduceDynamicBlur.collectAsStateWithLifecycle()
    val useGlass = LocalLiquidGlassEnabled.current && isGlassSupported()

    val progress by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = if (reduceAnimation) snap() else AlertSpring,
        label = "alertIn",
    )

    val shown = held ?: return
    // Fully gone: draw nothing and, more to the point, take no touches.
    if (!visible && progress <= 0.01f) return

    val shape = RoundedCornerShape(28.dp)
    val surface = MaterialTheme.colorScheme.surface

    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        // The scrim is its own sibling of the card, so a tap on the card cannot
        // fall through to it and dismiss what the user is reading.
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.38f * progress))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) {
                    if (visible && shown.dismissLabel != null) GlassAlerts.dismiss()
                },
        )
        Column(
            modifier = Modifier
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 28.dp)
                .widthIn(max = 400.dp)
                .graphicsLayer {
                    val s = 0.94f + 0.06f * progress
                    scaleX = s
                    scaleY = s
                    alpha = progress
                }
                .clip(shape)
                .then(
                    when {
                        useGlass -> Modifier.liquidGlass(shape = shape)
                        reduceDynamicBlur -> Modifier.background(surface)
                        else -> Modifier.background(surface.copy(alpha = 0.92f))
                    },
                )
                .border(GLASS_EDGE_WIDTH, GLASS_EDGE_COLOR, shape)
                .padding(horizontal = 24.dp, vertical = 22.dp),
        ) {
            shown.title?.let { title ->
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(10.dp))
            }
            Text(
                text = shown.message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(20.dp))
            if (shown.busy) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                return@Column
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                shown.dismissLabel?.let { label ->
                    PillAction(label = label, filled = false) { GlassAlerts.dismiss() }
                    Spacer(Modifier.width(8.dp))
                }
                PillAction(label = shown.confirmLabel, filled = true) {
                    val action = shown.onConfirm
                    GlassAlerts.dismiss()
                    action()
                }
            }
        }
    }
}

@Composable
private fun PillAction(label: String, filled: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    val container = if (filled) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    }
    val content = if (filled) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
    Box(
        modifier = Modifier
            .clip(shape)
            .background(container)
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = content,
            textAlign = TextAlign.Center,
        )
    }
}

private val AlertSpring = spring<Float>(
    dampingRatio = 0.86f,
    stiffness = Spring.StiffnessMediumLow,
)
