package ai.opencode.feature.system.glyph

import ai.opencode.feature.system.notifications.PushShown
import android.content.Context

/** Lights the Glyph Interface for a push that was just shown. */
internal object GlyphLights {
    fun show(context: Context, kind: PushShown.Kind) {
        val signal = when (kind) {
            PushShown.Kind.Permission, PushShown.Kind.Question -> GlyphSignal.NeedsYou
            PushShown.Kind.Finished -> GlyphSignal.Finished
            PushShown.Kind.Failed -> GlyphSignal.Failed
            PushShown.Kind.Other -> return
        }
        GlyphService.show(context, signal)
    }
}
