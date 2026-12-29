package app.squigmatch.shared.compare.ui

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.squigmatch.shared.chart.ChartColors
import app.squigmatch.shared.chart.ChartPainter
import app.squigmatch.shared.chart.CompareChartData
import app.squigmatch.shared.chart.FreqWindow
import app.squigmatch.shared.chart.drawCompareChart
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream

const val CMP_PNG_NAME = "SquigMatch comparison.png"

/** The picture is this size in layout units and twice that in pixels. */
internal const val CMP_PNG_WIDTH = 1200
internal const val CMP_PNG_CHART_HEIGHT = 640
internal const val CMP_PNG_SCALE = 2

/**
 * The comparison graph as a picture: [title], a legend naming every curve in its colour, the graph itself and [note].
 * Drawn off screen (never a capture of the window). [measurer] must be built for a density of [CMP_PNG_SCALE].
 */
fun drawComparePng(
    data: CompareChartData,
    colors: ChartColors,
    ink: Color,
    measurer: TextMeasurer,
    labelStyle: TextStyle,
    window: FreqWindow,
    dbZoom: Float,
    title: String,
    note: String,
): ImageBitmap {
    val s = CMP_PNG_SCALE.toFloat()
    val density = Density(s, 1f)
    val margin = 16f * s
    val width = CMP_PNG_WIDTH * CMP_PNG_SCALE
    fun measure(text: String, style: TextStyle) =
        measurer.measure(text, style, softWrap = false, maxLines = 1)

    val titleLay = measure(title, labelStyle.copy(color = ink, fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold))
    val legendStyle = labelStyle.copy(color = ink, fontSize = 13.sp, lineHeight = 18.sp)
    val swatch = 22f * s
    val gap = 6f * s
    val between = 18f * s
    val rowH = 22f * s
    // the legend: name by name, a new line when the next one does not fit
    var x = margin
    var row = 0
    // the base (the heavy line) is drawn last and named first
    val items = data.series.sortedByDescending { it.strokeWidth }.map { series ->
        val lay = measure(series.label, legendStyle)
        val w = swatch + gap + lay.size.width
        if (x > margin && x + w > width - margin) { x = margin; row++ }
        val at = Offset(x, margin + titleLay.size.height + gap + row * rowH)
        x += w + between
        Triple(series, lay, at)
    }
    val chartTop = margin + titleLay.size.height + gap + (row + 1) * rowH + gap
    val noteLay = measurer.measure(note, labelStyle.copy(color = colors.label, fontSize = 12.sp, lineHeight = 17.sp))
    val height = (chartTop + CMP_PNG_CHART_HEIGHT * s + gap + noteLay.size.height + margin).toInt()

    val bitmap = ImageBitmap(width, height)
    val painter = ChartPainter(colors = colors, measurer = measurer, labelStyle = labelStyle)
    CanvasDrawScope().draw(density, LayoutDirection.Ltr, Canvas(bitmap), Size(width.toFloat(), height.toFloat())) {
        drawRect(colors.background)
        drawText(titleLay, topLeft = Offset(margin, margin))
        for ((series, lay, at) in items) {
            val mid = at.y + lay.size.height / 2f
            val dash = if (series.dashed) PathEffect.dashPathEffect(floatArrayOf(5f * s, 4f * s)) else null
            drawLine(Color(series.argb), Offset(at.x, mid), Offset(at.x + swatch, mid), 3.dp.toPx(), pathEffect = dash)
            drawText(lay, topLeft = Offset(at.x + swatch + gap, at.y))
        }
        inset(margin / 2, chartTop, margin / 2, height - chartTop - CMP_PNG_CHART_HEIGHT * s) {
            drawCompareChart(data, painter, colors, measurer, labelStyle, window, dbZoom)
        }
        drawText(noteLay, topLeft = Offset(margin, chartTop + CMP_PNG_CHART_HEIGHT * s + gap))
    }
    return bitmap
}

/** The drawn picture as PNG bytes: reading it back and compressing it takes long enough to keep off the window's thread. */
fun encodeBitmapPng(bitmap: ImageBitmap): ByteArray {
    val pixels = IntArray(bitmap.width * bitmap.height)
    bitmap.readPixels(pixels)
    return encodePng(bitmap.width, bitmap.height, pixels)
}

/** Opaque ARGB [pixels] as an 8-bit RGB PNG (the same on the PC and the phone). */
internal fun encodePng(width: Int, height: Int, pixels: IntArray): ByteArray {
    val body = ByteArrayOutputStream()
    DeflaterOutputStream(body).use { z ->
        val line = ByteArray(1 + width * 3)
        for (y in 0 until height) {
            var i = 1
            for (x in 0 until width) {
                val p = pixels[y * width + x]
                line[i++] = (p shr 16).toByte()
                line[i++] = (p shr 8).toByte()
                line[i++] = p.toByte()
            }
            z.write(line)
        }
    }
    val out = ByteArrayOutputStream()
    out.write(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10))
    fun int(to: ByteArrayOutputStream, v: Int) {
        to.write(v ushr 24); to.write(v ushr 16); to.write(v ushr 8); to.write(v)
    }
    fun chunk(type: String, data: ByteArray) {
        int(out, data.size)
        val name = type.encodeToByteArray()
        out.write(name)
        out.write(data)
        val crc = CRC32().apply { update(name); update(data) }
        int(out, crc.value.toInt())
    }
    val header = ByteArrayOutputStream()
    int(header, width)
    int(header, height)
    header.write(byteArrayOf(8, 2, 0, 0, 0))
    chunk("IHDR", header.toByteArray())
    chunk("IDAT", body.toByteArray())
    chunk("IEND", ByteArray(0))
    return out.toByteArray()
}
