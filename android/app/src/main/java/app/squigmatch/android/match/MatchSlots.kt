package app.squigmatch.android.match

import android.content.Context
import androidx.compose.runtime.remember
import app.squigmatch.android.audio.AbPlayer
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
fun androidMatchSlots(context: Context, listening: Boolean): MatchResultSlots = MatchResultSlots(
    // the floating bar's play button plays the same thing as the result's Listen card (one owner, so both say Stop)
    onToggleListen = { vm ->
        val curves = vm.state?.curves
        if (listening) AbPlayer.stop()
        else if (curves != null) AbPlayer.play(context, RESULT_OWNER, curves.filters.map { EqBand(it.type, it.fc, it.gain, it.q) }, curves.preamp)
    },
    listenPlaying = listening,
    abCard = { filters, preamp ->
        AbCard(
            owner = RESULT_OWNER,
            bands = remember(filters) { filters.map { EqBand(it.type, it.fc, it.gain, it.q) } },
            preamp = preamp,
            framed = false,
        )
    },
    loadConverter = { onChanged -> LoadConverterButton(installed = false, onChanged = onChanged) },
    convertedBadge = { text -> ConvertedBadge(text) },
)

internal const val RESULT_OWNER = "result"

/** Match's "Compare" hand-off as Android's Compare tab takes it. */
fun CompareRequest.toCompareAdd(): CompareAdd = when (this) {
    is CompareRequest.Entry -> CompareAdd.Entry(kind, id, variant)
    is CompareRequest.Target -> CompareAdd.Target(kind, ref)
}
