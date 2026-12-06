package com.cleanapk.patcher.pipeline

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

enum class TargetInstallState {
    NotInstalled,
    InstalledSameSignature,
    InstalledDifferentSignature
}

sealed class InstallStatus {
    data object Success : InstallStatus()
    data class SignatureConflict(val packageName: String?, val message: String) : InstallStatus()
    data class Failure(val statusCode: Int, val message: String) : InstallStatus()
}

/**
 * Installs `base.apk` and all signed split APKs in a single atomic `PackageInstaller.Session`.
 */
object SessionInstaller {

    const val ACTION_INSTALL_STATUS = "com.cleanapk.patcher.ACTION_INSTALL_STATUS"

    fun installApkSet(
        context: Context,
        apks: List<File>,
        targetPackageName: String?,
        onStatus: (InstallStatus) -> Unit
    ) {
        val packageInstaller = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        }

        val sessionId = packageInstaller.createSession(params)
        val session = packageInstaller.openSession(sessionId)

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                val status = intent.getIntExtra(
                    PackageInstaller.EXTRA_STATUS,
                    PackageInstaller.STATUS_FAILURE
                )
                val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: ""

                when (status) {
                    PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                        val confirmIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                        } else {
                            @Suppress("DEPRECATION")
                            intent.getParcelableExtra(Intent.EXTRA_INTENT)
                        }
                        confirmIntent?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        if (confirmIntent != null) {
                            ctx.startActivity(confirmIntent)
                        }
                    }

                    PackageInstaller.STATUS_SUCCESS -> {
                        runCatching { ctx.applicationContext.unregisterReceiver(this) }
                        onStatus(InstallStatus.Success)
                    }

                    PackageInstaller.STATUS_FAILURE_CONFLICT -> {
                        runCatching { ctx.applicationContext.unregisterReceiver(this) }
                        onStatus(
                            InstallStatus.SignatureConflict(
                                packageName = targetPackageName,
                                message = message.ifBlank {
                                    "Signature conflict: original app is installed with a different signing key."
                                }
                            )
                        )
                    }

                    else -> {
                        runCatching { ctx.applicationContext.unregisterReceiver(this) }
                        onStatus(
                            InstallStatus.Failure(
                                statusCode = status,
                                message = message.ifBlank { "Installation failed (status=$status)" }
                            )
                        )
                    }
                }
            }
        }

        val appContext = context.applicationContext
        val filter = IntentFilter(ACTION_INSTALL_STATUS)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            appContext.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            appContext.registerReceiver(receiver, filter)
        }

        try {
            for (apk in apks) {
                session.openWrite(apk.name, 0, apk.length()).use { out ->
                    FileInputStream(apk).use { input ->
                        input.copyTo(out)
                    }
                    session.fsync(out)
                }
            }

            val callbackIntent = Intent(ACTION_INSTALL_STATUS).apply {
                setPackage(appContext.packageName)
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0

            val pendingIntent = PendingIntent.getBroadcast(
                appContext,
                sessionId,
                callbackIntent,
                flags
            )
            session.commit(pendingIntent.intentSender)
        } catch (t: Throwable) {
            runCatching { appContext.unregisterReceiver(receiver) }
            session.abandon()
            onStatus(InstallStatus.Failure(-1, t.message ?: "Session commit failed"))
        } finally {
            session.close()
        }
    }

    /**
     * Checks whether [targetPackageName] is currently installed and whether its signing
     * certificate matches CleanApk's persistent keystore.
     */
    fun checkInstallState(context: Context, targetPackageName: String?): TargetInstallState {
        if (targetPackageName.isNullOrBlank()) return TargetInstallState.NotInstalled
        val pm = context.packageManager
        val pkgInfo = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pm.getPackageInfo(
                    targetPackageName,
                    PackageManager.GET_SIGNING_CERTIFICATES
                )
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(targetPackageName, PackageManager.GET_SIGNATURES)
            }
        }.getOrNull() ?: return TargetInstallState.NotInstalled

        val cleanApkDigest = ApkSignerManager.getCleanApkCertSha256(context)
        val md = MessageDigest.getInstance("SHA-256")
        val installedDigests: List<ByteArray> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = pkgInfo.signingInfo
            val certs = signingInfo?.apkContentsSigners ?: signingInfo?.signingCertificateHistory
            certs?.map { md.digest(it.toByteArray()) }.orEmpty()
        } else {
            @Suppress("DEPRECATION")
            pkgInfo.signatures?.map { md.digest(it.toByteArray()) }.orEmpty()
        }

        val matches = installedDigests.any { it.contentEquals(cleanApkDigest) }
        return if (matches) {
            TargetInstallState.InstalledSameSignature
        } else {
            TargetInstallState.InstalledDifferentSignature
        }
    }

    /**
     * Creates an uninstall intent for [packageName] to use with `StartActivityForResult`.
     */
    fun createUninstallIntent(packageName: String): Intent {
        return Intent(Intent.ACTION_DELETE, Uri.parse("package:$packageName"))
    }

    /**
     * Launches Android's system uninstall dialog for [packageName] to resolve signature conflicts.
     */
    fun launchUninstall(context: Context, packageName: String) {
        val intent = createUninstallIntent(packageName).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
