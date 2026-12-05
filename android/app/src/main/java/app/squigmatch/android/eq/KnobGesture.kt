package app.squigmatch.android.eq

import kotlin.math.abs

// Pure Kotlin. The rule that keeps a knob from changing while the user scrolls the list: a touch on a knob is
// undecided until it has moved past the slop; then it is a knob drag only when it moved mostly sideways,
// otherwise it is a scroll and the list gets it. (Knobs turn by dragging left and right.)

enum class KnobIntent { Undecided, Adjust, Scroll }

/** A sideways drag must be at least this many times longer than the vertical movement to turn a knob. */
const val KNOB_SIDEWAYS_RATIO = 1.6f

/** [dx], [dy]: the total movement since the touch went down; [slopPx]: how far before the touch is decided. */
fun knobIntent(dx: Float, dy: Float, slopPx: Float, ratio: Float = KNOB_SIDEWAYS_RATIO): KnobIntent {
    val ax = abs(dx)
    val ay = abs(dy)
    return when {
        ax >= slopPx && ax >= ay * ratio -> KnobIntent.Adjust
        ay >= slopPx -> KnobIntent.Scroll
        ax >= slopPx -> KnobIntent.Scroll // far sideways but not clearly sideways: a diagonal swipe is not a knob
        else -> KnobIntent.Undecided
    }
}
