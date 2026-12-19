package app.squigmatch.android.ui

import app.squigmatch.shared.match.fileStem

import app.squigmatch.shared.browse.BrowseFilters
import app.squigmatch.shared.browse.BrowseResult
import app.squigmatch.shared.browse.BrowseRow
import app.squigmatch.shared.browse.BrowseScope
import app.squigmatch.shared.browse.browseRigs
import app.squigmatch.shared.browse.parseBrowseResult

import app.squigmatch.shared.SideState
import app.squigmatch.shared.Engine
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BrowseLogicTest {
    @Test
    fun filtersCountAndClearLikeTheLibraryWindow() {
        val f = BrowseFilters(scope = BrowseScope.OWNED, text = " hexa ", brand = "Truthear", variantsOnly = true,
            sort = "brand", desc = true)
        assertEquals(3, f.activeCount)
        val cleared = f.cleared()
        assertEquals(0, cleared.activeCount)
        assertEquals(BrowseScope.OWNED, cleared.scope)   // the scope and the sort are kept
        assertEquals("brand", cleared.sort)
        assertTrue(cleared.desc)
        assertEquals(0, BrowseFilters(tips = "  ").activeCount)
    }

    @Test
    fun filtersGoToTheBridgeTrimmedWithItsKeys() {
        val json = BrowseFilters(text = " red  ", tips = "foam ", rig = "711", variantsOnly = true, sort = "fav").toJson(limit = 50)
        assertEquals("red", json["text"]!!.jsonPrimitive.content)
        assertEquals("foam", json["tips"]!!.jsonPrimitive.content)
        assertEquals("all", json["scope"]!!.jsonPrimitive.content)
        assertEquals("fav", json["sort"]!!.jsonPrimitive.content)
        assertTrue(json["variants_only"]!!.jsonPrimitive.boolean)
        assertFalse(json["desc"]!!.jsonPrimitive.boolean)
        assertEquals(50, json["limit"]!!.jsonPrimitive.int)
        assertFalse(BrowseFilters().toJson().containsKey("limit"))
    }

    @Test
    fun theBridgesRowsParse() {
        val text = """{"total": 4000, "matched": 2, "rows": [
            {"label": "Truthear Hexa  —  Rev | 711", "model": "Truthear Hexa", "brand": "Truthear", "reviewer": "Rev",
             "rig": "711", "variant_label": "3 variants", "whole": true, "curve": false, "local": false,
             "fav": true, "mine": false, "id": 12, "variant": 0, "variants": 3, "extra": 1},
            {"label": "Saved", "variant_label": "Default", "saved_id": 1, "id": -1}]}"""
        val r = parseBrowseResult(text)
        assertEquals(2, r.rows.size)
        assertTrue(r.rows[0].whole && r.rows[0].fav && !r.rows[0].isSaved)
        assertEquals(12, r.rows[0].id)
        assertTrue(r.rows[1].isSaved)
        assertEquals("Showing 2 of 4,000", r.countText())
    }

    @Test
    fun countTextSaysWhenRowsAreCapped() {
        assertEquals("No matches of 20", BrowseResult(total = 20, matched = 0).countText())
        assertEquals("Nothing here yet", BrowseResult().countText())
        val rows = List(300) { BrowseRow(label = "r$it") }
        assertEquals("Showing 300 of 1,234 matches (narrow the filters to see the rest)",
            BrowseResult(total = 20000, matched = 1234, rows = rows).countText())
        assertEquals("Showing 300 of 20,000", BrowseResult(total = 20000, matched = 300, rows = rows).countText())
    }

    @Test
    fun rigsFollowTheKind() {
        assertEquals(listOf("711", "5128"), browseRigs("iem"))
        assertEquals(listOf("5128", "hp"), browseRigs("headphone"))
    }

    @Test
    fun theStackOfASideParsesFromState() {
        val side = Engine.json.decodeFromString<SideState>(
            """{"loaded": true, "stacked": true, "stack": [
                {"index": 0, "name": "Hexa", "reviewer": "R0", "variant": "", "rig": "711", "local": false},
                {"index": 1, "name": "mine", "reviewer": "Local file", "variant": "", "rig": "unknown", "local": true}]}""")
        assertEquals(2, side.stack.size)
        assertTrue(side.stack[1].local)
        assertEquals("Hexa · R0", side.stack[0].title())
        assertEquals("mine · Local file", side.stack[1].title())
    }

    @Test
    fun fileNamesLoseTheirExtension() {
        assertEquals("IEM left", fileStem("IEM left.txt"))
        assertEquals("a.b", fileStem("a.b.csv"))
        assertEquals("noext", fileStem("noext"))
        assertEquals(".txt", fileStem(".txt"))
    }
}
