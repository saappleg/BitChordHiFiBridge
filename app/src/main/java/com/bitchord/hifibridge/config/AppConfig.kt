package com.bitchord.hifibridge.config

import kotlinx.serialization.Serializable

@Serializable
data class AppConfig(
    val port: Int = 8765,
    val bindHost: String = "127.0.0.1",
    val defaultMode: String = "quality",
    val autoStartOnBoot: Boolean = false,
    val enabledSources: List<String> = listOf("qobuz", "monochrome"),
    val allowDownloads: Int = 1,
    val checkValidLossless: Int = 0,
    // Qobuz credentials (secrets stored encrypted via AndroidKeyStore)
    val qobuzEmail: String = "",
    val qobuzAppId: String = "",
    val qobuzUserToken: String = "",
    val qobuzSecret: String = "",
    // Monochrome / Hi-Fi API failover endpoints & session token
    val monochromeEndpoints: List<String> = listOf(
        "https://apiv2.monochrome.st/default"
    ),
    val monochromeSessionToken: String = ""
) {
    fun displayHost(): String = if (bindHost == "0.0.0.0") "127.0.0.1" else bindHost

    fun origin(): String = "http://${displayHost()}:$port"

    fun unifiedInstallUrl(mode: String = defaultMode): String =
        "${origin()}/${mode.lowercase()}/manifest.json"

    fun scopedInstallUrl(source: String, mode: String = defaultMode): String =
        "${origin()}/${source.lowercase()}/${mode.lowercase()}/manifest.json"
}
