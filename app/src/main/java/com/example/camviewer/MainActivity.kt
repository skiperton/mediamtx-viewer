package com.example.camviewer

import android.content.Context
import android.os.Bundle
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
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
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
import java.util.UUID

data class CameraItem(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val rtspUrl: String
)

data class ArchiveSegment(
    val start: String,
    val duration: String
)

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
    var selectedTab by remember { mutableIntStateOf(0) }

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
                0 -> LiveCamerasScreen()
                1 -> ArchiveScreen()
            }
        }
    }
}

@Composable
fun LiveCamerasScreen() {
    val context = LocalContext.current
    val storage = remember { CameraStorage(context) }
    var cameras by remember { mutableStateOf(storage.loadCameras()) }
    var fullscreenCamera by remember { mutableStateOf<CameraItem?>(null) }
    var showAddDialog by remember { mutableStateOf(false) }
    var gridColumns by remember { mutableIntStateOf(2) }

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
                onDelete = null
            )
        }
        return
    }

    Column(modifier = Modifier.fillMaxSize().padding(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Камеры (${cameras.size})", fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Row {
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
                        onDelete = {
                            val updated = cameras.filterNot { it.id == cam.id }
                            cameras = updated
                            storage.saveCameras(updated)
                        }
                    )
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
}

@OptIn(UnstableApi::class)
@Composable
fun RtspPlayerCard(
    camera: CameraItem,
    isFullscreen: Boolean,
    onToggleFullscreen: () -> Unit,
    onDelete: (() -> Unit)?
) {
    val context = LocalContext.current
    var isMuted by remember { mutableStateOf(!isFullscreen) }
    var statusText by remember { mutableStateOf("Подключение...") }
    var reconnectTrigger by remember { mutableIntStateOf(0) }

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

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.55f))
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
                if (onDelete != null) {
                    IconButton(onClick = onDelete, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Default.Delete, contentDescription = "Удалить", tint = Color.LightGray)
                    }
                }
            }

            Row(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .background(Color.Black.copy(alpha = 0.55f))
                    .padding(4.dp)
            ) {
                IconButton(onClick = { isMuted = !isMuted }, modifier = Modifier.size(34.dp)) {
                    Icon(
                        if (isMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                        contentDescription = "Звук",
                        tint = Color.White
                    )
                }
                IconButton(onClick = onToggleFullscreen, modifier = Modifier.size(34.dp)) {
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

@Composable
fun AddCameraDialog(onDismiss: () -> Unit, onAdd: (String, String) -> Unit) {
    var name by remember { mutableStateOf("Камера 1") }
    var ip by remember { mutableStateOf("192.168.1.100") }
    var port by remember { mutableStateOf("8554") }
    var path by remember { mutableStateOf("cam1") }
    var user by remember { mutableStateOf("admin") }
    var pass by remember { mutableStateOf("")  }
// Автоматически пересобираем полный RTSP URL при изменении любого поля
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
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
            }
        },
        confirmButton = {
            Button(onClick = {
                val creds = if (user.isNotBlank()) {
                    "${URLEncoder.encode(user.trim(), "UTF-8")}:${URLEncoder.encode(pass, "UTF-8")}@"
                } else ""
                val url = "rtsp://$creds${ip.trim()}:${port.trim()}/${path.trim()}"
                onAdd(name.ifBlank { path }, url)
            }) {
                Text("Сохранить")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        }
    )
}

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
