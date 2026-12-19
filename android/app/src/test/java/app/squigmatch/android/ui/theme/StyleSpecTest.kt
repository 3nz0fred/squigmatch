package app.squigmatch.android.ui.theme

import app.squigmatch.shared.ui.theme.StyleSpecs
import app.squigmatch.shared.ui.theme.ThemeSpecs
import app.squigmatch.shared.ui.theme.backdropPeakAlpha
import app.squigmatch.shared.ui.theme.composite
import app.squigmatch.shared.ui.theme.contrastRatio
import app.squigmatch.shared.ui.theme.round2
import app.squigmatch.shared.ui.theme.safePanelAlpha
import app.squigmatch.shared.ui.theme.statusPillAlpha
import app.squigmatch.shared.ui.theme.stripAlpha

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

private val STYLES = File("../../squigmatch/data/styles.json")
private val VECTORS = File("../../tests/data/glass_vectors.json")

private fun hex(s: String): Int = (0xFF000000L or s.removePrefix("#").toLong(16)).toInt()

class StyleSpecTest {
    private val text get() = STYLES.readText()
    private val glassJson get() = Json.parseToJsonElement(text).jsonObject["styles"]!!.jsonObject["glass"]!!.jsonObject

    private fun num(o: JsonObject, k: String) = o[k]!!.jsonPrimitive.doubleOrNull!!

    private fun mutate(edit: (MutableMap<String, kotlinx.serialization.json.JsonElement>) -> Unit): String {
        val root = Json.parseToJsonElement(text).jsonObject.toMutableMap()
        edit(root)
        return JsonObject(root).toString()
    }

    private fun glassWith(edit: (MutableMap<String, kotlinx.serialization.json.JsonElement>) -> Unit): String =
        mutate { root ->
            val styles = root["styles"]!!.jsonObject.toMutableMap()
            val g = styles["glass"]!!.jsonObject.toMutableMap()
            edit(g)
            styles["glass"] = JsonObject(g)
            root["styles"] = JsonObject(styles)
        }

    @Test fun idsAreTheSharedOnes() {
        assertEquals("current", StyleSpecs.CURRENT)
        assertEquals("glass", StyleSpecs.GLASS)
    }

    @Test fun parsesTheSharedFileWithTheSameValues() {
        val v = StyleSpecs.parse(text)!!
        val g = glassJson
        assertEquals(num(g, "panel_alpha_dark"), v.panelAlphaDark)
        assertEquals(num(g, "panel_alpha_light"), v.panelAlphaLight)
        assertEquals(num(g, "blur_px"), v.blurPx)
        assertEquals(num(g, "radius_px"), v.radiusPx)
        assertEquals(num(g, "edge_alpha"), v.edgeAlpha)
        assertEquals(num(g, "top_highlight_alpha"), v.topHighlightAlpha)
        assertEquals(num(g, "shadow_alpha"), v.shadowAlpha)
        assertEquals(num(g, "shadow_blur_px"), v.shadowBlurPx)
        assertEquals(num(g, "plot_alpha_min"), v.plotAlphaMin)
        assertEquals(num(g, "chip_alpha_min"), v.chipAlphaMin)
        val b = g["backdrop"]!!.jsonObject
        assertEquals(b["radius_basis"]!!.jsonPrimitive.content, v.backdrop.radiusBasis)
        assertEquals(num(b, "blur_factor"), v.backdrop.blurFactor)
        assertEquals(b["stops"]!!.jsonArray.map { it.jsonPrimitive.doubleOrNull!! }, v.backdrop.stops)
        val blobs = b["blobs"]!!.jsonArray
        assertEquals(blobs.size, v.backdrop.blobs.size)
        blobs.forEachIndexed { i, e ->
            val a = e.jsonArray
            val blob = v.backdrop.blobs[i]
            assertEquals(a[0].jsonPrimitive.content, blob.role)
            assertEquals(a[1].jsonPrimitive.doubleOrNull, blob.x)
            assertEquals(a[2].jsonPrimitive.doubleOrNull, blob.y)
            assertEquals(a[3].jsonPrimitive.doubleOrNull, blob.r)
        }
        val k = g["knob"]!!.jsonObject
        assertEquals(k.keys, v.knob.values.keys)
        for (key in k.keys) assertEquals(num(k, key), v.knob.values[key], "knob.$key")
        assertEquals(num(k, "arc_sweep_deg"), v.knob.arcSweepDeg)
        assertEquals(num(k, "design_px"), v.knob.designPx)
        val bl = g["ball"]!!.jsonObject
        assertEquals(bl.keys, v.ball.values.keys)
        for (key in bl.keys) assertEquals(num(bl, key), v.ball.values[key], "ball.$key")
        assertEquals(num(bl, "fill_alpha"), v.ball.fillAlpha)
    }

    @Test fun brokenFilesGiveNull() {
        assertNull(StyleSpecs.parse("{not json"))
        assertNull(StyleSpecs.parse(""))
        assertNull(StyleSpecs.parse(mutate { it["schema"] = JsonPrimitive(2) }))
        assertNull(StyleSpecs.parse(glassWith { it.remove("blur_px") }))
        assertNull(StyleSpecs.parse(glassWith { it.remove("plot_alpha_min") }))
        assertNull(StyleSpecs.parse(glassWith { it.remove("backdrop") }))
        assertNull(StyleSpecs.parse(glassWith {
            val b = it["backdrop"]!!.jsonObject.toMutableMap(); b.remove("stops"); it["backdrop"] = JsonObject(b)
        }))
        assertNull(StyleSpecs.parse(glassWith {
            val b = it["backdrop"]!!.jsonObject.toMutableMap()
            b["stops"] = Json.parseToJsonElement("[0.5, 0.3]"); it["backdrop"] = JsonObject(b)
        }))
        assertNull(StyleSpecs.parse(glassWith {
            val k = it["knob"]!!.jsonObject.toMutableMap(); k.remove("arc_radius"); it["knob"] = JsonObject(k)
        }))
        assertNull(StyleSpecs.parse(glassWith { it["blur_px"] = JsonPrimitive("18") }))
        assertNull(StyleSpecs.parse(mutate { it.remove("styles") }))
    }

    @Test fun contrastMatchesPython() {
        assertEquals(21.0, contrastRatio(0xFF000000.toInt(), 0xFFFFFFFF.toInt()), 1e-9)
        assertEquals(4.48, contrastRatio(0xFF777777.toInt(), 0xFFFFFFFF.toInt()), 0.01)
    }

    @Test fun compositeRoundsHalfToEven() {
        // 0.5 * 255 = 127.5 over black -> round half even = 128 (even); 0.1 over 0 gives 25.5 -> 26; 0.3 -> 76.5 -> 76
        assertEquals(hex("#808080"), composite(0xFFFFFFFF.toInt(), 0.5, 0xFF000000.toInt()))
        assertEquals(hex("#4C4C4C"), composite(0xFFFFFFFF.toInt(), 0.3, 0xFF000000.toInt()))
    }

    @Test fun roundingFollowsPythonForThreeDecimalStarts() {
        assertEquals(0.07, round2(0.015 + 0.05))
        val w = 0xFFFFFFFF.toInt()
        assertEquals(0.57, safePanelAlpha(w, 0xFF000000.toInt(), listOf(w), 0.015))
    }

    /** The app's own schemes give the vectors' text colours and alphas (not just the formulas on the vectors' colours). */
    @Test fun appSchemesReproduceTheSharedVectors() {
        val v = StyleSpecs.parse(text)!!
        val presets = ThemeSpecs.presets(File("../../squigmatch/data/themes.json").readText())
        val root = Json.parseToJsonElement(VECTORS.readText()).jsonObject["themes"]!!.jsonObject
        var n = 0
        for ((name, e) in root) {
            val o = e.jsonObject
            val family = o["family"]!!.jsonPrimitive.content
            val spec = if ("@" in name) presets.first { it.id == name.substringBefore("@") } else null
            if (spec?.legacy == true) { n++; continue }      // the original scheme: its vectors are the built-in 'dark' / 'light'
            val dark = family != "light"
            val scheme = app.squigmatch.android.ui.schemeFor(spec, dark, family == "black")
            val texts = glassPanelTexts(scheme, dark)
            val want = listOf("text", "text2", "text3", "accent_text", "tertiary_text", "error_text").map { hex(o[it]!!.jsonPrimitive.content) }
            assertEquals(want.map { "%06X".format(it and 0xFFFFFF) }, texts.map { "%06X".format(it and 0xFFFFFF) }, "$name texts")
            val level = o["colourfulness"]!!.jsonPrimitive.int
            assertEquals(num(o, "panel_alpha"), glassPanelAlpha(scheme, dark, v, level), "$name app panel")
            assertEquals(num(o, "strip_alpha"), glassStripAlpha(scheme, dark, v, level), "$name app strip")
            n++
        }
        assertEquals(root.size, n)
    }

    @Test fun glassMathMatchesSharedVectors() {
        val v = StyleSpecs.parse(text)!!
        val root = Json.parseToJsonElement(VECTORS.readText()).jsonObject["themes"]!!.jsonObject
        assertTrue(root.size >= 20)
        var n = 0
        for ((name, e) in root) {
            val o = e.jsonObject
            fun c(k: String) = hex(o[k]!!.jsonPrimitive.content)
            val dark = o["family"]!!.jsonPrimitive.content != "light"
            val start = if (dark) v.panelAlphaDark else v.panelAlphaLight
            val bg = c("bg"); val card = c("card")
            val blobs = listOf(c("glass_primary"), c("glass_secondary"), c("glass_tertiary"))
            val level = o["colourfulness"]!!.jsonPrimitive.int
            val caps = o["wash_cap"]!!.jsonArray.map { it.jsonPrimitive.double }
            assertEquals(v.backdrop.washCap, caps, "$name wash cap")
            val peak = backdropPeakAlpha(listOf(c("text")), blobs, bg, v.backdrop.peakStart(level))
            val backs = blobs.map { composite(it, peak, bg) } + bg
            assertEquals(num(o, "peak_alpha"), peak, "$name peak")
            val texts = listOf(c("text"), c("text2"), c("text3"), c("accent_text"), c("tertiary_text"), c("error_text"))
            assertEquals(num(o, "panel_alpha"), stripAlpha(texts, card, backs, bg, start), "$name panel")
            assertEquals(num(o, "strip_alpha"), stripAlpha(texts + c("accent"), card, backs, bg, start), "$name strip")
            assertEquals(
                num(o, "status_pill_alpha"),
                statusPillAlpha(listOf(c("warning"), c("danger")), bg, backs, start),
                "$name pill",
            )
            n++
        }
        assertEquals(root.size, n)
    }
}
