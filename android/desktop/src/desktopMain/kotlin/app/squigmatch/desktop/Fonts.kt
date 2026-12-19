package app.squigmatch.desktop

import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Typeface
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.FontStyle

/**
 * System fonts, nothing bundled: Segoe UI Variable Text (else Segoe UI) for text and Cascadia Mono (else Consolas) for
 * numbers. A weight is the font's named instance closest to it (Semibold, Bold...); a missing
 * font falls back to the default family.
 */
object Fonts {
    private fun find(vararg names: String) = names.firstNotNullOfOrNull { n ->
        FontMgr.default.matchFamilyStyle(n, FontStyle.NORMAL)?.takeIf { it.familyName.equals(n, ignoreCase = true) }
    }

    private val textBase by lazy { find("Segoe UI Variable Text", "Segoe UI Variable", "Segoe UI") }
    private val monoBase by lazy { find("Cascadia Mono", "Consolas") }

    val textName: String? get() = textBase?.familyName
    val monoName: String? get() = monoBase?.familyName

    private val cache = HashMap<Pair<Boolean, Int>, FontFamily>()

    private fun family(mono: Boolean, weight: Int): FontFamily = synchronized(cache) {
        cache.getOrPut(mono to weight) {
            val base = if (mono) monoBase else textBase
            if (base == null) FontFamily.Default
            else {
                val styled = FontMgr.default.matchFamilyStyle(base.familyName, FontStyle(weight, 5, org.jetbrains.skia.FontSlant.UPRIGHT)) ?: base
                FontFamily(Typeface(styled))
            }
        }
    }

    /** The family for [weight] (400, 500, 600, 700 buckets). */
    fun of(mono: Boolean, weight: FontWeight): FontFamily =
        family(mono, when { weight.weight >= 700 -> 700; weight.weight >= 600 -> 600; weight.weight >= 500 -> 500; else -> 400 })

    val text: FontFamily get() = of(false, FontWeight.Normal)
    val mono: FontFamily get() = of(true, FontWeight.Normal)
}
