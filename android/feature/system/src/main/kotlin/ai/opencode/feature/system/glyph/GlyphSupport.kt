package ai.opencode.feature.system.glyph

import android.os.Build
import com.nothing.ketchum.Common

/** Nothing Phone (3a) and Phone (3a) Pro, the devices [GlyphPatterns] are drawn for. */
internal object GlyphSupport {
    val isSupported: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && runCatching { Common.is24111() }.getOrDefault(false)
}
