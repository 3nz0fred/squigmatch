package app.squigmatch.android.presets

import app.squigmatch.android.ImportResult
import app.squigmatch.android.ImportTextResult
import app.squigmatch.android.PresetDto
import app.squigmatch.android.Engine
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PresetFeaturesTest {
    private fun preset(name: String, kind: String) = PresetDto(name = name, kind = kind)

    @Test
    fun kindFilterNarrowsTheLibraryAndAllKeepsEverything() {
        val all = listOf(preset("a", "iem"), preset("b", "headphone"), preset("c", ""), preset("d", "iem"))
        assertEquals(all, all.ofKind(null))
        assertEquals(all, all.ofKind(""))
        assertEquals(listOf("a", "d"), all.ofKind("iem").map { it.name })
        assertEquals(listOf("b"), all.ofKind("headphone").map { it.name })
        assertEquals(emptyList<PresetDto>(), emptyList<PresetDto>().ofKind("iem"))
    }

    @Test
    fun oneCharacterIsEnoughToSearchOnline() {
        assertNull(onlineQueryProblem("a"))
        assertNull(onlineQueryProblem("HD 650"))
        assertEquals("Type a name to search, e.g. HD 650.", onlineQueryProblem(""))
        assertNotNull(onlineQueryProblem("   "))
    }

    @Test
    fun fitsHintExplainsTheLimitAndNamesTheCountWhenOver() {
        val base = "The EQ editor holds 12 bands. Opening a preset with more keeps the 12 strongest and says so."
        assertEquals(base, fitsHint(10))
        assertEquals(base, fitsHint(12))
        assertEquals("This preset has 15 bands. $base", fitsHint(15))
    }

    @Test
    fun importReportsMatchThePcWording() {
        assertEquals("Imported 3 presets; 1 already in My Library.", libraryImportReport(3, 1, emptyList()).headline)
        assertEquals("Imported 1 preset; 0 already in My Library.", libraryImportReport(1, 0, emptyList()).headline)
        val withNotes = libraryImportReport(2, 0, listOf("skipped one"))
        assertEquals(listOf("skipped one"), withNotes.warnings)
        assertEquals("Imported “HD 650” into My Library.", textImportReport("HD 650", emptyList()).headline)
    }

    @Test
    fun importNameDropsTheExtension() {
        assertEquals("HD 650", importName("HD 650.txt"))
        assertEquals("my.eq", importName("my.eq.txt"))
        assertEquals("noext", importName("noext"))
        assertEquals("Imported EQ", importName(".txt"))
    }

    @Test
    fun importResultsParseTheEnginesAnswers() {
        val lib = Engine.json.decodeFromString(ImportResult.serializer(), """{"added": 2, "skipped": 1, "warnings": ["w"]}""")
        assertEquals(ImportResult(2, 1, listOf("w")), lib)
        val text = Engine.json.decodeFromString(
            ImportTextResult.serializer(),
            """{"preset": {"id": "x", "name": "HD 650", "eq": {"preamp": 0, "bands": []}}, "warnings": ["line 3"]}""",
        )
        assertEquals("HD 650", text.preset.name)
        assertEquals(listOf("line 3"), text.warnings)
        assertTrue(Engine.json.decodeFromString(ImportResult.serializer(), """{"added": 1}""").warnings.isEmpty())
    }
}
