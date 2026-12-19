package app.squigmatch.android.match

import androidx.compose.runtime.remember
import app.squigmatch.android.audio.AbCard
import app.squigmatch.android.compare.CompareAdd
import app.squigmatch.android.compare.ConvertedBadge
import app.squigmatch.android.compare.LoadConverterButton
import app.squigmatch.android.eq.EqBand
import app.squigmatch.shared.match.CompareRequest
import app.squigmatch.shared.match.ui.MatchResultSlots

/**
 * The pieces of the Match result only Android has: A/B listening (the audio engine and decoder are Android's), and the rig
 * converter's file loader and badge (they use the document picker). The shared screens call these where the cards had them.
 */
fun androidMatchSlots(): MatchResultSlots = MatchResultSlots(
    abCard = { filters, preamp ->
        AbCard(
            owner = "result",
            bands = remember(filters) { filters.map { EqBand(it.type, it.fc, it.gain, it.q) } },
            preamp = preamp,
            framed = false,
        )
    },
    loadConverter = { onChanged -> LoadConverterButton(installed = false, onChanged = onChanged) },
    convertedBadge = { text -> ConvertedBadge(text) },
)

/** Match's "Compare" hand-off as Android's Compare tab takes it. */
fun CompareRequest.toCompareAdd(): CompareAdd = when (this) {
    is CompareRequest.Entry -> CompareAdd.Entry(kind, id, variant)
    is CompareRequest.Target -> CompareAdd.Target(kind, ref)
}
