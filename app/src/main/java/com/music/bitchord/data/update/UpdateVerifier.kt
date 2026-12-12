package com.music.bitchord.data.update

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.io.File
import java.security.MessageDigest

/**
 * Whether a finished download really is the announced update for this app.
 *
 * A download can be complete and still not installable: a short body, a proxy's
 * HTML error page, another package, or an APK signed with someone else's key
 * (which the system rejects after the user has confirmed). Each of those is
 * caught here, before the installer is opened, so the only thing the user is
 * ever asked to install is this app's own next build.
 */
internal object UpdateVerifier {

    sealed interface Result {
        data object Ok : Result
        data class Bad(val reason: String) : Result
    }

    /** Below this an "APK" is an error page, not a build. */
    private const val MIN_APK_BYTES = 512 * 1024L

    fun verify(context: Context, file: File, release: UpdateRelease): Result {
        if (!file.isFile) return Result.Bad("missing")
        if (file.length() < MIN_APK_BYTES) return Result.Bad("short")

        val archive = archiveInfo(context, file) ?: return Result.Bad("unreadable")
        if (archive.packageName != context.packageName) return Result.Bad("package")

        val installed = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0)
        }.getOrNull() ?: return Result.Bad("installed")

        // A build that is not ahead of the one running installs as a no-op (or
        // a downgrade failure), so it is not the update the document announced.
        if (versionCode(archive) <= versionCode(installed)) return Result.Bad("version")
        if (com.music.bitchord.data.AppUpdateChecker.isNewer(release.version, archive.versionName.orEmpty())) {
            return Result.Bad("stale")
        }
        if (!sameSigner(context, file, archive)) return Result.Bad("signature")
        return Result.Ok
    }

    private fun versionCode(info: android.content.pm.PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }

    private fun archiveInfo(context: Context, file: File): android.content.pm.PackageInfo? {
        val flags = signFlag()
        val info = runCatching {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageArchiveInfo(file.absolutePath, flags)
        }.getOrNull() ?: return null
        info.applicationInfo?.sourceDir = file.absolutePath
        return info
    }

    private fun signFlag(): Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        PackageManager.GET_SIGNING_CERTIFICATES
    } else {
        @Suppress("DEPRECATION")
        PackageManager.GET_SIGNATURES
    }

    private fun sameSigner(
        context: Context,
        file: File,
        archive: android.content.pm.PackageInfo,
    ): Boolean {
        val installed = runCatching {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, signFlag())
        }.getOrNull() ?: return false
        val incoming = digests(archive)
        val current = digests(installed)
        return incoming.isNotEmpty() && incoming == current
    }

    private fun digests(info: android.content.pm.PackageInfo): Set<String> {
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signing = info.signingInfo ?: return emptySet()
            if (signing.hasMultipleSigners()) {
                signing.apkContentsSigners
            } else {
                signing.signingCertificateHistory
            }
        } else {
            @Suppress("DEPRECATION")
            info.signatures
        } ?: return emptySet()
        return signatures.mapNotNull { signature ->
            runCatching {
                MessageDigest.getInstance("SHA-256")
                    .digest(signature.toByteArray())
                    .joinToString("") { "%02x".format(it) }
            }.getOrNull()
        }.toSet()
    }
}
