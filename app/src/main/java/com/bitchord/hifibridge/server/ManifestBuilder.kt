package com.bitchord.hifibridge.server

import com.bitchord.hifibridge.config.AppConfig
import kotlinx.serialization.json.*

object ManifestBuilder {

    private val QUALITY_OPTIONS = listOf(
        "max" to "Max (best available)",
        "hires" to "Hi-Res (up to 24-bit / 192 kHz FLAC)",
        "lossless" to "CD (16-bit / 44.1 kHz FLAC)",
        "high" to "High (AAC/MP3 320 kbps)",
        "low" to "Low (AAC 96 kbps)"
    )

    fun build(config: AppConfig, mode: String, origin: String, scope: String? = null): JsonObject {
        val m = mode.lowercase()
        val scoped = scope?.lowercase()?.takeIf { it in setOf("qobuz", "monochrome") }
        val name = when (scoped) {
            "qobuz" -> "Hi-Fi Bridge · QOBUZ"
            "monochrome" -> "Hi-Fi Bridge · MONOCHROME"
            else -> "Hi-Fi Bridge · QOBUZ + MONOCHROME"
        }
        val id = if (scoped != null) {
            "dev.musiclinker.$scoped.$m"
        } else {
            "dev.musiclinker.unified.$m"
        }
        val description = when (scoped) {
            "qobuz" -> "Qobuz Hi-Res FLAC (24-bit/192 kHz) hosted on-device. Mode: $m."
            "monochrome" -> "Monochrome / Hi-Fi API with automatic failover hosted on-device. Mode: $m."
            else -> "Qobuz + Monochrome on-device bridge with ISRC matching and highest-quality selection. Mode: $m."
        }

        val qualitySetting = buildJsonObject {
            put("key", "quality")
            put("type", "select")
            put("label", "Audio quality")
            put("default", "max")
            putJsonArray("options") {
                QUALITY_OPTIONS.forEach { (v, lbl) ->
                    addJsonObject {
                        put("value", v)
                        put("label", lbl)
                    }
                }
            }
        }

        val atmosSetting = buildJsonObject {
            put("key", "atmos_codec")
            put("type", "select")
            put("label", "Dolby Atmos")
            put("default", "off")
            putJsonArray("options") {
                addJsonObject {
                    put("value", "off")
                    put("label", "Off (stereo)")
                }
            }
        }

        return buildJsonObject {
            put("id", id)
            put("name", name)
            put("version", "1.0.0")
            put("description", description)
            put("icon", "$origin/icon.png")
            putJsonArray("resources") {
                listOf("search", "stream", "catalog", "isrc", "resolve", "settings").forEach { add(it) }
            }
            putJsonArray("types") {
                listOf("track", "album", "artist", "playlist").forEach { add(it) }
            }
            put("contentType", "music")
            putJsonArray("settings") {
                add(qualitySetting)
                add(atmosSetting)
            }
            put("checkValidLossless", config.checkValidLossless)
            put("allowDownloads", config.allowDownloads)
        }
    }
}
