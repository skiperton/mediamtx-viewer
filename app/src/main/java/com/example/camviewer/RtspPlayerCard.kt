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

    // Реальный расчёт FPS и скорости потока каждую секунду
    LaunchedEffect(exoPlayer, activeUrl) {
        var lastRenderedFrames = 0
        var lastCheckTime = System.currentTimeMillis()
        var lastRxBytes = android.net.TrafficStats.getUidRxBytes(android.os.Process.myUid())

        while (true) {
            delay(1000)
            val now = System.currentTimeMillis()
            val dtSec = (now - lastCheckTime) / 1000.0
            val format = exoPlayer.videoFormat
            val size = exoPlayer.videoSize
            val counters = exoPlayer.videoDecoderCounters
            val currentRxBytes = android.net.TrafficStats.getUidRxBytes(android.os.Process.myUid())

            if (dtSec > 0) {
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

                // Считаем реальный входящий поток в кбит/с за последнюю секунду
                if (lastRxBytes > 0 && currentRxBytes >= lastRxBytes) {
                    val deltaBytes = currentRxBytes - lastRxBytes
                    liveBitrateKbps = ((deltaBytes * 8.0) / 1000.0 / dtSec).toInt()
                }
            }

            lastRxBytes = currentRxBytes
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
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.6f))
                    .padding(horizontal = 8.dp, vertical = 4.dp)
                    .align(Alignment.TopCenter),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    // Зелёная точка (в эфире) или оранжевая (подключение/буферизация)
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .background(
                                color = if (statusText == "В эфире") Color(0xFF4CAF50) else Color(0xFFFFB74D),
                                shape = androidx.compose.foundation.shape.CircleShape
                            )
                    )
                    Text(
                        text = camera.name,
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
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
