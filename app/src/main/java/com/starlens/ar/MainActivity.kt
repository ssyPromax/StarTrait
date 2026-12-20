package com.starlens.ar

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.SystemBarStyle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ImageSearch
import androidx.compose.material.icons.filled.Public
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.starlens.ar.sensor.SkySensorController
import com.starlens.ar.ui.ArSkyScreen
import com.starlens.ar.ui.PhotoRecognitionScreen
import com.starlens.ar.ui.theme.StarLensTheme
import com.starlens.ar.update.AppUpdateDialog
import com.starlens.ar.update.GitHubAutoUpdater
import com.starlens.ar.update.UpdateCheckOutcome
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.starlens.ar.update.UpdateChecks
import kotlinx.coroutines.delay

private enum class MainTab {
    AR_CAMERA,
    PHOTO_RECOGNITION
}

class MainActivity : ComponentActivity() {

    private lateinit var skySensorController: SkySensorController

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        skySensorController = SkySensorController(this)

        setContent {
            val prefs = remember { getSharedPreferences("appearance", MODE_PRIVATE) }
            var nightRedMode by remember { mutableStateOf(prefs.getBoolean("nightRed", false)) }
            StarLensTheme(nightRedMode = nightRedMode) {
                StarLensAppRoot(
                    sensorController = skySensorController,
                    nightRedMode = nightRedMode,
                    onToggleNightRedMode = {
                        nightRedMode = !nightRedMode
                        prefs.edit().putBoolean("nightRed", nightRedMode).apply()
                    }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        skySensorController.start()
        skySensorController.refreshLocationIfPermitted()
    }

    override fun onPause() {
        skySensorController.stop()
        super.onPause()
    }
}

@Composable
private fun StarLensAppRoot(
    sensorController: SkySensorController,
    nightRedMode: Boolean,
    onToggleNightRedMode: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var currentTab by rememberSaveable { mutableStateOf(MainTab.AR_CAMERA) }
    var capturedBitmapForSolve by remember { mutableStateOf<Bitmap?>(null) }
    val checks = remember(scope) {
        UpdateChecks(scope) { GitHubAutoUpdater.checkForUpdate(context.applicationContext) }
    }
    val updateState by checks.state.collectAsState()
    val onCheck = remember(checks) { { checks.request(manual = true) } }
    val manualLocation by sensorController.isManualLocation.collectAsState()

    fun granted(permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    var cameraGranted by remember { mutableStateOf(granted(Manifest.permission.CAMERA)) }
    LifecycleResumeEffect(Unit) {
        cameraGranted = granted(Manifest.permission.CAMERA)
        onPauseOrDispose { }
    }
    val locationPermissions = arrayOf(
        Manifest.permission.ACCESS_COARSE_LOCATION,
        Manifest.permission.ACCESS_FINE_LOCATION
    )
    val permissionPrefs = remember { context.getSharedPreferences("permissions", Context.MODE_PRIVATE) }
    var explicitRequest by rememberSaveable { mutableStateOf(false) }
    var deniedPermission by remember { mutableStateOf<String?>(null) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        cameraGranted = granted(Manifest.permission.CAMERA)
        if (locationPermissions.any { results[it] == true }) {
            sensorController.refreshLocationIfPermitted()
        }
        if (explicitRequest && results.isNotEmpty() && results.values.none { it }) {
            deniedPermission = if (Manifest.permission.CAMERA in results) "相机" else "位置"
        }
        explicitRequest = false
    }

    LaunchedEffect(Unit) {
        checks.request(manual = false)
        if (permissionPrefs.getBoolean("askedOnStart", false)) return@LaunchedEffect
        val permissions = buildList {
            if (!cameraGranted) add(Manifest.permission.CAMERA)
            if (!manualLocation && locationPermissions.none(::granted)) addAll(locationPermissions)
        }
        permissionPrefs.edit().putBoolean("askedOnStart", true).apply()
        if (permissions.isNotEmpty()) permissionLauncher.launch(permissions.toTypedArray())
    }

    fun requestPermission(permissions: Array<String>) {
        explicitRequest = true
        permissionLauncher.launch(permissions)
    }

    deniedPermission?.let { name ->
        AlertDialog(
            onDismissRequest = { deniedPermission = null },
            title = { Text("未开启${name}权限") },
            text = { Text("仍可使用模拟星图和手动选城。需要时可在系统设置中允许访问$name。") },
            confirmButton = {
                TextButton(onClick = {
                    deniedPermission = null
                    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                    if (intent.resolveActivity(context.packageManager) != null) context.startActivity(intent)
                }) { Text("打开设置") }
            },
            dismissButton = { TextButton(onClick = { deniedPermission = null }) { Text("暂不开启") } }
        )
    }

    val colors = MaterialTheme.colorScheme
    Scaffold(
        containerColor = colors.background,
        snackbarHost = {
            val result = updateState.result
            val notice = Modifier.padding(horizontal = 12.dp)
                .padding(bottom = if (currentTab == MainTab.AR_CAMERA) 74.dp else 12.dp)
            if (updateState.running && updateState.manual) {
                Snackbar(modifier = notice, shape = MaterialTheme.shapes.medium) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(12.dp))
                        Text("正在检查 GitHub 上的最新版本…")
                    }
                }
            } else if (result is UpdateCheckOutcome.UpToDate || result is UpdateCheckOutcome.Error) {
                LaunchedEffect(result) {
                    delay(if (result is UpdateCheckOutcome.Error) 8000L else 3500L)
                    checks.dismiss()
                }
                Snackbar(
                    modifier = notice,
                    shape = MaterialTheme.shapes.medium,
                    action = {
                        if (result is UpdateCheckOutcome.Error) {
                            TextButton(onClick = onCheck) { Text("重试") }
                        }
                    }
                ) {
                    Text(when (result) {
                        is UpdateCheckOutcome.UpToDate -> "当前已是最新版本  v${result.currentVersion}"
                        is UpdateCheckOutcome.Error -> result.message
                        else -> ""
                    })
                }
            }
        },
        bottomBar = {
            Column {
                HorizontalDivider(color = colors.outlineVariant)
                NavigationBar(containerColor = colors.surface, tonalElevation = 0.dp) {
                    MainTab.entries.forEach { tab ->
                        val ar = tab == MainTab.AR_CAMERA
                        NavigationBarItem(
                            selected = currentTab == tab,
                            onClick = { currentTab = tab },
                            icon = {
                                Icon(if (ar) Icons.Default.Public else Icons.Default.ImageSearch, null)
                            },
                            label = {
                                Text(if (ar) "实景星空" else "照片识星", fontWeight = FontWeight.Medium)
                            },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = colors.primary,
                                selectedTextColor = colors.primary,
                                indicatorColor = colors.primaryContainer,
                                unselectedIconColor = colors.onSurfaceVariant,
                                unselectedTextColor = colors.onSurfaceVariant
                            )
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(Modifier.fillMaxSize().padding(bottom = innerPadding.calculateBottomPadding())) {
            when (currentTab) {
                MainTab.AR_CAMERA -> {
                    val sensorAttitude by sensorController.attitude.collectAsState()
                    val hasSensorHardware by sensorController.hasSensorHardware.collectAsState()
                    val observerLocation by sensorController.observerLocation.collectAsState()
                    val sensorStatus by sensorController.sensorStatus.collectAsState()
                    val locationStatus by sensorController.locationStatus.collectAsState()
                    ArSkyScreen(
                        sensorAttitude = sensorAttitude,
                        hasSensorHardware = hasSensorHardware,
                        observerLocation = observerLocation,
                        isManualLocation = manualLocation,
                        sensorStatus = sensorStatus,
                        locationStatus = locationStatus,
                        cameraPermissionGranted = cameraGranted,
                        nightRedMode = nightRedMode,
                        onRequestCameraPermission = {
                            requestPermission(arrayOf(Manifest.permission.CAMERA))
                        },
                        onToggleNightRedMode = onToggleNightRedMode,
                        onSelectObserverLocation = sensorController::setCustomObserverLocation,
                        onUseAutomaticLocation = {
                            sensorController.useAutomaticLocation()
                            if (locationPermissions.none(::granted)) requestPermission(locationPermissions)
                        },
                        onCapturedPhotoForSolve = { bmp ->
                            capturedBitmapForSolve = bmp
                            currentTab = MainTab.PHOTO_RECOGNITION
                        },
                        onNavigateToPhotoRecognition = { currentTab = MainTab.PHOTO_RECOGNITION },
                        onManualCheckUpdate = onCheck
                    )
                }
                MainTab.PHOTO_RECOGNITION -> PhotoRecognitionScreen(
                    incomingCapturedBitmap = capturedBitmapForSolve,
                    onConsumedIncomingBitmap = { capturedBitmapForSolve = null },
                    nightRedMode = nightRedMode,
                    onBackToArCamera = { currentTab = MainTab.AR_CAMERA },
                    onManualCheckUpdate = onCheck
                )
            }
        }
    }

    (updateState.result as? UpdateCheckOutcome.UpdateAvailable)?.let { update ->
        AppUpdateDialog(
            currentVersion = update.currentVersion,
            release = update.release,
            accentColor = colors.primary,
            onDismiss = checks::dismiss
        )
    }
}
