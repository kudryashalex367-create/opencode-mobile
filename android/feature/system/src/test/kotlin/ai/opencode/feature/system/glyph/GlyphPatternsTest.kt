package ai.opencode.feature.system.glyph

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Glyph Interface frames for every strip phone profile. */
class GlyphPatternsTest {
    private val profiles = listOf(
        GlyphProfiles.phone1,
        GlyphProfiles.phone2,
        GlyphProfiles.phone2a,
        GlyphProfiles.phone2aPlus,
        GlyphProfiles.phone3a,
        GlyphProfiles.phone4a,
        GlyphProfiles.phone4b,
    )

    @Test fun everyFrameShapesItsProfilesChannelsWithinRange() {
        for (profile in profiles) {
            for (signal in GlyphSignal.entries) {
                val frames = GlyphPatterns.frames(signal, profile)
                assertTrue("${profile.id} $signal has no frames", frames.isNotEmpty())
                for (frame in frames) {
                    assertEquals("${profile.id} $signal", profile.channels, frame.levels.size)
                    assertTrue(frame.durationMillis > 0)
                    assertTrue(frame.levels.all { it in 0..GlyphPatterns.MAX })
                }
            }
        }
    }

    @Test fun needsYouBeatsTheHeartbeatChannelsOnly() {
        for (profile in profiles) {
            val frames = GlyphPatterns.frames(GlyphSignal.NeedsYou, profile)
            val lit = litChannels(frames)
            assertTrue("${profile.id}: $lit", lit.all { it in profile.heartbeat })
            assertTrue(frames.any { frame -> profile.heartbeat.all { frame.levels[it] == GlyphPatterns.MAX } })
            assertFalse(frames.any { frame -> frame.levels.indices.any { it !in profile.heartbeat && frame.levels[it] > 0 } })
            assertTrue(duration(frames) in 500..1500)
        }
    }

    @Test fun finishedFillsTheWaveStripFromItsFirstChannel() {
        for (profile in profiles) {
            val frames = GlyphPatterns.frames(GlyphSignal.Finished, profile)
            val lit = litChannels(frames)
            assertTrue("${profile.id}: $lit", lit.all { it in profile.wave })
            // Each wave frame lights a growing prefix of the ordered strip.
            val wave = frames.filter { frame -> profile.wave.any { frame.levels[it] == GlyphPatterns.MAX } }
            assertTrue("${profile.id} wave frames", wave.size > 2)
            val order = profile.wave
            for (frame in wave.take(wave.size - 1)) {
                val levels = order.map { frame.levels[it] }
                val firstDark = levels.indexOf(0)
                if (firstDark >= 0) assertTrue(levels.drop(firstDark).all { it == 0 })
            }
            assertTrue(frames.any { frame -> profile.wave.all { frame.levels[it] == GlyphPatterns.MAX } })
            assertTrue(duration(frames) in 500..1500)
        }
    }

    @Test fun failedPulsesThePulseChannelsTwice() {
        for (profile in profiles) {
            val frames = GlyphPatterns.frames(GlyphSignal.Failed, profile)
            val lit = litChannels(frames)
            assertTrue("${profile.id}: $lit", lit.all { it in profile.pulse })
            assertEquals(2, frames.count { frame -> profile.pulse.all { frame.levels[it] == GlyphPatterns.MAX } })
            assertTrue(duration(frames) in 400..1000)
        }
    }

    @Test fun testPlaysEveryPatternWithPausesBetween() {
        for (profile in profiles) {
            val frames = GlyphPatterns.frames(GlyphSignal.Test, profile)
            val expected = GlyphSignal.entries
                .filter { it != GlyphSignal.Test }
                .sumOf { duration(GlyphPatterns.frames(it, profile)) } + 600
            assertEquals(expected, duration(frames))
            assertTrue(frames.any { frame -> profile.heartbeat.any { frame.levels[it] > 0 } })
            assertTrue(frames.any { frame -> profile.wave.any { frame.levels[it] > 0 } })
        }
    }

    @Test fun phone3aKeepsItsVerifiedLayout() {
        val profile = GlyphProfiles.phone3a
        assertEquals(36, profile.channels)
        assertEquals((0..19).toList(), profile.wave)
        assertEquals((20..35).toList(), profile.heartbeat)
        assertEquals((0..19).toList(), profile.pulse)
        assertTrue(profile.verified)
    }

    @Test fun modelsSelectProfilesAndMatrixPhonesStayOut() {
        assertEquals(GlyphProfiles.phone1, GlyphProfiles.forModel(com.nothing.ketchum.Glyph.DEVICE_20111))
        assertEquals(GlyphProfiles.phone2, GlyphProfiles.forModel(com.nothing.ketchum.Glyph.DEVICE_22111))
        assertEquals(GlyphProfiles.phone2, GlyphProfiles.forModel(com.nothing.ketchum.Glyph.DEVICE_22111I))
        assertEquals(GlyphProfiles.phone2a, GlyphProfiles.forModel(com.nothing.ketchum.Glyph.DEVICE_23111))
        assertEquals(GlyphProfiles.phone2aPlus, GlyphProfiles.forModel(com.nothing.ketchum.Glyph.DEVICE_23113))
        assertEquals(GlyphProfiles.phone3a, GlyphProfiles.forModel(com.nothing.ketchum.Glyph.DEVICE_24111))
        assertEquals(GlyphProfiles.phone4a, GlyphProfiles.forModel(com.nothing.ketchum.Glyph.DEVICE_25111))
        assertEquals(GlyphProfiles.phone4b, GlyphProfiles.forModel(com.nothing.ketchum.Glyph.DEVICE_25131))
        assertNull("Phone (3) is Glyph Matrix", GlyphProfiles.forModel(com.nothing.ketchum.Glyph.DEVICE_23112))
        assertNull("Phone (4a) Pro is Glyph Matrix", GlyphProfiles.forModel(com.nothing.ketchum.Glyph.DEVICE_25111p))
        assertNull(GlyphProfiles.forModel("Pixel 9"))
    }

    @Test fun everyProfileHasDistinctChannelsAndAValidLayout() {
        val ids = profiles.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        val registers = profiles.map { it.registerDevice }
        assertEquals(registers.size, registers.toSet().size)
        for (profile in profiles) {
            val all = (profile.heartbeat + profile.wave + profile.pulse).toSet()
            assertTrue("${profile.id}", all.all { it in 0 until profile.channels })
            assertTrue("${profile.id}", profile.heartbeat.isNotEmpty())
            assertTrue("${profile.id}", profile.wave.isNotEmpty())
            assertTrue("${profile.id}", profile.pulse.isNotEmpty())
            assertNotNull(profile.id)
        }
    }

    private fun litChannels(frames: List<GlyphFrame>): Set<Int> = buildSet {
        for (frame in frames) {
            for (channel in frame.levels.indices) if (frame.levels[channel] > 0) add(channel)
        }
    }

    private fun duration(frames: List<GlyphFrame>): Long = frames.sumOf { it.durationMillis }
}
