package app.squigmatch.android.ui.theme

import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.function.ThrowingSupplier
import java.time.Duration
import app.squigmatch.shared.ui.theme.ThemeLibrary
import app.squigmatch.shared.ui.theme.ThemeSpec
import app.squigmatch.shared.ui.theme.ThemeSpecs
import app.squigmatch.shared.ui.theme.ThemeState
import app.squigmatch.shared.ui.theme.ThemeStore
import app.squigmatch.shared.ui.theme.Tonal

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import app.squigmatch.shared.ui.theme.glassLevel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** The shared file (squigmatch/data/themes.json) is read from the repository: the tests run in android/app. */
private val SHARED = File("../../squigmatch/data/themes.json")

private val TEXT_PAIRS = listOf(
    "onSurface" to "surface", "onSurface" to "surfaceContainerHighest", "onSurfaceVariant" to "surface",
    "onSurfaceVariant" to "surfaceContainerHighest", "onPrimary" to "primary", "onPrimaryContainer" to "primaryContainer",
    "onSecondary" to "secondary", "onSecondaryContainer" to "secondaryContainer", "onTertiary" to "tertiary",
    "onTertiaryContainer" to "tertiaryContainer", "onError" to "error", "onErrorContainer" to "errorContainer",
    "inverseOnSurface" to "inverseSurface", "primary" to "surface",
)

class TonalPaletteTest {
    /**
     * Documented formula: tone T is the colour whose CIE L* is T. For a grey (saturation 0) that is
     * v = linear^-1(Y(T)) with Y = ((T + 16) / 116)^3 for T > 8, so tone 50 is sRGB 119 (0x77) and tone 90 is 226 (0xE2).
     */
    @Test fun greyTonesFollowTheLstarFormula() {
        assertEquals("#000000", Tonal.tone(0.0, 0.0, 0.0))
        assertEquals("#FFFFFF", Tonal.tone(0.0, 0.0, 100.0))
        assertEquals("#777777", Tonal.tone(0.0, 0.0, 50.0))
        assertEquals("#E2E2E2", Tonal.tone(200.0, 0.0, 90.0))
    }

    @Test fun anyHueAndSaturationHitsTheRequestedLightness() {
        for ((h, s) in listOf(0.0 to 0.8, 130.0 to 0.5, 250.0 to 1.0, 300.0 to 0.3)) {
            for (t in listOf(10.0, 30.0, 50.0, 80.0, 95.0)) {
                val lstar = Tonal.lstar(Tonal.luminance(Tonal.tone(h, s, t)))
                assertEquals(t, lstar, 0.8, "hue $h sat $s tone $t")
            }
        }
    }

    @Test fun hslRoundTrips() {
        val hsl = Tonal.hexToHsl("#0B79C4")
        assertEquals("#0B79C4", Tonal.rgbToHex(Tonal.hslToRgb(hsl[0], hsl[1], hsl[2])))
    }

    @Test fun goldenValuesMatchThePythonGenerator() {
        val golden = Json.parseToJsonElement(SHARED.readText()).jsonObject["golden"]!!.jsonArray
        assertTrue(golden.size >= 6)
        for (case in golden) {
            val o = case.jsonObject
            val spec = ThemeSpecs.clean(o["spec"])!!
            val roles = Tonal.roles(spec, o["dark"]!!.jsonPrimitive.boolean)
            val expected = o["roles"]!!.jsonObject.mapValues { it.value.jsonPrimitive.content }
            assertEquals(expected, roles, "spec ${spec.seed} ${spec.variant}")
        }
    }

    @Test fun presetsCarryTheSharedColourfulnessAndNames() {
        val raw = Json.parseToJsonElement(SHARED.readText()).jsonObject["presets"]!!.jsonArray
        val presets = ThemeSpecs.presets(SHARED.readText())
        assertEquals(raw.map { it.jsonObject["id"]!!.jsonPrimitive.content }, presets.map { it.id })
        assertEquals(listOf(0, 0, 1, 1, 2, 3, 3), presets.map { it.colourfulness })
        for ((r, p) in raw.zip(presets)) {
            assertEquals(r.jsonObject["colourfulness"]!!.jsonPrimitive.int, p.colourfulness, p.id)
            assertEquals(r.jsonObject["name"]!!.jsonPrimitive.content, p.name, p.id)
        }
        assertEquals("Graphite", presets.first { it.id == "mono" }.name)
        assertEquals("Slate", presets.first { it.id == "default" }.name)
    }

    @Test fun savedCopyOfAPresetDerivesItsLevelBeforeAndAfterAReload() {
        val forest = ThemeSpecs.presets(SHARED.readText()).first { it.id == "forest" }
        assertEquals(2, forest.colourfulness)
        val saved = ThemeLibrary.saveAs(emptyList(), "Mine", forest)!!.single()
        assertEquals(1, saved.colourfulness)
        val reloaded = ThemeSpecs.clean(saved.toJson())!!
        assertEquals(1, reloaded.colourfulness)
        val colourful = ThemeSpecs.presets(SHARED.readText()).first { it.id == "sunset" }
        assertEquals(3, ThemeLibrary.saveAs(emptyList(), "S", colourful)!!.single().colourfulness)
    }

    @Test fun storeLoadKeepsAnExplicitlySavedLevel(@TempDir dir: File) {
        val forest = ThemeSpecs.presets(SHARED.readText()).first { it.id == "forest" }
        val file = File(dir, "themes.json")
        file.writeText("""{"version":1,"themes":[{"name":"Mine","seed":"#2E8B57","colourfulness":2},{"name":"Bad","seed":"#2E8B57","colourfulness":9},{"name":"Plain","seed":"#2E8B57"}]}""")
        assertEquals(listOf(2, 1, 1), ThemeStore(file).load().themes.map { it.colourfulness })
        assertEquals(2, forest.colourfulness)
    }

    @Test fun aCustomLevelSavedOnPurposeSurvivesAReload(@TempDir dir: File) {
        val base = ThemeSpec(name = "x", seed = "#2D6FD2")
        val file = File(dir, "themes.json")
        for (level in 0..3) {
            val list = ThemeLibrary.saveAs(emptyList(), "L$level", base, level = level)!!
            assertEquals(level, list.single().colourfulness)
            assertTrue(ThemeStore(file).save(list))
            val back = ThemeStore(file).load().themes.single()
            assertEquals(level, back.colourfulness)
            assertEquals(level, back.level)
        }
        // a copy of a preset still derives its level, and a level out of range is ignored
        val forest = ThemeSpecs.presets(SHARED.readText()).first { it.id == "forest" }
        assertEquals(1, ThemeLibrary.saveAs(emptyList(), "F", forest)!!.single().colourfulness)
        assertEquals(1, ThemeLibrary.saveAs(emptyList(), "F", forest, level = 7)!!.single().colourfulness)
        assertEquals(null, ThemeLibrary.saveAs(emptyList(), "F", forest)!!.single().level)
    }

    @Test fun wallpaperColoursAlwaysUseLevelOne() {
        val forest = ThemeSpecs.presets(SHARED.readText()).first { it.id == "forest" }
        assertEquals(2, glassLevel(forest, dynamicInUse = false))
        assertEquals(1, glassLevel(forest, dynamicInUse = true))
        assertEquals(1, glassLevel(null, dynamicInUse = false))
    }

    @Test fun customThemesGetTheDefaultColourfulness() {
        val j = Json
        assertEquals(1, ThemeSpecs.clean(j.parseToJsonElement("""{"name":"a","seed":"#112233"}"""))!!.colourfulness)
        assertEquals(3, ThemeSpecs.clean(j.parseToJsonElement("""{"name":"a","seed":"#112233","variant":"colourful"}"""))!!.colourfulness)
        assertEquals(0, ThemeSpecs.clean(j.parseToJsonElement("""{"name":"a","seed":"#112233","colourfulness":0}"""))!!.colourfulness)   // an explicit level is used when present
        assertEquals(1, ThemeSpecs.clean(j.parseToJsonElement("""{"name":"a","seed":"#112233","colourfulness":9}"""))!!.colourfulness)
    }

    @Test fun everyPresetKeepsTextReadable() {
        val presets = ThemeSpecs.presets(SHARED.readText())
        val ids = presets.map { it.id }.toSet()
        assertTrue(ids.containsAll(listOf("default", "colourful", "ocean", "forest", "sunset", "mono", "high-contrast")), "$ids")
        for (p in presets) for (dark in listOf(false, true)) for (black in if (dark) listOf(false, true) else listOf(false)) {
            val roles = Tonal.roles(p, dark, black)
            for ((fg, bg) in TEXT_PAIRS) {
                val ratio = Tonal.contrast(roles.getValue(fg), roles.getValue(bg))
                assertTrue(ratio >= 4.5, "${p.id} dark=$dark black=$black $fg/$bg = $ratio")
            }
        }
    }

    @Test fun colourfulSurfacesAreTintedAndTrueBlackIsBlack() {
        val spec = ThemeSpec("x", "#6D3FE0", variant = "colourful", trueBlack = true)
        assertEquals("#000000", Tonal.roles(spec, true).getValue("surface"))
        val light = Tonal.roles(spec, false)
        val (r, g, b) = Tonal.hexToRgb(light.getValue("surfaceContainerHighest")).toList()
        assertTrue(maxOf(r, g, b) - minOf(r, g, b) > 0.1)
        val mono = Tonal.roles(ThemeSpec("m", "#FF0000", variant = "mono"), false).getValue("primary")
        assertEquals(mono.substring(1, 3), mono.substring(3, 5))
    }

    @Test fun cleanRejectsBadSpecsAndFillsDefaults() {
        val j = Json
        assertNull(ThemeSpecs.clean(j.parseToJsonElement("""{"name":"a","seed":"red"}""")))
        assertNull(ThemeSpecs.clean(j.parseToJsonElement("""{"name":" ","seed":"#112233"}""")))
        assertNull(ThemeSpecs.clean(JsonArray(emptyList())))
        val spec = ThemeSpecs.clean(j.parseToJsonElement("""{"name":"a","seed":"#abcdef","contrast":"ultra","mode":5,"tertiary":"no","secondary":"#123456","trueBlack":"yes"}"""))!!
        assertEquals(ThemeSpec("a", "#ABCDEF", secondary = "#123456"), spec)
    }

    @Test fun modeResolution() {
        assertTrue(ThemeSpecs.resolveDark(null, "system", true))
        assertFalse(ThemeSpecs.resolveDark(ThemeSpec("a", "#000000", mode = "light"), "dark", true))
        assertTrue(ThemeSpecs.resolveDark(ThemeSpec("a", "#000000", mode = "dark"), "light", false))
        assertTrue(ThemeSpecs.resolveBlack(ThemeSpec("a", "#000000", trueBlack = true), "dark", true))
        assertFalse(ThemeSpecs.resolveBlack(ThemeSpec("a", "#000000", trueBlack = true), "dark", false))
    }

    @Test fun missingOrDamagedPresetsFileGivesNoPresets() {
        assertTrue(ThemeSpecs.presets("not json").isEmpty())
        assertTrue(ThemeSpecs.presets("""{"presets": 3}""").isEmpty())
    }
}

class ThemeStoreTest {
    @TempDir lateinit var dir: File

    private val a = ThemeSpec("Alpha", "#0B79C4")
    private val b = ThemeSpec("Beta", "#E03E52", tertiary = "#7048E8", variant = "colourful", contrast = "high", trueBlack = true)

    @Test fun saveThenLoadRoundTrips() {
        val store = ThemeStore(File(dir, "themes.json"))
        assertTrue(store.load().themes.isEmpty() && store.load().message == null)
        assertTrue(store.save(listOf(a, b)))
        val loaded = store.load()
        assertEquals(listOf(a, b), loaded.themes)
        assertNull(loaded.message)
    }

    @Test fun corruptFileGivesDefaultsWithAMessage() {
        val f = File(dir, "themes.json")
        f.writeText("{ this is not json")
        val loaded = ThemeStore(f).load()
        assertTrue(loaded.themes.isEmpty())
        assertNotNull(loaded.message)
        assertTrue(File(dir, "themes.json.bad").exists())
        // a fresh save works afterwards
        assertTrue(ThemeStore(f).save(listOf(a)))
        assertEquals(listOf(a), ThemeStore(f).load().themes)
    }

    @Test fun badEntriesAreSkippedWithAMessage() {
        val f = File(dir, "themes.json")
        f.writeText("""{"version":1,"themes":[{"name":"Good","seed":"#112233"},{"name":"Bad","seed":"blue"},7,{"name":"good","seed":"#445566"}]}""")
        val loaded = ThemeStore(f).load()
        assertEquals(listOf("Good"), loaded.themes.map { it.name })
        assertTrue(loaded.message!!.startsWith("3 "))
    }

    @Test fun duplicatingALongNameAlwaysEnds() {
        for (length in listOf(34, 35, 36, 40)) {
            val base = "x".repeat(length)
            var list = listOf(a.copy(name = base))
            repeat(12) {
                val name = assertTimeoutPreemptively(Duration.ofSeconds(2), ThrowingSupplier { ThemeLibrary.duplicateName(list, base) })
                assertTrue(name.length <= ThemeSpecs.MAX_NAME && !ThemeLibrary.nameTaken(list, name), name)
                list = list + a.copy(name = name)
            }
        }
    }

    /** A directory in the file's place: it is there, and reading it fails. */
    @Test fun aFileThatCannotBeReadIsNeitherResetNorSavedOver() {
        val f = File(dir, "themes.json")
        assertTrue(f.mkdir())
        val store = ThemeStore(f)
        assertNotNull(store.load().message)
        assertTrue(store.unread)
        assertFalse(store.save(listOf(a)))
        assertTrue(f.isDirectory && !File(dir, "themes.json.bad").exists())
        assertTrue(f.delete())
        f.writeText("""{"version":1,"themes":[{"name":"Kept","seed":"#112233"}]}""")
        assertFalse(store.save(listOf(a)), "not before it has been read")
        assertEquals(listOf("Kept"), store.load().themes.map { it.name })
        assertFalse(store.unread)
        assertTrue(store.save(listOf(a)))
    }

    @Test fun eachDamagedFileKeepsItsOwnCopy() {
        val f = File(dir, "themes.json")
        f.writeText("first {")
        ThemeStore(f).load()
        f.writeText("second {")
        ThemeStore(f).load()
        assertEquals("first {", File(dir, "themes.json.bad").readText())
        assertEquals("second {", File(dir, "themes.json.bad2").readText())
    }

    @Test fun skippedThemesAreCopiedAsideBeforeTheFirstSave() {
        val f = File(dir, "themes.json")
        val text = """{"version":1,"themes":[{"name":"Good","seed":"#112233"},{"name":"Bad","seed":"blue"}]}"""
        f.writeText(text)
        val store = ThemeStore(f)
        val loaded = store.load()
        assertTrue(store.save(loaded.themes))
        assertTrue(store.save(loaded.themes + a))
        assertEquals(text, File(dir, "themes.json.bad").readText())
        assertFalse(File(dir, "themes.json.bad2").exists())
    }

    @Test fun libraryOperations() {
        var list = ThemeLibrary.saveAs(emptyList(), " Alpha ", a)!!
        list = ThemeLibrary.saveAs(list, "Beta", b)!!
        assertEquals(listOf("Alpha", "Beta"), list.map { it.name })
        assertNull(ThemeLibrary.saveAs(list, "  ", a))
        assertEquals(b.seed, ThemeLibrary.saveAs(list, "alpha", b)!!.single { it.name == "alpha" }.seed)   // replaces, ignoring case
        assertNull(ThemeLibrary.rename(list, "Alpha", "BETA"))
        assertEquals(listOf("Beta", "Gamma"), ThemeLibrary.rename(list, "Alpha", "Gamma")!!.map { it.name })
        assertEquals("Alpha copy", ThemeLibrary.duplicateName(list, "Alpha"))
        val withCopy = ThemeLibrary.saveAs(list, "Alpha copy", a)!!
        assertEquals("Alpha copy 2", ThemeLibrary.duplicateName(withCopy, "Alpha"))
        assertEquals(listOf("Beta"), ThemeLibrary.delete(list, "Alpha").map { it.name })
    }

    @Test fun stateFindsPresetsAndCustomThemes() {
        val preset = a.copy(id = "ocean")
        val state = ThemeState(listOf(preset), listOf(b))
        assertEquals(preset, state.find("ocean"))
        assertEquals(b, state.find("custom:Beta"))
        assertNull(state.find("custom:Nope"))
    }
}
