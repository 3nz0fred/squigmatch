package app.squigmatch.shared.ui.theme

import kotlin.random.Random

/** The Randomise button of the theme editor: a new colour and style, everything else kept. */
object ThemeRandom {
    /** The PC app's colour wheel (appearance.py SEEDS): 20 hues 18 degrees apart. */
    val SEEDS = listOf(
        "#D22D2D", "#D25E2D", "#D2902D", "#D2C22D", "#B1D22D", "#80D22D", "#4ED22D", "#2DD23D", "#2DD26F", "#2DD2A1",
        "#2DD2D2", "#2DA1D2", "#2D6FD2", "#2D3DD2", "#4E2DD2", "#7F2DD2", "#B12DD2", "#D22DC2", "#D22D90", "#D22D5E",
    )

    /** [spec] with another colour from the wheel and a random style; the optional colours are dropped so the new one shows. */
    fun next(spec: ThemeSpec, random: Random = Random.Default): ThemeSpec = spec.copy(
        seed = SEEDS.filterNot { it.equals(spec.seed, ignoreCase = true) }.random(random),
        secondary = null, tertiary = null,
        variant = ThemeSpecs.VARIANTS.random(random),
        id = null, legacy = false, level = null,
    )
}
