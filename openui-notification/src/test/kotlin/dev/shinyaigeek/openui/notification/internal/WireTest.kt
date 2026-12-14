package dev.shinyaigeek.openui.notification.internal

import com.openui.lang.OpenUIObject
import com.openui.lang.OpenUIValue
import dev.shinyaigeek.openui.notification.plan.Dialogue
import dev.shinyaigeek.openui.notification.plan.Message
import dev.shinyaigeek.openui.notification.plan.ReplyInput
import dev.shinyaigeek.openui.notification.plan.ReplyTarget
import dev.shinyaigeek.openui.notification.runtime.Interaction
import dev.shinyaigeek.openui.notification.runtime.SavedSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What rides in a PendingIntent and what lies on disk must mean the same after a round trip through text. */
class WireTest {
    @Test
    fun `a tap survives the trip with every kind of interaction`() {
        val tap = Wire.Tap(listOf(
            Interaction.Press("b1", "Send", validate = true),
            Interaction.SetField("f1", OpenUIValue.of("a \"quoted\" value\n"), componentType = "Input"),
            Interaction.SetFieldEntry("g1", "milk", OpenUIValue.of(true)),
            Interaction.SetView("tabs", "2"),
        ))
        assertEquals(tap, Wire.decode(tap.encode()))
    }

    @Test
    fun `a reply to a field keeps its target, its follow-up press and its options`() {
        val reply = Wire.Reply(
            ReplyTarget.Field("sel", "value", "Select", Interaction.Press("go", "Send", validate = true)),
            listOf(ReplyInput.Option("Tomorrow", "d1"), ReplyInput.Option("Next week", "d7")),
        )
        assertEquals(reply, Wire.decode(reply.encode()))
    }

    @Test
    fun `a reply to the assistant and a dismissal survive the trip`() {
        val reply = Wire.Reply(ReplyTarget.Assistant, emptyList())
        assertEquals(reply, Wire.decode(reply.encode()))
        assertEquals(Wire.Dismissed, Wire.decode(Wire.Dismissed.encode()))
    }

    @Test
    fun `text that is not a wire decodes to nothing`() {
        for (junk in listOf(null, "", "{", "[]", "{\"kind\":\"other\"}", "{\"kind\":\"tap\",\"interactions\":[]}")) assertNull(junk, Wire.decode(junk))
    }

    @Test
    fun `a chip maps back to the value the program stores`() {
        val reply = Wire.Reply(ReplyTarget.Field("sel"), listOf(ReplyInput.Option("Tomorrow", "d1")))
        assertEquals("d1", reply.value("Tomorrow"))
        // The caption of a chip row can be tapped itself; it delivers no words (measured).
        assertNull(reply.value(null))
        assertNull(reply.value("Someday"))
    }

    @Test
    fun `free text is its own value`() {
        assertEquals("oat milk", Wire.Reply(ReplyTarget.Field("in"), emptyList()).value("oat milk"))
    }

    @Test
    fun `a plain key is its own file name and any other key is hashed`() {
        assertEquals("thread-42_a.b", fileName("thread-42_a.b"))
        val odd = listOf("", "a/b", "../../etc/passwd", ".hidden", "会話", "x".repeat(81), "a b")
        for (key in odd) assertTrue(key, Regex("[0-9a-f]{64}").matches(fileName(key)))
        assertNotEquals(fileName("a/b"), fileName("a b"))
    }

    @Test
    fun `a saved conversation survives the trip`() {
        val saved = SavedConversation(
            SavedSession("root = TextContent(\"hi\")", streaming = true, state = OpenUIObject.of("\$n" to OpenUIValue.of(3)), view = mapOf("tabs" to "1")),
            Dialogue(listOf(Message(false, "Morning"), Message(true, "Tell me more")), pending = "And then?"),
            answer = 4,
        )
        val back = SavedConversation.fromJson(saved.toJson())!!
        assertEquals(saved.session, back.session)
        assertEquals(saved.dialogue, back.dialogue)
        assertEquals(4, back.answer)
    }

    @Test
    fun `a file that is not a conversation restores nothing`() {
        for (junk in listOf("", "{", "{}", "[1]")) assertNull(junk, SavedConversation.fromJson(junk))
    }
}
