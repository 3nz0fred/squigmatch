package app.squigmatch.android.compare

import app.squigmatch.shared.compare.matchRouteFor
import app.squigmatch.shared.match.Side
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Where "use in Match" on the Compare page sends a curve. */
class MatchRouteTest {
    private val kinds = mapOf("a" to "iem", "b" to "headphone", "t" to "target")

    @Test fun aCurveGoesToTheSideAskedFor() {
        assertEquals("iem" to Side.Source, matchRouteFor(kinds, "a", "source", "iem"))
        assertEquals("iem" to Side.Target, matchRouteFor(kinds, "a", "target", "iem"))
    }

    @Test fun aCurveGoesToTheMatchOfItsOwnKind() {
        assertEquals("headphone" to Side.Target, matchRouteFor(kinds, "b", "target", "iem"))
        assertEquals("iem" to Side.Source, matchRouteFor(kinds, "a", "source", "headphone"))
    }

    @Test fun aCurveWithNoKindStaysWithTheMatchOnScreen() {
        assertEquals("headphone" to Side.Source, matchRouteFor(kinds, "t", "source", "headphone"))
        assertEquals("iem" to Side.Target, matchRouteFor(kinds, "file", "target", "iem"))
    }
}
