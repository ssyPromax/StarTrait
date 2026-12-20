package com.starlens.ar.ui

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Typeface
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import com.starlens.ar.astronomy.AstronomyEngine.FinderStatus
import android.widget.Toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.starlens.ar.astronomy.*
import kotlinx.coroutines.delay
import kotlin.math.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArSkyScreen(
    sensorAttitude: CameraAttitude,
    hasSensorHardware: Boolean,
    observerLocation: ObserverLocation,
    isManualLocation: Boolean,
    sensorStatus: String,
    locationStatus: String,
    onUseAutomaticLocation: () -> Unit,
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
    val density = LocalDensity.current
    val reticleR = with(density) { 24.dp.toPx() }
    val captureScope = rememberCoroutineScope()
    val camera = remember { LiveSkyCameraState() }

    // Controls: Live rear camera vs simulated dark cosmos backdrop; Sensor tracking vs manual pan
    var useLiveCamera by remember(cameraPermissionGranted) { mutableStateOf(cameraPermissionGranted) }
    var useSensorTracking by remember { mutableStateOf(hasSensorHardware) }
    var manualAzimuth by remember { mutableDoubleStateOf(180.0) }
    var manualAltitude by remember { mutableDoubleStateOf(38.0) }
    var simulatedFov by remember { mutableFloatStateOf(60f) }
    val live = cameraPermissionGranted && useLiveCamera
    val horizontalFovDeg = if (live) camera.horizontalFovDeg else simulatedFov
    LaunchedEffect(live, hasSensorHardware) {
        if (live || !hasSensorHardware) useSensorTracking = hasSensorHardware
    }

    var showConstellationLines by remember { mutableStateOf(true) }
    var showSearchSheet by remember { mutableStateOf(false) }
    var showLocationSheet by remember { mutableStateOf(false) }
    var isCapturingFrame by remember { mutableStateOf(false) }

    var selectedStar by remember { mutableStateOf<ProjectedStar?>(null) }
    var selectedConstellation by remember { mutableStateOf<Constellation?>(null) }
    var selectedSolarBody by remember { mutableStateOf<String?>(null) } // "MOON" or "SUN"
    var guideConstellation by remember { mutableStateOf<Constellation?>(null) }
    var guideSolarBody by remember { mutableStateOf<String?>(null) } // "MOON" or "SUN"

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
        horizontalFovDeg,
        reticleR
    ) {
        AstronomyEngine.computeSkyScene(
            epochMillis = currentEpochMillis,
            observer = observerLocation,
            attitude = activeAttitude,
            screenWidth = canvasSize.width.toFloat().coerceAtLeast(100f),
            screenHeight = canvasSize.height.toFloat().coerceAtLeast(100f),
            horizontalFovDeg = horizontalFovDeg,
            reticleRadiusPx = reticleR
        )
    }

    val imageCapture = remember {
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .build()
    }

    val colors = MaterialTheme.colorScheme
    val accentColor = colors.primary
    val lineGlowColor = accentColor.copy(alpha = 0.48f)
    val highlightLineColor = colors.secondary
    val cardBg = colors.surface.copy(alpha = 0.94f)
    val latestScene by rememberUpdatedState(skyScene)
    val latestAttitude by rememberUpdatedState(activeAttitude)
    val lst = remember(currentEpochMillis, observerLocation) {
        AstronomyEngine.localSiderealTimeDeg(currentEpochMillis, observerLocation.longitudeDeg)
    }
    fun centerOf(constellation: Constellation) = AstronomyEngine.raDecToEnu(
        constellation.centerRaHours, constellation.centerDecDeg, lst, observerLocation.latitudeDeg
    )
    val finderEnu = when (guideSolarBody) {
        "MOON" -> skyScene.moonState.enu
        "SUN" -> skyScene.sunState.enu
        else -> guideConstellation?.let(::centerOf)
    }
    val finderStatus = finderEnu?.let {
        AstronomyEngine.finderStatus(
            it, activeAttitude, canvasSize.width.toFloat(), canvasSize.height.toFloat(), horizontalFovDeg, reticleR
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .onSizeChanged { canvasSize = it }
    ) {
        // ==================== 1. Rear Camera Preview OR Simulated Cosmos ====================
        if (live) {
            LiveSkyCamera(camera, imageCapture, Modifier.fillMaxSize()) {
                useLiveCamera = false
                Toast.makeText(context, "后置相机不可用，已切换到模拟星图", Toast.LENGTH_SHORT).show()
            }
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
        val constellationLabelPaint = remember(nightRedMode, density) {
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (nightRedMode) android.graphics.Color.rgb(255, 138, 128) else android.graphics.Color.rgb(158, 224, 255)
                textSize = with(density) { 13.sp.toPx() }
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                textAlign = Paint.Align.CENTER
                setShadowLayer(10f, 0f, 2f, android.graphics.Color.BLACK)
            }
        }
        val starLabelPaint = remember(nightRedMode, density) {
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (nightRedMode) android.graphics.Color.rgb(255, 180, 170) else android.graphics.Color.rgb(232, 242, 255)
                textSize = with(density) { 11.sp.toPx() }
                textAlign = Paint.Align.LEFT
                setShadowLayer(8f, 0f, 1.5f, android.graphics.Color.BLACK)
            }
        }
        val cardinalPaint = remember(nightRedMode, density) {
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (nightRedMode) android.graphics.Color.rgb(255, 110, 110) else android.graphics.Color.rgb(255, 215, 120)
                textSize = with(density) { 12.sp.toPx() }
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                textAlign = Paint.Align.CENTER
                setShadowLayer(8f, 0f, 2f, android.graphics.Color.BLACK)
            }
        }

        val systemBarHeight = WindowInsets.statusBars.getTop(density)
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(live, hasSensorHardware) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        if (live && zoom != 1f) camera.zoomBy(zoom)
                        if (!live && zoom != 1f) simulatedFov = (simulatedFov / zoom).coerceIn(24f, 95f)
                        if ((!live || !hasSensorHardware) && zoom == 1f && pan.getDistance() > 1f) {
                            if (useSensorTracking) {
                                manualAzimuth = latestAttitude.azimuthDeg
                                manualAltitude = latestAttitude.altitudeDeg
                                useSensorTracking = false
                            }
                            val degPerPx = (if (live) camera.horizontalFovDeg else simulatedFov) / size.width.coerceAtLeast(1)
                            manualAzimuth = ((manualAzimuth - pan.x * degPerPx) % 360.0 + 360.0) % 360.0
                            manualAltitude = (manualAltitude + pan.y * degPerPx).coerceIn(-89.0, 89.0)
                        }
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures { tapOffset ->
                        val skyScene = latestScene
                        val hitRadiusSq = 28.dp.toPx().let { it * it }
                        // Check Moon and Sun first
                        val pm = skyScene.projectedMoon
                        if (pm != null) {
                            val dx = pm.screenX - tapOffset.x
                            val dy = pm.screenY - tapOffset.y
                            if (dx * dx + dy * dy < hitRadiusSq * 1.4f) {
                                selectedSolarBody = "MOON"
                                selectedStar = null
                                selectedConstellation = null
                                return@detectTapGestures
                            }
                        }
                        val psun = skyScene.projectedSun
                        if (psun != null) {
                            val dx = psun.screenX - tapOffset.x
                            val dy = psun.screenY - tapOffset.y
                            if (dx * dx + dy * dy < hitRadiusSq * 1.4f) {
                                selectedSolarBody = "SUN"
                                selectedStar = null
                                selectedConstellation = null
                                return@detectTapGestures
                            }
                        }
                        // Check if user tapped near a projected star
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
                            selectedSolarBody = null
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
                            selectedSolarBody = null
                            selectedStar = null
                            selectedConstellation = hitConst
                        }
                    }
                }
        ) {
            val cx = size.width * 0.5f
            val cy = size.height * 0.5f
            val inset = 6.dp.toPx()
            val bottomLimit = size.height - 68.dp.toPx()
            val topLimit = systemBarHeight + 130.dp.toPx()
            val labels = ArrayList<Rect>()
            fun drawLabel(text: String, x: Float, y: Float, paint: Paint, offset: Float = 0f) {
                if (x !in inset..size.width - inset || y - paint.textSize < topLimit || y > bottomLimit) return
                val width = paint.measureText(text)
                if (width > size.width - 2 * inset) return
                val centered = paint.textAlign == Paint.Align.CENTER
                val left = when {
                    centered -> (x - width / 2).coerceIn(inset, size.width - inset - width)
                    x + offset + width <= size.width - inset -> x + offset
                    else -> x - offset - width
                }
                if (left < inset) return
                val bounds = Rect(left - inset, y - paint.textSize, left + width + inset, y + inset)
                if (labels.any { it.overlaps(bounds) }) return
                labels.add(bounds)
                drawContext.canvas.nativeCanvas.drawText(text, if (centered) left + width / 2 else left, y, paint)
            }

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
                        constellationLabelPaint.textSize = if (isHighlighted) 14.sp.toPx() else 12.sp.toPx()
                        constellationLabelPaint.color = if (isHighlighted) {
                            highlightLineColor.toArgb()
                        } else if (nightRedMode) {
                            Color(0xDDFF8A80).toArgb()
                        } else {
                            Color(0xDD90E0FF).toArgb()
                        }
                        val title = "${pc.constellation.nameZh} ${pc.constellation.nameLatin}"
                        val room = min(pc.labelX, size.width - pc.labelX) - inset
                        drawLabel(
                            if (constellationLabelPaint.measureText(title) <= room * 2) title else pc.constellation.nameZh,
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
                if (mag <= magLimitForLabel || ps.star.hipId == 11767) {
                    drawLabel(
                        ps.star.nameZh.substringBefore("("),
                        pos.x, pos.y + 4.dp.toPx(), starLabelPaint, baseRadius + inset
                    )
                }
            }

            // 2c-2. Draw Sun & Moon with accurate position and lunar phase
            val pxPerDeg = size.width / horizontalFovDeg.coerceAtLeast(1f)
            skyScene.projectedSun?.let { sun ->
                val sunPos = Offset(sun.screenX, sun.screenY)
                val sunRadius = max(14.dp.toPx(), (sun.state.angularDiameterDeg.toFloat() * 0.5f) * pxPerDeg)
                val coronaColor = if (nightRedMode) Color(0xFFFF6B52) else Color(0xFFFFD54F)
                val coreColor = if (nightRedMode) Color(0xFFFFB4A2) else Color(0xFFFFF8D6)

                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(coronaColor.copy(alpha = 0.72f), coronaColor.copy(alpha = 0.22f), Color.Transparent),
                        center = sunPos,
                        radius = sunRadius * 3.4f
                    ),
                    radius = sunRadius * 3.4f,
                    center = sunPos
                )
                drawCircle(color = coronaColor, radius = sunRadius * 1.08f, center = sunPos)
                drawCircle(color = coreColor, radius = sunRadius * 0.88f, center = sunPos)

                if (selectedSolarBody == "SUN") {
                    drawCircle(
                        color = highlightLineColor,
                        radius = sunRadius + 10.dp.toPx(),
                        center = sunPos,
                        style = Stroke(width = 2.dp.toPx())
                    )
                }
                drawLabel("太阳", sunPos.x, sunPos.y + 5.dp.toPx(), starLabelPaint, sunRadius + inset)
            }

            skyScene.projectedMoon?.let { moon ->
                val moonPos = Offset(moon.screenX, moon.screenY)
                val moonRadius = max(13.dp.toPx(), (moon.state.angularDiameterDeg.toFloat() * 0.5f) * pxPerDeg)
                val glowColor = if (nightRedMode) Color(0xFFFF7A70) else Color(0xFFD8E8FF)
                val litColor = if (nightRedMode) Color(0xFFFFB2A8) else Color(0xFFF6F4E8)
                val darkColor = if (nightRedMode) Color(0xFF2B0B0D) else Color(0xFF1A2236)

                // Soft lunar halo
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(glowColor.copy(alpha = (0.18f + 0.35f * moon.state.illuminationFraction.toFloat())), Color.Transparent),
                        center = moonPos,
                        radius = moonRadius * 2.8f
                    ),
                    radius = moonRadius * 2.8f,
                    center = moonPos
                )

                // Unlit lunar disk
                drawCircle(color = darkColor, radius = moonRadius, center = moonPos)

                // Accurate lunar phase oriented toward the Sun on screen
                val illum = moon.state.illuminationFraction.toFloat().coerceIn(0f, 1f)
                if (illum > 0.01f) {
                    val k = (2f * illum - 1f).coerceIn(-1f, 1f) // -1=New, 0=Quarter, +1=Full
                    val rotDeg = Math.toDegrees(moon.brightLimbScreenAngleRad.toDouble()).toFloat()
                    withTransform({
                        translate(left = moonPos.x, top = moonPos.y)
                        rotate(degrees = rotDeg, pivot = Offset.Zero)
                    }) {
                        if (illum >= 0.99f) {
                            drawCircle(color = litColor, radius = moonRadius, center = Offset.Zero)
                        } else {
                            val litPath = Path()
                            val outerRect = Rect(-moonRadius, -moonRadius, moonRadius, moonRadius)
                            // Right semicircle (+X faces Sun)
                            litPath.arcTo(outerRect, startAngleDegrees = -90f, sweepAngleDegrees = 180f, forceMoveTo = true)
                            val termRx = abs(k) * moonRadius
                            if (termRx < 0.5f) {
                                litPath.lineTo(0f, -moonRadius)
                            } else {
                                val termRect = Rect(-termRx, -moonRadius, termRx, moonRadius)
                                // k > 0 (gibbous): terminator bulges into left (-X) side -> sweep +180 from 90 to 270
                                // k < 0 (crescent): terminator indents into right (+X) side -> sweep -180 from 90 to -90
                                val sweep = if (k >= 0f) 180f else -180f
                                litPath.arcTo(termRect, startAngleDegrees = 90f, sweepAngleDegrees = sweep, forceMoveTo = false)
                            }
                            litPath.close()
                            drawPath(path = litPath, color = litColor)
                        }
                    }
                }

                // Subtle rim
                drawCircle(
                    color = litColor.copy(alpha = 0.55f),
                    radius = moonRadius,
                    center = moonPos,
                    style = Stroke(width = 1.2.dp.toPx())
                )

                if (selectedSolarBody == "MOON") {
                    drawCircle(
                        color = highlightLineColor,
                        radius = moonRadius + 10.dp.toPx(),
                        center = moonPos,
                        style = Stroke(width = 2.dp.toPx())
                    )
                }

                val pct = (moon.state.illuminationFraction * 100.0).roundToInt()
                drawLabel("月球 · ${moon.state.phaseNameZh} $pct%", moonPos.x, moonPos.y + 5.dp.toPx(),
                    starLabelPaint, moonRadius + inset)
            }

            // 2d. Draw Cardinal Compass Marks along Horizon
            for ((label, x, y) in skyScene.cardinalMarks) {
                drawLabel(label, x, y - 8.dp.toPx(), cardinalPaint)
            }

            // 2e. Center Aiming Reticle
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

            // 2f. Directional Finder Arrow for Moon, Sun, or a Constellation
            if (finderEnu != null && finderStatus != FinderStatus.BELOW_HORIZON) {
                if (finderStatus == FinderStatus.LOCKED) {
                    drawCircle(highlightLineColor, reticleR, center, style = Stroke(2.dp.toPx()))
                } else {
                    val dx = finderEnu.dot(activeAttitude.right).toFloat()
                    val dy = -finderEnu.dot(activeAttitude.up).toFloat()
                    val length = hypot(dx, dy)
                    // For an exactly opposite target either direction is valid.
                    val axis = if (length < 1e-5f) Offset(1f, 0f) else Offset(dx, dy) / length
                    val wing = Offset(-axis.y, axis.x) * 6.dp.toPx()
                    val tip = center + axis * (reticleR + 42.dp.toPx())
                    val base = tip - axis * 9.dp.toPx()
                    val stroke = 2.5.dp.toPx()
                    drawLine(highlightLineColor, center + axis * (reticleR + 9.dp.toPx()), tip, stroke, StrokeCap.Round)
                    drawLine(highlightLineColor, base + wing, tip, stroke, StrokeCap.Round)
                    drawLine(highlightLineColor, base - wing, tip, stroke, StrokeCap.Round)
                }
            }
        }

        // Aiming data and actions stay clear of the central reticle.
        Column(
            Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Surface(
                color = cardBg, shape = RoundedCornerShape(20.dp),
                border = BorderStroke(1.dp, colors.outlineVariant)
            ) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            val aimedLabel = when {
                                skyScene.isMoonCentered -> "月球 · ${skyScene.moonState.phaseNameZh}"
                                skyScene.isSunCentered -> "太阳 · 请勿直视"
                                skyScene.centeredStar != null -> "${skyScene.centeredStar.star.nameZh} · ${skyScene.centeredStar.constellationNameZh}"
                                skyScene.centeredConstellation != null -> skyScene.centeredConstellation.nameZh
                                activeAttitude.altitudeDeg < 0 -> "地平线下"
                                else -> if (live) "实景星空" else "模拟星图"
                            }
                            Text(aimedLabel, color = colors.onSurface, style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val dir = AstronomyEngine.compassLabel(activeAttitude.azimuthDeg)
                            Text("$dir %.0f°  ·  仰角 %+.0f°".format(activeAttitude.azimuthDeg, activeAttitude.altitudeDeg),
                                color = accentColor, style = MaterialTheme.typography.labelMedium, maxLines = 1)
                        }
                        IconButton(onClick = { showSearchSheet = true }) {
                            Icon(Icons.Default.Search, "寻星向导", tint = accentColor)
                        }
                        IconButton(onClick = onToggleNightRedMode) {
                            Icon(Icons.Default.RemoveRedEye, if (nightRedMode) "退出红光模式" else "红光护眼",
                                tint = if (nightRedMode) accentColor else colors.onSurfaceVariant)
                        }
                        IconButton(onClick = onManualCheckUpdate) {
                            Icon(Icons.Default.SystemUpdate, "检查更新", tint = colors.onSurfaceVariant)
                        }
                    }
                    HorizontalDivider(Modifier.padding(vertical = 6.dp), color = colors.outlineVariant)
                    Row(Modifier.fillMaxWidth().clickable { showLocationSheet = true }.heightIn(min = 30.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Icon(Icons.Default.LocationOn, "观测地点", Modifier.size(15.dp), tint = accentColor)
                        val place = observerLocation.label.substringBefore(" (").substringBefore("（")
                        Text(place, color = colors.onSurface, style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(if (useSensorTracking) sensorStatus else if (hasSensorHardware) "手动" else "无方向传感器",
                            color = if (useSensorTracking) colors.secondary else colors.onSurfaceVariant,
                            style = MaterialTheme.typography.labelMedium, maxLines = 1)
                        Text("  视场 %.1f°".format(horizontalFovDeg), color = colors.onSurfaceVariant,
                            style = MaterialTheme.typography.labelMedium)
                    }
                }
            }

            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HudChip(if (live) "实景 %.1f×".format(camera.zoomRatio) else "模拟", Icons.Default.Videocam, live) {
                    if (!cameraPermissionGranted) onRequestCameraPermission() else useLiveCamera = !live
                }
                if (hasSensorHardware) {
                    HudChip(if (useSensorTracking) "跟随" else "回正", Icons.Default.Explore, useSensorTracking) {
                        if (useSensorTracking) {
                            manualAzimuth = activeAttitude.azimuthDeg
                            manualAltitude = activeAttitude.altitudeDeg
                            if (live) {
                                simulatedFov = horizontalFovDeg.coerceIn(24f, 95f)
                                useLiveCamera = false
                            }
                        }
                        useSensorTracking = !useSensorTracking
                    }
                }
                HudChip("星座线", Icons.Default.AutoAwesome, showConstellationLines) {
                    showConstellationLines = !showConstellationLines
                }
            }

            if (finderStatus != null) {
                val name = when (guideSolarBody) {
                    "MOON" -> "月球"
                    "SUN" -> "太阳"
                    else -> guideConstellation?.nameZh.orEmpty()
                }
                val instruction = when (finderStatus) {
                    FinderStatus.BELOW_HORIZON -> "已在地平线下"
                    FinderStatus.LOCKED -> "已对准"
                    FinderStatus.IN_VIEW -> "已进入视野，移至准星"
                    FinderStatus.OUT_OF_VIEW -> if (useSensorTracking) "沿箭头转动手机" else "沿箭头方向移动视野"
                }
                Surface(color = cardBg, shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, colors.secondary.copy(alpha = 0.5f))) {
                    Row(Modifier.fillMaxWidth().padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("$name  ·  $instruction", color = colors.secondary, style = MaterialTheme.typography.labelLarge)
                            if (guideSolarBody == "SUN") {
                                Text("请勿直视太阳或使用未滤光的望远镜", color = colors.error, fontSize = 11.sp)
                            }
                        }
                        TextButton(onClick = {
                            guideConstellation = null
                            guideSolarBody = null
                        }) { Text("结束") }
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
            // Selected Moon, Sun, Star, or Constellation Detail Card
            if (selectedSolarBody != null || selectedStar != null || selectedConstellation != null) {
                Surface(
                    color = cardBg,
                    shape = RoundedCornerShape(20.dp),
                    border = BorderStroke(1.dp, highlightLineColor.copy(alpha = 0.7f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.heightIn(max = 230.dp).verticalScroll(rememberScrollState()).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val title = when (selectedSolarBody) {
                                "MOON" -> "月球 · ${skyScene.moonState.phaseNameZh} (${"%.1f%%".format(skyScene.moonState.illuminationFraction * 100.0)})"
                                "SUN" -> "太阳 · Sun"
                                else -> selectedStar?.let {
                                    "${it.star.nameZh} · ${it.star.nameEn} (${it.star.bayer})"
                                } ?: "${selectedConstellation?.nameZh} · ${selectedConstellation?.nameLatin}"
                            }
                            Text(title, color = highlightLineColor, fontWeight = FontWeight.Bold, fontSize = 17.sp, modifier = Modifier.weight(1f))
                            IconButton(
                                onClick = {
                                    selectedSolarBody = null
                                    selectedStar = null
                                    selectedConstellation = null
                                },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(Icons.Default.Close, contentDescription = "关闭", tint = colors.onSurfaceVariant)
                            }
                        }

                        if (selectedSolarBody == "MOON") {
                            val m = skyScene.moonState
                            val dir = AstronomyEngine.compassLabel(m.azimuthDeg)
                            val constSuffix = if (m.constellationNameZh.isNotBlank()) "  |  位于${m.constellationNameZh}" else ""
                            Text(
                                text = "方位：$dir ${"%.1f°".format(m.azimuthDeg)}  |  仰角：${"%+.1f°".format(m.altitudeDeg)}$constSuffix",
                                color = accentColor,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = "赤经 ${"%.2f".format(m.raHours)}h 赤纬 ${"%+.1f°".format(m.decDeg)}  |  月龄 ${"%.1f".format(m.lunarAgeDays)}天  |  距离 ${"%.1f".format(m.distanceKm / 10000.0)}万km  |  视直径 ${"%.2f°".format(m.angularDiameterDeg)}",
                                color = colors.onSurfaceVariant,
                                fontSize = 12.sp
                            )
                        } else if (selectedSolarBody == "SUN") {
                            val s = skyScene.sunState
                            val dir = AstronomyEngine.compassLabel(s.azimuthDeg)
                            val constSuffix = if (s.constellationNameZh.isNotBlank()) "  |  位于${s.constellationNameZh}" else ""
                            Text(
                                text = "方位：$dir ${"%.1f°".format(s.azimuthDeg)}  |  仰角：${"%+.1f°".format(s.altitudeDeg)}$constSuffix",
                                color = accentColor,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = "赤经 ${"%.2f".format(s.raHours)}h 赤纬 ${"%+.1f°".format(s.decDeg)}  |  距离 ${"%.3f".format(s.distanceAu)} AU  |  视直径 ${"%.2f°".format(s.angularDiameterDeg)}",
                                color = colors.onSurfaceVariant,
                                fontSize = 12.sp
                            )
                            if (s.altitudeDeg > -2.0) {
                                Text(
                                    text = "安全提示：请勿用裸眼或未装太阳滤光膜的望远镜直视太阳。",
                                    color = colors.secondary,
                                    fontSize = 12.sp
                                )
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
                                color = colors.onSurfaceVariant,
                                fontSize = 12.sp
                            )
                        }

                        selectedConstellation?.let { c ->
                            Text(
                                text = "【${c.season}】${c.description}",
                                color = colors.onSurfaceVariant,
                                fontSize = 13.sp,
                                lineHeight = 18.sp
                            )
                        }
                    }
                }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (live) {
                    Button(
                        enabled = camera.isReady && !isCapturingFrame,
                        onClick = {
                            isCapturingFrame = true
                            imageCapture.takePicture(
                                ContextCompat.getMainExecutor(context),
                                object : ImageCapture.OnImageCapturedCallback() {
                                    override fun onCaptureSuccess(image: ImageProxy) {
                                        captureScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                                            val bitmap = try {
                                                withContext(Dispatchers.Default) { imageProxyToRotatedBitmap(image) }
                                            } finally {
                                                image.close()
                                                isCapturingFrame = false
                                            }
                                            if (bitmap != null) onCapturedPhotoForSolve(bitmap)
                                            else Toast.makeText(context, "照片读取失败，请重试", Toast.LENGTH_SHORT).show()
                                        }
                                    }

                                    override fun onError(exception: ImageCaptureException) {
                                        isCapturingFrame = false
                                        if (camera.isReady) Toast.makeText(context, "拍照失败，请重试", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            )
                        },
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.weight(1f).heightIn(min = 50.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp)
                    ) {
                        Icon(Icons.Default.PhotoCamera, null, Modifier.size(19.dp))
                        Spacer(Modifier.width(7.dp))
                        Text(when {
                            isCapturingFrame -> "拍摄中…"
                            !camera.isReady -> "准备相机…"
                            else -> "拍照识星"
                        })
                    }
                } else {
                    Button(
                        onClick = { if (cameraPermissionGranted) useLiveCamera = true else onRequestCameraPermission() },
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.weight(1f).heightIn(min = 50.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp)
                    ) {
                        Icon(Icons.Default.Videocam, null, Modifier.size(19.dp))
                        Spacer(Modifier.width(7.dp))
                        Text(if (cameraPermissionGranted) "开启实景" else "授权相机")
                    }
                }
                OutlinedButton(
                    onClick = onNavigateToPhotoRecognition,
                    colors = ButtonDefaults.outlinedButtonColors(containerColor = cardBg),
                    border = BorderStroke(1.dp, colors.outlineVariant),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.weight(1f).heightIn(min = 50.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp)
                ) {
                    Icon(Icons.Default.AddPhotoAlternate, null, Modifier.size(19.dp))
                    Spacer(Modifier.width(7.dp))
                    Text("相册识星")
                }
            }
        }

        if (showSearchSheet) {
            ModalBottomSheet(
                onDismissRequest = { showSearchSheet = false },
                containerColor = colors.surface, contentColor = colors.onSurface
            ) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
                    Text("寻星向导", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text("按当前观测点计算，星座以中心位置为准", color = colors.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 8.dp))
                    LazyColumn(
                        modifier = Modifier.heightIn(max = 480.dp),
                        contentPadding = PaddingValues(bottom = 20.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        item {
                            val moon = skyScene.moonState
                            FinderRow("月球 · ${moon.phaseNameZh} ${(moon.illuminationFraction * 100).roundToInt()}%",
                                moon.enu, Icons.Default.NightsStay) {
                                guideSolarBody = "MOON"
                                guideConstellation = null
                                showSearchSheet = false
                            }
                        }
                        item {
                            FinderRow("太阳 · 请勿直视", skyScene.sunState.enu, Icons.Default.WbSunny) {
                                guideSolarBody = "SUN"
                                guideConstellation = null
                                showSearchSheet = false
                            }
                        }
                        items(StarCatalog.constellations, key = { it.id }) { c ->
                            FinderRow("${c.nameZh} · ${c.nameLatin}", centerOf(c), Icons.Default.AutoAwesome, c.season) {
                                guideSolarBody = null
                                guideConstellation = c
                                showSearchSheet = false
                            }
                        }
                    }
                }
            }
        }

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
                containerColor = colors.surface, contentColor = colors.onSurface
            ) {
                LazyColumn(
                    contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    item {
                        Text("观测地点", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text(observerLocation.label, color = colors.primary, style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(top = 8.dp))
                        Text(locationStatus, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(vertical = 6.dp))
                    }
                    item {
                        LocationRow("自动定位", !isManualLocation, Icons.Default.MyLocation) {
                            onUseAutomaticLocation()
                        }
                    }
                    items(presetCities) { loc ->
                        val selected = isManualLocation && loc.latitudeDeg == observerLocation.latitudeDeg &&
                            loc.longitudeDeg == observerLocation.longitudeDeg
                        LocationRow(loc.label, selected, Icons.Default.LocationOn) {
                            onSelectObserverLocation(loc)
                            showLocationSheet = false
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LocationRow(label: String, selected: Boolean, icon: ImageVector, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(onClick = onClick, shape = RoundedCornerShape(14.dp),
        color = if (selected) colors.primaryContainer else colors.surfaceContainer) {
        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(icon, null, Modifier.size(18.dp), tint = if (selected) colors.primary else colors.onSurfaceVariant)
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            if (selected) Icon(Icons.Default.Check, "当前选择", Modifier.size(18.dp), tint = colors.primary)
        }
    }
}

@Composable
private fun FinderRow(label: String, target: Vec3, icon: ImageVector, season: String = "", onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val (az, alt) = AstronomyEngine.enuToAzAlt(target)
    val visible = target.z >= 0
    Surface(onClick = onClick, enabled = visible, color = colors.surfaceContainer, shape = RoundedCornerShape(14.dp)) {
        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(icon, null, Modifier.size(20.dp), tint = if (visible) colors.secondary else colors.outline)
            Column(Modifier.weight(1f)) {
                Text(label, color = if (visible) colors.onSurface else colors.onSurfaceVariant,
                    style = MaterialTheme.typography.titleSmall)
                val altitude = if (visible) "仰角 %+.1f°".format(alt) else "地平线下 %.1f°".format(-alt)
                val suffix = if (season.isBlank()) "" else " · $season"
                Text("${AstronomyEngine.compassLabel(az)} %.0f° · $altitude$suffix".format(az),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (visible) colors.primary else colors.onSurfaceVariant)
            }
            if (visible) Icon(Icons.Default.ChevronRight, "开始引导", tint = colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun HudChip(label: String, icon: ImageVector, active: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick, shape = CircleShape,
        color = if (active) colors.primaryContainer.copy(alpha = 0.94f) else colors.surface.copy(alpha = 0.94f),
        contentColor = if (active) colors.onPrimaryContainer else colors.onSurfaceVariant,
        border = BorderStroke(1.dp, if (active) colors.primary.copy(alpha = 0.3f) else colors.outlineVariant)
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Icon(icon, null, Modifier.size(15.dp))
            Text(label, style = MaterialTheme.typography.labelMedium)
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
