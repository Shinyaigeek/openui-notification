package dev.shinyaigeek.openui.notification.plan

import com.openui.lang.ActionStep
import com.openui.lang.OpenUIActionPlanValue
import com.openui.lang.OpenUIValue
import dev.shinyaigeek.openui.notification.OpenUINotificationLibrary
import dev.shinyaigeek.openui.notification.runtime.Frame
import dev.shinyaigeek.openui.notification.runtime.Interaction
import dev.shinyaigeek.openui.notification.runtime.Node
import kotlin.math.floor

/** The exchange around the frame: what was said before it, and what the person said that is not answered yet. */
data class Dialogue(val turns: List<Message> = emptyList(), val pending: String? = null) {
    companion object {
        val None = Dialogue()
    }
}

/** What the host wants on every notification of a conversation, whatever the program says. */
data class Hints(
    /** The title when the program has no heading. */
    val title: String? = null,
    /** The label of a reply action that talks to the assistant, offered when the program asks for no input. Null offers none. */
    val freeReply: String? = null,
)

/**
 * Lowers one frame to the notification that shows it. Pure: the same frame, limits, dialogue and
 * hints give the same plan, and nothing here touches Android.
 */
fun OpenUINotificationLibrary.lower(
    frame: Frame,
    limits: Limits = Limits.Default,
    dialogue: Dialogue = Dialogue.None,
    hints: Hints = Hints(),
): NotificationPlan = Lowering(this, frame, limits, dialogue, hints).apply { frame.root?.let(::lower) }.plan()

/** A text or choice field as the lowering met it. */
internal class FieldEntry(
    val node: Node,
    val label: String,
    val input: ReplyInput,
    /** The value as the person would read it. Null: nothing entered and no default. */
    val shown: String?,
    val error: String?,
    val componentType: String?,
) {
    /** Fields and buttons of one form belong together; everything outside a form is one scope too. */
    val scope: String get() = node.form?.key.orEmpty()
    val open: Boolean get() = shown == null || error != null
}

internal class ButtonEntry(val node: Node, val label: String, val primary: Boolean, val gesture: Gesture) {
    val scope: String get() = node.form?.key.orEmpty()
}

/**
 * What a component's lowering writes into. A component says what it is (a heading, some text, a
 * field, buttons, a block) and the scope decides at the end where each thing goes: into the
 * title, the action row, the reply, or the body, and what does not fit.
 */
class Lowering internal constructor(
    private val library: OpenUINotificationLibrary,
    val frame: Frame,
    val limits: Limits,
    private val dialogue: Dialogue,
    private val hints: Hints,
) {
    val phase: Phase = when {
        frame.streaming -> Phase.Streaming
        dialogue.pending != null -> Phase.Thinking
        frame.loading -> Phase.Loading
        else -> Phase.Settled
    }

    /** False while nothing may be pressed: the answer is still arriving, or the assistant is working on the next one. */
    val interactive: Boolean get() = phase == Phase.Settled || phase == Phase.Loading

    private sealed interface Item {
        class Heading(val title: String?, val subtitle: String?) : Item
        class Blk(val block: Block) : Item
        class Field(val field: FieldEntry) : Item
        class Group(val buttons: List<ButtonEntry>) : Item
        class Columns(val cells: List<List<Item>>) : Item
    }

    private var items = ArrayList<Item>()
    private val omitted = LinkedHashMap<Omission.What, Int>()
    private var control: Pair<String, String?>? = null

    /** The field asked for in the body, as taps, because its options do not fit the chip row. */
    private var tapped: FieldEntry? = null

    // ---- What a component may say ----

    fun lower(node: Node) {
        val component = library.component(node.type) ?: return omit(Omission.What.Components)
        component.lower(this, node)
    }

    fun lowerAll(nodes: List<Node>) = nodes.forEach(::lower)

    /** A heading. The first one of the frame becomes the notification's title. */
    fun heading(title: String?, subtitle: String? = null) {
        if (!title.isNullOrBlank() || !subtitle.isNullOrBlank()) items.add(Item.Heading(title?.ifBlank { null }, subtitle?.ifBlank { null }))
    }

    fun text(text: RichText, size: Block.Size = Block.Size.Body) {
        if (text.text.isNotBlank()) items.add(Item.Blk(Block.Text(text, size, Unfitted)))
    }

    /** Any block. A `Text`, `Callout` or `Code` gets its `maxLines` when the body is fitted. */
    fun block(block: Block) {
        items.add(Item.Blk(block))
    }

    fun omit(what: Omission.What, count: Int = 1) {
        if (count > 0) omitted[what] = (omitted[what] ?: 0) + count
    }

    /** The gesture that dispatches [interaction], or null while nothing may be pressed. */
    fun gesture(interaction: Interaction): Gesture? = if (interactive) Gesture.Dispatch(interaction) else null

    /** Lowers [content] with [label] as the name of the field inside it (a `FormControl`). */
    fun labelled(label: String, hint: String?, content: () -> Unit) {
        control = label to hint
        try { content() } finally { control = null }
    }

    /** What a field is called: the label of the `FormControl` around it, else its own label, placeholder or name. */
    fun label(node: Node): String = control?.first ?: node.string("label") ?: node.string("placeholder") ?: node.string("name").orEmpty()

    /**
     * A field answered by a reply: free text, or one of a few options. [shown] is its value as the
     * person reads it, or null when there is none.
     */
    fun field(node: Node, input: ReplyInput, shown: String?, componentType: String? = null) {
        val label = label(node)
        val hinted = if (input is ReplyInput.Text && input.hint == null) ReplyInput.Text(control?.second ?: label) else input
        items.add(Item.Field(FieldEntry(node, label, hinted, shown?.ifEmpty { null }, node.fieldError, componentType)))
    }

    /** Buttons that belong together. They share the action row when they all fit it, else they are drawn in the body. */
    fun buttons(nodes: List<Node>) {
        val entries = nodes.mapNotNull { node ->
            val label = node.string("label")?.ifBlank { null } ?: return@mapNotNull null
            // As react-ui: only a primary button validates its form.
            val primary = (node.string("variant") ?: "primary") == "primary"
            val steps = (node.element.props["action"] as? OpenUIActionPlanValue)?.steps
            val link = (steps?.singleOrNull() as? ActionStep.OpenUrl)?.takeIf { it.url.startsWith("https://") || it.url.startsWith("http://") }
            ButtonEntry(node, label, primary, link?.let { Gesture.OpenUrl(it.url) } ?: Gesture.Dispatch(Interaction.Press(node.key, label, validate = primary)))
        }
        if (entries.isNotEmpty()) items.add(Item.Group(entries))
    }

    /** Children of a row: drawn as columns when there are two or three and each is plain content, else one under another. */
    fun sideBySide(children: List<Node>) {
        val outer = items
        val cells = children.map { child ->
            items = ArrayList()
            lower(child)
            items
        }
        items = outer
        val plain = cells.all { cell -> cell.isNotEmpty() && cell.all { it is Item.Heading || (it is Item.Blk && it.block !is Block.Columns && it.block !is Block.Table) } }
        if (children.size in 2..3 && plain) items.add(Item.Columns(cells)) else cells.forEach(items::addAll)
    }

    // ---- Putting the notification together ----

    private val fs get() = limits.fontScale

    private fun lines(text: String, sp: Float, width: Float) = limits.measure.lines(text, sp * fs, width)

    internal fun plan(): NotificationPlan {
        val all = flat(items)
        val fields = all.filterIsInstance<Item.Field>().map { it.field }
        val groups = all.filterIsInstance<Item.Group>()

        // The reply asks for the first field that still needs an answer. While nothing may be pressed the
        // field is known already, so the body is the same before and after the reply action appears.
        val asked = fields.firstOrNull { it.open }
        val target = asked?.takeIf { interactive }
        val lastOpen = target != null && fields.count { it.open && it.scope == target.scope } == 1
        val submit = if (lastOpen) groups.flatMap { it.buttons }.firstOrNull { it.primary && it.scope == target!!.scope && it.gesture is Gesture.Dispatch } else null
        val then = submit?.let { Interaction.Press(it.node.key, it.label, validate = true) }
        // The shade hides the chips that do not fit its one row, so a choice the row cannot hold whole is drawn
        // in the body as taps that answer and submit, and no reply is offered for it.
        tapped = target?.takeIf { (it.input as? ReplyInput.Choices)?.let(::chipsFit) == false }
        var reply = target?.takeIf { it !== tapped }?.let { field ->
            ReplyAction(submit?.label ?: field.label, field.input, ReplyTarget.Field(field.node.key, "value", field.componentType, then))
        }
        if (limits.actions == 0) reply = null

        // A group of buttons takes action slots only when the whole group fits; half a choice in the row reads as the whole choice.
        var slots = limits.actions - if (reply == null) 0 else 1
        val taps = ArrayList<TapAction>()
        val inRow = HashSet<Item.Group>()
        if (interactive) for (group in groups) {
            val buttons = group.buttons.filter { it !== submit }
            if (buttons.size > slots) continue
            buttons.forEach { taps.add(TapAction(it.label, it.gesture)) }
            slots -= buttons.size
            inRow.add(group)
        }
        // The host's free reply takes a slot only when the program left one: what the answer offers comes first.
        if (reply == null && phase == Phase.Settled && hints.freeReply != null && slots > 0) {
            reply = ReplyAction(hints.freeReply, ReplyInput.Text(null), ReplyTarget.Assistant)
        }
        val actions = Actions(reply, taps)

        // The first heading is the title wherever the body ends up.
        val titled = items.firstOrNull { it is Item.Heading && it.title != null } as Item.Heading?
        val title = (titled?.title ?: hints.title)?.let(::oneLine)

        fun keep(item: Item): Boolean = when (item) {
            is Item.Group -> interactive && item !in inRow && item.buttons.any { it !== submit }
            // The field being asked for is drawn by its reply action; a row for it would only repeat the label.
            is Item.Field -> item.field === tapped || !(item.field === asked && item.field.shown == null && item.field.error == null)
            else -> true
        }
        val rest = items.filter { it !== titled && keep(it) }
        val drawn = rest.flatMap { blocksOf(it, submit, ::keep, then) }
        // An answered field among nothing but text is a line of that text ("Name: Mika"): the notification
        // keeps a system template, and does not change shape because one field was filled in.
        val lines = drawn.all { it is Block.Text || (it is Block.Field && it.value != null && it.error == null) }
        val blocks = if (!lines) drawn else drawn.map { if (it is Block.Field) Block.Text(RichText.plain("${it.label}: ${it.value}"), Block.Size.Body, Unfitted) else it }

        val prose = blocks.takeIf { list -> list.all { it is Block.Text } }?.map { it as Block.Text }
        val firstLine = prose?.firstOrNull()?.text?.text ?: (blocks.firstOrNull { it is Block.Text } as Block.Text?)?.text?.text
        val text = (titled?.subtitle ?: firstLine?.lineSequence()?.firstOrNull { it.isNotBlank() })?.let(::oneLine)

        val picture = blocks.singleOrNull { it is Block.Image } as Block.Image?
        val around = blocks.filter { it !== picture }
        val steps = blocks.singleOrNull() as? Block.Steps
        val body: Body = when {
            blocks.isEmpty() -> if (dialogue.turns.isNotEmpty() || dialogue.pending != null) messaging(null) else Body.None
            prose != null -> {
                // Expanded, the big text replaces the collapsed line, so the subtitle that line showed leads it.
                val lead = listOfNotNull(titled?.subtitle?.let(RichText::plain))
                val joined = (lead + prose.map { if (it.size == Block.Size.Title) it.text.styled(RichText.Style.Bold) else it.text }).reduce { a, b -> a + RichText.plain("\n") + b }
                if (dialogue.turns.isNotEmpty() || dialogue.pending != null) messaging(joined.text) else Body.BigText(cut(joined, limits.bigTextLines))
            }
            steps != null -> {
                val room = if (actions.size > 0) limits.inboxLinesWithActions else limits.inboxLines
                omit(Omission.What.Rows, steps.steps.size - room)
                Body.Inbox(steps.steps.take(room).mapIndexed { i, step ->
                    RichText.plain("${i + 1}. ${step.title}").styled(RichText.Style.Bold) + RichText.plain(step.detail?.let { "  $it" }.orEmpty())
                })
            }
            picture != null && around.all { it is Block.Text } && around.sumOf { (it as Block.Text).text.text.length } <= CaptionChars ->
                Body.BigPicture(picture.picture, around.joinToString(" ") { (it as Block.Text).text.text }.ifBlank { null })
            else -> {
                val heading = titled?.let { blocksOf(it, submit, ::keep) }.orEmpty()
                var budget = limits.heightDp
                if (actions.size > 0) budget -= limits.actionRowDp
                if (dialogue.pending != null) budget -= Metrics.SaidRow * fs
                if (phase != Phase.Settled) budget -= Metrics.BusyRow
                Body.Custom(fit(heading + blocks, budget, limits.widthDp, top = true))
            }
        }
        return NotificationPlan(
            title = title,
            text = text,
            body = body,
            phase = phase,
            said = dialogue.pending.takeIf { phase == Phase.Thinking },
            actions = actions,
            omissions = omitted.map { Omission(it.key, it.value) },
        )
    }

    private fun flat(list: List<Item>): List<Item> = list.flatMap { if (it is Item.Columns) it.cells.flatten() else listOf(it) }

    private fun oneLine(text: String): String = text.trim().replace('\n', ' ').let { if (it.length > limits.lineChars) it.take(limits.lineChars - 1) + "…" else it }

    private fun messaging(answer: String?): Body.Messaging {
        val messages = dialogue.turns + listOfNotNull(answer?.let { Message(false, it) }, dialogue.pending?.let { Message(true, it) })
        return Body.Messaging(messages.takeLast(limits.messages))
    }

    /** Whether every option fits the one row of chips: the shade does not wrap them, it hides the ones that do not fit. */
    private fun chipsFit(input: ReplyInput.Choices): Boolean =
        input.options.size <= limits.choices &&
            input.options.sumOf { (limits.measure.widthDp(it.label, Metrics.ChipSp * fs) + Metrics.ChipChrome).toDouble() } <= limits.widthDp

    /** The options of [field] as rows of taps, as many to a row as fit their equal share of the width. */
    private fun optionTaps(field: FieldEntry, then: Interaction.Press?): List<Block> {
        val options = (field.input as ReplyInput.Choices).options
        fun width(option: ReplyInput.Option) = limits.measure.widthDp(option.label, Metrics.TapSp * fs) + Metrics.TapChrome
        val rows = ArrayList<MutableList<ReplyInput.Option>>()
        for (option in options) {
            val row = rows.lastOrNull()
            val shared = row?.let { (it + option).maxOf(::width) * (it.size + 1) }
            if (row != null && row.size < ButtonsPerRow && shared!! <= limits.widthDp) row.add(option) else rows.add(mutableListOf(option))
        }
        val label = listOf(Block.Text(RichText.plain(field.label), Block.Size.Small, Unfitted))
        return label + rows.map { row ->
            Block.Taps(row.map { option ->
                val answer = Interaction.SetField(field.node.key, OpenUIValue.of(option.value), "value", field.componentType)
                Block.Taps.Tap(option.label, gesture = Gesture.Dispatch(listOfNotNull(answer, then)))
            }, Block.Taps.Style.Buttons)
        }
    }

    private fun blocksOf(item: Item, submit: ButtonEntry?, keep: (Item) -> Boolean, then: Interaction.Press? = null): List<Block> = when (item) {
        is Item.Heading -> listOfNotNull(
            item.title?.let { Block.Text(RichText.plain(it).styled(RichText.Style.Bold), Block.Size.Title, Unfitted) },
            item.subtitle?.let { Block.Text(RichText.plain(it), Block.Size.Small, Unfitted) },
        )
        is Item.Blk -> listOf(item.block)
        is Item.Field -> if (item.field === tapped) optionTaps(item.field, then) else listOf(Block.Field(item.field.label, item.field.shown, item.field.error))
        is Item.Group -> item.buttons.filter { it !== submit }.chunked(ButtonsPerRow).map { row ->
            Block.Taps(row.map { Block.Taps.Tap(it.label, gesture = it.gesture) }, Block.Taps.Style.Buttons)
        }
        is Item.Columns -> {
            val cells = item.cells.map { cell -> cell.filter(keep).flatMap { blocksOf(it, submit, keep) } }
            if (cells.all { it.isNotEmpty() }) listOf(Block.Columns(cells)) else cells.flatten()
        }
    }

    /** [text] cut to [maxLines] lines as the measure wraps it, with an ellipsis when something was cut. */
    private fun cut(text: RichText, maxLines: Int): RichText {
        val ends = limits.measure.lineEnds(text.text, Metrics.sp(Block.Size.Body) * fs, limits.widthDp)
        if (ends.size <= maxLines) return text
        omit(Omission.What.Lines, ends.size - maxLines)
        val kept = text.take(ends[maxLines - 1])
        return RichText(kept.text.trimEnd().dropLast(1) + "…", kept.spans.map { it.copy(end = minOf(it.end, kept.text.trimEnd().length)) }.filter { it.end > it.start })
    }

    // ---- Fitting a custom body ----

    private class Fitted(val block: Block, val height: Float, val cut: Boolean = false)

    /** Blocks from the top until the height is used up. What follows the last one that fits is counted, not drawn. */
    private fun fit(blocks: List<Block>, budget: Float, width: Float, top: Boolean): List<Block> {
        val out = ArrayList<Block>()
        var left = budget
        for ((i, block) in blocks.withIndex()) {
            val fitted = fitBlock(block, left, width, top)
            if (fitted == null) {
                if (top) omit(Omission.What.Blocks, blocks.size - i)
                break
            }
            out.add(fitted.block)
            left -= fitted.height
            if (fitted.cut) {
                if (top) omit(Omission.What.Blocks, blocks.size - i - 1)
                break
            }
        }
        return out
    }

    private fun fitBlock(block: Block, left: Float, width: Float, top: Boolean): Fitted? {
        fun flow(text: String, sp: Float, lineHeight: Float, chrome: Float, inner: Float, mono: Boolean = false, withLines: (Int) -> Block): Fitted? {
            // Monospace needs no measuring: every character is 0.6 em wide, so a line holds a known number of them.
            val columns = floor(inner / (0.6f * sp * fs)).toInt().coerceAtLeast(1)
            val natural = if (mono) text.lineSequence().sumOf { maxOf(1, (it.length + columns - 1) / columns) } else lines(text, sp, inner)
            // A cell of a row shows a few lines at most: three columns of long text are not a row any more.
            val room = minOf(floor((left - chrome) / (lineHeight * fs)).toInt(), if (top) Int.MAX_VALUE else CellLines)
            if (room < 1) return null
            val shown = minOf(natural, room)
            if (shown < natural && top) omit(Omission.What.Lines, natural - shown)
            return Fitted(withLines(shown), shown * lineHeight * fs + chrome, cut = shown < natural && top)
        }
        return when (block) {
            is Block.Text -> flow(block.text.text, Metrics.sp(block.size), Metrics.lineHeight(block.size), Metrics.Gap, width) { block.copy(maxLines = it) }
            is Block.Callout -> flow(
                block.text.text, Metrics.CalloutSp, Metrics.CalloutLine,
                2 * Metrics.CalloutPad + Metrics.Gap + (if (block.title == null) 0f else Metrics.CalloutLine * fs), width - 2 * Metrics.CalloutPad,
            ) { block.copy(maxLines = it) }
            is Block.Code -> flow(block.text, Metrics.CodeSp, Metrics.CodeLine, 2 * Metrics.CodePad + Metrics.Gap, width - 2 * Metrics.CodePad, mono = true) { block.copy(maxLines = it) }
            is Block.Table -> {
                val room = floor((left - Metrics.TableHeader * fs - Metrics.Gap) / (Metrics.TableRow * fs)).toInt()
                if (room < 1) return null
                if (top) omit(Omission.What.Rows, block.rows.size - room)
                val rows = block.rows.take(room)
                Fitted(block.copy(rows = rows), Metrics.TableHeader * fs + rows.size * Metrics.TableRow * fs + Metrics.Gap, cut = rows.size < block.rows.size)
            }
            is Block.Steps -> {
                val shown = ArrayList<Block.Steps.Step>()
                var height = Metrics.Gap
                for (step in block.steps) {
                    val h = (Metrics.StepTitle + if (step.detail == null) 0f else Metrics.DetailRow) * fs + Metrics.StepGap
                    if (height + h > left) break
                    shown.add(step)
                    height += h
                }
                if (shown.isEmpty()) return null
                if (top) omit(Omission.What.Rows, block.steps.size - shown.size)
                Fitted(Block.Steps(shown), height, cut = shown.size < block.steps.size)
            }
            is Block.Tags -> {
                var used = 0f
                val shown = block.tags.takeWhile { tag ->
                    used += limits.measure.widthDp(tag.text, Metrics.TagSp * fs) + Metrics.TagChrome
                    used <= width
                }.ifEmpty { block.tags.take(1) }
                val tags = if (shown.size < block.tags.size) shown.dropLast(1) + Block.Tags.Tag("+${block.tags.size - shown.size + 1}") else shown
                whole(Block.Tags(tags), Metrics.TagRow * fs + Metrics.Gap, left)
            }
            is Block.Columns -> {
                val cellWidth = (width - Metrics.ColumnGap * block.cells.size) / block.cells.size
                val cells = block.cells.map { fit(it, left, cellWidth, top = false) }
                if (cells.any { it.isEmpty() }) return null
                Fitted(Block.Columns(cells), cells.maxOf { cell -> cell.sumOf { heightOf(it, cellWidth).toDouble() } }.toFloat())
            }
            else -> whole(block, heightOf(block, width), left)
        }
    }

    private fun whole(block: Block, height: Float, left: Float): Fitted? = if (height > left) null else Fitted(block, height)

    /** The height of a block that is already fitted. */
    private fun heightOf(block: Block, width: Float): Float = when (block) {
        is Block.Text -> block.maxLines * Metrics.lineHeight(block.size) * fs + Metrics.Gap
        is Block.Callout -> (block.maxLines + if (block.title == null) 0 else 1) * Metrics.CalloutLine * fs + 2 * Metrics.CalloutPad + Metrics.Gap
        is Block.Code -> block.maxLines * Metrics.CodeLine * fs + 2 * Metrics.CodePad + Metrics.Gap
        is Block.Tags -> Metrics.TagRow * fs + Metrics.Gap
        is Block.Steps -> block.steps.sumOf { ((Metrics.StepTitle + if (it.detail == null) 0f else Metrics.DetailRow) * fs + Metrics.StepGap).toDouble() }.toFloat() + Metrics.Gap
        is Block.Table -> (Metrics.TableHeader + block.rows.size * Metrics.TableRow) * fs + Metrics.Gap
        is Block.Image -> block.heightDp + Metrics.Gap
        Block.Rule -> Metrics.Rule
        is Block.Columns -> block.cells.maxOf { cell -> cell.sumOf { heightOf(it, width).toDouble() } }.toFloat()
        is Block.Field -> (Metrics.FieldRow + if (block.error == null) 0f else Metrics.ErrorRow) * fs + Metrics.Gap
        is Block.Toggle -> (Metrics.ToggleRow + if (block.detail == null) 0f else Metrics.DetailRow) * fs
        is Block.Stepper -> Metrics.FieldRow * fs + Metrics.StepperBar + Metrics.Gap
        is Block.Taps -> Metrics.TapRow * fs + Metrics.Gap
    }

    internal companion object {
        /** `maxLines` of a flowing block before the body is fitted. */
        const val Unfitted = Int.MAX_VALUE
        const val CellLines = 3
        const val ButtonsPerRow = 3
        /** Text around a picture, up to this length, rides as the caption of a `BigPictureStyle`. More than that needs a custom body. */
        const val CaptionChars = 100
    }
}
