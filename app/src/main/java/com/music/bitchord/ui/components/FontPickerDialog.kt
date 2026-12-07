package com.music.bitchord.ui.components

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.ui.player.PlayerFontId
import com.music.bitchord.ui.player.UploadedFont
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.materials.ExperimentalHazeMaterialsApi
import dev.chrisbanes.haze.materials.HazeMaterials

/** How much of the screen the list may take before it scrolls inside the card. */
private val LIST_MAX_HEIGHT = 340.dp

/**
 * Which face [script]'s text in the player and lyrics is set in.
 *
 * The same frosted alert as [TranslationLanguageDialog], with an add row where
 * that one has a filter: the list is short (the theme's own face, the bundled
 * Thai face, every file the user has added), so what it needs is a way in, not
 * a way down. Picking a row applies it and closes; adding a row copies the
 * picked file into the app's own storage first and then selects it, so a font
 * survives the source app's permission being taken back.
 */
@OptIn(ExperimentalHazeMaterialsApi::class)
@Composable
fun FontPickerDialog(
    hazeState: HazeState,
    /** Which setting this dialog edits; see [PlayerFontId]. */
    thai: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val reduceDynamicBlur by AppSettings.reduceDynamicBlur.collectAsStateWithLifecycle()
    val thaiFont by AppSettings.thaiFont.collectAsStateWithLifecycle()
    val latinFont by AppSettings.latinFont.collectAsStateWithLifecycle()
    val uploaded by AppSettings.uploadedFonts.collectAsStateWithLifecycle()
    val selected = if (thai) thaiFont else latinFont
    val shape = RoundedCornerShape(ALERT_CORNER)
    // Same entrance as the alerts: the dim comes up and the card settles a hair
    // out of it, read in the draw phase so it costs no recomposition.
    val entrance = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        entrance.animateTo(1f, spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow))
    }

    // Copy first, then select: the document URI is only readable while the
    // picker's grant stands, and a font the lyrics draw with has to outlive it.
    var pendingCopy by remember { mutableStateOf<((Uri?) -> Unit)?>(null) }
    val copyLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        pendingCopy?.invoke(uri)
        pendingCopy = null
    }

    val context = androidx.compose.ui.platform.LocalContext.current

    fun addFont() {
        pendingCopy = { uri ->
            if (uri != null) {
                val font = runCatching { copyFontIntoAppStorage(context, uri) }.getOrNull()
                if (font != null) {
                    if (thai) {
                        AppSettings.addUploadedFont(font)
                        AppSettings.setThaiFont(PlayerFontId.uploaded(font.id))
                    } else {
                        AppSettings.addUploadedFont(font)
                        AppSettings.setLatinFont(PlayerFontId.uploaded(font.id))
                    }
                }
            }
        }
        copyLauncher.launch(arrayOf("font/*", "application/x-font-ttf", "application/octet-stream"))
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .drawBehind {
                drawRect(SCRIM_COLOR.copy(alpha = SCRIM_COLOR.alpha * entrance.value))
            }
            .clickable(
                indication = null,
                interactionSource = remember { MutableInteractionSource() },
                onClick = onDismiss,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .width(ALERT_WIDTH)
                .graphicsLayer {
                    val arrived = entrance.value
                    alpha = arrived
                    val settle = 0.92f + 0.08f * arrived
                    scaleX = settle
                    scaleY = settle
                    translationY = (1f - arrived) * 10.dp.toPx()
                    transformOrigin = TransformOrigin(0.5f, 0.5f)
                }
                .clip(shape)
                .then(
                    if (reduceDynamicBlur) {
                        Modifier.background(MaterialTheme.colorScheme.surface)
                    } else {
                        Modifier.optimizedHazeEffect(
                            state = hazeState,
                            style = HazeMaterials.regular(MaterialTheme.colorScheme.surface),
                        )
                    },
                )
                .clickable(
                    indication = null,
                    interactionSource = remember { MutableInteractionSource() },
                    onClick = {},
                ),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 19.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = stringResource(
                        if (thai) R.string.font_thai_title else R.string.font_latin_title,
                    ),
                    style = MaterialTheme.typography.bodyLarge.copy(
                        fontSize = 17.sp,
                        fontWeight = FontWeight.W600,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                )
            }

            AlertRule()

            LazyColumn(modifier = Modifier.heightIn(max = LIST_MAX_HEIGHT)) {
                item {
                    FontChoiceRow(
                        label = stringResource(R.string.font_app_default),
                        detail = stringResource(R.string.font_app_default_detail),
                        selected = selected == PlayerFontId.THEME,
                        onClick = {
                            if (thai) AppSettings.setThaiFont(PlayerFontId.THEME)
                            else AppSettings.setLatinFont(PlayerFontId.THEME)
                            onDismiss()
                        },
                    )
                }
                if (thai) {
                    item {
                        FontChoiceRow(
                            label = stringResource(R.string.font_thai_bundled),
                            detail = stringResource(R.string.font_thai_bundled_detail),
                            selected = selected == PlayerFontId.NOTO_SANS_THAI,
                            onClick = {
                                AppSettings.setThaiFont(PlayerFontId.NOTO_SANS_THAI)
                                onDismiss()
                            },
                        )
                    }
                }
                items(uploaded, key = { it.id }) { font ->
                    val setting = PlayerFontId.uploaded(font.id)
                    FontChoiceRow(
                        label = font.label,
                        detail = stringResource(R.string.font_uploaded_detail),
                        selected = selected == setting,
                        onClick = {
                            if (thai) AppSettings.setThaiFont(setting)
                            else AppSettings.setLatinFont(setting)
                            onDismiss()
                        },
                        onRemove = { AppSettings.removeUploadedFont(font.id) },
                    )
                }
                item {
                    FontChoiceRow(
                        label = stringResource(R.string.font_add),
                        detail = stringResource(R.string.font_add_detail),
                        selected = false,
                        onClick = ::addFont,
                    )
                }
            }

            // Pinned under the list rather than scrolling away with it.
            AlertRule()
            AlertAction(
                label = stringResource(R.string.done),
                emphasised = true,
                onClick = onDismiss,
            )
        }
    }
}

/**
 * [context]'s own font folder, created on first use. Files are copied under a
 * name of their id rather than their original name, so two picks of "Font.ttf"
 * from different folders cannot overwrite one another.
 */
private fun fontDir(context: android.content.Context): java.io.File =
    java.io.File(context.filesDir, "fonts").apply { mkdirs() }

private fun copyFontIntoAppStorage(
    context: android.content.Context,
    uri: Uri,
): UploadedFont? {
    val resolver = context.contentResolver
    val label = runCatching {
        resolver.query(uri, null, null, null, null)?.use { cursor ->
            val column = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (column >= 0 && cursor.moveToFirst()) cursor.getString(column) else null
        }
    }.getOrNull()?.removeSuffix(".ttf")?.removeSuffix(".otf") ?: "Font"
    val id = java.util.UUID.randomUUID().toString()
    val target = java.io.File(fontDir(context), "$id.ttf")
    resolver.openInputStream(uri)?.use { input ->
        target.outputStream().use { output -> input.copyTo(output) }
    } ?: runCatching { target.delete() }
    if (!target.isFile || target.length() == 0L) {
        target.delete()
        return null
    }
    return UploadedFont(id = id, label = label, path = target.absolutePath)
}

/** Label over detail, checkmark on the right, delete when there is a file behind it. */
@Composable
private fun FontChoiceRow(
    label: String,
    detail: String,
    selected: Boolean,
    onClick: () -> Unit,
    onRemove: (() -> Unit)? = null,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ACTION_HEIGHT)
            .background(
                if (pressed) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.09f) else Color.Transparent,
            )
            .clickable(
                indication = null,
                interactionSource = interactionSource,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = detail,
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp, lineHeight = 15.sp),
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(10.dp))
        if (onRemove != null) {
            Text(
                text = stringResource(R.string.font_remove),
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.clickable(onClick = onRemove),
            )
        }
        if (selected) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(19.dp),
            )
        }
    }
}
