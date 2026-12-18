package com.inkas001.morago.ui

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBackIos
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.Notes
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import com.inkas001.morago.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// MARK: - 사진 번역 로직

class PhotoPage(val id: String = UUID.randomUUID().toString(), val bitmap: Bitmap) {
    var blocks by mutableStateOf<List<TextBlock>>(emptyList())
    var status by mutableStateOf("글자를 찾는 중…")
}

object PhotoModel {
    val pages = mutableStateListOf<PhotoPage>()
    var liveBlocks by mutableStateOf<List<TextBlock>>(emptyList())
    var liveSize by mutableStateOf(IntOffset(0, 0))
    var detectedLangId by mutableStateOf<String?>(null)
    @Volatile var latestFrame: Bitmap? = null
    private val cache = mutableMapOf<String, String>()

    private val target get() = Lang.find(AppSettings.photoTargetLangId)

    /** 원문 언어: 직접 고른 언어, 자동이면 마지막으로 알아낸 언어 */
    fun sourceId(): String? = AppSettings.photoSourceLangId.takeIf { it != "auto" } ?: detectedLangId

    suspend fun detectIfAuto(text: String) {
        if (AppSettings.photoSourceLangId != "auto" || text.length < 4) return
        LangDetect.detect(text)?.let { detectedLangId = it.id }
    }

    /** 실시간: 1초마다 지금 화면을 읽고 구글 기기 번역으로 덮기 (AI 사용 안 함) */
    suspend fun liveStep() {
        val frame = latestFrame ?: return
        val blocks = try { TextScanner.scan(frame, sourceId(), sampleColors = false) } catch (e: Exception) { return }
        detectIfAuto(blocks.joinToString(" ") { it.text })
        val src = sourceId()?.let { Lang.find(it) }
        val out = if (src == null || src.id == target.id || !MlTranslate.isReady(src, target)) emptyList() else blocks.map { b ->
            val key = "${src.id}>${target.id}:${b.text}"
            val t = cache[key] ?: try { MlTranslate.translate(b.text, src, target).also { cache[key] = it } } catch (e: Exception) { null }
            b.copy(translated = t)
        }
        liveSize = IntOffset(frame.width, frame.height)
        liveBlocks = out
    }

    fun addPages(bitmaps: List<Bitmap>) {
        pages.clear()
        bitmaps.forEach { pages.add(PhotoPage(bitmap = it)) }
        pages.forEach { p -> appScope.launch { process(p) } }
    }

    fun retranslateAll() { pages.forEach { p -> appScope.launch { process(p) } } }

    private suspend fun process(p: PhotoPage) {
        p.status = "글자를 찾는 중…"
        var blocks = try { TextScanner.scan(p.bitmap, sourceId(), sampleColors = true) } catch (e: Exception) { emptyList() }
        val joined = blocks.joinToString(" ") { it.text }
        val before = sourceId()
        detectIfAuto(joined)
        // 자동 감지로 다른 글자(일본어·중국어·한국어)를 알아냈으면 그 글자 인식기로 다시 읽기
        if (before != sourceId() && sourceId() in setOf("ja", "zh", "zh-Hant", "ko")) {
            blocks = try { TextScanner.scan(p.bitmap, sourceId(), sampleColors = true) } catch (e: Exception) { blocks }
        }
        if (blocks.isEmpty()) { p.blocks = emptyList(); p.status = "글자를 찾지 못했습니다"; return }
        val src = sourceId()?.let { Lang.find(it) } ?: Lang.find("en")
        if (src.id == target.id) { p.blocks = blocks; p.status = "원문과 번역 언어가 같습니다"; return }
        if (TranslationService.translationEngine == null && !MlTranslate.isReady(src, target)) {
            p.blocks = blocks
            p.status = "${src.name} → ${target.name} 언어팩이 필요합니다"
            PackManager.ensure(src, target) { retranslateAll() }
            return
        }
        p.status = "번역 중…"
        val t = TextScanner.translateAll(blocks.map { it.text }, src, target, allowAI = true)
        p.blocks = blocks.mapIndexed { i, b -> b.copy(translated = t.getOrNull(i)) }
        p.status = ""
    }

    fun fullText(): String = pages.joinToString("\n\n") { p -> p.blocks.joinToString("\n") { "${it.text}\n→ ${it.translated ?: ""}" } }
}

// MARK: - 사진 번역 화면

@Composable
fun PhotoScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val m = PhotoModel
    var showOriginal by remember { mutableStateOf(false) }
    var showText by remember { mutableStateOf(false) }
    var camGranted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val camLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { camGranted = it }
    LaunchedEffect(Unit) { if (!camGranted) camLauncher.launch(Manifest.permission.CAMERA) }

    val pickLauncher = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(10)) { uris ->
        if (uris.isNotEmpty()) appScope.launch {
            val bmps = withContext(Dispatchers.IO) { uris.mapNotNull { loadBitmap(context, it) } }
            if (bmps.isNotEmpty()) m.addPages(bmps)
        }
    }
    val scanLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            val r = GmsDocumentScanningResult.fromActivityResultIntent(res.data)
            val uris = r?.pages?.map { it.imageUri } ?: emptyList()
            appScope.launch {
                val bmps = withContext(Dispatchers.IO) { uris.mapNotNull { loadBitmap(context, it) } }
                if (bmps.isNotEmpty()) m.addPages(bmps)
            }
        }
    }

    // 실시간 번역 1초마다 (사진 결과를 보고 있지 않을 때)
    LaunchedEffect(m.pages.isEmpty(), camGranted) {
        if (m.pages.isEmpty() && camGranted) {
            while (isActive) { m.liveStep(); delay(1000) }
        }
    }
    LaunchedEffect(AppSettings.photoSourceLangId, AppSettings.photoTargetLangId) {
        m.liveBlocks = emptyList()
        if (m.pages.isNotEmpty()) m.retranslateAll()
    }
    DisposableEffect(Unit) { onDispose { m.liveBlocks = emptyList(); m.latestFrame = null } }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (m.pages.isEmpty()) {
            if (camGranted) {
                CameraView()
                Overlay(m.liveBlocks, m.liveSize.x, m.liveSize.y, fill = true, live = true)
            } else {
                Text("카메라 권한이 필요합니다.\n앨범·문서 스캔은 아래 버튼으로 쓸 수 있습니다.", color = Color.White, fontSize = 14.sp,
                    modifier = Modifier.align(Alignment.Center).padding(24.dp))
            }
        } else {
            val pager = rememberPagerState { m.pages.size }
            HorizontalPager(pager, Modifier.fillMaxSize()) { i ->
                val p = m.pages[i]
                Box(Modifier.fillMaxSize().pointerInput(p.id) {
                    detectTapGestures(onPress = { showOriginal = true; tryAwaitRelease(); showOriginal = false })
                }) {
                    Image(p.bitmap.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                    if (!showOriginal) Overlay(p.blocks, p.bitmap.width, p.bitmap.height, fill = false, live = false)
                    if (p.status.isNotEmpty()) {
                        Row(Modifier.align(Alignment.Center).clip(RoundedCornerShape(50)).background(Color.Black.copy(alpha = 0.6f))
                            .padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (p.status.endsWith("…")) CircularProgressIndicator(Modifier.size(16.dp), color = Color.White, strokeWidth = 2.dp)
                            Text("  ${p.status}", color = Color.White, fontSize = 13.sp)
                        }
                    }
                }
            }
        }

        // 위쪽
        Row(
            Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.35f)).statusBarsPadding().padding(horizontal = 4.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { if (m.pages.isNotEmpty()) m.pages.clear() else onBack() }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBackIos, "뒤로", tint = Color.White)
            }
            Spacer(Modifier.weight(1f))
            val auto = AppSettings.photoSourceLangId == "auto"
            LangChip(AppSettings.photoSourceLangId, { AppSettings.updatePhotoSourceLang(it); m.detectedLangId = null },
                includeAuto = true,
                autoLabel = m.detectedLangId?.let { "${Lang.find(it).name} (자동)" } ?: "자동 감지")
            // 언어 바꾸기 (자동 감지 중이면 알아낸 언어와 바꿈)
            IconButton(onClick = {
                val src = AppSettings.photoSourceLangId
                val tgt = AppSettings.photoTargetLangId
                val newTarget = if (src == "auto") (m.detectedLangId ?: "en") else src
                AppSettings.updatePhotoSourceLang(tgt)
                AppSettings.updatePhotoTargetLang(if (newTarget == tgt) "en" else newTarget)
                m.detectedLangId = null
            }) { Icon(Icons.Filled.SwapHoriz, "언어 바꾸기", tint = Color.White) }
            LangChip(AppSettings.photoTargetLangId, { AppSettings.updatePhotoTargetLang(it) })
            Spacer(Modifier.weight(1f))
            AIChip()
            if (auto) Spacer(Modifier.width(2.dp))
        }

        // 아래쪽
        Row(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color.Black.copy(alpha = 0.35f))
                .navigationBarsPadding().padding(vertical = 16.dp),
            horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically,
        ) {
            if (m.pages.isEmpty()) {
                PhotoButton(Icons.Filled.PhotoLibrary, "앨범") {
                    pickLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                }
                Box(
                    Modifier.size(70.dp).clip(CircleShape).background(Color.White).pointerInput(Unit) {
                        detectTapGestures {
                            m.latestFrame?.let { f -> m.addPages(listOf(f.copy(Bitmap.Config.ARGB_8888, false))) }
                        }
                    },
                    contentAlignment = Alignment.Center,
                ) { Box(Modifier.size(58.dp).clip(CircleShape).background(Color.White).padding(2.dp)) }
                PhotoButton(Icons.Filled.DocumentScanner, "문서 스캔") {
                    val opts = GmsDocumentScannerOptions.Builder()
                        .setGalleryImportAllowed(true).setPageLimit(10)
                        .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
                        .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL).build()
                    val activity = context as? Activity
                    if (activity != null) {
                        GmsDocumentScanning.getClient(opts).getStartScanIntent(activity)
                            .addOnSuccessListener { scanLauncher.launch(IntentSenderRequest.Builder(it).build()) }
                            .addOnFailureListener { toast(context, "문서 스캔을 시작하지 못했습니다") }
                    }
                }
            } else {
                PhotoButton(Icons.Filled.CameraAlt, "카메라") { m.pages.clear() }
                PhotoButton(Icons.AutoMirrored.Filled.Notes, "전체 글") { showText = true }
                PhotoButton(Icons.Filled.ContentCopy, "번역 복사") {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("Morago", m.pages.joinToString("\n\n") { p ->
                        p.blocks.joinToString("\n") { it.translated ?: it.text } }))
                    toast(context, "번역을 복사했습니다")
                }
            }
        }
        if (m.pages.isNotEmpty()) {
            Text("길게 누르면 원문 보기", color = Color.White.copy(alpha = 0.8f), fontSize = 11.sp,
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 96.dp))
        }
    }

    if (showText) {
        AlertDialog(
            onDismissRequest = { showText = false },
            title = { Text("전체 글") },
            text = { Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) { Text(m.fullText(), fontSize = 14.sp) } },
            confirmButton = { TextButton(onClick = { showText = false }) { Text("닫기") } },
        )
    }
}

@Composable
private fun PhotoButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.pointerInput(Unit) { detectTapGestures { onClick() } }) {
        Icon(icon, null, tint = Color.White, modifier = Modifier.size(28.dp))
        Text(label, color = Color.White, fontSize = 11.sp)
    }
}

/** 글자 자리에 번역문 덮기 */
@Composable
private fun Overlay(blocks: List<TextBlock>, imgW: Int, imgH: Int, fill: Boolean, live: Boolean) {
    if (imgW <= 0 || imgH <= 0) return
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val vw = with(density) { maxWidth.toPx() }
        val vh = with(density) { maxHeight.toPx() }
        val scale = if (fill) max(vw / imgW, vh / imgH) else min(vw / imgW, vh / imgH)
        val ox = (vw - imgW * scale) / 2
        val oy = (vh - imgH * scale) / 2
        blocks.forEach { b ->
            val t = b.translated ?: return@forEach
            val left = ox + b.rect.left * scale
            val top = oy + b.rect.top * scale
            val w = max(b.rect.width() * scale, 24f)
            val h = max(b.rect.height() * scale, 12f)
            val lineH = h / b.lineCount
            val fontPx = max(lineH * 0.72f, with(density) { 9.sp.toPx() })
            Box(
                Modifier
                    .offset { IntOffset(left.roundToInt(), top.roundToInt()) }
                    .size(with(density) { w.toDp() }, with(density) { h.toDp() })
                    .rotate(b.angle)
                    .background(if (live) Color.White.copy(alpha = 0.88f) else Color(b.background))
                    .padding(horizontal = 2.dp),
            ) {
                Text(
                    t,
                    fontSize = with(density) { fontPx.toSp() },
                    lineHeight = with(density) { (fontPx * 1.15f).toSp() },
                    fontWeight = FontWeight.Medium,
                    color = if (live || b.darkText) Color.Black else Color.White,
                    maxLines = b.lineCount + 1,
                    softWrap = true,
                )
            }
        }
    }
}

/** 카메라 미리보기 + 화면 프레임 받기 (가로·세로 모두) */
@Composable
private fun CameraView() {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val orientation = LocalConfiguration.current.orientation
    val previewView = remember { PreviewView(context).apply { scaleType = PreviewView.ScaleType.FILL_CENTER } }
    val executor = remember { Executors.newSingleThreadExecutor() }
    AndroidView({ previewView }, Modifier.fillMaxSize())
    DisposableEffect(orientation) {
        val future = ProcessCameraProvider.getInstance(context)
        var provider: ProcessCameraProvider? = null
        future.addListener({
            val p = future.get(); provider = p
            val selector = ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY).build()
            val rotation = previewView.display?.rotation ?: android.view.Surface.ROTATION_0
            val preview = Preview.Builder().setResolutionSelector(selector).setTargetRotation(rotation).build()
                .also { it.setSurfaceProvider(previewView.surfaceProvider) }
            val analysis = ImageAnalysis.Builder().setResolutionSelector(selector).setTargetRotation(rotation)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888).build()
            analysis.setAnalyzer(executor) { img ->
                try {
                    val bmp = img.toBitmap()
                    val deg = img.imageInfo.rotationDegrees
                    PhotoModel.latestFrame = if (deg == 0) bmp else
                        Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(deg.toFloat()) }, true)
                } catch (_: Exception) {
                } finally { img.close() }
            }
            try {
                p.unbindAll()
                p.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
            } catch (_: Exception) {}
        }, ContextCompat.getMainExecutor(context))
        onDispose { try { provider?.unbindAll() } catch (_: Exception) {} }
    }
}

internal fun loadBitmap(context: Context, uri: Uri): Bitmap? = try {
    val bmp = if (Build.VERSION.SDK_INT >= 28) {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { d, _, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            d.isMutableRequired = false
        }
    } else {
        @Suppress("DEPRECATION") MediaStore.Images.Media.getBitmap(context.contentResolver, uri)
    }
    // 너무 큰 사진은 줄여서 처리
    val maxSide = 2400
    val s = maxSide.toFloat() / max(bmp.width, bmp.height)
    if (s < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * s).toInt(), (bmp.height * s).toInt(), true) else bmp
} catch (e: Exception) { null }
