package dev.shinyaigeek.openui.notification.internal

import android.content.Context
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import dev.shinyaigeek.openui.notification.plan.Limits
import dev.shinyaigeek.openui.notification.plan.TextMeasure

/** Wrapping as the platform does it: the same line breaker a TextView in the shade will use. */
internal class PlatformTextMeasure(private val pxPerDp: Float) : TextMeasure {
    // Not named `density`: inside `apply` that name is TextPaint's own field, which is 1.
    private fun paint(sizeDp: Float) = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply { textSize = sizeDp * pxPerDp }

    override fun lineEnds(text: String, sizeDp: Float, widthDp: Float): IntArray {
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint(sizeDp), (widthDp * pxPerDp).toInt().coerceAtLeast(1))
            .setAlignment(Layout.Alignment.ALIGN_NORMAL).setIncludePad(false).build()
        return IntArray(layout.lineCount.coerceAtLeast(1)) { if (layout.lineCount == 0) text.length else layout.getLineEnd(it) }
    }

    override fun widthDp(text: String, sizeDp: Float): Float = paint(sizeDp).measureText(text) / pxPerDp
}

internal object DeviceLimits {
    /** The chrome around the content of an expanded notification: 100 dp on API 34, 120 dp on API 36, both on a 411 dp wide screen. */
    private const val ChromeDp = 120f

    fun of(context: Context): Limits {
        val configuration = context.resources.configuration
        val metrics = context.resources.displayMetrics
        return Limits.Default.copy(
            widthDp = minOf(Limits.Default.widthDp, configuration.screenWidthDp - ChromeDp),
            fontScale = configuration.fontScale,
            measure = PlatformTextMeasure(metrics.density),
        )
    }
}
