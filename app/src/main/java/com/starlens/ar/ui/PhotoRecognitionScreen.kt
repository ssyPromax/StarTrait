package com.starlens.ar.ui

import android.graphics.Bitmap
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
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

    var options by remember(state.requestId) { mutableStateOf(PhotoOverlayOptions()) }
    val selectedConstellationFilter = options.highlightedConstellationId
    var isSavingImage by remember { mutableStateOf(false) }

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
                    val fovOptions = FovRangeOption.presets + FovRangeOption.custom(customFovDeg)
                    fovOptions.chunked(3).forEach { row ->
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
                    options = options,
                    onOptionsChange = { options = it },
                    onSelectStar = { id -> options = options.toggleStar(id) },
                    isSavingImage = isSavingImage,
                    onSaveAnnotatedImage = { overlay ->
                        if (!isSavingImage) {
                            isSavingImage = true
                            scope.launch {
                                runCatching {
                                    AnnotatedStarImageExporter.saveAnnotatedImageToGallery(context, bmp, res, overlay)
                                }.onSuccess { saved ->
                                    val msg = if (saved.labeledStarCount > 0) {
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
                                            modifier = Modifier.clickable { options = options.copy(highlightedConstellationId = null) }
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
                                                options = options.copy(highlightedConstellationId = if (isSelected) null else constellation.id)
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

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = filterTitle,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = colors.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        if (options.selectedStarIds.isEmpty()) {
                            Text("可多选标注", color = colors.onSurfaceVariant, fontSize = 12.sp)
                        } else {
                            Text("已选 ${options.selectedStarIds.size} 颗", color = goldColor, fontSize = 12.sp)
                            TextButton(onClick = { options = options.copy(selectedStarIds = emptySet()) }) {
                                Text("清空")
                            }
                        }
                    }
                }

                items(filteredStarList, key = { it.star.id }) { item ->
                    val isSelected = item.star.id in options.selectedStarIds
                    Surface(
                        checked = isSelected,
                        onCheckedChange = { options = options.toggleStar(item.star.id) },
                        color = if (isSelected) colors.secondaryContainer else surfaceBg,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(
                            1.dp,
                            if (isSelected) goldColor else colors.outlineVariant
                        ),
                        modifier = Modifier.fillMaxWidth()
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
                                Icon(
                                    imageVector = if (isSelected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                                    contentDescription = null,
                                    tint = if (isSelected || nightRedMode) goldColor else item.star.displayColor,
                                    modifier = Modifier.size(19.dp)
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
                                text = "按星图估算的位置分布：$summaryText。部分星点可能是噪声。",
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

@Composable
private fun ZoomableAnnotatedStarPhotoCard(
    bitmap: Bitmap,
    result: PhotoSolveResult,
    options: PhotoOverlayOptions,
    onOptionsChange: (PhotoOverlayOptions) -> Unit,
    onSelectStar: (String) -> Unit,
    isSavingImage: Boolean,
    onSaveAnnotatedImage: (PhotoOverlayRenderer) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val accentColor = colors.primary
    val goldColor = colors.secondary
    val surfaceBg = colors.surfaceContainer
    val selectStar by rememberUpdatedState(onSelectStar)
    val imageBitmap = remember(bitmap) { bitmap.asImageBitmap() }
    val aspectRatio = remember(bitmap) {
        (bitmap.width.toFloat() / bitmap.height.toFloat()).coerceIn(0.55f, 1.85f)
    }

    var zoomScale by remember(bitmap) { mutableFloatStateOf(1f) }
    var panOffset by remember(bitmap) { mutableStateOf(Offset.Zero) }

    val plan = remember(result, options) { PhotoOverlayPlan(result, options) }
    val overlay = remember(plan, accentColor, goldColor, colors.onSurface) {
        PhotoOverlayRenderer(plan, accentColor.toArgb(), goldColor.toArgb(), colors.onSurface.toArgb())
    }

    Surface(
        color = surfaceBg,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, accentColor.copy(alpha = 0.4f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OverlayToggle("星座连线", options.showConstellationLines) {
                    onOptionsChange(options.copy(showConstellationLines = it))
                }
                OverlayToggle("星名标注", options.showStarLabels) {
                    onOptionsChange(options.copy(showStarLabels = it))
                }
                OverlayToggle("全部星圈", options.showAllStarRings) {
                    onOptionsChange(options.copy(showAllStarRings = it))
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("显示密度", fontSize = 13.sp, color = colors.onSurfaceVariant)
                Slider(
                    value = options.activeDensity,
                    onValueChange = { onOptionsChange(options.withDensity(it)) },
                    enabled = result.identifiedStars.isNotEmpty(),
                    modifier = Modifier.weight(1f).semantics {
                        contentDescription = "星名显示密度"
                        stateDescription = "自动标注 ${plan.automaticCount} 颗"
                    }
                )
                Text(
                    text = "${plan.automaticCount} 颗",
                    color = accentColor,
                    fontSize = 12.sp,
                    textAlign = TextAlign.End,
                    modifier = Modifier.widthIn(min = 44.dp)
                )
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
                                    selectStar(bestId)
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

                Canvas(modifier = Modifier.fillMaxSize()) {
                    if (result.isSolved) {
                        overlay.draw(
                            drawContext.canvas.nativeCanvas, size.width, size.height,
                            0.46.dp.toPx(), zoomScale, panOffset.x, panOffset.y
                        )
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (zoomScale > 1.05f) {
                    TextButton(onClick = {
                        zoomScale = 1f
                        panOffset = Offset.Zero
                    }) {
                        Text("复位 ${"%.1f".format(zoomScale)}×")
                    }
                } else {
                    Text(
                        text = if (options.selectedStarIds.isEmpty()) "点选恒星可多选 · 双指缩放"
                        else "已选 ${options.selectedStarIds.size} 颗 · 再点可取消",
                        color = colors.onSurfaceVariant,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(start = 4.dp).weight(1f)
                    )
                }
                if (zoomScale > 1.05f) Spacer(Modifier.weight(1f))
                FilledTonalButton(
                    enabled = !isSavingImage,
                    onClick = { onSaveAnnotatedImage(overlay) },
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                ) {
                    Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (isSavingImage) "保存中" else "保存图片", fontSize = 13.sp)
                }
            }
        }
    }
}

@Composable
private fun RowScope.OverlayToggle(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = Modifier.weight(1f),
        shape = RoundedCornerShape(12.dp),
        color = if (checked) colors.primaryContainer else colors.surfaceContainerLow,
        border = BorderStroke(1.dp, if (checked) colors.primary else colors.outlineVariant)
    ) {
        Text(
            label,
            fontSize = 13.sp,
            fontWeight = if (checked) FontWeight.Bold else FontWeight.Medium,
            textAlign = TextAlign.Center,
            color = if (checked) colors.onPrimaryContainer else colors.onSurfaceVariant,
            modifier = Modifier.padding(vertical = 10.dp)
        )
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
