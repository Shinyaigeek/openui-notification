package dev.shinyaigeek.openui.notification.plan

import com.openui.lang.OpenUIArray
import com.openui.lang.OpenUIObject
import com.openui.lang.OpenUIValue
import dev.shinyaigeek.openui.notification.NotificationComponent
import dev.shinyaigeek.openui.notification.runtime.Interaction
import dev.shinyaigeek.openui.notification.runtime.Node
import dev.shinyaigeek.openui.notification.runtime.Role

private fun tone(variant: String?): Tone = when (variant) {
    "info" -> Tone.Info
    "success" -> Tone.Success
    "warning" -> Tone.Warning
    "error", "danger" -> Tone.Danger
    else -> Tone.Neutral
}

/** What a component says when only words are wanted: a table cell, a caption. */
private fun Node.words(): String = listOf("text", "label", "title", "trigger", "textMarkdown").firstNotNullOfOrNull { string(it) }.orEmpty()

private fun row(lowering: Lowering, node: Node) = with(lowering) {
    val children = node.children("children")
    if (node.string("direction") == "row") sideBySide(children) else lowerAll(children)
}

private val Layout = listOf(
    NotificationComponent("Stack") { node -> row(this, node) },
    // The shade already frames the notification; a card inside it is its content and nothing more.
    NotificationComponent("Card") { node -> row(this, node) },
    NotificationComponent("Separator") { block(Block.Rule) },
    NotificationComponent("Tabs") { node ->
        val tabs = node.children("items")
        val open = tabs.firstOrNull { it.string("value") == node.view } ?: tabs.firstOrNull() ?: return@NotificationComponent
        block(Block.Taps(tabs.map { tab ->
            Block.Taps.Tap(tab.string("trigger").orEmpty(), tab === open, gesture(Interaction.SetView(node.key, tab.string("value"))))
        }, Block.Taps.Style.Tabs))
        lowerAll(open.children("content"))
    },
    NotificationComponent("TabItem") {},
    NotificationComponent("Accordion") { node ->
        for (item in node.children("items")) {
            val open = item.string("value") == node.view
            val toggle = gesture(Interaction.SetView(node.key, if (open) null else item.string("value")))
            block(Block.Taps(listOf(Block.Taps.Tap(item.string("trigger").orEmpty(), open, toggle)), Block.Taps.Style.Disclosure))
            if (open) lowerAll(item.children("content"))
        }
    },
    NotificationComponent("AccordionItem") {},
    NotificationComponent("Carousel") { node ->
        // The shade owns the sideways swipe (it dismisses the notification), so pages turn by tap.
        val pages = node.items("children")
        if (pages.isEmpty()) return@NotificationComponent
        val at = (node.view?.toIntOrNull() ?: 0).coerceIn(0, pages.size - 1)
        (pages[at] as? OpenUIArray)?.items?.forEachIndexed { i, child -> node.at(child, "children.$at.$i")?.let(::lower) }
        if (pages.size > 1) block(Block.Taps(listOf(
            Block.Taps.Tap("‹", gesture = gesture(Interaction.SetView(node.key, ((at + pages.size - 1) % pages.size).toString()))),
            Block.Taps.Tap("${at + 1} / ${pages.size}", gesture = null),
            Block.Taps.Tap("›", gesture = gesture(Interaction.SetView(node.key, ((at + 1) % pages.size).toString()))),
        ), Block.Taps.Style.Pager))
    },
    NotificationComponent("Modal") { node ->
        // A notification has no layer above itself: an open modal is content, with a way to close it.
        if (node.fieldValue("open")?.boolOrNull() != true) return@NotificationComponent
        text(RichText.plain(node.string("title").orEmpty()).styled(RichText.Style.Bold), Block.Size.Title)
        lowerAll(node.children("children"))
        block(Block.Taps(listOf(Block.Taps.Tap("✕", gesture = gesture(Interaction.SetField(node.key, OpenUIValue.of(false), "open")))), Block.Taps.Style.Buttons))
    },
)

private fun markdown(lowering: Lowering, source: String) {
    // A document that opens with a heading names itself: that line is a title, not body text.
    val first = source.trimStart('\n').lineSequence().firstOrNull().orEmpty()
    val heading = Regex("""^#{1,6}\s+(.*)""").find(first)
    if (heading == null) return lowering.text(Markdown.render(source))
    lowering.heading(Markdown.render(heading.groupValues[1]).text)
    lowering.text(Markdown.render(source.trimStart('\n').substringAfter('\n', "")))
}

private val Content = listOf(
    NotificationComponent("CardHeader") { node -> heading(node.string("title"), node.string("subtitle")) },
    NotificationComponent("TextContent") { node ->
        val text = Markdown.render(node.string("text").orEmpty())
        when (node.string("size")) {
            "small" -> text(text, Block.Size.Small)
            "large" -> text(text, Block.Size.Large)
            "small-heavy" -> text(text.styled(RichText.Style.Bold), Block.Size.Small)
            "large-heavy" -> text(text.styled(RichText.Style.Bold), Block.Size.Large)
            else -> text(text)
        }
    },
    NotificationComponent("Label") { node -> text(RichText.plain(node.string("text").orEmpty()).styled(RichText.Style.Bold)) },
    NotificationComponent("MarkDownRenderer") { node -> markdown(this, node.string("textMarkdown").orEmpty()) },
    NotificationComponent("Callout") { node ->
        // react-ui hides a bound Callout on a timer. Here it shows for as long as its binding is true.
        if (node.element.props["visible"] != null && node.fieldValue("visible")?.boolOrNull() != true) return@NotificationComponent
        block(Block.Callout(tone(node.string("variant")), node.string("title"), Markdown.render(node.string("description").orEmpty()), Lowering.Unfitted))
    },
    NotificationComponent("TextCallout") { node ->
        block(Block.Callout(tone(node.string("variant")), node.string("title"), Markdown.render(node.string("description").orEmpty()), Lowering.Unfitted))
    },
    NotificationComponent("CodeBlock") { node -> block(Block.Code(node.string("codeString").orEmpty().trimEnd('\n'), Lowering.Unfitted)) },
    NotificationComponent("Image") { node -> picture(this, node.string("src"), node.string("alt")) },
    NotificationComponent("ImageBlock") { node -> picture(this, node.string("src"), node.string("alt")) },
    NotificationComponent("ImageGallery") { node ->
        val images = node.items("images").filterIsInstance<OpenUIObject>()
        images.firstOrNull()?.let { picture(this, it["src"]?.stringOrNull(), it["alt"]?.stringOrNull()) }
        omit(Omission.What.Pictures, images.size - 1)
    },
    NotificationComponent("Tag") { node -> block(Block.Tags(listOf(Block.Tags.Tag(node.string("text").orEmpty(), tone(node.string("variant")))))) },
    NotificationComponent("TagBlock") { node ->
        val tags = node.items("tags").mapNotNull { it.stringOrNull() }
        if (tags.isNotEmpty()) block(Block.Tags(tags.map { Block.Tags.Tag(it) }))
    },
    NotificationComponent("Steps") { node ->
        val steps = node.children("items").map { Block.Steps.Step(it.string("title").orEmpty(), it.string("details")?.ifBlank { null }) }
        if (steps.isNotEmpty()) block(Block.Steps(steps))
    },
    NotificationComponent("StepsItem") {},
    NotificationComponent("Table") { node ->
        val all = node.children("columns")
        val columns = all.take(limits.tableColumns)
        omit(Omission.What.Columns, all.size - columns.size)
        val count = columns.maxOfOrNull { it.items("data").size } ?: 0
        val rows = (0 until minOf(count, limits.tableRows)).map { r ->
            columns.map { column ->
                val cell = column.items("data").getOrNull(r)
                column.at(cell, "data.$r")?.words() ?: cell?.takeUnless { it.isNull }?.toJsString().orEmpty()
            }
        }
        omit(Omission.What.Rows, count - rows.size)
        if (columns.isNotEmpty()) block(Block.Table(columns.map { it.string("label").orEmpty() }, rows, columns.map { it.string("type") == "number" }))
    },
    NotificationComponent("Col") {},
)

private const val PictureDp = 120

private fun picture(lowering: Lowering, src: String?, alt: String?) {
    if (src.isNullOrBlank()) lowering.text(RichText.plain(alt.orEmpty()), Block.Size.Small)
    else lowering.block(Block.Image(Picture.Image(src, alt?.ifBlank { null }), PictureDp))
}

private fun strings(node: Node, prop: String) = node.items(prop).map { it.takeUnless(OpenUIValue::isNull)?.toJsString().orEmpty() }
private fun numbers(node: Node, prop: String) = node.items(prop).map { it.numberOrNull() ?: 0.0 }
private fun series(node: Node) = node.children("series").map { Chart.Series(it.string("category").orEmpty(), numbers(it, "values")) }

/** A chart is a painted picture. Its caption for a screen reader is its kind and its categories. */
private fun chart(lowering: Lowering, node: Node, heightDp: Int, chart: Chart, names: List<String>) {
    val axes = listOfNotNull(node.string("xLabel"), node.string("yLabel")).joinToString(" · ")
    lowering.block(Block.Image(Picture.Drawn(chart, (listOf(node.type) + names.take(6)).joinToString(", ")), heightDp))
    if (axes.isNotEmpty()) lowering.text(RichText.plain(axes), Block.Size.Small)
}

private val Charts = listOf(
    NotificationComponent("BarChart") { node ->
        chart(this, node, PictureDp, Chart.Bars(strings(node, "labels"), series(node), node.string("variant") == "stacked", horizontal = false), strings(node, "labels"))
    },
    NotificationComponent("HorizontalBarChart") { node ->
        val labels = strings(node, "labels")
        chart(this, node, (40 + labels.size * 20).coerceAtMost(160), Chart.Bars(labels, series(node), node.string("variant") == "stacked", horizontal = true), labels)
    },
    NotificationComponent("LineChart") { node ->
        chart(this, node, PictureDp, Chart.Lines(strings(node, "labels"), series(node), node.string("variant") ?: "linear", filled = false), strings(node, "labels"))
    },
    NotificationComponent("AreaChart") { node ->
        chart(this, node, PictureDp, Chart.Lines(strings(node, "labels"), series(node), node.string("variant") ?: "linear", filled = true), strings(node, "labels"))
    },
    NotificationComponent("RadarChart") { node -> chart(this, node, 150, Chart.Radar(strings(node, "labels"), series(node)), strings(node, "labels")) },
    NotificationComponent("PieChart") { node ->
        val labels = strings(node, "labels")
        chart(this, node, 130, Chart.Pie(labels, numbers(node, "values"), node.string("variant") == "donut", node.string("appearance") == "semiCircular"), labels)
    },
    NotificationComponent("RadialChart") { node -> chart(this, node, 130, Chart.Radial(strings(node, "labels"), numbers(node, "values")), strings(node, "labels")) },
    NotificationComponent("SingleStackedBarChart") { node ->
        chart(this, node, 60, Chart.StackedBar(strings(node, "labels"), numbers(node, "values")), strings(node, "labels"))
    },
    NotificationComponent("ScatterChart") { node ->
        val sets = node.children("datasets").map { set ->
            Chart.Dots(set.string("name").orEmpty(), set.children("points").map { Triple(it.number("x") ?: 0.0, it.number("y") ?: 0.0, it.number("z")) })
        }
        chart(this, node, 140, Chart.Scatter(sets), sets.map { it.name })
    },
    NotificationComponent("Series") {},
    NotificationComponent("Slice") {},
    NotificationComponent("ScatterSeries") {},
    NotificationComponent("Point") {},
)

private fun toggles(lowering: Lowering, group: Node, kind: Block.Toggle.Kind) = with(lowering) {
    val value = group.fieldValue() as? OpenUIObject
    for (item in group.children("items")) {
        val name = item.string("name").orEmpty()
        val on = value?.get(name)?.boolOrNull() ?: (item.bool("defaultChecked") == true)
        block(Block.Toggle(
            item.string("label") ?: name, item.string("description")?.ifBlank { null }, kind, on,
            gesture(Interaction.SetFieldEntry(group.key, name, OpenUIValue.of(!on))),
        ))
    }
}

private fun options(node: Node) = node.children("items").map { ReplyInput.Option(it.string("label") ?: it.string("value").orEmpty(), it.string("value").orEmpty()) }

private fun choice(lowering: Lowering, node: Node, stored: String?) {
    val options = options(node)
    if (options.isEmpty()) return
    lowering.field(node, ReplyInput.Choices(options), options.firstOrNull { it.value == stored }?.label ?: stored)
}

private val Forms = listOf(
    NotificationComponent("Form", Role.Form) { node ->
        lowerAll(node.children("fields"))
        node.child("buttons")?.let(::lower)
    },
    NotificationComponent("FormControl") { node -> labelled(node.string("label").orEmpty(), node.string("hint")) { node.child("input")?.let(::lower) } },
    NotificationComponent("Input", Role.Field) { node ->
        val value = node.fieldValue()?.toJsString()
        field(node, ReplyInput.Text(node.string("placeholder")), if (node.string("type") == "password") value?.let { "•".repeat(it.length) } else value, "input")
    },
    NotificationComponent("TextArea", Role.Field) { node -> field(node, ReplyInput.Text(node.string("placeholder")), node.fieldValue()?.toJsString(), "textarea") },
    NotificationComponent("Select", Role.Field) { node -> choice(this, node, node.fieldValue()?.stringOrNull()) },
    NotificationComponent("SelectItem") {},
    NotificationComponent("RadioGroup", Role.Field) { node -> choice(this, node, node.fieldValue()?.stringOrNull() ?: node.string("defaultValue")) },
    NotificationComponent("RadioItem") {},
    NotificationComponent("DatePicker", Role.Field) { node ->
        // No picker opens from the shade, and a date typed as free text would be stored unchecked. Left to the app.
        omit(Omission.What.Fields)
        val value = node.fieldValue()
        val shown = (value as? OpenUIObject)?.let { "${it["from"]?.stringOrNull()} → ${it["to"]?.stringOrNull()}" } ?: value?.stringOrNull()?.ifBlank { null }
        if (shown != null || node.fieldError != null) block(Block.Field(label(node), shown, node.fieldError))
    },
    NotificationComponent("Slider", Role.Field) { node ->
        val min = node.number("min") ?: 0.0
        val max = node.number("max") ?: 100.0
        val step = node.number("step")?.takeIf { it > 0 } ?: ((max - min) / 10)
        val value = ((node.fieldValue() ?: node["defaultValue"]) as? OpenUIArray)?.items?.getOrNull(0)?.numberOrNull() ?: min
        fun to(next: Double) = gesture(Interaction.SetField(node.key, OpenUIArray(listOf(OpenUIValue.of(next.coerceIn(min, max))))))
        block(Block.Stepper(
            node.string("label") ?: node.string("name").orEmpty(), OpenUIValue.of(value).toJsString(),
            if (max > min) ((value - min) / (max - min)).toFloat().coerceIn(0f, 1f) else 0f, to(value - step), to(value + step),
        ))
    },
    NotificationComponent("CheckBoxGroup", Role.Field) { node -> toggles(this, node, Block.Toggle.Kind.Check) },
    NotificationComponent("CheckBoxItem") {},
    NotificationComponent("SwitchGroup", Role.Field) { node -> toggles(this, node, Block.Toggle.Kind.Switch) },
    NotificationComponent("SwitchItem") {},
    NotificationComponent("Button") { node -> buttons(listOf(node)) },
    NotificationComponent("Buttons") { node -> buttons(node.children("buttons")) },
)

internal val DefaultComponents: List<NotificationComponent> = Layout + Content + Charts + Forms
