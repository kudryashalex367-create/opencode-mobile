package ai.opencode.feature.system.glyph

import ai.opencode.core.dependencies.dependency
import ai.opencode.core.experiments.ExperimentalFeature
import ai.opencode.core.sharing.ExperimentalFeatures
import android.os.Build
import com.nothing.ketchum.Glyph

/**
 * One Nothing phone's Glyph Interface channels. [heartbeat], [wave] and [pulse] are the channels
 * the three patterns use; [wave] is ordered bottom to top so a fill grows up the strip.
 */
internal class GlyphProfile(
    val id: String,
    val registerDevice: String,
    private val models: List<String>,
    private val contains: Boolean,
    val verified: Boolean,
    val channels: Int,
    val heartbeat: List<Int>,
    val wave: List<Int>,
    val pulse: List<Int>,
) {
    fun matches(model: String): Boolean =
        if (contains) models.any { model.contains(it) } else model in models
}

/** The Glyph strip phones the SDK drives (Phone (3) and (4a) Pro are Glyph Matrix and not here). */
internal object GlyphProfiles {
    val phone1 = GlyphProfile(
        id = "phone-1",
        registerDevice = Glyph.DEVICE_20111,
        models = listOf(Glyph.DEVICE_20111),
        contains = false,
        verified = false,
        channels = 15,
        heartbeat = listOf(0, 1), // A1, B1
        wave = (7..14).toList(), // D1_1 bottom to D1_8 top
        pulse = (0..14).toList(),
    )
    val phone2 = GlyphProfile(
        id = "phone-2",
        registerDevice = Glyph.DEVICE_22111,
        models = listOf(Glyph.DEVICE_22111, Glyph.DEVICE_22111I),
        contains = false,
        verified = false,
        channels = 33,
        heartbeat = listOf(0, 1, 2), // A1, A2, B1
        wave = (3..18).toList(), // C1_1 bottom right to C1_16 top left
        pulse = (3..23).toList(), // C1_1..C1_16 and C2..C6
    )
    val phone2a = GlyphProfile(
        id = "phone-2a",
        registerDevice = Glyph.DEVICE_23111,
        models = listOf(Glyph.DEVICE_23111),
        contains = false,
        verified = false,
        channels = 26,
        heartbeat = listOf(24, 25), // B, A
        wave = (0..23).toList(), // C_1 bottom left to C_24 top right
        pulse = (0..23).toList(),
    )
    val phone2aPlus = GlyphProfile(
        id = "phone-2a-plus",
        registerDevice = Glyph.DEVICE_23113,
        models = listOf(Glyph.DEVICE_23113),
        contains = false,
        verified = false,
        channels = 26,
        heartbeat = listOf(24, 25), // B, A
        wave = (0..23).toList(), // C_1 bottom left to C_24 top right
        pulse = (0..23).toList(),
    )
    val phone3a = GlyphProfile(
        id = "phone-3a",
        registerDevice = Glyph.DEVICE_24111,
        models = listOf(Glyph.DEVICE_24111),
        contains = true,
        verified = true,
        channels = 36,
        heartbeat = (20..35).toList(), // A_1..A_11 and B_1..B_5
        wave = (0..19).toList(), // C_1 bottom left to C_20 top right
        pulse = (0..19).toList(),
    )
    val phone4a = GlyphProfile(
        id = "phone-4a",
        registerDevice = Glyph.DEVICE_25111,
        models = listOf(Glyph.DEVICE_25111),
        contains = false,
        verified = false,
        channels = 6,
        heartbeat = (0..5).toList(),
        wave = listOf(5, 4, 3, 2, 1, 0), // A_6 bottom to A_1 top
        pulse = (0..5).toList(),
    )
    val phone4b = GlyphProfile(
        id = "phone-4b",
        registerDevice = Glyph.DEVICE_25131,
        models = listOf(Glyph.DEVICE_25131),
        contains = true,
        verified = false,
        channels = 4,
        heartbeat = (0..3).toList(),
        wave = listOf(3, 2, 1, 0), // A_4 bottom to A_1 top
        pulse = (0..3).toList(),
    )

    val all = listOf(phone1, phone2, phone2a, phone2aPlus, phone3a, phone4a, phone4b)

    fun forModel(model: String): GlyphProfile? = all.firstOrNull { it.matches(model) }
}

/**
 * Phone (3a) and (3a) Pro are verified on hardware; other Nothing strip phones are experimental
 * and only appear once Settings › Experimental's Glyph switch is on.
 */
internal object GlyphSupport {
    val profile: GlyphProfile?
        get() = GlyphProfiles.forModel(Build.MODEL)

    val isVerified: Boolean
        get() = profile?.verified == true && android14OrNewer()

    val isSupported: Boolean
        get() {
            if (!android14OrNewer()) return false
            val current = profile ?: return false
            return current.verified || dependency(ExperimentalFeatures)(ExperimentalFeature.glyphOtherDevices)
        }

    /** The profile to register and draw for, or null while the lights are not enabled. */
    val activeProfile: GlyphProfile?
        get() = if (isSupported) profile else null

    private fun android14OrNewer(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
}
