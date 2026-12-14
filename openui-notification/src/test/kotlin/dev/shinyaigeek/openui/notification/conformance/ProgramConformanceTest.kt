package dev.shinyaigeek.openui.notification.conformance

import com.openui.lang.ActionStep
import com.openui.lang.EvaluationContext
import com.openui.lang.OpenUIActionPlanValue
import com.openui.lang.OpenUIArray
import com.openui.lang.OpenUIElement
import com.openui.lang.OpenUIObject
import com.openui.lang.OpenUIValue
import com.openui.lang.ParseResult
import com.openui.lang.ReactiveAssign
import com.openui.lang.mergeStatements
import com.openui.lang.parseStructuredRules
import com.openui.lang.validateRules
import dev.shinyaigeek.openui.notification.conformance.Fixtures.plain
import dev.shinyaigeek.openui.notification.runtime.OpenUISession
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * Level 1 of the conformance fixtures (59 cases): each program goes through [OpenUISession], the
 * runtime the notification is lowered from, and its frame is summarized by the rules of the fixtures' README.
 */
@RunWith(Parameterized::class)
class ProgramConformanceTest(private val case: Fixtures.Case) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun cases() = Fixtures.cases()

        /**
         * Cases the parser itself fails, before this renderer sees the program. openui-lang 1.3.0 reports
         * `type-mismatch` for a bare list of actions in an `ActionExpression` prop, where lang-core keeps
         * the list as data. The case is asserted to still fail, so a fixed parser turns this test red.
         */
        private val PARSER_DEVIATIONS = setOf("actions/011-action-list-is-data")
    }

    @Test
    fun conforms() = runBlocking {
        val diffs = when {
            case.has("validation.json") -> validation()
            case.has("chunks.json") -> {
                val chunks = (case.json("chunks.json") as OpenUIArray).items.map { it.stringOrNull()!! }
                check(streamed(chunks)).map { "streamed $it" } + check(batch(chunks.joinToString(""))).map { "batch $it" }
            }
            case.has("patch.oui") -> {
                val merged = mergeStatements(case.read("input.oui"), case.read("patch.oui"))
                val statements = merged.lines().mapNotNull { Regex("""^(\$?\w+)\s*=(?!=)""").find(it)?.groupValues?.get(1) }
                check(batch(merged), statements)
            }
            else -> check(batch(case.read("input.oui")))
        }
        if (case.id in PARSER_DEVIATIONS) assertTrue("${case.id} passes now: remove it from PARSER_DEVIATIONS", diffs.isNotEmpty())
        else assertEquals(emptyList<String>(), diffs)
    }

    private suspend fun batch(source: String) = OpenUISession(Fixtures.library).apply { replace(source, streaming = false) }

    private suspend fun streamed(chunks: List<String>) = OpenUISession(Fixtures.library).apply {
        for (chunk in chunks) append(chunk)
        finish()
    }

    private class Summary(val root: Any?, val tree: OpenUIElement?, val rest: Map<String, Any?>)

    private suspend fun summarize(session: OpenUISession): Summary {
        session.awaitIdle()
        val frame = session.frame.value
        val result = session.parseResult!!
        // Set arguments are evaluated "with the state at stream end": the declared defaults.
        val context = EvaluationContext(state = result.stateDeclarations)
        // No tool exists here, so each query's fetch reports tool-not-found; the fixtures list only
        // what the program itself got wrong.
        val errors = frame.errors.filter { it.toolName == null }
        return Summary(
            root = summary(frame.root?.element, result, context),
            tree = frame.root?.element,
            rest = mapOf(
                "errors" to errors.map { mapOf("code" to it.code.wire, "statementId" to it.statementId) },
                "errorObjects" to errors.map {
                    mapOf("source" to it.source.wire, "code" to it.code.wire, "statementId" to it.statementId,
                        "component" to it.component, "path" to it.path?.ifEmpty { null })
                },
                "unresolved" to result.meta.unresolved,
                "orphans" to result.meta.orphaned,
                "incomplete" to result.meta.incomplete,
                "state" to plain(result.stateDeclarations),
            ),
        )
    }

    private fun summary(v: OpenUIValue?, result: ParseResult, context: EvaluationContext): Any? = when (v) {
        null -> null
        is OpenUIElement -> mapOf(
            "type" to v.typeName,
            "props" to v.props.keys.mapNotNull { k -> summary(v.props[k], result, context)?.let { k to it } }.toMap(),
        )
        is OpenUIActionPlanValue -> mapOf("actions" to v.steps.map { step ->
            val (action, args) = when (step) {
                is ActionStep.ContinueConversation -> "ToAssistant" to listOfNotNull(step.message, step.context?.takeUnless { it.isNull }?.let(::plain))
                is ActionStep.OpenUrl -> "OpenUrl" to listOf(step.url)
                is ActionStep.SetState -> "Set" to listOf(step.target, plain(result.evaluate(step.valueAst, context)))
                is ActionStep.Reset -> "Reset" to step.targets
                is ActionStep.Run -> "Run" to listOf(step.statementId)
                is ActionStep.Custom -> step.name to (Fixtures.actionParams(step.name) ?: step.params.keys).map { summary(step.params[it], result, context) }
                is ActionStep.Unknown -> "Unknown" to emptyList()
            }
            mapOf("action" to action, "args" to args)
        })
        is ReactiveAssign -> mapOf("\$binding" to v.target)
        is OpenUIArray -> v.items.map { summary(it, result, context) }
        is OpenUIObject -> v.keys.associateWith { summary(v[it], result, context) }
        else -> plain(v)
    }

    private suspend fun check(session: OpenUISession, statements: List<String>? = null): List<String> {
        val expected = case.json("expected.json") as OpenUIObject
        val actual = summarize(session)
        val got = actual.rest + mapOf("root" to actual.root, "statements" to statements)
        val diffs = ArrayList<String>()
        fun differs(key: String) = diffs.add("$key: expected ${expected[key]?.toJson()}, got ${got[key]}")
        for (key in listOf("root", "incomplete")) if (plain(expected[key]) != got[key]) differs(key)
        for (key in listOf("state", "statements")) if (expected[key] != null && plain(expected[key]) != got[key]) differs(key)
        for (key in listOf("unresolved", "orphans")) {
            if ((plain(expected[key]) as List<*>).toSet() != (got[key] as List<*>).toSet()) differs(key)
        }
        val wantErrors = plain(expected["errors"]) as List<*>
        if (wantErrors.size != (got["errors"] as List<*>).size || !claims(wantErrors, got["errors"] as List<*>)) differs("errors")
        expected["errorObjects"]?.let { if (!claims(plain(it) as List<*>, got["errorObjects"] as List<*>)) differs("errorObjects") }

        if ("-roundtrip-" in case.id && actual.tree != null) {
            val text = "root = " + serialize(actual.tree)
            val again = summarize(batch(text)).root
            if (again != plain(expected["root"])) diffs.add("roundtrip: $text parses to $again")
        }
        return diffs
    }

    /** Each expected entry claims one actual entry that agrees on the keys it lists; fuller entries go first. */
    private fun claims(expected: List<*>, actual: List<*>): Boolean {
        val pool = actual.map { it as Map<*, *> }.toMutableList()
        return expected.map { it as Map<*, *> }.sortedByDescending { it.size }.all { want ->
            val i = pool.indexOfFirst { got -> want.all { (k, v) -> got[k] == v } }
            i >= 0 && pool.removeAt(i).let { true }
        }
    }

    /** The evaluated tree written back as OpenUI Lang: positional arguments in schema order. */
    private fun serialize(v: OpenUIValue?): String = when (v) {
        is OpenUIElement -> {
            val args = Fixtures.library.lang.componentParams(v.typeName).map { serialize(v.props[it.name]) }
            "${v.typeName}(${args.dropLastWhile { it == "null" }.joinToString(", ")})"
        }
        is OpenUIArray -> v.items.joinToString(", ", "[", "]") { serialize(it) }
        is OpenUIObject -> v.keys.joinToString(", ", "{", "}") { "$it: ${serialize(v[it])}" }
        null -> "null"
        else -> v.toJson()
    }

    private fun validation(): List<String> =
        ((case.json("validation.json") as OpenUIObject)["cases"] as OpenUIArray).items.mapIndexedNotNull { i, c ->
            val error = validateRules(c["value"] ?: OpenUIValue.NULL, parseStructuredRules(c["rules"] ?: OpenUIValue.NULL))
            if ((error == null) == c["valid"]!!.boolOrNull()) null else "case $i ${c.toJson()}: got $error"
        }
}
