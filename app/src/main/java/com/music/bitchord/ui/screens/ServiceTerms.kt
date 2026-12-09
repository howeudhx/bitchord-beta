package com.music.bitchord.ui.screens

import android.content.Context
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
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
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.BuildConfig
import com.music.bitchord.R
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.ui.theme.SystemBarIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The terms, rules and privacy notice a new person has to accept before the
 * app lets them in.
 *
 * The document ships as an asset and is versioned twice over: accepting it
 * records [VERSION] and the build's version code, so rewriting the document
 * and raising [VERSION], or shipping a new build, asks again on the next
 * launch instead of carrying an old consent forward.
 */
internal object ServiceTerms {

    /** Raise when the shipped document changes in substance. */
    const val VERSION = 2

    private const val ASSET = "legal/service_terms.md"

    /** Read once; the asset never changes at runtime. */
    @Volatile
    private var cached: String? = null

    fun read(context: Context): String = cached ?: runCatching {
        context.assets.open(ASSET).bufferedReader().use { it.readText() }
    }.getOrDefault("").also { if (it.isNotEmpty()) cached = it }
}

/**
 * The gate's own measures. Colours, type and shapes come from the theme; only
 * the reading size and the rhythm the document needs are set here.
 */
private object TermsTokens {
    /** Page gutter, and the measure a line is set to on tablets. */
    val gutter = 22.dp
    val readWidth = 620.dp

    /** 16 on 28: the size a long Thai legal text is read at on a phone. */
    val bodySize = 16.sp
    val bodyLine = 28.sp

    val cardRadius = 22.dp

    /** Shared by every chip and every button in the gate. */
    val touchTarget = 44.dp

    /** Enter once, never in a loop; the whole document reveals in this window. */
    const val REVEAL_MILLIS = 420
}

/** One หมวด: the heading that numbers it and everything under it. */
internal data class TermsSection(
    val numeral: String,
    val head: TermsBlock.Subtitle,
    val blocks: List<TermsBlock>,
)

/** The document as it is laid out: everything before the first หมวด, then the หมวด. */
internal data class TermsPage(
    val lead: List<TermsBlock>,
    val sections: List<TermsSection>,
)

/** The Thai numeral a หมวด is numbered with, when its heading carries one. */
private fun numeralOf(text: String): String? {
    val tail = text.substringAfter("หมวดที่ ", missingDelimiterValue = "").trim()
    return tail.firstOrNull()?.takeIf { it in '๐'..'๙' }?.toString()
}

/**
 * Splits the parsed document into the standfirst and its numbered หมวด, so the
 * gate can draw one card per หมวด and an index that jumps between them.
 */
internal fun buildTermsPage(blocks: List<TermsBlock>): TermsPage {
    val lead = mutableListOf<TermsBlock>()
    val sections = mutableListOf<TermsSection>()
    var head: TermsBlock.Subtitle? = null
    var body = mutableListOf<TermsBlock>()

    fun flush() {
        val current = head
        if (current == null) {
            lead += body
        } else {
            sections += TermsSection(
                numeral = numeralOf(current.text) ?: (sections.size + 1).toString(),
                head = current,
                blocks = body.toList(),
            )
        }
        body = mutableListOf()
    }

    blocks.forEach { block ->
        val numbered = block is TermsBlock.Subtitle && numeralOf(block.text) != null
        if (numbered) {
            flush()
            head = block
        } else {
            body += block
        }
    }
    flush()
    return TermsPage(lead = lead, sections = sections)
}

/**
 * Full-screen gate above every other window: no back press, no outside tap and
 * no other way past it until the document has been read to its end and
 * accepted.
 */
@Composable
internal fun ServiceTermsGate() {
    val context = LocalContext.current
    val acceptedTerms by AppSettings.acceptedServiceTermsVersion.collectAsStateWithLifecycle()
    val acceptedBuild by AppSettings.acceptedServiceTermsBuild.collectAsStateWithLifecycle()
    var acceptedNow by remember { mutableStateOf(false) }

    val thisBuild = BuildConfig.VERSION_CODE
    val accepted = acceptedTerms >= ServiceTerms.VERSION && acceptedBuild >= thisBuild
    if (acceptedNow || accepted) return

    val document by produceState(initialValue = "", context) {
        value = withContext(Dispatchers.IO) { ServiceTerms.read(context) }
    }
    val page = remember(document) { buildTermsPage(parseTermsDocument(document)) }
    val scroll = rememberScrollState()
    val readToEnd by remember {
        derivedStateOf { scroll.maxValue <= 0 || scroll.value >= scroll.maxValue - 4 }
    }

    // One animation drives every group's reveal, read in the draw phase, so the
    // document costs no recomposition per frame while it fades in.
    val reduceAnimation by AppSettings.reduceAnimation.collectAsStateWithLifecycle()
    val reveal = remember { Animatable(0f) }
    LaunchedEffect(reduceAnimation, page) {
        reveal.snapTo(0f)
        if (reduceAnimation) {
            reveal.snapTo(1f)
        } else {
            reveal.animateTo(
                targetValue = 1f,
                animationSpec = tween(
                    durationMillis = TermsTokens.REVEAL_MILLIS,
                    easing = FastOutSlowInEasing,
                ),
            )
        }
    }

    // Where each หมวด sits in the scroll content, recorded at layout: an index
    // jump animates to the offset, and the index highlights the one being read.
    val sectionTops = remember(page) { mutableStateMapOf<Int, Float>() }
    val activeSection by remember(page) {
        derivedStateOf {
            val edge = scroll.value + 80
            page.sections.indices.lastOrNull { (sectionTops[it] ?: Float.MAX_VALUE) <= edge } ?: 0
        }
    }
    val scope = rememberCoroutineScope()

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
                        .verticalScroll(scroll),
                ) {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                        Column(
                            Modifier
                                .widthIn(max = TermsTokens.readWidth)
                                .fillMaxWidth()
                                .padding(horizontal = TermsTokens.gutter),
                        ) {
                            Spacer(Modifier.height(20.dp))
                            Column(
                                Modifier.termsReveal(
                                    reveal = reveal,
                                    group = 0,
                                    groups = page.sections.size + 1,
                                ),
                            ) {
                                page.lead.forEach { TermsBlockView(it) }
                                TermsContents(
                                    sections = page.sections,
                                    active = activeSection,
                                    onJump = { index ->
                                        val top = sectionTops[index] ?: return@TermsContents
                                        scope.launch { scroll.animateScrollTo(top.toInt()) }
                                    },
                                )
                            }
                            page.sections.forEachIndexed { index, section ->
                                Box(
                                    Modifier
                                        .fillMaxWidth()
                                        .onGloballyPositioned {
                                            sectionTops[index] = it.positionInParent().y
                                        }
                                        .termsReveal(
                                            reveal = reveal,
                                            group = index + 1,
                                            groups = page.sections.size + 1,
                                        ),
                                ) {
                                    TermsSectionCard(section)
                                }
                            }
                            Spacer(Modifier.height(36.dp))
                        }
                    }
                }
                TermsFooter(
                    progressScroll = scroll,
                    readToEnd = readToEnd,
                    reduceAnimation = reduceAnimation,
                    onAccept = {
                        AppSettings.acceptServiceTerms(ServiceTerms.VERSION)
                        acceptedNow = true
                    },
                )
            }
        }
    }
}

/** Fade and rise as the document settles in, read in the draw phase. */
private fun Modifier.termsReveal(
    reveal: Animatable<Float, *>,
    group: Int,
    groups: Int,
): Modifier = graphicsLayer {
    val window = (((reveal.value * (groups + 6)) - group) / 6f).coerceIn(0f, 1f)
    alpha = window
    translationY = (1f - window) * 20.dp.toPx()
}

@Composable
private fun TermsHeader(progressScroll: ScrollState) {
    val colors = MaterialTheme.colorScheme
    Column {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier
                    .widthIn(max = TermsTokens.readWidth)
                    .fillMaxWidth()
                    .padding(
                        start = TermsTokens.gutter,
                        end = TermsTokens.gutter,
                        top = 20.dp,
                        bottom = 16.dp,
                    ),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.service_terms_eyebrow),
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 2.sp,
                        ),
                        color = colors.primary,
                    )
                    Text(
                        text = stringResource(
                            R.string.service_terms_version,
                            "${BuildConfig.VERSION_NAME} · ${BuildConfig.VERSION_CODE}",
                        ),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = FontWeight.SemiBold,
                            fontFeatureSettings = "tnum",
                        ),
                        color = colors.onSurfaceVariant,
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(colors.surfaceVariant)
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    text = stringResource(R.string.service_terms_title),
                    style = MaterialTheme.typography.headlineSmall.copy(
                        fontWeight = FontWeight.Bold,
                        lineHeight = 32.sp,
                    ),
                    color = colors.onSurface,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = stringResource(R.string.service_terms_intro),
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = colors.onSurfaceVariant,
                )
            }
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

/** The index: one chip per หมวด, the one being read filled. */
@Composable
private fun TermsContents(sections: List<TermsSection>, active: Int, onJump: (Int) -> Unit) {
    if (sections.size < 2) return
    val colors = MaterialTheme.colorScheme
    val row = rememberLazyListState()
    LaunchedEffect(active) {
        if (active in sections.indices) row.animateScrollToItem(active)
    }
    Spacer(Modifier.height(16.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = stringResource(R.string.service_terms_contents),
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.4.sp,
            ),
            color = colors.onSurfaceVariant,
        )
        Spacer(Modifier.width(12.dp))
        LazyRow(
            modifier = Modifier.weight(1f),
            state = row,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            itemsIndexed(sections) { index, section ->
                val selected = index == active
                Box(
                    modifier = Modifier
                        .heightIn(min = TermsTokens.touchTarget)
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (selected) colors.primary else colors.surfaceVariant)
                        .clickable { onJump(index) }
                        .semantics { contentDescription = section.head.text }
                        .padding(horizontal = 16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.service_terms_section, section.numeral),
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontWeight = FontWeight.Bold,
                            fontFeatureSettings = "tnum",
                        ),
                        color = if (selected) colors.onPrimary else colors.onSurfaceVariant,
                    )
                }
            }
        }
    }
    Spacer(Modifier.height(4.dp))
}

/** One หมวด as a card: its numeral, its heading, and the clauses under it. */
@Composable
private fun TermsSectionCard(section: TermsSection) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(TermsTokens.cardRadius)
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 16.dp)
            .clip(shape)
            .background(colors.surface)
            .border(1.dp, colors.outline.copy(alpha = 0.6f), shape)
            .padding(horizontal = 18.dp, vertical = 20.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(colors.primary.copy(alpha = 0.10f)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = section.numeral,
                    style = MaterialTheme.typography.titleSmall.copy(
                        fontWeight = FontWeight.Bold,
                        fontFeatureSettings = "tnum",
                    ),
                    color = colors.primary,
                )
            }
            Spacer(Modifier.width(12.dp))
            Text(
                text = section.head.text,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontWeight = FontWeight.Bold,
                    lineHeight = 26.sp,
                ),
                color = colors.onSurface,
                modifier = Modifier.padding(top = 3.dp),
            )
        }
        if (section.blocks.isNotEmpty()) Spacer(Modifier.height(6.dp))
        section.blocks.forEach { TermsBlockView(it) }
    }
}

@Composable
private fun TermsBlockView(block: TermsBlock) {
    val colors = MaterialTheme.colorScheme
    val body = TextStyle(
        fontSize = TermsTokens.bodySize,
        lineHeight = TermsTokens.bodyLine,
        fontWeight = FontWeight.Medium,
        color = colors.onSurface,
    )
    when (block) {
        is TermsBlock.Title -> Text(
            text = boldPassages(block.text),
            style = body.copy(fontSize = 26.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold),
            modifier = Modifier.padding(bottom = 12.dp),
        )

        // Before the first หมวด this is the standfirst: set quieter than the
        // title, and apart from the cards that follow.
        is TermsBlock.Subtitle -> Text(
            text = block.text,
            style = body.copy(
                fontSize = 15.sp,
                lineHeight = 26.sp,
                color = colors.onSurfaceVariant,
            ),
            modifier = Modifier.padding(bottom = 6.dp),
        )

        is TermsBlock.Heading -> Row(Modifier.padding(top = 16.dp, bottom = 6.dp)) {
            Box(
                Modifier
                    .padding(top = 6.dp)
                    .size(width = 3.dp, height = 15.dp)
                    .background(colors.primary, RoundedCornerShape(2.dp)),
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = block.text,
                style = body.copy(
                    fontSize = 16.sp,
                    lineHeight = 26.sp,
                    fontWeight = FontWeight.Bold,
                ),
            )
        }

        is TermsBlock.Body -> Text(
            text = boldPassages(block.text),
            style = body,
            modifier = Modifier.padding(bottom = 12.dp),
        )

        is TermsBlock.Facts -> Text(
            text = block.lines.joinToString("\n") { boldPassages(it) },
            style = body.copy(fontSize = 15.sp, lineHeight = 25.sp),
            modifier = Modifier.padding(bottom = 12.dp),
        )

        is TermsBlock.Caps -> Text(
            text = block.text,
            style = body.copy(fontWeight = FontWeight.Bold),
            modifier = Modifier
                .padding(top = 4.dp, bottom = 8.dp)
                .background(colors.primary.copy(alpha = 0.08f), RoundedCornerShape(14.dp))
                .padding(14.dp),
        )
    }
}

@Composable
private fun TermsFooter(
    progressScroll: ScrollState,
    readToEnd: Boolean,
    reduceAnimation: Boolean,
    onAccept: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val percent by remember {
        derivedStateOf {
            val max = progressScroll.maxValue
            if (max <= 0) {
                100
            } else {
                ((progressScroll.value.toFloat() / max) * 100f).toInt().coerceIn(0, 100)
            }
        }
    }
    Column(Modifier.fillMaxWidth().background(colors.background)) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(colors.outline.copy(alpha = 0.5f)),
        )
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier
                    .widthIn(max = TermsTokens.readWidth)
                    .fillMaxWidth()
                    .padding(
                        start = TermsTokens.gutter,
                        end = TermsTokens.gutter,
                        top = 14.dp,
                        bottom = 18.dp,
                    ),
            ) {
                Crossfade(
                    targetState = readToEnd,
                    animationSpec = if (reduceAnimation) snap() else tween(180),
                    label = "terms-status",
                ) { done ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (done) {
                            Box(
                                Modifier
                                    .size(7.dp)
                                    .background(colors.primary, RoundedCornerShape(50)),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.service_terms_ready),
                                style = MaterialTheme.typography.labelMedium
                                    .copy(fontWeight = FontWeight.Bold),
                                color = colors.primary,
                            )
                        } else {
                            Text(
                                text = stringResource(R.string.service_terms_progress, percent),
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = FontWeight.SemiBold,
                                    fontFeatureSettings = "tnum",
                                ),
                                color = colors.onSurfaceVariant,
                            )
                        }
                    }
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
                        disabledContainerColor = colors.surfaceVariant,
                        disabledContentColor = colors.onSurfaceVariant.copy(alpha = 0.5f),
                    ),
                ) {
                    Text(
                        text = stringResource(R.string.service_terms_accept),
                        style = MaterialTheme.typography.titleMedium
                            .copy(fontWeight = FontWeight.Bold),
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
}
