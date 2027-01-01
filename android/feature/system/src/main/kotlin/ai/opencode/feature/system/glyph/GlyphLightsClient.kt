package ai.opencode.feature.system.glyph

import ai.opencode.core.dependencies.AppContext
import ai.opencode.core.dependencies.DependencyKey
import ai.opencode.core.dependencies.dependency

/** Settings' handle on the Glyph Interface lights of a Nothing Phone (3a) or (3a) Pro. */
class GlyphLightsClient(
    /** Whether this phone has the Glyph Interface [GlyphPatterns] are drawn for. */
    val isSupported: Boolean,
    val setEnabled: (Boolean) -> Unit,
    val preview: (GlyphSignal) -> Unit,
) {
    companion object Key : DependencyKey<GlyphLightsClient> {
        override val liveValue: GlyphLightsClient by lazy {
            GlyphLightsClient(
                isSupported = GlyphSupport.isSupported,
                setEnabled = { on ->
                    val context = dependency(AppContext)
                    if (on) GlyphService.start(context) else GlyphService.stop(context)
                },
                preview = { signal -> GlyphService.preview(dependency(AppContext), signal) },
            )
        }
        override val testValue = GlyphLightsClient(isSupported = false, setEnabled = {}, preview = {})
    }
}
