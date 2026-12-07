package com.music.bitchord.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.sharedui.resources.*
import org.jetbrains.compose.resources.Font

/**
 * A font file the user added, copied into the app's own storage.
 *
 * [path] is where the copy lives, not where it was picked from: a picked
 * document's permission is granted to this app and can be taken back, and a
 * font the lyrics need has to outlive that.
 */
data class UploadedFont(val id: String, val label: String, val path: String)

/** The ids the font settings hold. */
object PlayerFontId {
    /** Whatever the app itself is set in — nothing is overridden. */
    const val THEME = "theme"

    /** The Thai face bundled with the app, with a real cut at every weight. */
    const val NOTO_SANS_THAI = "noto-sans-thai"

    /** An [UploadedFont]'s id, as the setting stores it. */
    fun uploaded(id: String): String = "upload:$id"

    fun uploadedId(setting: String): String? =
        setting.removePrefix("upload:").takeIf { it != setting }
}

/**
 * The two families the player draws with, kept apart by script rather than by
 * [androidx.compose.ui.text.TextStyle]: a Thai title with an English feature in
 * it is set in each face where it belongs, which one family per line cannot do.
 *
 * Null means "leave the app's own typeface alone" — the default for Latin, and
 * the honest fallback for a font that has been uninstalled since it was picked.
 */
internal data class PlayerTextFonts(
    val thai: FontFamily? = null,
    val latin: FontFamily? = null,
)

/**
 * Reads the picked families once per screen. Read through [LocalPlayerTextFonts]
 * rather than called per line: a panel of sixty rows would otherwise hold sixty
 * collectors on three settings.
 */
@Composable
internal fun rememberPlayerTextFonts(): PlayerTextFonts {
    val thaiId by PlayerSettings.thaiFont.collectAsStateWithLifecycle()
    val latinId by PlayerSettings.latinFont.collectAsStateWithLifecycle()
    val uploaded by PlayerSettings.uploadedFonts.collectAsStateWithLifecycle()
    val bundledThai = rememberBundledThaiFont()
    val thai = remember(thaiId, uploaded, bundledThai) {
        when (thaiId) {
            PlayerFontId.NOTO_SANS_THAI -> bundledThai
            PlayerFontId.THEME -> null
            else -> uploadedFamily(uploaded, thaiId)
        }
    }
    val latin = remember(latinId, uploaded) { uploadedFamily(uploaded, latinId) }
    return remember(thai, latin) { PlayerTextFonts(thai, latin) }
}

internal val LocalPlayerTextFonts = staticCompositionLocalOf { PlayerTextFonts() }

/**
 * The bundled Thai family. Four real cuts, so a lyric set at SemiBold is drawn
 * as SemiBold rather than the system Thai face pretending to be one — which is
 * what made Thai lyrics read heavy and uneven next to the Latin beside them.
 */
@Composable
private fun rememberBundledThaiFont(): FontFamily {
    val regular = Font(Res.font.noto_sans_thai_regular, FontWeight.Normal)
    val medium = Font(Res.font.noto_sans_thai_medium, FontWeight.Medium)
    val semiBold = Font(Res.font.noto_sans_thai_semibold, FontWeight.SemiBold)
    val bold = Font(Res.font.noto_sans_thai_bold, FontWeight.Bold)
    return remember(regular, medium, semiBold, bold) {
        FontFamily(regular, medium, semiBold, bold)
    }
}

private fun uploadedFamily(uploaded: List<UploadedFont>, setting: String): FontFamily? {
    val id = PlayerFontId.uploadedId(setting) ?: return null
    val font = uploaded.firstOrNull { it.id == id } ?: return null
    return runCatching { PlayerPlatform.host.fontFamilyFromFile(font.path) }.getOrNull()
}

/** A stretch of [text] set in one of the two families. */
internal data class ScriptRun(val start: Int, val end: Int, val thai: Boolean)

private const val THAI_BLOCK_FIRST = 0x0E00
private const val THAI_BLOCK_LAST = 0x0E7F

/**
 * Splits [text] into Thai and non-Thai stretches, in order and without gaps.
 *
 * Thai combining marks live in the same block as the letters, so a base and its
 * vowel tone stay in one run — splitting them would hand half a syllable to a
 * face that cannot shape it.
 */
internal fun scriptRuns(text: String): List<ScriptRun> {
    if (text.isEmpty()) return emptyList()
    val runs = ArrayList<ScriptRun>(4)
    var start = 0
    var thai = text.codePointAt(0) in THAI_BLOCK_FIRST..THAI_BLOCK_LAST
    var index = 0
    while (index < text.length) {
        val code = text.codePointAt(index)
        val isThai = code in THAI_BLOCK_FIRST..THAI_BLOCK_LAST
        if (isThai != thai) {
            runs += ScriptRun(start, index, thai)
            start = index
            thai = isThai
        }
        index += Character.charCount(code)
    }
    runs += ScriptRun(start, text.length, thai)
    return runs
}

/**
 * [text] with each script's family applied, so a line of Thai with an English
 * hook in it is drawn in both faces instead of one compromise.
 *
 * A family that is null is left as a span the base style already covers.
 */
internal fun PlayerTextFonts.annotate(text: String): AnnotatedString {
    if (text.isEmpty() || (thai == null && latin == null)) return AnnotatedString(text)
    val runs = scriptRuns(text)
    return buildAnnotatedString {
        append(text)
        for (run in runs) {
            val family = if (run.thai) thai else latin
            if (family != null) addStyle(SpanStyle(fontFamily = family), run.start, run.end)
        }
    }
}
