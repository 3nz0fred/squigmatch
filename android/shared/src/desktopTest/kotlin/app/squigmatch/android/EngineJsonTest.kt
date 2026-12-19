package app.squigmatch.android

import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class EngineJsonTest {
    @Test
    fun aDefaultPeakBandKeepsEveryField() {
        // 9.0.0: a "PK" band at 0 dB went to Python as {} and the fit import failed with "type".
        val text = EngineJson.json.encodeToString(EqDocument.serializer(), EqDocument(bands = listOf(EqBandDto())))
        val band = EngineJson.json.parseToJsonElement(text).jsonObject["bands"]!!.jsonArray[0].jsonObject
        assertEquals("PK", band["type"]!!.jsonPrimitive.content)
        assertEquals(setOf("type", "fc", "gain", "q", "enabled"), band.keys)
    }
}
