package com.music.bitchord.ui.screens

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.CertificateStore
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.ui.icons.SfIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The one place the certificate notice lives. It is mounted once, next to the
 * app root, so the notice is a property of the app rather than of the Settings
 * page: the certificate is read on entry, and an expired or missing one is
 * reported without the user having to go looking for it.
 *
 * The notice carries a single action, "confirm and continue": continuing
 * without a certificate is one tap, not a document to sign. What that tap
 * costs is [CertificateFrameTax] — each press adds a step, and the app stays a
 * step slower until a valid certificate is entered again.
 */
@Composable
internal fun CertificateExpiryGate() {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    // Restored before the first frame, so an expired certificate saved on the
    // last run shows the notice straight away instead of after the network.
    remember(context) { CertificateStore.load(context) }
    val certificate by CertificateStore.certificate.collectAsStateWithLifecycle()
    val rejected by CertificateStore.rejected.collectAsStateWithLifecycle()
    val termsRequested by CertificateNotice.termsRequested.collectAsStateWithLifecycle()
    var noticeAcknowledged by rememberSaveable { mutableStateOf(CertificateStore.expiryNoticeAcknowledged) }
    var updateNotice by rememberSaveable { mutableStateOf(false) }

    // Every entry checks the certificate: the first resume of a run always
    // reads the API, and a return from the background re-reads once the saved
    // answer has aged out. The request is a single small document, fetched on
    // the IO thread — nothing here touches the frame.
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                scope.launch { CertificateStore.checkOnEntry(context) }
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    // Time decides, not only the `Exp` flag: a certificate whose date has gone
    // by since the last read is over, even with the network away.
    val expired = certificate?.isExpired(System.currentTimeMillis()) == true
    // The API answered and no longer knows the saved ID: nothing is vouched
    // for, and the notice says so in those words. A device with no ID of its
    // own is not missing anything — it runs on the free list's first entry.
    val missing = certificate == null && rejected
    if ((expired || missing) && !noticeAcknowledged) {
        AlertDialog(
            onDismissRequest = {
                // Reading it and moving on adds no step: only the button does.
                noticeAcknowledged = true
                CertificateStore.expiryNoticeAcknowledged = true
            },
            title = {
                Text(
                    stringResource(
                        if (missing) {
                            R.string.certificate_missing_title
                        } else {
                            R.string.certificate_expired_dialog_title
                        },
                    ),
                )
            },
            text = {
                Text(
                    stringResource(
                        if (missing) {
                            R.string.certificate_missing_body
                        } else {
                            R.string.certificate_expired_dialog_body
                        },
                    ),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        noticeAcknowledged = true
                        // The press is the step: the level goes up here and
                        // [CertificateFrameTax] picks it up on the next frame.
                        CertificateStore.acknowledgeContinue(context)
                    },
                    shape = RoundedCornerShape(50),
                ) {
                    Text(stringResource(R.string.certificate_confirm_continue))
                }
            },
        )
    }

    if (termsRequested) {
        CertificateTermsDialog(
            onAccept = {
                CertificateNotice.dismissTerms()
                // The expired answer already ended the optimization when it was
                // read; this repeats it so accepting the terms always has the
                // effect the terms describe, whatever state the read left behind.
                AppSettings.setOptimizationSuspended(true)
            },
            onUpdate = {
                CertificateNotice.dismissTerms()
                // No browser jump from here: the notice names where the build
                // comes from, and opening GitHub is the user's own next tap.
                updateNotice = true
            },
            onDismiss = { CertificateNotice.dismissTerms() },
        )
    }

    if (updateNotice) {
        UpdateNoticeDialog(onDismiss = { updateNotice = false })
    }
}

/**
 * What continuing without a certificate costs, spent on the frame.
 *
 * Each level adds a held start (500 ms a step) and a slice of main-thread work
 * to every frame drawn while it applies (2.4 ms a step, so at the fifth step a
 * 60 fps frame is more than twice its budget). The work is real arithmetic on
 * the thread that draws and lays out, which is why it shows up as jank and
 * battery drain rather than as a number in a log. It ends the moment
 * [CertificateStore.redeem] accepts an ID — nothing here is stored on that
 * path, the level simply drops back to zero.
 *
 * Mounted directly above the app root so the tax is paid by whatever is on
 * screen, not just by the player.
 */
@Composable
internal fun CertificateFrameTax() {
    val level by CertificateStore.penaltyLevel.collectAsStateWithLifecycle()
    var holding by remember { mutableStateOf(false) }

    LaunchedEffect(level) {
        if (level <= 0) {
            holding = false
            return@LaunchedEffect
        }
        // The start is held as the level changes too, so the press that earned
        // this step is felt immediately rather than on the next launch.
        holding = true
        delay(CertificateStore.loadDelayMs)
        holding = false
    }

    if (holding) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CircularProgressIndicator(
                    color = MaterialTheme.colorScheme.primary,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(28.dp),
                )
                Spacer(Modifier.size(18.dp))
                Text(
                    text = stringResource(R.string.certificate_hold_message),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    if (level > 0) {
        LaunchedEffect(level) {
            val tax = CertificateStore.frameTaxNanos()
            // Frame callbacks keep arriving while one is outstanding, so this
            // loop sustains itself and slows every animation on screen.
            while (true) {
                withFrameNanos { }
                CertificateTax.burn(tax)
            }
        }
    }
}

/**
 * The end of the grace: once an expired certificate is [CertificateStore.LISTENING_LOCK_DAYS]
 * days old, no track starts and this says why, with the one way out — a valid
 * ID — one press away. Nothing under it is reachable while it is up, and the
 * service pauses on the same flag, so a resume from the notification or a
 * headset key comes back to this screen rather than to music.
 */
@Composable
internal fun CertificateListeningGate() {
    val context = LocalContext.current
    remember(context) { CertificateStore.load(context) }
    val locked by CertificateStore.listeningLocked.collectAsStateWithLifecycle()
    if (!locked) return
    val days by produceState(CertificateStore.daysLapsed()) {
        while (true) {
            value = CertificateStore.daysLapsed()
            delay(60 * 1000L)
        }
    }
    var entering by rememberSaveable { mutableStateOf(false) }

    Dialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.error.copy(alpha = 0.12f),
                ) {
                    Icon(
                        imageVector = SfIcons.ErrorOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(14.dp).size(28.dp),
                    )
                }
                Spacer(Modifier.size(20.dp))
                Text(
                    text = stringResource(R.string.certificate_lock_title),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.size(10.dp))
                Text(
                    text = stringResource(R.string.certificate_lock_body, days),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.size(24.dp))
                Button(
                    onClick = { entering = true },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                    shape = RoundedCornerShape(16.dp),
                ) {
                    Text(
                        text = stringResource(R.string.certificate_lock_action),
                        style = MaterialTheme.typography.titleSmall,
                    )
                }
            }
        }
    }

    if (entering) CertificateEntryDialog(onDismiss = { entering = false })
}

/**
 * The burn itself. The result is written to a field so the work cannot be
 * optimised away, and the loop is bounded by the clock rather than by a count,
 * so the same slice arrives on a fast and a slow phone.
 */
private object CertificateTax {
    @Volatile
    private var sink = 0.0

    fun burn(nanos: Long) {
        if (nanos <= 0L) return
        val end = System.nanoTime() + nanos
        var acc = sink
        while (System.nanoTime() < end) acc += kotlin.math.sqrt(acc + 1.0)
        sink = acc
    }
}

/** A request for the terms, from the notice itself or from the Settings card. */
internal object CertificateNotice {
    private val _termsRequested = MutableStateFlow(false)
    val termsRequested: StateFlow<Boolean> = _termsRequested.asStateFlow()

    fun requestTerms() {
        _termsRequested.value = true
    }

    fun dismissTerms() {
        _termsRequested.value = false
    }
}

/**
 * The terms as a document rather than a paragraph: a title, sections and a
 * closing status block, drawn from the asset as written. The body is long by
 * design, so it gets a full-height sheet — not a cramped alert — and the
 * confirmation is gated: the box can only be ticked once the end has been
 * reached on screen, and the accept button only after the box is ticked.
 */
@Composable
private fun CertificateTermsDialog(
    onAccept: () -> Unit,
    onUpdate: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val document by produceState(initialValue = "", context) {
        value = withContext(Dispatchers.IO) { TermsDocument.read(context) }
    }
    val blocks = remember(document) { parseTermsDocument(document) }
    val scroll = rememberScrollState()
    val readToEnd by remember(scroll) { derivedStateOf { !scroll.canScrollForward } }
    var ticked by rememberSaveable { mutableStateOf(false) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .fillMaxHeight(0.92f),
            shape = RoundedCornerShape(28.dp),
            color = colors.surface,
            tonalElevation = 2.dp,
        ) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = SfIcons.Lock,
                        contentDescription = null,
                        tint = colors.error,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = stringResource(R.string.certificate_terms_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = SfIcons.Close,
                            contentDescription = stringResource(R.string.certificate_terms_dismiss),
                            tint = colors.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.5f))
                CertificateTermsBody(
                    blocks = blocks,
                    scroll = scroll,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                )
                HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.5f))
                Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 12.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .toggleable(
                                value = ticked,
                                enabled = readToEnd,
                                role = Role.Checkbox,
                                onValueChange = { ticked = it },
                            )
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = ticked,
                            onCheckedChange = null,
                            enabled = readToEnd,
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = stringResource(R.string.certificate_terms_checkbox),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (readToEnd) colors.onSurface else colors.onSurfaceVariant,
                        )
                    }
                    if (!readToEnd) {
                        Text(
                            text = stringResource(R.string.certificate_terms_scroll_hint),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onSurfaceVariant,
                            modifier = Modifier.padding(start = 48.dp, bottom = 4.dp),
                        )
                    }
                    Spacer(Modifier.size(4.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(onClick = onUpdate, modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.certificate_update_app))
                        }
                        Button(
                            onClick = onAccept,
                            enabled = ticked,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(50),
                        ) {
                            Text(stringResource(R.string.certificate_terms_accept))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CertificateTermsBody(
    blocks: List<TermsBlock>,
    scroll: androidx.compose.foundation.ScrollState,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = modifier
            .verticalScroll(scroll)
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // The one sentence the rest of the document expands on, so the
        // consequence is legible before the long form starts.
        Text(
            text = stringResource(R.string.certificate_terms_summary),
            style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 22.sp),
            fontWeight = FontWeight.Medium,
            color = colors.onSurface,
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.error.copy(alpha = 0.08f), RoundedCornerShape(14.dp))
                .padding(horizontal = 14.dp, vertical = 12.dp),
        )
        blocks.forEach { block ->
            when (block) {
                is TermsBlock.Title -> Text(
                    text = block.text,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = colors.onSurface,
                )
                is TermsBlock.Subtitle -> Text(
                    text = block.text,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    color = colors.primary,
                )
                is TermsBlock.Heading -> Text(
                    text = block.text,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface,
                )
                is TermsBlock.Body -> Text(
                    text = boldPassages(block.text),
                    style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 23.sp),
                    color = colors.onSurfaceVariant,
                )
                is TermsBlock.Facts -> Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.surfaceVariant.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    block.lines.forEach { line ->
                        Text(
                            text = boldPassages(line),
                            style = MaterialTheme.typography.bodySmall.copy(lineHeight = 19.sp),
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
                is TermsBlock.Caps -> Text(
                    text = block.text,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.6.sp,
                    textAlign = TextAlign.Center,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                )
            }
        }
        Spacer(Modifier.size(8.dp))
    }
}

/** A block of the document, in the markup the asset is written in. */
internal sealed interface TermsBlock {
    data class Title(val text: String) : TermsBlock
    data class Subtitle(val text: String) : TermsBlock
    data class Heading(val text: String) : TermsBlock
    data class Body(val text: String) : TermsBlock
    data class Facts(val lines: List<String>) : TermsBlock
    data class Caps(val text: String) : TermsBlock
}

/**
 * Reads `assets/certificate/terms.md`: `#`, `##` and `###` for the title,
 * subtitle and section headings, `> ` for the status block, `! ` for the
 * closing line, a blank line between blocks and `**bold**` inside any of them.
 * Pure and cheap, so the document is parsed once per open, off nothing.
 */
internal fun parseTermsDocument(raw: String): List<TermsBlock> {
    val blocks = mutableListOf<TermsBlock>()
    val facts = mutableListOf<String>()

    fun flushFacts() {
        if (facts.isNotEmpty()) {
            blocks += TermsBlock.Facts(facts.toList())
            facts.clear()
        }
    }

    raw.lineSequence().forEach { line ->
        val trimmed = line.trim()
        when {
            trimmed.isEmpty() -> flushFacts()
            trimmed.startsWith("### ") -> {
                flushFacts()
                blocks += TermsBlock.Heading(trimmed.removePrefix("### "))
            }
            trimmed.startsWith("## ") -> {
                flushFacts()
                blocks += TermsBlock.Subtitle(trimmed.removePrefix("## "))
            }
            trimmed.startsWith("# ") -> {
                flushFacts()
                blocks += TermsBlock.Title(trimmed.removePrefix("# "))
            }
            trimmed.startsWith("> ") -> facts += trimmed.removePrefix("> ")
            trimmed.startsWith("! ") -> {
                flushFacts()
                blocks += TermsBlock.Caps(trimmed.removePrefix("! "))
            }
            else -> {
                flushFacts()
                blocks += TermsBlock.Body(trimmed)
            }
        }
    }
    flushFacts()
    return blocks
}

/** `**this**` becomes semibold; the markers themselves are dropped. */
internal fun boldPassages(text: String): AnnotatedString = buildAnnotatedString {
    text.split("**").forEachIndexed { index, part ->
        if (index % 2 == 1) {
            withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(part) }
        } else {
            append(part)
        }
    }
}

/** The document is ~20 KB and never changes at runtime, so it is read once. */
private object TermsDocument {
    @Volatile
    private var cached: String? = null

    fun read(context: Context): String = cached ?: runCatching {
        context.assets.open("certificate/terms.md").bufferedReader().use { it.readText() }
    }.getOrDefault("").also { if (it.isNotEmpty()) cached = it }
}
