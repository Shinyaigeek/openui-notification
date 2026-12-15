package dev.shinyaigeek.openui.notification.plan

import com.openui.lang.OpenUIObject
import com.openui.lang.OpenUIValue
import dev.shinyaigeek.openui.notification.OpenUINotificationLibrary
import dev.shinyaigeek.openui.notification.runtime.ActionEvent
import dev.shinyaigeek.openui.notification.runtime.Interaction
import dev.shinyaigeek.openui.notification.runtime.OpenUISession
import dev.shinyaigeek.openui.notification.runtime.ToolProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What a notification shows for a program, asserted on the plan and nothing else. Where a test
 * presses or replies, it sends the plan's own gestures through the session, the way the receiver does.
 */
class LoweringTest {
    private val library = OpenUINotificationLibrary.Default
    private val events = ArrayList<ActionEvent>()
    private val calls = ArrayList<Pair<String, OpenUIValue>>()
    private val tools = ToolProvider { name -> { args -> calls.add(name to args); OpenUIObject.of("ok" to OpenUIValue.of(true)) } }

    private fun open(source: String, streaming: Boolean = false): OpenUISession = runBlocking {
        OpenUISession(library.runtime, tools) { events.add(it) }.also {
            it.replace(source, streaming)
            it.awaitIdle()
        }
    }

    private fun OpenUISession.plan(limits: Limits = Limits.Default, dialogue: Dialogue = Dialogue.None, hints: Hints = Hints()) =
        library.lower(frame.value, limits, dialogue, hints)

    private fun plan(source: String, limits: Limits = Limits.Default, dialogue: Dialogue = Dialogue.None, hints: Hints = Hints()) =
        open(source).plan(limits, dialogue, hints)

    /** What the receiver does with a gesture. */
    private fun OpenUISession.perform(gesture: Gesture?) = runBlocking {
        for (interaction in (gesture as Gesture.Dispatch).interactions) dispatch(interaction)
        awaitIdle()
    }

    /** What the receiver does with the words of a reply. */
    private fun OpenUISession.reply(action: ReplyAction, words: String) = runBlocking {
        val target = action.target as ReplyTarget.Field
        val value = (action.input as? ReplyInput.Choices)?.options?.first { it.label == words }?.value ?: words
        dispatch(Interaction.SetField(target.node, OpenUIValue.of(value), target.prop, target.componentType))
        target.then?.let { dispatch(it) }
        awaitIdle()
    }

    // ---- Text ----

    @Test
    fun `text alone is a big text notification titled by its header`() {
        val plan = plan("""
            root = Stack([CardHeader("Morning brief", "Monday"), TextContent("You slept **7 h 20 min**."), TextContent("Two meetings today.")])
        """.trimIndent())
        assertEquals("Morning brief", plan.title)
        assertEquals("Monday", plan.text)
        val body = plan.body as Body.BigText
        // Expanded, the big text takes the place of the collapsed line, so it starts with what that line said.
        assertEquals("Monday\nYou slept 7 h 20 min.\nTwo meetings today.", body.text.text)
        assertEquals(listOf(RichText.Span(17, 27, RichText.Style.Bold)), body.text.spans)
        assertEquals(Phase.Settled, plan.phase)
        assertEquals(Actions.None, plan.actions)
        assertEquals(emptyList<Omission>(), plan.omissions)
    }

    @Test
    fun `a program without a heading takes the host's title and its first line as the collapsed text`() {
        val plan = plan("""root = Stack([TextContent("Tea is ready.\nIt is green.")])""", hints = Hints(title = "Armin"))
        assertEquals("Armin", plan.title)
        assertEquals("Tea is ready.", plan.text)
    }

    @Test
    fun `text longer than the template shows is cut at a line and the cut is counted`() {
        val long = (1..80).joinToString(" ") { "word$it" }
        val plan = plan("""root = Stack([TextContent("$long")])""", Limits(bigTextLines = 3))
        val text = (plan.body as Body.BigText).text.text
        assertTrue(text.endsWith("…"))
        assertTrue(text.length < long.length)
        val cut = plan.omissions.single()
        assertEquals(Omission.What.Lines, cut.what)
        assertEquals(TextMeasure.Estimate.lines(long, 14f, 291f) - 3, cut.count)
    }

    @Test
    fun `markdown that opens with a heading gives the title`() {
        val plan = plan("""root = Stack([MarkDownRenderer("# Release notes\n- faster\n- *smaller*")])""")
        assertEquals("Release notes", plan.title)
        assertEquals("•  faster\n•  smaller", (plan.body as Body.BigText).text.text)
    }

    // ---- Phases ----

    @Test
    fun `nothing can be pressed while the answer streams`() {
        val session = open("""
            root = Stack([TextContent("Pick one"), Buttons([Button("Yes", Action([@ToAssistant("Yes")])), Button("No", Action([@ToAssistant("No")]))])])
        """.trimIndent(), streaming = true)
        val streaming = session.plan(hints = Hints(freeReply = "Reply"))
        assertEquals(Phase.Streaming, streaming.phase)
        assertTrue(streaming.busy)
        assertEquals(Actions.None, streaming.actions)

        runBlocking { session.finish() }
        val done = session.plan(hints = Hints(freeReply = "Reply"))
        assertEquals(Phase.Settled, done.phase)
        assertEquals(listOf("Yes", "No"), done.actions.taps.map { it.label })
        assertEquals(ReplyTarget.Assistant, done.actions.reply?.target)
    }

    @Test
    fun `while the assistant thinks the plan shows what was said and offers nothing to press`() {
        val session = open("""root = Stack([TextContent("How was the run?"), Button("Good", Action([@ToAssistant("Good")]))])""")
        val plan = session.plan(dialogue = Dialogue(pending = "Good"), hints = Hints(freeReply = "Reply"))
        assertEquals(Phase.Thinking, plan.phase)
        assertEquals("Good", plan.said)
        assertEquals(Actions.None, plan.actions)
        assertEquals(listOf(Message(false, "How was the run?"), Message(true, "Good")), (plan.body as Body.Messaging).messages)
    }

    @Test
    fun `a text answer after an exchange is drawn as the conversation, oldest turns dropped first`() {
        val turns = (1..9).map { Message(it % 2 == 0, "turn $it") }
        val plan = plan("""root = Stack([TextContent("Here you go.")])""", dialogue = Dialogue(turns))
        val messages = (plan.body as Body.Messaging).messages
        assertEquals(Limits.Default.messages, messages.size)
        assertEquals(Message(false, "Here you go."), messages.last())
        assertEquals("turn 5", messages.first().text)
        assertNull(plan.said)
    }

    // ---- Buttons ----

    @Test
    fun `buttons become actions in the order the program gives them`() {
        val session = open("""
            root = Stack([TextContent("Stand-up in 5 minutes"), Buttons([Button("Join", Action([@ToAssistant("Join the stand-up")])), Button("Snooze", Action([@ToAssistant("Snooze")]), "secondary")])])
        """.trimIndent())
        val plan = session.plan()
        assertEquals(listOf("Join", "Snooze"), plan.actions.taps.map { it.label })
        assertTrue(plan.body is Body.BigText)

        session.perform(plan.actions.taps[0].gesture)
        assertEquals(ActionEvent.ContinueConversation, events.single().type)
        assertEquals("Join the stand-up", events.single().humanFriendlyMessage)
    }

    @Test
    fun `a button that only opens a link is a link, not a round trip through the session`() {
        val plan = plan("""root = Stack([TextContent("Docs"), Button("Open", Action([@OpenUrl("https://example.com/docs")]))])""")
        assertEquals(Gesture.OpenUrl("https://example.com/docs"), plan.actions.taps.single().gesture)
    }

    @Test
    fun `a group that does not fit the action row is drawn in the body and still pressed there`() {
        val session = open("""
            root = Stack([TextContent("Capital of Australia?"), Buttons([Button("Sydney", Action([@ToAssistant("Sydney")])), Button("Canberra", Action([@ToAssistant("Canberra")])), Button("Perth", Action([@ToAssistant("Perth")])), Button("Darwin", Action([@ToAssistant("Darwin")]))])])
        """.trimIndent())
        val plan = session.plan()
        assertEquals(Actions.None, plan.actions)
        val taps = (plan.body as Body.Custom).blocks.filterIsInstance<Block.Taps>().flatMap { it.items }
        assertEquals(listOf("Sydney", "Canberra", "Perth", "Darwin"), taps.map { it.label })
        assertEquals(emptyList<Omission>(), plan.omissions)

        session.perform(taps[1].gesture)
        assertEquals("Canberra", events.single().humanFriendlyMessage)
    }

    @Test
    fun `no plan has more than three actions`() {
        val buttons = (1..7).joinToString(", ") { """Button("B$it", Action([@ToAssistant("B$it")]))""" }
        for (limit in 0..3) {
            val plan = plan("""root = Stack([Button("Solo", Action([@ToAssistant("Solo")])), Buttons([$buttons]), Input("q", "Ask")])""", Limits(actions = limit))
            assertTrue(plan.actions.size <= limit)
        }
        assertThrows(IllegalArgumentException::class.java) { Actions(null, (1..4).map { TapAction("B$it", Gesture.OpenUrl("https://example.com")) }) }
        assertThrows(IllegalArgumentException::class.java) { Limits(actions = 4) }
    }

    // ---- Replies ----

    private val addTask = """
        root = Stack([CardHeader("Tasks"), form])
        ${'$'}title = ""
        form = Form("newTask", buttons, [FormControl("Title", Input("title", "What needs doing?", "text", {required: true, minLength: 3}, ${'$'}title))])
        add = Mutation("addTask", {title: ${'$'}title})
        buttons = Buttons([Button("Add", Action([@Run(add), @Reset(${'$'}title)])), Button("Back", Action([@ToAssistant("Morning brief")]), "secondary")])
    """.trimIndent()

    @Test
    fun `a form with one text field and a submit button is one reply that submits`() {
        val session = open(addTask)
        val plan = session.plan()
        val reply = plan.actions.reply!!
        assertEquals("Add", reply.label)
        assertEquals(ReplyInput.Text("What needs doing?"), reply.input)
        assertNotNull((reply.target as ReplyTarget.Field).then)
        assertEquals(listOf("Back"), plan.actions.taps.map { it.label })

        session.reply(reply, "Buy milk")
        assertEquals("addTask", calls.single().first)
        assertEquals("Buy milk", (calls.single().second as OpenUIObject)["title"]?.stringOrNull())
    }

    @Test
    fun `the field a reply will ask for is left out of the body while the answer streams too`() {
        val source = "root = Stack([TextContent(\"Name?\"), Input(\"name\", \"Your name\")])\n"
        val streaming = open(source, streaming = true).plan()
        assertNull(streaming.actions.reply)
        // The same body as when it has settled: the notification does not change shape when the reply action appears.
        assertEquals(open(source).plan().body, streaming.body)
        assertTrue(streaming.body is Body.BigText)
    }

    @Test
    fun `a reply the form rejects is shown with its error and asked again`() {
        val session = open(addTask)
        session.reply(session.plan().actions.reply!!, "ab")
        assertEquals(emptyList<Pair<String, OpenUIValue>>(), calls)

        val plan = session.plan()
        val field = (plan.body as Body.Custom).blocks.filterIsInstance<Block.Field>().single()
        assertEquals("Title", field.label)
        assertEquals("ab", field.value)
        assertNotNull(field.error)
        assertEquals("Add", plan.actions.reply?.label)

        session.reply(plan.actions.reply!!, "Buy milk")
        assertEquals("Buy milk", (calls.single().second as OpenUIObject)["title"]?.stringOrNull())
    }

    @Test
    fun `a form with several fields is asked one field at a time and the last answer submits`() {
        val session = open("""
            root = Stack([form])
            form = Form("trip", buttons, [FormControl("Where to?", Input("city", "City")), FormControl("Seat", Select("seat", [SelectItem("w", "Window"), SelectItem("a", "Aisle")]))])
            buttons = Buttons([Button("Book", Action([@ToAssistant("Book it")]))])
        """.trimIndent())
        val first = session.plan().actions.reply!!
        assertEquals("Where to?", first.label)
        assertNull((first.target as ReplyTarget.Field).then)
        assertEquals(listOf("Book"), session.plan().actions.taps.map { it.label })

        session.reply(first, "Kyoto")
        assertEquals(emptyList<ActionEvent>(), events)
        val second = session.plan()
        // The answered field is a line of text, so the notification is still a system template.
        assertEquals("Where to?: Kyoto", (second.body as Body.BigText).text.text)
        val reply = second.actions.reply!!
        assertEquals("Book", reply.label)
        assertEquals(ReplyInput.Choices(listOf(ReplyInput.Option("Window", "w"), ReplyInput.Option("Aisle", "a"))), reply.input)
        assertEquals(emptyList<TapAction>(), second.actions.taps)

        session.reply(reply, "Aisle")
        val state = events.single().formState["trip"] as OpenUIObject
        assertEquals("Kyoto", (state["city"] as OpenUIObject)["value"]?.stringOrNull())
        assertEquals("a", (state["seat"] as OpenUIObject)["value"]?.stringOrNull())

        val done = session.plan()
        assertNull(done.actions.reply)
        assertEquals(listOf("Book"), done.actions.taps.map { it.label })
    }

    @Test
    fun `an answered field next to something that is not text is a row of a custom body`() {
        val plan = plan("""
            root = Stack([Callout("info", "Note", "Prices changed."), Form("f", Buttons([Button("Save", Action([@ToAssistant("Save")]))]), [FormControl("Priority", RadioGroup("priority", [RadioItem("Normal", "", "normal"), RadioItem("High", "", "high")], "normal"))])])
        """.trimIndent())
        assertEquals(Block.Field("Priority", "Normal", null), (plan.body as Body.Custom).blocks.last())
    }

    @Test
    fun `a choice with a default is not asked for and shows its value`() {
        val plan = plan("""
            root = Stack([Form("f", Buttons([Button("Save", Action([@ToAssistant("Save")]))]), [FormControl("Priority", RadioGroup("priority", [RadioItem("Normal", "", "normal"), RadioItem("High", "", "high")], "normal"))])])
        """.trimIndent())
        assertNull(plan.actions.reply)
        assertEquals(listOf("Save"), plan.actions.taps.map { it.label })
        assertEquals("Priority: Normal", (plan.body as Body.BigText).text.text)
    }

    @Test
    fun `submitting sends the default the notification showed`() {
        val session = open("""
            root = Stack([Form("f", Buttons([Button("Save", Action([@ToAssistant("Save")]))]), [FormControl("Priority", RadioGroup("priority", [RadioItem("Normal", "", "normal"), RadioItem("High", "", "high")], "normal", {required: true}))])])
        """.trimIndent())
        session.perform(session.plan().actions.taps.single().gesture)
        val state = events.single().formState["f"] as OpenUIObject
        assertEquals("normal", (state["priority"] as OpenUIObject)["value"]?.stringOrNull())
    }

    @Test
    fun `options that fit one row of chips are offered as chips`() {
        val plan = plan("""root = Stack([TextContent("Pick"), Select("pick", [SelectItem("a", "A"), SelectItem("b", "B"), SelectItem("c", "C")])])""")
        assertEquals(listOf("A", "B", "C"), (plan.actions.reply!!.input as ReplyInput.Choices).options.map { it.label })
        assertEquals(emptyList<Omission>(), plan.omissions)
    }

    @Test
    fun `options that do not fit one row of chips are taps in the body, and a tap answers and submits`() {
        // Four Japanese options: two of these fill the chip row of an API 34 shade, so chips would hide half.
        val session = open("""
            root = Stack([TextContent("どれから片付ける？"), form])
            form = Form("first", buttons, [FormControl("最初の一件", RadioGroup("first", [RadioItem("請求書を送る", "", "bill"), RadioItem("歯医者の予約", "", "dentist"), RadioItem("本の返却", "", "book"), RadioItem("メール返信", "", "mail")]))])
            buttons = Buttons([Button("決めた", Action([@ToAssistant("これから片付ける")]))])
        """.trimIndent())
        val plan = session.plan()
        assertNull(plan.actions.reply)
        assertEquals(emptyList<TapAction>(), plan.actions.taps)
        assertEquals(emptyList<Omission>(), plan.omissions)
        val taps = (plan.body as Body.Custom).blocks.filterIsInstance<Block.Taps>().flatMap { it.items }
        assertEquals(listOf("請求書を送る", "歯医者の予約", "本の返却", "メール返信"), taps.map { it.label })

        session.perform(taps[2].gesture)
        val event = events.single()
        assertEquals("これから片付ける", event.humanFriendlyMessage)
        assertEquals("book", ((event.formState["first"] as OpenUIObject)["first"] as OpenUIObject)["value"]?.stringOrNull())
    }

    @Test
    fun `option taps share a row only while every label fits its share of the width`() {
        val items = listOf("A", "B", "C", "A much longer option label").mapIndexed { i, l -> """SelectItem("v$i", "$l")""" }.joinToString(", ")
        val plan = plan("""root = Stack([TextContent("Pick"), Select("pick", [$items])])""")
        val rows = (plan.body as Body.Custom).blocks.filterIsInstance<Block.Taps>().map { row -> row.items.map { it.label } }
        assertEquals(listOf(listOf("A", "B", "C"), listOf("A much longer option label")), rows)
    }

    @Test
    fun `the host's free reply is offered only when the program asks for nothing and left a slot`() {
        val hints = Hints(freeReply = "Reply")
        val asked = plan("""root = Stack([TextContent("Name?"), Input("name", "Your name")])""", hints = hints)
        assertTrue(asked.actions.reply!!.target is ReplyTarget.Field)

        val two = plan("""root = Stack([TextContent("Done."), Buttons([Button("A", Action([@ToAssistant("A")])), Button("B", Action([@ToAssistant("B")]))])])""", hints = hints)
        assertEquals(ReplyAction("Reply", ReplyInput.Text(null), ReplyTarget.Assistant), two.actions.reply)
        assertEquals(listOf("A", "B"), two.actions.taps.map { it.label })

        // What the answer offers comes first: three buttons fill the row and the free reply is not offered.
        val three = plan("""root = Stack([TextContent("Done."), Buttons([Button("A", Action([@ToAssistant("A")])), Button("B", Action([@ToAssistant("B")])), Button("C", Action([@ToAssistant("C")]))])])""", hints = hints)
        assertNull(three.actions.reply)
        assertEquals(listOf("A", "B", "C"), three.actions.taps.map { it.label })
        assertTrue(three.body is Body.BigText)
    }

    @Test
    fun `a date is left to the app and counted`() {
        val plan = plan("""root = Stack([TextContent("When?"), DatePicker("day")])""")
        assertNull(plan.actions.reply)
        assertEquals(listOf(Omission(Omission.What.Fields, 1)), plan.omissions)
        // An empty date draws nothing: there is no row for a value nobody can enter here.
        assertEquals("When?", (plan.body as Body.BigText).text.text)

        val set = plan("""
            root = Stack([TextContent("When?"), Form("f", Buttons([Button("Go", Action([@ToAssistant("Go")]))]), [FormControl("Day", DatePicker("day", "single", null, ${'$'}day))])])
            ${'$'}day = "2026-12-24"
        """.trimIndent())
        assertEquals("When?\nDay: 2026-12-24", (set.body as Body.BigText).text.text)
    }

    // ---- Bodies ----

    @Test
    fun `steps alone are an inbox, cut to the lines the template shows`() {
        val steps = (1..9).joinToString(", ") { """StepsItem("Step $it", "Do thing $it")""" }
        val plan = plan("""root = Stack([CardHeader("Setup"), Steps([$steps])])""")
        val lines = (plan.body as Body.Inbox).lines
        assertEquals(Limits.Default.inboxLines, lines.size)
        assertEquals("1. Step 1  Do thing 1", lines.first().text)
        assertEquals(listOf(Omission(Omission.What.Rows, 2)), plan.omissions)
    }

    @Test
    fun `one chart with a short line is a big picture`() {
        val plan = plan("""root = Stack([CardHeader("Sleep"), TextContent("Last 3 nights"), LineChart(["Fri", "Sat", "Sun"], [Series("Hours", [6.5, 8, 7.2])])])""")
        val body = plan.body as Body.BigPicture
        assertEquals("Last 3 nights", body.caption)
        val chart = (body.picture as Picture.Drawn).chart as Chart.Lines
        assertEquals(listOf(6.5, 8.0, 7.2), chart.series.single().values)
    }

    private val dashboard = """
        root = Stack([CardHeader("Week"), TextCallout("warning", "Heads up", "Rain on Thursday."), BarChart(["Mon", "Tue"], [Series("Steps", [4000, 9000])]), Table([Col("Day", ["Mon", "Tue", "Wed"]), Col("Steps", [4000, 9000, 7000], "number")]), TagBlock(["walk", "rain"]), TextContent("${(1..60).joinToString(" ") { "tail$it" }}")])
    """.trimIndent()

    @Test
    fun `mixed content is a custom body with the title inside it`() {
        val plan = plan(dashboard, Limits(heightDp = 2000f))
        assertEquals("Week", plan.title)
        val blocks = (plan.body as Body.Custom).blocks
        assertEquals(Block.Text(RichText("Week", listOf(RichText.Span(0, 4, RichText.Style.Bold))), Block.Size.Title, 1), blocks[0])
        assertEquals(Tone.Warning, (blocks[1] as Block.Callout).tone)
        assertTrue(blocks[2] is Block.Image)
        assertEquals(listOf(listOf("Mon", "4000"), listOf("Tue", "9000"), listOf("Wed", "7000")), (blocks[3] as Block.Table).rows)
        assertEquals(listOf(false, true), (blocks[3] as Block.Table).numeric)
    }

    @Test
    fun `what does not fit the height is left out from the bottom and counted, never dropped in silence`() {
        val roomy = plan(dashboard, Limits(heightDp = 2000f))
        assertEquals(emptyList<Omission>(), roomy.omissions)
        assertEquals(6, (roomy.body as Body.Custom).blocks.size)

        val tight = plan(dashboard, Limits(heightDp = 200f))
        val shown = (tight.body as Body.Custom).blocks.size
        assertTrue(shown in 1..5)
        assertEquals(6 - shown, tight.omissions.filter { it.what == Omission.What.Blocks }.sumOf { it.count })

        // A smaller notification never shows more.
        val heights = listOf(2000f, 400f, 288f, 200f, 120f, 60f)
        val counts = heights.map { (plan(dashboard, Limits(heightDp = it)).body as Body.Custom).blocks.size }
        assertEquals(counts.sortedDescending(), counts)
    }

    @Test
    fun `a paragraph that only partly fits is shown up to the last line that does`() {
        val plan = plan(dashboard, Limits(heightDp = 400f))
        val last = (plan.body as Body.Custom).blocks.last() as Block.Text
        val natural = TextMeasure.Estimate.lines(last.text.text, 14f, 291f)
        assertTrue(last.maxLines in 1 until natural)
        assertEquals(listOf(Omission(Omission.What.Lines, natural - last.maxLines)), plan.omissions)
    }

    @Test
    fun `code wraps by its fixed character width`() {
        // 291 dp less the padding holds 38 characters of 12 sp monospace; 47 need two lines.
        val plan = plan("""root = Stack([CodeBlock("kotlin", "OpenUINotifications.show(context, key, program)"), Separator()])""")
        assertEquals(2, ((plan.body as Body.Custom).blocks.first() as Block.Code).maxLines)
    }

    @Test
    fun `a table past its row and column limits says how much it left out`() {
        val cols = (1..5).joinToString(", ") { c -> """Col("C$c", [${(1..10).joinToString(", ") { "\"r$it\"" }}])""" }
        val plan = plan("""root = Stack([Table([$cols])])""", Limits(heightDp = 2000f))
        val table = (plan.body as Body.Custom).blocks.single() as Block.Table
        assertEquals(Limits.Default.tableColumns, table.header.size)
        assertEquals(Limits.Default.tableRows, table.rows.size)
        assertEquals(setOf(Omission(Omission.What.Columns, 2), Omission(Omission.What.Rows, 4)), plan.omissions.toSet())
    }

    @Test
    fun `a row of two or three plain children is drawn side by side`() {
        val plan = plan("""
            root = Stack([Stack([Card([TextContent("72", "large-heavy"), TextContent("Focus", "small")]), Card([TextContent("7.3 h", "large-heavy"), TextContent("Sleep", "small")])], "row"), Separator()])
        """.trimIndent())
        val columns = (plan.body as Body.Custom).blocks.first() as Block.Columns
        assertEquals(listOf("72", "7.3 h"), columns.cells.map { (it.first() as Block.Text).text.text })
    }

    // ---- Things to tap inside the body ----

    @Test
    fun `a checkbox row carries the tap that flips it`() {
        val session = open("""root = Stack([CheckBoxGroup("todo", [CheckBoxItem("Water plants", "", "water"), CheckBoxItem("Call mum", "", "call", true)])])""")
        val before = (session.plan().body as Body.Custom).blocks.map { it as Block.Toggle }
        assertEquals(listOf(false, true), before.map { it.on })

        session.perform(before[0].tap)
        assertEquals(listOf(true, true), (session.plan().body as Body.Custom).blocks.map { (it as Block.Toggle).on })
    }

    @Test
    fun `tabs show the open tab and a tap opens another`() {
        val session = open("""root = Stack([Tabs([TabItem("a", "Today", [TextContent("Sunny")]), TabItem("b", "Tomorrow", [TextContent("Rain")])])])""")
        val blocks = (session.plan().body as Body.Custom).blocks
        val tabs = blocks[0] as Block.Taps
        assertEquals(listOf(true, false), tabs.items.map { it.selected })
        assertEquals("Sunny", (blocks[1] as Block.Text).text.text)

        session.perform(tabs.items[1].gesture)
        assertEquals("Rain", ((session.plan().body as Body.Custom).blocks[1] as Block.Text).text.text)
    }

    @Test
    fun `a slider steps down and up within its range`() {
        val session = open("""root = Stack([Slider("volume", "continuous", 0, 10, 5, [5], "Volume")])""")
        val stepper = (session.plan().body as Body.Custom).blocks.single() as Block.Stepper
        assertEquals("5", stepper.value)
        session.perform(stepper.up)
        val up = (session.plan().body as Body.Custom).blocks.single() as Block.Stepper
        assertEquals("10", up.value)
        assertEquals(1f, up.fraction)
    }

    @Test
    fun `taps in the body are inert while the answer streams`() {
        val session = open("""root = Stack([CheckBoxGroup("todo", [CheckBoxItem("Water plants", "", "water")])])""", streaming = true)
        assertNull(((session.plan().body as Body.Custom).blocks.single() as Block.Toggle).tap)
    }

    // ---- The library ----

    @Test
    fun `the default library lowers every component of its spec`() = assertEquals(emptyList<String>(), library.unlowered)

    @Test
    fun `a component with no lowering is counted, not ignored`() {
        val partial = OpenUINotificationLibrary(
            OpenUINotificationLibrary::class.java.getResource("openui-library.spec.json")!!.readText(),
            DefaultComponents.filter { it.name != "CodeBlock" },
        )
        val session = runBlocking { OpenUISession(partial.runtime).also { it.replace("""root = Stack([TextContent("See"), CodeBlock("kt", "val x = 1")])""", false) } }
        val plan = partial.lower(session.frame.value)
        assertEquals(listOf(Omission(Omission.What.Components, 1)), plan.omissions)
        assertFalse(plan.body is Body.Custom)
    }

    @Test
    fun `nothing parsed yet is an empty plan that is still busy`() {
        val plan = open("", streaming = true).plan(hints = Hints(title = "Armin"))
        assertEquals("Armin", plan.title)
        assertEquals(Body.None, plan.body)
        assertTrue(plan.busy)
    }
}
