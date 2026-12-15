package app.squigmatch.android.eq

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

// Pure Kotlin (no Android imports). A port of squigmatch/band_colours.py, same maths and same results: a colour
// scheme is a gradient of 1 to 5 stops, low frequency to high; the n bands get n colours by frequency rank, and
// the lightness is replaced by a ramp in OKLab (low bands darker, high bands lighter) that keeps contrast on the
// dark and the light theme. The scheme file has the same shape as the PC's band-colours.json.

const val DEFAULT_SCHEME = "Sunrise"
const val CUSTOM_SCHEME = "Custom"
const val MIN_STOPS = 2
const val MAX_STOPS = 5
const val MAX_SCHEME_NAME = 40

/** Low to high. The stops' own lightness hardly matters: the ramp replaces it. */
val BUILTIN_SCHEMES: Map<String, List<String>> = linkedMapOf(
    "Sunrise" to listOf("#5B3FD6", "#C026D3", "#FF4D8D", "#FF7A45", "#FFC93C"),
    "Spectrum" to listOf(
        "#FF6B6B", "#FF9F43", "#FECA57", "#A3E635", "#34D399", "#22D3EE", "#60A5FA", "#818CF8", "#C084FC", "#F472B6",
    ),
    "Ocean" to listOf("#1D4ED8", "#0284C7", "#06B6D4", "#14B8A6", "#6EE7B7"),
    "Sunset" to listOf("#7C3AED", "#DB2777", "#F43F5E", "#F97316", "#FACC15"),
    "Aurora" to listOf("#7C3AED", "#3B82F6", "#06B6D4", "#10B981", "#A3E635"),
    "Ember" to listOf("#B91C1C", "#EA580C", "#F59E0B", "#FDE047"),
    "Orchid" to listOf("#9333EA", "#C026D3", "#EC4899", "#FDA4AF"),
    "Mono accent" to listOf("#0A84FF"),
)

/** OKLab lightness of the lowest and the highest band, dark theme and light theme. */
private val L_RAMP_DARK = 0.58 to 0.90
private val L_RAMP_LIGHT = 0.40 to 0.76
private const val INK_DARK = 0xFF16161AL
private const val INK_LIGHT = 0xFFFFFFFFL

private const val BROWN_MIN_L = 0.45
private const val BROWN_MIN_S = 0.40

private val HEX_RE = Regex("^#[0-9A-Fa-f]{6}$")

// ------------------------------------------------------------------ colour maths

private typealias Lab = Triple<Double, Double, Double>

private fun toLinear(c: Double): Double = if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)

private fun toSrgb(c: Double): Double = if (c <= 0.0031308) 12.92 * c else 1.055 * c.pow(1 / 2.4) - 0.055

private fun hexToRgb(h: String): Triple<Double, Double, Double> {
    val s = h.trimStart('#')
    return Triple(
        s.substring(0, 2).toInt(16) / 255.0, s.substring(2, 4).toInt(16) / 255.0, s.substring(4, 6).toInt(16) / 255.0,
    )
}

private fun channel(c: Double): Int = Math.rint(min(1.0, max(0.0, c)) * 255).toInt()

private fun hexOf(r: Int, g: Int, b: Int): String = "#%02X%02X%02X".format(r, g, b)

private fun rgbToHex(rgb: Triple<Double, Double, Double>): String =
    hexOf(channel(rgb.first), channel(rgb.second), channel(rgb.third))

private fun cbrt(x: Double): Double = abs(x).pow(1.0 / 3.0)

private fun rgbToOklab(rgb: Triple<Double, Double, Double>): Lab {
    val r = toLinear(rgb.first)
    val g = toLinear(rgb.second)
    val b = toLinear(rgb.third)
    val l = cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b)
    val m = cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b)
    val s = cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b)
    return Lab(
        0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s,
        1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s,
        0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s,
    )
}

private fun oklabToLinear(lab: Lab): Triple<Double, Double, Double> {
    val (bigL, a, b) = lab
    val l = (bigL + 0.3963377774 * a + 0.2158037573 * b).pow(3)
    val m = (bigL - 0.1055613458 * a - 0.0638541728 * b).pow(3)
    val s = (bigL - 0.0894841775 * a - 1.2914855480 * b).pow(3)
    return Triple(
        4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s,
        -1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s,
        -0.0041960863 * l - 0.7034186147 * m + 1.7076147010 * s,
    )
}

private fun oklabToRgb(lab: Lab): Triple<Double, Double, Double> {
    val (r, g, b) = oklabToLinear(lab)
    fun f(c: Double) = toSrgb(min(1.0, max(0.0, c)))
    return Triple(f(r), f(g), f(b))
}

/** The muddy brown/olive range: HSL hue 20-60 degrees with lightness < 45% or saturation < 40%. */
fun isBrownish(hex: String): Boolean {
    val (r, g, b) = hexToRgb(hex)
    val hi = max(r, max(g, b))
    val lo = min(r, min(g, b))
    val light = (hi + lo) / 2
    val d = hi - lo
    if (d == 0.0) return false
    val sat = if (light > 0 && light < 1) d / (1 - abs(2 * light - 1)) else 0.0
    val hue = when (hi) {
        r -> 60 * (((g - b) / d).mod(6.0))
        g -> 60 * ((b - r) / d + 2)
        else -> 60 * ((r - g) / d + 4)
    }
    return hue in 20.0..60.0 && (light < BROWN_MIN_L || sat < BROWN_MIN_S)
}

/** OKLab lightness of '#RRGGBB', 0 (black) to 1 (white). */
fun lightnessOf(hex: String): Double = rgbToOklab(hexToRgb(hex)).first

private fun inGamut(lab: Lab, eps: Double = 1e-4): Boolean {
    val (r, g, b) = oklabToLinear(lab)
    return listOf(r, g, b).all { it >= -eps && it <= 1 + eps }
}

/** [lab] with lightness [l]; chroma reduced (hue kept) until it fits in sRGB. */
private fun withLightness(lab: Lab, l: Double): Lab {
    val a = lab.second
    val b = lab.third
    if (inGamut(Lab(l, a, b))) return Lab(l, a, b)
    var lo = 0.0
    var hi = 1.0
    repeat(22) {
        val mid = (lo + hi) / 2
        if (inGamut(Lab(l, a * mid, b * mid))) lo = mid else hi = mid
    }
    return Lab(l, a * lo, b * lo)
}

/** The colour of [lab] at lightness [l0]; warm colours that would come out brown or olive are made lighter. */
private fun hexAt(lab: Lab, l0: Double): String {
    var l = l0
    var h = rgbToHex(oklabToRgb(withLightness(lab, l)))
    while (isBrownish(h) && l < 0.98) {
        l += 0.01
        h = rgbToHex(oklabToRgb(withLightness(lab, l)))
    }
    return h
}

/** The gradient through the stops (in OKLab) at t in 0..1. */
private fun sample(labs: List<Lab>, t: Double): Lab {
    if (labs.size == 1) return labs[0]
    val x = min(1.0, max(0.0, t)) * (labs.size - 1)
    val k = min(x.toInt(), labs.size - 2)
    val f = x - k
    val p = labs[k]
    val q = labs[k + 1]
    return Lab(p.first + (q.first - p.first) * f, p.second + (q.second - p.second) * f, p.third + (q.third - p.third) * f)
}

/** Upper-case '#RRGGBB' stops; IllegalArgumentException when there are too few, too many or one is not a colour. */
fun cleanStops(stops: List<String>, minStops: Int = 1, maxStops: Int = MAX_STOPS): List<String> {
    val out = stops.map {
        require(HEX_RE.matches(it.trim())) { "not a #RRGGBB colour: $it" }
        it.trim().uppercase()
    }
    require(out.size in minStops..maxStops) { "a colour scheme has $minStops to $maxStops colours (got ${out.size})" }
    return out
}

private val gradientCache = HashMap<Triple<List<String>, Int, Boolean>, List<String>>()

/** [n] distinct colours along the gradient ('#RRGGBB'), darkest first, with the lightness ramp of the theme. */
fun gradientColours(stops: List<String>, n: Int, light: Boolean = false): List<String> {
    if (n <= 0) return emptyList()
    val clean = cleanStops(stops, 1, 16)
    return synchronized(gradientCache) {
        if (gradientCache.size > 128) gradientCache.clear()
        gradientCache.getOrPut(Triple(clean, n, light)) { buildGradient(clean, n, light) }
    }
}

private fun buildGradient(stops: List<String>, n: Int, light: Boolean): List<String> {
    val labs = stops.map { rgbToOklab(hexToRgb(it)) }
    val (lLo, lHi) = if (light) L_RAMP_LIGHT else L_RAMP_DARK
    val out = ArrayList<String>(n)
    val seen = HashSet<String>()
    var prevL: Double? = null
    for (i in 0 until n) {
        val t = if (n == 1) 0.5 else i.toDouble() / (n - 1)
        var l = lLo + (lHi - lLo) * t
        prevL?.let { l = min(0.97, max(l, it + 0.002)) } // a lifted (non-brown) colour keeps the ramp rising
        val lab = sample(labs, t)
        var h = hexAt(lab, l)
        // never two the same: step the lightness up a hair (keeps the ramp's direction), then try down
        var step = 0
        while (h in seen && step < 60) {
            step++
            val dl = 0.0015 * ((step + 1) / 2) * (if (step % 2 == 1) 1 else -1)
            h = hexAt(lab, min(0.99, max(0.02, l + dl)))
        }
        if (h in seen) { // last resort: walk one channel by one step
            val r = h.substring(1, 3).toInt(16)
            val g = h.substring(3, 5).toInt(16)
            val b = h.substring(5, 7).toInt(16)
            h = (1..255).asSequence().flatMap { d -> sequenceOf(b + d, b - d) }.filter { it in 0..255 }
                .map { hexOf(r, g, it) }.first { it !in seen }
        }
        seen += h
        out += h
        prevL = lightnessOf(h)
    }
    return out
}

/**
 * One colour per band (in the bands' own order) by frequency rank: the lowest band gets the darkest colour.
 * Equal frequencies keep their list order.
 */
fun coloursByRank(stops: List<String>, fcs: List<Double>, light: Boolean = false): List<String> {
    val ramp = gradientColours(stops, fcs.size, light)
    val order = fcs.indices.sortedWith(compareBy({ fcs[it] }, { it }))
    val out = MutableList(fcs.size) { "" }
    order.forEachIndexed { rank, i -> out[i] = ramp[rank] }
    return out
}

/** '#RRGGBB' as an opaque ARGB long, the form the editor draws with. */
fun argbOf(hex: String): Long = 0xFF000000L or hex.trimStart('#').toLong(16)

/** Dark or white digits (ARGB), whichever reads better on the colour. */
fun inkFor(hex: String): Long = if (lightnessOf(hex) >= 0.66) INK_DARK else INK_LIGHT

/** [inkFor] for an opaque ARGB colour. */
fun inkForArgb(argb: Long): Long = inkFor("#%06X".format(argb and 0xFFFFFFL))

// ------------------------------------------------------------------ the chosen scheme and the saved ones

/**
 * What the colour picker keeps: the chosen scheme (a built-in, a saved one or [CUSTOM_SCHEME]), the custom stops
 * and the saved schemes (in the order saved). Immutable; every change returns a new state.
 */
data class BandColourState(
    val scheme: String = DEFAULT_SCHEME,
    val custom: List<String> = BUILTIN_SCHEMES.getValue(DEFAULT_SCHEME).filterIndexed { i, _ -> i % 2 == 0 }.take(MAX_STOPS),
    val saved: Map<String, List<String>> = emptyMap(),
) {
    /** Built-ins, then the saved ones, then Custom. */
    val names: List<String> get() = BUILTIN_SCHEMES.keys.toList() + saved.keys + CUSTOM_SCHEME

    /** The stops of [name] (the chosen scheme by default); an unknown name gives the default scheme's. */
    fun stops(name: String = scheme): List<String> = BUILTIN_SCHEMES[name]
        ?: if (name == CUSTOM_SCHEME) custom else saved[name] ?: BUILTIN_SCHEMES.getValue(DEFAULT_SCHEME)

    fun choose(name: String): BandColourState = if (name in names) copy(scheme = name) else this

    /** Custom stops (2 to 5), made the chosen scheme. IllegalArgumentException for bad stops. */
    fun withCustom(stops: List<String>): BandColourState =
        copy(custom = cleanStops(stops, MIN_STOPS), scheme = CUSTOM_SCHEME)

    /** Stores [stops] under [name] (replacing one of that name) and chooses it. Returns the new state. */
    fun withSaved(name: String, stops: List<String>): BandColourState {
        val clean = cleanSchemeName(name)
        return copy(saved = saved + (clean to cleanStops(stops, MIN_STOPS)), scheme = clean)
    }

    /** Forgets a saved scheme; when it was the chosen one the default takes over. */
    fun without(name: String): BandColourState =
        if (name !in saved) this else copy(saved = saved - name, scheme = if (scheme == name) DEFAULT_SCHEME else scheme)

    /** Starting stops for the custom editor: the chosen scheme's, thinned to at most 5 (at least 2). */
    fun stopsForEditing(): List<String> {
        var s = stops()
        if (s.size > MAX_STOPS) s = List(MAX_STOPS) { k -> s[Math.rint(k * (s.size - 1).toDouble() / (MAX_STOPS - 1)).toInt()] }
        if (s.size < MIN_STOPS) s = s + s
        return s
    }

    /** The colours of the bands (ARGB longs, band order) for the chosen scheme and theme. */
    fun bandColours(fcs: List<Double>, light: Boolean): List<Long> =
        coloursByRank(stops(), fcs, light).map(::argbOf)

    /** The state as JSON text (the same shape as the PC's band-colours.json). */
    fun toJson(): String = Json.encodeToString(
        JsonObject.serializer(),
        buildJsonObject {
            put("scheme", scheme)
            put("custom", JsonArray(custom.map(::JsonPrimitive)))
            put("saved", JsonObject(saved.mapValues { (_, v) -> JsonArray(v.map(::JsonPrimitive)) }))
        },
    )
}

/** A scheme name made of single spaces, at most 40 characters; IllegalArgumentException when empty or built in. */
fun cleanSchemeName(name: String): String {
    val clean = name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ").take(MAX_SCHEME_NAME).trim()
    require(clean.isNotEmpty()) { "Give the colours a name." }
    require(clean !in BUILTIN_SCHEMES && !clean.equals(CUSTOM_SCHEME, ignoreCase = true)) {
        "“$clean” is a built-in scheme: choose another name."
    }
    return clean
}

/** A usable state from whatever was read: bad parts are replaced by the defaults. Never throws. */
fun parseBandColourState(text: String?): BandColourState {
    var state = BandColourState()
    val root = runCatching { Json.parseToJsonElement(text.orEmpty()) as? JsonObject }.getOrNull() ?: return state
    fun stopsOf(element: Any?): List<String>? =
        runCatching { cleanStops((element as JsonArray).map { (it as JsonPrimitive).content }, MIN_STOPS) }.getOrNull()
    stopsOf(root["custom"])?.let { state = state.copy(custom = it) }
    (root["saved"] as? JsonObject)?.forEach { (name, value) ->
        val stops = stopsOf(value)
        val clean = runCatching { cleanSchemeName(name) }.getOrNull()
        if (stops != null && clean != null) state = state.copy(saved = state.saved + (clean to stops))
    }
    val scheme = (root["scheme"] as? JsonPrimitive)?.contentOrNull
    if (scheme != null && (scheme in BUILTIN_SCHEMES || scheme == CUSTOM_SCHEME || scheme in state.saved)) {
        state = state.copy(scheme = scheme)
    }
    return state
}

/** The number of colours the picker previews. */
const val PREVIEW_BANDS = 12

// ------------------------------------------------------------------ randomise

/**
 * A pleasant random gradient: 2-4 stops spaced in hue, HSL saturation 60-90%, lightness 50-70%, never brown
 * ([isBrownish]). Pass a seeded Random for a repeatable result.
 */
fun randomStops(rng: kotlin.random.Random = kotlin.random.Random.Default): List<String> {
    val n = rng.nextInt(2, 5)
    repeat(200) {
        var hue = rng.nextDouble(0.0, 360.0)
        val sign = if (rng.nextBoolean()) 1 else -1
        val out = List(n) {
            val s = rng.nextDouble(0.60, 0.90)
            val l = rng.nextDouble(0.50, 0.70)
            val hex = hslToHex(((hue % 360) + 360) % 360, s, l)
            hue += sign * rng.nextDouble(40.0, 120.0)
            hex
        }
        if (out.none(::isBrownish)) return out
    }
    return BUILTIN_SCHEMES.getValue(DEFAULT_SCHEME)
}

/** HSL (hue in degrees) to '#RRGGBB'. */
fun hslToHex(hueDeg: Double, s: Double, l: Double): String {
    val c = (1 - abs(2 * l - 1)) * s
    val x = c * (1 - abs((hueDeg / 60) % 2 - 1))
    val m = l - c / 2
    val (r, g, b) = when ((hueDeg / 60).toInt()) {
        0 -> Triple(c, x, 0.0)
        1 -> Triple(x, c, 0.0)
        2 -> Triple(0.0, c, x)
        3 -> Triple(0.0, x, c)
        4 -> Triple(x, 0.0, c)
        else -> Triple(c, 0.0, x)
    }
    return rgbToHex(Triple(r + m, g + m, b + m))
}
