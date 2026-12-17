package com.bitchord.hifibridge.sources

import com.bitchord.hifibridge.config.AppConfig
import com.bitchord.hifibridge.matcher.TrackMatcher
import com.bitchord.hifibridge.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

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
                "$cleanBase/search/".toHttpUrlOrNull()?.newBuilder()?.addQueryParameter("s", query)?.build()
            )

            for (url in searchCandidates) {
                val tracks = runCatching {
                    val req = Request.Builder().url(url).header("Accept", "application/json").get().build()
                    http.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) return@use null
                        val root = ProtocolJson.parseToJsonElement(resp.body?.string().orEmpty())
                        extractItems(root)?.mapNotNull { el ->
                            (el as? JsonObject)?.let(::mapTrack)
                        }.orEmpty()
                    }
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
        val tier = TrackMatcher.normalizeQualityTier(opts.quality)
        val qualityWaterfall = when (tier) {
            "max", "hires" -> listOf("HI_RES_LOSSLESS", "LOSSLESS", "HIGH")
            "lossless" -> listOf("LOSSLESS", "HI_RES_LOSSLESS", "HIGH")
            else -> listOf("HIGH", "LOSSLESS")
        }

        for (base in configProvider().monochromeEndpoints) {
            val cleanBase = base.trimEnd('/')
            for (qParam in qualityWaterfall) {
                val trackUrls = listOfNotNull(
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
                    val resolved = runCatching {
                        val req = Request.Builder().url(url).header("Accept", "application/json").get().build()
                        http.newCall(req).execute().use { resp ->
                            if (!resp.isSuccessful) return@use null
                            val root = ProtocolJson.parseToJsonElement(resp.body?.string().orEmpty())
                            val obj = (root as? JsonObject) ?: (root as? JsonArray)?.firstOrNull()?.jsonObject ?: return@use null
                            val dataObj = obj["data"] as? JsonObject ?: obj

                            val directUrl = dataObj["OriginalTrackUrl"]?.jsonPrimitive?.contentOrNull
                                ?: dataObj["url"]?.jsonPrimitive?.contentOrNull
                                ?: dataObj["streamUrl"]?.jsonPrimitive?.contentOrNull
                                ?: obj["OriginalTrackUrl"]?.jsonPrimitive?.contentOrNull
                                ?: obj["url"]?.jsonPrimitive?.contentOrNull
                                ?: obj["streamUrl"]?.jsonPrimitive?.contentOrNull
                                ?: return@use null

                            val bd = dataObj["bitDepth"]?.jsonPrimitive?.intOrNull
                                ?: if (qParam == "HI_RES_LOSSLESS") 24 else 16
                            val sr = dataObj["sampleRate"]?.jsonPrimitive?.intOrNull
                                ?: if (qParam == "HI_RES_LOSSLESS") 96000 else 44100
                            val isFlac = qParam != "HIGH"

                            AddonStream(
                                url = directUrl,
                                format = if (isFlac) "flac" else "aac",
                                quality = if (isFlac) "${bd}-bit / ${sr / 1000} kHz" else "320 kbps AAC",
                                streamQuality = qParam,
                                codec = if (isFlac) "flac" else "aac",
                                container = if (isFlac) "flac" else "m4a",
                                sampleRate = sr,
                                bitDepth = if (isFlac) bd else null,
                                provider = name,
                                audioQuality = qParam,
                                expiresAt = System.currentTimeMillis() + 14 * 60 * 1000L
                            )
                        }
                    }.getOrNull()

                    if (resolved != null) return@withContext resolved
                }
            }
        }
        null
    }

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
        val isLossless = isHiRes || qualityTag.contains("LOSSLESS")

        return AddonTrack(
            id = "monochrome:$rawId",
            title = title,
            artist = artist,
            album = albumObj?.get("title")?.jsonPrimitive?.contentOrNull
                ?: obj["albumTitle"]?.jsonPrimitive?.contentOrNull,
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
            bitDepth = if (isHiRes) 24 else 16,
            sampleRate = if (isHiRes) 96000 else 44100
        )
    }
}
