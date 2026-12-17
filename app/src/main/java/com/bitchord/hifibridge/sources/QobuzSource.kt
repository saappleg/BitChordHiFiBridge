package com.bitchord.hifibridge.sources

import com.bitchord.hifibridge.config.AppConfig
import com.bitchord.hifibridge.matcher.TrackMatcher
import com.bitchord.hifibridge.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.security.MessageDigest

class QobuzSource(
    private val configProvider: () -> AppConfig,
    private val http: OkHttpClient
) : MusicSource {

    override val id: String = "qobuz"
    override val name: String = "Qobuz"

    override fun isConfigured(): Boolean {
        val cfg = configProvider()
        return cfg.qobuzAppId.isNotBlank() && cfg.qobuzUserToken.isNotBlank()
    }

    suspend fun login(email: String, passwordPlain: String, appId: String): Result<String> = withContext(Dispatchers.IO) {
        if (appId.isBlank()) return@withContext Result.failure(IllegalArgumentException("Qobuz App ID is required."))
        val url = "$API_BASE/user/login".toHttpUrl().newBuilder()
            .addQueryParameter("email", email.trim())
            .addQueryParameter("password", md5(passwordPlain))
            .addQueryParameter("app_id", appId.trim())
            .build()

        runCatching {
            val req = Request.Builder().url(url).header("User-Agent", UA).get().build()
            http.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("Qobuz login failed (HTTP ${resp.code})")
                val obj = ProtocolJson.parseToJsonElement(body).jsonObject
                obj["user_auth_token"]?.jsonPrimitive?.contentOrNull
                    ?: error("No user_auth_token returned by Qobuz")
            }
        }
    }

    override suspend fun search(query: String, limit: Int): AddonSearchResponse = withContext(Dispatchers.IO) {
        if (!isConfigured() || query.isBlank()) return@withContext AddonSearchResponse()
        val lim = limit.coerceIn(1, 50)
        val root = qobuzGet("/catalog/search", mapOf("query" to query, "limit" to lim.toString()))
            ?: return@withContext AddonSearchResponse()

        val tracks = root["tracks"]?.jsonObject?.get("items")?.jsonArray
            ?.mapNotNull { mapTrack(it.jsonObject) }.orEmpty()
        val albums = root["albums"]?.jsonObject?.get("items")?.jsonArray
            ?.mapNotNull { mapAlbum(it.jsonObject) }.orEmpty()
        val artists = root["artists"]?.jsonObject?.get("items")?.jsonArray
            ?.mapNotNull { mapArtist(it.jsonObject) }.orEmpty()
        val playlists = root["playlists"]?.jsonObject?.get("items")?.jsonArray
            ?.mapNotNull { mapPlaylist(it.jsonObject) }.orEmpty()

        AddonSearchResponse(tracks, albums, artists, playlists)
    }

    override suspend fun findByIsrc(isrc: String): AddonTrack? = withContext(Dispatchers.IO) {
        val norm = TrackMatcher.normalizeIsrc(isrc) ?: return@withContext null
        if (!isConfigured()) return@withContext null

        val root = qobuzGet("/track/search", mapOf("query" to norm, "limit" to "25"))
            ?: return@withContext null
        val items = root["tracks"]?.jsonObject?.get("items")?.jsonArray ?: return@withContext null

        items.mapNotNull { mapTrack(it.jsonObject) }
            .filter { TrackMatcher.normalizeIsrc(it.isrc) == norm }
            .maxByOrNull { TrackMatcher.qualityRank(it) }
    }

    override suspend fun stream(rawId: String, opts: StreamOptions): AddonStream? = withContext(Dispatchers.IO) {
        val cfg = configProvider()
        if (!isConfigured() || cfg.qobuzSecret.isBlank()) return@withContext null

        val tier = TrackMatcher.normalizeQualityTier(opts.quality)
        val formatOrder = WATERFALLS[tier] ?: WATERFALLS.getValue("max")

        for (formatId in formatOrder) {
            val ts = System.currentTimeMillis() / 1000L
            val sig = md5("trackgetFileUrlformat_id${formatId}intentstreamtrack_id${rawId}${ts}${cfg.qobuzSecret}")

            val obj = qobuzGet(
                "/track/getFileUrl",
                mapOf(
                    "track_id" to rawId,
                    "format_id" to formatId.toString(),
                    "intent" to "stream",
                    "request_ts" to ts.toString(),
                    "request_sig" to sig
                )
            ) ?: continue

            val streamUrl = obj["url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: continue
            val isLossless = formatId != 5
            var bitDepth = obj["bit_depth"]?.jsonPrimitive?.intOrNull
            var sampleRate = obj["sampling_rate"]?.jsonPrimitive?.doubleOrNull?.let {
                if (it > 1000.0) it.toInt() else (it * 1000.0).toInt()
            }

            if (isLossless && (bitDepth == null || sampleRate == null)) {
                val (probedSr, probedBd) = inspectFlacHeader(streamUrl)
                if (sampleRate == null) sampleRate = probedSr
                if (bitDepth == null) bitDepth = probedBd
            }

            val actualBitDepth = bitDepth ?: if (formatId == 27 || formatId == 7) 24 else 16
            val actualSampleRate = sampleRate ?: if (formatId == 27) 192000 else if (formatId == 7) 96000 else 44100
            val streamQuality = when {
                !isLossless -> "HIGH"
                actualBitDepth >= 24 || actualSampleRate > 48000 -> "HI_RES_LOSSLESS"
                else -> "LOSSLESS"
            }
            val qualityLabel = if (isLossless) {
                "${actualBitDepth}-bit / ${formatKhz(actualSampleRate)} kHz"
            } else {
                "320 kbps MP3"
            }

            return@withContext AddonStream(
                url = streamUrl,
                format = if (isLossless) "flac" else "mp3",
                quality = qualityLabel,
                streamQuality = streamQuality,
                codec = if (isLossless) "flac" else "mp3",
                container = if (isLossless) "flac" else "mp3",
                sampleRate = actualSampleRate,
                bitDepth = if (isLossless) actualBitDepth else null,
                bitrate = if (!isLossless) 320 else null,
                provider = name,
                audioQuality = streamQuality,
                expiresAt = System.currentTimeMillis() + 14 * 60 * 1000L
            )
        }
        null
    }

    override suspend fun album(rawId: String): JsonElement? = withContext(Dispatchers.IO) {
        val cleanId = rawId.removePrefix("al:")
        val obj = qobuzGet("/album/get", mapOf("album_id" to cleanId)) ?: return@withContext null
        val tracks = obj["tracks"]?.jsonObject?.get("items")?.jsonArray
            ?.mapNotNull { mapTrack(it.jsonObject) }.orEmpty()
        buildJsonObject {
            put("id", "qobuz:al:$cleanId")
            put("title", obj["title"]?.jsonPrimitive?.contentOrNull ?: "Untitled Album")
            put("artist", obj["artist"]?.jsonObject?.get("name")?.jsonPrimitive?.contentOrNull ?: "Unknown Artist")
            qImage(obj["image"])?.let { put("artworkURL", it) }
            put("tracks", ProtocolJson.encodeToJsonElement(tracks))
        }
    }

    override suspend fun artist(rawId: String): JsonElement? = withContext(Dispatchers.IO) {
        val cleanId = rawId.removePrefix("ar:")
        val obj = qobuzGet("/artist/get", mapOf("artist_id" to cleanId, "extra" to "albums")) ?: return@withContext null
        val albums = obj["albums"]?.jsonObject?.get("items")?.jsonArray
            ?.mapNotNull { mapAlbum(it.jsonObject) }.orEmpty()
        buildJsonObject {
            put("id", "qobuz:ar:$cleanId")
            put("name", obj["name"]?.jsonPrimitive?.contentOrNull ?: "Unknown Artist")
            qImage(obj["image"])?.let { put("artworkURL", it) }
            put("albums", ProtocolJson.encodeToJsonElement(albums))
        }
    }

    override suspend fun playlist(rawId: String): JsonElement? = withContext(Dispatchers.IO) {
        val cleanId = rawId.removePrefix("pl:")
        val obj = qobuzGet("/playlist/get", mapOf("playlist_id" to cleanId, "extra" to "tracks")) ?: return@withContext null
        val tracks = obj["tracks"]?.jsonObject?.get("items")?.jsonArray
            ?.mapNotNull { mapTrack(it.jsonObject) }.orEmpty()
        buildJsonObject {
            put("id", "qobuz:pl:$cleanId")
            put("title", obj["name"]?.jsonPrimitive?.contentOrNull ?: "Untitled Playlist")
            put("tracks", ProtocolJson.encodeToJsonElement(tracks))
        }
    }

    private fun qobuzGet(path: String, params: Map<String, String>): JsonObject? {
        val cfg = configProvider()
        val urlBuilder = "$API_BASE$path".toHttpUrl().newBuilder()
            .addQueryParameter("app_id", cfg.qobuzAppId)
        params.forEach { (k, v) -> urlBuilder.addQueryParameter(k, v) }

        val req = Request.Builder()
            .url(urlBuilder.build())
            .header("User-Agent", UA)
            .header("X-App-Id", cfg.qobuzAppId)
            .header("X-User-Auth-Token", cfg.qobuzUserToken)
            .get()
            .build()

        return runCatching {
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                ProtocolJson.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
            }
        }.getOrNull()
    }

    private fun inspectFlacHeader(url: String): Pair<Int?, Int?> {
        return runCatching {
            val req = Request.Builder()
                .url(url)
                .header("Range", "bytes=0-65535")
                .header("User-Agent", UA)
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful && resp.code != 206) return@use null to null
                val bytes = resp.body?.bytes() ?: return@use null to null
                if (bytes.size < 42 || String(bytes.copyOfRange(0, 4), Charsets.US_ASCII) != "fLaC") {
                    return@use null to null
                }
                var i = 4
                while (i + 4 <= bytes.size) {
                    val header = bytes[i].toInt() and 0xFF
                    val blockType = header and 0x7F
                    val blockLen = ((bytes[i + 1].toInt() and 0xFF) shl 16) or
                        ((bytes[i + 2].toInt() and 0xFF) shl 8) or
                        (bytes[i + 3].toInt() and 0xFF)
                    val start = i + 4
                    val end = start + blockLen
                    if (end > bytes.size) return@use null to null
                    if (blockType == 0 && blockLen == 34) {
                        val b = bytes.copyOfRange(start, end)
                        val sr = ((b[10].toInt() and 0xFF) shl 12) or
                            ((b[11].toInt() and 0xFF) shl 4) or
                            ((b[12].toInt() and 0xFF) shr 4)
                        val bd = (((b[12].toInt() and 0x01) shl 4) or ((b[13].toInt() and 0xFF) shr 4)) + 1
                        return@use (sr.takeIf { it in 8000..768000 } to bd.takeIf { it in 8..32 })
                    }
                    if ((header and 0x80) != 0) break
                    i = end
                }
                null to null
            }
        }.getOrDefault(null to null)
    }

    private fun mapTrack(obj: JsonObject): AddonTrack? {
        val rawId = obj["id"]?.jsonPrimitive?.contentOrNull ?: return null
        val title = obj["title"]?.jsonPrimitive?.contentOrNull ?: "Untitled"
        val album = obj["album"]?.jsonObject
        val artist = obj["performer"]?.jsonObject?.get("name")?.jsonPrimitive?.contentOrNull
            ?: album?.get("artist")?.jsonObject?.get("name")?.jsonPrimitive?.contentOrNull
            ?: "Unknown Artist"
        val hires = obj["hires"]?.jsonPrimitive?.booleanOrNull == true
        val lossless = obj["lossless"]?.jsonPrimitive?.booleanOrNull == true
        val bitDepth = obj["maximum_bit_depth"]?.jsonPrimitive?.intOrNull ?: if (hires) 24 else 16
        val sampleRate = obj["maximum_sampling_rate"]?.jsonPrimitive?.doubleOrNull?.let {
            if (it > 1000.0) it.toInt() else (it * 1000.0).toInt()
        } ?: if (hires) 96000 else 44100

        return AddonTrack(
            id = "qobuz:$rawId",
            title = title,
            artist = artist,
            album = album?.get("title")?.jsonPrimitive?.contentOrNull,
            duration = obj["duration"]?.jsonPrimitive?.doubleOrNull,
            artworkURL = qImage(album?.get("image")),
            format = if (hires || lossless) "flac" else "mp3",
            audioQuality = when {
                hires -> "HI_RES_LOSSLESS"
                lossless -> "LOSSLESS"
                else -> "HIGH"
            },
            isrc = TrackMatcher.normalizeIsrc(obj["isrc"]?.jsonPrimitive?.contentOrNull),
            provider = name,
            sourceId = rawId,
            albumId = album?.get("id")?.jsonPrimitive?.contentOrNull,
            trackNumber = obj["track_number"]?.jsonPrimitive?.intOrNull,
            year = album?.get("release_date_original")?.jsonPrimitive?.contentOrNull?.take(4),
            bitDepth = bitDepth,
            sampleRate = sampleRate
        )
    }

    private fun mapAlbum(obj: JsonObject): AddonAlbum? {
        val rawId = obj["id"]?.jsonPrimitive?.contentOrNull ?: return null
        return AddonAlbum(
            id = "qobuz:al:$rawId",
            title = obj["title"]?.jsonPrimitive?.contentOrNull ?: "Untitled Album",
            artist = obj["artist"]?.jsonObject?.get("name")?.jsonPrimitive?.contentOrNull ?: "Unknown Artist",
            artworkURL = qImage(obj["image"]),
            trackCount = obj["tracks_count"]?.jsonPrimitive?.intOrNull,
            year = obj["release_date_original"]?.jsonPrimitive?.contentOrNull?.take(4)
        )
    }

    private fun mapArtist(obj: JsonObject): AddonArtist? {
        val rawId = obj["id"]?.jsonPrimitive?.contentOrNull ?: return null
        return AddonArtist(
            id = "qobuz:ar:$rawId",
            name = obj["name"]?.jsonPrimitive?.contentOrNull ?: "Unknown Artist",
            artworkURL = qImage(obj["image"]),
            genres = emptyList()
        )
    }

    private fun mapPlaylist(obj: JsonObject): AddonPlaylist? {
        val rawId = obj["id"]?.jsonPrimitive?.contentOrNull ?: return null
        return AddonPlaylist(
            id = "qobuz:pl:$rawId",
            title = obj["name"]?.jsonPrimitive?.contentOrNull ?: "Untitled Playlist",
            creator = obj["owner"]?.jsonObject?.get("name")?.jsonPrimitive?.contentOrNull ?: name,
            artworkURL = qImage(obj["image"]),
            trackCount = obj["tracks_count"]?.jsonPrimitive?.intOrNull
        )
    }

    private fun qImage(el: JsonElement?): String? {
        if (el is JsonPrimitive) return el.contentOrNull?.replace("http://", "https://")
        val obj = el as? JsonObject ?: return null
        return (obj["large"] ?: obj["medium"] ?: obj["small"] ?: obj["thumbnail"])
            ?.jsonPrimitive?.contentOrNull?.replace("http://", "https://")
    }

    private fun formatKhz(hz: Int): String {
        val khz = hz / 1000.0
        return if (khz % 1.0 == 0.0) khz.toInt().toString() else "%.1f".format(khz)
    }

    private fun md5(input: String): String =
        MessageDigest.getInstance("MD5")
            .digest(input.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    companion object {
        private const val API_BASE = "https://www.qobuz.com/api.json/0.2"
        private const val UA = "Mozilla/5.0"
        private val WATERFALLS = mapOf(
            "max" to listOf(27, 7, 6, 5),
            "hires" to listOf(27, 7, 6, 5),
            "lossless" to listOf(6, 7, 27, 5),
            "high" to listOf(5, 6, 7, 27),
            "low" to listOf(5, 6, 7, 27)
        )
    }
}
