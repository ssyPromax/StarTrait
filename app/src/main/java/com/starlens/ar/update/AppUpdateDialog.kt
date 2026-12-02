package com.starlens.ar.update

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.launch
import java.io.File

/**
 * Material 3 Dark Cosmos Dialog for displaying GitHub Release notes, streaming APK download progress,
 * handling Android 8+ install permission authorization, and launching installation.
 */
@Composable
fun AppUpdateDialog(
    currentVersion: String,
    release: ReleaseUpdateInfo,
    accentColor: Color,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    var isDownloading by remember { mutableStateOf(false) }
    var downloadedBytes by remember { mutableLongStateOf(0L) }
    var totalBytes by remember { mutableLongStateOf(release.apkSizeBytes) }
    var downloadedApkFile by remember { mutableStateOf<File?>(null) }
    var waitingForInstallPermission by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }

    // Automatically resume APK installation as soon as the user returns from "Allow from this source" Settings!
    DisposableEffect(lifecycleOwner, waitingForInstallPermission, downloadedApkFile) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && waitingForInstallPermission) {
                val apk = downloadedApkFile
                if (apk != null && GitHubAutoUpdater.canInstallPackages(context)) {
                    waitingForInstallPermission = false
                    GitHubAutoUpdater.installApk(context, apk)
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    AlertDialog(
        onDismissRequest = { if (!isDownloading) onDismiss() },
        containerColor = Color(0xFF0C162D),
        titleContentColor = Color.White,
        textContentColor = Color.White,
        shape = RoundedCornerShape(22.dp),
        icon = {
            Icon(
                imageVector = Icons.Default.SystemUpdate,
                contentDescription = null,
                tint = accentColor,
                modifier = Modifier.size(34.dp)
            )
        },
        title = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = "发现新版本 ${release.tagName}",
                    fontWeight = FontWeight.Bold,
                    fontSize = 19.sp
                )
                Spacer(Modifier.height(4.dp))
                val sizeTag = if (release.apkSizeBytes > 0) {
                    " · 约 ${"%.1f".format(release.apkSizeBytes / 1048576.0)} MB"
                } else ""
                Text(
                    text = "当前 v$currentVersion → 最新 v${release.versionDisplay}$sizeTag",
                    fontSize = 12.sp,
                    color = accentColor
                )
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    color = Color(0xFF070E1E),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.1f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 80.dp, max = 210.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .padding(12.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        Text(
                            text = release.releaseNotes,
                            fontSize = 13.sp,
                            color = Color.White.copy(alpha = 0.88f),
                            lineHeight = 19.sp
                        )
                    }
                }

                if (isDownloading) {
                    val progress = if (totalBytes > 0L) {
                        (downloadedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                    } else 0f

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (totalBytes > 0L) {
                            LinearProgressIndicator(
                                progress = { progress },
                                color = accentColor,
                                trackColor = Color.White.copy(alpha = 0.15f),
                                modifier = Modifier.fillMaxWidth()
                            )
                            Text(
                                text = "正在从 GitHub 下载更新包：${(progress * 100).toInt()}% (${"%.1f".format(downloadedBytes / 1048576.0)} / ${"%.1f".format(totalBytes / 1048576.0)} MB)",
                                fontSize = 12.sp,
                                color = accentColor
                            )
                        } else {
                            LinearProgressIndicator(
                                color = accentColor,
                                trackColor = Color.White.copy(alpha = 0.15f),
                                modifier = Modifier.fillMaxWidth()
                            )
                            Text(
                                text = "正在下载：已接收 ${"%.1f".format(downloadedBytes / 1048576.0)} MB ...",
                                fontSize = 12.sp,
                                color = accentColor
                            )
                        }
                    }
                }

                if (waitingForInstallPermission) {
                    Text(
                        text = "更新包已下载完成！请在系统设置中开启【允许安装未知应用】权限，返回后将自动启动安装。",
                        fontSize = 12.sp,
                        color = Color(0xFFFFD573)
                    )
                }

                errorText?.let { err ->
                    Text(
                        text = "$err（您也可点击下方【浏览器下载】直接获取安装包）",
                        fontSize = 12.sp,
                        color = Color(0xFFFF8A80)
                    )
                }

                OutlinedButton(
                    onClick = { GitHubAutoUpdater.openInBrowser(context, release.apkDownloadUrl ?: release.htmlUrl) },
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.25f)),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(vertical = 8.dp)
                ) {
                    Icon(Icons.Default.OpenInBrowser, contentDescription = null, tint = Color.White.copy(alpha = 0.8f), modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("通过系统浏览器从 GitHub 下载", color = Color.White.copy(alpha = 0.85f), fontSize = 12.sp)
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !isDownloading,
                onClick = {
                    val readyFile = downloadedApkFile
                    if (readyFile != null && readyFile.exists()) {
                        val started = GitHubAutoUpdater.installApk(context, readyFile)
                        waitingForInstallPermission = !started
                    } else if (release.apkDownloadUrl != null) {
                        scope.launch {
                            isDownloading = true
                            errorText = null
                            runCatching {
                                GitHubAutoUpdater.downloadReleaseApk(context, release) { dl, tot ->
                                    downloadedBytes = dl
                                    if (tot > 0L) totalBytes = tot
                                }
                            }.onSuccess { file ->
                                isDownloading = false
                                downloadedApkFile = file
                                val started = GitHubAutoUpdater.installApk(context, file)
                                waitingForInstallPermission = !started
                            }.onFailure { e ->
                                isDownloading = false
                                errorText = e.message ?: "下载失败"
                            }
                        }
                    } else {
                        GitHubAutoUpdater.openInBrowser(context, release.htmlUrl)
                    }
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = accentColor,
                    contentColor = Color(0xFF041424)
                ),
                shape = RoundedCornerShape(12.dp)
            ) {
                val btnLabel = when {
                    isDownloading -> "下载中..."
                    downloadedApkFile != null -> "立即安装"
                    else -> "立即下载并更新"
                }
                Text(btnLabel, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            if (!isDownloading) {
                TextButton(onClick = onDismiss) {
                    Text("稍后再说", color = Color.White.copy(alpha = 0.72f))
                }
            }
        }
    )
}
