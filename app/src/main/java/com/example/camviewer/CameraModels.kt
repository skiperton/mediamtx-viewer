package com.example.camviewer

import android.content.Context
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit

val sharedHttpClient: OkHttpClient by lazy {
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
