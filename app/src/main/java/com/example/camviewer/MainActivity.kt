@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.example.camviewer

import android.app.Activity
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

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

    BackHandler(enabled = true) { showExitDialog = true }

    if (showExitDialog) {
        AlertDialog(
            onDismissRequest = { showExitDialog = false },
            title = { Text("Выход из приложения") },
            text = { Text("Вы действительно хотите закрыть программу просмотра камер?") },
            confirmButton = { Button(onClick = { activity?.finish() }) { Text("Закрыть") } },
            dismissButton = { TextButton(onClick = { showExitDialog = false }) { Text("Остаться") } }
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

    BackHandler(enabled = fullscreenCamera != null) { fullscreenCamera = null }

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
                ) { Text("Удалить") }
            },
            dismissButton = { TextButton(onClick = { cameraToDelete = null }) { Text("Отмена") } }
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
            confirmButton = { Button(onClick = { infoCamera = null }) { Text("Закрыть") } }
        )
    }

    if (showSettingsDialog) {
        AlertDialog(
            onDismissRequest = { showSettingsDialog = false },
            title = { Text("Настройки потока и экрана") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Транспорт RTP поверх TCP", fontWeight = FontWeight.Medium)
                            Text("Надёжнее против рассыпания кадров", fontSize = 12.sp, color = Color.Gray)
                        }
                        Switch(checked = settings.useTcp, onCheckedChange = { onUpdateSettings(settings.copy(useTcp = it)) })
                    }
                    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Минимальная задержка", fontWeight = FontWeight.Medium)
                            Text("Буфер 0.3 сек (для локального Wi-Fi)", fontSize = 12.sp, color = Color.Gray)
                        }
                        Switch(checked = settings.lowLatency, onCheckedChange = { onUpdateSettings(settings.copy(lowLatency = it)) })
                    }
                    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Не выключать экран", fontWeight = FontWeight.Medium)
                            Text("Дисплей остаётся активным", fontSize = 12.sp, color = Color.Gray)
                        }
                        Switch(checked = settings.keepScreenOn, onCheckedChange = { onUpdateSettings(settings.copy(keepScreenOn = it)) })
                    }
                }
            },
            confirmButton = { Button(onClick = { showSettingsDialog = false }) { Text("Готово") } }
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
                    IconButton(onClick = { showSettingsDialog = true }) { Icon(Icons.Default.Tune, contentDescription = "Настройки") }
                    IconButton(onClick = { gridColumns = if (gridColumns == 2) 1 else 2 }) {
                        Icon(if (gridColumns == 2) Icons.Default.ViewAgenda else Icons.Default.GridView, contentDescription = "Сетка")
                    }
                    Button(onClick = { showAddDialog = true }, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
                        Icon(Icons.Default.Add, contentDescription = null)
                        Spacer(Modifier.width(4.dp))
                        Text("Добавить")
                    }
                    IconButton(onClick = onRequestExit) { Icon(Icons.AutoMirrored.Filled.ExitToApp, contentDescription = "Выход") }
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
                if (fullscreenCamera?.id == target.id) fullscreenCamera = updated.find { it.id == target.id }
                editingCamera = null
                Toast.makeText(context, "Параметры сохранены", Toast.LENGTH_SHORT).show()
            }
        )
    }
}
