package app.squigmatch.android.eq

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class KnobGestureTest {
    private val slop = 30f

    @Test
    fun smallMovementIsUndecided() {
        assertEquals(KnobIntent.Undecided, knobIntent(0f, 0f, slop))
        assertEquals(KnobIntent.Undecided, knobIntent(20f, 5f, slop))
        assertEquals(KnobIntent.Undecided, knobIntent(-10f, -25f, slop))
    }

    @Test
    fun clearSidewaysDragAdjustsEitherWay() {
        assertEquals(KnobIntent.Adjust, knobIntent(40f, 5f, slop))
        assertEquals(KnobIntent.Adjust, knobIntent(-60f, 20f, slop))
    }

    @Test
    fun verticalMovementScrolls() {
        assertEquals(KnobIntent.Scroll, knobIntent(2f, 31f, slop))
        assertEquals(KnobIntent.Scroll, knobIntent(-4f, -200f, slop))
    }

    @Test
    fun diagonalSwipeScrollsAndIsNeverAKnob() {
        assertEquals(KnobIntent.Scroll, knobIntent(45f, 40f, slop))
        assertEquals(KnobIntent.Scroll, knobIntent(50f, 35f, slop)) // 50 < 35 * 1.6
        assertEquals(KnobIntent.Adjust, knobIntent(57f, 35f, slop)) // 57 >= 56
    }

    @Test
    fun aDecidedVerticalStartCannotBeSidewaysEarly() {
        // vertical past the slop wins even when sideways is also past it, unless sideways clearly dominates
        assertEquals(KnobIntent.Scroll, knobIntent(31f, 31f, slop))
        assertEquals(KnobIntent.Adjust, knobIntent(100f, 31f, slop))
    }
}
