package com.jarvis.app.updates

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.IntentCompat
import com.jarvis.app.notifications.NotificationChannels
import java.io.File

/**
 * Jarvis installs its own update through Android's install session (2026-09-29).
 *
 * The OTA used to hand the APK to the system installer's screen (ACTION_VIEW): a dialog every
 * time, and "Brian must open the app and accept it" at the end of every round. A session is the
 * installer API app stores use. Once Jarvis has installed itself this way it is its own
 * installer of record, and Android 12+ lets it update itself with no dialog
 * (USER_ACTION_NOT_REQUIRED, with UPDATE_PACKAGES_WITHOUT_USER_ACTION in the manifest). The
 * first time, Android still asks once. The APK was already checked — size, SHA-256 against the
 * Dell's manifest, and the signer — before it gets here.
 */
object SessionInstaller {
    private const val TAG = "jarvis.update"
    const val ACTION = "com.jarvis.app.action.INSTALL_RESULT"
    const val EXTRA_AUTO = "auto"
    const val EXTRA_VERSION = "version"

    /** Start the install; the outcome arrives at [InstallResultReceiver]. Throws if the session cannot even start. */
    fun install(context: Context, apk: File, auto: Boolean, versionName: String): Int {
        val installer = context.packageManager.packageInstaller
        val params =
            PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(context.packageName)
                setSize(apk.length())
                setInstallReason(PackageManager.INSTALL_REASON_USER)
                if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                session.openWrite("base.apk", 0, apk.length()).use { out ->
                    apk.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                // The system fills the result into this intent: it must be mutable from Android 12.
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                val result =
                    Intent(context, InstallResultReceiver::class.java)
                        .setAction(ACTION)
                        .putExtra(EXTRA_AUTO, auto)
                        .putExtra(EXTRA_VERSION, versionName)
                session.commit(PendingIntent.getBroadcast(context, id, result, flags).intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(id) }
            throw e
        }
        Log.i(TAG, "install session $id committed for $versionName (auto=$auto)")
        return id
    }

    private const val NOTIFY_ID = 0x4A55

    /** An update that needs his one tap (the first self-install, or Android asking): a quiet notification, never a dialog at night. */
    internal fun askToConfirm(context: Context, confirm: Intent, version: String) {
        val open = PendingIntent.getActivity(context, NOTIFY_ID, confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        NotificationChannels.ensure(context)
        val n =
            NotificationCompat.Builder(context, NotificationChannels.QUIET)
                .setSmallIcon(com.jarvis.app.R.drawable.ic_stat_jarvis)
                .setContentTitle("Jarvis $version is ready")
                .setContentText("Tap to install. Android asks this once; after that Jarvis updates itself.")
                .setContentIntent(open)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .build()
        runCatching { NotificationManagerCompat.from(context).notify(NOTIFY_ID, n) }
    }
}

/** Where an install session reports: needs his tap, done, or refused (and why). */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != SessionInstaller.ACTION) return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val auto = intent.getBooleanExtra(SessionInstaller.EXTRA_AUTO, false)
        val version = intent.getStringExtra(SessionInstaller.EXTRA_VERSION).orEmpty()
        val app = context.applicationContext as? com.jarvis.app.JarvisApp
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java) ?: return
                // He tapped Update: the confirmation now. On its own (charging, at night): a notification to tap later.
                if (auto) SessionInstaller.askToConfirm(context, confirm, version)
                else runCatching { context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.onFailure { SessionInstaller.askToConfirm(context, confirm, version) }
            }
            PackageInstaller.STATUS_SUCCESS -> Log.i("jarvis.update", "installed $version")
            else -> {
                val why = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "status $status"
                Log.w("jarvis.update", "install of $version refused: $why")
                app?.container?.updates?.installFailed(why)
            }
        }
    }
}
