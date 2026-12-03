package com.jarvis.app

import android.content.Context

/**
 * The installed version, read from the package (2026-12-03). BuildConfig's constants are inlined where they are used, and a
 * local incremental build kept old copies: his phone ran 0.2.local.795 while Skye said "0.1.0", sent version_code=1 to the
 * Dell's update check (which then offered 693 as an update) and ran its once-per-build work once ever.
 */
object AppVersion {
    @Volatile private var cached: Pair<Long, String>? = null

    private fun read(context: Context): Pair<Long, String> =
        cached ?: runCatching {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(info) to (info.versionName ?: BuildConfig.VERSION_NAME)
        }.getOrDefault(BuildConfig.VERSION_CODE.toLong() to BuildConfig.VERSION_NAME).also { cached = it }

    fun code(context: Context): Int = read(context).first.toInt()

    fun name(context: Context): String = read(context).second
}
