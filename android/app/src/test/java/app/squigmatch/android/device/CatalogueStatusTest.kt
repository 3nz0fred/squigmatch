package app.squigmatch.android.device

import app.squigmatch.shared.device.CatalogueStatusDto
import app.squigmatch.shared.device.catalogueLine

import app.squigmatch.shared.Engine
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class CatalogueStatusTest {
    @Test
    fun decodesAFullStatus() {
        val c = Engine.json.decodeFromString<CatalogueStatusDto>(
            """{"version":12,"source":"downloaded","devices":340,"checked":"2026-12-05T10:11:12","error":null,"skipped":["x"],"extra":1}""",
        )
        assertEquals(12, c.version)
        assertEquals(340, c.devices)
        assertEquals(listOf("x"), c.skipped)
        assertNull(c.error)
        assertEquals("Device list v12 \u00b7 downloaded 2026-12-05", catalogueLine(c))
    }

    @Test
    fun missingKeysTakeDefaults() {
        val c = Engine.json.decodeFromString<CatalogueStatusDto>("{}")
        assertEquals(CatalogueStatusDto(), c)
        assertEquals("Built-in device list", catalogueLine(c))
    }

    @Test
    fun errorTextComesThrough() {
        val c = Engine.json.decodeFromString<CatalogueStatusDto>("""{"source":"built-in","error":"No network"}""")
        assertEquals("No network", c.error)
    }
}
