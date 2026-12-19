package app.squigmatch.android.device

import app.squigmatch.shared.device.HwProbeDto

import app.squigmatch.shared.Engine
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class DeviceDumpTest {
    @Test
    fun probeWithoutSuggestion() {
        val p = Engine.json.decodeFromString<HwProbeDto>("""{"text": "VID 0x1234", "suggestion": null}""")
        assertEquals("VID 0x1234", p.text)
        assertNull(p.suggestion)
    }

    @Test
    fun probeWithSuggestion() {
        val p = Engine.json.decodeFromString<HwProbeDto>("""{"text": "t", "suggestion": {"protocol": "fiio", "slots": 3}}""")
        assertNotNull(p.suggestion)
        val s = p.suggestion!!
        assertEquals("fiio", s["protocol"]!!.jsonPrimitive.content)
    }

    @Test
    fun probeIgnoresUnknownKeysAndMissingFields() {
        val p = Engine.json.decodeFromString<HwProbeDto>("""{"extra": 1}""")
        assertEquals("", p.text)
        assertNull(p.suggestion)
    }

    @Test
    fun shareSubjectHasHexIds() = assertEquals("SquigMatch device dump 0A12:00FF", dumpShareSubject(0x0A12, 0xFF))
}
