package dev.shinyaigeek.openui.notification.internal

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import dev.shinyaigeek.openui.notification.plan.Chart
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Inks for one mode. The series hues are a fixed categorical order, checked for colour-blind separation. */
internal class ChartColors(val series: IntArray, val text: Int, val muted: Int, val grid: Int) {
    companion object {
        val LightSeries = hues(0x257DE0, 0xF47230, 0x00B894, 0xF2A600, 0xEE7FAC, 0x008A17, 0x6A4CE2, 0xEC4647)
        val DarkSeries = hues(0x338CED, 0xE76624, 0x00A888, 0xD28E05, 0xE24D8B, 0x0AAC23, 0x9887EF, 0xEB6263)
        private fun hues(vararg rgb: Int) = IntArray(rgb.size) { rgb[it] or (0xFF shl 24) }
    }
}

/**
 * Charts as bitmaps. RemoteViews has no canvas and no custom views, so a chart is painted here
 * with android.graphics and shipped to the shade as pixels. The painter is openui-glance's.
 */
internal class ChartPainter(private val width: Int, private val height: Int, private val density: Float, private val colors: ChartColors) {
    private val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    private val canvas = Canvas(bitmap)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2 * density; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND }
    private val grid = Paint().apply { color = colors.grid; strokeWidth = density }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colors.muted; textSize = 10 * density }
    // The shade's colour is not ours to know, so gaps are cut through to it instead of painted over.
    private val cut = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    private val Float.dp get() = this * density
    private fun ink(i: Int) = colors.series[i % colors.series.size]

    fun paint(chart: Chart): Bitmap {
        when (chart) {
            is Chart.Bars -> { val plot = legend(chart.series.map { it.name }); if (chart.horizontal) horizontalBars(chart, plot) else bars(chart, plot) }
            is Chart.Lines -> lines(chart, legend(chart.series.map { it.name }))
            is Chart.Radar -> radar(chart, legend(chart.series.map { it.name }))
            is Chart.Pie -> pie(chart, legend(chart.labels, always = true))
            is Chart.Radial -> radial(chart, legend(chart.labels, always = true))
            is Chart.StackedBar -> stackedBar(chart, legend(chart.labels, always = true))
            is Chart.Scatter -> scatter(chart, legend(chart.sets.map { it.name }))
        }
        return bitmap
    }

    /** Draws the legend along the bottom (one series needs none) and returns the area left for the plot. */
    private fun legend(names: List<String>, always: Boolean = false): RectF {
        val plot = RectF(0f, 4f.dp, width.toFloat(), height.toFloat())
        if (names.size < 2 && !always) return plot
        label.color = colors.text
        var x = 0f
        var y = height - 4f.dp
        val rows = ArrayList<List<Pair<Int, Float>>>()
        var row = ArrayList<Pair<Int, Float>>()
        names.take(colors.series.size).forEachIndexed { i, name ->
            val w = 14f.dp + label.measureText(name) + 10f.dp
            if (x + w > width && row.isNotEmpty()) { rows.add(row); row = ArrayList(); x = 0f }
            row.add(i to x)
            x += w
        }
        rows.add(row)
        y -= (rows.size - 1) * 14f.dp
        plot.bottom = y - 14f.dp
        for (r in rows) {
            for ((i, at) in r) {
                fill.color = ink(i)
                canvas.drawRoundRect(at, y - 8f.dp, at + 8f.dp, y, 2f.dp, 2f.dp, fill)
                canvas.drawText(names[i], at + 12f.dp, y, label)
            }
            y += 14f.dp
        }
        label.color = colors.muted
        return plot
    }

    /** The axis top: the smallest of 1, 2, 4, 5 or 10 times a power of ten that holds [max], so four ticks stay round. */
    private fun nice(max: Double): Double {
        if (max <= 0) return 1.0
        val mag = Math.pow(10.0, Math.floor(Math.log10(max)))
        return listOf(1.0, 2.0, 4.0, 5.0, 10.0).first { it * mag >= max } * mag
    }

    private fun short(v: Double): String = when {
        v >= 1e6 -> "${trim(v / 1e6)}M"
        v >= 1e3 -> "${trim(v / 1e3)}k"
        else -> trim(v)
    }

    private fun trim(v: Double) = if (v % 1.0 == 0.0) v.toLong().toString() else String.format("%.1f", v)

    /** The value axis with four grid lines; returns the plot area inside the axis labels. */
    private fun axes(plot: RectF, top: Double, labels: List<String>): RectF {
        val left = label.measureText(short(top)) + 6f.dp
        val inner = RectF(plot.left + left, plot.top + 6f.dp, plot.right, plot.bottom - 14f.dp)
        for (k in 0..4) {
            val y = inner.bottom - inner.height() * k / 4
            canvas.drawLine(inner.left, y, inner.right, y, grid)
            canvas.drawText(short(top * k / 4), plot.left, y + 3f.dp, label)
        }
        if (labels.isNotEmpty()) {
            val slot = inner.width() / labels.size
            // Labels that would collide are thinned, never shrunk or rotated.
            val every = (labels.maxOf { label.measureText(it) + 6f.dp } / slot).toInt() + 1
            labels.forEachIndexed { i, text ->
                if (i % every == 0) canvas.drawText(text, inner.left + slot * (i + 0.5f) - label.measureText(text) / 2, plot.bottom - 2f.dp, label)
            }
        }
        return inner
    }

    private fun bars(chart: Chart.Bars, plot: RectF) {
        val n = chart.labels.size.coerceAtLeast(1)
        val top = nice(if (chart.stacked) (0 until n).maxOf { i -> chart.series.sumOf { it.values.getOrElse(i) { 0.0 } } } else chart.series.maxOfOrNull { it.values.maxOrNull() ?: 0.0 } ?: 0.0)
        val inner = axes(plot, top, chart.labels)
        val slot = inner.width() / n
        val group = slot * 0.7f
        for (i in 0 until n) {
            val x0 = inner.left + slot * i + (slot - group) / 2
            var base = inner.bottom
            chart.series.forEachIndexed { s, series ->
                val h = (series.values.getOrElse(i) { 0.0 } / top).toFloat() * inner.height()
                fill.color = ink(s)
                if (chart.stacked) {
                    canvas.drawRect(x0, base - h + 2f, x0 + group, base, fill)
                    base -= h
                } else {
                    val w = group / chart.series.size
                    roundTop(RectF(x0 + w * s + 1f.dp, inner.bottom - h, x0 + w * (s + 1) - 1f.dp, inner.bottom))
                }
            }
        }
    }

    private fun roundTop(r: RectF) {
        val radius = min(4f.dp, r.width() / 2)
        canvas.drawPath(Path().apply { addRoundRect(r, floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f), Path.Direction.CW) }, fill)
    }

    private fun horizontalBars(chart: Chart.Bars, plot: RectF) {
        val n = chart.labels.size.coerceAtLeast(1)
        val top = nice(if (chart.stacked) (0 until n).maxOf { i -> chart.series.sumOf { it.values.getOrElse(i) { 0.0 } } } else chart.series.maxOfOrNull { it.values.maxOrNull() ?: 0.0 } ?: 0.0)
        val left = min(chart.labels.maxOfOrNull { label.measureText(it) } ?: 0f, width * 0.35f) + 6f.dp
        val slot = plot.height() / n
        val band = slot * 0.7f
        for (i in 0 until n) {
            val y0 = plot.top + slot * i + (slot - band) / 2
            canvas.drawText(chart.labels[i], 0f, y0 + band / 2 + 3f.dp, label)
            var base = left
            chart.series.forEachIndexed { s, series ->
                val v = series.values.getOrElse(i) { 0.0 }
                val w = (v / top).toFloat() * (width - left - 30f.dp)
                fill.color = ink(s)
                if (chart.stacked) {
                    canvas.drawRect(base, y0, base + w - 2f, y0 + band, fill)
                    base += w
                } else {
                    val h = band / chart.series.size
                    canvas.drawRoundRect(left, y0 + h * s + 1f, left + w, y0 + h * (s + 1) - 1f, 3f.dp, 3f.dp, fill)
                    if (chart.series.size == 1) canvas.drawText(short(v), left + w + 4f.dp, y0 + band / 2 + 3f.dp, label)
                }
            }
        }
    }

    private fun lines(chart: Chart.Lines, plot: RectF) {
        val n = chart.labels.size.coerceAtLeast(1)
        val top = nice(chart.series.maxOfOrNull { it.values.maxOrNull() ?: 0.0 } ?: 0.0)
        val inner = axes(plot, top, chart.labels)
        val slot = inner.width() / n
        chart.series.forEachIndexed { s, series ->
            val points = series.values.take(n).mapIndexed { i, v -> (inner.left + slot * (i + 0.5f)) to (inner.bottom - (v / top).toFloat() * inner.height()) }
            if (points.isEmpty()) return@forEachIndexed
            val path = Path().apply {
                moveTo(points[0].first, points[0].second)
                for (i in 1 until points.size) {
                    val (x0, y0) = points[i - 1]
                    val (x1, y1) = points[i]
                    when (chart.curve) {
                        "step" -> { lineTo(x1, y0); lineTo(x1, y1) }
                        "natural" -> cubicTo((x0 + x1) / 2, y0, (x0 + x1) / 2, y1, x1, y1)
                        else -> lineTo(x1, y1)
                    }
                }
            }
            if (chart.filled) {
                fill.color = ink(s)
                fill.alpha = 48
                canvas.drawPath(Path(path).apply { lineTo(points.last().first, inner.bottom); lineTo(points[0].first, inner.bottom); close() }, fill)
                fill.alpha = 255
            }
            stroke.color = ink(s)
            canvas.drawPath(path, stroke)
        }
    }

    private fun radar(chart: Chart.Radar, plot: RectF) {
        val n = chart.labels.size
        if (n < 3) return
        val cx = plot.centerX()
        val cy = plot.centerY()
        val radius = min(plot.width(), plot.height()) / 2 - 14f.dp
        val top = nice(chart.series.maxOfOrNull { it.values.maxOrNull() ?: 0.0 } ?: 0.0)
        fun at(i: Int, r: Float) = (cx + r * cos(-PI / 2 + 2 * PI * i / n).toFloat()) to (cy + r * sin(-PI / 2 + 2 * PI * i / n).toFloat())
        fun ring(r: (Int) -> Float) = Path().apply { for (i in 0 until n) at(i, r(i)).let { (x, y) -> if (i == 0) moveTo(x, y) else lineTo(x, y) }; close() }
        grid.style = Paint.Style.STROKE
        for (k in 1..3) canvas.drawPath(ring { radius * k / 3 }, grid)
        grid.style = Paint.Style.FILL
        chart.labels.forEachIndexed { i, text -> at(i, radius + 9f.dp).let { (x, y) -> canvas.drawText(text, (x - label.measureText(text) / 2).coerceIn(0f, width - label.measureText(text)), y + 3f.dp, label) } }
        chart.series.forEachIndexed { s, series ->
            val shape = ring { i -> (series.values.getOrElse(i) { 0.0 } / top).toFloat() * radius }
            fill.color = ink(s); fill.alpha = 40
            canvas.drawPath(shape, fill)
            fill.alpha = 255
            stroke.color = ink(s)
            canvas.drawPath(shape, stroke)
        }
    }

    private fun pie(chart: Chart.Pie, plot: RectF) {
        val total = chart.values.sum().takeIf { it > 0 } ?: return
        val sweepAll = if (chart.half) 180f else 360f
        val size = if (chart.half) min(plot.width(), plot.height() * 2) else min(plot.width(), plot.height())
        val box = RectF(plot.centerX() - size / 2, 0f, plot.centerX() + size / 2, size).apply { offset(0f, if (chart.half) plot.top + (plot.height() - size / 2) / 2 else plot.centerY() - size / 2) }
        var start = if (chart.half) 180f else -90f
        val gap = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = cut; style = Paint.Style.STROKE; strokeWidth = 2f.dp }
        chart.values.forEachIndexed { i, v ->
            val sweep = (v / total).toFloat() * sweepAll
            fill.color = ink(i)
            canvas.drawArc(box, start, sweep, true, fill)
            canvas.drawArc(box, start, sweep, true, gap)
            start += sweep
        }
        if (chart.donut) {
            canvas.drawCircle(box.centerX(), box.centerY(), size * 0.29f, Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = cut })
        }
    }

    private fun radial(chart: Chart.Radial, plot: RectF) {
        val top = chart.values.maxOrNull()?.takeIf { it > 0 } ?: return
        val size = min(plot.width(), plot.height())
        val band = (size / 2 - 8f.dp) / chart.values.size.coerceAtLeast(1)
        val arc = Paint(stroke).apply { strokeWidth = band - 2f.dp }
        chart.values.take(colors.series.size).forEachIndexed { i, v ->
            val r = size / 2 - band * (i + 0.5f)
            val box = RectF(plot.centerX() - r, plot.centerY() - r, plot.centerX() + r, plot.centerY() + r)
            arc.color = colors.grid
            canvas.drawArc(box, 0f, 360f, false, arc)
            arc.color = ink(i)
            canvas.drawArc(box, -90f, (v / top).toFloat() * 270f, false, arc)
        }
    }

    private fun stackedBar(chart: Chart.StackedBar, plot: RectF) {
        val total = chart.values.sum().takeIf { it > 0 } ?: return
        val bar = RectF(plot.left, plot.centerY() - 10f.dp, plot.right, plot.centerY() + 10f.dp)
        canvas.save()
        canvas.clipPath(Path().apply { addRoundRect(bar, 6f.dp, 6f.dp, Path.Direction.CW) })
        var x = bar.left
        chart.values.forEachIndexed { i, v ->
            val w = (v / total).toFloat() * bar.width()
            fill.color = ink(i)
            canvas.drawRect(x, bar.top, x + w - 2f.dp, bar.bottom, fill)
            x += w
        }
        canvas.restore()
    }

    private fun scatter(chart: Chart.Scatter, plot: RectF) {
        val all = chart.sets.flatMap { it.points }.ifEmpty { return }
        val xTop = nice(all.maxOf { it.first })
        val yTop = nice(all.maxOf { it.second })
        val zTop = all.mapNotNull { it.third }.maxOrNull()
        val inner = axes(plot, yTop, emptyList())
        for (k in 0..3) canvas.drawText(short(xTop * k / 3), (inner.left + inner.width() * k / 3 - if (k == 3) label.measureText(short(xTop)) else 0f), plot.bottom - 2f.dp, label)
        val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = cut; style = Paint.Style.STROKE; strokeWidth = 2f.dp }
        chart.sets.forEachIndexed { s, set ->
            fill.color = ink(s)
            for ((x, y, z) in set.points) {
                val r = if (z != null && zTop != null && zTop > 0) 4f.dp + 6f.dp * sqrt(z / zTop).toFloat() else 4f.dp
                val cx = inner.left + (x / xTop).toFloat() * inner.width()
                val cy = inner.bottom - (y / yTop).toFloat() * inner.height()
                canvas.drawCircle(cx, cy, r, fill)
                canvas.drawCircle(cx, cy, r, ring)
            }
        }
    }
}
