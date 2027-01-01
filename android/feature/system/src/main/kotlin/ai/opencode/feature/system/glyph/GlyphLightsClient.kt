package ai.opencode.feature.system.glyph

import ai.opencode.core.dependencies.AppContext
import ai.opencode.core.dependencies.DependencyKey
import ai.opencode.core.dependencies.dependency

/** Settings' handle on the Glyph Interface lights of a supported Nothing Phone. */
class GlyphLightsClient(
    /** Whether this phone may show the Glyph Interface settings right now. */
    private val supported: () -> Boolean,
    /** Phone (3a) / (3a) Pro, whose patterns are verified on hardware. */
    val isVerified: Boolean,
    val setEnabled: (Boolean) -> Unit,
    val preview: (GlyphSignal) -> Unit,
) {
    val isSupported: Boolean get() = supported()

    companion object Key : DependencyKey<GlyphLightsClient> {
        override val liveValue: GlyphLightsClient by lazy {
            GlyphLightsClient(
                supported = { GlyphSupport.isSupported },
                isVerified = GlyphSupport.isVerified,
                setEnabled = { on ->
                    val context = dependency(AppContext)
                    if (on) GlyphService.start(context) else GlyphService.stop(context)
                },
                preview = { signal -> GlyphService.preview(dependency(AppContext), signal) },
            )
        }
        override val testValue = GlyphLightsClient(supported = { false }, isVerified = false, setEnabled = {}, preview = {})
    }
}
