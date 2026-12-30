package ru.boboba.ryad

import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.format.Formatter
import android.widget.CheckBox
import java.io.File
import java.io.IOException
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.concurrent.Executors

/** Only the opt-in, last check time and a version hint persist. Never trust a cached URL or APK. */
internal class Updates(private val activity: MainActivity) {
    private val feed = UpdateFeed(BuildConfig.UPDATE_REPO, BuildConfig.VERSION_CODE)
    private val prefs = activity.getSharedPreferences("updates", 0)
    private val worker = Executors.newSingleThreadExecutor()
    private var dialog: AlertDialog? = null
    private var checking = false
    private var downloading = false
    private var interactive = false
    private var request = 0
    private var task: java.util.concurrent.Future<*>? = null
    private var resumed = false
    private var pendingInstall = false
    private var waitingForPermission = false
    private var release: Release? = null
    // A restart between the daily check and the next visit must not hide an update.
    private var newerKnown = BuildConfig.UPDATE_REPO.isNotEmpty() &&
        prefs.getInt("available", 0) > BuildConfig.VERSION_CODE
    val available get() = newerKnown

    fun onResume() {
        resumed = true
        if (waitingForPermission) {
            waitingForPermission = false
            if (activity.packageManager.canRequestPackageInstalls()) pendingInstall = true
            else failed(R.string.update_install_failed)
        }
        if (pendingInstall) install()
    }

    fun onPause() { resumed = false }

    fun close() {
        worker.shutdownNow()
        dialog?.dismiss()
    }

    fun onMenu() {
        if (BuildConfig.UPDATE_REPO.isEmpty() || !prefs.getBoolean("auto", false) || checking || downloading) return
        val elapsed = System.currentTimeMillis() - prefs.getLong("last", 0L)
        if (elapsed !in 0L until 86_400_000L) checkLatest(false)
    }

    private fun prompt() = AlertDialog.Builder(activity, activity.dialogTheme())
        .setTitle(activity.getString(R.string.update_title, BuildConfig.VERSION_NAME))
        .setNegativeButton(android.R.string.cancel, null)

    private fun display(builder: AlertDialog.Builder) {
        if (activity.isDestroyed || activity.isFinishing) return
        dialog?.dismiss()
        dialog = builder.show()
    }

    fun show() {
        if (BuildConfig.UPDATE_REPO.isEmpty()) {
            display(prompt().setMessage(R.string.update_disabled))
            return
        }
        if (checking || downloading) return progress()
        val builder = prompt()
        val auto = CheckBox(builder.context).apply {
            setText(R.string.update_auto)
            isChecked = prefs.getBoolean("auto", false)
            setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean("auto", on).apply() }
        }
        builder.setView(auto)
        val latest = release
        if (latest == null) {
            builder.setPositiveButton(R.string.update_check) { _, _ -> checkLatest(true) }
            if (newerKnown) builder.setMessage(R.string.update_hint)
        } else offer(builder, latest)
        display(builder)
    }

    private fun offer(builder: AlertDialog.Builder, latest: Release) {
        val size = Formatter.formatShortFileSize(activity, latest.size.toLong())
        builder.setMessage(activity.getString(R.string.update_found, latest.version, size))
            .setPositiveButton(R.string.update_download) { _, _ -> download(latest) }
            .setNeutralButton(R.string.update_check) { _, _ -> checkLatest(true) }
    }

    private fun progress() {
        interactive = true
        val message = if (downloading) activity.getString(R.string.update_downloading, release!!.version)
            else activity.getString(R.string.update_checking)
        display(prompt().setMessage(message).setNegativeButton(android.R.string.cancel) { _, _ -> cancel() }
            .setOnCancelListener { cancel() })
    }

    private fun cancel() {
        request++
        task?.cancel(true)
        interactive = false
        downloading = false
        checking = false
    }

    private fun checkLatest(manual: Boolean) {
        checking = true
        interactive = manual
        if (manual) progress()
        prefs.edit().putLong("last", System.currentTimeMillis()).apply()
        val id = ++request
        task = worker.submit {
            val result = runCatching { feed.latest() }
            activity.runOnUiThread {
                if (worker.isShutdown || id != request) return@runOnUiThread
                checking = false
                if (result.isSuccess) {
                    release = result.getOrNull()
                    newerKnown = release != null
                    prefs.edit().putInt("available", release?.code ?: 0).apply()
                    activity.refreshBoard()
                }
                if (!interactive || !resumed) {
                    if (interactive) dialog?.dismiss()
                    return@runOnUiThread
                }
                val error = result.exceptionOrNull()
                if (error != null) failed(message(error))
                else if (available) show()
                else display(prompt().setMessage(R.string.update_latest))
            }
        }
    }

    private fun download(latest: Release) {
        downloading = true
        progress()
        val id = ++request
        task = worker.submit {
            val result = runCatching {
                val file = File.createTempFile("update-", ".apk", activity.cacheDir)
                try {
                    val digest = MessageDigest.getInstance("SHA-256")
                    val count = DigestOutputStream(file.outputStream(), digest).use {
                        UpdateFeed.download(latest.url, latest.size, it)
                    }
                    UpdateFeed.verify(latest, count, digest)
                    verifyApk(file, latest)
                    if (Thread.currentThread().isInterrupted || worker.isShutdown) return@submit
                    check(file.renameTo(File(activity.cacheDir, "ryad.apk")))
                } finally {
                    file.delete()
                }
            }
            activity.runOnUiThread {
                if (worker.isShutdown || id != request) return@runOnUiThread
                downloading = false
                dialog?.dismiss()
                val error = result.exceptionOrNull()
                if (error != null) {
                    if (resumed) failed(message(error))
                } else if (resumed) install() else pendingInstall = true
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun verifyApk(file: File, latest: Release) {
        val pm = activity.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES
            else PackageManager.GET_SIGNATURES
        val current = pm.getPackageInfo(activity.packageName, flags)
        val apk = requireNotNull(pm.getPackageArchiveInfo(file.path, flags))
        val code = if (Build.VERSION.SDK_INT >= 28) apk.longVersionCode else apk.versionCode.toLong()
        require(apk.packageName == activity.packageName && apk.versionName == latest.version && code == latest.code.toLong())
        fun signers(info: PackageInfo) = if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners
            else info.signatures
        val trusted = requireNotNull(signers(current)).toSet()
        require(trusted.isNotEmpty() && signers(apk)?.toSet() == trusted)
    }

    private fun install() {
        pendingInstall = false
        if (!activity.packageManager.canRequestPackageInstalls()) {
            display(prompt().setMessage(R.string.update_permission).setPositiveButton(R.string.update_settings) { _, _ ->
                waitingForPermission = true
                launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}")))
            })
            return
        }
        launch(Intent(Intent.ACTION_VIEW).setDataAndType(UpdateProvider.uri, UpdateProvider.MIME)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }

    private fun launch(intent: Intent) {
        try {
            activity.startActivity(intent)
        } catch (_: RuntimeException) {
            waitingForPermission = false
            failed(R.string.update_install_failed)
        }
    }

    private fun message(error: Throwable) = if (error is IOException) R.string.update_failed else R.string.update_invalid

    private fun failed(message: Int) {
        display(prompt().setMessage(message).setPositiveButton(R.string.update_releases) { _, _ ->
            runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(feed.releases))) }
        })
    }
}
