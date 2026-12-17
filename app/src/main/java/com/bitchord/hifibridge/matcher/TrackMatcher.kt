package com.bitchord.hifibridge.matcher

import com.bitchord.hifibridge.model.AddonSearchResponse
import com.bitchord.hifibridge.model.AddonTrack
import java.text.Normalizer
import kotlin.math.abs

object TrackMatcher {

    private val stripBracketed = Regex(
        """\s*[\(\[](feat\.?|ft\.?|featuring|remaster(ed)?|deluxe|explicit|clean|bonus|radio edit|album version).*?[\)\]]""",
        RegexOption.IGNORE_CASE
    )
    private val stripFeatTail = Regex("""\s+(feat\.?|ft\.?|featuring)\s+.*$""", RegexOption.IGNORE_CASE)
    private val nonAlnum = Regex("""[^\p{L}\p{N}\s]+""")
    private val multiSpace = Regex("""\s+""")

    fun normalizeIsrc(raw: String?): String? {
        val cleaned = raw?.replace("-", "")?.replace(" ", "")?.trim()?.uppercase()
        return if (cleaned != null && cleaned.length == 12 && cleaned.all { it.isLetterOrDigit() }) cleaned else null
    }

    fun normalizeText(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val nfkc = Normalizer.normalize(raw, Normalizer.Form.NFKC)
        return nfkc
            .replace(stripBracketed, "")
            .replace(stripFeatTail, "")
            .lowercase()
            .replace(nonAlnum, " ")
            .replace(multiSpace, " ")
            .trim()
    }

    fun qualityRank(track: AddonTrack): Int {
        val q = track.audioQuality.orEmpty().uppercase()
        val sr = track.sampleRate ?: 0
        val bd = track.bitDepth ?: 0
        return when {
            q.contains("HI_RES") && (sr >= 176400 || bd >= 24) -> 500 + (sr / 1000)
            q.contains("HI_RES") -> 400 + (sr / 1000)
            q.contains("LOSSLESS") || track.format.equals("flac", ignoreCase = true) -> 300
            q.contains("HIGH") -> 200
            else -> 100
        }
    }

    fun normalizeQualityTier(hint: String?): String {
        val h = hint?.trim()?.lowercase().orEmpty()
        return when {
            h.isEmpty() || h in setOf("max", "best", "maximum") -> "max"
            h.contains("hires") || h.contains("hi-res") || h.contains("hi_res") || h == "27" -> "hires"
            h.contains("lossless") || h in setOf("cd", "flac", "6") -> "lossless"
            h.contains("low") || h.contains("96") || h.contains("128") || h == "min" -> "low"
            h.contains("high") || h.contains("320") || h == "fast" || h == "aac" || h == "5" -> "high"
            else -> "max"
        }
    }

    fun scoreCandidate(
        desiredTitle: String,
        desiredArtist: String,
        cand: AddonTrack,
        desiredDurationSec: Double? = null,
        desiredIsrc: String? = null
    ): Double {
        val normDesiredIsrc = normalizeIsrc(desiredIsrc)
        val normCandIsrc = normalizeIsrc(cand.isrc)
        if (normDesiredIsrc != null && normDesiredIsrc == normCandIsrc) {
            return 1.0
        }

        if (desiredDurationSec != null && desiredDurationSec > 0 && cand.duration != null && cand.duration > 0) {
            if (abs(desiredDurationSec - cand.duration) > 5.0) {
                return 0.0
            }
        }

        val tA = normalizeText(desiredTitle)
        val tB = normalizeText(cand.title)
        val aA = normalizeText(desiredArtist)
        val aB = normalizeText(cand.artist)

        val titleSim = tokenJaccard(tA, tB)
        val artistSim = if (aA.isEmpty()) 0.5 else tokenJaccard(aA, aB)
        val durationSim = if (desiredDurationSec != null && cand.duration != null && cand.duration > 0) {
            (1.0 - (abs(desiredDurationSec - cand.duration) / 5.0)).coerceIn(0.0, 1.0)
        } else 0.5

        return (titleSim * 0.50) + (artistSim * 0.40) + (durationSim * 0.10)
    }

    fun pickBestMatch(
        desiredTitle: String,
        desiredArtist: String,
        candidates: List<AddonTrack>,
        desiredDurationSec: Double? = null,
        desiredIsrc: String? = null
    ): AddonTrack? {
        return candidates
            .map { it to scoreCandidate(desiredTitle, desiredArtist, it, desiredDurationSec, desiredIsrc) }
            .filter { it.second >= 0.62 }
            .sortedWith(
                compareByDescending<Pair<AddonTrack, Double>> { it.second >= 0.90 }
                    .thenByDescending { qualityRank(it.first) }
                    .thenByDescending { it.second }
            )
            .firstOrNull()
            ?.first
    }

    fun mergeSearchResults(
        responses: List<AddonSearchResponse>,
        query: String,
        mode: String
    ): AddonSearchResponse {
        val allTracks = responses.flatMap { it.tracks }
        val deduped = LinkedHashMap<String, AddonTrack>()

        for (track in allTracks) {
            val isrc = normalizeIsrc(track.isrc)
            val key = isrc ?: "${normalizeText(track.title)}|${normalizeText(track.artist)}"
            val existing = deduped[key]
            if (existing == null) {
                deduped[key] = track
            } else if (qualityRank(track) > qualityRank(existing)) {
                deduped[key] = track
            }
        }

        val normQuery = normalizeText(query)
        val sortedTracks = deduped.values.sortedWith(
            if (mode == "speed") {
                compareByDescending<AddonTrack> { tokenJaccard(normQuery, normalizeText("${it.artist} ${it.title}")) }
                    .thenByDescending { qualityRank(it) }
            } else {
                // Quality mode: strong text relevance tier first, then highest audio fidelity
                compareByDescending<AddonTrack> { tokenJaccard(normQuery, normalizeText("${it.artist} ${it.title}")) >= 0.45 }
                    .thenByDescending { qualityRank(it) }
                    .thenByDescending { tokenJaccard(normQuery, normalizeText("${it.artist} ${it.title}")) }
            }
        )

        return AddonSearchResponse(
            tracks = sortedTracks,
            albums = responses.flatMap { it.albums }.distinctBy { normalizeText("${it.artist}|${it.title}") },
            artists = responses.flatMap { it.artists }.distinctBy { normalizeText(it.name) },
            playlists = responses.flatMap { it.playlists }.distinctBy { it.id }
        )
    }

    private fun tokenJaccard(a: String, b: String): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        if (a == b) return 1.0
        val setA = a.split(" ").filter { it.isNotBlank() }.toSet()
        val setB = b.split(" ").filter { it.isNotBlank() }.toSet()
        if (setA.isEmpty() || setB.isEmpty()) return 0.0
        val inter = setA.intersect(setB).size.toDouble()
        val union = setA.union(setB).size.toDouble()
        return inter / union
    }
}
