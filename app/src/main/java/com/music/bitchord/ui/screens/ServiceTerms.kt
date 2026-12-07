package com.music.bitchord.ui.screens

import android.content.Context
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.ui.theme.SystemBarIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The terms, rules and privacy notice a new person has to accept before the
 * app lets them in.
 *
 * The document ships as an asset and is versioned: accepting it records
 * [VERSION], so rewriting the document and raising [VERSION] asks again on the
 * next launch instead of carrying an old consent forward.
 */
internal object ServiceTerms {

    /** Raise when the shipped document changes in substance. */
    const val VERSION = 1

    private const val ASSET = "legal/service_terms.md"

    /** Read once; the asset never changes at runtime. */
    @Volatile
    private var cached: String? = null

    fun read(context: Context): String = cached ?: runCatching {
        context.assets.open(ASSET).bufferedReader().use { it.readText() }
    }.getOrDefault("").also { if (it.isNotEmpty()) cached = it }
}

/**
 * Full-screen gate above every other window: no back press, no outside tap and
 * no other way past it until the document has been read to its end and
 * accepted.
 */
@Composable
internal fun ServiceTermsGate() {
    val context = LocalContext.current
    val acceptedVersion by AppSettings.acceptedServiceTermsVersion.collectAsStateWithLifecycle()
    var acceptedNow by remember { mutableStateOf(false) }

    if (acceptedNow || acceptedVersion >= ServiceTerms.VERSION) return

    val document by produceState(initialValue = "", context) {
        value = withContext(Dispatchers.IO) { ServiceTerms.read(context) }
    }
    val blocks = remember(document) { parseTermsDocument(document) }
    val scroll = rememberScrollState()
    val readToEnd by remember {
        derivedStateOf { scroll.maxValue <= 0 || scroll.value >= scroll.maxValue - 4 }
    }

    // One animation drives every block's reveal, read in the draw phase, so a
    // 40-block document costs no recomposition per frame.
    val reduceAnimation by AppSettings.reduceAnimation.collectAsStateWithLifecycle()
    val reveal = remember { Animatable(0f) }
    LaunchedEffect(reduceAnimation) {
        if (reduceAnimation) reveal.snapTo(1f) else
            reveal.animateTo(1f, tween(durationMillis = 640, easing = FastOutSlowInEasing))
    }

    Dialog(
        onDismissRequest = {},
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
        ),
    ) {
        val colors = MaterialTheme.colorScheme
        // The dialog has a window of its own, so the activity's system bar
        // icons do not apply to it: set them against this background.
        SystemBarIcons(dark = colors.background.luminance() < 0.5f)
        val view = LocalView.current
        SideEffect {
            (view.parent as? DialogWindowProvider)?.window?.setDimAmount(0f)
        }
        Surface(modifier = Modifier.fillMaxSize(), color = colors.background) {
            Column(Modifier.fillMaxSize().systemBarsPadding()) {
                TermsHeader(progressScroll = scroll)
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(scroll)
                        .padding(horizontal = 24.dp),
                ) {
                    Spacer(Modifier.height(20.dp))
                    blocks.forEachIndexed { index, block ->
                        TermsBlockView(
                            block = block,
                            modifier = Modifier.graphicsLayer {
                                val window = (((reveal.value * (blocks.size + 8)) - index) / 8f)
                                    .coerceIn(0f, 1f)
                                alpha = window
                                translationY = (1f - window) * 24.dp.toPx()
                            },
                        )
                    }
                    Spacer(Modifier.height(32.dp))
                }
                TermsFooter(
                    readToEnd = readToEnd && blocks.isNotEmpty(),
                    onAccept = {
                        AppSettings.acceptServiceTerms(ServiceTerms.VERSION)
                        acceptedNow = true
                    },
                )
            }
        }
    }
}

@Composable
private fun TermsHeader(progressScroll: ScrollState) {
    val colors = MaterialTheme.colorScheme
    Column {
        Column(Modifier.padding(start = 24.dp, end = 24.dp, top = 20.dp, bottom = 14.dp)) {
            Text(
                text = stringResource(R.string.service_terms_eyebrow),
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 2.sp,
                ),
                color = colors.primary,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.service_terms_title),
                style = MaterialTheme.typography.headlineSmall.copy(
                    fontWeight = FontWeight.Bold,
                    lineHeight = 32.sp,
                ),
                color = colors.onSurface,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = stringResource(R.string.service_terms_intro),
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = colors.onSurfaceVariant,
            )
        }
        // Read progress, drawn from the scroll state in the draw phase: the bar
        // tracks the thumb without recomposing the document on every pixel.
        Canvas(Modifier.fillMaxWidth().height(3.dp)) {
            drawRect(color = colors.outlineVariant.copy(alpha = 0.5f), size = size)
            val max = progressScroll.maxValue
            val fraction =
                if (max <= 0) 1f else (progressScroll.value.toFloat() / max).coerceIn(0f, 1f)
            drawRect(
                color = colors.primary,
                size = Size(size.width * fraction, size.height),
            )
        }
    }
}

@Composable
private fun TermsBlockView(block: TermsBlock, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val body = TextStyle(
        fontSize = 16.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.Medium,
        color = colors.onSurface,
    )
    when (block) {
        is TermsBlock.Title -> Text(
            text = boldPassages(block.text),
            style = body.copy(fontSize = 25.sp, lineHeight = 35.sp, fontWeight = FontWeight.Bold),
            modifier = modifier.padding(bottom = 10.dp),
        )

        is TermsBlock.Subtitle -> Column(modifier.padding(top = 26.dp, bottom = 12.dp)) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(2.dp)
                    .background(colors.primary, RoundedCornerShape(1.dp)),
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = block.text,
                style = body.copy(fontSize = 20.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold),
            )
        }

        is TermsBlock.Heading -> Text(
            text = block.text,
            style = body.copy(fontSize = 17.sp, lineHeight = 27.sp, fontWeight = FontWeight.Bold),
            modifier = modifier.padding(top = 18.dp, bottom = 8.dp),
        )

        is TermsBlock.Body -> Text(
            text = boldPassages(block.text),
            style = body,
            modifier = modifier.padding(bottom = 14.dp),
        )

        is TermsBlock.Facts -> Text(
            text = block.lines.joinToString("\n") { boldPassages(it) },
            style = body.copy(fontSize = 15.sp, lineHeight = 25.sp),
            modifier = modifier.padding(bottom = 14.dp),
        )

        is TermsBlock.Caps -> Text(
            text = block.text,
            style = body.copy(fontWeight = FontWeight.Bold),
            modifier = modifier
                .padding(vertical = 10.dp)
                .background(colors.primary.copy(alpha = 0.08f), RoundedCornerShape(14.dp))
                .padding(14.dp),
        )
    }
}

@Composable
private fun TermsFooter(readToEnd: Boolean, onAccept: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val hint = stringResource(
        if (readToEnd) R.string.service_terms_ready else R.string.service_terms_scroll_hint,
    )
    Surface(color = colors.surface, tonalElevation = 3.dp) {
        Column(Modifier.padding(start = 24.dp, end = 24.dp, top = 14.dp, bottom = 18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (readToEnd) {
                    Box(
                        Modifier
                            .width(3.dp)
                            .height(16.dp)
                            .background(colors.primary, RoundedCornerShape(2.dp)),
                    )
                    Spacer(Modifier.width(10.dp))
                }
                Text(
                    text = hint,
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                    color = if (readToEnd) colors.primary else colors.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = onAccept,
                enabled = readToEnd,
                modifier = Modifier.fillMaxWidth().height(52.dp),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.primary,
                    contentColor = colors.onPrimary,
                ),
            ) {
                Text(
                    text = stringResource(R.string.service_terms_accept),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.service_terms_accept_note),
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
            )
        }
    }
}
