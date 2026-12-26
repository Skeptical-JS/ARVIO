package com.arflix.tv.device

import org.junit.Assert.assertEquals
import org.junit.Test

class StreamDeviceFitTest {
    private fun support(vararg formats: Pair<VideoFormat, Int>, dolbyVision: List<Int> = emptyList(), software: Set<VideoFormat> = emptySet()) =
        MediaSupport(
            video = VideoFormat.entries.map { format ->
                val height = formats.toMap()[format]
                VideoCapability(
                    format,
                    when { height == null -> DecodeSupport.NONE; format in software -> DecodeSupport.SOFTWARE; else -> DecodeSupport.HARDWARE },
                    (height ?: 0) * 16 / 9, height ?: 0, 60
                )
            },
            dolbyVisionProfiles = dolbyVision, audio = emptyList(), maxOutputChannels = 2, audioOutputs = emptyList(),
        )

    private val hdTv = support(VideoFormat.H264 to 1080, VideoFormat.HEVC to 1080)
    private val uhdTv = support(VideoFormat.H264 to 2160, VideoFormat.HEVC to 2160, VideoFormat.HEVC_10BIT to 2160)

    private fun check(support: MediaSupport, vararg expected: Pair<String, Boolean>) {
        for ((name, fits) in expected) assertEquals(name, fits, StreamDeviceFit.fits(name, support))
    }

    @Test fun anHdTvTakesOnlyWhatItsDecodersReport() = check(
        hdTv,
        "Film.2024.1080p.WEB-DL.H.264-GRP" to true,
        "Film.2024.1080p.WEBRip.x265-GRP" to true,
        "Film.2024.1080p.BluRay.x265.10bit-GRP" to false,
        "Film.2024.2160p.WEB-DL.HEVC-GRP" to false,
        "Film 4K" to false,
        "Film_2024_1080p_AV1" to false,
        "Film 1080p" to true,
        "" to true,
    )

    @Test fun aUhdTvWithoutDolbyVisionNeedsAnHdrLayer() {
        check(
            uhdTv,
            "Film.2024.2160p.WEB-DL.DV.H.265-GRP" to false,
            "Film.2024.2160p.WEB-DL.DV.HDR.H.265-GRP" to true,
            "Film.2024.2160p.UHD.BluRay.REMUX.DV.HEVC" to true,
            "Film.2024.2160p.HDR10+.x265" to true,
            "Film.2024.2160p.AV1.10bit" to false,
            "Film.2024.4320p.HEVC" to false,
            "Advent.2024.1080p.DVDRip.x264" to true,
        )
        check(
            support(VideoFormat.HEVC_10BIT to 2160, dolbyVision = listOf(5, 8)),
            "Film.2024.2160p.WEB-DL.DV.H.265-GRP" to true,
        )
    }

    @Test fun softwareDecodersOnlyKeepUpWithSmallPictures() = check(
        support(VideoFormat.AV1 to 2160, software = setOf(VideoFormat.AV1)),
        "Film 720p AV1" to true,
        "Film 1080p AV1" to false,
        "Film AV1" to false,
    )
}
