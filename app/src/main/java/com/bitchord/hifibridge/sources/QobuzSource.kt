package com.bitchord.hifibridge.sources

import android.util.Base64
import android.util.Log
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
import java.util.Locale
import java.util.concurrent.TimeUnit

data class QobuzBundleCredentials(
    val appId: String,
    val secrets: List<String>
)

data class QobuzLoginResult(
    val appId: String,
    val appSecret: String,
    val userAuthToken: String,
    val email: String
)

class QobuzSource(
    private val configProvider: () -> AppConfig,
    private val http: OkHttpClient
) : MusicSource {

    override val id: String = "qobuz"
    override val name: String = "Qobuz"

    @Volatile
    private var cachedBundle: QobuzBundleCredentials? = null

    private val bundleHttp: OkHttpClient by lazy {
        http.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .callTimeout(75, TimeUnit.SECONDS)
            .build()
    }

    private val probeHttp: OkHttpClient by lazy {
        http.newBuilder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    override fun isConfigured(): Boolean {
        val cfg = configProvider()
        return cfg.qobuzAppId.isNotBlank() && cfg.qobuzUserToken.isNotBlank()
    }

    /**
     * Fetches the active Qobuz web player bundle.js and extracts the paired app_id
     * and candidate app_secret values (cached in memory once retrieved).
     */
    suspend fun fetchBundleCredentials(forceRefresh: Boolean = false): Result<QobuzBundleCredentials> =
        withContext(Dispatchers.IO) {
            if (!forceRefresh) {
                cachedBundle?.let { return@withContext Result.success(it) }
            }
            runCatching {
                val loginHtml = httpGetTextOrThrow(WEB_LOGIN_URL, bundleHttp)

                val bundlePath = BUNDLE_PATH_REGEX.find(loginHtml)?.groupValues?.getOrNull(1)
                    ?: BUNDLE_PATH_FALLBACK_REGEX.find(loginHtml)?.groupValues?.getOrNull(1)
                    ?: error("Could not locate Qobuz bundle.js path on play.qobuz.com")

                val bundleUrl = if (bundlePath.startsWith("http")) {
                    bundlePath
                } else {
                    "https://play.qobuz.com$bundlePath"
                }

                val bundleJs = httpGetTextOrThrow(bundleUrl, bundleHttp)

                val appId = APP_ID_REGEX.find(bundleJs)?.groupValues?.getOrNull(1)
                    ?: error("Could not extract Qobuz app_id from bundle.js")

                val seeds = LinkedHashMap<String, String>()
                for (match in SEED_REGEX.findAll(bundleJs)) {
                    val seed = match.groupValues[1]
                    val tz = match.groupValues[2].replaceFirstChar {
                        if (it.isLowerCase()) it.titlecase(Locale.US) else it.toString()
                    }
                    seeds[tz] = seed
                }

                val secrets = mutableListOf<String>()
                if (seeds.isNotEmpty()) {
                    val tzPattern = seeds.keys.joinToString("|") { Regex.escape(it) }
                    val infoExtrasRegex = Regex(
                        """name:"\w+/($tzPattern)",info:"([\w=]+)",extras:"([\w=]+)""""
                    )
                    for (match in infoExtrasRegex.findAll(bundleJs)) {
                        val tz = match.groupValues[1]
                        val info = match.groupValues[2]
                        val extras = match.groupValues[3]
                        val seed = seeds[tz] ?: continue
                        val combined = seed + info + extras
                        if (combined.length > 44) {
                            val trimmed = combined.dropLast(44)
                            runCatching {
                                String(Base64.decode(trimmed, Base64.DEFAULT), Charsets.UTF_8).trim()
                            }.getOrNull()?.takeIf { it.isNotBlank() }?.let { secrets.add(it) }
                        }
                    }
                }

                if (secrets.isEmpty()) {
                    error("Could not extract Qobuz signing secrets from bundle.js")
                }

                QobuzBundleCredentials(appId = appId, secrets = secrets.distinct())
                    .also { cachedBundle = it }
            }
        }

    /**
     * Completes an in-app browser login: pairs the captured user_auth_token with
     * an auto-extracted app_id and verifies which candidate app_secret signs streams cleanly.
     */
    suspend fun completeWebLogin(
        userAuthToken: String,
        email: String = "",
        observedAppId: String? = null
    ): Result<QobuzLoginResult> = withContext(Dispatchers.IO) {
        runCatching {
            val token = userAuthToken.trim()
            if (token.isBlank()) error("Empty Qobuz session token")

            val bundle = fetchBundleCredentials().getOrThrow()
            val candidateAppIds = listOfNotNull(
                observedAppId?.trim()?.takeIf { it.isNotBlank() },
                bundle.appId.trim().takeIf { it.isNotBlank() }
            ).distinct()
            Log.i(TAG, "completeWebLogin: candidateAppIds=$candidateAppIds tokenLen=${token.length}")

            var chosenAppId = candidateAppIds.first()
            var verifiedSecret: String? = null
            var verifiedEmail: String? = null
            var sawAuthSuccess = false
            var lastAuthFailureCode: Int? = null

            for (candId in candidateAppIds) {
                val (userCode, profileEmail) = verifyUserSession(candId, token)
                if (userCode in 200..299) {
                    sawAuthSuccess = true
                    if (!profileEmail.isNullOrBlank() && verifiedEmail.isNullOrBlank()) {
                        verifiedEmail = profileEmail
                    }
                    chosenAppId = candId
                    verifiedSecret = findWorkingSecret(candId, token, bundle.secrets)
                    break
                } else if (userCode == 401 || userCode == 403) {
                    lastAuthFailureCode = userCode
                    Log.w(TAG, "completeWebLogin: appId=$candId rejected token on /user/get (HTTP $userCode, tokenLen=${token.length})")
                } else {
                    val secret = findWorkingSecret(candId, token, bundle.secrets)
                    if (secret != null) {
                        sawAuthSuccess = true
                        chosenAppId = candId
                        verifiedSecret = secret
                        break
                    }
                }
            }

            if (!sawAuthSuccess && lastAuthFailureCode != null) {
                error("Qobuz rejected captured session token (HTTP $lastAuthFailureCode, tokenLen=${token.length}). Please sign in again.")
            }

            QobuzLoginResult(
                appId = chosenAppId,
                appSecret = verifiedSecret ?: bundle.secrets.first(),
                userAuthToken = token,
                email = email.trim().ifBlank { verifiedEmail.orEmpty() }
            )
        }
    }

    /**
     * Direct email/password login that auto-fetches app_id and app_secret if not supplied.
     */
    suspend fun autoLogin(
        email: String,
        passwordPlain: String,
        overrideAppId: String = "",
        overrideSecret: String = ""
    ): Result<QobuzLoginResult> = withContext(Dispatchers.IO) {
        runCatching {
            val bundle = if (overrideAppId.isBlank() || overrideSecret.isBlank()) {
                fetchBundleCredentials().getOrThrow()
            } else {
                null
            }
            val appId = overrideAppId.trim().ifBlank { bundle!!.appId }
            val token = login(email, passwordPlain, appId).getOrThrow()

            val candidateSecrets = buildList {
                if (overrideSecret.isNotBlank()) add(overrideSecret.trim())
                if (bundle != null) addAll(bundle.secrets)
            }.distinct()

            val workingSecret = findWorkingSecret(appId, token, candidateSecrets)
                ?: candidateSecrets.firstOrNull()
                ?: error("No Qobuz app secret available")

            QobuzLoginResult(
                appId = appId,
                appSecret = workingSecret,
                userAuthToken = token,
                email = email.trim()
            )
        }
    }

    suspend fun login(email: String, passwordPlain: String, appId: String): Result<String> = withContext(Dispatchers.IO) {
        if (appId.isBlank()) return@withContext Result.failure(IllegalArgumentException("Qobuz App ID is required."))
        val url = "$API_BASE/user/login".toHttpUrl().newBuilder()
            .addQueryParameter("email", email.trim())
            .addQueryParameter("password", md5(passwordPlain))
            .addQueryParameter("app_id", appId.trim())
            .build()

        runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", DESKTOP_UA)
                .header("X-App-Id", appId.trim())
                .get()
                .build()
            http.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val detail = runCatching {
                        ProtocolJson.parseToJsonElement(body).jsonObject["message"]?.jsonPrimitive?.contentOrNull
                    }.getOrNull()
                    error("Qobuz login failed (HTTP ${resp.code}${if (detail != null) ": $detail" else ""})")
                }
                val obj = ProtocolJson.parseToJsonElement(body).jsonObject
                obj["user_auth_token"]?.jsonPrimitive?.contentOrNull
                    ?: error("No user_auth_token returned by Qobuz")
            }
        }
    }

    private fun verifyUserSession(appId: String, token: String): Pair<Int, String?> {
        val url = "$API_BASE/user/get".toHttpUrl().newBuilder()
            .addQueryParameter("app_id", appId)
            .addQueryParameter("user_auth_token", token)
            .build()
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", DESKTOP_UA)
            .header("X-App-Id", appId)
            .header("X-User-Auth-Token", token)
            .get()
            .build()
        return runCatching {
            probeHttp.newCall(req).execute().use { resp ->
                val rawBody = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@use resp.code to null
                }
                val email = runCatching {
                    ProtocolJson.parseToJsonElement(rawBody).jsonObject["email"]?.jsonPrimitive?.contentOrNull
                }.getOrNull()
                resp.code to email
            }
        }.onFailure { err ->
            Log.w(TAG, "Qobuz /user/get probe error for appId=$appId: ${err.message}")
        }.getOrDefault(-1 to null)
    }

    private fun findWorkingSecret(appId: String, token: String, secrets: List<String>): String? {
        var lastCode: Int? = null
        for (secret in secrets) {
            val ts = System.currentTimeMillis() / 1000L
            val sig = md5("trackgetFileUrlformat_id5intentstreamtrack_id${TEST_TRACK_ID}${ts}${secret}")
            val url = "$API_BASE/track/getFileUrl".toHttpUrl().newBuilder()
                .addQueryParameter("app_id", appId)
                .addQueryParameter("user_auth_token", token)
                .addQueryParameter("track_id", TEST_TRACK_ID)
                .addQueryParameter("format_id", "5")
                .addQueryParameter("intent", "stream")
                .addQueryParameter("request_ts", ts.toString())
                .addQueryParameter("request_sig", sig)
                .build()

            val req = Request.Builder()
                .url(url)
                .header("User-Agent", DESKTOP_UA)
                .header("X-App-Id", appId)
                .header("X-User-Auth-Token", token)
                .get()
                .build()

            val ok = runCatching {
                probeHttp.newCall(req).execute().use { resp ->
                    lastCode = resp.code
                    resp.isSuccessful
                }
            }.getOrDefault(false)

            if (ok) return secret
        }
        Log.w(TAG, "No working Qobuz app secret found for appId=$appId (tested=${secrets.size}, lastHttp=$lastCode)")
        return null
    }

    private fun httpGetTextOrThrow(url: String, client: OkHttpClient): String {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", DESKTOP_UA)
            .header("Accept", "text/html,application/javascript,*/*;q=0.8")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                error("Failed fetching $url (HTTP${resp.code})")
            }
            return resp.body?.string() ?: error("Empty response from $url")
        }
    }

    override suspend fun search(query: String, limit: Int): AddonSearchResponse = withContext(Dispatchers.IO) {
        if (!isConfigured() || query.isBlank()) return@withContext AddonSearchResponse()
        val lim = limit.coerceIn(1, 50)

        val root = qobuzGet("/catalog/search", mapOf("query" to query, "limit" to lim.toString()))
            ?: qobuzGet("/catalog/search", mapOf("q" to query, "limit" to lim.toString()))
            ?: qobuzGet("/track/search", mapOf("query" to query, "limit" to lim.toString()))
            ?: qobuzGet("/track/search", mapOf("q" to query, "limit" to lim.toString()))
            ?: return@withContext AddonSearchResponse()

        val tracksContainer = root["tracks"]
        val tracksArray = when (tracksContainer) {
            is JsonObject -> tracksContainer["items"] as? JsonArray
            is JsonArray -> tracksContainer
            else -> null
        }
        val tracks = tracksArray?.mapNotNull { (it as? JsonObject)?.let(::mapTrack) }.orEmpty()

        val albums = (root["albums"] as? JsonObject)?.get("items")?.jsonArrayOrNull()
            ?.mapNotNull { (it as? JsonObject)?.let(::mapAlbum) }.orEmpty()
        val artists = (root["artists"] as? JsonObject)?.get("items")?.jsonArrayOrNull()
            ?.mapNotNull { (it as? JsonObject)?.let(::mapArtist) }.orEmpty()
        val playlists = (root["playlists"] as? JsonObject)?.get("items")?.jsonArrayOrNull()
            ?.mapNotNull { (it as? JsonObject)?.let(::mapPlaylist) }.orEmpty()

        AddonSearchResponse(tracks, albums, artists, playlists)
    }

    override suspend fun findByIsrc(isrc: String): AddonTrack? = withContext(Dispatchers.IO) {
        val norm = TrackMatcher.normalizeIsrc(isrc) ?: return@withContext null
        if (!isConfigured()) return@withContext null

        val root = qobuzGet("/track/search", mapOf("query" to norm, "limit" to "25"))
            ?: qobuzGet("/track/search", mapOf("q" to norm, "limit" to "25"))
            ?: return@withContext null
        val items = (root["tracks"] as? JsonObject)?.get("items")?.jsonArrayOrNull()
            ?: (root["tracks"] as? JsonArray)
            ?: return@withContext null

        items.mapNotNull { (it as? JsonObject)?.let(::mapTrack) }
            .filter { TrackMatcher.normalizeIsrc(it.isrc) == norm }
            .maxByOrNull { TrackMatcher.qualityRank(it) }
    }

    override suspend fun stream(rawId: String, opts: StreamOptions): AddonStream? = withContext(Dispatchers.IO) {
        val cfg = configProvider()
        if (!isConfigured() || cfg.qobuzSecret.isBlank()) {
            Log.w(
                TAG,
                "Qobuz stream skipped for $rawId: missing credentials " +
                    "(appIdBlank=${cfg.qobuzAppId.isBlank()}, tokenBlank=${cfg.qobuzUserToken.isBlank()}, secretBlank=${cfg.qobuzSecret.isBlank()})"
            )
            return@withContext null
        }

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
        val tracks = (obj["tracks"] as? JsonObject)?.get("items")?.jsonArrayOrNull()
            ?.mapNotNull { (it as? JsonObject)?.let(::mapTrack) }.orEmpty()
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
        val albums = (obj["albums"] as? JsonObject)?.get("items")?.jsonArrayOrNull()
            ?.mapNotNull { (it as? JsonObject)?.let(::mapAlbum) }.orEmpty()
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
        val tracks = (obj["tracks"] as? JsonObject)?.get("items")?.jsonArrayOrNull()
            ?.mapNotNull { (it as? JsonObject)?.let(::mapTrack) }.orEmpty()
        buildJsonObject {
            put("id", "qobuz:pl:$cleanId")
            put("title", obj["name"]?.jsonPrimitive?.contentOrNull ?: "Untitled Playlist")
            put("tracks", ProtocolJson.encodeToJsonElement(tracks))
        }
    }

    private fun qobuzGet(path: String, params: Map<String, String>): JsonObject? {
        val cfg = configProvider()
        val appId = cfg.qobuzAppId.trim()
        val userToken = cfg.qobuzUserToken.trim()
        if (appId.isBlank() || userToken.isBlank()) {
            Log.w(
                TAG,
                "Qobuz $path aborted: missing credentials (appIdBlank=${appId.isBlank()}, tokenBlank=${userToken.isBlank()})"
            )
            return null
        }

        val urlBuilder = "$API_BASE$path".toHttpUrl().newBuilder()
            .addQueryParameter("app_id", appId)
            .addQueryParameter("user_auth_token", userToken)
        params.forEach { (k, v) -> urlBuilder.addQueryParameter(k, v) }

        val req = Request.Builder()
            .url(urlBuilder.build())
            .header("User-Agent", DESKTOP_UA)
            .header("X-App-Id", appId)
            .header("X-User-Auth-Token", userToken)
            .get()
            .build()

        return runCatching {
            http.newCall(req).execute().use { resp ->
                val rawBody = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val msg = runCatching {
                        ProtocolJson.parseToJsonElement(rawBody).jsonObject["message"]?.jsonPrimitive?.contentOrNull
                    }.getOrNull()
                    Log.w(
                        TAG,
                        "Qobuz $path failed: HTTP ${resp.code}${msg?.let { " ($it)" }.orEmpty()} " +
                            "[appId=$appId, tokenLen=${userToken.length}]"
                    )
                    return@use null
                }
                ProtocolJson.parseToJsonElement(rawBody).jsonObject
            }
        }.onFailure { err ->
            Log.w(TAG, "Qobuz $path error: ${err.message}")
        }.getOrNull()
    }

    private fun JsonElement?.jsonArrayOrNull(): JsonArray? = this as? JsonArray

    private fun inspectFlacHeader(url: String): Pair<Int?, Int?> {
        return runCatching {
            val req = Request.Builder()
                .url(url)
                .header("Range", "bytes=0-65535")
                .header("User-Agent", DESKTOP_UA)
                .build()
            probeHttp.newCall(req).execute().use { resp ->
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
            sampleRate = sampleRate,
            version = obj["version"]?.jsonPrimitive?.contentOrNull,
            subtitle = obj["subtitle"]?.jsonPrimitive?.contentOrNull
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
        private const val TAG = "QobuzSource"
        private const val API_BASE = "https://www.qobuz.com/api.json/0.2"
        private const val WEB_LOGIN_URL = "https://play.qobuz.com/login"
        private const val TEST_TRACK_ID = "5966783"
        const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

        private val BUNDLE_PATH_REGEX = Regex("""<script[^>]+src="(/resources/\d+\.\d+\.\d+-[a-z0-9]+/bundle\.js)"""")
        private val BUNDLE_PATH_FALLBACK_REGEX = Regex("""(/resources/[^"']+bundle\.js)""")
        private val APP_ID_REGEX = Regex("""production:\{api:\{appId:"(\d{9})"""")
        private val SEED_REGEX = Regex("""[a-z]\.initialSeed\("([\w=]+)",window\.utimezone\.([a-z]+)\)""")

        private val WATERFALLS = mapOf(
            "max" to listOf(27, 7, 6, 5),
            "hires" to listOf(27, 7, 6, 5),
            "lossless" to listOf(6, 7, 27, 5),
            "high" to listOf(5, 6, 7, 27),
            "low" to listOf(5, 6, 7, 27)
        )
    }
}
