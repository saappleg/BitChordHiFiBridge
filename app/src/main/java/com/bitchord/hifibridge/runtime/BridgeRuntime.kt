package com.bitchord.hifibridge.runtime

import android.content.Context
import android.content.Intent
import android.graphics.*
import android.util.Log
import androidx.core.content.ContextCompat
import com.bitchord.hifibridge.config.AppConfig
import com.bitchord.hifibridge.config.SecureConfigStore
import com.bitchord.hifibridge.model.*
import com.bitchord.hifibridge.server.LocalAddonServer
import com.bitchord.hifibridge.service.AddonForegroundService
import com.bitchord.hifibridge.sources.MonochromeSource
import com.bitchord.hifibridge.sources.QobuzSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

object BridgeRuntime {

    private const val TAG = "BridgeRuntime"
    private var store: SecureConfigStore? = null
    private var server: LocalAddonServer? = null
    private var iconPngCache: ByteArray? = null

    val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(18, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val _config = MutableStateFlow(AppConfig())
    val config = _config.asStateFlow()

    private val _running = MutableStateFlow(false)
    val running = _running.asStateFlow()

    private val _logs = MutableStateFlow<List<RequestLogEntry>>(emptyList())
    val logs = _logs.asStateFlow()

    lateinit var qobuzSource: QobuzSource
        private set
    lateinit var monochromeSource: MonochromeSource
        private set

    @Synchronized
    fun init(context: Context) {
        if (store != null) return
        val s = SecureConfigStore(context)
        store = s
        val loaded = s.load()
        _config.value = loaded
        logCredentialState("init", loaded)
        qobuzSource = QobuzSource({ _config.value }, httpClient)
        monochromeSource = MonochromeSource({ _config.value }, httpClient)
    }

    @Synchronized
    fun updateConfig(newConfig: AppConfig) {
        val old = _config.value
        _config.value = newConfig
        store?.save(newConfig)
        logCredentialState("updateConfig", newConfig)
        if ((old.port != newConfig.port || old.bindHost != newConfig.bindHost) && _running.value) {
            stopServerLocked()
            startServerLocked()
        }
    }

    private fun logCredentialState(event: String, cfg: AppConfig) {
        Log.i(
            TAG,
            "$event: enabledSources=${cfg.enabledSources}, " +
                "qobuzAppIdPresent=${cfg.qobuzAppId.isNotBlank()}, " +
                "qobuzTokenLen=${cfg.qobuzUserToken.length}, " +
                "qobuzSecretLen=${cfg.qobuzSecret.length}, " +
                "monochromeEndpoints=${cfg.monochromeEndpoints}, " +
                "monochromeSessionLen=${cfg.monochromeSessionToken.length}"
        )
        if (cfg.enabledSources.contains("qobuz") &&
            (cfg.qobuzAppId.isBlank() || cfg.qobuzUserToken.isBlank() || cfg.qobuzSecret.isBlank())
        ) {
            Log.w(
                TAG,
                "$event: Qobuz is enabled but credentials are incomplete " +
                    "(appIdBlank=${cfg.qobuzAppId.isBlank()}, " +
                    "tokenBlank=${cfg.qobuzUserToken.isBlank()}, " +
                    "secretBlank=${cfg.qobuzSecret.isBlank()})"
            )
        }
    }

    fun startService(context: Context) {
        ContextCompat.startForegroundService(context, Intent(context, AddonForegroundService::class.java))
    }

    fun stopService(context: Context) {
        context.stopService(Intent(context, AddonForegroundService::class.java))
        stopServerLocked()
    }

    @Synchronized
    fun startServerLocked() {
        if (server != null) return
        val srv = LocalAddonServer(
            configProvider = { _config.value },
            sources = listOf(qobuzSource, monochromeSource),
            iconBytesProvider = { renderIconPng() },
            onRequestLogged = { entry ->
                _logs.value = (listOf(entry) + _logs.value).take(200)
            }
        )
        srv.start()
        server = srv
        _running.value = true
    }

    @Synchronized
    fun stopServerLocked() {
        server?.stop()
        server = null
        _running.value = false
    }

    fun clearLogs() {
        _logs.value = emptyList()
    }

    suspend fun runSelfTest(): List<SelfTestStep> = withContext(Dispatchers.IO) {
        val cfg = _config.value
        val origin = cfg.origin()
        val mode = cfg.defaultMode
        val steps = mutableListOf<SelfTestStep>()

        // 1. Manifest
        val manifestUrl = "$origin/$mode/manifest.json"
        runCatching {
            httpClient.newCall(Request.Builder().url(manifestUrl).get().build()).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                val ok = resp.isSuccessful && body.contains("\"id\"") && body.contains("\"resources\"")
                steps += SelfTestStep("Manifest", ok, if (ok) "200 OK · valid BitChord manifest" else "HTTP ${resp.code}")
            }
        }.onFailure {
            steps += SelfTestStep("Manifest", false, it.message ?: "Connection failed")
        }

        // 2. Search
        var firstTrackId: String? = null
        val searchUrl = "$origin/$mode/search?q=daft+punk"
        runCatching {
            httpClient.newCall(Request.Builder().url(searchUrl).get().build()).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                val tracks = runCatching {
                    ProtocolJson.parseToJsonElement(body).jsonObject["tracks"]?.jsonArray
                }.getOrNull()
                firstTrackId = tracks?.firstOrNull()?.jsonObject?.get("id")?.jsonPrimitive?.contentOrNull
                steps += SelfTestStep("Search", resp.isSuccessful && (tracks?.size ?: 0) > 0, "HTTP ${resp.code} · ${tracks?.size ?: 0} tracks")
            }
        }.onFailure {
            steps += SelfTestStep("Search", false, it.message ?: "Search failed")
        }

        // 3. Stream
        val tid = firstTrackId
        if (tid != null) {
            val streamUrl = "$origin/$mode/stream/${URLEncoder.encode(tid, "UTF-8")}"
            runCatching {
                httpClient.newCall(Request.Builder().url(streamUrl).get().build()).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    val ok = resp.isSuccessful && body.contains("\"url\"")
                    steps += SelfTestStep("Stream ($tid)", ok, if (ok) "200 OK · playable URL returned" else "HTTP ${resp.code}")
                }
            }.onFailure {
                steps += SelfTestStep("Stream ($tid)", false, it.message ?: "Stream failed")
            }
        } else {
            steps += SelfTestStep("Stream", false, "Skipped — link Qobuz or add a Monochrome endpoint first")
        }

        steps
    }

    private fun renderIconPng(): ByteArray? {
        iconPngCache?.let { return it }
        return runCatching {
            val bmp = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(18, 128, 120) }
            canvas.drawRoundRect(RectF(0f, 0f, 512f, 512f), 96f, 96f, bg)
            val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                typeface = Typeface.DEFAULT_BOLD
                textAlign = Paint.Align.CENTER
                textSize = 260f
            }
            canvas.drawText("♫", 256f, 345f, txt)
            ByteArrayOutputStream().use { out ->
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                out.toByteArray().also { iconPngCache = it }
            }
        }.getOrNull()
    }
}
