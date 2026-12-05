package com.starlens.ar.ui

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.starlens.ar.recognition.*
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

@Composable
fun PhotoRecognitionScreen(
    incomingCapturedBitmap: Bitmap?,
    onConsumedIncomingBitmap: () -> Unit,
    nightRedMode: Boolean,
    onBackToArCamera: () -> Unit,
    onManualCheckUpdate: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var currentBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var currentExifFov by remember { mutableStateOf<Double?>(null) }
    var solveResult by remember { mutableStateOf<PhotoSolveResult?>(null) }
    var isAnalyzing by remember { mutableStateOf(false) }
    var solveProgress by remember { mutableStateOf<SolveProgress?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    var selectedFovPresetId by remember { mutableStateOf(FovRangeOption.AUTO.id) }
    var customFovDeg by remember { mutableDoubleStateOf(62.0) }
    var customSliderPos by remember { mutableFloatStateOf(FovRangeOption.fovToSliderPosition(62.0)) }

    val activeFovOption = remember(selectedFovPresetId, customFovDeg) {
        if (selectedFovPresetId == "custom") {
            FovRangeOption.custom(customFovDeg)
        } else {
            FovRangeOption.presets.find { it.id == selectedFovPresetId } ?: FovRangeOption.AUTO
        }
    }

    var showConstellationLines by remember { mutableStateOf(true) }
    var showStarLabels by remember { mutableStateOf(true) }
    var showAllStarRings by remember { mutableStateOf(true) }
    var showFieldDots by remember { mutableStateOf(false) }

    var highlightedStarId by remember { mutableStateOf<String?>(null) }
    var isSavingImage by remember { mutableStateOf(false) }
    var selectedConstellationFilter by remember { mutableStateOf<String?>(null) } // null = All constellations

    val accentColor = if (nightRedMode) Color(0xFFFF5252) else Color(0xFF64D2FF)
    val goldColor = if (nightRedMode) Color(0xFFFF8A80) else Color(0xFFFFD573)
    val surfaceBg = if (nightRedMode) Color(0xFF140305) else Color(0xFF0B1428)

    fun reSolveCurrentPhoto(option: FovRangeOption) {
        val bmp = currentBitmap ?: return
        scope.launch {
            isAnalyzing = true
            solveProgress = SolveProgress(0.02f, "正在准备识别...", emptyList(), 5.0)
            errorMessage = null
            highlightedStarId = null
            selectedConstellationFilter = null
            runCatching {
                PhotoRecognitionRepository.analyzeBitmap(bmp, currentExifFov, option) { solveProgress = it }
            }.onSuccess { r ->
                solveResult = r
            }.onFailure { e ->
                errorMessage = e.message ?: "重新解算失败"
            }
            isAnalyzing = false
            solveProgress = null
        }
    }

    fun analyzeGalleryUri(uri: Uri) {
        scope.launch {
            isAnalyzing = true
            solveProgress = SolveProgress(0.02f, "正在准备识别...", emptyList(), 5.0)
            errorMessage = null
            highlightedStarId = null
            selectedConstellationFilter = null
            runCatching {
                PhotoRecognitionRepository.analyzeUri(context, uri, activeFovOption) { solveProgress = it }
            }.onSuccess { loaded ->
                currentBitmap = loaded.displayBitmap
                currentExifFov = loaded.exifHorizontalFovDeg
                solveResult = loaded.result
            }.onFailure { e ->
                errorMessage = e.message ?: "读取或解析星空图片失败"
            }
            isAnalyzing = false
            solveProgress = null
        }
    }

    fun analyzePreset(preset: SampleStarPhotoGenerator.SamplePreset) {
        scope.launch {
            isAnalyzing = true
            solveProgress = SolveProgress(0.02f, "正在准备识别...", emptyList(), 5.0)
            errorMessage = null
            highlightedStarId = null
            selectedConstellationFilter = null
            // Reset to AUTO if locked to an incompatible FOV preset so sample presets always showcase smoothly
            val opt = if (selectedFovPresetId == FovRangeOption.AUTO.id ||
                preset.horizontalFovDeg in activeFovOption.minFovDeg..activeFovOption.maxFovDeg
            ) {
                activeFovOption
            } else {
                selectedFovPresetId = FovRangeOption.AUTO.id
                FovRangeOption.AUTO
            }
            runCatching {
                PhotoRecognitionRepository.analyzeSamplePreset(preset, opt) { solveProgress = it }
            }.onSuccess { loaded ->
                currentBitmap = loaded.displayBitmap
                currentExifFov = null
                solveResult = loaded.result
            }.onFailure { e ->
                errorMessage = e.message ?: "样张识别失败"
            }
            isAnalyzing = false
            solveProgress = null
        }
    }

    LaunchedEffect(incomingCapturedBitmap) {
        if (incomingCapturedBitmap != null) {
            isAnalyzing = true
            solveProgress = SolveProgress(0.02f, "正在准备识别...", emptyList(), 5.0)
            errorMessage = null
            highlightedStarId = null
            selectedConstellationFilter = null
            currentBitmap = incomingCapturedBitmap
            currentExifFov = null
            val res = PhotoRecognitionRepository.analyzeBitmap(incomingCapturedBitmap, null, activeFovOption) { solveProgress = it }
            solveResult = res
            isAnalyzing = false
            solveProgress = null
            onConsumedIncomingBitmap()
        }
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri != null) analyzeGalleryUri(uri)
    }

    val fallbackFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) analyzeGalleryUri(uri)
    }

    val res = solveResult
    val filteredStarList = remember(res, selectedConstellationFilter) {
        if (res == null) emptyList()
        else if (selectedConstellationFilter == null) res.identifiedStars
        else res.identifiedStars.filter { it.constellation.id == selectedConstellationFilter }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(if (nightRedMode) Color(0xFF080102) else Color(0xFF050914))
            .statusBarsPadding(),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // ==================== 1. Clean Header & Upload Button ====================
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "照片识星",
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
                IconButton(
                    onClick = onManualCheckUpdate,
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        Icons.Default.SystemUpdate,
                        contentDescription = "检查更新",
                        tint = accentColor
                    )
                }
            }
        }

        item {
            Button(
                onClick = {
                    runCatching {
                        photoPickerLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    }.onFailure {
                        fallbackFileLauncher.launch("image/*")
                    }
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = accentColor,
                    contentColor = Color(0xFF041424)
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp)
            ) {
                Icon(Icons.Default.UploadFile, contentDescription = null, modifier = Modifier.size(19.dp))
                Spacer(Modifier.width(8.dp))
                Text("上传星空照片", fontWeight = FontWeight.Bold, fontSize = 14.sp)
            }
        }

        // ==================== 1b. Two-Row FOV Mode Selector (No Horizontal Scroll) ====================
        item {
            Surface(
                color = surfaceBg,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, accentColor.copy(alpha = 0.22f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "视场设定",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White.copy(alpha = 0.85f)
                        )
                        Text(
                            text = activeFovOption.subtitle,
                            fontSize = 11.sp,
                            color = accentColor
                        )
                    }

                    val selectPreset: (FovRangeOption) -> Unit = { opt ->
                        selectedFovPresetId = opt.id
                        if (currentBitmap != null && !isAnalyzing) {
                            reSolveCurrentPhoto(opt)
                        }
                    }

                    val isCustom = selectedFovPresetId == "custom"

                    // Row 1 (视场由大到小): 自动盲解 | 超广角 | 手机主摄
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FovGridButton(
                            label = FovRangeOption.AUTO.label,
                            active = selectedFovPresetId == FovRangeOption.AUTO.id,
                            accent = accentColor,
                            modifier = Modifier.weight(1f),
                            onClick = { selectPreset(FovRangeOption.AUTO) }
                        )
                        FovGridButton(
                            label = FovRangeOption.ULTRA_WIDE.label,
                            active = selectedFovPresetId == FovRangeOption.ULTRA_WIDE.id,
                            accent = goldColor,
                            modifier = Modifier.weight(1f),
                            onClick = { selectPreset(FovRangeOption.ULTRA_WIDE) }
                        )
                        FovGridButton(
                            label = FovRangeOption.PHONE_MAIN.label,
                            active = selectedFovPresetId == FovRangeOption.PHONE_MAIN.id,
                            accent = goldColor,
                            modifier = Modifier.weight(1f),
                            onClick = { selectPreset(FovRangeOption.PHONE_MAIN) }
                        )
                    }

                    // Row 2 (视场由大到小): 标准/人像 | 长焦深空 | 自定义视场
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FovGridButton(
                            label = FovRangeOption.STANDARD.label,
                            active = selectedFovPresetId == FovRangeOption.STANDARD.id,
                            accent = goldColor,
                            modifier = Modifier.weight(1f),
                            onClick = { selectPreset(FovRangeOption.STANDARD) }
                        )
                        FovGridButton(
                            label = FovRangeOption.TELEPHOTO.label,
                            active = selectedFovPresetId == FovRangeOption.TELEPHOTO.id,
                            accent = goldColor,
                            modifier = Modifier.weight(1f),
                            onClick = { selectPreset(FovRangeOption.TELEPHOTO) }
                        )
                        FovGridButton(
                            label = if (isCustom) "自定义 ${FovRangeOption.formatFovDeg(customFovDeg)}" else "自定义视场",
                            active = isCustom,
                            accent = goldColor,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                selectedFovPresetId = "custom"
                                if (currentBitmap != null && !isAnalyzing) {
                                    reSolveCurrentPhoto(FovRangeOption.custom(customFovDeg))
                                }
                            }
                        )
                    }

                    if (isCustom) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    text = FovRangeOption.formatFovDeg(customFovDeg),
                                    fontSize = 13.sp,
                                    color = goldColor,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.width(46.dp)
                                )
                                Slider(
                                    value = customSliderPos,
                                    onValueChange = { pos ->
                                        customSliderPos = pos
                                        customFovDeg = FovRangeOption.sliderPositionToFov(pos)
                                    },
                                    onValueChangeFinished = {
                                        customSliderPos = FovRangeOption.fovToSliderPosition(customFovDeg)
                                        if (currentBitmap != null && !isAnalyzing) {
                                            reSolveCurrentPhoto(FovRangeOption.custom(customFovDeg))
                                        }
                                    },
                                    valueRange = 0f..1f,
                                    colors = SliderDefaults.colors(
                                        thumbColor = goldColor,
                                        activeTrackColor = goldColor
                                    ),
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 56.dp, end = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                listOf("0°", "3°", "12°", "38°", "115°").forEach { tick ->
                                    Text(
                                        text = tick,
                                        fontSize = 10.sp,
                                        color = Color.White.copy(alpha = 0.45f)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // ==================== 2. Compact Sample Presets ====================
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "样张",
                    fontSize = 12.sp,
                    color = Color.White.copy(alpha = 0.6f)
                )
                LazyRow(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(SampleStarPhotoGenerator.presets) { preset ->
                        FilterPill(
                            label = preset.title,
                            active = false,
                            accent = accentColor,
                            onClick = { analyzePreset(preset) }
                        )
                    }
                }
            }
        }

        // ==================== 3. Loading Progress Bar + Traversed FOV & ETA ====================
        if (isAnalyzing) {
            item {
                val prog = solveProgress ?: SolveProgress(0.05f, "正在遍历视场并评估最可能星图...", emptyList(), 5.0)
                val pct = (prog.fraction * 100f).toInt().coerceIn(0, 100)
                val etaText = when {
                    prog.estimatedRemainingSec < 0.8 -> "即将完成"
                    prog.estimatedRemainingSec < 10.0 -> "约 ${"%.1f".format(prog.estimatedRemainingSec)} 秒"
                    else -> "约 ${prog.estimatedRemainingSec.toInt()} 秒"
                }

                Surface(
                    color = surfaceBg,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, accentColor.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = prog.currentStageLabel,
                                color = Color.White,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "$pct% · 预计 $etaText",
                                color = goldColor,
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp
                            )
                        }

                        LinearProgressIndicator(
                            progress = { prog.fraction.coerceIn(0f, 1f) },
                            color = accentColor,
                            trackColor = Color.White.copy(alpha = 0.14f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(CircleShape)
                        )

                        if (prog.completedRanges.isNotEmpty()) {
                            Text(
                                text = "已遍历：${prog.completedRanges.joinToString(" ✓  ·  ")} ✓",
                                color = accentColor.copy(alpha = 0.88f),
                                fontSize = 11.sp
                            )
                        }
                    }
                }
            }
        }

        errorMessage?.let { err ->
            item {
                Surface(
                    color = Color(0xFF2B1016),
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, Color(0xFFFF6E6E)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(text = err, color = Color(0xFFFFB4AB), fontSize = 13.sp, modifier = Modifier.padding(14.dp))
                }
            }
        }

        // ==================== 4. Zoomable Annotated HD Star Photo Viewer ====================
        val bmp = currentBitmap
        if (bmp != null && res != null && !isAnalyzing) {
            item {
                ZoomableAnnotatedStarPhotoCard(
                    bitmap = bmp,
                    result = res,
                    showConstellationLines = showConstellationLines,
                    showStarLabels = showStarLabels,
                    showAllStarRings = showAllStarRings,
                    showFieldDots = showFieldDots,
                    highlightedStarId = highlightedStarId,
                    highlightedConstellationId = selectedConstellationFilter,
                    accentColor = accentColor,
                    goldColor = goldColor,
                    surfaceBg = surfaceBg,
                    onToggleLines = { showConstellationLines = !showConstellationLines },
                    onToggleLabels = { showStarLabels = !showStarLabels },
                    onToggleAllRings = { showAllStarRings = !showAllStarRings },
                    onToggleFieldDots = { showFieldDots = !showFieldDots },
                    isSavingImage = isSavingImage,
                    onSaveAnnotatedImage = {
                        if (!isSavingImage) {
                            scope.launch {
                                isSavingImage = true
                                val opts = ExportOverlayOptions(
                                    showConstellationLines = showConstellationLines,
                                    showStarLabels = showStarLabels,
                                    showAllStarRings = showAllStarRings,
                                    showFieldDots = showFieldDots,
                                    highlightedStarId = highlightedStarId,
                                    highlightedConstellationId = selectedConstellationFilter,
                                    accentColorArgb = accentColor.toArgb(),
                                    goldColorArgb = goldColor.toArgb()
                                )
                                runCatching {
                                    AnnotatedStarImageExporter.saveAnnotatedImageToGallery(context, bmp, res, opts)
                                }.onSuccess { saved ->
                                    val msg = if (res.isSolved && showStarLabels) {
                                        "已保存至相册 (${saved.displayPath})，共标注 ${saved.labeledStarCount} 颗恒星"
                                    } else {
                                        "已保存至相册：${saved.displayPath}"
                                    }
                                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                }.onFailure { e ->
                                    Toast.makeText(context, "保存图片失败：${e.localizedMessage ?: "未知错误"}", Toast.LENGTH_LONG).show()
                                }
                                isSavingImage = false
                            }
                        }
                    },
                    onSelectStar = { starId ->
                        highlightedStarId = if (highlightedStarId == starId) null else starId
                    }
                )
            }

            // ==================== 5. Solve Status & Interactive Constellation Filter Bar ====================
            item {
                Surface(
                    color = surfaceBg,
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(
                        1.dp,
                        if (res.isSolved) accentColor.copy(alpha = 0.45f) else Color(0xFFFF8A80).copy(alpha = 0.5f)
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = if (res.isSolved) Icons.Default.Verified else Icons.Default.Info,
                                    contentDescription = null,
                                    tint = if (res.isSolved) goldColor else Color(0xFFFF8A80),
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = if (res.isSolved) "识别成功 · ${res.confidencePercent}%" else "未能匹配星图",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 15.sp,
                                    color = Color.White
                                )
                            }
                            if (res.isSolved) {
                                Text(
                                    text = "视场 ${"%.1f°".format(res.horizontalFovDeg)}",
                                    fontSize = 12.sp,
                                    color = accentColor,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }

                        Text(
                            text = res.statusMessage,
                            fontSize = 13.sp,
                            color = Color.White.copy(alpha = 0.90f),
                            lineHeight = 18.sp
                        )

                        if (res.isSolved) {
                            Text(
                                text = "RA ${"%.2f".format(res.centerRaHours)}h · Dec ${"%+.2f°".format(res.centerDecDeg)} · V≤${"%.1f".format(res.catalogDepthMag)} · ${res.detectedBlobCount} 星点",
                                fontSize = 12.sp,
                                color = Color.White.copy(alpha = 0.68f)
                            )

                            if (res.constellationsSummary.isNotEmpty()) {
                                HorizontalDivider(color = Color.White.copy(alpha = 0.1f))
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    item {
                                        val isAll = selectedConstellationFilter == null
                                        Surface(
                                            color = if (isAll) goldColor.copy(alpha = 0.25f) else accentColor.copy(alpha = 0.10f),
                                            shape = RoundedCornerShape(10.dp),
                                            border = BorderStroke(1.dp, if (isAll) goldColor else accentColor.copy(alpha = 0.35f)),
                                            modifier = Modifier.clickable { selectedConstellationFilter = null }
                                        ) {
                                            Text(
                                                text = "全部星座 (${res.identifiedStars.size}颗)",
                                                fontSize = 12.sp,
                                                color = if (isAll) goldColor else Color.White,
                                                fontWeight = FontWeight.Bold,
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                            )
                                        }
                                    }
                                    items(res.constellationsSummary) { (constellation, count) ->
                                        val isSelected = selectedConstellationFilter == constellation.id
                                        Surface(
                                            color = if (isSelected) goldColor.copy(alpha = 0.25f) else accentColor.copy(alpha = 0.14f),
                                            shape = RoundedCornerShape(10.dp),
                                            border = BorderStroke(1.dp, if (isSelected) goldColor else accentColor.copy(alpha = 0.45f)),
                                            modifier = Modifier.clickable {
                                                selectedConstellationFilter = if (isSelected) null else constellation.id
                                            }
                                        ) {
                                            Text(
                                                text = "${constellation.nameZh} · $count 颗",
                                                fontSize = 12.sp,
                                                color = if (isSelected) goldColor else Color.White,
                                                fontWeight = FontWeight.Medium,
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // ==================== 6. Detailed List of Identified Stars & Their Constellations ====================
            if (filteredStarList.isNotEmpty()) {
                item {
                    val filterTitle = selectedConstellationFilter?.let { cid ->
                        val cname = res.constellationsSummary.find { it.first.id == cid }?.first?.nameZh ?: cid
                        "$cname (${filteredStarList.size})"
                    } ?: "识别恒星 (${filteredStarList.size})"

                    Text(
                        text = filterTitle,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }

                items(filteredStarList, key = { it.star.id }) { item ->
                    val isSelected = highlightedStarId == item.star.id
                    Surface(
                        color = if (isSelected) Color(0xFF1A2B52) else surfaceBg,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(
                            1.dp,
                            if (isSelected) goldColor else Color.White.copy(alpha = 0.12f)
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                highlightedStarId = if (isSelected) null else item.star.id
                            }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(11.dp)
                                        .clip(CircleShape)
                                        .background(item.star.displayColor)
                                )
                                Spacer(Modifier.width(10.dp))
                                Column {
                                    val titleLine = buildString {
                                        append(item.star.nameZh)
                                        if (item.star.nameEn.isNotBlank() && item.star.nameEn != item.star.nameZh) {
                                            append(" · ").append(item.star.nameEn)
                                        }
                                        if (item.star.bayer.isNotBlank() && item.star.bayer != item.star.nameZh && item.star.bayer != item.star.tycId) {
                                            append(" (").append(item.star.bayer).append(")")
                                        }
                                    }
                                    Text(
                                        text = titleLine,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color.White
                                    )
                                    val codeBadge = if (item.star.hasTraditionalChineseName) "${item.star.tycId} · " else ""
                                    Text(
                                        text = "${codeBadge}视星等 ${"%.2f".format(item.star.magnitude)} · ${item.star.spectralLabel} · 偏差 ${"%.1f".format(item.pixelErrorPx)}px",
                                        fontSize = 11.sp,
                                        color = Color.White.copy(alpha = 0.72f)
                                    )
                                }
                            }

                            Spacer(Modifier.width(8.dp))

                            Surface(
                                color = goldColor.copy(alpha = 0.18f),
                                shape = RoundedCornerShape(8.dp),
                                border = BorderStroke(1.dp, goldColor.copy(alpha = 0.6f))
                            ) {
                                Text(
                                    text = item.constellation.nameZh,
                                    color = goldColor,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.sp,
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
                                )
                            }
                        }
                    }
                }
            }

            // ==================== 7. Additional >6.0 Mag Faint Field Stars Constellation Localization ====================
            if (res.isSolved && res.fieldStars.isNotEmpty()) {
                item {
                    Surface(
                        color = surfaceBg,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.1f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            val groupedField = res.fieldStars.groupingBy { it.constellation.nameZh }.eachCount()
                            val summaryText = groupedField.entries
                                .sortedByDescending { it.value }
                                .joinToString("、") { "${it.key} (${it.value}颗)" }
                            Text(
                                text = "其余 ${res.fieldStars.size} 颗 6 等以下微弱暗星天区归属",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = accentColor
                            )
                            Text(
                                text = "通过盲解天球变换矩阵精确定位，画面中其余超暗背景恒星分别位于：$summaryText。可开启上方【微弱暗星】开关或双指放大星图查看细节。",
                                fontSize = 12.sp,
                                color = Color.White.copy(alpha = 0.75f),
                                lineHeight = 17.sp
                            )
                        }
                    }
                }
            }
        } else if (!isAnalyzing) {
            item {
                Surface(
                    color = surfaceBg,
                    shape = RoundedCornerShape(20.dp),
                    border = BorderStroke(1.dp, accentColor.copy(alpha = 0.28f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.ImageSearch,
                            contentDescription = null,
                            tint = accentColor.copy(alpha = 0.85f),
                            modifier = Modifier.size(36.dp)
                        )
                        Text(
                            text = "上传星空照片，自动识别恒星与星座",
                            fontSize = 14.sp,
                            color = Color.White.copy(alpha = 0.78f)
                        )
                    }
                }
            }
        }

        item { Spacer(Modifier.height(24.dp)) }
    }
}

/**
 * Interactive 1x~6x Pinch-Zoomable Star-Photo Viewer with Smart Label Collision Avoidance!
 * As user zooms in, fainter stars dynamically reveal non-overlapping labels so even 100+ star photos remain crystal clear.
 */
@Composable
private fun ZoomableAnnotatedStarPhotoCard(
    bitmap: Bitmap,
    result: PhotoSolveResult,
    showConstellationLines: Boolean,
    showStarLabels: Boolean,
    showAllStarRings: Boolean,
    showFieldDots: Boolean,
    highlightedStarId: String?,
    highlightedConstellationId: String?,
    accentColor: Color,
    goldColor: Color,
    surfaceBg: Color,
    onToggleLines: () -> Unit,
    onToggleLabels: () -> Unit,
    onToggleAllRings: () -> Unit,
    onToggleFieldDots: () -> Unit,
    isSavingImage: Boolean,
    onSaveAnnotatedImage: () -> Unit,
    onSelectStar: (String) -> Unit
) {
    val imageBitmap = remember(bitmap) { bitmap.asImageBitmap() }
    val aspectRatio = remember(bitmap) {
        (bitmap.width.toFloat() / bitmap.height.toFloat()).coerceIn(0.55f, 1.85f)
    }

    var zoomScale by remember(bitmap) { mutableFloatStateOf(1f) }
    var panOffset by remember(bitmap) { mutableStateOf(Offset.Zero) }

    val starTextPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            textSize = 24f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setShadowLayer(7f, 0f, 1.5f, android.graphics.Color.BLACK)
        }
    }
    val constTextPaint = remember(goldColor) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = goldColor.toArgb()
            textSize = 31f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
            setShadowLayer(9f, 0f, 2f, android.graphics.Color.BLACK)
        }
    }

    Surface(
        color = surfaceBg,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, accentColor.copy(alpha = 0.4f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // Top Overlay Filter Pills + Fixed Download/Save Button
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                LazyRow(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    item { FilterPill("星座连线", showConstellationLines, accentColor, onToggleLines) }
                    item { FilterPill("星名标注", showStarLabels, accentColor, onToggleLabels) }
                    item { FilterPill("全部星圈(${result.identifiedStars.size})", showAllStarRings, accentColor, onToggleAllRings) }
                    item { FilterPill("微弱暗星", showFieldDots, accentColor, onToggleFieldDots) }
                    if (zoomScale > 1.05f) {
                        item {
                            FilterPill(
                                label = "复位 ${"%.1fx".format(zoomScale)}",
                                active = true,
                                accent = goldColor,
                                onClick = {
                                    zoomScale = 1f
                                    panOffset = Offset.Zero
                                }
                            )
                        }
                    }
                }

                Surface(
                    color = goldColor.copy(alpha = if (isSavingImage) 0.12f else 0.22f),
                    shape = CircleShape,
                    border = BorderStroke(1.dp, goldColor.copy(alpha = 0.85f)),
                    modifier = Modifier.clickable(enabled = !isSavingImage, onClick = onSaveAnnotatedImage)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Download,
                            contentDescription = "保存图片",
                            tint = goldColor,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = if (isSavingImage) "保存中" else "保存",
                            fontSize = 11.sp,
                            color = goldColor,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            // Zoomable Viewport Box
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(aspectRatio)
                    .clip(RoundedCornerShape(12.dp))
                    .clipToBounds()
                    .background(Color.Black)
                    .pointerInput(result) {
                        detectTransformGestures { centroid, pan, zoom, _ ->
                            val oldScale = zoomScale
                            val newScale = (oldScale * zoom).coerceIn(1f, 6f)
                            zoomScale = newScale

                            if (newScale <= 1.01f) {
                                panOffset = Offset.Zero
                            } else {
                                // Zoom around pinch centroid + apply pan, clamped to viewport bounds
                                val center = Offset(size.width * 0.5f, size.height * 0.5f)
                                val scaleRatio = newScale / oldScale
                                val rawOffset = (panOffset + centroid - center) * scaleRatio - (centroid - center) + pan
                                val maxX = (size.width * (newScale - 1f)) * 0.5f
                                val maxY = (size.height * (newScale - 1f)) * 0.5f
                                panOffset = Offset(
                                    rawOffset.x.coerceIn(-maxX, maxX),
                                    rawOffset.y.coerceIn(-maxY, maxY)
                                )
                            }
                        }
                    }
                    .pointerInput(result, zoomScale, panOffset) {
                        detectTapGestures(
                            onDoubleTap = { tap ->
                                if (zoomScale > 1.5f) {
                                    zoomScale = 1f
                                    panOffset = Offset.Zero
                                } else {
                                    val targetScale = 2.8f
                                    val center = Offset(size.width * 0.5f, size.height * 0.5f)
                                    val raw = (center - tap) * (targetScale - 1f)
                                    val maxX = (size.width * (targetScale - 1f)) * 0.5f
                                    val maxY = (size.height * (targetScale - 1f)) * 0.5f
                                    zoomScale = targetScale
                                    panOffset = Offset(raw.x.coerceIn(-maxX, maxX), raw.y.coerceIn(-maxY, maxY))
                                }
                            },
                            onTap = { tap ->
                                if (!result.isSolved) return@detectTapGestures
                                // Convert screen tap back into unzoomed image coordinates [0..width, 0..height]
                                val cx = size.width * 0.5f
                                val cy = size.height * 0.5f
                                val imgX = (tap.x - cx - panOffset.x) / zoomScale + cx
                                val imgY = (tap.y - cy - panOffset.y) / zoomScale + cy

                                var bestId: String? = null
                                var bestDist = 32.dp.toPx() / zoomScale
                                for (item in result.identifiedStars) {
                                    val sx = item.normX * size.width
                                    val sy = item.normY * size.height
                                    val d = hypot(sx - imgX, sy - imgY)
                                    if (d < bestDist) {
                                        bestDist = d
                                        bestId = item.star.id
                                    }
                                }
                                if (bestId != null) {
                                    onSelectStar(bestId)
                                }
                            }
                        )
                    }
            ) {
                // Underlying starry sky photo scaled/translated by hardware graphicsLayer
                Image(
                    bitmap = imageBitmap,
                    contentDescription = "已上传的星空照片",
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = zoomScale
                            scaleY = zoomScale
                            translationX = panOffset.x
                            translationY = panOffset.y
                        }
                )

                // Screen-space precision vector overlay (draws crisp 1px rings & non-overlapping text at ANY zoom level!)
                Canvas(modifier = Modifier.fillMaxSize()) {
                    if (!result.isSolved) return@Canvas

                    val w = size.width
                    val h = size.height
                    val cx = w * 0.5f
                    val cy = h * 0.5f

                    fun toScreen(normX: Float, normY: Float): Offset {
                        val ix = normX * w
                        val iy = normY * h
                        return Offset(
                            x = (ix - cx) * zoomScale + cx + panOffset.x,
                            y = (iy - cy) * zoomScale + cy + panOffset.y
                        )
                    }

                    val occupiedRects = ArrayList<RectF>(96)

                    // 1. Draw Constellation Stick-Figure Lines & Constellation Labels
                    if (showConstellationLines) {
                        for (overlay in result.constellationOverlays) {
                            val isConstActive = highlightedConstellationId == null ||
                                highlightedConstellationId == overlay.constellation.id
                            val alphaMul = if (isConstActive) 1f else 0.28f
                            val lineCol = if (highlightedConstellationId == overlay.constellation.id) goldColor else accentColor

                            for ((a, b) in overlay.segments) {
                                val p1 = toScreen(a.first, a.second)
                                val p2 = toScreen(b.first, b.second)
                                drawLine(
                                    color = lineCol.copy(alpha = 0.22f * alphaMul),
                                    start = p1,
                                    end = p2,
                                    strokeWidth = 4.5.dp.toPx(),
                                    cap = StrokeCap.Round
                                )
                                drawLine(
                                    color = lineCol.copy(alpha = 0.85f * alphaMul),
                                    start = p1,
                                    end = p2,
                                    strokeWidth = 1.6.dp.toPx(),
                                    cap = StrokeCap.Round
                                )
                            }

                            val lblPos = toScreen(overlay.labelNormX, overlay.labelNormY)
                            if (lblPos.x in 10f..(w - 10f) && lblPos.y in 24f..(h - 10f) && isConstActive) {
                                val title = "【${overlay.constellation.nameZh}】"
                                constTextPaint.color = goldColor.copy(alpha = 0.95f).toArgb()
                                val tw = constTextPaint.measureText(title)
                                val ty = lblPos.y - 12.dp.toPx()
                                val rect = RectF(lblPos.x - tw * 0.5f - 4f, ty - 30f, lblPos.x + tw * 0.5f + 4f, ty + 6f)
                                occupiedRects.add(rect)
                                drawContext.canvas.nativeCanvas.drawText(title, lblPos.x, ty, constTextPaint)
                            }
                        }
                    }

                    // 2. Optional faint >6.0 mag field stars
                    if (showFieldDots) {
                        for (fs in result.fieldStars) {
                            val pos = toScreen(fs.normX, fs.normY)
                            if (pos.x !in -10f..(w + 10f) || pos.y !in -10f..(h + 10f)) continue
                            drawCircle(
                                color = Color(0x8880D8FF),
                                radius = 4.dp.toPx(),
                                center = pos,
                                style = Stroke(width = 1.dp.toPx())
                            )
                        }
                    }

                    // 3. Draw Identified Stars (Selected -> Named Bright -> Faint Tycho-2 so Smart Label Placement prioritizes named stars!)
                    val orderedStars = result.identifiedStars.sortedWith(
                        compareByDescending<IdentifiedPhotoStar> { it.star.id == highlightedStarId }
                            .thenByDescending { it.star.hasTraditionalChineseName && it.star.magnitude <= 4.5f }
                            .thenBy { it.star.magnitude }
                    )

                    // Progressive magnitude depth for labels as user zooms in (revealing TYC codes at high zoom!)
                    val labelMagCutoff = when {
                        zoomScale >= 4.2f -> 9.8f
                        zoomScale >= 2.8f -> 7.6f
                        zoomScale >= 1.8f -> 5.8f
                        zoomScale >= 1.3f -> 4.7f
                        else -> 3.9f
                    }

                    for (item in orderedStars) {
                        val isConstMatch = highlightedConstellationId == null ||
                            highlightedConstellationId == item.constellation.id
                        val isHighlighted = item.star.id == highlightedStarId

                        if (!showAllStarRings && item.star.magnitude > 4.5f && !isHighlighted) continue

                        val pos = toScreen(item.normX, item.normY)
                        if (pos.x !in -24f..(w + 24f) || pos.y !in -24f..(h + 24f)) continue

                        val ringRadius = when {
                            isHighlighted -> 13.dp.toPx()
                            item.star.magnitude <= 2.2f -> 9.dp.toPx()
                            item.star.magnitude <= 4.0f -> 6.8.dp.toPx()
                            item.star.magnitude <= 6.2f -> 5.0.dp.toPx()
                            else -> 3.8.dp.toPx()
                        }
                        val ringAlpha = when {
                            isHighlighted -> 1f
                            !isConstMatch -> 0.25f
                            item.star.magnitude <= 4.0f -> 0.92f
                            item.star.magnitude <= 6.5f -> 0.70f
                            else -> 0.48f
                        }
                        val ringCol = if (isHighlighted) goldColor else accentColor.copy(alpha = ringAlpha)

                        drawCircle(
                            color = ringCol,
                            radius = ringRadius,
                            center = pos,
                            style = Stroke(width = if (isHighlighted) 2.5.dp.toPx() else 1.3.dp.toPx())
                        )

                        occupiedRects.add(
                            RectF(pos.x - ringRadius, pos.y - ringRadius, pos.x + ringRadius, pos.y + ringRadius)
                        )

                        // At 1x~2.5x zoom, label traditional named stars; at >=2.8x zoom or highlighted, also label pure TYC deep-sky stars!
                        val allowPureTycLabel = zoomScale >= 2.8f || isHighlighted
                        val eligibleForLabel = isHighlighted || (
                            showStarLabels &&
                            isConstMatch &&
                            item.star.magnitude <= labelMagCutoff &&
                            (item.star.hasTraditionalChineseName || allowPureTycLabel)
                        )
                        if (!eligibleForLabel) continue

                        val cleanStarName = item.star.nameZh.substringBefore("(")
                        val labelText = if (zoomScale >= 2.2f || isHighlighted || item.star.magnitude <= 2.6f) {
                            "$cleanStarName(${item.constellation.nameZh})"
                        } else {
                            cleanStarName
                        }

                        starTextPaint.color = if (isHighlighted) goldColor.toArgb() else android.graphics.Color.WHITE
                        starTextPaint.textSize = if (isHighlighted) 28f else 22f
                        starTextPaint.textAlign = Paint.Align.LEFT

                        val textW = starTextPaint.measureText(labelText)
                        val textH = 23f
                        val pad = ringRadius + 5.dp.toPx()

                        // Try 4 candidate label slots around the star: Right, Left, Top, Bottom
                        val candidates = arrayOf(
                            Offset(pos.x + pad, pos.y + textH * 0.32f),
                            Offset(pos.x - pad - textW, pos.y + textH * 0.32f),
                            Offset(pos.x - textW * 0.5f, pos.y - pad - 4f),
                            Offset(pos.x - textW * 0.5f, pos.y + pad + textH)
                        )

                        var chosen: Offset? = null
                        var chosenRect: RectF? = null
                        for (cand in candidates) {
                            val r = RectF(cand.x - 3f, cand.y - textH, cand.x + textW + 3f, cand.y + 4f)
                            if (r.left < 4f || r.right > w - 4f || r.top < 4f || r.bottom > h - 4f) continue
                            if (isHighlighted) {
                                chosen = cand
                                chosenRect = r
                                break
                            }
                            var overlaps = false
                            for (occ in occupiedRects) {
                                if (RectF.intersects(r, occ)) {
                                    overlaps = true
                                    break
                                }
                            }
                            if (!overlaps) {
                                chosen = cand
                                chosenRect = r
                                break
                            }
                        }

                        if (chosen != null && chosenRect != null) {
                            occupiedRects.add(chosenRect)
                            drawContext.canvas.nativeCanvas.drawText(labelText, chosen.x, chosen.y, starTextPaint)
                        }
                    }
                }

                // Subtle bottom-right zoom & gesture hint badge
                Surface(
                    color = Color(0xAA060D1F),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(8.dp)
                ) {
                    Text(
                        text = if (zoomScale > 1.05f) "${"%.1fx".format(zoomScale)} · 拖动浏览密集星群" else "双指放大 / 双击查看全部密集星名",
                        color = Color.White.copy(alpha = 0.8f),
                        fontSize = 10.sp,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun FilterPill(
    label: String,
    active: Boolean,
    accent: Color,
    onClick: () -> Unit
) {
    Surface(
        color = if (active) accent.copy(alpha = 0.2f) else Color.Transparent,
        shape = CircleShape,
        border = BorderStroke(1.dp, if (active) accent else Color.White.copy(alpha = 0.25f)),
        modifier = Modifier.clickable(onClick = onClick)
    ) {
        Text(
            text = label,
            fontSize = 11.sp,
            color = if (active) Color.White else Color.White.copy(alpha = 0.7f),
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
        )
    }
}

@Composable
private fun FovGridButton(
    label: String,
    active: Boolean,
    accent: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        color = if (active) accent.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.04f),
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, if (active) accent else Color.White.copy(alpha = 0.16f)),
        modifier = modifier
            .height(34.dp)
            .clickable(onClick = onClick)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 6.dp)
        ) {
            Text(
                text = label,
                fontSize = 12.sp,
                color = if (active) Color.White else Color.White.copy(alpha = 0.78f),
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
        }
    }
}
