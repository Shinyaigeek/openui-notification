package dev.shinyaigeek.openui.notification.conformance

import com.openui.lang.OpenUIArray
import com.openui.lang.OpenUIObject
import com.openui.lang.OpenUIValue
import dev.shinyaigeek.openui.notification.conformance.Fixtures.plain
import dev.shinyaigeek.openui.notification.runtime.ActionEvent
import dev.shinyaigeek.openui.notification.runtime.Interaction
import dev.shinyaigeek.openui.notification.runtime.OpenUISession
import dev.shinyaigeek.openui.notification.runtime.SavedSession
import dev.shinyaigeek.openui.notification.runtime.ToolProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * Level 2 of the conformance fixtures (12 cases). A notification's tap is not a closure: it is an
 * [Interaction] encoded into a PendingIntent, decoded in a process that may have just started, and
 * applied to a session restored from disk. Every step here takes that road: the interaction is
 * encoded and decoded, and the session is saved and rebuilt from its JSON before each one.
 */
@RunWith(Parameterized::class)
class InteractionConformanceTest(private val case: Fixtures.Case) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun cases() = Fixtures.cases().filter { it.has("interactions.json") }
    }

    @Test
    fun conforms() = runBlocking {
        val file = case.json("interactions.json") as OpenUIObject
        val steps = (file["interactions"] as OpenUIArray).items
        val expected = file["expected"] as OpenUIObject

        val events = ArrayList<ActionEvent>()
        val calls = ArrayList<Any?>()
        val results = HashMap<String, OpenUIValue>()
        val tools = ToolProvider { name ->
            results[name]?.let { result -> { args -> calls.add(mapOf("tool" to name, "args" to plain(args))); result } }
        }
        fun open(saved: SavedSession) = OpenUISession(Fixtures.library, tools, saved) { events.add(it) }

        var i = 0
        while (i < steps.size && steps[i]["tool"] != null) results[steps[i]["tool"]!!.stringOrNull()!!] = steps[i++]["result"]!!
        var session = open(SavedSession(case.read("input.oui"), streaming = false))
        session.awaitIdle()

        val diffs = ArrayList<String>()
        while (i < steps.size) {
            val step = steps[i++]
            step["tool"]?.let { results[it.stringOrNull()!!] = step["result"]!!; null } ?: run {
                val typed = step["type"] as? OpenUIArray
                val id = typed?.get(0)?.stringOrNull() ?: step["click"]!!.stringOrNull()!!
                val node = session.frame.value.nodes().firstOrNull { it.element.statementId == id }
                    ?: return@run diffs.add("step ${i - 1}: nothing rendered for $id").let {}
                val interaction =
                    if (typed != null) Interaction.SetField(node.key, typed[1], componentType = "input")
                    else Interaction.Press(node.key, node.string("label").orEmpty())

                session = open(SavedSession.fromJson(session.save().toJson())!!).also { session.close() }
                session.awaitIdle()
                session.dispatch(Interaction.decode(interaction.encode())!!)
                session.awaitIdle()
            }
        }

        val want = (expected["events"] as? OpenUIArray)?.items.orEmpty()
        val got = events.map { it.toValue() }
        val eventsMatch = want.size == got.size && want.indices.all { k ->
            (want[k] as OpenUIObject).keys.all { key -> plain(want[k][key]) == plain(got[k][key]) }
        }
        if (!eventsMatch) diffs.add("events: expected ${want.map { it.toJson() }}, got ${got.map { it.toJson() }}")
        (expected["state"] as? OpenUIObject)?.let { state ->
            for (key in state.keys) {
                val value = session.state(key)
                if (plain(state[key]) != plain(value)) diffs.add("state $key: expected ${state[key]?.toJson()}, got ${value?.toJson()}")
            }
        }
        expected["toolCalls"]?.let { toolCalls ->
            val distinct = calls.filterIndexed { k, c -> k == 0 || c != calls[k - 1] }
            if (plain(toolCalls) != distinct) diffs.add("toolCalls: expected ${toolCalls.toJson()}, got $distinct")
        }
        assertEquals(emptyList<String>(), diffs)
    }
}
