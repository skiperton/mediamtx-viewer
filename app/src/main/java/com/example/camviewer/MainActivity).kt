package com.example.camviewer

import android.app.Activity
import android.content.Context
import android.net.TrafficStats
import android.os.Bundle
import android.os.Process
import android.util.Base64
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale
import java.util.UUID

// --- МОДЕЛИ ДАННЫХ ---

data class CameraItem(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val rtspUrl: String
)

data class StreamStats(
    val resolution: String = "Определяется...",
    val bitrateKbps: Int = 0,
    val fps: Float = 0f,
    val videoCodec: String = "Определяется..."
)

data class ArchiveSegment(
    val start: String,
    val duration: String
)

// --- ХРАНИЛИЩЕ КАМЕР ---

class CameraStorage(context: Context) {
    private val prefs = context.getSharedPreferences("cam_prefs", Context.MODE_PRIVATE)

    fun loadCameras(): List<CameraItem> {
        val raw = prefs.getString("cameras_json", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            List(arr.length()) { i ->
                val obj = arr.getJSONObject(i)
                CameraItem(
                    id = obj.getString("id"),
                    name = obj.getString("name"),
                    rtspUrl = obj.getString("rtspUrl")
                )
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun saveCameras(list: List<CameraItem>) {
        val arr = JSONArray()
        list.forEach { cam ->
            arr.put(JSONObject().apply {
                put("id", cam.id)
                put("name", cam.name)
                put("rtspUrl", cam.rtspUrl)
            })
        }
        prefs.edit().putString("cameras_json", arr.toString()).apply()
    }
}

// --- ГЛАВНАЯ АКТИВНОСТЬ ---

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    MainAppScreen()
                }
            }
        }
    }
}

@Composable
fun MainAppScreen() {
    val context = LocalContext.current
    var selectedTab by remember { mutableIntStateOf(0) }
    var showExitDialog by remember { mutableStateOf(false) }

    BackHandler {
        showExitDialog = true
    }

    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Default.Videocam, contentDescription = null) },
                    label = { Text("Камеры (RTSP)") }
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Default.History, contentDescription = null) },
                    label = { Text("Архив MediaMTX") }
                )
            }
        }
    ) { paddingValues ->
        Box(modifier = Modifier.padding(paddingValues).fillMaxSize()) {
            when (selectedTab) {
                0 -> LiveCamerasScreen(onRequestExit = { showExitDialog = true })
                1 -> ArchiveScreen()
            }
        }
    }

    if (showExitDialog) {
        AlertDialog(
            onDismissRequest = { showExitDialog = false },
            title = { Text("Выход из приложения") },
            text = { Text("Вы действительно хотите закрыть программу?") },
            confirmButton = {
                Button(onClick = {
                    (context as? Activity)?.finish()
                }) {
                    Text("Закрыть")
                }
            },
            dismissButton = {
                TextButton(onClick = { showExitDialog = false }) {
                    Text("Остаться")
                }
            }
        )
    }
}

// --- ЭКРАН 1: СЕТКА КАМЕР, СВОЙСТВА, ПОДТВЕРЖДЕНИЕ УДАЛЕНИЯ ---

@Composable
fun LiveCamerasScreen(onRequestExit: () -> Unit) {
    val context = LocalContext.current
    val storage = remember { CameraStorage(context) }
    var cameras by remember { mutableStateOf(storage.loadCameras()) }
    var fullscreenCamera by remember { mutableStateOf<CameraItem?>(null) }
    var showAddDialog by remember { mutableStateOf(false) }
    var gridColumns by remember { mutableIntStateOf(2) }

    var cameraToDelete by remember { mutableStateOf<CameraItem?>(null) }
    var cameraForInfo by remember { mutableStateOf<CameraItem?>(null) }
    val statsMap = remember { mutableStateMapOf<String, StreamStats>() }

    BackHandler(enabled = fullscreenCamera != null) {
        fullscreenCamera = null
    }

    if (fullscreenCamera != null) {
        val cam = fullscreenCamera!!
        Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
            RtspPlayerCard(
                camera = cam,
                isFullscreen = true,
                onToggleFullscreen = { fullscreenCamera = null },
                onShowInfo = { cameraForInfo = cam },
                onRequestDelete = null,
                onStatsUpdate = { stats -> statsMap[cam.id] = stats }
            )
        }
    } else {
        Column(modifier = Modifier.fillMaxSize().padding(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Камеры (${cameras.size})", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { gridColumns = if (gridColumns == 2) 1 else 2 }) {
                        Icon(
                            if (gridColumns == 2) Icons.Default.ViewAgenda else Icons.Default.GridView,
                            contentDescription = "Сетка"
                        )
                    }
                    Button(onClick = { showAddDialog = true }) {
                        Icon(Icons.Default.Add, contentDescription = null)
                        Spacer(Modifier.width(4.dp))
                        Text("Добавить")
                    }
                    IconButton(onClick = onRequestExit) {
                        Icon(Icons.Default.ExitToApp, contentDescription = "Выход")
                    }
                }
            }

            if (cameras.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("Нажмите «Добавить», чтобы указать RTSP-ссылку камеры", color = Color.Gray)
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(gridColumns),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(cameras, key = { it.id }) { cam ->
                        RtspPlayerCard(
                            camera = cam,
                            isFullscreen = false,
                            onToggleFullscreen = { fullscreenCamera = cam },
                            onShowInfo = { cameraForInfo = cam },
                            onRequestDelete = { cameraToDelete = cam },
                            onStatsUpdate = { stats -> statsMap[cam.id] = stats }
                        )
                    }
                }
            }
        }
    }

    if (showAddDialog) {
        AddCameraDialog(
            onDismiss = { showAddDialog = false },
            onAdd = { name, url ->
                val updated = cameras + CameraItem(name = name, rtspUrl = url)
                cameras = updated
                storage.saveCameras(updated)
                showAddDialog = false
            }
        )
    }

    if (cameraToDelete != null) {
        val target = cameraToDelete!!
        AlertDialog(
            onDismissRequest = { cameraToDelete = null },
            title = { Text("Удаление камеры") },
            text = { Text("Удалить камеру «${target.name}» из списка?") },
            confirmButton = {
                Button(
                    onClick = {
                        val updated = cameras.filterNot { it.id == target.id }
                        cameras = updated
                        statsMap.remove(target.id)
                        storage.saveCameras(updated)
                        cameraToDelete = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Удалить")
                }
            },
            dismissButton = {
                TextButton(onClick = { cameraToDelete = null }) {
                    Text("Отмена")
                }
            }
        )
    }

    // Всплывающее окно свойств камеры: разрешение, FPS, кодек, скорость приёма, адрес RTSP
    if (cameraForInfo != null) {
        val infoCam = cameraForInfo!!
        val currentStats = statsMap[infoCam.id] ?: StreamStats()
        val speedMbps = String.format(Locale.US, "%.2f Мбит/с", currentStats.bitrateKbps / 1000.0)
        val fpsFormatted = if (currentStats.fps > 0f) {
            String.format(Locale.US, "%.1f к/с (FPS)", currentStats.fps)
        } else {
            "Определяется..."
        }

        AlertDialog(
            onDismissRequest = { cameraForInfo = null },
            title = { Text("Свойства: ${infoCam.name}") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Разрешение:", fontSize = 12.sp, color = Color.Gray)
                            Text(currentStats.resolution, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Частота кадров:", fontSize = 12.sp, color = Color.Gray)
                            Text(fpsFormatted, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Видеокодек:", fontSize = 12.sp, color = Color.Gray)
                            Text(currentStats.videoCodec, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Скорость приёма:", fontSize = 12.sp, color = Color.Gray)
                            Text(
                                if (currentStats.bitrateKbps > 0) "${currentStats.bitrateKbps} кбит/с ($speedMbps)" else "Ожидается...",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    HorizontalDivider()

                    Column {
                        Text("Адрес RTSP:", fontSize = 12.sp, color = Color.Gray)
                        SelectionContainer {
                            Text(infoCam.rtspUrl, fontSize = 13.sp, color = Color(0xFF90CAF9))
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = { cameraForInfo = null }) {
                    Text("Закрыть")
                }
            }
        )
    }
}

fun formatCodecName(sampleMimeType: String?, codecs: String?): String {
    val base = when (sampleMimeType) {
        MimeTypes.VIDEO_H264 -> "H.264 (AVC)"
        MimeTypes.VIDEO_H265 -> "H.265 (HEVC)"
        MimeTypes.VIDEO_VP8 -> "VP8"
        MimeTypes.VIDEO_VP9 -> "VP9"
        MimeTypes.VIDEO_AV1 -> "AV1"
        MimeTypes.VIDEO_MP4V -> "MPEG-4"
        MimeTypes.VIDEO_H263 -> "H.263"
        else -> sampleMimeType?.substringAfter("/")?.uppercase(Locale.US) ?: "Неизвестно"
    }
    return if (!codecs.isNullOrBlank()) "$base [$codecs]" else base
}

@OptIn(UnstableApi::class)
@Composable
fun RtspPlayerCard(
    camera: CameraItem,
    isFullscreen: Boolean,
    onToggleFullscreen: () -> Unit,
    onShowInfo: () -> Unit,
    onRequestDelete: (() -> Unit)?,
    onStatsUpdate: (StreamStats) -> Unit
) {
    val context = LocalContext.current
    var isMuted by remember { mutableStateOf(!isFullscreen) }
    var statusText by remember { mutableStateOf("Подключение...") }
    var reconnectTrigger by remember { mutableIntStateOf(0) }

    var resolutionText by remember { mutableStateOf("Определяется...") }
    var bitrateKbps by remember { mutableIntStateOf(0) }
    var currentFps by remember { mutableFloatStateOf(0f) }
    var codecText by remember { mutableStateOf("Определяется...") }

    val exoPlayer = remember(camera.rtspUrl) {
        val rtspFactory = RtspMediaSource.Factory()
            .setForceUseRtpTcp(true)
            .setTimeoutMs(6000L)

        ExoPlayer.Builder(context)
            .setMediaSourceFactory(rtspFactory)
            .build()
    }

    LaunchedEffect(isMuted) {
        exoPlayer.volume = if (isMuted) 0f else 1f
    }

    LaunchedEffect(camera.rtspUrl, reconnectTrigger) {
        statusText = "Подключение..."
        exoPlayer.setMediaItem(MediaItem.fromUri(camera.rtspUrl))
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

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    resolutionText = "${videoSize.width} × ${videoSize.height}"
                    onStatsUpdate(StreamStats(resolutionText, bitrateKbps, currentFps, codecText))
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

    // Периодический подсчёт скорости приёма, FPS и определение видеокодека
    LaunchedEffect(exoPlayer, statusText) {
        val uid = Process.myUid()
        var prevRxBytes = TrafficStats.getUidRxBytes(uid)
        var prevRenderedFrames = exoPlayer.videoDecoderCounters?.renderedOutputBufferCount ?: 0
        var lastTimestampMs = System.currentTimeMillis()

        while (statusText == "В эфире") {
            delay(1500)
            val nowMs = System.currentTimeMillis()
            val elapsedSec = maxOf(0.5, (nowMs - lastTimestampMs) / 1000.0)
            lastTimestampMs = nowMs

            val videoFormat = exoPlayer.videoFormat
            if (videoFormat != null) {
                codecText = formatCodecName(videoFormat.sampleMimeType, videoFormat.codecs)
            }

            val counters = exoPlayer.videoDecoderCounters

            // Расчёт FPS: реальная частота отрисованных кадров декодером, либо frameRate из заголовка потока
            val renderedFrames = counters?.renderedOutputBufferCount ?: prevRenderedFrames
            val deltaFrames = maxOf(0, renderedFrames - prevRenderedFrames)
            prevRenderedFrames = renderedFrames

            val measuredFps = (deltaFrames / elapsedSec).toFloat()
            val headerFps = videoFormat?.frameRate ?: -1f
            currentFps = when {
                measuredFps > 0.5f -> measuredFps
                headerFps > 0f -> headerFps
                else -> currentFps
            }

            // Расчёт битрейта (скорости приёма): из заголовка потока или по реальному сетевому трафику приложения
            val videoBitrate = videoFormat?.bitrate ?: -1
            val audioBitrate = exoPlayer.audioFormat?.bitrate ?: 0
            val currentRxBytes = TrafficStats.getUidRxBytes(uid)

            val totalKbps = if (videoBitrate > 0) {
                (videoBitrate + maxOf(0, audioBitrate)) / 1000
            } else if (currentRxBytes != TrafficStats.UNSUPPORTED.toLong() && prevRxBytes != TrafficStats.UNSUPPORTED.toLong()) {
                val deltaBits = maxOf(0L, currentRxBytes - prevRxBytes) * 8
                ((deltaBits / elapsedSec) / 1000).toInt()
            } else {
                0
            }
            prevRxBytes = currentRxBytes
            bitrateKbps = totalKbps

            onStatsUpdate(StreamStats(resolutionText, bitrateKbps, currentFps, codecText))
        }
    }

    // Автопереподключение каждые 3 секунды при обрыве связи
    LaunchedEffect(statusText) {
        if (statusText.contains("Обрыв") || statusText.contains("завершён")) {
            delay(3000)
            reconnectTrigger++
        }
    }

    Card(
        modifier = if (isFullscreen) Modifier.fillMaxSize() else Modifier.fillMaxWidth().height(230.dp)
    ) {
        Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        player = exoPlayer
                        useController = false
                        layoutParams = FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                    }
                },
                modifier = Modifier.fillMaxSize().clickable { onToggleFullscreen() }
            )

            // Верхняя панель: название, статус, кнопка свойств (i) и удаления
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.6f))
                    .padding(horizontal = 8.dp, vertical = 4.dp)
                    .align(Alignment.TopCenter),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(camera.name, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Text(
                        statusText,
                        color = if (statusText == "В эфире") Color(0xFF4CAF50) else Color(0xFFFFB74D),
                        fontSize = 11.sp
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onShowInfo, modifier = Modifier.size(30.dp)) {
                        Icon(Icons.Default.Info, contentDescription = "Свойства", tint = Color.White)
                    }
                    if (onRequestDelete != null) {
                        IconButton(onClick = onRequestDelete, modifier = Modifier.size(30.dp)) {
                            Icon(Icons.Default.Delete, contentDescription = "Удалить", tint = Color.LightGray)
                        }
                    }
                }
            }

            // Нижняя панель: краткая телеметрия (разрешение, FPS, битрейт) + кнопки звука и полного экрана
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
                    .background(Color.Black.copy(alpha = 0.6f))
                    .padding(horizontal = 8.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val fpsLabel = if (currentFps > 0f) " • ${currentFps.toInt()} FPS" else ""
                val rateLabel = if (bitrateKbps > 0) " • $bitrateKbps кбит/с" else ""
                Text(
                    text = "$resolutionText$fpsLabel$rateLabel",
                    color = Color.LightGray,
                    fontSize = 11.sp,
                    modifier = Modifier.weight(1f)
                )
                Row {
                    IconButton(onClick = { isMuted = !isMuted }, modifier = Modifier.size(32.dp)) {
                        Icon(
                            if (isMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                            contentDescription = "Звук",
                            tint = Color.White
                        )
                    }
                    IconButton(onClick = onToggleFullscreen, modifier = Modifier.size(32.dp)) {
                        Icon(
                            if (isFullscreen) Icons.Default.FullscreenExit else Icons.Default.Fullscreen,
                            contentDescription = "Экран",
                            tint = Color.White
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun AddCameraDialog(onDismiss: () -> Unit, onAdd: (String, String) -> Unit) {
    var name by remember { mutableStateOf("Камера 1") }
    var ip by remember { mutableStateOf("192.168.1.100") }
    var port by remember { mutableStateOf("8554") }
    var path by remember { mutableStateOf("cam1") }
    var user by remember { mutableStateOf("admin") }
    var pass by remember { mutableStateOf("") }
    var fullUrl by remember { mutableStateOf("rtsp://admin:@192.168.1.100:8554/cam1") }

    LaunchedEffect(ip, port, path, user, pass) {
        val creds = if (user.isNotBlank()) {
            val encodedUser = try { URLEncoder.encode(user.trim(), "UTF-8") } catch (e: Exception) { user.trim() }
            val encodedPass = try { URLEncoder.encode(pass, "UTF-8") } catch (e: Exception) { pass }
            "$encodedUser:$encodedPass@"
        } else ""
        fullUrl = "rtsp://$creds${ip.trim()}:${port.trim()}/${path.trim()}"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Добавить камеру MediaMTX") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Название") }, singleLine = true)
                OutlinedTextField(value = ip, onValueChange = { ip = it }, label = { Text("IP вашего ПК") }, singleLine = true)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = port, onValueChange = { port = it }, label = { Text("RTSP порт") }, modifier = Modifier.weight(1f), singleLine = true)
                    OutlinedTextField(value = path, onValueChange = { path = it }, label = { Text("Путь (path)") }, modifier = Modifier.weight(1f), singleLine = true)
                }
                OutlinedTextField(value = user, onValueChange = { user = it }, label = { Text("Логин (admin)") }, singleLine = true)
                OutlinedTextField(
                    value = pass,
                    onValueChange = { pass = it },
                    label = { Text("Пароль") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true
                )
                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                OutlinedTextField(
                    value = fullUrl,
                    onValueChange = { fullUrl = it },
                    label = { Text("Полный RTSP-путь") },
                    textStyle = LocalTextStyle.current.copy(fontSize = 12.sp),
                    maxLines = 3
                )
            }
        },
        confirmButton = {
            Button(onClick = {
                onAdd(name.ifBlank { path }, fullUrl.trim())
            }) {
                Text("Сохранить")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        }
    )
}

// --- ЭКРАН 2: АРХИВ MEDIAMTX ---

@OptIn(UnstableApi::class)
@Composable
fun ArchiveScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var ip by remember { mutableStateOf("192.168.1.100") }
    var port by remember { mutableStateOf("9996") }
    var path by remember { mutableStateOf("cam1") }
    var admin by remember { mutableStateOf("admin") }
    var password by remember { mutableStateOf("") }
    var start by remember { mutableStateOf("2026-12-19T20:00:00Z") }
    var duration by remember { mutableStateOf("600") }

    var segments by remember { mutableStateOf<List<ArchiveSegment>>(emptyList()) }
    var infoMessage by remember { mutableStateOf("") }
    var currentPlayUrl by remember { mutableStateOf<String?>(null) }

    val archivePlayer = remember {
        ExoPlayer.Builder(context).build()
    }

    DisposableEffect(Unit) {
        onDispose { archivePlayer.release() }
    }

    fun playArchiveSegment() {
        val cleanIp = ip.trim()
        val cleanPort = port.trim()
        val encodedPath = URLEncoder.encode(path.trim(), "UTF-8")
        val encodedStart = URLEncoder.encode(start.trim(), "UTF-8")
        val cleanDuration = duration.trim()

        val url = "http://$cleanIp:$cleanPort/get?path=$encodedPath&start=$encodedStart&duration=$cleanDuration"
        currentPlayUrl = url

        val headers = mutableMapOf<String, String>()
        if (admin.isNotBlank()) {
            val auth = "Basic " + Base64.encodeToString("${admin.trim()}:$password".toByteArray(), Base64.NO_WRAP)
            headers["Authorization"] = auth
        }

        val httpFactory = DefaultHttpDataSource.Factory()
            .setDefaultRequestProperties(headers)
            .setAllowCrossProtocolRedirects(true)

        val mediaSource = DefaultMediaSourceFactory(httpFactory)
            .createMediaSource(MediaItem.fromUri(url))

        archivePlayer.setMediaSource(mediaSource)
        archivePlayer.prepare()
        archivePlayer.playWhenReady = true
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text("Архив сервера MediaMTX", fontSize = 20.sp, fontWeight = FontWeight.Bold)

        if (currentPlayUrl != null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(220.dp)
                    .background(Color.Black)
            ) {
                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            player = archivePlayer
                            useController = true
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = ip,
                onValueChange = { ip = it },
                label = { Text("IP_вашего_ПК") },
                modifier = Modifier.weight(2f),
                singleLine = true
            )
            OutlinedTextField(
                value = port,
                onValueChange = { port = it },
                label = { Text("Порт") },
                modifier = Modifier.weight(1f),
                singleLine = true
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = admin,
                onValueChange = { admin = it },
                label = { Text("Логин (admin)") },
                modifier = Modifier.weight(1f),
                singleLine = true
            )
            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                label = { Text("Пароль") },
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.weight(1f),
                singleLine = true
            )
        }

        OutlinedTextField(
            value = path,
            onValueChange = { path = it },
            label = { Text("Камера (path, например cam1)") },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = start,
                onValueChange = { start = it },
                label = { Text("start (ISO время)") },
                modifier = Modifier.weight(2f),
                singleLine = true
            )
            OutlinedTextField(
                value = duration,
                onValueChange = { duration = it },
                label = { Text("duration (сек)") },
                modifier = Modifier.weight(1f),
                singleLine = true
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            Button(
                onClick = { playArchiveSegment() },
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Default.PlayArrow, contentDescription = null)
                Spacer(Modifier.width(4.dp))
                Text("Воспроизвести")
            }

            OutlinedButton(
                onClick = {
                    scope.launch {
                        infoMessage = "Загрузка списка записей..."
                        segments = fetchMediaMtxSegments(ip.trim(), port.trim(), path.trim(), admin.trim(), password)
                        infoMessage = if (segments.isEmpty()) "Записи не найдены или ошибка доступа" else "Найдено записей: ${segments.size}"
                    }
                },
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Default.Refresh, contentDescription = null)
                Spacer(Modifier.width(4.dp))
                Text("Список с ПК")
            }
        }

        if (infoMessage.isNotEmpty()) {
            Text(infoMessage, color = Color(0xFFFFB74D), fontSize = 13.sp)
        }

        segments.forEach { seg ->
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        start = seg.start
                        duration = seg.duration
                        playArchiveSegment()
                    }
            ) {
                Row(
                    modifier = Modifier.padding(12.dp).fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text("Начало: ${seg.start}", fontWeight = FontWeight.Medium, fontSize = 14.sp)
                        Text("Длительность: ${seg.duration} сек.", color = Color.Gray, fontSize = 12.sp)
                    }
                    Icon(Icons.Default.PlayCircle, contentDescription = "Играть")
                }
            }
        }
    }
}

suspend fun fetchMediaMtxSegments(
    ip: String,
    port: String,
    path: String,
    user: String,
    pass: String
): List<ArchiveSegment> = withContext(Dispatchers.IO) {
    try {
        val encodedPath = URLEncoder.encode(path, "UTF-8")
        val url = "http://$ip:$port/list?path=$encodedPath"
        val reqBuilder = Request.Builder().url(url)

        if (user.isNotEmpty()) {
            val auth = "Basic " + Base64.encodeToString("$user:$pass".toByteArray(), Base64.NO_WRAP)
            reqBuilder.header("Authorization", auth)
        }

        OkHttpClient().newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) return@withContext emptyList()
            val body = resp.body?.string() ?: return@withContext emptyList()
            val arr = JSONArray(body)
            val list = mutableListOf<ArchiveSegment>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                list.add(
                    ArchiveSegment(
                        start = obj.getString("start"),
                        duration = obj.getDouble("duration").toString()
                    )
                )
            }
            list.reversed()
        }
    } catch (e: Exception) {
        emptyList()
    }
}
