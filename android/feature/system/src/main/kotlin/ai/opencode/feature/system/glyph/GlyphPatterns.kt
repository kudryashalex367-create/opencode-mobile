package ai.opencode.feature.system.glyph

/** One frame of the Glyph lights: a level for every channel, held for [durationMillis]. */
internal class GlyphFrame(val levels: IntArray, val durationMillis: Long)

/**
 * Light patterns for the Nothing phones with Glyph strip channels, using each device's channel
 * table ([GlyphProfile]). Levels are the 12-bit values `setFrameColors` takes, 0 to [MAX].
 */
internal object GlyphPatterns {
    const val MAX = 4000
    private const val SOFT = 1600
    private const val DIM = 900

    /** The frames to play for [signal], in order; the last frame can leave channels lit. */
    fun frames(signal: GlyphSignal, profile: GlyphProfile): List<GlyphFrame> = when (signal) {
        GlyphSignal.NeedsYou -> heartbeat(profile)
        GlyphSignal.Finished -> wave(profile)
        GlyphSignal.Failed -> twoPulses(profile)
        GlyphSignal.Test -> heartbeat(profile) + off(profile, 300) + wave(profile) + off(profile, 300) + twoPulses(profile)
    }

    /** A lub-dub across the device's short accents. */
    private fun heartbeat(profile: GlyphProfile): List<GlyphFrame> = buildList {
        repeat(2) {
            add(frame(profile, 170, profile.heartbeat to MAX))
            add(frame(profile, 110, profile.heartbeat to DIM))
            add(off(profile, 140))
        }
    }

    /** The long strip fills from the bottom, holds, then fades. */
    private fun wave(profile: GlyphProfile): List<GlyphFrame> = buildList {
        val strip = profile.wave
        val stepSize = if (strip.size >= 12) 2 else 1
        for (last in 0 until strip.size step stepSize) {
            add(frame(profile, 40, strip.subList(0, last + 1) to MAX))
        }
        add(frame(profile, 160, strip to MAX))
        add(frame(profile, 110, strip to SOFT))
        add(frame(profile, 140, strip to DIM))
    }

    /** Two firm pulses of the device's main strip. */
    private fun twoPulses(profile: GlyphProfile): List<GlyphFrame> = listOf(
        frame(profile, 220, profile.pulse to MAX),
        off(profile, 180),
        frame(profile, 220, profile.pulse to MAX),
    )

    private fun frame(profile: GlyphProfile, durationMillis: Long, vararg lights: Pair<List<Int>, Int>): GlyphFrame {
        val levels = IntArray(profile.channels)
        for ((channels, level) in lights) {
            for (channel in channels) levels[channel] = level
        }
        return GlyphFrame(levels, durationMillis)
    }

    private fun off(profile: GlyphProfile, durationMillis: Long) = GlyphFrame(IntArray(profile.channels), durationMillis)
}
