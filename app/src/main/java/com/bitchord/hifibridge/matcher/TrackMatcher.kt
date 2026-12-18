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
    private val versionQualifiers = listOf(
        "instrumental",
        "acoustic",
        "karaoke",
        "live",
        "remix",
        "sped up",
        "speed up",
        "slowed",
        "reverb",
        "nightcore",
        "demo",
        "cover",
        "tribute",
        "piano version",
        "orchestral",
        "unplugged",
        "stripped",
        "acapella",
        "a cappella",
        "lo-fi",
        "lofi",
        "8d",
        "edit",
        "vip"
    ).map(::normalizeQualifierPhrase).distinct().sortedByDescending { it.length }

    private const val MIN_TEXT_SCORE = 0.62
    private const val STRONG_TEXT_FALLBACK_SCORE = 0.70

    private data class CandidateMatch(
        val track: AddonTrack,
        val score: Double,
        val textScore: Double,
        val durationGapSec: Double?,
        val matchesRequestedVersion: Boolean,
        val isrcMatch: Boolean
    )

    fun normalizeIsrc(raw: String?): String? {
        val cleaned = raw?.replace("-", "")?.replace(" ", "")?.trim()?.uppercase()
        return if (cleaned != null && cleaned.length == 12 && cleaned.all { it.isLetterOrDigit() }) cleaned else null
    }

    fun normalizeText(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return normalizePlainText(raw.replace(stripBracketed, "").replace(stripFeatTail, ""))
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
        val normalizedDesiredIsrc = normalizeIsrc(desiredIsrc)
        val normalizedCandidateIsrc = normalizeIsrc(cand.isrc)
        if (normalizedDesiredIsrc != null && normalizedDesiredIsrc == normalizedCandidateIsrc) {
            return 1.0
        }

        val textScore = textAccuracyScore(desiredTitle, desiredArtist, cand)
        val durationSimilarity = durationGap(desiredDurationSec, cand.duration)
            ?.let { (1.0 - it / 30.0).coerceIn(0.0, 1.0) }
            ?: 0.5
        val requestedQualifiers = qualifiersIn(listOf(desiredTitle, desiredArtist).joinToString(" "))
        val candidateQualifiers = qualifiersInTrack(cand)
        val qualifierAdjustment = qualifierAdjustment(requestedQualifiers, candidateQualifiers)
        val durationPenalty = durationPenalty(durationGap(desiredDurationSec, cand.duration))
        return (textScore + (durationSimilarity * 0.10) + qualifierAdjustment - durationPenalty)
            .coerceIn(0.0, 1.0)
    }

    fun pickBestMatch(
        desiredTitle: String,
        desiredArtist: String,
        candidates: List<AddonTrack>,
        desiredDurationSec: Double? = null,
        desiredIsrc: String? = null
    ): AddonTrack? {
        if (candidates.isEmpty()) return null

        val normalizedDesiredIsrc = normalizeIsrc(desiredIsrc)
        val requestedQualifiers = qualifiersIn(listOf(desiredTitle, desiredArtist).joinToString(" "))
        val scored = candidates.map { track ->
            val trackQualifiers = qualifiersInTrack(track)
            val isrcMatch = normalizedDesiredIsrc != null &&
                normalizeIsrc(track.isrc) == normalizedDesiredIsrc
            CandidateMatch(
                track = track,
                score = scoreCandidate(desiredTitle, desiredArtist, track, desiredDurationSec, desiredIsrc),
                textScore = textAccuracyScore(desiredTitle, desiredArtist, track),
                durationGapSec = durationGap(desiredDurationSec, track.duration),
                matchesRequestedVersion = trackQualifiers == requestedQualifiers,
                isrcMatch = isrcMatch
            )
        }

        // An exact normalized ISRC is authoritative. Quality only distinguishes candidates
        // that already match that same recording identifier.
        val exactIsrcMatches = scored.filter { it.isrcMatch }
        if (exactIsrcMatches.isNotEmpty()) {
            return bestByAccuracyThenQuality(exactIsrcMatches)?.track
        }

        val plausible = scored.filter { it.textScore >= MIN_TEXT_SCORE }
        if (plausible.isEmpty()) return null

        // A clean or explicitly requested version wins whenever one is a plausible match.
        val matchingVersion = plausible.filter { it.matchesRequestedVersion }
        val versionPool = if (matchingVersion.isNotEmpty()) matchingVersion else plausible

        // Ignore duration outliers above 30 seconds when a plausible closer candidate exists.
        val closerDuration = versionPool.filter { it.durationGapSec == null || it.durationGapSec <= 30.0 }
        val durationPool = if (closerDuration.isNotEmpty()) closerDuration else versionPool

        val confident = durationPool.filter { it.score >= MIN_TEXT_SCORE }
        val selectionPool = if (confident.isNotEmpty()) {
            confident
        } else {
            // Permit a strong title/artist match when no better version or duration candidate
            // exists, while still using the penalties to rank it below clean alternatives.
            durationPool.filter { it.textScore >= STRONG_TEXT_FALLBACK_SCORE }
        }
        return bestByAccuracyThenQuality(selectionPool)?.track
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
            val variantKey = qualifiersInTrack(track).sorted().joinToString(",")
            val key = isrc ?: (
                normalizeComparableTitle(track.title) + "|" +
                    normalizePrimaryArtist(track.artist) + "|" + variantKey
                )
            val existing = deduped[key]
            if (existing == null) {
                deduped[key] = track
            } else {
                val trackAccuracy = searchAccuracy(query, track)
                val existingAccuracy = searchAccuracy(query, existing)
                if (trackAccuracy > existingAccuracy ||
                    (trackAccuracy == existingAccuracy && qualityRank(track) > qualityRank(existing))
                ) {
                    deduped[key] = track
                }
            }
        }

        // Match accuracy is always primary. Quality is consulted only for equally accurate
        // search results, in both speed and quality modes.
        val sortedTracks = deduped.values.sortedWith(
            compareByDescending<AddonTrack> { searchAccuracy(query, it) }
                .thenByDescending { qualityRank(it) }
        )

        return AddonSearchResponse(
            tracks = sortedTracks,
            albums = responses.flatMap { it.albums }.distinctBy { normalizeText(it.artist + "|" + it.title) },
            artists = responses.flatMap { it.artists }.distinctBy { normalizeText(it.name) },
            playlists = responses.flatMap { it.playlists }.distinctBy { it.id }
        )
    }

    private fun textAccuracyScore(
        desiredTitle: String,
        desiredArtist: String,
        candidate: AddonTrack
    ): Double {
        val titleSimilarity = tokenJaccard(
            normalizeComparableTitle(desiredTitle),
            normalizeComparableTitle(candidate.title)
        )
        val desiredPrimaryArtist = normalizePrimaryArtist(desiredArtist)
        val candidatePrimaryArtist = normalizePrimaryArtist(candidate.artist)
        val artistSimilarity = when {
            desiredPrimaryArtist.isEmpty() -> 0.5
            candidatePrimaryArtist.isEmpty() -> 0.0
            else -> tokenJaccard(desiredPrimaryArtist, candidatePrimaryArtist)
        }
        return (titleSimilarity * 0.55) + (artistSimilarity * 0.35)
    }

    private fun durationGap(desiredDurationSec: Double?, candidateDurationSec: Double?): Double? {
        if (desiredDurationSec == null || desiredDurationSec <= 0.0 ||
            candidateDurationSec == null || candidateDurationSec <= 0.0
        ) {
            return null
        }
        return abs(desiredDurationSec - candidateDurationSec)
    }

    private fun durationPenalty(gap: Double?): Double {
        if (gap == null || gap <= 5.0) return 0.0
        return when {
            gap <= 8.0 -> 0.15 * ((gap - 5.0) / 3.0)
            gap <= 30.0 -> 0.15 + (0.45 * ((gap - 8.0) / 22.0))
            else -> (0.60 + ((gap - 30.0) * 0.01)).coerceAtMost(0.90)
        }
    }

    private fun searchAccuracy(query: String, candidate: AddonTrack): Double {
        val queryQualifiers = qualifiersIn(query)
        val candidateQualifiers = qualifiersInTrack(candidate)
        val queryText = normalizeComparableTitle(query)
        val candidateText = listOf(
            normalizePrimaryArtist(candidate.artist),
            normalizeComparableTitle(candidate.title)
        ).filter { it.isNotEmpty() }.joinToString(" ")
        val relevance = tokenJaccard(queryText, candidateText)
        return (relevance + qualifierAdjustment(queryQualifiers, candidateQualifiers)).coerceIn(0.0, 1.0)
    }

    private fun qualifierAdjustment(requested: Set<String>, candidate: Set<String>): Double {
        val matched = requested.intersect(candidate).size
        val unrequested = candidate.minus(requested).size
        val missing = requested.minus(candidate).size
        return ((matched * 0.08) - (unrequested * 0.45) - (missing * 0.30)).coerceAtLeast(-0.80)
    }

    private fun qualifiersInTrack(track: AddonTrack): Set<String> =
        qualifiersIn(listOfNotNull(track.title, track.version, track.subtitle, track.album).joinToString(" "))

    private fun qualifiersIn(raw: String): Set<String> {
        val padded = " " + normalizeQualifierText(raw) + " "
        return versionQualifiers.filterTo(linkedSetOf()) { padded.contains(" " + it + " ") }
    }

    private fun normalizeComparableTitle(raw: String?): String {
        var normalized = normalizeText(raw)
        for (qualifier in versionQualifiers) {
            val qualifierRegex = Regex(
                "(?<![\\p{L}\\p{N}])" + Regex.escape(qualifier) + "(?![\\p{L}\\p{N}])"
            )
            normalized = normalized.replace(qualifierRegex, " ")
        }
        return multiSpace.replace(normalized, " ").trim()
    }

    private fun normalizePrimaryArtist(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val primaryArtist = raw.substringBefore(",").replace(stripFeatTail, "")
        return normalizeText(primaryArtist)
    }

    private fun normalizeQualifierPhrase(raw: String): String = normalizeQualifierText(raw)

    private fun normalizeQualifierText(raw: String?): String = normalizePlainText(raw)

    private fun normalizePlainText(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val nfkc = Normalizer.normalize(raw, Normalizer.Form.NFKC)
        return nfkc
            .lowercase()
            .replace(nonAlnum, " ")
            .replace(multiSpace, " ")
            .trim()
    }

    private fun bestByAccuracyThenQuality(candidates: List<CandidateMatch>): CandidateMatch? =
        candidates.maxWithOrNull(
            compareBy<CandidateMatch> { it.score }
                .thenBy { qualityRank(it.track) }
        )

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
