package app.squigmatch.shared.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import app.squigmatch.shared.chart.ChartColors
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.io.File

private val FILE = File("../../squigmatch/data/default_scheme.json")

private const val DOC =
    "Android's resolved default colours, shared with the Windows app. Written by the Kotlin test " +
        "DefaultSchemeExportTest.defaultSchemeFileMatchesTheApp (SQUIGMATCH_WRITE_DEFAULT_SCHEME=1 rewrites it); that " +
        "test also fails when the file differs from what the app builds (schemeFor(null, dark, trueBlack) and " +
        "ChartColors). 'roles' holds every Material ColorScheme role as #RRGGBB for the families dark, light and " +
        "black (dark with true black), with the keys themes.generate_roles returns. 'chart' holds the five curve " +
        "colours the app draws on a dark and on a light surface. Read by squigmatch/ui/themes.py " +
        "(default_roles, default_chart) through data_files.read_text and by tests/test_default_scheme.py."

private fun hex(c: Color): String = "#%06X".format(c.toArgb() and 0xFFFFFF)

private fun roles(s: ColorScheme): Map<String, String> = linkedMapOf(
    "primary" to hex(s.primary), "onPrimary" to hex(s.onPrimary),
    "primaryContainer" to hex(s.primaryContainer), "onPrimaryContainer" to hex(s.onPrimaryContainer),
    "secondary" to hex(s.secondary), "onSecondary" to hex(s.onSecondary),
    "secondaryContainer" to hex(s.secondaryContainer), "onSecondaryContainer" to hex(s.onSecondaryContainer),
    "tertiary" to hex(s.tertiary), "onTertiary" to hex(s.onTertiary),
    "tertiaryContainer" to hex(s.tertiaryContainer), "onTertiaryContainer" to hex(s.onTertiaryContainer),
    "error" to hex(s.error), "onError" to hex(s.onError),
    "errorContainer" to hex(s.errorContainer), "onErrorContainer" to hex(s.onErrorContainer),
    "background" to hex(s.background), "surface" to hex(s.surface),
    "onBackground" to hex(s.onBackground), "onSurface" to hex(s.onSurface),
    "surfaceVariant" to hex(s.surfaceVariant), "onSurfaceVariant" to hex(s.onSurfaceVariant),
    "outline" to hex(s.outline), "outlineVariant" to hex(s.outlineVariant),
    "surfaceDim" to hex(s.surfaceDim), "surfaceBright" to hex(s.surfaceBright),
    "surfaceContainerLowest" to hex(s.surfaceContainerLowest), "surfaceContainerLow" to hex(s.surfaceContainerLow),
    "surfaceContainer" to hex(s.surfaceContainer), "surfaceContainerHigh" to hex(s.surfaceContainerHigh),
    "surfaceContainerHighest" to hex(s.surfaceContainerHighest),
    "inverseSurface" to hex(s.inverseSurface), "inverseOnSurface" to hex(s.inverseOnSurface),
    "inversePrimary" to hex(s.inversePrimary), "surfaceTint" to hex(s.surfaceTint), "scrim" to hex(s.scrim),
)

private fun curves(c: ChartColors): Map<String, String> = linkedMapOf(
    "target" to hex(c.target), "source" to hex(c.source), "post" to hex(c.post), "eq" to hex(c.eq),
    "error" to hex(c.error),
)

/** The light curve set is private to ChartColors.kt (LIGHT_CURVES); read it as the app does. */
private fun lightCurves(): ChartColors {
    val f = Class.forName("app.squigmatch.shared.chart.ChartColorsKt").getDeclaredField("LIGHT_CURVES")
    f.isAccessible = true
    return f.get(null) as ChartColors
}

private fun obj(m: Map<String, String>): String =
    m.entries.joinToString(",\n      ", "{\n      ", "\n    }") { "\"${it.key}\": \"${it.value}\"" }

private fun render(r: Map<String, Map<String, String>>, c: Map<String, Map<String, String>>): String =
    "{\n  \"schema\": 1,\n  \"_doc\": ${Json.encodeToString(kotlinx.serialization.serializer<String>(), DOC)},\n" +
        "  \"roles\": {\n" + r.entries.joinToString(",\n") { "    \"${it.key}\": ${obj(it.value)}" } + "\n  },\n" +
        "  \"chart\": {\n" + c.entries.joinToString(",\n") { "    \"${it.key}\": ${obj(it.value)}" } + "\n  }\n}\n"

class DefaultSchemeExportTest {
    @Test fun defaultSchemeFileMatchesTheApp() {
        val r = linkedMapOf(
            "dark" to roles(schemeFor(null, dark = true, trueBlack = false)),
            "light" to roles(schemeFor(null, dark = false, trueBlack = false)),
            "black" to roles(schemeFor(null, dark = true, trueBlack = true)),
        )
        val c = linkedMapOf("dark" to curves(ChartColors()), "light" to curves(lightCurves()))
        if (System.getenv("SQUIGMATCH_WRITE_DEFAULT_SCHEME") == "1") FILE.writeText(render(r, c), Charsets.UTF_8)
        val root = Json.parseToJsonElement(FILE.readText(Charsets.UTF_8)).jsonObject
        assertEquals(1, root["schema"]!!.jsonPrimitive.content.toInt())
        fun read(o: JsonObject) = o.mapValues { (_, v) -> v.jsonObject.mapValues { it.value.jsonPrimitive.content } }
        assertEquals(r, read(root["roles"]!!.jsonObject), "roles")
        assertEquals(c, read(root["chart"]!!.jsonObject), "chart")
    }
}
