package com.music.bitchord.ui.screens

import android.text.format.DateUtils
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.AppUpdateChecker
import com.music.bitchord.data.CertificateStore
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.ui.icons.SfIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/**
 * The certificate this build runs under, as a card on the Settings page. It is
 * the statement; the notice that greets a stale certificate lives next to the
 * app root ([CertificateExpiryGate]) and is the same for both places. Like the
 * version line under it, this is a fact about the app, not a preference. The
 * API is read on every entry to the app and when the refresh button is tapped;
 * the card itself re-reads only if the saved answer is missing or older than
 * [CertificateStore.STALE_AFTER_MS], and everything else is drawn from the last
 * answer — which is what keeps it free with no connection.
 */
@Composable
internal fun CertificateGroup() {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val certificate by CertificateStore.certificate.collectAsStateWithLifecycle()
    val checking by CertificateStore.checking.collectAsStateWithLifecycle()
    var expanded by rememberSaveable { mutableStateOf(false) }
    var offline by rememberSaveable { mutableStateOf(false) }
    var updateNotice by rememberSaveable { mutableStateOf(false) }
    val suspended by AppSettings.optimizationSuspended.collectAsStateWithLifecycle()
    val penalty by CertificateStore.penaltyLevel.collectAsStateWithLifecycle()
    val hasOwnId by CertificateStore.hasCertificateId.collectAsStateWithLifecycle()
    val ownId by CertificateStore.ownId.collectAsStateWithLifecycle()
    val rejected by CertificateStore.rejected.collectAsStateWithLifecycle()
    var entryOpen by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        CertificateStore.load(context)
        val saved = CertificateStore.certificate.value
        val stale = saved == null || saved.checkedAt == 0L ||
            System.currentTimeMillis() - saved.checkedAt > CertificateStore.STALE_AFTER_MS
        if (stale) {
            // The read happens here rather than at launch, so a page that is
            // never opened never costs a request.
            offline = !CertificateStore.refresh(context)
        }
    }

    val cert = certificate
    val expired = cert?.isExpired(System.currentTimeMillis()) == true
    // A certificate of the user's own that the last read confirmed. With one
    // installed there is nothing to type into, so the field leaves the page;
    // it comes back the moment the certificate stops being valid.
    val installed = hasOwnId && cert != null && !expired && !rejected
    val statusColor = if (expired || suspended) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    val statusText = when {
        suspended -> stringResource(R.string.certificate_raw_mode_title)
        expired -> stringResource(R.string.certificate_expired_title)
        cert != null -> stringResource(R.string.certificate_verified)
        checking -> stringResource(R.string.certificate_checking)
        else -> stringResource(R.string.certificate_not_checked)
    }

    SettingsGroup(
        header = stringResource(R.string.certificate),
        footer = when {
            offline && cert != null -> stringResource(R.string.certificate_offline)
            offline -> stringResource(R.string.certificate_unreachable)
            else -> null
        },
    ) {
        // One block rather than a row per fact: the status, the ID and what is
        // left of it are the page, and the actions start underneath.
        CertificateHeader(
            certificate = cert,
            statusText = statusText,
            statusColor = statusColor,
            expired = expired,
            suspended = suspended,
            hasOwnId = hasOwnId,
            ownId = ownId,
            expanded = expanded,
            onToggle = { expanded = !expanded },
            onCopy = cert?.let { current ->
                {
                    clipboard.setText(AnnotatedString(current.id))
                    Toast.makeText(context, R.string.certificate_copied, Toast.LENGTH_SHORT).show()
                }
            },
        )
        RowDivider()
        // One row while there is something to enter. An installed certificate is
        // the block above and nothing else, so this becomes the quiet way to
        // swap it instead of a box sitting on the page on every visit.
        SettingsRow(
            icon = SfIcons.Key,
            title = stringResource(
                if (installed) R.string.certificate_replace_title else R.string.certificate_enter_title,
            ),
            subtitle = when {
                installed -> stringResource(R.string.certificate_replace_body)
                cert != null && hasOwnId -> null
                // Without an ID of the user's own the app runs on the free
                // entry of the issuer's list, and the row says so rather than
                // pretending the user chose it.
                cert != null -> stringResource(R.string.certificate_free_id, cert.id)
                // An ID is saved but the last read has not confirmed it: name it
                // rather than claiming no certificate was entered.
                hasOwnId -> stringResource(R.string.certificate_saved_not_checked, ownId.orEmpty())
                else -> stringResource(R.string.certificate_missing_title)
            },
            // The stand-in paragraph runs to six or seven lines on a phone in
            // Thai; the row is the only explanation on the page and must not be
            // cut. It sits alone here, so the extra height costs nothing.
            subtitleMaxLines = Int.MAX_VALUE,
            onClick = { entryOpen = true },
            trailing = {
                Icon(
                    imageVector = SfIcons.ChevronRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            },
        )
        if (penalty > 0) {
            RowDivider()
            SettingsRow(
                icon = SfIcons.Warning,
                title = stringResource(R.string.certificate_slow_title),
                subtitle = stringResource(R.string.certificate_slow_body),
            )
        }
        // The expired row is the standing version of the notice: tapping it is
        // the same trip to the update as the dialog's button.
        if (cert != null && expired) {
            RowDivider()
            SettingsRow(
                icon = SfIcons.ErrorOutline,
                title = stringResource(R.string.certificate_update_action),
                onClick = { updateNotice = true },
                trailing = {
                    Icon(
                        imageVector = SfIcons.ChevronRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(18.dp),
                    )
                },
            )
            // The other way to keep using an expired build: continue without the
            // certificate, which is what ends the optimization. The terms are
            // read first, every time, and only the explicit accept switches it.
            if (!suspended) {
                RowDivider()
                SettingsRow(
                    icon = SfIcons.Info,
                    title = stringResource(R.string.certificate_continue_anyway),
                    onClick = { CertificateNotice.requestTerms() },
                    trailing = {
                        Icon(
                            imageVector = SfIcons.ChevronRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                )
            }
        }
        if (expanded) {
            RowDivider()
            SettingsRow(
                title = stringResource(R.string.certificate_status),
                trailing = { CertificatePill(text = statusText, color = statusColor) },
            )
            RowDivider()
            SettingsRow(
                title = stringResource(R.string.certificate_encryption),
                trailing = { CertificateValue(stringResource(R.string.certificate_encryption_value)) },
            )
            RowDivider()
            SettingsRow(
                title = stringResource(R.string.certificate_api),
                trailing = {
                    CertificateValue(
                        when {
                            cert == null -> stringResource(R.string.certificate_api_unknown)
                            offline -> stringResource(R.string.certificate_api_cached)
                            else -> stringResource(R.string.certificate_api_passed)
                        },
                    )
                },
            )
            RowDivider()
            SettingsRow(
                title = stringResource(R.string.certificate_last_checked),
                subtitle = cert?.checkedAt?.takeIf { it > 0L }?.let {
                    DateUtils.getRelativeTimeSpanString(
                        it,
                        System.currentTimeMillis(),
                        DateUtils.MINUTE_IN_MILLIS,
                    ).toString()
                } ?: stringResource(R.string.certificate_never_checked),
                trailing = {
                    if (checking) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        IconButton(onClick = {
                            scope.launch { offline = !CertificateStore.refresh(context) }
                        }) {
                            Icon(
                                imageVector = SfIcons.Cached,
                                contentDescription = stringResource(R.string.certificate_refresh),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                },
            )
        }
    }
    if (entryOpen) {
        CertificateEntryDialog(onDismiss = { entryOpen = false })
    }
    if (updateNotice) {
        UpdateNoticeDialog(onDismiss = { updateNotice = false })
    }
}

@Composable
private fun CertificateValue(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun CertificatePill(text: String, color: Color) {
    Box(
        modifier = Modifier
            .background(color.copy(alpha = 0.14f), RoundedCornerShape(50))
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = color,
        )
    }
}

/**
 * Says where the update comes from: the developer builds the APK and uploads
 * it to GitHub. Pressing the notice used to leave the app for that page, which
 * is not what reading it should cost, so nothing here opens a browser — the
 * dialog states the facts and closes.
 */
@Composable
internal fun UpdateNoticeDialog(onDismiss: () -> Unit) {
    val available = AppUpdateChecker.available.value
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.certificate_update_dialog_title)) },
        text = {
            Text(
                if (available != null) {
                    stringResource(R.string.certificate_update_dialog_body_build, available.version)
                } else {
                    stringResource(R.string.certificate_update_dialog_body)
                },
            )
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.certificate_update_dialog_close))
            }
        },
    )
}

/**
 * The time left on the certificate, ticking once a second.
 *
 * Four unit blocks — days, hours, minutes, seconds — each sliding its new value
 * in from below on the change, so the seconds read as motion rather than as a
 * number that rewrites itself, and a bar under them that empties as the
 * certificate is used up. An issuer that set no expiry date gets one line
 * saying so and no timer: there is nothing to count down.
 */
/**
 * The top of the page: what state the certificate is in, which ID it is, and
 * what is left of it — one block, no rows. Everything that can be done about it
 * is a row underneath, and the details stay behind the chevron.
 */
@Composable
private fun CertificateHeader(
    certificate: CertificateStore.Certificate?,
    statusText: String,
    statusColor: Color,
    expired: Boolean,
    suspended: Boolean,
    hasOwnId: Boolean,
    ownId: String?,
    expanded: Boolean,
    onToggle: () -> Unit,
    onCopy: (() -> Unit)?,
) {
    val shownId = certificate?.id ?: ownId
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .padding(horizontal = ROW_INSET, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // The state is a chip now: a lone dot at this size was easy to miss
            // on a page whose whole subject is the state.
            Surface(shape = RoundedCornerShape(50), color = statusColor.copy(alpha = 0.12f)) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(statusColor),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = statusText.uppercase(),
                        style = MaterialTheme.typography.labelSmall,
                        color = statusColor,
                        letterSpacing = 0.8.sp,
                        maxLines = 1,
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            Icon(
                imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = stringResource(
                    if (expanded) R.string.certificate_hide_details else R.string.certificate_details,
                ),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
        // The ID in its own field, monospaced and copyable in place: it is the
        // one string on this page people read out loud.
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 4.dp, top = 3.dp, bottom = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = shownId ?: stringResource(R.string.certificate_no_id),
                    style = MaterialTheme.typography.titleMedium,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Medium,
                    color = if (shownId == null) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (onCopy != null) {
                    IconButton(onClick = onCopy, modifier = Modifier.size(32.dp)) {
                        Icon(
                            imageVector = SfIcons.ContentCopy,
                            contentDescription = stringResource(R.string.certificate_copy),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                }
            }
        }
        // Without an ID of the user's own the app runs on the free entry of the
        // issuer's list, and the block says so rather than pretending they
        // chose it.
        if (certificate != null && !hasOwnId) {
            Text(
                text = stringResource(R.string.certificate_free_id, certificate.id),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        // An ID is saved but the last read has not confirmed it: say that, and
        // name it, instead of claiming none was entered.
        if (certificate == null && ownId != null) {
            Text(
                text = stringResource(R.string.certificate_saved_not_checked, ownId),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        when {
            expired -> {
                Text(
                    text = stringResource(
                        if (suspended) R.string.certificate_raw_mode_body else R.string.certificate_expired_body,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                // How long it has been lapsed is the number that decides how
                // slow the app is and when listening stops, so it is shown.
                val lapsed = CertificateStore.daysLapsed()
                if (lapsed > 0) {
                    Text(
                        text = stringResource(R.string.certificate_lapsed_days, lapsed),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
            certificate != null -> CertificateCountdown(certificate = certificate)
        }
    }
}

@Composable
private fun CertificateCountdown(certificate: CertificateStore.Certificate) {
    val expiresAt = certificate.expiresAt
    if (expiresAt == null) {
        Text(
            text = stringResource(R.string.certificate_no_expiry),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 2.dp),
        )
        return
    }

    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(expiresAt) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1000L)
        }
    }

    val remaining = (expiresAt - now).coerceAtLeast(0L)
    val total = remember(expiresAt, certificate.issuedAt) {
        (expiresAt - (certificate.issuedAt ?: (expiresAt - 1L))).coerceAtLeast(1L)
    }
    val fraction by animateFloatAsState(
        targetValue = (remaining.toFloat() / total.toFloat()).coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 900, easing = LinearEasing),
        label = "certificateRemaining",
    )
    // A day left is the point at which the number stops being trivia.
    val urgent = remaining <= 24L * 60 * 60 * 1000
    val color = if (urgent) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary

    val days = remaining / 86_400_000L
    val hours = remaining % 86_400_000L / 3_600_000L
    val minutes = remaining % 3_600_000L / 60_000L
    val seconds = remaining % 60_000L / 1000L

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CountdownUnit(days, stringResource(R.string.certificate_unit_days), color, Modifier.weight(1f))
            CountdownColon(color)
            CountdownUnit(hours, stringResource(R.string.certificate_unit_hours), color, Modifier.weight(1f))
            CountdownColon(color)
            CountdownUnit(minutes, stringResource(R.string.certificate_unit_minutes), color, Modifier.weight(1f))
            CountdownColon(color)
            CountdownUnit(seconds, stringResource(R.string.certificate_unit_seconds), color, Modifier.weight(1f))
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(3.dp)
                .clip(RoundedCornerShape(50))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(50))
                    .background(color),
            )
        }
        Text(
            text = stringResource(R.string.certificate_expires_on, formatCertificateDate(expiresAt)),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun CountdownUnit(value: Long, label: String, color: Color, modifier: Modifier = Modifier) {
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        AnimatedContent(
            targetState = value,
            transitionSpec = {
                (slideInVertically { height -> height } + fadeIn()) togetherWith
                    (slideOutVertically { height -> -height } + fadeOut())
            },
            label = "countdown",
        ) { shown ->
            Text(
                text = shown.toString().padStart(2, '0'),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = color,
                maxLines = 1,
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

@Composable
private fun CountdownColon(color: Color) {
    Text(
        text = ":",
        style = MaterialTheme.typography.titleLarge,
        color = color.copy(alpha = 0.5f),
        modifier = Modifier.padding(bottom = 16.dp),
    )
}

/** The expiry date in the phone's own format; the digits above are the rest. */
private fun formatCertificateDate(epochMillis: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
        .format(Date(epochMillis))

/**
 * Where a certificate ID is entered.
 *
 * The ID is checked against the API list by [CertificateStore.redeem] — the
 * list is the authority, so a typo is refused here rather than saved and
 * puzzled over later — and on success the store applies it on the spot: the
 * optimization comes back, the penalty drops to zero and the countdown appears,
 * with no restart, because the card and the gate read the same flows.
 */
@Composable
internal fun CertificateEntryDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var text by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<CertificateStore.RedeemResult?>(null) }

    Dialog(
        onDismissRequest = { if (!busy) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.fillMaxWidth(0.92f),
        ) {
            Column(
                modifier = Modifier.padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(
                    text = stringResource(R.string.certificate_enter_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.certificate_enter_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = {
                        text = it
                        result = null
                    },
                    label = { Text(stringResource(R.string.certificate_enter_label)) },
                    placeholder = { Text("KAWNEW:…") },
                    singleLine = false,
                    minLines = 2,
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = {
                            clipboard.getText()?.text?.let {
                                text = it
                                result = null
                            }
                        },
                        enabled = !busy,
                    ) {
                        Text(stringResource(R.string.certificate_paste))
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onDismiss, enabled = !busy) {
                        Text(stringResource(R.string.cancel))
                    }
                    Button(
                        onClick = {
                            scope.launch {
                                busy = true
                                val redeemed = CertificateStore.redeem(context, text)
                                result = redeemed
                                busy = false
                                // Accepted: the card behind already shows the
                                // new state, so the dialog gets out of the way
                                // instead of asking for a second press. The
                                // message is left on screen long enough to read.
                                if (redeemed == CertificateStore.RedeemResult.ACCEPTED) {
                                    delay(800L)
                                    onDismiss()
                                }
                            }
                        },
                        enabled = !busy && text.isNotBlank(),
                        shape = RoundedCornerShape(50),
                    ) {
                        if (busy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                        } else {
                            Text(stringResource(R.string.certificate_enter_confirm))
                        }
                    }
                }
                val message = result?.let { redeemMessage(it) }
                if (message != null) {
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (
                            result == CertificateStore.RedeemResult.ACCEPTED ||
                            result == CertificateStore.RedeemResult.EXPIRED_ACCEPTED
                        ) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.error
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun redeemMessage(result: CertificateStore.RedeemResult): String = when (result) {
    CertificateStore.RedeemResult.ACCEPTED -> stringResource(R.string.certificate_enter_ok)
    CertificateStore.RedeemResult.MALFORMED -> stringResource(R.string.certificate_enter_malformed)
    CertificateStore.RedeemResult.NOT_FOUND -> stringResource(R.string.certificate_enter_not_found)
    CertificateStore.RedeemResult.EXPIRED -> stringResource(R.string.certificate_enter_expired)
    CertificateStore.RedeemResult.UNREACHABLE -> stringResource(R.string.certificate_enter_unreachable)
    CertificateStore.RedeemResult.NOT_ALLOWED -> stringResource(R.string.certificate_enter_not_allowed)
    // Installed, and it reads as an expired certificate from here on: the card
    // says so, and the ladder starts on the next frame.
    CertificateStore.RedeemResult.EXPIRED_ACCEPTED -> stringResource(R.string.certificate_enter_ok)
}
