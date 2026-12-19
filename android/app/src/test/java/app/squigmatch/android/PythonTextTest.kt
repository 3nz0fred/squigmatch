package app.squigmatch.android

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PythonTextTest {
    @Test fun pythonNoneBecomesNullText() = assertEquals("null", pythonText(null))
    @Test fun otherResultsKeepTheirText() {
        assertEquals("[1]", pythonText("[1]"))
        assertEquals("", pythonText(""))
    }
}
