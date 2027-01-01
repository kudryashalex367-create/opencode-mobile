package ai.opencode.feature.system.glyph

/** One frame of the Glyph lights: a level for every channel, held for [durationMillis]. */
internal class GlyphFrame(val levels: IntArray, val durationMillis: Long)

/**
 * Light patterns for the Nothing Phone (3a) and (3a) Pro, using the SDK's channel table:
 * C (indices 0–19) is the long strip, A (20–30) the wide one and B (31–35) the short one.
 * Levels are the 12-bit values `setFrameColors` takes, 0 to [MAX].
 */
internal object GlyphPatterns {
    const val CHANNELS = 36
    const val MAX = 4000
    private const val SOFT = 1600
    private const val DIM = 900
    private val c = 0..19
    private val a = 20..30
    private val b = 31..35

    /** The frames to play for [signal], in order; the last frame can leave channels lit. */
    fun frames(signal: GlyphSignal): List<GlyphFrame> = when (signal) {
        GlyphSignal.NeedsYou -> heartbeat()
        GlyphSignal.Finished -> wave()
        GlyphSignal.Failed -> twoPulses()
        GlyphSignal.Test -> heartbeat() + off(300) + wave() + off(300) + twoPulses()
    }

    /** A lub-dub across the two short strips. */
    private fun heartbeat(): List<GlyphFrame> = buildList {
        repeat(2) {
            add(frame(170, a to MAX, b to MAX))
            add(frame(110, a to DIM, b to DIM))
            add(off(140))
        }
    }

    /** The long strip fills from the bottom, holds, then fades. */
    private fun wave(): List<GlyphFrame> = buildList {
        for (last in 0 until 20 step 2) add(frame(40, (0..last) to MAX))
        add(frame(160, c to MAX))
        add(frame(110, c to SOFT))
        add(frame(140, c to DIM))
    }

    /** Two firm pulses of the whole long strip. */
    private fun twoPulses(): List<GlyphFrame> = listOf(
        frame(220, c to MAX),
        off(180),
        frame(220, c to MAX),
    )

    private fun frame(durationMillis: Long, vararg lights: Pair<IntRange, Int>): GlyphFrame {
        val levels = IntArray(CHANNELS)
        for ((channels, level) in lights) {
            for (channel in channels) levels[channel] = level
        }
        return GlyphFrame(levels, durationMillis)
    }

    private fun off(durationMillis: Long) = GlyphFrame(IntArray(CHANNELS), durationMillis)
}
