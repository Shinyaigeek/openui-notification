package dev.shinyaigeek.openui.notification.plan

/** Styled text as data: the characters, and which ranges are bold, italic, monospace or underlined. */
data class RichText(val text: String, val spans: List<Span> = emptyList()) {
    enum class Style { Bold, Italic, Code, Underline }

    data class Span(val start: Int, val end: Int, val style: Style)

    val isEmpty: Boolean get() = text.isEmpty()

    /** The first [length] characters, with the spans that still apply. */
    fun take(length: Int): RichText =
        if (length >= text.length) this
        else RichText(text.substring(0, length), spans.filter { it.start < length }.map { it.copy(end = minOf(it.end, length)) })

    operator fun plus(other: RichText): RichText =
        RichText(text + other.text, spans + other.spans.map { Span(it.start + text.length, it.end + text.length, it.style) })

    fun styled(style: Style): RichText = if (text.isEmpty()) this else copy(spans = spans + Span(0, text.length, style))

    companion object {
        val Empty = RichText("")

        fun plain(text: String) = RichText(text)
    }
}

/**
 * Markdown as [RichText]. A notification shows one run of text, not a document, so structure
 * becomes characters: a heading is a bold line, a list item starts with a bullet, a quote with a
 * bar. Tables and images are not Markdown a notification can hold; their source text stays.
 */
object Markdown {
    private val inline = Regex("""\*\*(.+?)\*\*|__(.+?)__|\*(.+?)\*|_(.+?)_|`(.+?)`|\[(.+?)]\((.+?)\)""")
    private val heading = Regex("""^(#{1,6})\s+(.*)""")
    private val bullet = Regex("""^(\s*)[-*+]\s+(.*)""")

    fun render(source: String): RichText {
        val text = StringBuilder()
        val spans = ArrayList<RichText.Span>()
        var fenced = false
        for (line in source.trim('\n').lines()) {
            if (line.trimStart().startsWith("```")) { fenced = !fenced; continue }
            if (text.isNotEmpty()) text.append('\n')
            val start = text.length
            if (fenced) {
                text.append(line)
                spans.add(RichText.Span(start, text.length, RichText.Style.Code))
                continue
            }
            val h = heading.find(line)
            val b = bullet.find(line)
            when {
                h != null -> { inline(h.groupValues[2], text, spans); spans.add(RichText.Span(start, text.length, RichText.Style.Bold)) }
                b != null -> { text.append(b.groupValues[1]).append("•  "); inline(b.groupValues[2], text, spans) }
                line.startsWith(">") -> { text.append("▎ "); inline(line.trimStart('>', ' '), text, spans); spans.add(RichText.Span(start, text.length, RichText.Style.Italic)) }
                else -> inline(line, text, spans)
            }
        }
        return RichText(text.toString(), spans.filter { it.end > it.start })
    }

    private fun inline(source: String, out: StringBuilder, spans: MutableList<RichText.Span>) {
        var last = 0
        for (m in inline.findAll(source)) {
            out.append(source, last, m.range.first)
            last = m.range.last + 1
            val g = m.groupValues
            val style = when {
                g[1].isNotEmpty() || g[2].isNotEmpty() -> RichText.Style.Bold
                g[3].isNotEmpty() || g[4].isNotEmpty() -> RichText.Style.Italic
                g[5].isNotEmpty() -> RichText.Style.Code
                else -> RichText.Style.Underline
            }
            val start = out.length
            out.append(g.subList(1, 7).first { it.isNotEmpty() })
            spans.add(RichText.Span(start, out.length, style))
        }
        out.append(source, last, source.length)
    }
}

/**
 * How text wraps. The lowering asks this how many lines a paragraph takes and where to cut it, so
 * the answer decides what fits a notification. On a device the adapter supplies a measure backed
 * by the platform's own line breaker; [Estimate] is the stand-in for a JVM.
 */
interface TextMeasure {
    /** The end offset of every line [text] wraps to in a column [widthDp] wide. [sizeDp] is the text size with the font scale already applied. Never empty. */
    fun lineEnds(text: String, sizeDp: Float, widthDp: Float): IntArray

    /** The width of [text] on one line, in dp. */
    fun widthDp(text: String, sizeDp: Float): Float

    fun lines(text: String, sizeDp: Float, widthDp: Float): Int = lineEnds(text, sizeDp, widthDp).size

    /**
     * Counts a full-width character (CJK, kana, full-width forms) as one em and anything else as
     * 0.55 em, and breaks at the last space when there is one. Right within a line or so for
     * Roboto; not a layout engine.
     */
    object Estimate : TextMeasure {
        private fun isWide(c: Char): Boolean = c.code in 0x1100..0x11FF || c.code in 0x2E80..0xA4CF || c.code in 0xAC00..0xD7A3 ||
            c.code in 0xF900..0xFAFF || c.code in 0xFE30..0xFE4F || c.code in 0xFF00..0xFF60 || c.code in 0xFFE0..0xFFE6

        private fun em(c: Char) = if (isWide(c)) 1f else 0.55f

        override fun widthDp(text: String, sizeDp: Float): Float = text.sumOf { em(it).toDouble() }.toFloat() * sizeDp

        override fun lineEnds(text: String, sizeDp: Float, widthDp: Float): IntArray {
            val ends = ArrayList<Int>()
            var width = 0f
            var lastSpace = -1
            var lineStart = 0
            var i = 0
            while (i < text.length) {
                val c = text[i]
                if (c == '\n') { ends.add(i + 1); width = 0f; lastSpace = -1; lineStart = i + 1; i++; continue }
                val w = sizeDp * em(c)
                if (width + w > widthDp && i > lineStart) {
                    val breakAt = if (lastSpace > lineStart && !isWide(c)) lastSpace + 1 else i
                    ends.add(breakAt)
                    lineStart = breakAt
                    lastSpace = -1
                    width = 0f
                    i = breakAt
                    continue
                }
                if (c == ' ') lastSpace = i
                width += w
                i++
            }
            if (lineStart < text.length || ends.isEmpty()) ends.add(text.length)
            return ends.toIntArray()
        }
    }
}
