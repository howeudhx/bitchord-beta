package com.music.bitchord.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.DateUtils
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.AppUpdateChecker
import com.music.bitchord.data.CertificateStore
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.ui.icons.SfIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
    val suspended by AppSettings.optimizationSuspended.collectAsStateWithLifecycle()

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
    val expired = cert?.expired == true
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
        SettingsRow(
            icon = if (expired) SfIcons.Warning else SfIcons.Lock,
            title = stringResource(R.string.certificate_issuer),
            subtitle = if (expired) {
                stringResource(
                    if (suspended) R.string.certificate_raw_mode_body else R.string.certificate_expired_body,
                )
            } else {
                stringResource(R.string.certificate_status_line, statusText, stringResource(R.string.certificate_secure))
            },
            onClick = { expanded = !expanded },
            trailing = {
                Icon(
                    imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = stringResource(
                        if (expanded) R.string.certificate_hide_details else R.string.certificate_details,
                    ),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            },
        )
        // The expired row is the standing version of the notice: tapping it is
        // the same trip to the update as the dialog's button.
        if (cert != null && cert.expired) {
            RowDivider()
            SettingsRow(
                icon = SfIcons.ErrorOutline,
                title = stringResource(R.string.certificate_update_action),
                onClick = { openReleases(context) },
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
        RowDivider()
        SettingsRow(
            icon = SfIcons.Key,
            title = cert?.id ?: stringResource(R.string.certificate_no_id),
            subtitle = stringResource(R.string.certificate_id),
            trailing = {
                if (cert != null) {
                    IconButton(onClick = {
                        clipboard.setText(AnnotatedString(cert.id))
                        Toast.makeText(context, R.string.certificate_copied, Toast.LENGTH_SHORT).show()
                    }) {
                        Icon(
                            imageVector = SfIcons.ContentCopy,
                            contentDescription = stringResource(R.string.certificate_copy),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            },
        )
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
 * The "update the app" path: once the in-app updater has a build to offer,
 * that release's page is the target; until it does, the releases page is
 * where the newer APK lands.
 */
internal fun openReleases(context: Context) {
    val url = AppUpdateChecker.available.value?.releaseUrl ?: AppUpdateChecker.RELEASES_URL
    runCatching {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}
