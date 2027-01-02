@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.media3.common.util.UnstableApi::class)

package com.example.camviewer

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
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
import androidx.media3.common.PlaybackParameters
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import java.io.File
import java.io.FileOutputStream
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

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

    val selectedDateMillisFromInput = remember(dateInput) {
        try {
            val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            fmt.parse(dateInput.trim())?.time ?: System.currentTimeMillis()
        } catch (_: Exception) {
            System.currentTimeMillis()
        }
    }

    val datePickerState = rememberDatePickerState(
        initialSelectedDateMillis = selectedDateMillisFromInput,
        initialDisplayedMonthMillis = selectedDateMillisFromInput
    )
    val timePickerState = rememberTimePickerState(
        initialHour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY),
        initialMinute = Calendar.getInstance().get(Calendar.MINUTE),
        is24Hour = true
    )
    LaunchedEffect(dateInput, timeInput) {
        try {
            val normalizedTime = if (timeInput.trim().length == 5) "${timeInput.trim()}:00" else timeInput.trim()
            val localFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
            val parsedLocal = localFormat.parse("${dateInput.trim()} $normalizedTime")
            if (parsedLocal != null) {
                val isoFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("UTC")
                }
                start = isoFormat.format(parsedLocal)
            }
        } catch (_: Exception) {}
    }

    LaunchedEffect(ip, port, path, admin, password, start, duration) {
        storage.saveArchiveForm(ArchiveFormState(ip, port, path, admin, password, start, duration))
    }

    val archivePlayer = remember { ExoPlayer.Builder(context).build() }
    LaunchedEffect(playbackSpeed) { archivePlayer.playbackParameters = PlaybackParameters(playbackSpeed) }
    DisposableEffect(Unit) { onDispose { archivePlayer.release() } }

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

        val mediaSource = DefaultMediaSourceFactory(httpFactory).createMediaSource(MediaItem.fromUri(url))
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
                OutlinedButton(onClick = { cameraMenuExpanded = true }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.Videocam, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Подставить данные из сохранённой камеры")
                }
                DropdownMenu(expanded = cameraMenuExpanded, onDismissRequest = { cameraMenuExpanded = false }) {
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
            Box(modifier = Modifier.fillMaxWidth().height(220.dp).background(Color.Black)) {
                AndroidView(
                    factory = { ctx -> PlayerView(ctx).apply { player = archivePlayer; useController = true } },
                    modifier = Modifier.fillMaxSize()
                )
            }
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Text("Скорость:", fontSize = 13.sp, color = Color.Gray)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(1f, 2f, 4f).forEach { spd ->
                        FilterChip(selected = playbackSpeed == spd, onClick = { playbackSpeed = spd }, label = { Text("${spd.toInt()}x") })
                    }
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(value = ip, onValueChange = { ip = it }, label = { Text("IP_вашего_ПК") }, modifier = Modifier.weight(2f), singleLine = true)
            OutlinedTextField(value = port, onValueChange = { port = it }, label = { Text("Порт") }, modifier = Modifier.weight(1f), singleLine = true)
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(value = admin, onValueChange = { admin = it }, label = { Text("Логин (admin)") }, modifier = Modifier.weight(1f), singleLine = true)
            OutlinedTextField(value = password, onValueChange = { password = it }, label = { Text("Пароль") }, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.weight(1f), singleLine = true)
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(value = path, onValueChange = { path = it }, label = { Text("Камера (path)") }, modifier = Modifier.weight(2f), singleLine = true)
            OutlinedTextField(value = duration, onValueChange = { duration = it }, label = { Text("Длит. (сек)") }, modifier = Modifier.weight(1f), singleLine = true)
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = dateInput,
                onValueChange = { dateInput = it },
                label = { Text("Дата (ГГГГ-ММ-ДД)") },
                modifier = Modifier.weight(1f),
                singleLine = true,
                trailingIcon = {
                    IconButton(onClick = {
                        datePickerState.selectedDateMillis = selectedDateMillisFromInput
                        datePickerState.displayedMonthMillis = selectedDateMillisFromInput
                        showDatePicker = true
                    }) {
                        Icon(Icons.Default.CalendarMonth, contentDescription = "Выбрать дату")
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

        Text(text = "Запрос на сервер (UTC): $start", fontSize = 11.sp, color = Color.Gray)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            Button(onClick = { playArchiveSegment() }, modifier = Modifier.weight(1f)) {
                Icon(Icons.Default.PlayArrow, contentDescription = null)
                Spacer(Modifier.width(4.dp))
                Text("Смотреть")
            }
            OutlinedButton(
                onClick = {
                    scope.launch {
                        infoMessage = "Загрузка списка записей..."
                        val loaded = fetchMediaMtxSegments(ip.trim(), port.trim(), path.trim(), admin.trim(), password)
                        segments = loaded
                        if (loaded.isEmpty()) {
                            infoMessage = "Записи не найдены или ошибка доступа"
                        } else {
                            infoMessage = "Найдено записей: ${loaded.size}"
                            try {
                                val isoFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
                                    timeZone = TimeZone.getTimeZone("UTC")
                                }
                                val latestDate = isoFormat.parse(loaded.first().start)
                                if (latestDate != null) {
                                    dateInput = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(latestDate)
                                    timeInput = SimpleDateFormat("HH:mm:ss", Locale.US).format(latestDate)
                                    datePickerState.selectedDateMillis = latestDate.time
                                    datePickerState.displayedMonthMillis = latestDate.time
                                }
                            } catch (_: Exception) {}
                        }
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
                    val ok = downloadArchiveMp4(context, buildPlaybackUrl(), admin.trim(), password, path.trim())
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
                Row(Modifier.padding(12.dp).fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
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
                    val utcCal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = selectedDateMillis }
                    dateInput = String.format(Locale.US, "%04d-%02d-%02d", utcCal.get(Calendar.YEAR), utcCal.get(Calendar.MONTH) + 1, utcCal.get(Calendar.DAY_OF_MONTH))
                    showDatePicker = false
                }) { Text("Выбрать") }
            },
            dismissButton = { TextButton(onClick = { showDatePicker = false }) { Text("Отмена") } }
        ) { DatePicker(state = datePickerState) }
    }

    if (showTimePicker) {
        AlertDialog(
            onDismissRequest = { showTimePicker = false },
            title = { Text("Выберите время") },
            text = { Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { TimePicker(state = timePickerState) } },
            confirmButton = {
                Button(onClick = {
                    timeInput = String.format(Locale.US, "%02d:%02d:00", timePickerState.hour, timePickerState.minute)
                    showTimePicker = false
                }) { Text("Готово") }
            },
            dismissButton = { TextButton(onClick = { showTimePicker = false }) { Text("Отмена") } }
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
                val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return@withContext false
                context.contentResolver.openOutputStream(uri)?.use { out -> bodyStream.copyTo(out) }
            } else {
                val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                if (!dir.exists()) dir.mkdirs()
                val file = File(dir, fileName)
                FileOutputStream(file).use { out -> bodyStream.copyTo(out) }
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
                list.add(ArchiveSegment(start = obj.getString("start"), duration = obj.getDouble("duration").toString()))
            }
            list.reversed()
        }
    } catch (e: Exception) {
        emptyList()
    }
}

