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
import androidx.compose.ui.graphics.Brush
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.starlens.ar.recognition.*
import kotlinx.coroutines.launch
import kotlin.math.hypot

internal class PhotoRecognitionViewModel : ViewModel() {
    val session = PhotoAnalysisSession(viewModelScope, PhotoRecognitionRepository::analyze)
    var customFovDeg by mutableDoubleStateOf(62.0)
}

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

    val model: PhotoRecognitionViewModel = viewModel()
    val session = model.session
    val state by session.state.collectAsState()
    val solveProgress = state.progress
    val errorMessage = state.error
    val currentBitmap = state.image?.bitmap
    val activeFovOption = state.fov
    val selectedFovPresetId = activeFovOption.id
    var customSliderPos by remember { mutableFloatStateOf(FovRangeOption.fovToSliderPosition(model.customFovDeg)) }
    val customFovDeg = FovRangeOption.sliderPositionToFov(customSliderPos)

    var showConstellationLines by remember { mutableStateOf(true) }
    var showStarLabels by remember { mutableStateOf(true) }
    var showAllStarRings by remember { mutableStateOf(true) }
    var showFieldDots by remember { mutableStateOf(false) }

    var highlightedStarId by remember(state.requestId) { mutableStateOf<String?>(null) }
    var isSavingImage by remember { mutableStateOf(false) }
    var selectedConstellationFilter by remember(state.requestId) { mutableStateOf<String?>(null) } // null = All constellations

    val colors = MaterialTheme.colorScheme
    val accentColor = colors.primary
    val goldColor = colors.secondary
    val surfaceBg = colors.surfaceContainer

    fun analyzeGalleryUri(uri: Uri) {
        val app = context.applicationContext
        session.selectImage { PhotoRecognitionRepository.loadUri(app, uri) }
    }

    fun analyzePreset(preset: SampleStarPhotoGenerator.SamplePreset) {
        val current = session.state.value.fov
        val option = current.takeIf { preset.horizontalFovDeg in it.minFovDeg..it.maxFovDeg }
            ?: FovRangeOption.AUTO
        session.selectImage(option) { PhotoRecognitionRepository.loadSample(preset) }
    }

    LaunchedEffect(incomingCapturedBitmap) {
        if (incomingCapturedBitmap != null) {
            session.selectImage { PhotoRecognitionRepository.Photo(incomingCapturedBitmap) }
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

    val pickPhoto: () -> Unit = {
        try {
            photoPickerLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        } catch (_: android.content.ActivityNotFoundException) {
            fallbackFileLauncher.launch("image/*")
        }
    }
    val res = state.result
    val filteredStarList = remember(res, selectedConstellationFilter) {
        if (res == null) emptyList()
        else if (selectedConstellationFilter == null) res.identifiedStars
        else res.identifiedStars.filter { it.constellation.id == selectedConstellationFilter }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .statusBarsPadding(),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "照片识星",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = colors.onBackground
                    )
                    Text(
                        "星图匹配在本机完成",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant
                    )
                }
                FilledTonalIconButton(onClick = onManualCheckUpdate) {
                    Icon(Icons.Default.SystemUpdate, contentDescription = "检查更新", tint = accentColor)
                }
            }
        }

        item {
            val empty = res == null && solveProgress == null
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(Brush.linearGradient(listOf(colors.primaryContainer, surfaceBg)))
                    .padding(if (empty) 18.dp else 10.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                if (empty) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                "在照片中找星座",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.onPrimaryContainer
                            )
                            Text(
                                "选一张星点清晰的夜空照片，或试试下方样张。",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant
                            )
                        }
                        ConstellationPreview(Modifier.size(80.dp))
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = pickPhoto,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)
                    ) {
                        Icon(Icons.Default.PhotoLibrary, contentDescription = null, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(if (empty) "选择星空照片" else "更换照片", fontWeight = FontWeight.SemiBold)
                    }
                    FilledTonalIconButton(
                        onClick = onBackToArCamera,
                        modifier = Modifier.size(48.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = colors.surfaceContainerHigh,
                            contentColor = accentColor
                        )
                    ) {
                        Icon(Icons.Default.CameraAlt, contentDescription = "返回实景相机")
                    }
                }
            }
        }

        item {
            Surface(
                color = surfaceBg,
                shape = RoundedCornerShape(20.dp),
                border = BorderStroke(1.dp, colors.outlineVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "镜头视场",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.onSurfaceVariant
                        )
                        Text(
                            text = activeFovOption.subtitle,
                            modifier = Modifier.weight(1f),
                            textAlign = TextAlign.End,
                            fontSize = 11.sp,
                            color = accentColor
                        )
                    }

                    val isCustom = selectedFovPresetId == "custom"
                    val options = FovRangeOption.presets + FovRangeOption.custom(customFovDeg)
                    options.chunked(3).forEach { row ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            row.forEach { option ->
                                FovGridButton(
                                    label = if (option.id == "custom") "自定义" else option.label,
                                    active = option.id == selectedFovPresetId,
                                    accent = accentColor,
                                    modifier = Modifier.weight(1f),
                                    onClick = { session.selectFov(option) }
                                )
                            }
                        }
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
                                    },
                                    onValueChangeFinished = {
                                        val fov = FovRangeOption.sliderPositionToFov(customSliderPos)
                                        model.customFovDeg = fov
                                        customSliderPos = FovRangeOption.fovToSliderPosition(fov)
                                        session.selectFov(FovRangeOption.custom(fov))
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
                                        color = colors.onSurfaceVariant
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
                    color = colors.onSurfaceVariant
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
        solveProgress?.let { prog ->
            item {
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
                                color = colors.onSurface,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.sp,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "$pct% · $etaText",
                                color = goldColor,
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp
                            )
                        }

                        LinearProgressIndicator(
                            progress = { prog.fraction.coerceIn(0f, 1f) },
                            color = accentColor,
                            trackColor = colors.outlineVariant,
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
                    color = colors.errorContainer,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, colors.error.copy(alpha = 0.6f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(text = err, color = colors.onErrorContainer, fontSize = 13.sp, modifier = Modifier.padding(14.dp))
                }
            }
        }

        // ==================== 4. Zoomable Annotated HD Star Photo Viewer ====================
        val bmp = currentBitmap
        if (bmp != null && res != null) {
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
                        if (res.isSolved) accentColor.copy(alpha = 0.45f) else colors.error.copy(alpha = 0.5f)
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
                            Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = if (res.isSolved) Icons.Default.Verified else Icons.Default.Info,
                                    contentDescription = null,
                                    tint = if (res.isSolved) goldColor else colors.error,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = if (res.isSolved) "已匹配 ${res.identifiedStars.size} 颗星" else "未能匹配星图",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 15.sp,
                                    color = colors.onSurface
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
                            color = colors.onSurfaceVariant,
                            lineHeight = 18.sp
                        )

                        if (res.isSolved) {
                            res.medianPixelErrorPx?.let { error ->
                                Text(
                                    text = "星点偏差中位数 ${"%.2f".format(error)} px · 解算图 ${res.imageWidth} × ${res.imageHeight}",
                                    fontSize = 12.sp,
                                    color = goldColor
                                )
                            }
                            Text(
                                text = "RA ${"%.2f".format(res.centerRaHours)}h · Dec ${"%+.2f°".format(res.centerDecDeg)} · V≤${"%.1f".format(res.catalogDepthMag)} · ${res.detectedBlobCount} 星点",
                                fontSize = 12.sp,
                                color = colors.onSurfaceVariant
                            )

                            if (res.constellationsSummary.isNotEmpty()) {
                                HorizontalDivider(color = colors.outlineVariant)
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
                                                color = if (isAll) goldColor else colors.onSurface,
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
                                                color = if (isSelected) goldColor else colors.onSurface,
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
                        color = colors.onSurface
                    )
                }

                items(filteredStarList, key = { it.star.id }) { item ->
                    val isSelected = highlightedStarId == item.star.id
                    Surface(
                        color = if (isSelected) colors.secondaryContainer else surfaceBg,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(
                            1.dp,
                            if (isSelected) goldColor else colors.outlineVariant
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
                                        .background(if (nightRedMode) goldColor else item.star.displayColor)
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
                                        color = colors.onSurface
                                    )
                                    val codeBadge = if (item.star.hasTraditionalChineseName) "${item.star.tycId} · " else ""
                                    Text(
                                        text = "${codeBadge}视星等 ${"%.2f".format(item.star.magnitude)} · ${item.star.spectralLabel} · 偏差 ${"%.1f".format(item.pixelErrorPx)}px",
                                        fontSize = 11.sp,
                                        color = colors.onSurfaceVariant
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

            // Additional detections without a match in the catalog.
            if (res.isSolved && res.fieldStars.isNotEmpty()) {
                item {
                    Surface(
                        color = surfaceBg,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, colors.outlineVariant),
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
                                text = "未匹配星点 · ${res.fieldStars.size} 个",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = accentColor
                            )
                            Text(
                                text = "按星图估算的位置分布：$summaryText。部分星点可能是噪声，可打开「未匹配星点」查看。",
                                fontSize = 12.sp,
                                color = colors.onSurfaceVariant,
                                lineHeight = 17.sp
                            )
                        }
                    }
                }
            }
        }

        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun ConstellationPreview(modifier: Modifier) {
    val accent = MaterialTheme.colorScheme.primary
    val gold = MaterialTheme.colorScheme.secondary
    Canvas(modifier) {
        // The Big Dipper's curved handle and bowl.
        val points = listOf(
            Offset(0.05f, 0.27f), Offset(0.21f, 0.22f), Offset(0.36f, 0.32f),
            Offset(0.47f, 0.49f), Offset(0.60f, 0.75f), Offset(0.89f, 0.68f), Offset(0.95f, 0.37f)
        ).map { it * size.minDimension }
        drawCircle(accent.copy(alpha = 0.08f), radius = size.minDimension * 0.45f)
        val path = points + points[3]
        path.zipWithNext { a, b ->
            drawLine(accent.copy(alpha = 0.5f), a, b, strokeWidth = 1.dp.toPx())
        }
        points.forEachIndexed { index, p ->
            val color = if (index == 6) gold else accent
            drawCircle(color.copy(alpha = 0.14f), radius = 5.dp.toPx(), center = p)
            drawCircle(color, radius = if (index == 6) 2.8.dp.toPx() else 2.dp.toPx(), center = p)
        }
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
    val colors = MaterialTheme.colorScheme
    val imageBitmap = remember(bitmap) { bitmap.asImageBitmap() }
    val aspectRatio = remember(bitmap) {
        (bitmap.width.toFloat() / bitmap.height.toFloat()).coerceIn(0.55f, 1.85f)
    }

    var zoomScale by remember(bitmap) { mutableFloatStateOf(1f) }
    var panOffset by remember(bitmap) { mutableStateOf(Offset.Zero) }

    val orderedStars = remember(result, highlightedStarId) {
        result.identifiedStars.sortedWith(
            compareByDescending<IdentifiedPhotoStar> { it.star.id == highlightedStarId }
                .thenByDescending { it.star.hasTraditionalChineseName && it.star.magnitude <= 4.5f }
                .thenBy { it.star.magnitude }
        )
    }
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
                    item { FilterPill("未匹配星点", showFieldDots, accentColor, onToggleFieldDots) }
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
                    contentDescription = "本地星空照片",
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

                    // 2. Optional unmatched detections
                    if (showFieldDots) {
                        for (fs in result.fieldStars) {
                            val pos = toScreen(fs.normX, fs.normY)
                            if (pos.x !in -10f..(w + 10f) || pos.y !in -10f..(h + 10f)) continue
                            drawCircle(
                                color = accentColor.copy(alpha = 0.55f),
                                radius = 4.dp.toPx(),
                                center = pos,
                                style = Stroke(width = 1.dp.toPx())
                            )
                        }
                    }

                    // 3. Draw Identified Stars (Selected -> Named Bright -> Faint Tycho-2 so Smart Label Placement prioritizes named stars!)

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

                        starTextPaint.color = if (isHighlighted) goldColor.toArgb() else colors.onSurface.toArgb()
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
                    color = colors.surfaceContainerLowest.copy(alpha = 0.82f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(8.dp)
                ) {
                    Text(
                        text = if (zoomScale > 1.05f) "${"%.1fx".format(zoomScale)} · 拖动浏览密集星群" else "双指放大 / 双击查看全部密集星名",
                        color = colors.onSurfaceVariant,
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
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        color = if (active) accent.copy(alpha = 0.16f) else colors.surfaceContainerLow,
        shape = CircleShape,
        border = BorderStroke(1.dp, if (active) accent else colors.outlineVariant)
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            color = if (active) accent else colors.onSurfaceVariant,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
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
    val colors = MaterialTheme.colorScheme
    Surface(
        selected = active,
        onClick = onClick,
        color = if (active) colors.primaryContainer else colors.surfaceContainerHigh,
        shape = RoundedCornerShape(12.dp),
        border = if (active) BorderStroke(1.dp, accent) else null,
        modifier = modifier.heightIn(min = 44.dp)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = if (active) colors.onPrimaryContainer else colors.onSurfaceVariant,
                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                textAlign = TextAlign.Center
            )
        }
    }
}
