package com.bitchord.hifibridge.matcher

import com.bitchord.hifibridge.model.AddonSearchResponse
import com.bitchord.hifibridge.model.AddonTrack
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackMatcherTest {

    @Test
    fun unrequestedInstrumentalAcousticLiveAndRemixVersionsLoseToStudioTrack() {
        val studio = track(
            id = "studio",
            title = "Yellow",
            artist = "Coldplay",
            album = "Parachutes",
            audioQuality = "LOSSLESS"
        )
        val wrongVersions = listOf(
            track("instrumental", "Yellow (Instrumental)", "Coldplay", audioQuality = "HI_RES_LOSSLESS"),
            track("acoustic", "Yellow", "Coldplay", version = "Acoustic", audioQuality = "HI_RES_LOSSLESS"),
            track("live", "Yellow", "Coldplay", subtitle = "Live", audioQuality = "HI_RES_LOSSLESS"),
            track("remix", "Yellow", "Coldplay", album = "Yellow Remix", audioQuality = "HI_RES_LOSSLESS")
        )

        for (wrongVersion in wrongVersions) {
            assertSame(
                "Expected studio version to beat " + wrongVersion.id,
                studio,
                TrackMatcher.pickBestMatch("Yellow", "Coldplay", listOf(wrongVersion, studio))
            )
        }

        val merged = TrackMatcher.mergeSearchResults(
            listOf(AddonSearchResponse(tracks = listOf(wrongVersions.first(), studio))),
            query = "Coldplay Yellow",
            mode = "quality"
        )
        assertSame(studio, merged.tracks.first())
    }

    @Test
    fun explicitLiveRequestSelectsLiveVersion() {
        val studio = track("studio", "Hotel California", "Eagles", audioQuality = "HI_RES_LOSSLESS")
        val live = track("live", "Hotel California - Live", "Eagles", audioQuality = "LOSSLESS")

        val match = TrackMatcher.pickBestMatch(
            desiredTitle = "Hotel California (Live)",
            desiredArtist = "Eagles",
            candidates = listOf(studio, live)
        )

        assertSame(live, match)
    }

    @Test
    fun durationMismatchIsPenalizedAndGapsOverThirtySecondsNeedNoCloserCandidate() {
        val exactDuration = track("exact", "Hysteria", "Muse", duration = 240.0)
        val sixSecondsOff = track("six-off", "Hysteria", "Muse", duration = 246.0)
        val eightSecondsOff = track("eight-off", "Hysteria", "Muse", duration = 248.0)
        val far = track("far", "Hysteria", "Muse", duration = 272.0)

        val exactScore = TrackMatcher.scoreCandidate("Hysteria", "Muse", exactDuration, 240.0)
        val eightSecondScore = TrackMatcher.scoreCandidate("Hysteria", "Muse", eightSecondsOff, 240.0)
        val farScore = TrackMatcher.scoreCandidate("Hysteria", "Muse", far, 240.0)

        assertTrue(exactScore > eightSecondScore)
        assertTrue(eightSecondScore > farScore)
        assertSame(
            exactDuration,
            TrackMatcher.pickBestMatch("Hysteria", "Muse", listOf(far, sixSecondsOff, exactDuration), 240.0)
        )
        assertSame(far, TrackMatcher.pickBestMatch("Hysteria", "Muse", listOf(far), 240.0))
    }

    @Test
    fun exactNormalizedIsrcBeatsHigherQualityWrongVersion() {
        val exactIsrc = track(
            id = "exact-isrc",
            title = "Take On Me",
            artist = "a-ha",
            audioQuality = "LOSSLESS",
            isrc = "USRC17607839"
        )
        val higherQualityWrongVersion = track(
            id = "hi-res-instrumental",
            title = "Take On Me (Instrumental)",
            artist = "a-ha",
            audioQuality = "HI_RES_LOSSLESS"
        )

        assertTrue(TrackMatcher.qualityRank(higherQualityWrongVersion) > TrackMatcher.qualityRank(exactIsrc))
        assertSame(
            exactIsrc,
            TrackMatcher.pickBestMatch(
                desiredTitle = "Take On Me",
                desiredArtist = "a-ha",
                candidates = listOf(higherQualityWrongVersion, exactIsrc),
                desiredIsrc = "us-rc-1760-7839"
            )
        )
    }

    @Test
    fun titlePunctuationFeaturedArtistsAndPrimaryArtistAreNormalized() {
        val candidate = track(
            id = "candidate",
            title = "Don't Stop Me Now, featuring Brian May",
            artist = "Queen, Brian May"
        )

        assertSame(
            candidate,
            TrackMatcher.pickBestMatch(
                desiredTitle = "Don't Stop Me Now (feat. Brian May)",
                desiredArtist = "Queen",
                candidates = listOf(candidate)
            )
        )
    }

    @Test
    fun mismatchQualifierSubstantiallyReducesCandidateScore() {
        val studio = track("studio", "Dreams", "Fleetwood Mac")
        val acoustic = track("acoustic", "Dreams", "Fleetwood Mac", version = "Acoustic")

        val studioScore = TrackMatcher.scoreCandidate("Dreams", "Fleetwood Mac", studio)
        val acousticScore = TrackMatcher.scoreCandidate("Dreams", "Fleetwood Mac", acoustic)

        assertTrue(studioScore - acousticScore >= 0.40)
    }

    private fun track(
        id: String,
        title: String,
        artist: String,
        album: String? = null,
        duration: Double? = null,
        audioQuality: String = "LOSSLESS",
        isrc: String? = null,
        version: String? = null,
        subtitle: String? = null
    ) = AddonTrack(
        id = id,
        title = title,
        artist = artist,
        album = album,
        duration = duration,
        audioQuality = audioQuality,
        isrc = isrc,
        version = version,
        subtitle = subtitle,
        bitDepth = if (audioQuality.contains("HI_RES")) 24 else 16,
        sampleRate = if (audioQuality.contains("HI_RES")) 192000 else 44100
    )
}
