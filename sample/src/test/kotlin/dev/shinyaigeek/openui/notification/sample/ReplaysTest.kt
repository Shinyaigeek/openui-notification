package dev.shinyaigeek.openui.notification.sample

import com.openui.lang.OpenUIObject
import com.openui.lang.OpenUIValue
import dev.shinyaigeek.openui.notification.OpenUINotificationLibrary
import dev.shinyaigeek.openui.notification.plan.lower
import dev.shinyaigeek.openui.notification.runtime.OpenUISession
import dev.shinyaigeek.openui.notification.runtime.ToolProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ReplaysTest {
    private val library = OpenUINotificationLibrary.Default

    private fun chunks(name: String) = File("src/main/assets/replays/$name.jsonl").readLines().filter { it.isNotBlank() }
        .map { (OpenUIValue.fromJson(it) as OpenUIObject)["text"]!!.stringOrNull()!! }

    @Test
    fun `the default library lowers every component of its spec`() = assertEquals(emptyList<String>(), library.unlowered)

    @Test
    fun `every scripted answer has a recording and every message leads to one`() {
        assertEquals(File("replays").list()!!.map { it.removeSuffix(".oui") }.sorted(), Assistant.replays.sorted())
        assertTrue(Assistant.replays.containsAll(Assistant.answers.values))
    }

    @Test
    fun `each recording is the committed program and streams to a clean tree with a plan at every chunk`() = runBlocking {
        for (name in Assistant.replays) {
            val chunks = chunks(name)
            assertEquals(File("replays/$name.oui").readText(), chunks.joinToString(""))
            val session = OpenUISession(library.runtime, ToolProvider { Tasks.tools[it] })
            var drawn = 0
            for (chunk in chunks) {
                session.append(chunk)
                library.lower(session.frame.value)
                if (session.frame.value.root != null) drawn++
            }
            session.finish()
            session.awaitIdle()
            val frame = session.frame.value
            assertNotNull(name, frame.root)
            assertEquals(name, emptyList<String>(), frame.errors.map { "${it.code.wire} ${it.statementId}: ${it.message}" })
            assertTrue("$name draws while it streams", drawn > chunks.size / 2)
        }
    }

    @Test
    fun `the answer to a message with no script is a clean program whatever the message holds`() = runBlocking {
        val session = OpenUISession(library.runtime, ToolProvider.None)
        session.replace(Assistant.unscripted("say \"hi\"\n) + \$x"), streaming = false)
        session.awaitIdle()
        assertEquals(emptyList<String>(), session.frame.value.errors.map { it.message })
        assertNotNull(session.frame.value.root)
    }
}
