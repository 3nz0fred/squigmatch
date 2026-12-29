package app.squigmatch.desktop

import app.squigmatch.shared.EqDocument
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

/** The Device tab never offers the fit from before under a new summary. */
class LoadedFitTest {
    @Test fun onlyTheFitOfTheStateOnScreenIsOffered() {
        val before = Any()
        val doc = EqDocument()
        val loaded = LoadedFit(before, doc)
        assertSame(doc, loaded.ifStill(before, fitting = false))
        assertNull(loaded.ifStill(Any(), fitting = false))
        assertNull(loaded.ifStill(before, fitting = true))
    }
}
