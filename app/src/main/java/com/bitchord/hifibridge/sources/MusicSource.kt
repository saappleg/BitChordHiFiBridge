package com.bitchord.hifibridge.sources

import com.bitchord.hifibridge.model.AddonSearchResponse
import com.bitchord.hifibridge.model.AddonStream
import com.bitchord.hifibridge.model.AddonTrack
import com.bitchord.hifibridge.model.StreamOptions
import kotlinx.serialization.json.JsonElement

interface MusicSource {
    val id: String
    val name: String
    fun isConfigured(): Boolean
    suspend fun search(query: String, limit: Int = 25): AddonSearchResponse
    suspend fun findByIsrc(isrc: String): AddonTrack?
    suspend fun stream(rawId: String, opts: StreamOptions): AddonStream?
    suspend fun album(rawId: String): JsonElement? = null
    suspend fun artist(rawId: String): JsonElement? = null
    suspend fun playlist(rawId: String): JsonElement? = null
}
