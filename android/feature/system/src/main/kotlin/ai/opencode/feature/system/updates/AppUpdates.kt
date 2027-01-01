package ai.opencode.feature.system.updates

import ai.opencode.core.dependencies.AppContext
import ai.opencode.core.dependencies.DependencyKey
import ai.opencode.core.dependencies.dependency
import ai.opencode.core.log.AppLog
import ai.opencode.feature.system.R
import ai.opencode.feature.system.notifications.SystemNotificationChannels
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.FileProvider
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit

/** The `glyph-update.json` asset published with every Glyph lights release. */
@Serializable
data class UpdateManifest(
    val versionCode: Long,
    val versionName: String,
    val apkUrl: String,
    val sha256: String,
    val commit: String = "",
    val publishedAt: String = "",
)

/** Why an update action didn't finish. UI maps these to its own text. */
enum class UpdateFailure { CheckFailed, DownloadFailed, ChecksumMismatch, InstallFailed }

sealed interface UpdateCheck {
    data class Available(val manifest: UpdateManifest) : UpdateCheck
    data object UpToDate : UpdateCheck
    data class Failed(val failure: UpdateFailure) : UpdateCheck
}

sealed interface UpdateDownload {
    data class Ready(val path: String) : UpdateDownload
    data class Failed(val failure: UpdateFailure) : UpdateDownload
}

/** Settings' handle on the fork's GitHub Releases updater. */
class UpdateClient(
    val check: suspend () -> UpdateCheck,
    val download: suspend (UpdateManifest, suspend (Int) -> Unit) -> UpdateDownload,
    val canInstall: () -> Boolean,
    val openInstallPermission: () -> Unit,
    val install: (String) -> Boolean,
) {
    companion object Key : DependencyKey<UpdateClient> {
        override val liveValue: UpdateClient by lazy {
            UpdateClient(
                check = { AppUpdates.check(dependency(AppContext)) },
                download = { manifest, onProgress -> AppUpdates.download(dependency(AppContext), manifest, onProgress) },
                canInstall = { AppUpdates.canInstall(dependency(AppContext)) },
                openInstallPermission = { AppUpdates.openInstallPermission(dependency(AppContext)) },
                install = { path -> AppUpdates.install(dependency(AppContext), path) },
            )
        }
        override val testValue = UpdateClient(
            check = { UpdateCheck.UpToDate },
            download = { _, _ -> UpdateDownload.Failed(UpdateFailure.DownloadFailed) },
            canInstall = { false },
            openInstallPermission = {},
            install = { false },
        )
    }
}

/** Checks GitHub Releases, downloads and verifies the next APK, and hands it to Android's installer. */
internal object AppUpdates {
    // Fork-only: `releases/latest` skips prereleases, so only a release marked stable reaches phones.
    private const val MANIFEST_URL = "https://github.com/kudryashalex367-create/opencode-mobile/releases/latest/download/glyph-update.json"
    private const val UPDATE_DIRECTORY = "updates"
    private const val UPDATE_FILE = "opencode-glyph.apk"
    private const val UPDATE_NOTIFICATION_ID = 4300
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 15_000
    private const val BUFFER_SIZE = 64 * 1024
    private const val MANIFEST_MAX_BYTES = 64 * 1024
    private val json = Json { ignoreUnknownKeys = true }
    private val hex = Regex("^[0-9a-fA-F]{64}$")

    suspend fun check(context: Context): UpdateCheck = withContext(Dispatchers.IO) {
        try {
            val manifest = fetchManifest() ?: return@withContext UpdateCheck.Failed(UpdateFailure.CheckFailed)
            val current = currentVersionCode(context)
            val result = if (manifest.versionCode > current) UpdateCheck.Available(manifest) else UpdateCheck.UpToDate
            AppLog.app.info { "Update check versionCode=${manifest.versionCode} current=$current available=${result is UpdateCheck.Available}" }
            result
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            AppLog.app.info { "Update check failed: ${error.javaClass.simpleName}" }
            UpdateCheck.Failed(UpdateFailure.CheckFailed)
        }
    }

    suspend fun download(
        context: Context,
        manifest: UpdateManifest,
        onProgress: suspend (Int) -> Unit,
    ): UpdateDownload = withContext(Dispatchers.IO) {
        val directory = File(context.cacheDir, UPDATE_DIRECTORY).apply { mkdirs() }
        val part = File(directory, "$UPDATE_FILE.part")
        val target = File(directory, UPDATE_FILE)
        try {
            val connection = open(manifest.apkUrl)
            val total = connection.contentLengthLong
            val digest = MessageDigest.getInstance("SHA-256")
            var lastPercent = -1
            connection.inputStream.use { input ->
                part.outputStream().buffered().use { output ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    var readTotal = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        digest.update(buffer, 0, count)
                        readTotal += count
                        if (total > 0) {
                            val percent = ((readTotal * 100) / total).toInt().coerceIn(0, 100)
                            if (percent != lastPercent) {
                                lastPercent = percent
                                onProgress(percent)
                            }
                        }
                    }
                }
            }
            val actual = digest.digest().joinToString("") { String.format(Locale.ROOT, "%02x", it) }
            if (!actual.equals(manifest.sha256, ignoreCase = true)) {
                part.delete()
                AppLog.app.info { "Update download checksum mismatch" }
                return@withContext UpdateDownload.Failed(UpdateFailure.ChecksumMismatch)
            }
            if (target.exists()) target.delete()
            if (!part.renameTo(target)) {
                part.delete()
                return@withContext UpdateDownload.Failed(UpdateFailure.DownloadFailed)
            }
            onProgress(100)
            AppLog.app.info { "Update download ready bytes=${target.length()}" }
            UpdateDownload.Ready(target.absolutePath)
        } catch (cancellation: CancellationException) {
            part.delete()
            throw cancellation
        } catch (error: Exception) {
            part.delete()
            AppLog.app.info { "Update download failed: ${error.javaClass.simpleName}" }
            UpdateDownload.Failed(UpdateFailure.DownloadFailed)
        }
    }

    fun canInstall(context: Context): Boolean = context.packageManager.canRequestPackageInstalls()

    fun openInstallPermission(context: Context) {
        val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
            .onFailure { AppLog.app.info { "Update install settings not opened: ${it.javaClass.simpleName}" } }
    }

    fun install(context: Context, path: String): Boolean = runCatching {
        val file = File(path)
        if (!file.exists()) return false
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        true
    }.getOrElse {
        AppLog.app.info { "Update install not started: ${it.javaClass.simpleName}" }
        false
    }

    @SuppressLint("MissingPermission") // Checked via areNotificationsEnabled.
    fun notifyAvailable(context: Context, manifest: UpdateManifest) {
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return
        SystemNotificationChannels.ensure(context)
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return
        val pending = PendingIntent.getActivity(
            context,
            UPDATE_NOTIFICATION_ID,
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, SystemNotificationChannels.APP_UPDATES)
            .setSmallIcon(R.drawable.ic_opencode_mark)
            .setContentTitle(context.getString(R.string.system_update_notification_title))
            .setContentText(context.getString(R.string.system_update_notification_text, manifest.versionName))
            .setContentIntent(pending)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .build()
        runCatching { manager.notify(UPDATE_NOTIFICATION_ID, notification) }
    }

    fun clearAvailableNotification(context: Context) {
        NotificationManagerCompat.from(context).cancel(UPDATE_NOTIFICATION_ID)
    }

    private fun currentVersionCode(context: Context): Long =
        context.packageManager.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0)).longVersionCode

    private fun fetchManifest(): UpdateManifest? {
        val connection = open(MANIFEST_URL)
        val text = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        if (text.length > MANIFEST_MAX_BYTES) return null
        val manifest = runCatching { json.decodeFromString<UpdateManifest>(text) }.getOrNull() ?: return null
        if (manifest.versionCode <= 0) return null
        if (!hex.matches(manifest.sha256)) return null
        if (!manifest.apkUrl.startsWith("https://github.com/")) return null
        return manifest
    }

    private fun open(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "OpenCode-Glyph-Android")
            if (responseCode !in 200..299) {
                disconnect()
                error("HTTP $responseCode")
            }
        }
}

/** Checks on app launch and once a week with the phone's network; reports only a newer stable release. */
object UpdateScheduler {
    private const val PERIODIC = "app-update-check"
    private const val NOW = "app-update-check-now"

    fun schedule(context: Context) {
        val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        val periodic = PeriodicWorkRequestBuilder<UpdateCheckWorker>(7, TimeUnit.DAYS)
            .setConstraints(constraints)
            .build()
        val manager = WorkManager.getInstance(context)
        manager.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, periodic)
        val now = OneTimeWorkRequestBuilder<UpdateCheckWorker>()
            .setConstraints(constraints)
            .build()
        manager.enqueueUniqueWork(NOW, ExistingWorkPolicy.KEEP, now)
    }
}

class UpdateCheckWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        when (val result = AppUpdates.check(applicationContext)) {
            is UpdateCheck.Available -> AppUpdates.notifyAvailable(applicationContext, result.manifest)
            UpdateCheck.UpToDate -> AppUpdates.clearAvailableNotification(applicationContext)
            is UpdateCheck.Failed -> Unit
        }
        return Result.success()
    }
}

class UpdateFileProvider : FileProvider()
