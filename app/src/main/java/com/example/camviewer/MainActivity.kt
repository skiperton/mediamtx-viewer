@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.media3.common.util.UnstableApi::class)

package com.example.camviewer

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Base64
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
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
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.URI
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit

private val sharedHttpClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()
}
data class CameraItem(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val rtspUrl: String,
    val subStreamUrl: String = ""
)

data class StreamStats(
    val resolution: String = "Определяется...",
    val bitrateKbps: Int = 0,
    val fps: Float = 0f,
    val codec: String = "Определяется...",
    val rtspUrl: String = ""
)

data class ArchiveSegment(
    val start: String,
    val duration: String
)

data class AppSettings(
    val useTcp: Boolean = true,
    val lowLatency: Boolean = true,
    val keepScreenOn: Boolean = true
)

data class ArchiveFormState(
    val ip: String = "192.168.1.100",
    val port: String = "9996",
    val path: String = "cam1",
    val admin: String = "admin",
    val password: String = "",
    val start: String = "2026-12-20T12:00:00Z",
    val duration: String = "600"
)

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
                    subStreamUrl = obj.optString("subStreamUrl", "")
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
                put("subStreamUrl", cam.subStreamUrl)
            })
        }
        prefs.edit().putString("cameras_json", arr.toString()).apply()
    }

    fun loadSettings(): AppSettings {
        return AppSettings(
            useTcp = prefs.getBoolean("use_tcp", true),
            lowLatency = prefs.getBoolean("low_latency", true),
            keepScreenOn = prefs.getBoolean("keep_screen_on", true)
        )
    }

    fun saveSettings(settings: AppSettings) {
        prefs.edit()
            .putBoolean("use_tcp", settings.useTcp)
            .putBoolean("low_latency", settings.lowLatency)
            .putBoolean("keep_screen_on", settings.keepScreenOn)
            .apply()
    }

    fun loadArchiveForm(): ArchiveFormState {
        return ArchiveFormState(
            ip = prefs.getString("arch_ip", "192.168.1.100") ?: "192.168.1.100",
            port = prefs.getString("arch_port", "9996") ?: "9996",
            path = prefs.getString("arch_path", "cam1") ?: "cam1",
            admin = prefs.getString("arch_admin", "admin") ?: "admin",
            password = prefs.getString("arch_pass", "") ?: "",
            start = prefs.getString("arch_start", "2026-12-20T12:00:00Z") ?: "2026-12-20T12:00:00Z",
            duration = prefs.getString("arch_duration", "600") ?: "600"
        )
    }

    fun saveArchiveForm(form: ArchiveFormState) {
        prefs.edit()
            .putString("arch_ip", form.ip)
            .putString("arch_port", form.port)
            .putString("arch_path", form.path)
            .putString("arch_admin", form.admin)
            .putString("arch_pass", form.password)
            .putString("arch_start", form.start)
            .putString("arch_duration", form.duration)
            .apply()
    }
}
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
    val activity = context as? Activity
    val storage = remember { AppStorage(context) }

    var selectedTab by remember { mutableIntStateOf(0) }
    var showExitDialog by remember { mutableStateOf(false) }
    var settings by remember { mutableStateOf(storage.loadSettings()) }

    LaunchedEffect(settings.keepScreenOn) {
        if (settings.keepScreenOn) {
            activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    BackHandler(enabled = true) {
        showExitDialog = true
    }

    if (showExitDialog) {
        AlertDialog(
            onDismissRequest = { showExitDialog = false },
            title = { Text("Выход из приложения") },
            text = { Text("Вы действительно хотите закрыть программу просмотра камер?") },
            confirmButton = {
                Button(onClick = { activity?.finish() }) {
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
                    settings = settings,
                    onUpdateSettings = {
                        settings = it
                        storage.saveSettings(it)
                    },
                    onRequestExit = { showExitDialog = true }
                )
                1 -> ArchiveScreen(storage = storage)
            }
        }
    }
}
@Composable
fun LiveCamerasScreen(
    storage: AppStorage,
    settings: AppSettings,
    onUpdateSettings: (AppSettings) -> Unit,
    onRequestExit: () -> Unit
) {
    val context = LocalContext.current
    var cameras by remember { mutableStateOf(storage.loadCameras()) }
    var fullscreenCamera by remember { mutableStateOf<CameraItem?>(null) }
    var editingCamera by remember { mutableStateOf<CameraItem?>(null) }
    var showAddDialog by remember { mutableStateOf(false) }
    var showSettingsDialog by remember { mutableStateOf(false) }
    var gridColumns by remember { mutableIntStateOf(2) }

    var cameraToDelete by remember { mutableStateOf<CameraItem?>(null) }
    var infoCamera by remember { mutableStateOf<CameraItem?>(null) }
    val statsMap = remember { mutableStateMapOf<String, StreamStats>() }

    BackHandler(enabled = fullscreenCamera != null) {
        fullscreenCamera = null
    }

    if (cameraToDelete != null) {
        val cam = cameraToDelete!!
        AlertDialog(
            onDismissRequest = { cameraToDelete = null },
            title = { Text("Удаление камеры") },
            text = { Text("Удалить камеру «${cam.name}» из списка?") },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    onClick = {
                        val updated = cameras.filterNot { it.id == cam.id }
                        cameras = updated
                        storage.saveCameras(updated)
                        statsMap.remove(cam.id)
                        if (fullscreenCamera?.id == cam.id) fullscreenCamera = null
                        cameraToDelete = null
                    }
                ) {
                    Text("Удалить")
                }
            },
            dismissButton = {
                TextButton(onClick = { cameraToDelete = null }) { Text("Отмена") }
            }
        )
    }

    if (infoCamera != null) {
        val cam = infoCamera!!
        val st = statsMap[cam.id] ?: StreamStats(rtspUrl = cam.rtspUrl)
        val mbps = String.format(Locale.US, "%.2f", st.bitrateKbps / 1000.0)
        val fpsText = if (st.fps > 0f) String.format(Locale.US, "%.1f к/с", st.fps) else "Определяется..."

        AlertDialog(
            onDismissRequest = { infoCamera = null },
            title = { Text("Свойства: ${cam.name}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Разрешение видео:", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = Color.Gray)
                    Text(st.resolution, fontSize = 16.sp)
                    Text("Видеокодек:", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = Color.Gray)
                    Text(st.codec, fontSize = 16.sp)
                    Text("Частота кадров (FPS):", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = Color.Gray)
                    Text(fpsText, fontSize = 16.sp)
                    Text("Скорость потока (оценка):", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = Color.Gray)
                    Text("${st.bitrateKbps} кбит/с ($mbps Мбит/с)", fontSize = 16.sp)
                    Text("Адрес RTSP:", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = Color.Gray)
                    SelectionContainer {
                        Text(st.rtspUrl.ifBlank { cam.rtspUrl }, fontSize = 12.sp, color = Color(0xFF90CAF9))
                    }
                }
            },
            confirmButton = {
                Button(onClick = { infoCamera = null }) { Text("Закрыть") }
            }
        )
    }

    if (showSettingsDialog) {
        AlertDialog(
            onDismissRequest = { showSettingsDialog = false },
            title = { Text("Настройки потока и экрана") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Транспорт RTP поверх TCP", fontWeight = FontWeight.Medium)
                            Text("Надёжнее против рассыпания кадров", fontSize = 12.sp, color = Color.Gray)
                        }
                        Switch(checked = settings.useTcp, onCheckedChange = { onUpdateSettings(settings.copy(useTcp = it)) })
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Минимальная задержка", fontWeight = FontWeight.Medium)
                            Text("Буфер 0.3 сек (для локального Wi-Fi)", fontSize = 12.sp, color = Color.Gray)
                        }
                        Switch(checked = settings.lowLatency, onCheckedChange = { onUpdateSettings(settings.copy(lowLatency = it)) })
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Не выключать экран", fontWeight = FontWeight.Medium)
                            Text("Дисплей остаётся активным", fontSize = 12.sp, color = Color.Gray)
                        }
                        Switch(checked = settings.keepScreenOn, onCheckedChange = { onUpdateSettings(settings.copy(keepScreenOn = it)) })
                    }
                }
            },
            confirmButton = {
                Button(onClick = { showSettingsDialog = false }) { Text("Готово") }
            }
        )
    }
    if (fullscreenCamera != null) {
        val cam = fullscreenCamera!!
        Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
            RtspPlayerCard(
                camera = cam,
                settings = settings,
                isFullscreen = true,
                onToggleFullscreen = { fullscreenCamera = null },
                onShowInfo = { infoCamera = cam },
                onEdit = { editingCamera = cam },
                onMoveLeft = null,
                onMoveRight = null,
                onRequestDelete = { cameraToDelete = cam },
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
                    IconButton(onClick = { showSettingsDialog = true }) {
                        Icon(Icons.Default.Tune, contentDescription = "Настройки")
                    }
                    IconButton(onClick = { gridColumns = if (gridColumns == 2) 1 else 2 }) {
                        Icon(
                            if (gridColumns == 2) Icons.Default.ViewAgenda else Icons.Default.GridView,
                            contentDescription = "Сетка"
                        )
                    }
                    Button(
                        onClick = { showAddDialog = true },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null)
                        Spacer(Modifier.width(4.dp))
                        Text("Добавить")
                    }
                    IconButton(onClick = onRequestExit) {
                        Icon(Icons.AutoMirrored.Filled.ExitToApp, contentDescription = "Выход")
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
                            settings = settings,
                            isFullscreen = false,
                            onToggleFullscreen = { fullscreenCamera = cam },
                            onShowInfo = { infoCamera = cam },
                            onEdit = { editingCamera = cam },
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

    if (showAddDialog) {
        CameraEditDialog(
            title = "Добавить камеру MediaMTX",
            initialCamera = null,
            onDismiss = { showAddDialog = false },
            onSave = { name, mainUrl, subUrl ->
                val updated = cameras + CameraItem(name = name, rtspUrl = mainUrl, subStreamUrl = subUrl)
                cameras = updated
                storage.saveCameras(updated)
                showAddDialog = false
            }
        )
    }

    if (editingCamera != null) {
        val target = editingCamera!!
        CameraEditDialog(
            title = "Редактировать камеру",
            initialCamera = target,
            onDismiss = { editingCamera = null },
            onSave = { name, mainUrl, subUrl ->
                val updated = cameras.map {
                    if (it.id == target.id) it.copy(name = name, rtspUrl = mainUrl, subStreamUrl = subUrl) else it
                }
                cameras = updated
                storage.saveCameras(updated)
                if (fullscreenCamera?.id == target.id) {
                    fullscreenCamera = updated.find { it.id == target.id }
                }
                editingCamera = null
                Toast.makeText(context, "Параметры сохранены", Toast.LENGTH_SHORT).show()
            }
        )
    }
}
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
                    if (deltaFrames >= 0) {
                        liveFps = (deltaFrames / dtSec).toFloat()
                    }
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

            onStatsUpdate(
                StreamStats(
                    resolution = resText,
                    bitrateKbps = liveBitrateKbps,
                    fps = liveFps,
                    codec = codecText,
                    rtspUrl = activeUrl
                )
            )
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

    Card(
        modifier = if (isFullscreen) Modifier.fillMaxSize() else Modifier.fillMaxWidth().height(235.dp)
    ) {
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
                    if (view.player !== exoPlayer) {
                        view.player = exoPlayer
                    }
                    playerViewRef = view
                },
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer(
                        scaleX = scale,
                        scaleY = scale,
                        translationX = offsetX,
                        translationY = offsetY
                    )
                    .clickable {
                        if (scale == 1f) onToggleFullscreen()
                    }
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
                                scope.launch {
                                    saveBitmapToGalleryAsync(context, bmp, camera.name)
                                }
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

    var fullUrl by remember {
        mutableStateOf(initialCamera?.rtspUrl ?: "rtsp://admin:@192.168.1.100:8554/cam1")
    }
    var subUrl by remember {
        mutableStateOf(initialCamera?.subStreamUrl ?: "")
    }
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
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Название") },
                    singleLine = true
                )

                if (initialCamera == null) {
                    OutlinedTextField(
                        value = ip,
                        onValueChange = { autoBuildEnabled = true; ip = it },
                        label = { Text("IP вашего ПК") },
                        singleLine = true
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = port,
                            onValueChange = { autoBuildEnabled = true; port = it },
                            label = { Text("RTSP порт") },
                            modifier = Modifier.weight(1f),
                            singleLine = true
                        )
                        OutlinedTextField(
                            value = path,
                            onValueChange = { autoBuildEnabled = true; path = it },
                            label = { Text("Путь (path)") },
                            modifier = Modifier.weight(1f),
                            singleLine = true
                        )
                    }
                    OutlinedTextField(
                        value = user,
                        onValueChange = { autoBuildEnabled = true; user = it },
                        label = { Text("Логин (admin)") },
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = pass,
                        onValueChange = { autoBuildEnabled = true; pass = it },
                        label = { Text("Пароль") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                }

                OutlinedTextField(
                    value = fullUrl,
                    onValueChange = { autoBuildEnabled = false; fullUrl = it },
                    label = { Text("Основной RTSP-путь (HD)") },
                    textStyle = LocalTextStyle.current.copy(fontSize = 12.sp),
                    maxLines = 3
                )

                OutlinedTextField(
                    value = subUrl,
                    onValueChange = { subUrl = it },
                    label = { Text("Доп. RTSP-путь для сетки (SD, необязательно)") },
                    textStyle = LocalTextStyle.current.copy(fontSize = 12.sp),
                    maxLines = 2
                )
            }
        },
        confirmButton = {
            Button(onClick = {
                onSave(name.ifBlank { "Камера" }, fullUrl.trim(), subUrl.trim())
            }) {
                Text("Сохранить")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        }
    )
}
@Composable
fun ArchiveScreen(storage: AppStorage) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val savedCameras = remember { storage.loadCameras() }
    val initialForm = remember { storage.loadArchiveForm() }

    val initialLocalDateTime = remember {
        try {
            val isoFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            val parsedDate = isoFormat.parse(initialForm.start) ?: Date()
            val dFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
            val tFmt = SimpleDateFormat("HH:mm:ss", Locale.US)
            Pair(dFmt.format(parsedDate), tFmt.format(parsedDate))
        } catch (e: Exception) {
            Pair("2026-12-20", "12:00:00")
        }
    }

    var ip by remember { mutableStateOf(initialForm.ip) }
    var port by remember { mutableStateOf(initialForm.port) }
    var path by remember { mutableStateOf(initialForm.path) }
    var admin by remember { mutableStateOf(initialForm.admin) }
    var password by remember { mutableStateOf(initialForm.password) }

    var dateInput by remember { mutableStateOf(initialLocalDateTime.first) }
    var timeInput by remember { mutableStateOf(initialLocalDateTime.second) }
    var start by remember { mutableStateOf(initialForm.start) }
    var duration by remember { mutableStateOf(initialForm.duration) }

    var segments by remember { mutableStateOf<List<ArchiveSegment>>(emptyList()) }
    var infoMessage by remember { mutableStateOf("") }
    var currentPlayUrl by remember { mutableStateOf<String?>(null) }
    var playbackSpeed by remember { mutableFloatStateOf(1f) }
    var cameraMenuExpanded by remember { mutableStateOf(false) }
    var isDownloading by remember { mutableStateOf(false) }

    var showDatePicker by remember { mutableStateOf(false) }
    var showTimePicker by remember { mutableStateOf(false) }
    val datePickerState = rememberDatePickerState(
        initialSelectedDateMillis = System.currentTimeMillis()
    )
    val timePickerState = rememberTimePickerState(
        initialHour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY),
        initialMinute = Calendar.getInstance().get(Calendar.MINUTE),
        is24Hour = true
    )

    LaunchedEffect(dateInput, timeInput) {
        try {
            val normalizedTime = when (timeInput.trim().length) {
                5 -> "${timeInput.trim()}:00"
                else -> timeInput.trim()
            }
            val localFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
            val parsedLocal = localFormat.parse("${dateInput.trim()} $normalizedTime")
            if (parsedLocal != null) {
                val isoFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }
                start = isoFormat.format(parsedLocal)
            }
        } catch (_: Exception) {
        }
    }

    LaunchedEffect(ip, port, path, admin, password, start, duration) {
        storage.saveArchiveForm(
            ArchiveFormState(ip, port, path, admin, password, start, duration)
        )
    }

    val archivePlayer = remember {
        ExoPlayer.Builder(context).build()
    }

    LaunchedEffect(playbackSpeed) {
        archivePlayer.playbackParameters = PlaybackParameters(playbackSpeed)
    }

    DisposableEffect(Unit) {
        onDispose { archivePlayer.release() }
    }

    fun buildPlaybackUrl(): String {
        return Uri.Builder()
            .scheme("http")
            .encodedAuthority("${ip.trim()}:${port.trim()}")
            .appendPath("get")
            .appendQueryParameter("path", path.trim())
            .appendQueryParameter("start", start.trim())
            .appendQueryParameter("duration", duration.trim())
            .build()
            .toString()
    }

    fun playArchiveSegment() {
        val url = buildPlaybackUrl()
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
        archivePlayer.playbackParameters = PlaybackParameters(playbackSpeed)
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

        if (savedCameras.isNotEmpty()) {
            Box {
                OutlinedButton(
                    onClick = { cameraMenuExpanded = true },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Videocam, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Подставить данные из сохранённой камеры")
                }
                DropdownMenu(
                    expanded = cameraMenuExpanded,
                    onDismissRequest = { cameraMenuExpanded = false }
                ) {
                    savedCameras.forEach { cam ->
                        DropdownMenuItem(
                            text = { Text(cam.name) },
                            onClick = {
                                cameraMenuExpanded = false
                                try {
                                    val uri = URI(cam.rtspUrl)
                                    if (!uri.host.isNullOrBlank()) ip = uri.host
                                    val p = uri.path?.trimStart('/')
                                    if (!p.isNullOrBlank()) path = p
                                    val userInfo = uri.userInfo
                                    if (!userInfo.isNullOrBlank()) {
                                        val parts = userInfo.split(":", limit = 2)
                                        admin = parts[0]
                                        if (parts.size > 1) password = parts[1]
                                    }
                                } catch (e: Exception) {
                                    Toast.makeText(context, "Не удалось разобрать RTSP URL", Toast.LENGTH_SHORT).show()
                                }
                            }
                        )
                    }
                }
            }
        }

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
                    listOf(1f, 2f, 4f).forEach { spd ->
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
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = path,
                onValueChange = { path = it },
                label = { Text("Камера (path)") },
                modifier = Modifier.weight(2f),
                singleLine = true
            )
            OutlinedTextField(
                value = duration,
                onValueChange = { duration = it },
                label = { Text("Длит. (сек)") },
                modifier = Modifier.weight(1f),
                singleLine = true
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = dateInput,
                onValueChange = { dateInput = it },
                label = { Text("Дата (ГГГГ-ММ-ДД)") },
                modifier = Modifier.weight(1f),
                singleLine = true,
                trailingIcon = {
                    IconButton(onClick = { showDatePicker = true }) {
                        Icon(Icons.Default.CalendarMonth, contentDescription = "Выбрать дату в календаре")
                    }
                }
            )
            OutlinedTextField(
                value = timeInput,
                onValueChange = { timeInput = it },
                label = { Text("Время (ЧЧ:ММ:СС)") },
                modifier = Modifier.weight(1f),
                singleLine = true,
                trailingIcon = {
                    IconButton(onClick = { showTimePicker = true }) {
                        Icon(Icons.Default.Schedule, contentDescription = "Выбрать время")
                    }
                }
            )
        }

        Text(
            text = "Запрос на сервер (UTC): $start",
            fontSize = 11.sp,
            color = Color.Gray
        )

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
                Text("Список")
            }
        }

        OutlinedButton(
            enabled = !isDownloading,
            onClick = {
                scope.launch {
                    isDownloading = true
                    infoMessage = "Скачивание MP4 в папку Загрузки..."
                    val ok = downloadArchiveMp4(
                        context = context,
                        url = buildPlaybackUrl(),
                        user = admin.trim(),
                        pass = password,
                        camPath = path.trim()
                    )
                    infoMessage = if (ok) "Файл успешно сохранён в папку Загрузки (Downloads)" else "Ошибка при скачивании файла"
                    isDownloading = false
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Default.Download, contentDescription = null)
            Spacer(Modifier.width(6.dp))
            Text(if (isDownloading) "Скачивание..." else "Скачать фрагмент в MP4 на телефон")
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
                        try {
                            val isoFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
                                timeZone = TimeZone.getTimeZone("UTC")
                            }
                            val parsed = isoFormat.parse(seg.start)
                            if (parsed != null) {
                                dateInput = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(parsed)
                                timeInput = SimpleDateFormat("HH:mm:ss", Locale.US).format(parsed)
                            }
                        } catch (_: Exception) {}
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

    if (showDatePicker) {
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(onClick = {
                    val selectedDateMillis = datePickerState.selectedDateMillis ?: System.currentTimeMillis()
                    val utcCal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                        timeInMillis = selectedDateMillis
                    }
                    dateInput = String.format(
                        Locale.US,
                        "%04d-%02d-%02d",
                        utcCal.get(Calendar.YEAR),
                        utcCal.get(Calendar.MONTH) + 1,
                        utcCal.get(Calendar.DAY_OF_MONTH)
                    )
                    showDatePicker = false
                }) {
                    Text("Выбрать")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }) {
                    Text("Отмена")
                }
            }
        ) {
            DatePicker(state = datePickerState)
        }
    }

    if (showTimePicker) {
        AlertDialog(
            onDismissRequest = { showTimePicker = false },
            title = { Text("Выберите время") },
            text = {
                Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    TimePicker(state = timePickerState)
                }
            },
            confirmButton = {
                Button(onClick = {
                    timeInput = String.format(
                        Locale.US,
                        "%02d:%02d:00",
                        timePickerState.hour,
                        timePickerState.minute
                    )
                    showTimePicker = false
                }) {
                    Text("Готово")
                }
            },
            dismissButton = {
                TextButton(onClick = { showTimePicker = false }) {
                    Text("Отмена")
                }
            }
        )
    }
}

suspend fun downloadArchiveMp4(
    context: Context,
    url: String,
    user: String,
    pass: String,
    camPath: String
): Boolean = withContext(Dispatchers.IO) {
    try {
        val reqBuilder = Request.Builder().url(url)
        if (user.isNotEmpty()) {
            val auth = "Basic " + Base64.encodeToString("$user:$pass".toByteArray(), Base64.NO_WRAP)
            reqBuilder.header("Authorization", auth)
        }

        sharedHttpClient.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) return@withContext false
            val bodyStream = resp.body?.byteStream() ?: return@withContext false

            val timeStamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val safePath = camPath.replace(Regex("[^a-zA-Z0-9_-]"), "_")
            val fileName = "archive_${safePath}_$timeStamp.mp4"

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, "video/mp4")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: return@withContext false
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    bodyStream.copyTo(out)
                }
            } else {
                val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                if (!dir.exists()) dir.mkdirs()
                val file = File(dir, fileName)
                FileOutputStream(file).use { out ->
                    bodyStream.copyTo(out)
                }
            }
            true
        }
    } catch (e: Exception) {
        false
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
        val url = Uri.Builder()
            .scheme("http")
            .encodedAuthority("$ip:$port")
            .appendPath("list")
            .appendQueryParameter("path", path)
            .build()
            .toString()

        val reqBuilder = Request.Builder().url(url)

        if (user.isNotEmpty()) {
            val auth = "Basic " + Base64.encodeToString("$user:$pass".toByteArray(), Base64.NO_WRAP)
            reqBuilder.header("Authorization", auth)
        }

        sharedHttpClient.newCall(reqBuilder.build()).execute().use { resp ->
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


