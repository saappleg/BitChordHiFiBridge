package com.bitchord.hifibridge.sources

import android.util.Log
import com.bitchord.hifibridge.config.AppConfig
import com.bitchord.hifibridge.matcher.TrackMatcher
import com.bitchord.hifibridge.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder

class MonochromeSource(
    private val configProvider: () -> AppConfig,
    private val http: OkHttpClient
) : MusicSource {

    override val id: String = "monochrome"
    override val name: String = "Monochrome"

    override fun isConfigured(): Boolean = configProvider().monochromeEndpoints.isNotEmpty()

    override suspend fun search(query: String, limit: Int): AddonSearchResponse = withContext(Dispatchers.IO) {
        if (!isConfigured() || query.isBlank()) return@withContext AddonSearchResponse()

        for (base in configProvider().monochromeEndpoints) {
            val cleanBase = base.trimEnd('/')
            val searchCandidates = listOfNotNull(
                "$cleanBase/search".toHttpUrlOrNull()?.newBuilder()?.addQueryParameter("q", query)?.build(),
                "$cleanBase/search/".toHttpUrlOrNull()?.newBuilder()?.addQueryParameter("s", query)?.build(),
                "$cleanBase/catalog/search".toHttpUrlOrNull()?.newBuilder()?.addQueryParameter("q", query)?.build()
            )

            for (url in searchCandidates) {
                val tracks = runCatching {
                    val req = Request.Builder().url(url).header("Accept", "application/json").get().build()
                    http.newCall(req).execute().use { resp ->
                        val rawBody = resp.body?.string().orEmpty()
                        if (!resp.isSuccessful) {
                            Log.w(TAG, "Search failed HTTP ${resp.code} at ${url.encodedPath}: ${rawBody.take(200)}")
                            return@use null
                        }
                        val root = ProtocolJson.parseToJsonElement(rawBody)
                        extractItems(root)?.mapNotNull { el ->
                            (el as? JsonObject)?.let(::mapTrack)
                        }.orEmpty()
                    }
                }.onFailure { err ->
                    Log.w(TAG, "Search error at ${url.encodedPath}: ${err.message}")
                }.getOrNull()

                if (!tracks.isNullOrEmpty()) {
                    return@withContext AddonSearchResponse(tracks = tracks.take(limit))
                }
            }
        }
        AddonSearchResponse()
    }

    override suspend fun findByIsrc(isrc: String): AddonTrack? {
        val norm = TrackMatcher.normalizeIsrc(isrc) ?: return null
        val resp = search(norm, limit = 15)
        return resp.tracks
            .filter { TrackMatcher.normalizeIsrc(it.isrc) == norm }
            .maxByOrNull { TrackMatcher.qualityRank(it) }
    }

    override suspend fun stream(rawId: String, opts: StreamOptions): AddonStream? = withContext(Dispatchers.IO) {
        val cfg = configProvider()
        val sessionToken = cfg.monochromeSessionToken.trim()
        val encodedId = encodeUriComponent(rawId)
        val tier = TrackMatcher.normalizeQualityTier(opts.quality)
        val conductorQualityWaterfall = when (tier) {
            "low" -> listOf("low", "high")
            "high" -> listOf("high", "lossless")
            else -> listOf("lossless", "high")
        }
        val qualityWaterfall = when (tier) {
            "max", "hires" -> listOf("HI_RES_LOSSLESS", "LOSSLESS", "HIGH")
            "lossless" -> listOf("LOSSLESS", "HI_RES_LOSSLESS", "HIGH")
            else -> listOf("HIGH", "LOSSLESS")
        }

        if (sessionToken.isNotBlank()) {
            for (qParam in conductorQualityWaterfall) {
                val conductorUrl = "$CONDUCTOR_PLAY_BASE/$encodedId".toHttpUrlOrNull()?.newBuilder()
                    ?.addQueryParameter("q", qParam)
                    ?.addQueryParameter("s", sessionToken)
                    ?.build()
                if (conductorUrl != null) {
                    val req = Request.Builder()
                        .url(conductorUrl)
                        .header("Accept", "application/json")
                        .header("Origin", MONOCHROME_ORIGIN)
                        .get()
                        .build()
                    fetchStreamCandidate(
                        request = req,
                        qParam = qParam,
                        logLabel = "$CONDUCTOR_PLAY_BASE/$encodedId?q=$qParam"
                    )?.let { return@withContext it }
                }
            }
        } else {
            Log.w(TAG, "monochromeSessionToken is blank; skipping conductor.monochrome.st/v2/play")
        }

        for (base in cfg.monochromeEndpoints) {
            val cleanBase = base.trimEnd('/')
            for (qParam in qualityWaterfall) {
                val trackUrls = listOfNotNull(
                    "$cleanBase/track/$encodedId".toHttpUrlOrNull()?.newBuilder()
                        ?.addQueryParameter("quality", qParam)
                        ?.build(),
                    "$cleanBase/track".toHttpUrlOrNull()?.newBuilder()
                        ?.addQueryParameter("id", rawId)
                        ?.addQueryParameter("quality", qParam)
                        ?.build(),
                    "$cleanBase/track/".toHttpUrlOrNull()?.newBuilder()
                        ?.addQueryParameter("id", rawId)
                        ?.addQueryParameter("quality", qParam)
                        ?.build()
                )

                for (url in trackUrls) {
                    val req = Request.Builder()
                        .url(url)
                        .header("Accept", "application/json")
                        .get()
                        .build()
                    fetchStreamCandidate(
                        request = req,
                        qParam = qParam,
                        logLabel = url.toString()
                    )?.let { return@withContext it }
                }
            }
        }
        null
    }

    private fun fetchStreamCandidate(request: Request, qParam: String, logLabel: String): AddonStream? {
        return runCatching {
            http.newCall(request).execute().use { resp ->
                val contentType = resp.header("Content-Type").orEmpty().lowercase()
                if (!resp.isSuccessful) {
                    val errBody = resp.body?.string().orEmpty().take(200)
                    Log.w(TAG, "Stream failed HTTP ${resp.code} at $logLabel: $errBody")
                    return@use null
                }

                if (contentType.startsWith("audio/") || contentType.startsWith("application/octet-stream")) {
                    val finalUrl = resp.request.url.toString()
                    return@use buildAddonStream(directUrl = finalUrl, qParam = qParam, dataObj = null)
                }

                val rawBody = resp.body?.string().orEmpty()
                val root = ProtocolJson.parseToJsonElement(rawBody)
                val obj = (root as? JsonObject)
                    ?: (root as? JsonArray)?.firstOrNull()?.let { it as? JsonObject }
                    ?: run {
                        Log.w(TAG, "Unexpected JSON root at $logLabel")
                        return@use null
                    }
                val dataObj = (obj["data"] as? JsonObject) ?: obj
                val directUrl = extractStreamUrl(obj, dataObj)
                if (directUrl == null) {
                    Log.w(TAG, "No stream URL field in 200 response at $logLabel: ${rawBody.take(200)}")
                    return@use null
                }

                buildAddonStream(directUrl = directUrl, qParam = qParam, dataObj = dataObj)
            }
        }.onFailure { err ->
            Log.w(TAG, "Stream error at $logLabel: ${err.message}")
        }.getOrNull()
    }

    private fun extractStreamUrl(obj: JsonObject, dataObj: JsonObject): String? {
        for (key in STREAM_URL_KEYS) {
            dataObj[key]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let { return it }
        }
        for (key in STREAM_URL_KEYS) {
            obj[key]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let { return it }
        }
        return null
    }

    private fun buildAddonStream(directUrl: String, qParam: String, dataObj: JsonObject?): AddonStream {
        val respFormat = dataObj?.get("format")?.jsonPrimitive?.contentOrNull?.lowercase()
        val respLossless = dataObj?.get("lossless")?.jsonPrimitive?.booleanOrNull
        val respBitrate = dataObj?.get("bitrate")?.jsonPrimitive?.intOrNull
        val respQuality = dataObj?.get("quality")?.jsonPrimitive?.contentOrNull?.uppercase()
        val qUpper = qParam.uppercase()

        val isFlac = respLossless
            ?: if (respFormat != null) respFormat == "flac" else (qUpper != "HIGH" && qUpper != "LOW")
        val bd = (dataObj?.get("bitDepth") ?: dataObj?.get("bit_depth"))?.jsonPrimitive?.intOrNull
            ?: if (qUpper == "HI_RES_LOSSLESS") 24 else 16
        val sr = (dataObj?.get("sampleRate") ?: dataObj?.get("sample_rate"))?.jsonPrimitive?.intOrNull
            ?: if (qUpper == "HI_RES_LOSSLESS") 96000 else 44100

        val formatName = if (isFlac) "flac" else (respFormat ?: "aac")
        val containerName = if (isFlac) "flac" else (respFormat ?: "m4a")
        val streamQual = when {
            qUpper == "HI_RES_LOSSLESS" && isFlac -> "HI_RES_LOSSLESS"
            isFlac -> "LOSSLESS"
            respQuality == "LOW" || qUpper == "LOW" -> "LOW"
            else -> "HIGH"
        }
        val bitrateKbps = if (!isFlac) {
            respBitrate?.let { if (it > 1000) it / 1000 else it } ?: if (streamQual == "LOW") 128 else 320
        } else null
        val qualityLabel = if (isFlac) {
            "${bd}-bit / ${sr / 1000} kHz"
        } else {
            "${bitrateKbps ?: 320} kbps ${formatName.uppercase()}"
        }
        val expMs = dataObj?.get("exp")?.jsonPrimitive?.longOrNull?.let { rawExp ->
            if (rawExp < 10_000_000_000L) rawExp * 1000L else rawExp
        } ?: (System.currentTimeMillis() + 14 * 60 * 1000L)

        return AddonStream(
            url = directUrl,
            format = formatName,
            quality = qualityLabel,
            streamQuality = streamQual,
            codec = formatName,
            container = containerName,
            sampleRate = sr,
            bitDepth = if (isFlac) bd else null,
            bitrate = bitrateKbps,
            provider = name,
            audioQuality = streamQual,
            expiresAt = expMs
        )
    }

    private fun encodeUriComponent(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun extractItems(root: JsonElement): JsonArray? {
        if (root is JsonArray) return root
        val obj = root as? JsonObject ?: return null
        return (obj["tracks"] as? JsonArray)
            ?: (obj["items"] as? JsonArray)
            ?: (obj["topResults"] as? JsonArray)
            ?: (obj["data"] as? JsonObject)?.get("tracks")?.jsonArrayOrNull()
            ?: (obj["data"] as? JsonObject)?.get("items")?.jsonArrayOrNull()
            ?: (obj["tracks"] as? JsonObject)?.get("items")?.jsonArrayOrNull()
    }

    private fun JsonElement?.jsonArrayOrNull(): JsonArray? = this as? JsonArray

    private fun mapTrack(obj: JsonObject): AddonTrack? {
        val rawId = obj["trackId"]?.jsonPrimitive?.contentOrNull
            ?: obj["id"]?.jsonPrimitive?.contentOrNull
            ?: return null
        val title = obj["title"]?.jsonPrimitive?.contentOrNull ?: "Untitled"
        val artist = (obj["artistNames"] as? JsonArray)
            ?.mapNotNull { it.jsonPrimitive.contentOrNull?.takeIf(String::isNotBlank) }
            ?.joinToString(", ")
            ?.takeIf { it.isNotBlank() }
            ?: obj["artist"]?.jsonObject?.get("name")?.jsonPrimitive?.contentOrNull
            ?: (obj["artists"] as? JsonArray)?.firstOrNull()?.jsonObject?.get("name")?.jsonPrimitive?.contentOrNull
            ?: "Unknown Artist"
        val albumObj = obj["album"] as? JsonObject
        val rawDuration = obj["duration"]?.jsonPrimitive?.doubleOrNull
        val durationSeconds = rawDuration?.let { if (it > 1000.0) it / 1000.0 else it }
        val qualityTag = obj["audioQuality"]?.jsonPrimitive?.contentOrNull.orEmpty().uppercase()
        val isHiRes = qualityTag.contains("HI_RES")
        val isLossless = qualityTag.isBlank() || isHiRes || qualityTag.contains("LOSSLESS")

        return AddonTrack(
            id = "monochrome:$rawId",
            title = title,
            artist = artist,
            album = albumObj?.get("title")?.jsonPrimitive?.contentOrNull
                ?: obj["albumTitle"]?.jsonPrimitive?.contentOrNull
                ?: obj["releaseTitle"]?.jsonPrimitive?.contentOrNull,
            duration = durationSeconds,
            artworkURL = obj["artwork"]?.jsonPrimitive?.contentOrNull
                ?: obj["cover"]?.jsonPrimitive?.contentOrNull
                ?: albumObj?.get("cover")?.jsonPrimitive?.contentOrNull,
            format = if (isLossless) "flac" else "aac",
            audioQuality = when {
                isHiRes -> "HI_RES_LOSSLESS"
                isLossless -> "LOSSLESS"
                else -> "HIGH"
            },
            isrc = TrackMatcher.normalizeIsrc(obj["isrc"]?.jsonPrimitive?.contentOrNull),
            provider = name,
            sourceId = rawId,
            albumId = obj["releaseId"]?.jsonPrimitive?.contentOrNull
                ?: albumObj?.get("id")?.jsonPrimitive?.contentOrNull,
            trackNumber = obj["trackNumber"]?.jsonPrimitive?.intOrNull,
            year = obj["releaseDate"]?.jsonPrimitive?.contentOrNull?.take(4),
            bitDepth = if (isHiRes) 24 else 16,
            sampleRate = if (isHiRes) 96000 else 44100,
            version = obj["version"]?.jsonPrimitive?.contentOrNull
                ?: obj["versionTitle"]?.jsonPrimitive?.contentOrNull
                ?: obj["version_title"]?.jsonPrimitive?.contentOrNull,
            subtitle = obj["subtitle"]?.jsonPrimitive?.contentOrNull
        )
    }

    companion object {
        private const val TAG = "MonochromeSource"
        private const val CONDUCTOR_PLAY_BASE = "https://conductor.monochrome.st/v2/play"
        private const val MONOCHROME_ORIGIN = "https://monochrome.st"
        private val STREAM_URL_KEYS = listOf("OriginalTrackUrl", "url", "streamUrl", "stream_url")
    }
}
