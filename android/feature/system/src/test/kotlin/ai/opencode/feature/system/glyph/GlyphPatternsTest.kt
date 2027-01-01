package ai.opencode.feature.system.glyph

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Glyph Interface frames for the Nothing Phone (3a): C is 0–19, A is 20–30 and B is 31–35. */
class GlyphPatternsTest {
    private val c = 0..19
    private val a = 20..30
    private val b = 31..35

    @Test fun everyFrameShapesOneOfThirtySixChannelsWithinRange() {
        for (signal in GlyphSignal.entries) {
            val frames = GlyphPatterns.frames(signal)
            assertTrue("$signal has no frames", frames.isNotEmpty())
            for (frame in frames) {
                assertEquals(36, frame.levels.size)
                assertTrue(frame.durationMillis > 0)
                assertTrue(frame.levels.all { it in 0..GlyphPatterns.MAX })
            }
        }
    }

    @Test fun needsYouBeatsTheShortStripsOnly() {
        val frames = GlyphPatterns.frames(GlyphSignal.NeedsYou)
        val lit = litChannels(frames)
        assertTrue(lit.all { it in a || it in b })
        assertTrue(frames.any { frame -> a.all { frame.levels[it] == GlyphPatterns.MAX } && b.all { frame.levels[it] == GlyphPatterns.MAX } })
        assertFalse(frames.any { frame -> c.any { frame.levels[it] > 0 } })
        assertTrue(duration(frames) in 500..1500)
    }

    @Test fun finishedFillsTheLongStripFromTheBottom() {
        val frames = GlyphPatterns.frames(GlyphSignal.Finished)
        val lit = litChannels(frames)
        assertTrue(lit.all { it in c })
        // Each wave frame lights a growing prefix of the strip, starting from index 0.
        val wave = frames.filter { frame -> c.any { frame.levels[it] == GlyphPatterns.MAX } }
        assertTrue(wave.size > 2)
        for (frame in wave.take(wave.size - 1)) {
            val levels = c.map { frame.levels[it] }
            val firstDark = levels.indexOf(0)
            if (firstDark >= 0) assertTrue(levels.drop(firstDark).all { it == 0 })
        }
        assertTrue(frames.any { frame -> c.all { frame.levels[it] == GlyphPatterns.MAX } })
        assertTrue(duration(frames) in 500..1500)
    }

    @Test fun failedPulsesTheLongStripTwice() {
        val frames = GlyphPatterns.frames(GlyphSignal.Failed)
        val lit = litChannels(frames)
        assertTrue(lit.all { it in c })
        assertEquals(2, frames.count { frame -> c.all { frame.levels[it] == GlyphPatterns.MAX } })
        assertTrue(duration(frames) in 400..1000)
    }

    @Test fun testPlaysEveryPatternWithPausesBetween() {
        val frames = GlyphPatterns.frames(GlyphSignal.Test)
        val expected = GlyphSignal.entries.filter { it != GlyphSignal.Test }.sumOf { duration(GlyphPatterns.frames(it)) } + 600
        assertEquals(expected, duration(frames))
        assertTrue(frames.any { frame -> c.any { frame.levels[it] > 0 } })
        assertTrue(frames.any { frame -> a.any { frame.levels[it] > 0 } })
    }

    private fun litChannels(frames: List<GlyphFrame>): Set<Int> = buildSet {
        for (frame in frames) {
            for (channel in frame.levels.indices) if (frame.levels[channel] > 0) add(channel)
        }
    }

    private fun duration(frames: List<GlyphFrame>): Long = frames.sumOf { it.durationMillis }
}
