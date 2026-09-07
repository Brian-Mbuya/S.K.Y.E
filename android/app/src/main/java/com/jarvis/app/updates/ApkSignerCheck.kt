package com.jarvis.app.updates

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import java.security.MessageDigest

/**
 * Compares the signer of a downloaded APK with the signer of the running app.
 *
 * Android refuses to install an APK over an app signed by a different key, and
 * reports it as "App not installed as package conflicts with an existing
 * package" — which says nothing about the actual cause. Checking first means
 * the app can say what is wrong and what to do about it.
 */
object ApkSignerCheck {

    sealed interface Result {
        /** Signer and package both match; installing will work. */
        data object Match : Result

        /** Something is off. [message] is written for the user, not the log. */
        data class Mismatch(val message: String) : Result

        /** The check itself could not run. Never block an install on this. */
        data class Unknown(val reason: String) : Result
    }

    fun verify(context: Context, apkPath: String): Result {
        val installed =
            runCatching { signersOf(context.packageManager, context.packageName) }
                .getOrElse { return Result.Unknown("could not read this app's signature") }
        val archive =
            runCatching { archiveInfo(context.packageManager, apkPath) }
                .getOrNull() ?: return Result.Unknown("could not read the downloaded APK")
        val downloaded =
            runCatching { signersOf(archive) }
                .getOrElse { return Result.Unknown("the downloaded APK has no readable signature") }

        if (installed.isEmpty() || downloaded.isEmpty()) {
            return Result.Unknown("no signing certificates found")
        }

        val downloadedPackage = archive.packageName
        if (downloadedPackage != context.packageName) {
            return Result.Mismatch(
                "This update is for \"$downloadedPackage\", but you are running " +
                    "\"${context.packageName}\". They are separate apps — install the update " +
                    "from its own copy of Jarvis, or uninstall this one first."
            )
        }

        if (installed.intersect(downloaded).isNotEmpty()) return Result.Match

        return Result.Mismatch(
            "This update is signed with a different key than the copy of Jarvis you have " +
                "installed, so Android will refuse to install it over the top. Uninstall " +
                "Jarvis and install this update fresh — your data is on the server, so only " +
                "the access token needs re-entering.\n\n" +
                "Installed: ${installed.first().short()}\nUpdate: ${downloaded.first().short()}"
        )
    }

    private fun String.short(): String = take(16)

    @Suppress("DEPRECATION")
    private fun archiveInfo(manager: PackageManager, apkPath: String): PackageInfo? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            manager.getPackageArchiveInfo(apkPath, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            manager.getPackageArchiveInfo(apkPath, PackageManager.GET_SIGNATURES)
        }

    @Suppress("DEPRECATION")
    private fun signersOf(manager: PackageManager, packageName: String): Set<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            signersOf(
                manager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            )
        } else {
            signersOf(manager.getPackageInfo(packageName, PackageManager.GET_SIGNATURES))
        }

    /** SHA-256 of each signing certificate, hex, lowercase. */
    @Suppress("DEPRECATION")
    private fun signersOf(info: PackageInfo): Set<String> {
        val certificates =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val signing = info.signingInfo
                when {
                    signing == null -> emptyArray()
                    signing.hasMultipleSigners() -> signing.apkContentsSigners
                    else -> signing.signingCertificateHistory
                }
            } else {
                info.signatures
            }
        return certificates
            .orEmpty()
            .filterNotNull()
            .map { signature ->
                MessageDigest.getInstance("SHA-256").digest(signature.toByteArray()).joinToString(
                    ""
                ) {
                    "%02x".format(it)
                }
            }
            .toSet()
    }
}
