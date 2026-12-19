package com.example.camviewer

import android.app.Activity
import android.app.DatePickerDialog
import android.app.DownloadManager
import android.app.TimePickerDialog
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.TrafficStats
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Process
import android.provider.MediaStore
import android.util.Base64
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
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
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

// --- МОДЕЛИ ДАННЫХ ---

data class CameraItem(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val rtspUrl: String,
    val subRtspUrl: String = "" // Дополнительный поток (SD) для сетки
)

data class StreamStats(
    val resolution: String = "Определяется...",
    val bitrateKbps: Int = 0,
    val fps: Float = 0f,
    val videoCodec: String = "Определяется..."
)

data class ArchiveSettings(
    val ip: String = "192.168.1.100",
    val port: String = "9996",
    val path: String = "cam1",
    val admin: String = "admin",
    val password: String = "",
    val start: String = "2026-12-19T20:00:00Z",
    val duration: String = "600"
)

data class AppNetworkSettings(
    val useTcp: Boolean = true,
    val lowLatencyMode: Boolean = true,
    val keepScreenOn: Boolean = true
)

data class ArchiveSegment(
    val start: String,
    val duration: String
)

// --- ХРАНИЛИЩЕ НАСТРОЕК И КАМЕР ---

class AppStorage(context: Context) {
    private val prefs = context.getSharedPreferences("cam_prefs_v2", Context.MODE_PRIVATE)

    fun loadCameras(): List<CameraItem> {
        val raw = prefs.getString("cameras_json", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            List(arr.length()) { i ->
                val obj = arr.getJSONObject(i)
                CameraItem(
                    id = obj.getString("id"),
                    name = obj.getString("name"),
                    rtspUrl = obj.getString("rtspUrl"),
                    subRtspUrl = obj.optString("subRtspUrl", "")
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
                put("subRtspUrl", cam.subRtspUrl)
            })
        }
        prefs.edit().putString("cameras_json", arr.toString()).apply()
    }

    fun loadArchiveSettings(): ArchiveSettings {
        return ArchiveSettings(
            ip = prefs.getString("arch_ip", "192.168.1.100") ?: "192.168.1.100",
            port = prefs.getString("arch_port", "9996") ?: "9996",
            path = prefs.getString("arch_path", "cam1") ?: "cam1",
            admin = prefs.getString("arch_admin", "admin") ?: "admin",
            password = prefs.getString("arch_pass", "") ?: "",
            start = prefs.getString("arch_start", "2026-12-19T20:00:00Z") ?: "2026-12-19T20:00:00Z",
            duration = prefs.getString("arch_duration", "600") ?: "600"
        )
    }

    fun saveArchiveSettings(s: ArchiveSettings) {
        prefs.edit()
            .putString("arch_ip", s.ip)
            .putString("arch_port", s.port)
            .putString("arch_path", s.path)
            .putString("arch_admin", s.admin)
            .putString("arch_pass", s.password)
            .putString("arch_start", s.start)
            .putString("arch_duration", s.duration)
            .apply()
    }

    fun loadNetworkSettings(): AppNetworkSettings {
        return AppNetworkSettings(
            useTcp = prefs.getBoolean("net_tcp", true),
            lowLatencyMode = prefs.getBoolean("net_low_latency", true),
            keepScreenOn = prefs.getBoolean("keep_screen_on", true)
        )
    }

    fun saveNetworkSettings(n: AppNetworkSettings) {
        prefs.edit()
            .putBoolean("net_tcp", n.useTcp)
            .putBoolean("net_low_latency", n.lowLatencyMode)
            .putBoolean("keep_screen_on", n.keepScreenOn)
            .apply()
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
    val storage = remember { AppStorage(context) }
    var selectedTab by remember { mutableIntStateOf(0) }
    var showExitDialog by remember { mutableStateOf(false) }
    var netSettings by remember { mutableStateOf(storage.loadNetworkSettings()) }

    // Управление запретом выключения экрана
    LaunchedEffect(netSettings.keepScreenOn) {
        val window = (context as? Activity)?.window
        if (netSettings.keepScreenOn) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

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
                0 -> LiveCamerasScreen(
                    storage = storage,
                    netSettings = netSettings,
                    onUpdateNetSettings = {
                        netSettings = it
                        storage.saveNetworkSettings(it)
                    },
                    onRequestExit = { showExitDialog = true }
                )
                1 -> ArchiveScreen(storage = storage)
            }
        }
    }

    if (showExitDialog) {
        AlertDialog(
            onDismissRequest = { showExitDialog = false },
            title = { Text("Выход из приложения") },
            text = { Text("Вы действительно хотите закрыть программу?") },
            confirmButton = {
                Button(onClick = { (context as? Activity)?.finish() }) {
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

// --- ЭКРАН 1: СЕТКА КАМЕР, СОРТИРОВКА, РЕДАКТИРОВАНИЕ, ЗУМ, СКРИНШОТЫ ---

@Composable
fun LiveCamerasScreen(
    storage: AppStorage,
    netSettings: AppNetworkSettings,
    onUpdateNetSettings: (AppNetworkSettings) -> Unit,
    onRequestExit: () -> Unit
) {
    var cameras by remember { mutableStateOf(storage.loadCameras()) }
    var fullscreenCamera by remember { mutableStateOf<CameraItem?>(null) }
    var showAddDialog by remember { mutableStateOf(false) }
    var cameraToEdit by remember { mutableStateOf<CameraItem?>(null) }
    var showNetSettingsDialog by remember { mutableStateOf(false) }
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
                index = 0,
                totalCount = 1,
                isFullscreen = true,
                netSettings = netSettings,
                onToggleFullscreen = { fullscreenCamera = null },
                onShowInfo = { cameraForInfo = cam },
                onEdit = { cameraToEdit = cam },
                onMoveLeft = null,
                onMoveRight = null,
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
                Text("Камеры (${cameras.size})", fontSize = 19.sp, fontWeight = FontWeight.Bold)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { showNetSettingsDialog = true }) {
                        Icon(Icons.Default.Tune, contentDescription = "Настройки потока")
                    }
                    IconButton(onClick = { gridColumns = if (gridColumns == 2) 1 else 2 }) {
                        Icon(
                            if (gridColumns == 2) Icons.Default.ViewAgenda else Icons.Default.GridView,
                            contentDescription = "Сетка"
                        )
                    }
                    Button(
                        onClick = { showAddDialog = true },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Добавить", fontSize = 13.sp)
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
                    itemsIndexed(cameras, key = { _, cam -> cam.id }) { index, cam ->
                        RtspPlayerCard(
                            camera = cam,
                            index = index,
                            totalCount = cameras.size,
                            isFullscreen = false,
                            netSettings = netSettings,
                            onToggleFullscreen = { fullscreenCamera = cam },
                            onShowInfo = { cameraForInfo = cam },
                            onEdit = { cameraToEdit = cam },
                            onMoveLeft = if (index > 0) {
                                {
                                    val mutable = cameras.toMutableList()
                                    val item = mutable.removeAt(index)
                                    mutable.add(index - 1, item)
                                    cameras = mutable
                                    storage.saveCameras(mutable)
                                }
                            } else null,
                            onMoveRight = if (index < cameras.size - 1) {
                                {
                                    val mutable = cameras.toMutableList()
                                    val item = mutable.removeAt(index)
                                    mutable.add(index + 1, item)
                                    cameras = mutable
                                    storage.saveCameras(mutable)
                                }
                            } else null,
                            onRequestDelete = { cameraToDelete = cam },
                            onStatsUpdate = { stats -> statsMap[cam.id] = stats }
                        )
                    }
                }
            }
        }
    }

    // Окно добавления новой камеры
    if (showAddDialog) {
        CameraFormDialog(
            title = "Добавить камеру MediaMTX",
            initialCamera = null,
            onDismiss = { showAddDialog = false },
            onSave = { name, mainUrl, subUrl ->
                val updated = cameras + CameraItem(name = name, rtspUrl = mainUrl, subRtspUrl = subUrl)
                cameras = updated
                storage.saveCameras(updated)
                showAddDialog = false
            }
        )
    }

    // Окно редактирования существующей камеры
    if (cameraToEdit != null) {
        val editing = cameraToEdit!!
        CameraFormDialog(
            title = "Редактировать: ${editing.name}",
            initialCamera = editing,
            onDismiss = { cameraToEdit = null },
            onSave = { name, mainUrl, subUrl ->
                val updated = cameras.map {
                    if (it.id == editing.id) it.copy(name = name, rtspUrl = mainUrl, subRtspUrl = subUrl) else it
                }
                cameras = updated
                if (fullscreenCamera?.id == editing.id) {
                    fullscreenCamera = updated.find { it.id == editing.id }
                }
                storage.saveCameras(updated)
                cameraToEdit = null
            }
        )
    }

    // Окно настроек сети, транспорта и экрана
    if (showNetSettingsDialog) {
        AlertDialog(
            onDismissRequest = { showNetSettingsDialog = false },
            title = { Text("Настройки потока и экрана") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Протокол RTP поверх TCP", fontWeight = FontWeight.Medium)
                            Text("Стабильнее через интернет, без рассыпания кадров", fontSize = 12.sp, color = Color.Gray)
                        }
                        Switch(
                            checked = netSettings.useTcp,
                            onCheckedChange = { onUpdateNetSettings(netSettings.copy(useTcp = it)) }
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Минимальная задержка (Wi-Fi)", fontWeight = FontWeight.Medium)
                            Text("Буфер 0.3 сек вместо 2.5 сек", fontSize = 12.sp, color = Color.Gray)
                        }
                        Switch(
                            checked = netSettings.lowLatencyMode,
                            onCheckedChange = { onUpdateNetSettings(netSettings.copy(lowLatencyMode = it)) }
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Не выключать экран", fontWeight = FontWeight.Medium)
                            Text("Дисплей остаётся активным во время просмотра", fontSize = 12.sp, color = Color.Gray)
                        }
                        Switch(
                            checked = netSettings.keepScreenOn,
                            onCheckedChange = { onUpdateNetSettings(netSettings.copy(keepScreenOn = it)) }
                        )
                    }
                }
            },
            confirmButton = {
                Button(onClick = { showNetSettingsDialog = false }) { Text("Готово") }
            }
        )
    }

    // Подтверждение удаления камеры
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
                TextButton(onClick = { cameraToDelete = null }) { Text("Отмена") }
            }
        )
    }

    // Свойства камеры (разрешение, FPS, кодек, битрейт, URL)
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
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Разрешение:", fontSize = 12.sp, color = Color.Gray)
                            Text(currentStats.resolution, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Частота кадров:", fontSize = 12.sp, color = Color.Gray)
                            Text(fpsFormatted, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                        }
                    }

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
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
                        Text("Основной поток (HD):", fontSize = 12.sp, color = Color.Gray)
                        SelectionContainer {
                            Text(infoCam.rtspUrl, fontSize = 12.sp, color = Color(0xFF90CAF9))
                        }
                    }

                    if (infoCam.subRtspUrl.isNotBlank()) {
                        Column {
                            Text("Доп. поток для сетки (SD):", fontSize = 12.sp, color = Color.Gray)
                            SelectionContainer {
                                Text(infoCam.subRtspUrl, fontSize = 12.sp, color = Color(0xFFA5D6A7))
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = { cameraForInfo = null }) { Text("Закрыть") }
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

// Поиск TextureView внутри PlayerView для захвата скриншота кадра
fun findTextureView(view: View?): TextureView? {
    if (view == null) return null
    if (view is TextureView) return view
    if (view is ViewGroup) {
        for (i in 0 until view.childCount) {
            val found = findTextureView(view.getChildAt(i))
            if (found != null) return found
        }
    }
    return null
}

fun saveBitmapToGallery(context: Context, bitmap: Bitmap, cameraName: String) {
    val safeName = cameraName.replace(Regex("[^a-zA-Zа-яА-Я0-9_-]"), "_")
    val timeStamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(System.currentTimeMillis())
    val fileName = "CAM_${safeName}_$timeStamp.jpg"

    try {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/MediaMTX")
            }
        }
        val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        if (uri != null) {
            context.contentResolver.openOutputStream(uri)?.use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)
            }
            Toast.makeText(context, "Скриншот сохранён в Галерею ($fileName)", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(context, "Не удалось создать файл скриншота", Toast.LENGTH_SHORT).show()
        }
    } catch (e: Exception) {
        Toast.makeText(context, "Ошибка сохранения скриншота: ${e.message}", Toast.LENGTH_SHORT).show()
    }
}

@OptIn(UnstableApi::class)
@Composable
fun RtspPlayerCard(
    camera: CameraItem,
    index: Int,
    totalCount: Int,
    isFullscreen: Boolean,
    netSettings: AppNetworkSettings,
    onToggleFullscreen: () -> Unit,
    onShowInfo: () -> Unit,
    onEdit: () -> Unit,
    onMoveLeft: (() -> Unit)?,
    onMoveRight: (() -> Unit)?,
    onRequestDelete: (() -> Unit)?,
    onStatsUpdate: (StreamStats) -> Unit
) {
    val context = LocalContext.current
    var isMuted by remember { mutableStateOf(!isFullscreen) }
    var forceHdInGrid by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf("Подключение...") }
    var reconnectTrigger by remember { mutableIntStateOf(0) }

    var resolutionText by remember { mutableStateOf("Определяется...") }
    var bitrateKbps by remember { mutableIntStateOf(0) }
    var currentFps by remember { mutableFloatStateOf(0f) }
    var codecText by remember { mutableStateOf("Определяется...") }

    // Цифровой зум (pinch-to-zoom) в полноэкранном режиме
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var playerViewRef by remember { mutableStateOf<PlayerView?>(null) }

    // Выбор потока: в полном экране всегда HD, в сетке — SD (если задан и не включён ручной HD)
    val hasSubStream = camera.subRtspUrl.isNotBlank()
    val useSubStream = !isFullscreen && hasSubStream && !forceHdInGrid
    val activeUrl = if (useSubStream) camera.subRtspUrl else camera.rtspUrl

    val exoPlayer = remember(activeUrl, netSettings.useTcp, netSettings.lowLatencyMode) {
        val rtspFactory = RtspMediaSource.Factory()
            .setForceUseRtpTcp(netSettings.useTcp)
            .setTimeoutMs(6000L)

        val loadControl = if (netSettings.lowLatencyMode) {
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(300, 1000, 200, 300)
                .build()
        } else {
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(2000, 5000, 1000, 1500)
                .build()
        }

        ExoPlayer.Builder(context)
            .setMediaSourceFactory(rtspFactory)
            .setLoadControl(loadControl)
            .build()
    }

    LaunchedEffect(isMuted) {
        exoPlayer.volume = if (isMuted) 0f else 1f
    }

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

    // Телеметрия (FPS, кодек, скорость приёма)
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

    LaunchedEffect(statusText) {
        if (statusText.contains("Обрыв") || statusText.contains("завершён")) {
            delay(3000)
            reconnectTrigger++
        }
    }

    Card(
        modifier = if (isFullscreen) Modifier.fillMaxSize() else Modifier.fillMaxWidth().height(235.dp)
    ) {
        Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
            val zoomModifier = if (isFullscreen) {
                Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            val newScale = (scale * zoom).coerceIn(1f, 5f)
                            scale = newScale
                            offset = if (newScale == 1f) Offset.Zero else offset + pan
                        }
                    }
                    .graphicsLayer(
                        scaleX = scale,
                        scaleY = scale,
                        translationX = offset.x,
                        translationY = offset.y
                    )
            } else {
                Modifier.fillMaxSize().clickable { onToggleFullscreen() }
            }

            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        player = exoPlayer
                        useController = false
                        // Используем TextureView (surface_type = texture_view программно через default), чтобы работал скриншот
                        layoutParams = FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                    }.also { playerViewRef = it }
                },
                modifier = zoomModifier
            )

            // Верхняя панель: название, статус, сортировка, редактирование, свойства (i), удаление
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.65f))
                    .padding(horizontal = 6.dp, vertical = 4.dp)
                    .align(Alignment.TopCenter),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(camera.name, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp, maxLines = 1)
                    Text(
                        statusText,
                        color = if (statusText == "В эфире") Color(0xFF4CAF50) else Color(0xFFFFB74D),
                        fontSize = 10.sp
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (onMoveLeft != null) {
                        IconButton(onClick = onMoveLeft, modifier = Modifier.size(26.dp)) {
                            Icon(Icons.Default.KeyboardArrowLeft, contentDescription = "Влево", tint = Color.White)
                        }
                    }
                    if (onMoveRight != null) {
                        IconButton(onClick = onMoveRight, modifier = Modifier.size(26.dp)) {
                            Icon(Icons.Default.KeyboardArrowRight, contentDescription = "Вправо", tint = Color.White)
                        }
                    }
                    IconButton(onClick = onEdit, modifier = Modifier.size(26.dp)) {
                        Icon(Icons.Default.Edit, contentDescription = "Изменить", tint = Color.White)
                    }
                    IconButton(onClick = onShowInfo, modifier = Modifier.size(26.dp)) {
                        Icon(Icons.Default.Info, contentDescription = "Свойства", tint = Color.White)
                    }
                    if (onRequestDelete != null) {
                        IconButton(onClick = onRequestDelete, modifier = Modifier.size(26.dp)) {
                            Icon(Icons.Default.Delete, contentDescription = "Удалить", tint = Color.LightGray)
                        }
                    }
                }
            }

            // Нижняя панель: телеметрия + HD/SD + Скриншот + Звук + Полный экран
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
                    .background(Color.Black.copy(alpha = 0.65f))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val fpsLabel = if (currentFps > 0f) " • ${currentFps.toInt()} FPS" else ""
                Text(
                    text = "$resolutionText$fpsLabel",
                    color = Color.LightGray,
                    fontSize = 10.sp,
                    modifier = Modifier.weight(1f),
                    maxLines = 1
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (hasSubStream && !isFullscreen) {
                        TextButton(
                            onClick = { forceHdInGrid = !forceHdInGrid },
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                            modifier = Modifier.height(28.dp)
                        ) {
                            Text(
                                if (useSubStream) "SD" else "HD",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (useSubStream) Color(0xFFFFB74D) else Color(0xFF4CAF50)
                            )
                        }
                    }
                    if (isFullscreen && scale > 1.05f) {
                        IconButton(onClick = { scale = 1f; offset = Offset.Zero }, modifier = Modifier.size(30.dp)) {
                            Icon(Icons.Default.ZoomOutMap, contentDescription = "Сброс зума", tint = Color.White)
                        }
                    }
                    // Кнопка скриншота в галерею
                    IconButton(
                        onClick = {
                            val tex = findTextureView(playerViewRef)
                            val bmp = tex?.bitmap
                            if (bmp != null) {
                                saveBitmapToGallery(context, bmp, camera.name)
                            } else {
                                Toast.makeText(context, "Дождитесь загрузки видео для скриншота", Toast.LENGTH_SHORT).show()
                            }
                        },
                        modifier = Modifier.size(30.dp)
                    ) {
                        Icon(Icons.Default.PhotoCamera, contentDescription = "Скриншот", tint = Color.White)
                    }
                    IconButton(onClick = { isMuted = !isMuted }, modifier = Modifier.size(30.dp)) {
                        Icon(
                            if (isMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                            contentDescription = "Звук",
                            tint = Color.White
                        )
                    }
                    IconButton(onClick = onToggleFullscreen, modifier = Modifier.size(30.dp)) {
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

// Универсальный диалог добавления и редактирования камеры (основной + доп. поток)
@Composable
fun CameraFormDialog(
    title: String,
    initialCamera: CameraItem?,
    onDismiss: () -> Unit,
    onSave: (name: String, mainUrl: String, subUrl: String) -> Unit
) {
    // Разбираем существующий URL при редактировании, если он передан
    val parsed = remember(initialCamera) {
        if (initialCamera == null) null
        else try {
            val uri = URI(initialCamera.rtspUrl)
            val userInfo = uri.userInfo ?: ""
            val user = if (userInfo.contains(":")) URLDecoder.decode(userInfo.substringBefore(":"), "UTF-8") else userInfo
            val pass = if (userInfo.contains(":")) URLDecoder.decode(userInfo.substringAfter(":"), "UTF-8") else ""
            val host = uri.host ?: "192.168.1.100"
            val port = if (uri.port > 0) uri.port.toString() else "8554"
            val path = uri.path?.removePrefix("/") ?: "cam1"
            listOf(host, port, path, user, pass)
        } catch (e: Exception) {
            null
        }
    }

    var name by remember { mutableStateOf(initialCamera?.name ?: "Камера 1") }
    var ip by remember { mutableStateOf(parsed?.get(0) ?: "192.168.1.100") }
    var port by remember { mutableStateOf(parsed?.get(1) ?: "8554") }
    var path by remember { mutableStateOf(parsed?.get(2) ?: "cam1") }
    var subPath by remember { mutableStateOf("") }
    var user by remember { mutableStateOf(parsed?.get(3) ?: "admin") }
    var pass by remember { mutableStateOf(parsed?.get(4) ?: "") }

    var fullMainUrl by remember { mutableStateOf(initialCamera?.rtspUrl ?: "rtsp://admin:@192.168.1.100:8554/cam1") }
    var fullSubUrl by remember { mutableStateOf(initialCamera?.subRtspUrl ?: "") }
    var isInitialized by remember { mutableStateOf(initialCamera != null) }

    LaunchedEffect(ip, port, path, subPath, user, pass) {
        if (isInitialized) {
            isInitialized = false
            return@LaunchedEffect
        }
        val creds = if (user.isNotBlank()) {
            val encodedUser = try { URLEncoder.encode(user.trim(), "UTF-8") } catch (e: Exception) { user.trim() }
            val encodedPass = try { URLEncoder.encode(pass, "UTF-8") } catch (e: Exception) { pass }
            "$encodedUser:$encodedPass@"
        } else ""
        fullMainUrl = "rtsp://$creds${ip.trim()}:${port.trim()}/${path.trim()}"
        fullSubUrl = if (subPath.isNotBlank()) {
            "rtsp://$creds${ip.trim()}:${port.trim()}/${subPath.trim()}"
        } else ""
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Название камеры") }, singleLine = true)
                OutlinedTextField(value = ip, onValueChange = { ip = it }, label = { Text("IP вашего ПК") }, singleLine = true)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = port, onValueChange = { port = it }, label = { Text("RTSP порт") }, modifier = Modifier.weight(1f), singleLine = true)
                    OutlinedTextField(value = path, onValueChange = { path = it }, label = { Text("Путь HD (path)") }, modifier = Modifier.weight(1f), singleLine = true)
                }
                OutlinedTextField(
                    value = subPath,
                    onValueChange = { subPath = it },
                    label = { Text("Доп. путь SD для сетки (необязательно)") },
                    singleLine = true
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = user, onValueChange = { user = it }, label = { Text("Логин") }, modifier = Modifier.weight(1f), singleLine = true)
                    OutlinedTextField(
                        value = pass,
                        onValueChange = { pass = it },
                        label = { Text("Пароль") },
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.weight(1f),
                        singleLine = true
                    )
                }
                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                OutlinedTextField(
                    value = fullMainUrl,
                    onValueChange = { fullMainUrl = it },
                    label = { Text("Полный RTSP-путь (HD)") },
                    textStyle = LocalTextStyle.current.copy(fontSize = 12.sp),
                    maxLines = 2
                )
                if (fullSubUrl.isNotBlank()) {
                    OutlinedTextField(
                        value = fullSubUrl,
                        onValueChange = { fullSubUrl = it },
                        label = { Text("Полный RTSP-путь (SD)") },
                        textStyle = LocalTextStyle.current.copy(fontSize = 12.sp),
                        maxLines = 2
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                onSave(name.ifBlank { path }, fullMainUrl.trim(), fullSubUrl.trim())
            }) {
                Text("Сохранить")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        }
    )
}

// --- ЭКРАН 2: АРХИВ MEDIAMTX (СОХРАНЕНИЕ ПОЛЕЙ, КАЛЕНДАРЬ, СКОРОСТЬ, СКАЧИВАНИЕ MP4) ---

@OptIn(UnstableApi::class)
@Composable
fun ArchiveScreen(storage: AppStorage) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val savedCameras = remember { storage.loadCameras() }
    val initialSettings = remember { storage.loadArchiveSettings() }

    var ip by remember { mutableStateOf(initialSettings.ip) }
    var port by remember { mutableStateOf(initialSettings.port) }
    var path by remember { mutableStateOf(initialSettings.path) }
    var admin by remember { mutableStateOf(initialSettings.admin) }
    var password by remember { mutableStateOf(initialSettings.password) }
    var start by remember { mutableStateOf(initialSettings.start) }
    var duration by remember { mutableStateOf(initialSettings.duration) }

    var playbackSpeed by remember { mutableFloatStateOf(1.0f) }
    var segments by remember { mutableStateOf<List<ArchiveSegment>>(emptyList()) }
    var infoMessage by remember { mutableStateOf("") }
    var currentPlayUrl by remember { mutableStateOf<String?>(null) }

    // Автосохранение параметров архива при любом изменении
    LaunchedEffect(ip, port, path, admin, password, start, duration) {
        storage.saveArchiveSettings(ArchiveSettings(ip, port, path, admin, password, start, duration))
    }

    val archivePlayer = remember {
        ExoPlayer.Builder(context).build()
    }

    LaunchedEffect(playbackSpeed) {
        archivePlayer.setPlaybackSpeed(playbackSpeed)
    }

    DisposableEffect(Unit) {
        onDispose { archivePlayer.release() }
    }

    fun buildGetUrl(): String {
        val cleanIp = ip.trim()
        val cleanPort = port.trim()
        val encodedPath = URLEncoder.encode(path.trim(), "UTF-8")
        val encodedStart = URLEncoder.encode(start.trim(), "UTF-8")
        val cleanDuration = duration.trim()
        return "http://$cleanIp:$cleanPort/get?path=$encodedPath&start=$encodedStart&duration=$cleanDuration"
    }

    fun playArchiveSegment() {
        val url = buildGetUrl()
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
        archivePlayer.setPlaybackSpeed(playbackSpeed)
        archivePlayer.prepare()
        archivePlayer.playWhenReady = true
    }

    fun downloadArchiveSegment() {
        try {
            val url = buildGetUrl()
            val safeFileTime = start.trim().replace(":", "-").replace("T", "_").replace("Z", "")
            val fileName = "MediaMTX_${path.trim()}_$safeFileTime.mp4"

            val request = DownloadManager.Request(Uri.parse(url)).apply {
                setTitle("Архив: ${path.trim()}")
                setDescription("Скачивание записи ($start)")
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
                if (admin.isNotBlank()) {
                    val auth = "Basic " + Base64.encodeToString("${admin.trim()}:$password".toByteArray(), Base64.NO_WRAP)
                    addRequestHeader("Authorization", auth)
                }
            }
            val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            dm.enqueue(request)
            Toast.makeText(context, "Скачивание начато в папку Загрузки: $fileName", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(context, "Ошибка скачивания: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    fun openDateTimePicker() {
        val cal = Calendar.getInstance()
        DatePickerDialog(
            context,
            { _, year, month, dayOfMonth ->
                TimePickerDialog(
                    context,
                    { _, hourOfDay, minute ->
                        cal.set(year, month, dayOfMonth, hourOfDay, minute, 0)
                        val isoFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
                            timeZone = TimeZone.getTimeZone("UTC")
                        }
                        start = isoFormat.format(cal.time)
                    },
                    cal.get(Calendar.HOUR_OF_DAY),
                    cal.get(Calendar.MINUTE),
                    true
                ).show()
            },
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH),
            cal.get(Calendar.DAY_OF_MONTH)
        ).show()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text("Архив сервера MediaMTX", fontSize = 20.sp, fontWeight = FontWeight.Bold)

        // Быстрая подстановка параметров из сохранённых камер
        if (savedCameras.isNotEmpty()) {
            Text("Подставить из моих камер:", fontSize = 12.sp, color = Color.Gray)
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                savedCameras.forEach { cam ->
                    AssistChip(
                        onClick = {
                            try {
                                val uri = URI(cam.rtspUrl)
                                if (!uri.host.isNullOrBlank()) ip = uri.host
                                val camPath = uri.path?.removePrefix("/")
                                if (!camPath.isNullOrBlank()) path = camPath
                                val uInfo = uri.userInfo
                                if (!uInfo.isNullOrBlank()) {
                                    admin = URLDecoder.decode(uInfo.substringBefore(":"), "UTF-8")
                                    if (uInfo.contains(":")) {
                                        password = URLDecoder.decode(uInfo.substringAfter(":"), "UTF-8")
                                    }
                                }
                            } catch (_: Exception) { }
                        },
                        label = { Text(cam.name) }
                    )
                }
            }
        }

        // Видеоплеер архива + выбор скорости воспроизведения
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

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Скорость:", fontSize = 13.sp, color = Color.Gray)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(1.0f, 2.0f, 4.0f).forEach { spd ->
                        FilterChip(
                            selected = playbackSpeed == spd,
                            onClick = { playbackSpeed = spd },
                            label = { Text("${spd.toInt()}x") }
                        )
                    }
                }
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

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = start,
                onValueChange = { start = it },
                label = { Text("start (ISO время)") },
                modifier = Modifier.weight(2f),
                singleLine = true,
                trailingIcon = {
                    IconButton(onClick = { openDateTimePicker() }) {
                        Icon(Icons.Default.CalendarMonth, contentDescription = "Выбрать дату и время")
                    }
                }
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
                Text("Смотреть")
            }

            OutlinedButton(
                onClick = { downloadArchiveSegment() },
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Default.Download, contentDescription = null)
                Spacer(Modifier.width(4.dp))
                Text("Скачать MP4")
            }
        }

        OutlinedButton(
            onClick = {
                scope.launch {
                    infoMessage = "Загрузка списка записей..."
                    segments = fetchMediaMtxSegments(ip.trim(), port.trim(), path.trim(), admin.trim(), password)
                    infoMessage = if (segments.isEmpty()) "Записи не найдены или ошибка доступа" else "Найдено записей: ${segments.size}"
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Default.Refresh, contentDescription = null)
            Spacer(Modifier.width(6.dp))
            Text("Загрузить список доступных записей с ПК")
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
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Начало: ${seg.start}", fontWeight = FontWeight.Medium, fontSize = 14.sp)
                        Text("Длительность: ${seg.duration} сек.", color = Color.Gray, fontSize = 12.sp)
                    }
                    IconButton(onClick = {
                        start = seg.start
                        duration = seg.duration
                        downloadArchiveSegment()
                    }) {
                        Icon(Icons.Default.Download, contentDescription = "Скачать")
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
