package com.bitchord.hifibridge.server

import com.bitchord.hifibridge.config.AppConfig
import com.bitchord.hifibridge.matcher.TrackMatcher
import com.bitchord.hifibridge.model.*
import com.bitchord.hifibridge.sources.MusicSource
import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.*
import io.ktor.server.application.*
import io.ktor.server.cio.*
import io.ktor.server.engine.*
import io.ktor.server.plugins.contentnegotiation.*
import io.ktor.server.plugins.cors.routing.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.*

class LocalAddonServer(
    private val configProvider: () -> AppConfig,
    private val sources: List<MusicSource>,
    private val iconBytesProvider: () -> ByteArray?,
    private val onRequestLogged: (RequestLogEntry) -> Unit
) {
    private var engine: EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>? = null

    fun start() {
        if (engine != null) return
        val cfg = configProvider()
        engine = embeddedServer(CIO, host = cfg.bindHost, port = cfg.port) {
            install(ContentNegotiation) {
                json(ProtocolJson)
            }
            install(CORS) {
                anyHost()
                allowHeader(HttpHeaders.ContentType)
                allowHeader(HttpHeaders.Range)
                allowHeader("x-bitchord-token")
                allowHeader("x-bitchord-proof")
            }

            routing {
                get("/health") {
                    handleLogged(call) {
                        val active = activeSources(null)
                        call.respond(
                            buildJsonObject {
                                put("status", "ok")
                                putJsonArray("sources") {
                                    active.forEach { src ->
                                        addJsonObject {
                                            put("id", src.id)
                                            put("name", src.name)
                                            put("configured", src.isConfigured())
                                        }
                                    }
                                }
                            }
                        )
                        HttpStatusCode.OK
                    }
                }

                get("/icon.png") {
                    val bytes = iconBytesProvider()
                    if (bytes != null) {
                        call.response.header(HttpHeaders.CacheControl, "public, max-age=86400")
                        call.respondBytes(bytes, ContentType.Image.PNG)
                    } else {
                        call.respond(HttpStatusCode.NotFound)
                    }
                }

                // Catch-all BitChord addon routes:
                // /{mode}/{endpoint...} or /{source}/{mode}/{endpoint...}
                get("/{tail...}") {
                    handleLogged(call) {
                        val segments = call.parameters.getAll("tail").orEmpty().filter { it.isNotBlank() }
                        val c = configProvider()
                        val parsed = parsePath(segments, c)
                        val origin = c.origin()

                        when (parsed.head) {
                            null -> {
                                call.respond(
                                    buildJsonObject {
                                        put("name", "BitChord Hi-Fi Bridge")
                                        put("unifiedInstallUrl", c.unifiedInstallUrl(parsed.mode))
                                        put("qobuzInstallUrl", c.scopedInstallUrl("qobuz", parsed.mode))
                                        put("monochromeInstallUrl", c.scopedInstallUrl("monochrome", parsed.mode))
                                        put("healthUrl", "$origin/health")
                                    }
                                )
                                HttpStatusCode.OK
                            }

                            "manifest.json" -> {
                                call.response.header(HttpHeaders.CacheControl, "private, max-age=300")
                                call.respond(ManifestBuilder.build(c, parsed.mode, origin, parsed.scope))
                                HttpStatusCode.OK
                            }

                            "search" -> {
                                val q = call.request.queryParameters["q"]
                                    ?: call.request.queryParameters["query"]
                                    ?: parsed.rest.firstOrNull().orEmpty()
                                if (q.isBlank()) {
                                    call.respond(AddonSearchResponse())
                                    return@handleLogged HttpStatusCode.OK
                                }
                                val active = activeSources(parsed.scope)
                                val responses = coroutineScope {
                                    active.map { src -> async { runCatching { src.search(q, 25) }.getOrNull() } }
                                        .awaitAll()
                                        .filterNotNull()
                                }
                                val merged = TrackMatcher.mergeSearchResults(responses, q, parsed.mode)
                                call.response.header(HttpHeaders.CacheControl, "private, max-age=60")
                                call.respond(merged)
                                HttpStatusCode.OK
                            }

                            "stream" -> {
                                val namespacedId = parsed.rest.joinToString("/")
                                val parts = namespacedId.split(":", limit = 2)
                                if (parts.size != 2) {
                                    call.respond(HttpStatusCode.NotFound, errorJson("Invalid track id", "NOT_FOUND"))
                                    return@handleLogged HttpStatusCode.NotFound
                                }
                                val opts = StreamOptions(
                                    quality = call.request.queryParameters["quality"] ?: "max",
                                    title = call.request.queryParameters["title"],
                                    artist = call.request.queryParameters["artist"],
                                    isrc = call.request.queryParameters["isrc"]
                                )
                                val primary = sources.find { it.id == parts[0] }
                                var resolved = primary?.let { runCatching { it.stream(parts[1], opts) }.getOrNull() }

                                // Cross-source fallback if primary failed and we have ISRC or title/artist
                                if (resolved == null && parsed.scope == null) {
                                    val fallbackSources = activeSources(null).filter { it.id != parts[0] }
                                    for (alt in fallbackSources) {
                                        val match = opts.isrc?.let { alt.findByIsrc(it) }
                                            ?: if (!opts.title.isNullOrBlank()) {
                                                val sr = alt.search("${opts.artist.orEmpty()} ${opts.title}".trim(), 10)
                                                TrackMatcher.pickBestMatch(opts.title, opts.artist.orEmpty(), sr.tracks, desiredIsrc = opts.isrc)
                                            } else null
                                        val altRawId = match?.sourceId ?: match?.id?.substringAfter(":")
                                        if (altRawId != null) {
                                            val altStream = runCatching { alt.stream(altRawId, opts) }.getOrNull()
                                            if (altStream != null) {
                                                resolved = altStream.copy(fallback = true, fallbackFrom = parts[0])
                                                break
                                            }
                                        }
                                    }
                                }

                                if (resolved == null) {
                                    call.respond(HttpStatusCode.NotFound, errorJson("Stream unavailable", "NOT_FOUND"))
                                    HttpStatusCode.NotFound
                                } else {
                                    call.response.header(HttpHeaders.CacheControl, "private, max-age=60")
                                    call.respond(resolved)
                                    HttpStatusCode.OK
                                }
                            }

                            "resolve-isrc" -> {
                                val isrc = TrackMatcher.normalizeIsrc(call.request.queryParameters["isrc"])
                                val match = if (isrc != null) findBestByIsrc(isrc, parsed.scope) else null
                                if (match != null) {
                                    call.response.header(HttpHeaders.CacheControl, "private, max-age=300")
                                    call.respond(buildJsonObject { put("trackId", match.id) })
                                    HttpStatusCode.OK
                                } else {
                                    call.respond(HttpStatusCode.NotFound, buildJsonObject { put("trackId", JsonNull) })
                                    HttpStatusCode.NotFound
                                }
                            }

                            "resolve" -> {
                                val isrc = TrackMatcher.normalizeIsrc(call.request.queryParameters["isrc"])
                                val title = call.request.queryParameters["title"]?.trim().orEmpty()
                                val artist = call.request.queryParameters["artist"]?.trim().orEmpty()
                                val durationSec = call.request.queryParameters["durationMs"]?.toLongOrNull()?.let { it / 1000.0 }

                                var match: AddonTrack? = isrc?.let { findBestByIsrc(it, parsed.scope) }
                                if (match == null && title.isNotBlank()) {
                                    val active = activeSources(parsed.scope)
                                    val cands = coroutineScope {
                                        active.map { async { runCatching { it.search("$artist $title".trim(), 10).tracks }.getOrDefault(emptyList()) } }
                                            .awaitAll()
                                            .flatten()
                                    }
                                    match = TrackMatcher.pickBestMatch(title, artist, cands, durationSec, isrc)
                                }

                                if (match != null) {
                                    call.response.header(HttpHeaders.CacheControl, "private, max-age=60")
                                    call.respond(
                                        buildJsonObject {
                                            putJsonObject("item") {
                                                put("id", match.id)
                                                put("type", "track")
                                                put("title", match.title)
                                                put("artist", match.artist.orEmpty())
                                                (match.isrc ?: isrc)?.let { put("isrc", it) }
                                            }
                                        }
                                    )
                                } else {
                                    call.respond(buildJsonObject { put("item", JsonNull) })
                                }
                                HttpStatusCode.OK
                            }

                            "album", "artist", "playlist" -> {
                                val namespacedId = parsed.rest.joinToString("/")
                                val parts = namespacedId.split(":", limit = 2)
                                val src = if (parts.size == 2) sources.find { it.id == parts[0] } else null
                                val detail = when (parsed.head) {
                                    "album" -> src?.album(parts[1])
                                    "artist" -> src?.artist(parts[1])
                                    else -> src?.playlist(parts[1])
                                }
                                if (detail != null) {
                                    call.response.header(HttpHeaders.CacheControl, "private, max-age=300")
                                    call.respond(detail)
                                    HttpStatusCode.OK
                                } else {
                                    call.respond(HttpStatusCode.NotFound, errorJson("Not found", "NOT_FOUND"))
                                    HttpStatusCode.NotFound
                                }
                            }

                            else -> {
                                call.respond(HttpStatusCode.NotFound, errorJson("Not found", "NOT_FOUND"))
                                HttpStatusCode.NotFound
                            }
                        }
                    }
                }
            }
        }.start(wait = false)
    }

    fun stop() {
        engine?.stop(400, 1200)
        engine = null
    }

    private suspend fun findBestByIsrc(isrc: String, scope: String?): AddonTrack? = coroutineScope {
        activeSources(scope)
            .map { src -> async { runCatching { src.findByIsrc(isrc) }.getOrNull() } }
            .awaitAll()
            .filterNotNull()
            .maxByOrNull { TrackMatcher.qualityRank(it) }
    }

    private fun activeSources(scope: String?): List<MusicSource> {
        val enabled = configProvider().enabledSources
        return sources.filter { src ->
            src.isConfigured() &&
                (scope == null || src.id == scope) &&
                (enabled.contains(src.id) || scope == src.id)
        }
    }

    private suspend fun handleLogged(call: ApplicationCall, block: suspend () -> HttpStatusCode) {
        val t0 = System.currentTimeMillis()
        val status = runCatching { block() }.getOrElse {
            call.respond(HttpStatusCode.BadGateway, errorJson(it.message ?: "Upstream error", "UPSTREAM_FAILED"))
            HttpStatusCode.BadGateway
        }
        onRequestLogged(
            RequestLogEntry(
                timestampMs = System.currentTimeMillis(),
                method = call.request.httpMethod.value,
                path = call.request.uri,
                status = status.value,
                durationMs = System.currentTimeMillis() - t0
            )
        )
    }

    private data class ParsedPath(
        val mode: String,
        val scope: String?,
        val head: String?,
        val rest: List<String>
    )

    private fun parsePath(segments: List<String>, cfg: AppConfig): ParsedPath {
        val knownSources = setOf("qobuz", "monochrome")
        val modes = setOf("quality", "speed", "auto")
        var mode = cfg.defaultMode
        var scope: String? = null
        var idx = 0

        if (segments.size >= 2 && segments[0] in knownSources && segments[1] in modes) {
            scope = segments[0]
            mode = segments[1]
            idx = 2
        } else if (segments.isNotEmpty() && segments[0] in modes) {
            mode = segments[0]
            idx = 1
        }
        val tail = segments.drop(idx)
        return ParsedPath(mode, scope, tail.firstOrNull(), tail.drop(1))
    }

    private fun errorJson(message: String, code: String): JsonObject = buildJsonObject {
        put("error", message)
        put("code", code)
    }
}
