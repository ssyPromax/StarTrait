package com.starlens.ar.ui

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Typeface
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.starlens.ar.astronomy.*
import kotlinx.coroutines.delay
import kotlin.math.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArSkyScreen(
    sensorAttitude: CameraAttitude,
    hasSensorHardware: Boolean,
    observerLocation: ObserverLocation,
    cameraPermissionGranted: Boolean,
    nightRedMode: Boolean,
    onRequestCameraPermission: () -> Unit,
    onToggleNightRedMode: () -> Unit,
    onSelectObserverLocation: (ObserverLocation) -> Unit,
    onCapturedPhotoForSolve: (Bitmap) -> Unit,
    onNavigateToPhotoRecognition: () -> Unit,
    onManualCheckUpdate: () -> Unit = {}
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    // Controls: Live rear camera vs simulated dark cosmos backdrop; Sensor tracking vs manual pan
    var useLiveCamera by remember(cameraPermissionGranted) { mutableStateOf(cameraPermissionGranted) }
    var useSensorTracking by remember { mutableStateOf(hasSensorHardware) }
    var manualAzimuth by remember { mutableDoubleStateOf(180.0) }
    var manualAltitude by remember { mutableDoubleStateOf(38.0) }
    var horizontalFovDeg by remember { mutableFloatStateOf(60f) }

    var showConstellationLines by remember { mutableStateOf(true) }
    var showStarNames by remember { mutableStateOf(true) }
    var showSearchSheet by remember { mutableStateOf(false) }
    var showLocationSheet by remember { mutableStateOf(false) }
    var isCapturingFrame by remember { mutableStateOf(false) }

    var selectedStar by remember { mutableStateOf<ProjectedStar?>(null) }
    var selectedConstellation by remember { mutableStateOf<Constellation?>(null) }
    var guideConstellation by remember { mutableStateOf<Constellation?>(null) }

    var canvasSize by remember { mutableStateOf(IntSize(1080, 1920)) }

    // Live clock updating every second for accurate sidereal sky rotation
    var currentEpochMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            currentEpochMillis = System.currentTimeMillis()
            delay(1000L)
        }
    }

    val activeAttitude = remember(useSensorTracking, sensorAttitude, manualAzimuth, manualAltitude) {
        if (useSensorTracking) {
            sensorAttitude
        } else {
            AstronomyEngine.attitudeFromAzAlt(manualAzimuth, manualAltitude)
        }
    }

    val skyScene = remember(
        currentEpochMillis,
        observerLocation,
        activeAttitude,
        canvasSize,
        horizontalFovDeg
    ) {
        AstronomyEngine.computeSkyScene(
            epochMillis = currentEpochMillis,
            observer = observerLocation,
            attitude = activeAttitude,
            screenWidth = canvasSize.width.toFloat().coerceAtLeast(100f),
            screenHeight = canvasSize.height.toFloat().coerceAtLeast(100f),
            horizontalFovDeg = horizontalFovDeg
        )
    }

    val imageCapture = remember {
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .build()
    }

    val accentColor = if (nightRedMode) Color(0xFFFF5252) else Color(0xFF64D2FF)
    val lineGlowColor = if (nightRedMode) Color(0xAAFF5252) else Color(0xAA5CC8FF)
    val highlightLineColor = if (nightRedMode) Color(0xFFFF8A80) else Color(0xFFFFD573)
    val cardBg = if (nightRedMode) Color(0xD91A0406) else Color(0xCC091226)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF040814))
            .onSizeChanged { canvasSize = it }
    ) {
        // ==================== 1. Rear Camera Preview OR Simulated Cosmos ====================
        if (cameraPermissionGranted && useLiveCamera) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    val previewView = PreviewView(ctx).apply {
                        scaleType = PreviewView.ScaleType.FILL_CENTER
                        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                    }
                    val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
                    cameraProviderFuture.addListener({
                        runCatching {
                            val cameraProvider = cameraProviderFuture.get()
                            val preview = Preview.Builder().build().also {
                                it.surfaceProvider = previewView.surfaceProvider
                            }
                            cameraProvider.unbindAll()
                            cameraProvider.bindToLifecycle(
                                lifecycleOwner,
                                CameraSelector.DEFAULT_BACK_CAMERA,
                                preview,
                                imageCapture
                            )
                        }
                    }, ContextCompat.getMainExecutor(ctx))
                    previewView
                }
            )
            // Subtle AR contrast tint so constellation labels remain crisp over any sky brightness
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        if (nightRedMode) Color(0x55220000) else Color(0x33040A1A)
                    )
            )
        } else {
            // Deep-sky gradient backdrop when camera is paused or permission not yet granted
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = if (nightRedMode) {
                                listOf(Color(0xFF090102), Color(0xFF1A0407), Color(0xFF2A070B))
                            } else {
                                listOf(Color(0xFF030611), Color(0xFF09142E), Color(0xFF13254C))
                            }
                        )
                    )
            )
        }

        // ==================== 2. Interactive AR Star & Constellation Overlay ====================
        val constellationLabelPaint = remember(nightRedMode) {
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (nightRedMode) android.graphics.Color.rgb(255, 138, 128) else android.graphics.Color.rgb(158, 224, 255)
                textSize = 36f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                textAlign = Paint.Align.CENTER
                setShadowLayer(10f, 0f, 2f, android.graphics.Color.BLACK)
            }
        }
        val starLabelPaint = remember(nightRedMode) {
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (nightRedMode) android.graphics.Color.rgb(255, 180, 170) else android.graphics.Color.rgb(232, 242, 255)
                textSize = 27f
                textAlign = Paint.Align.LEFT
                setShadowLayer(8f, 0f, 1.5f, android.graphics.Color.BLACK)
            }
        }
        val cardinalPaint = remember(nightRedMode) {
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (nightRedMode) android.graphics.Color.rgb(255, 110, 110) else android.graphics.Color.rgb(255, 215, 120)
                textSize = 32f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                textAlign = Paint.Align.CENTER
                setShadowLayer(8f, 0f, 2f, android.graphics.Color.BLACK)
            }
        }

        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        if (abs(zoom - 1f) > 0.005f) {
                            horizontalFovDeg = (horizontalFovDeg / zoom).coerceIn(24f, 95f)
                        }
                        if (abs(pan.x) > 1.2f || abs(pan.y) > 1.2f) {
                            if (useSensorTracking) {
                                manualAzimuth = activeAttitude.azimuthDeg
                                manualAltitude = activeAttitude.altitudeDeg
                                useSensorTracking = false
                            }
                            val degPerPx = horizontalFovDeg / size.width.coerceAtLeast(1).toFloat()
                            manualAzimuth = ((manualAzimuth - pan.x * degPerPx) % 360.0 + 360.0) % 360.0
                            manualAltitude = (manualAltitude + pan.y * degPerPx).coerceIn(-85.0, 88.0)
                        }
                    }
                }
                .pointerInput(skyScene) {
                    detectTapGestures { tapOffset ->
                        // Check if user tapped near a projected star
                        val hitRadiusSq = 48.dp.toPx().let { it * it }
                        var closest: ProjectedStar? = null
                        var minDistSq = hitRadiusSq
                        for (ps in skyScene.projectedStars) {
                            val dx = ps.screenX - tapOffset.x
                            val dy = ps.screenY - tapOffset.y
                            val d2 = dx * dx + dy * dy
                            if (d2 < minDistSq) {
                                minDistSq = d2
                                closest = ps
                            }
                        }
                        if (closest != null) {
                            selectedStar = closest
                            selectedConstellation = StarCatalog.constellationById[closest.star.constellationId]
                        } else {
                            // Check if tapped near a constellation label
                            var hitConst: Constellation? = null
                            for (pc in skyScene.projectedConstellations) {
                                val lx = pc.labelX ?: continue
                                val ly = pc.labelY ?: continue
                                val dx = lx - tapOffset.x
                                val dy = ly - tapOffset.y
                                if (dx * dx + dy * dy < hitRadiusSq * 1.4f) {
                                    hitConst = pc.constellation
                                    break
                                }
                            }
                            selectedStar = null
                            selectedConstellation = hitConst
                        }
                    }
                }
        ) {
            val cx = size.width * 0.5f
            val cy = size.height * 0.5f

            // 2a. Draw local horizon line
            val hPts = skyScene.horizonLinePoints
            for (i in 0 until hPts.size - 1) {
                val p1 = hPts[i]
                val p2 = hPts[i + 1]
                if (hypot(p2.first - p1.first, p2.second - p1.second) < size.width * 0.45f) {
                    drawLine(
                        color = if (nightRedMode) Color(0x55FF5252) else Color(0x554FC3F7),
                        start = Offset(p1.first, p1.second),
                        end = Offset(p2.first, p2.second),
                        strokeWidth = 2.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f))
                    )
                }
            }

            // 2b. Draw Constellation Stick-Figure Lines & Labels
            if (showConstellationLines) {
                for (pc in skyScene.projectedConstellations) {
                    val isHighlighted = pc.isCentered ||
                        pc.constellation.id == selectedConstellation?.id ||
                        pc.constellation.id == guideConstellation?.id

                    val strokeCol = if (isHighlighted) highlightLineColor else lineGlowColor
                    val strokeW = if (isHighlighted) 2.8.dp.toPx() else 1.6.dp.toPx()

                    for ((a, b) in pc.segments) {
                        // Outer soft glow
                        drawLine(
                            color = strokeCol.copy(alpha = 0.25f),
                            start = Offset(a.first, a.second),
                            end = Offset(b.first, b.second),
                            strokeWidth = strokeW * 2.8f,
                            cap = StrokeCap.Round
                        )
                        // Crisp constellation line
                        drawLine(
                            color = strokeCol,
                            start = Offset(a.first, a.second),
                            end = Offset(b.first, b.second),
                            strokeWidth = strokeW,
                            cap = StrokeCap.Round
                        )
                    }

                    if (pc.labelX != null && pc.labelY != null) {
                        constellationLabelPaint.textSize = if (isHighlighted) 40f else 33f
                        constellationLabelPaint.color = if (isHighlighted) {
                            highlightLineColor.toArgb()
                        } else if (nightRedMode) {
                            Color(0xDDFF8A80).toArgb()
                        } else {
                            Color(0xDD90E0FF).toArgb()
                        }
                        drawContext.canvas.nativeCanvas.drawText(
                            "${pc.constellation.nameZh} ${pc.constellation.nameLatin}",
                            pc.labelX,
                            pc.labelY - 12.dp.toPx(),
                            constellationLabelPaint
                        )
                    }
                }
            }

            // 2c. Draw Stars with realistic spectral halo & magnitude sizing
            for (ps in skyScene.projectedStars) {
                val mag = ps.star.magnitude
                val baseRadius = (7.2f - mag * 1.15f).coerceIn(2.2f, 9.5f) * (size.width / 1080f).coerceAtLeast(0.8f)
                val starCol = if (nightRedMode) Color(0xFFFF8A80) else ps.star.displayColor
                val pos = Offset(ps.screenX, ps.screenY)

                // Soft atmospheric halo for bright stars
                if (mag < 2.6f) {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(starCol.copy(alpha = 0.55f), Color.Transparent),
                            center = pos,
                            radius = baseRadius * 3.8f
                        ),
                        radius = baseRadius * 3.8f,
                        center = pos
                    )
                }

                // 4-point diffraction spikes for 0th / 1st magnitude stars (Sirius, Vega, Rigel, Betelgeuse, Arcturus...)
                if (mag < 1.35f) {
                    val spikeLen = baseRadius * 3.4f
                    drawLine(
                        color = starCol.copy(alpha = 0.65f),
                        start = Offset(pos.x - spikeLen, pos.y),
                        end = Offset(pos.x + spikeLen, pos.y),
                        strokeWidth = 1.3f
                    )
                    drawLine(
                        color = starCol.copy(alpha = 0.65f),
                        start = Offset(pos.x, pos.y - spikeLen),
                        end = Offset(pos.x, pos.y + spikeLen),
                        strokeWidth = 1.3f
                    )
                }

                // Star core
                drawCircle(
                    color = starCol,
                    radius = baseRadius,
                    center = pos
                )

                // Highlight ring if selected
                if (selectedStar?.star?.id == ps.star.id) {
                    drawCircle(
                        color = highlightLineColor,
                        radius = baseRadius + 10.dp.toPx(),
                        center = pos,
                        style = Stroke(width = 2.dp.toPx())
                    )
                }

                // Star Chinese Name label (for bright stars or zoomed-in FOV)
                val magLimitForLabel = when {
                    horizontalFovDeg < 34f -> 4.1f
                    horizontalFovDeg < 48f -> 3.3f
                    else -> 2.35f
                }
                if (showStarNames && (mag <= magLimitForLabel || ps.star.hipId == 11767)) {
                    drawContext.canvas.nativeCanvas.drawText(
                        ps.star.nameZh.substringBefore("("),
                        pos.x + baseRadius + 6.dp.toPx(),
                        pos.y + 4.dp.toPx(),
                        starLabelPaint
                    )
                }
            }

            // 2d. Draw Cardinal Compass Marks along Horizon
            for ((label, x, y) in skyScene.cardinalMarks) {
                drawContext.canvas.nativeCanvas.drawText(label, x, y - 8.dp.toPx(), cardinalPaint)
            }

            // 2e. Center Aiming Reticle
            val reticleR = 24.dp.toPx()
            drawCircle(
                color = accentColor.copy(alpha = 0.55f),
                radius = reticleR,
                center = Offset(cx, cy),
                style = Stroke(
                    width = 1.5.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 8f))
                )
            )
            drawCircle(
                color = accentColor,
                radius = 2.5.dp.toPx(),
                center = Offset(cx, cy)
            )

            // 2f. Directional Finder Arrow if user is searching for a specific constellation
            val targetConst = guideConstellation
            if (targetConst != null) {
                val cVecJ2000 = StarCatalog.constellationCentroids[targetConst.id]
                if (cVecJ2000 != null) {
                    val lstDeg = AstronomyEngine.localSiderealTimeDeg(currentEpochMillis, observerLocation.longitudeDeg)
                    val (tRa, tDec) = Vec3.toRaDec(cVecJ2000)
                    val tEnu = AstronomyEngine.raDecToEnu(tRa, tDec, lstDeg, observerLocation.latitudeDeg)
                    val dx = tEnu.dot(activeAttitude.right).toFloat()
                    val dy = -tEnu.dot(activeAttitude.up).toFloat()
                    val dz = tEnu.dot(activeAttitude.forward).toFloat()
                    if (dz > 0.94f) {
                        // Target reached! Draw lock ring
                        drawCircle(
                            color = highlightLineColor,
                            radius = reticleR * 1.6f,
                            center = Offset(cx, cy),
                            style = Stroke(width = 2.5.dp.toPx())
                        )
                    } else {
                        val len = hypot(dx, dy).coerceAtLeast(1e-4f)
                        val ux = dx / len
                        val uy = dy / len
                        val startD = reticleR + 14.dp.toPx()
                        val endD = reticleR + 58.dp.toPx()
                        val tip = Offset(cx + ux * endD, cy + uy * endD)
                        drawLine(
                            color = highlightLineColor,
                            start = Offset(cx + ux * startD, cy + uy * startD),
                            end = tip,
                            strokeWidth = 3.dp.toPx(),
                            cap = StrokeCap.Round
                        )
                        drawCircle(color = highlightLineColor, radius = 5.dp.toPx(), center = tip)
                    }
                }
            }
        }

        // ==================== 3. Top Glass HUD Controls ====================
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Top Status Row: Compass + Live Aiming Constellation + Action Icons
            Surface(
                color = cardBg,
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, accentColor.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        val dirText = AstronomyEngine.compassLabel(activeAttitude.azimuthDeg)
                        Text(
                            text = "StarTrait · $dirText ${"%.0f°".format(activeAttitude.azimuthDeg)} · 仰角 ${"%+.0f°".format(activeAttitude.altitudeDeg)} · 视场 ${"%.0f°".format(horizontalFovDeg)}",
                            color = accentColor,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        val aimedLabel = skyScene.centeredStar?.let {
                            "准星锁定：${it.star.nameZh} (${it.constellationNameZh})"
                        } ?: skyScene.centeredConstellation?.let {
                            "当前对准：${it.nameZh} (${it.nameLatin})"
                        } ?: "移动手机将后置摄像头对准夜空"
                        Text(
                            text = aimedLabel,
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        IconButton(
                            onClick = { showSearchSheet = true },
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(Icons.Default.Search, contentDescription = "寻星向导", tint = accentColor)
                        }
                        IconButton(
                            onClick = { showLocationSheet = true },
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(Icons.Default.LocationOn, contentDescription = "观测地点", tint = accentColor)
                        }
                        IconButton(
                            onClick = onToggleNightRedMode,
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(
                                Icons.Default.RemoveRedEye,
                                contentDescription = "红光护眼",
                                tint = if (nightRedMode) Color(0xFFFF5252) else Color.White.copy(alpha = 0.8f)
                            )
                        }
                        IconButton(
                            onClick = onManualCheckUpdate,
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(
                                Icons.Default.SystemUpdate,
                                contentDescription = "检查 GitHub 更新",
                                tint = accentColor
                            )
                        }
                    }
                }
            }

            // Quick Filter Chips Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Camera Mode Chip
                HudChip(
                    label = if (cameraPermissionGranted && useLiveCamera) "实景相机 AR" else "模拟深空底图",
                    icon = Icons.Default.Videocam,
                    active = cameraPermissionGranted && useLiveCamera,
                    accent = accentColor,
                    onClick = {
                        if (!cameraPermissionGranted) {
                            onRequestCameraPermission()
                        } else {
                            useLiveCamera = !useLiveCamera
                        }
                    }
                )

                // Gyroscope / Touch Mode Chip
                HudChip(
                    label = if (useSensorTracking) "陀螺仪追踪中" else "触控环视 (点此回正)",
                    icon = Icons.Default.Explore,
                    active = useSensorTracking,
                    accent = accentColor,
                    onClick = {
                        if (hasSensorHardware) {
                            useSensorTracking = !useSensorTracking
                        }
                    }
                )

                // Constellation Lines Chip
                HudChip(
                    label = "星座连线",
                    icon = Icons.Default.AutoAwesome,
                    active = showConstellationLines,
                    accent = accentColor,
                    onClick = { showConstellationLines = !showConstellationLines }
                )
            }

            // Active Finder Guide Banner
            guideConstellation?.let { target ->
                Surface(
                    color = Color(0xDD1A2744),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, highlightLineColor)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "寻星引导中：请顺着中心黄色箭头转动手机寻找【${target.nameZh}】",
                            color = highlightLineColor,
                            fontSize = 12.sp,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = { guideConstellation = null },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                        ) {
                            Text("结束", color = Color.White, fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        // ==================== 4. Permission Prompt Pill (if camera not yet authorized) ====================
        if (!cameraPermissionGranted) {
            Surface(
                color = cardBg,
                shape = RoundedCornerShape(20.dp),
                border = BorderStroke(1.dp, accentColor),
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 28.dp)
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Default.CameraAlt, contentDescription = null, tint = accentColor, modifier = Modifier.size(36.dp))
                    Text("开启后置摄像头实景星空", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                    Text(
                        "授权相机权限后，将手机后置镜头对准夜空即可在真实画面上实时叠加星座连线与恒星名称。当前已为您展示实时天文深空模拟画面。",
                        color = Color.White.copy(alpha = 0.8f),
                        fontSize = 13.sp
                    )
                    Button(
                        onClick = onRequestCameraPermission,
                        colors = ButtonDefaults.buttonColors(containerColor = accentColor, contentColor = Color(0xFF031424))
                    ) {
                        Text("授权开启后置相机 AR", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // ==================== 5. Bottom Floating Action Bar & Selected Star/Constellation Card ====================
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Selected Star or Constellation Detail Card
            if (selectedStar != null || selectedConstellation != null) {
                Surface(
                    color = cardBg,
                    shape = RoundedCornerShape(20.dp),
                    border = BorderStroke(1.dp, highlightLineColor.copy(alpha = 0.7f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val title = selectedStar?.let {
                                "${it.star.nameZh} · ${it.star.nameEn} (${it.star.bayer})"
                            } ?: "${selectedConstellation?.nameZh} · ${selectedConstellation?.nameLatin}"
                            Text(title, color = highlightLineColor, fontWeight = FontWeight.Bold, fontSize = 17.sp, modifier = Modifier.weight(1f))
                            IconButton(
                                onClick = {
                                    selectedStar = null
                                    selectedConstellation = null
                                },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(Icons.Default.Close, contentDescription = "关闭", tint = Color.White.copy(alpha = 0.75f))
                            }
                        }

                        selectedStar?.let { ps ->
                            val idTag = if (ps.star.hipId > 0 && !ps.star.tycId.startsWith("HIP")) {
                                "${ps.star.tycId} · HIP ${ps.star.hipId}"
                            } else {
                                ps.star.tycId
                            }
                            Text(
                                text = "所属星座：${ps.constellationNameZh}  |  视星等：${"%.2f".format(ps.star.magnitude)}  |  $idTag",
                                color = accentColor,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = "色温光谱：${ps.star.spectralLabel}  |  赤经 ${"%.2f".format(ps.star.raHours)}h 赤纬 ${"%+.1f°".format(ps.star.decDeg)}  |  仰角 ${"%+.1f°".format(ps.altitudeDeg)}",
                                color = Color.White.copy(alpha = 0.85f),
                                fontSize = 12.sp
                            )
                        }

                        selectedConstellation?.let { c ->
                            Text(
                                text = "【${c.season}】${c.description}",
                                color = Color.White.copy(alpha = 0.88f),
                                fontSize = 13.sp,
                                lineHeight = 18.sp
                            )
                        }
                    }
                }
            }

            // Quick Capture & Upload Star Photo Bar right above bottom navigation!
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (cameraPermissionGranted && useLiveCamera) {
                    Button(
                        onClick = {
                            if (!isCapturingFrame) {
                                isCapturingFrame = true
                                imageCapture.takePicture(
                                    ContextCompat.getMainExecutor(context),
                                    object : ImageCapture.OnImageCapturedCallback() {
                                        override fun onCaptureSuccess(image: ImageProxy) {
                                            val bmp = imageProxyToRotatedBitmap(image)
                                            image.close()
                                            isCapturingFrame = false
                                            if (bmp != null) {
                                                onCapturedPhotoForSolve(bmp)
                                            }
                                        }

                                        override fun onError(exception: ImageCaptureException) {
                                            isCapturingFrame = false
                                        }
                                    }
                                )
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xDD14284B),
                            contentColor = Color.White
                        ),
                        border = BorderStroke(1.dp, accentColor.copy(alpha = 0.6f)),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.PhotoCamera, contentDescription = null, tint = accentColor, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (isCapturingFrame) "拍摄中..." else "拍下当前星空识图", fontSize = 13.sp)
                    }
                }

                Button(
                    onClick = onNavigateToPhotoRecognition,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = accentColor,
                        contentColor = Color(0xFF041322)
                    ),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.AddPhotoAlternate, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("上传星空照片识别", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                }
            }
        }

        // ==================== 6. Constellation & Star Finder Modal Sheet ====================
        if (showSearchSheet) {
            ModalBottomSheet(
                onDismissRequest = { showSearchSheet = false },
                containerColor = Color(0xFF0C152B),
                contentColor = Color.White
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("寻星向导 · 选择要寻找的星座", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = accentColor)
                    Text("点击任意星座后，AR 主界面会出现方向引导箭头带您对准该星座", fontSize = 13.sp, color = Color.White.copy(alpha = 0.7f))

                    LazyColumn(
                        modifier = Modifier.heightIn(max = 380.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(StarCatalog.constellations) { c ->
                            Surface(
                                color = Color(0xFF152242),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        guideConstellation = c
                                        selectedConstellation = c
                                        selectedStar = null
                                        showSearchSheet = false
                                    }
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("${c.nameZh} · ${c.nameLatin}", fontWeight = FontWeight.Bold, color = Color.White)
                                        Text(c.season, fontSize = 12.sp, color = accentColor)
                                    }
                                    Icon(Icons.Default.MyLocation, contentDescription = null, tint = highlightLineColor)
                                }
                            }
                        }
                    }
                }
            }
        }

        // ==================== 7. Observer Location Switcher Modal Sheet ====================
        if (showLocationSheet) {
            val presetCities = remember {
                listOf(
                    ObserverLocation(39.9042, 116.4074, "北京 (39.9°N, 116.4°E)"),
                    ObserverLocation(31.2304, 121.4737, "上海 (31.2°N, 121.5°E)"),
                    ObserverLocation(23.1291, 113.2644, "广州 (23.1°N, 113.3°E)"),
                    ObserverLocation(30.5728, 104.0668, "成都 (30.6°N, 104.1°E)"),
                    ObserverLocation(29.6525, 91.1721, "拉萨暗夜星空 (29.7°N, 91.2°E)"),
                    ObserverLocation(18.2528, 109.5120, "三亚可观南十字 (18.3°N, 109.5°E)"),
                    ObserverLocation(-33.8688, 151.2093, "悉尼南天星空 (33.9°S, 151.2°E)")
                )
            }
            ModalBottomSheet(
                onDismissRequest = { showLocationSheet = false },
                containerColor = Color(0xFF0C152B),
                contentColor = Color.White
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(bottom = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("当前观测点：${observerLocation.label}", fontWeight = FontWeight.Bold, fontSize = 17.sp, color = accentColor)
                    Text("可根据 GPS 定位或切换不同纬度城市查看当地实时星空：", fontSize = 13.sp, color = Color.White.copy(alpha = 0.75f))
                    presetCities.forEach { loc ->
                        Surface(
                            color = Color(0xFF152242),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onSelectObserverLocation(loc)
                                    showLocationSheet = false
                                }
                        ) {
                            Text(
                                text = loc.label,
                                modifier = Modifier.padding(14.dp),
                                color = Color.White,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HudChip(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    active: Boolean,
    accent: Color,
    onClick: () -> Unit
) {
    Surface(
        color = if (active) accent.copy(alpha = 0.22f) else Color(0xAA0B1328),
        shape = CircleShape,
        border = BorderStroke(1.dp, if (active) accent else Color.White.copy(alpha = 0.22f)),
        modifier = Modifier.clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(icon, contentDescription = null, tint = if (active) accent else Color.White.copy(alpha = 0.7f), modifier = Modifier.size(14.dp))
            Text(
                text = label,
                fontSize = 11.sp,
                color = if (active) Color.White else Color.White.copy(alpha = 0.75f),
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal
            )
        }
    }
}

private fun imageProxyToRotatedBitmap(image: ImageProxy): Bitmap? {
    return runCatching {
        val raw = image.toBitmap()
        val rot = image.imageInfo.rotationDegrees
        if (rot != 0) {
            val m = Matrix().apply { postRotate(rot.toFloat()) }
            Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true)
        } else {
            raw
        }
    }.getOrNull()
}
