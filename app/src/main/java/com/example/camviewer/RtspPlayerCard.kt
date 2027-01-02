@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.media3.common.util.UnstableApi::class)

package com.example.camviewer

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

fun formatCodecName(sampleMimeType: String?, codecs: String?): String {
    val base = when (sampleMimeType?.lowercase()) {
        "video/avc" -> "H.264 (AVC)"
        "video/hevc" -> "H.265 (HEVC)"
        "video/x-vnd.on2.vp8" -> "VP8"
        "video/x-vnd.on2.vp9" -> "VP9"
        "video/av01" -> "AV1"
        "video/mp4v-es" -> "MPEG-4"
        null -> "Определяется..."
        else -> sampleMimeType
    }
    return if (!codecs.isNullOrBlank() && base != "Определяется...") "$base [$codecs]" else base
}

fun <T : View> findViewOfType(view: View?, clazz: Class<T>): T? {
    if (clazz.isInstance(view)) return clazz.cast(view)
    if (view is ViewGroup) {
        for (i in 0 until view.childCount) {
            val found = findViewOfType(view.getChildAt(i), clazz)
            if (found != null) return found
        }
    }
    return null
}
fun capturePlayerScreenshot(
    playerView: PlayerView?,
    onResult: (Bitmap?) -> Unit
) {
    if (playerView == null) {
        onResult(null)
        return
    }

    val textureView = findViewOfType(playerView, TextureView::class.java)
    if (textureView != null) {
        onResult(textureView.bitmap)
        return
    }

    val surfaceView = findViewOfType(playerView, SurfaceView::class.java)
    if (surfaceView != null && surfaceView.holder.surface.isValid && surfaceView.width > 0 && surfaceView.height > 0) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val bitmap = Bitmap.createBitmap(surfaceView.width, surfaceView.height, Bitmap.Config.ARGB_8888)
            try {
                PixelCopy.request(
                    surfaceView,
                    bitmap,
                    { copyResult ->
                        if (copyResult == PixelCopy.SUCCESS) {
                            onResult(bitmap)
                        } else {
                            bitmap.recycle()
                            onResult(null)
                        }
                    },
                    Handler(Looper.getMainLooper())
                )
            } catch (e: Exception) {
                bitmap.recycle()
                onResult(null)
            }
        } else {
            onResult(null)
        }
    } else {
        onResult(null)
    }
}

suspend fun saveBitmapToGalleryAsync(context: Context, bitmap: Bitmap, cameraName: String) {
    val message = withContext(Dispatchers.IO) {
        try {
            val timeStamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val safeName = cameraName.replace(Regex("[^a-zA-Z0-9а-яА-Я_-]"), "_")
            val fileName = "${safeName}_$timeStamp.jpg"

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/MediaMTX")
                }
                val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)
                    }
                    "Скриншот сохранён в Галерею"
                } else {
                    "Не удалось создать файл в Галерее"
                }
            } else {
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "MediaMTX")
                if (!dir.exists()) dir.mkdirs()
                val file = File(dir, fileName)
                FileOutputStream(file).use { out ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)
                }
                "Сохранено: ${file.absolutePath}"
            }
        } catch (e: SecurityException) {
            "Нет разрешения на запись в память"
        } catch (e: Exception) {
            "Ошибка сохранения скриншота"
        } finally {
            bitmap.recycle()
        }
    }
    Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
}
@Composable
fun RtspPlayerCard(
    camera: CameraItem,
    settings: AppSettings,
    isFullscreen: Boolean,
    onToggleFullscreen: () -> Unit,
    onShowInfo: () -> Unit,
    onEdit: () -> Unit,
    onMoveLeft: (() -> Unit)?,
    onMoveRight: (() -> Unit)?,
    onRequestDelete: () -> Unit,
    onStatsUpdate: (StreamStats) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var isMuted by remember { mutableStateOf(!isFullscreen) }
    var useSubStream by remember { mutableStateOf(!isFullscreen && camera.subStreamUrl.isNotBlank()) }
    var statusText by remember { mutableStateOf("Подключение...") }
    var reconnectTrigger by remember { mutableIntStateOf(0) }
    var liveBitrateKbps by remember { mutableIntStateOf(0) }
    var liveFps by remember { mutableFloatStateOf(0f) }

    var scale by remember { mutableFloatStateOf(1f) }
    var offsetX by remember { mutableFloatStateOf(0f) }
    var offsetY by remember { mutableFloatStateOf(0f) }
    var playerViewRef by remember { mutableStateOf<PlayerView?>(null) }

    LaunchedEffect(isFullscreen, camera.subStreamUrl) {
        useSubStream = !isFullscreen && camera.subStreamUrl.isNotBlank()
        scale = 1f
        offsetX = 0f
        offsetY = 0f
    }

    val activeUrl = if (useSubStream && camera.subStreamUrl.isNotBlank()) camera.subStreamUrl else camera.rtspUrl

    val bandwidthMeter = remember(activeUrl, settings.useTcp, settings.lowLatency) {
        DefaultBandwidthMeter.Builder(context).build()
    }

    val exoPlayer = remember(activeUrl, settings.useTcp, settings.lowLatency) {
        val rtspFactory = RtspMediaSource.Factory()
            .setForceUseRtpTcp(settings.useTcp)
            .setTimeoutMs(6000L)

        val loadControl = if (settings.lowLatency) {
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(300, 1200, 200, 300)
                .build()
        } else {
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(1500, 5000, 1000, 1500)
                .build()
        }

        ExoPlayer.Builder(context)
            .setMediaSourceFactory(rtspFactory)
            .setLoadControl(loadControl)
            .setBandwidthMeter(bandwidthMeter)
            .build()
    }

    LaunchedEffect(isMuted) { exoPlayer.volume = if (isMuted) 0f else 1f }

    LaunchedEffect(activeUrl, reconnectTrigger) {
        statusText = "Подключение..."
        exoPlayer.setMediaItem(MediaItem.fromUri(activeUrl))
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true
    }

    DisposableEffect(exoPlayer) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                statusText = when (state) {
                    Player.STATE_READY -> "В эфире"
                    Player.STATE_BUFFERING -> "Буферизация..."
                    Player.STATE_ENDED -> "Поток завершён"
                    else -> statusText
                }
            }
            override fun onPlayerError(error: PlaybackException) {
                statusText = "Обрыв связи. Переподключение..."
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            exoPlayer.removeListener(listener)
            exoPlayer.release()
        }
    }

    LaunchedEffect(exoPlayer, activeUrl) {
        var lastRenderedFrames = 0
        var lastCheckTime = System.currentTimeMillis()

        while (true) {
            delay(1000)
            val now = System.currentTimeMillis()
            val dtSec = (now - lastCheckTime) / 1000.0
            val format = exoPlayer.videoFormat
            val size = exoPlayer.videoSize
            val counters = exoPlayer.videoDecoderCounters

            if (dtSec > 0) {
                val headerBitrate = format?.bitrate ?: -1
                if (headerBitrate > 0) {
                    liveBitrateKbps = headerBitrate / 1000
                } else {
                    val estBps = bandwidthMeter.bitrateEstimate
                    if (estBps > 0 && estBps != Long.MAX_VALUE) {
                        liveBitrateKbps = (estBps / 1000).toInt()
                    }
                }
                if (counters != null) {
                    counters.ensureUpdated()
                    val currentFrames = counters.renderedOutputBufferCount
                    val deltaFrames = currentFrames - lastRenderedFrames
                    if (deltaFrames >= 0) liveFps = (deltaFrames / dtSec).toFloat()
                    lastRenderedFrames = currentFrames
                } else if (format != null && format.frameRate > 0f) {
                    liveFps = format.frameRate
                }
            }

            lastCheckTime = now
            val w = if (size.width > 0) size.width else (format?.width ?: 0)
            val h = if (size.height > 0) size.height else (format?.height ?: 0)
            val resText = if (w > 0 && h > 0) "$w × $h" else "Определяется..."
            val codecText = formatCodecName(format?.sampleMimeType, format?.codecs)

            onStatsUpdate(StreamStats(resText, liveBitrateKbps, liveFps, codecText, activeUrl))
        }
    }

    LaunchedEffect(statusText) {
        if (statusText.contains("Обрыв") || statusText.contains("завершён")) {
            delay(3000)
            reconnectTrigger++
        }
    }
    val zoomModifier = if (isFullscreen) {
        Modifier.pointerInput(Unit) {
            detectTransformGestures { _, pan, zoom, _ ->
                scale = (scale * zoom).coerceIn(1f, 5f)
                if (scale > 1f) {
                    offsetX += pan.x
                    offsetY += pan.y
                } else {
                    offsetX = 0f
                    offsetY = 0f
                }
            }
        }
    } else Modifier

    Card(modifier = if (isFullscreen) Modifier.fillMaxSize() else Modifier.fillMaxWidth().height(235.dp)) {
        Box(modifier = Modifier.fillMaxSize().background(Color.Black).then(zoomModifier)) {
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        player = exoPlayer
                        useController = false
                        layoutParams = FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        playerViewRef = this
                    }
                },
                update = { view ->
                    if (view.player !== exoPlayer) view.player = exoPlayer
                    playerViewRef = view
                },
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer(scaleX = scale, scaleY = scale, translationX = offsetX, translationY = offsetY)
                    .clickable { if (scale == 1f) onToggleFullscreen() }
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.6f))
                    .padding(horizontal = 6.dp, vertical = 4.dp)
                    .align(Alignment.TopCenter),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(camera.name, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp, maxLines = 1)
                    val infoSuffix = if (statusText == "В эфире") {
                        val fpsPart = if (liveFps > 0f) " • ${String.format(Locale.US, "%.0f", liveFps)} FPS" else ""
                        val kbpsPart = if (liveBitrateKbps > 0) " • $liveBitrateKbps кбит/с" else ""
                        "$fpsPart$kbpsPart"
                    } else ""
                    Text(
                        "$statusText$infoSuffix",
                        color = if (statusText == "В эфире") Color(0xFF4CAF50) else Color(0xFFFFB74D),
                        fontSize = 10.sp,
                        maxLines = 1
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onShowInfo, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Default.Info, contentDescription = "Свойства", tint = Color(0xFF64B5F6), modifier = Modifier.size(18.dp))
                    }
                    IconButton(onClick = onEdit, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Default.Edit, contentDescription = "Редактировать", tint = Color.LightGray, modifier = Modifier.size(18.dp))
                    }
                    IconButton(onClick = onRequestDelete, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Default.Delete, contentDescription = "Удалить", tint = Color.LightGray, modifier = Modifier.size(18.dp))
                    }
                }
            }
            Row(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .background(Color.Black.copy(alpha = 0.6f))
                    .padding(2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (onMoveLeft != null) {
                    IconButton(onClick = onMoveLeft, modifier = Modifier.size(30.dp)) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Влево", tint = Color.White)
                    }
                }
                if (onMoveRight != null) {
                    IconButton(onClick = onMoveRight, modifier = Modifier.size(30.dp)) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Вправо", tint = Color.White)
                    }
                }
                if (isFullscreen && scale > 1.05f) {
                    TextButton(
                        onClick = { scale = 1f; offsetX = 0f; offsetY = 0f },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                    ) {
                        Text("Сброс ${String.format(Locale.US, "%.1fx", scale)}", color = Color.White, fontSize = 11.sp)
                    }
                }
            }

            Row(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .background(Color.Black.copy(alpha = 0.6f))
                    .padding(2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (camera.subStreamUrl.isNotBlank()) {
                    TextButton(
                        onClick = { useSubStream = !useSubStream },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                        modifier = Modifier.height(30.dp)
                    ) {
                        Text(
                            if (useSubStream) "SD" else "HD",
                            color = if (useSubStream) Color(0xFFFFB74D) else Color(0xFF4CAF50),
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp
                        )
                    }
                }
                IconButton(
                    onClick = {
                        capturePlayerScreenshot(playerViewRef) { bmp ->
                            if (bmp != null) {
                                scope.launch { saveBitmapToGalleryAsync(context, bmp, camera.name) }
                            } else {
                                Toast.makeText(context, "Дождитесь загрузки видеокадра", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(Icons.Default.PhotoCamera, contentDescription = "Скриншот", tint = Color.White, modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = { isMuted = !isMuted }, modifier = Modifier.size(32.dp)) {
                    Icon(
                        if (isMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                        contentDescription = "Звук",
                        tint = Color.White,
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(onClick = onToggleFullscreen, modifier = Modifier.size(32.dp)) {
                    Icon(
                        if (isFullscreen) Icons.Default.FullscreenExit else Icons.Default.Fullscreen,
                        contentDescription = "Экран",
                        tint = Color.White,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}
@Composable
fun CameraEditDialog(
    title: String,
    initialCamera: CameraItem?,
    onDismiss: () -> Unit,
    onSave: (String, String, String) -> Unit
) {
    var name by remember { mutableStateOf(initialCamera?.name ?: "Камера 1") }
    var ip by remember { mutableStateOf("192.168.1.100") }
    var port by remember { mutableStateOf("8554") }
    var path by remember { mutableStateOf("cam1") }
    var user by remember { mutableStateOf("admin") }
    var pass by remember { mutableStateOf("") }

    var fullUrl by remember { mutableStateOf(initialCamera?.rtspUrl ?: "rtsp://admin:@192.168.1.100:8554/cam1") }
    var subUrl by remember { mutableStateOf(initialCamera?.subStreamUrl ?: "") }
    var autoBuildEnabled by remember { mutableStateOf(initialCamera == null) }

    LaunchedEffect(ip, port, path, user, pass, autoBuildEnabled) {
        if (autoBuildEnabled) {
            val creds = if (user.isNotBlank()) {
                val encodedUser = try { URLEncoder.encode(user.trim(), "UTF-8") } catch (e: Exception) { user.trim() }
                val encodedPass = try { URLEncoder.encode(pass, "UTF-8") } catch (e: Exception) { pass }
                "$encodedUser:$encodedPass@"
            } else ""
            fullUrl = "rtsp://$creds${ip.trim()}:${port.trim()}/${path.trim()}"
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Название") }, singleLine = true)
                if (initialCamera == null) {
                    OutlinedTextField(value = ip, onValueChange = { autoBuildEnabled = true; ip = it }, label = { Text("IP вашего ПК") }, singleLine = true)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(value = port, onValueChange = { autoBuildEnabled = true; port = it }, label = { Text("RTSP порт") }, modifier = Modifier.weight(1f), singleLine = true)
                        OutlinedTextField(value = path, onValueChange = { autoBuildEnabled = true; path = it }, label = { Text("Путь (path)") }, modifier = Modifier.weight(1f), singleLine = true)
                    }
                    OutlinedTextField(value = user, onValueChange = { autoBuildEnabled = true; user = it }, label = { Text("Логин (admin)") }, singleLine = true)
                    OutlinedTextField(value = pass, onValueChange = { autoBuildEnabled = true; pass = it }, label = { Text("Пароль") }, visualTransformation = PasswordVisualTransformation(), singleLine = true)
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                }
                OutlinedTextField(value = fullUrl, onValueChange = { autoBuildEnabled = false; fullUrl = it }, label = { Text("Основной RTSP-путь (HD)") }, textStyle = LocalTextStyle.current.copy(fontSize = 12.sp), maxLines = 3)
                OutlinedTextField(value = subUrl, onValueChange = { subUrl = it }, label = { Text("Доп. RTSP-путь для сетки (SD, необязательно)") }, textStyle = LocalTextStyle.current.copy(fontSize = 12.sp), maxLines = 2)
            }
        },
        confirmButton = { Button(onClick = { onSave(name.ifBlank { "Камера" }, fullUrl.trim(), subUrl.trim()) }) { Text("Сохранить") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } }
    )
}
