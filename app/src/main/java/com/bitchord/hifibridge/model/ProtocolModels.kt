package com.bitchord.hifibridge.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

val ProtocolJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
}

@Serializable
data class AddonTrack(
    val id: String,
    val title: String,
    val artist: String? = null,
    val album: String? = null,
    val duration: Double? = null,
    val artworkURL: String? = null,
    val albumArtworkURL: String? = null,
    val format: String? = null,
    val audioQuality: String? = null,
    val isrc: String? = null,
    val provider: String? = null,
    val sourceId: String? = null,
    val albumId: String? = null,
    val streamURL: String? = null,
    val atmos: Boolean? = null,
    val audioMode: String? = null,
    val audioModes: List<String>? = null,
    val trackNumber: Int? = null,
    val year: String? = null,
    val bitDepth: Int? = null,
    val sampleRate: Int? = null,
    val version: String? = null,
    val subtitle: String? = null
)

@Serializable
data class AddonAlbum(
    val id: String,
    val title: String,
    val artist: String? = null,
    val artworkURL: String? = null,
    val trackCount: Int? = null,
    val year: String? = null
)

@Serializable
data class AddonArtist(
    val id: String,
    val name: String,
    val artworkURL: String? = null,
    val genres: List<String>? = null
)

@Serializable
data class AddonPlaylist(
    val id: String,
    val title: String,
    val creator: String? = null,
    val description: String? = null,
    val artworkURL: String? = null,
    val trackCount: Int? = null
)

@Serializable
data class AddonSearchResponse(
    val tracks: List<AddonTrack> = emptyList(),
    val albums: List<AddonAlbum> = emptyList(),
    val artists: List<AddonArtist> = emptyList(),
    val playlists: List<AddonPlaylist> = emptyList()
)

@Serializable
data class AddonStream(
    val url: String,
    val format: String? = null,
    val quality: String? = null,
    val streamQuality: String? = null,
    val codec: String? = null,
    val container: String? = null,
    val manifest: String? = null,
    val encrypted: Boolean? = null,
    val sampleRate: Int? = null,
    val bitDepth: Int? = null,
    val bitrate: Int? = null,
    val audioMode: String? = null,
    val atmos: Boolean? = null,
    val atmosCodec: String? = null,
    val expiresAt: Long? = null,
    val provider: String? = null,
    val audioQuality: String? = null,
    val fallback: Boolean? = null,
    val fallbackFrom: String? = null,
    val error: String? = null
)

@Serializable
data class RequestLogEntry(
    val timestampMs: Long,
    val method: String,
    val path: String,
    val status: Int,
    val durationMs: Long
)

@Serializable
data class SelfTestStep(
    val label: String,
    val ok: Boolean,
    val detail: String
)

data class StreamOptions(
    val quality: String = "max",
    val title: String? = null,
    val artist: String? = null,
    val isrc: String? = null
)
