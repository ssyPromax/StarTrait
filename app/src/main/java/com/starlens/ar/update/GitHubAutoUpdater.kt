package com.starlens.ar.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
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
 *
 * Uses GitHub REST API first and automatically falls back to non-rate-limited GitHub web endpoints
 * (`releases/latest`, `releases/expanded_assets/<tag>`, `releases.atom`) when `api.github.com` returns
 * HTTP 403 / 429 (e.g. unauthenticated IP rate limit on shared mobile/campus/VPN networks).
 */
object GitHubAutoUpdater {

    const val GITHUB_OWNER = "ssyPromax"
    const val GITHUB_REPO = "StarTrait"
    private const val LATEST_RELEASE_API = "https://api.github.com/repos/$GITHUB_OWNER/$GITHUB_REPO/releases/latest"
    private const val LATEST_RELEASE_WEB = "https://github.com/$GITHUB_OWNER/$GITHUB_REPO/releases/latest"
    private const val RELEASES_ATOM_URL = "https://github.com/$GITHUB_OWNER/$GITHUB_REPO/releases.atom"
    const val RELEASES_PAGE_URL = "https://github.com/$GITHUB_OWNER/$GITHUB_REPO/releases"

    private const val DEFAULT_NOTES = "包含功能优化与问题修复。"

    fun getCurrentVersionName(context: Context): String {
        return runCatching {
            val pInfo = context.packageManager.getPackageInfo(context.packageName, 0)
            pInfo.versionName ?: "1.0.0"
        }.getOrDefault("1.0.0")
    }

    /**
     * Semantic version comparison: returns true if [remoteTag] (e.g. "v1.2.11") is strictly newer than [localVersion] (e.g. "1.2.10").
     * Properly handles pre-release suffixes such as "-rc.1" so a pre-release is never considered newer than its stable release.
     */
    fun isRemoteNewer(localVersion: String, remoteTag: String): Boolean {
        val (localCore, localPre) = splitVersion(localVersion)
        val (remoteCore, remotePre) = splitVersion(remoteTag)
        if (remoteCore.isEmpty()) return false

        val maxLen = maxOf(localCore.size, remoteCore.size)
        for (i in 0 until maxLen) {
            val l = localCore.getOrElse(i) { 0 }
            val r = remoteCore.getOrElse(i) { 0 }
            if (r > l) return true
            if (r < l) return false
        }

        // Core versions are equal: stable (null pre-release) > pre-release
        if (localPre == null && remotePre == null) return false
        if (localPre != null && remotePre == null) return true
        if (localPre == null && remotePre != null) return false

        return comparePreRelease(localPre!!, remotePre!!) < 0
    }

    internal fun extractVersionNumbers(ver: String): List<Int> {
        return splitVersion(ver).first
    }

    private fun splitVersion(ver: String): Pair<List<Int>, String?> {
        val clean = ver.trim().removePrefix("v").removePrefix("V").substringBefore('+')
        val dashIdx = clean.indexOf('-')
        val coreStr = if (dashIdx >= 0) clean.substring(0, dashIdx) else clean
        val preStr = if (dashIdx >= 0) clean.substring(dashIdx + 1).trim().takeIf { it.isNotEmpty() } else null
        val coreNums = Regex("\\d+").findAll(coreStr)
            .mapNotNull { it.value.toIntOrNull() }
            .toList()
        return Pair(coreNums, preStr)
    }

    private fun comparePreRelease(localPre: String, remotePre: String): Int {
        val lParts = localPre.split('.', '-')
        val rParts = remotePre.split('.', '-')
        val maxLen = maxOf(lParts.size, rParts.size)
        for (i in 0 until maxLen) {
            if (i >= lParts.size) return -1
            if (i >= rParts.size) return 1
            val lp = lParts[i]
            val rp = rParts[i]
            val ln = lp.toIntOrNull()
            val rn = rp.toIntOrNull()
            val cmp = if (ln != null && rn != null) {
                ln.compareTo(rn)
            } else {
                lp.compareTo(rp, ignoreCase = true)
            }
            if (cmp != 0) return cmp
        }
        return 0
    }

    /**
     * Queries GitHub Releases for the latest version.
     * Seamlessly falls back to GitHub web endpoints whenever `api.github.com` returns 403/429 or fails.
     */
    suspend fun checkForUpdate(context: Context): UpdateCheckOutcome = withContext(Dispatchers.IO) {
        val currentVer = getCurrentVersionName(context)

        val api = optionalRequest { checkViaGitHubApi(currentVer) }
        if (api != null && api !is UpdateCheckOutcome.Error) return@withContext api

        val tag = optionalRequest { fetchLatestTagViaWebRedirect(currentVer) }
            ?: return@withContext UpdateCheckOutcome.Error("无法连接 GitHub，请检查网络后重试")
        if (extractVersionNumbers(tag).isEmpty()) {
            return@withContext UpdateCheckOutcome.Error("无法读取 GitHub 版本信息")
        }
        checkViaGitHubWeb(currentVer, tag)
    }

    // Check cancellation at each boundary so an interrupted request never starts another fallback.
    private suspend fun <T> optionalRequest(request: () -> T): T? {
        coroutineContext.ensureActive()
        return try {
            runInterruptible { request() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            coroutineContext.ensureActive()
            null
        }
    }

    private fun checkViaGitHubApi(currentVer: String): UpdateCheckOutcome {
        val conn = (URL(LATEST_RELEASE_API).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 4_000
            readTimeout = 5_000
            useCaches = false
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            setRequestProperty("User-Agent", "StarTrait-Android/$currentVer")
        }
        try {
            val code = conn.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                return UpdateCheckOutcome.Error("GitHub API 返回状态码 $code")
            }

            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val json = JSONObject(body)

            val tagName = json.optString("tag_name", "").trim()
            if (extractVersionNumbers(tagName).isEmpty()) {
                return UpdateCheckOutcome.Error("无法读取 GitHub 版本信息")
            }
            if (!isRemoteNewer(currentVer, tagName)) {
                return UpdateCheckOutcome.UpToDate(currentVer)
            }

            val title = json.optString("name", tagName).ifBlank { tagName }
            val notes = json.optString("body", DEFAULT_NOTES).ifBlank { DEFAULT_NOTES }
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

            return UpdateCheckOutcome.UpdateAvailable(
                currentVersion = currentVer,
                release = ReleaseUpdateInfo(
                    tagName = tagName,
                    versionDisplay = tagName.removePrefix("v").removePrefix("V"),
                    title = title,
                    releaseNotes = notes,
                    htmlUrl = htmlUrl,
                    apkDownloadUrl = apkUrl,
                    apkFileName = apkName,
                    apkSizeBytes = apkSize
                )
            )
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Non-API fallback using `github.com/.../releases/latest` (302 redirect -> tag),
     * `releases/expanded_assets/<tag>` (APK asset URL), and `releases.atom` (release notes).
     * Avoids `api.github.com` HTTP 403 rate limits on shared IPs.
     */
    private suspend fun checkViaGitHubWeb(currentVer: String, tagName: String): UpdateCheckOutcome {
        if (!isRemoteNewer(currentVer, tagName)) {
            return UpdateCheckOutcome.UpToDate(currentVer)
        }

        val htmlUrl = "https://github.com/$GITHUB_OWNER/$GITHUB_REPO/releases/tag/$tagName"
        val apkAssetPath = optionalRequest { fetchApkAssetPathViaExpandedAssets(tagName, currentVer) }
        val apkUrl = apkAssetPath?.let { path ->
            if (path.startsWith("http")) path else "https://github.com$path"
        }
        val apkName = apkAssetPath?.substringAfterLast('/')?.takeIf { it.endsWith(".apk", ignoreCase = true) }
            ?: "StarTrait-$tagName.apk"

        val atomPair = optionalRequest { fetchReleaseNotesViaAtom(tagName, currentVer) }
        val title = atomPair?.first?.ifBlank { tagName } ?: tagName
        val notes = atomPair?.second?.ifBlank { DEFAULT_NOTES } ?: DEFAULT_NOTES

        return UpdateCheckOutcome.UpdateAvailable(
            currentVersion = currentVer,
            release = ReleaseUpdateInfo(
                tagName = tagName,
                versionDisplay = tagName.removePrefix("v").removePrefix("V"),
                title = title,
                releaseNotes = notes,
                htmlUrl = htmlUrl,
                apkDownloadUrl = apkUrl,
                apkFileName = apkName,
                apkSizeBytes = 0L
            )
        )
    }

    private fun fetchLatestTagViaWebRedirect(currentVer: String): String? {
        val conn = (URL(LATEST_RELEASE_WEB).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = false
            connectTimeout = 4_000
            readTimeout = 5_000
            useCaches = false
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) StarTrait/$currentVer")
        }
        try {
            val code = conn.responseCode
            if (code in intArrayOf(301, 302, 303, 307, 308)) {
                val loc = conn.getHeaderField("Location") ?: return null
                return parseTagFromLocationUrl(loc)
            }
            if (code == HttpURLConnection.HTTP_OK) {
                val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val tag = runCatching { JSONObject(body).optString("tag_name", "").trim() }.getOrNull()
                if (!tag.isNullOrBlank()) return tag
                return parseTagFromLocationUrl(conn.url.toString())
            }
            return null
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchApkAssetPathViaExpandedAssets(tagName: String, currentVer: String): String? {
        val url = "https://github.com/$GITHUB_OWNER/$GITHUB_REPO/releases/expanded_assets/$tagName"
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 4_000
            readTimeout = 5_000
            useCaches = false
            setRequestProperty("Accept", "text/html, */*")
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) StarTrait/$currentVer")
        }
        try {
            if (conn.responseCode != HttpURLConnection.HTTP_OK) return null
            val html = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            return parseApkAssetPathFromHtml(html)
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchReleaseNotesViaAtom(tagName: String, currentVer: String): Pair<String, String>? {
        val conn = (URL(RELEASES_ATOM_URL).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 4_000
            readTimeout = 5_000
            useCaches = false
            setRequestProperty("Accept", "application/atom+xml, application/xml, text/xml")
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) StarTrait/$currentVer")
        }
        try {
            if (conn.responseCode != HttpURLConnection.HTTP_OK) return null
            val xml = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            return parseAtomEntryForTag(xml, tagName)
        } finally {
            conn.disconnect()
        }
    }

    internal fun parseTagFromLocationUrl(location: String): String? {
        val marker = "/releases/tag/"
        val idx = location.indexOf(marker)
        if (idx < 0) return null
        return location.substring(idx + marker.length)
            .substringBefore('?')
            .substringBefore('#')
            .trim()
            .takeIf { it.isNotEmpty() }
    }

    internal fun parseApkAssetPathFromHtml(html: String): String? {
        val regex = Regex("""href="([^"]*/releases/download/[^"]+\.apk)"""", RegexOption.IGNORE_CASE)
        return regex.find(html)?.groupValues?.getOrNull(1)
    }

    internal fun parseAtomEntryForTag(atomXml: String, tagName: String): Pair<String, String>? {
        val entryRegex = Regex("<entry>(.*?)</entry>", setOf(RegexOption.DOT_MATCHES_ALL))
        for (match in entryRegex.findAll(atomXml)) {
            val entry = match.groupValues[1]
            if (!entry.contains("/releases/tag/$tagName\"") && !entry.contains("/$tagName</id>")) continue
            val title = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.DOT_MATCHES_ALL))
                .find(entry)?.groupValues?.getOrNull(1)?.let { decodeXmlEntities(it).trim() }.orEmpty()
            val rawContent = Regex("<content[^>]*>(.*?)</content>", setOf(RegexOption.DOT_MATCHES_ALL))
                .find(entry)?.groupValues?.getOrNull(1).orEmpty()
            val decodedHtml = decodeXmlEntities(rawContent)
            val plainNotes = decodedHtml
                .replace(Regex("<li[^>]*>", RegexOption.IGNORE_CASE), "• ")
                .replace(Regex("</(p|li|h[1-6]|div|br)\\s*>", RegexOption.IGNORE_CASE), "\n")
                .replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
                .replace(Regex("<[^>]+>"), "")
                .replace(Regex("\n{3,}"), "\n\n")
                .trim()
            return Pair(title, plainNotes)
        }
        return null
    }

    private fun decodeXmlEntities(s: String): String {
        return s
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&amp;", "&")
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

            val expected = release.apkSizeBytes.takeIf { it > 0L } ?: contentLength
            if (partFile.length() < 100_000L || (expected > 0L && partFile.length() != expected)) {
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
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) StarTrait-Updater/1.2")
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
