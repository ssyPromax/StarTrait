package com.starlens.ar.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.coroutineContext

/**
 * Metadata for a published GitHub Release of StarTrait.
 */
data class ReleaseUpdateInfo(
    val tagName: String,
    val versionDisplay: String,
    val title: String,
    val releaseNotes: String,
    val htmlUrl: String,
    val apkDownloadUrl: String?,
    val apkFileName: String,
    val apkSizeBytes: Long
)

sealed class UpdateCheckOutcome {
    data class UpdateAvailable(val currentVersion: String, val release: ReleaseUpdateInfo) : UpdateCheckOutcome()
    data class UpToDate(val currentVersion: String) : UpdateCheckOutcome()
    data class Error(val message: String) : UpdateCheckOutcome()
}

/**
 * Checks `ssyPromax/StarTrait` GitHub Releases for newer versions, streams APK updates with progress,
 * and launches the Android system package installer via FileProvider.
 */
object GitHubAutoUpdater {

    const val GITHUB_OWNER = "ssyPromax"
    const val GITHUB_REPO = "StarTrait"
    private const val LATEST_RELEASE_API = "https://api.github.com/repos/$GITHUB_OWNER/$GITHUB_REPO/releases/latest"
    const val RELEASES_PAGE_URL = "https://github.com/$GITHUB_OWNER/$GITHUB_REPO/releases"

    fun getCurrentVersionName(context: Context): String {
        return runCatching {
            val pInfo = context.packageManager.getPackageInfo(context.packageName, 0)
            pInfo.versionName ?: "1.0.0"
        }.getOrDefault("1.0.0")
    }

    /**
     * Semantic version comparison: returns true if [remoteTag] (e.g. "v1.2.0") is strictly newer than [localVersion] (e.g. "1.1.1").
     */
    fun isRemoteNewer(localVersion: String, remoteTag: String): Boolean {
        val localParts = extractVersionNumbers(localVersion)
        val remoteParts = extractVersionNumbers(remoteTag)
        if (remoteParts.isEmpty()) return false
        val maxLen = maxOf(localParts.size, remoteParts.size)
        for (i in 0 until maxLen) {
            val l = localParts.getOrElse(i) { 0 }
            val r = remoteParts.getOrElse(i) { 0 }
            if (r > l) return true
            if (r < l) return false
        }
        return false
    }

    internal fun extractVersionNumbers(ver: String): List<Int> {
        return Regex("\\d+").findAll(ver)
            .mapNotNull { it.value.toIntOrNull() }
            .toList()
    }

    /**
     * Queries GitHub Releases `/releases/latest` and checks if a newer APK version is published.
     */
    suspend fun checkForUpdate(context: Context): UpdateCheckOutcome = withContext(Dispatchers.IO) {
        val currentVer = getCurrentVersionName(context)
        try {
            val conn = (URL(LATEST_RELEASE_API).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10_000
                readTimeout = 12_000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "StarTrait-Android/$currentVer")
            }

            val code = conn.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                return@withContext UpdateCheckOutcome.Error("GitHub 接口返回状态码 $code")
            }

            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val json = JSONObject(body)

            val tagName = json.optString("tag_name", "").trim()
            if (tagName.isEmpty()) {
                return@withContext UpdateCheckOutcome.UpToDate(currentVer)
            }

            if (!isRemoteNewer(currentVer, tagName)) {
                return@withContext UpdateCheckOutcome.UpToDate(currentVer)
            }

            val title = json.optString("name", tagName).ifBlank { tagName }
            val notes = json.optString("body", "包含功能优化与问题修复。").ifBlank { "包含功能优化与问题修复。" }
            val htmlUrl = json.optString("html_url", RELEASES_PAGE_URL)

            var apkUrl: String? = null
            var apkName = "StarTrait-$tagName.apk"
            var apkSize = 0L

            val assets = json.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    val name = asset.optString("name", "")
                    if (name.endsWith(".apk", ignoreCase = true)) {
                        apkUrl = asset.optString("browser_download_url", "").takeIf { it.isNotBlank() }
                        apkName = name
                        apkSize = asset.optLong("size", 0L)
                        break
                    }
                }
            }

            val info = ReleaseUpdateInfo(
                tagName = tagName,
                versionDisplay = tagName.removePrefix("v").removePrefix("V"),
                title = title,
                releaseNotes = notes,
                htmlUrl = htmlUrl,
                apkDownloadUrl = apkUrl,
                apkFileName = apkName,
                apkSizeBytes = apkSize
            )
            UpdateCheckOutcome.UpdateAvailable(currentVersion = currentVer, release = info)
        } catch (e: Exception) {
            UpdateCheckOutcome.Error("连接 GitHub 检查更新失败：${e.localizedMessage ?: "网络超时"}")
        }
    }

    /**
     * Streams the release APK into `cacheDir/updates/`, following GitHub CDN redirects and reporting progress.
     */
    suspend fun downloadReleaseApk(
        context: Context,
        release: ReleaseUpdateInfo,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val rawUrl = release.apkDownloadUrl
            ?: throw IllegalStateException("该版本未附带可直接下载的 APK 文件，请前往浏览器下载")

        val updatesDir = File(context.cacheDir, "updates")
        if (!updatesDir.exists()) updatesDir.mkdirs()

        val safeName = release.apkFileName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val finalFile = File(updatesDir, safeName)
        val partFile = File(updatesDir, "$safeName.part")

        // Reuse if already completely downloaded in this session
        if (finalFile.exists() && release.apkSizeBytes > 0L && finalFile.length() == release.apkSizeBytes) {
            onProgress(finalFile.length(), finalFile.length())
            return@withContext finalFile
        }

        // Clean old partial or outdated cached APKs
        updatesDir.listFiles()?.forEach { f ->
            if (f != finalFile) runCatching { f.delete() }
        }

        val conn = openFollowingRedirects(rawUrl)
        try {
            val status = conn.responseCode
            if (status !in 200..299) {
                throw IllegalStateException("下载失败（HTTP $status）")
            }
            val contentLength = conn.contentLengthLong.takeIf { it > 0L } ?: release.apkSizeBytes

            BufferedInputStream(conn.inputStream, 32 * 1024).use { input ->
                FileOutputStream(partFile).use { output ->
                    val buffer = ByteArray(32 * 1024)
                    var downloaded = 0L
                    var lastNotifyMs = 0L

                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        downloaded += read

                        val now = System.currentTimeMillis()
                        if (now - lastNotifyMs >= 80L) {
                            lastNotifyMs = now
                            onProgress(downloaded, contentLength)
                        }
                    }
                    output.flush()
                    onProgress(downloaded, contentLength)
                }
            }

            if (partFile.length() < 100_000L) {
                partFile.delete()
                throw IllegalStateException("下载的安装包文件不完整")
            }
            if (finalFile.exists()) finalFile.delete()
            if (!partFile.renameTo(finalFile)) {
                partFile.copyTo(finalFile, overwrite = true)
                partFile.delete()
            }
            finalFile
        } finally {
            conn.disconnect()
        }
    }

    private fun openFollowingRedirects(initialUrl: String): HttpURLConnection {
        var currentUrl = initialUrl
        repeat(6) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty("User-Agent", "StarTrait-Updater/1.2")
                setRequestProperty("Accept", "application/octet-stream, */*")
            }
            val code = conn.responseCode
            if (code in intArrayOf(301, 302, 303, 307, 308)) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) throw IllegalStateException("重定向地址为空")
                currentUrl = URL(URL(currentUrl), loc).toString()
            } else {
                return conn
            }
        }
        throw IllegalStateException("下载重定向次数过多")
    }

    fun canInstallPackages(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun openInstallPermissionSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }

    /**
     * Launches the Android system APK package installer via FileProvider.
     * Returns false if `REQUEST_INSTALL_PACKAGES` user authorization is needed first (opening Settings automatically).
     */
    fun installApk(context: Context, apkFile: File): Boolean {
        if (!canInstallPackages(context)) {
            openInstallPermissionSettings(context)
            return false
        }

        val apkUri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(installIntent)
        return true
    }

    fun openInBrowser(context: Context, url: String) {
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }
}
