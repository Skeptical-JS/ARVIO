package com.arflix.tv.device

import android.content.Context
import com.arflix.tv.data.model.StreamSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Whether this device can decode a source, judged by the formats its name mentions ("2160p",
 * "HEVC 10bit", "AV1", "DV" …) and what the decoders report. Used when a phone picks a source
 * for this TV: the phone often decodes formats the TV can't. A name that says nothing passes;
 * the player still switches sources when one fails.
 */
internal object StreamDeviceFit {

    @Volatile private var cached: MediaSupport? = null

    /** This device's decoders, read once. */
    suspend fun support(context: Context): MediaSupport =
        cached ?: withContext(Dispatchers.Default) { MediaCapabilities.read(context.applicationContext) }.also { cached = it }

    fun fits(stream: StreamSource, support: MediaSupport): Boolean = fits(
        listOfNotNull(
            stream.quality, stream.source, stream.behaviorHints?.filename,
            stream.rawLabel, stream.addonTitle, stream.description
        ).joinToString(" "),
        support
    )

    fun fits(name: String, support: MediaSupport): Boolean {
        val text = name.lowercase()
        val dolbyVision = DOLBY_VISION in text
        val hdr = HDR in text
        val tenBit = dolbyVision || hdr || TEN_BIT in text
        val height = when {
            EIGHT_K in text -> 4320
            FOUR_K in text -> 2160
            FULL_HD in text -> 1080
            HD in text -> 720
            else -> null
        }
        val format = when {
            AV1 in text -> if (tenBit) VideoFormat.AV1_10BIT else VideoFormat.AV1
            VP9 in text -> if (tenBit) VideoFormat.VP9_10BIT else VideoFormat.VP9
            HEVC in text -> if (tenBit) VideoFormat.HEVC_10BIT else VideoFormat.HEVC
            AVC in text -> VideoFormat.H264
            // HDR and 4K releases that don't name their codec are HEVC.
            tenBit && (dolbyVision || hdr) -> VideoFormat.HEVC_10BIT
            height != null && height >= 2160 -> VideoFormat.HEVC
            else -> return true
        }
        val capability = support.video(format) ?: return true
        when (capability.support) {
            DecodeSupport.NONE -> return false
            // Decoding in software keeps up with small pictures only.
            DecodeSupport.SOFTWARE -> if ((height ?: 1080) > 720) return false
            DecodeSupport.HARDWARE -> Unit
        }
        if (height != null && capability.maxHeight in 1 until height) return false
        // Dolby Vision without an HDR10 layer (profile 5) turns green and purple on any other
        // decoder. Discs (profile 7) and releases that also say HDR have a layer to fall back on.
        if (dolbyVision && !hdr && DISC !in text && 5 !in support.dolbyVisionProfiles) return false
        return true
    }

    private operator fun String.contains(token: Regex): Boolean = token.containsMatchIn(this)

    /** [pattern] as a word of its own; release names separate words with dots, dashes and underscores. */
    private fun word(pattern: String) = Regex("(?<![a-z0-9])(?:$pattern)(?![a-z0-9])")

    private val DOLBY_VISION = word("dv|dovi|dolby[ ._-]?vision")
    private val HDR = word("hdr|hdr10|hdr10\\+|hdr10plus|hlg")
    private val TEN_BIT = word("10[ ._-]?bits?")
    private val EIGHT_K = word("4320p|8k")
    private val FOUR_K = word("2160p|4k|uhd")
    private val FULL_HD = word("1080[pi]")
    private val HD = word("720p")
    private val AV1 = word("av1|av01")
    private val VP9 = word("vp0?9")
    private val HEVC = word("hevc|[hx][ .]?265")
    private val AVC = word("avc|[hx][ .]?264")
    private val DISC = word("remux|blu-?ray|bdremux")
}
