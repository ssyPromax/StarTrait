package com.starlens.ar

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ImageSearch
import androidx.compose.material.icons.filled.Public
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
import kotlinx.coroutines.launch

private enum class MainTab {
    AR_CAMERA,
    PHOTO_RECOGNITION
}

class MainActivity : ComponentActivity() {

    private lateinit var skySensorController: SkySensorController

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        skySensorController = SkySensorController(this)

        setContent {
            var nightRedMode by remember { mutableStateOf(false) }
            StarLensTheme(nightRedMode = nightRedMode) {
                StarLensAppRoot(
                    sensorController = skySensorController,
                    nightRedMode = nightRedMode,
                    onToggleNightRedMode = { nightRedMode = !nightRedMode }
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

    val sensorAttitude by sensorController.attitude.collectAsState()
    val hasSensorHardware by sensorController.hasSensorHardware.collectAsState()
    val observerLocation by sensorController.observerLocation.collectAsState()

    var currentTab by remember { mutableStateOf(MainTab.AR_CAMERA) }
    var capturedBitmapForSolve by remember { mutableStateOf<Bitmap?>(null) }

    // GitHub Auto-Update state
    var availableUpdate by remember { mutableStateOf<UpdateCheckOutcome.UpdateAvailable?>(null) }
    var isCheckingUpdate by remember { mutableStateOf(false) }

    fun triggerUpdateCheck(manual: Boolean) {
        if (isCheckingUpdate) return
        scope.launch {
            isCheckingUpdate = true
            if (manual) {
                Toast.makeText(context, "正在检查 GitHub 最新版本...", Toast.LENGTH_SHORT).show()
            }
            when (val outcome = GitHubAutoUpdater.checkForUpdate(context)) {
                is UpdateCheckOutcome.UpdateAvailable -> {
                    availableUpdate = outcome
                }
                is UpdateCheckOutcome.UpToDate -> {
                    if (manual) {
                        Toast.makeText(context, "当前已是最新版本 (v${outcome.currentVersion})", Toast.LENGTH_SHORT).show()
                    }
                }
                is UpdateCheckOutcome.Error -> {
                    if (manual) {
                        Toast.makeText(context, outcome.message, Toast.LENGTH_LONG).show()
                    }
                }
            }
            isCheckingUpdate = false
        }
    }

    var cameraGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        cameraGranted = results[Manifest.permission.CAMERA] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        if (results[Manifest.permission.ACCESS_COARSE_LOCATION] == true ||
            results[Manifest.permission.ACCESS_FINE_LOCATION] == true
        ) {
            sensorController.refreshLocationIfPermitted()
        }
    }

    // Startup: request camera/location permissions & silently check GitHub Releases for app updates!
    LaunchedEffect(Unit) {
        val permsToAsk = buildList {
            if (!cameraGranted) add(Manifest.permission.CAMERA)
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                add(Manifest.permission.ACCESS_COARSE_LOCATION)
                add(Manifest.permission.ACCESS_FINE_LOCATION)
            }
        }
        if (permsToAsk.isNotEmpty()) {
            permissionLauncher.launch(permsToAsk.toTypedArray())
        } else {
            sensorController.refreshLocationIfPermitted()
        }

        // Silent automatic GitHub update check on launch
        triggerUpdateCheck(manual = false)
    }

    val navBg = if (nightRedMode) Color(0xF0140204) else Color(0xEB070E1F)
    val accent = if (nightRedMode) Color(0xFFFF5252) else Color(0xFF64D2FF)

    Scaffold(
        containerColor = Color(0xFF050914),
        bottomBar = {
            NavigationBar(
                containerColor = navBg,
                tonalElevation = 0.dp
            ) {
                NavigationBarItem(
                    selected = currentTab == MainTab.AR_CAMERA,
                    onClick = { currentTab = MainTab.AR_CAMERA },
                    icon = { Icon(Icons.Default.Public, contentDescription = "实景星空 AR") },
                    label = { Text("实景星空 AR", fontWeight = FontWeight.SemiBold) },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = Color(0xFF041424),
                        selectedTextColor = accent,
                        indicatorColor = accent,
                        unselectedIconColor = Color.White.copy(alpha = 0.65f),
                        unselectedTextColor = Color.White.copy(alpha = 0.65f)
                    )
                )
                NavigationBarItem(
                    selected = currentTab == MainTab.PHOTO_RECOGNITION,
                    onClick = { currentTab = MainTab.PHOTO_RECOGNITION },
                    icon = { Icon(Icons.Default.ImageSearch, contentDescription = "照片识星") },
                    label = { Text("上传照片识星", fontWeight = FontWeight.SemiBold) },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = Color(0xFF041424),
                        selectedTextColor = accent,
                        indicatorColor = accent,
                        unselectedIconColor = Color.White.copy(alpha = 0.65f),
                        unselectedTextColor = Color.White.copy(alpha = 0.65f)
                    )
                )
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = innerPadding.calculateBottomPadding())
        ) {
            when (currentTab) {
                MainTab.AR_CAMERA -> {
                    ArSkyScreen(
                        sensorAttitude = sensorAttitude,
                        hasSensorHardware = hasSensorHardware,
                        observerLocation = observerLocation,
                        cameraPermissionGranted = cameraGranted,
                        nightRedMode = nightRedMode,
                        onRequestCameraPermission = {
                            permissionLauncher.launch(
                                arrayOf(
                                    Manifest.permission.CAMERA,
                                    Manifest.permission.ACCESS_COARSE_LOCATION
                                )
                            )
                        },
                        onToggleNightRedMode = onToggleNightRedMode,
                        onSelectObserverLocation = { loc ->
                            sensorController.setCustomObserverLocation(loc)
                        },
                        onCapturedPhotoForSolve = { bmp ->
                            capturedBitmapForSolve = bmp
                            currentTab = MainTab.PHOTO_RECOGNITION
                        },
                        onNavigateToPhotoRecognition = {
                            currentTab = MainTab.PHOTO_RECOGNITION
                        },
                        onManualCheckUpdate = {
                            triggerUpdateCheck(manual = true)
                        }
                    )
                }

                MainTab.PHOTO_RECOGNITION -> {
                    PhotoRecognitionScreen(
                        incomingCapturedBitmap = capturedBitmapForSolve,
                        onConsumedIncomingBitmap = { capturedBitmapForSolve = null },
                        nightRedMode = nightRedMode,
                        onBackToArCamera = { currentTab = MainTab.AR_CAMERA },
                        onManualCheckUpdate = {
                            triggerUpdateCheck(manual = true)
                        }
                    )
                }
            }
        }
    }

    // Show auto-update dialog whenever a newer GitHub release is detected!
    availableUpdate?.let { upd ->
        AppUpdateDialog(
            currentVersion = upd.currentVersion,
            release = upd.release,
            accentColor = accent,
            onDismiss = { availableUpdate = null }
        )
    }
}
