package dev.shinyaigeek.openui.notification.runtime

import com.openui.lang.ActionStep
import com.openui.lang.EvaluationContext
import com.openui.lang.MutationResult
import com.openui.lang.OpenUIActionPlanValue
import com.openui.lang.OpenUIArray
import com.openui.lang.OpenUIElement
import com.openui.lang.OpenUIError
import com.openui.lang.OpenUIErrorCode
import com.openui.lang.OpenUIErrorSource
import com.openui.lang.OpenUIObject
import com.openui.lang.OpenUIValue
import com.openui.lang.ParseResult
import com.openui.lang.ReactiveAssign
import com.openui.lang.RefType
import com.openui.lang.Store
import com.openui.lang.StreamParser
import com.openui.lang.parseStructuredRules
import com.openui.lang.validateRules
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One evaluation of the program: what a renderer draws. Immutable. */
class Frame internal constructor(
    val root: Node?,
    val streaming: Boolean,
    val errors: List<OpenUIError>,
    val loading: Boolean,
    /** Counts evaluations, so two frames of equal trees are still told apart. */
    val revision: Int,
) {
    /** Every component in the tree, root first. */
    fun nodes(): Sequence<Node> = root?.let { sequenceOf(it) + it.descendants() } ?: emptySequence()

    fun find(key: String): Node? = nodes().firstOrNull { it.key == key }

    /** How much there is to draw: every component and every value in its props counts one. */
    val weight: Int by lazy { root?.let { weigh(it.element) } ?: 0 }

    private fun weigh(value: OpenUIValue?): Int = when (value) {
        is OpenUIElement -> 1 + value.props.keys.sumOf { weigh(value.props[it]) }
        is OpenUIArray -> value.items.sumOf(::weigh)
        is OpenUIObject -> value.keys.sumOf { weigh(value[it]) }
        null -> 0
        else -> 1
    }

    companion object {
        val Empty = Frame(null, streaming = false, errors = emptyList(), loading = false, revision = 0)
    }
}

/**
 * Everything needed to draw the same notification again in a new process: the text received so far, the
 * values the person entered, the view state, and the query results already fetched.
 */
data class SavedSession(
    val source: String,
    val streaming: Boolean,
    val state: OpenUIObject = OpenUIObject.Empty,
    val view: Map<String, String> = emptyMap(),
    val queries: OpenUIObject = OpenUIObject.Empty,
) {
    fun toJson(): String = OpenUIObject.of(
        "source" to OpenUIValue.of(source),
        "streaming" to OpenUIValue.of(streaming),
        "state" to state,
        "view" to OpenUIObject(view.map { it.key to OpenUIValue.of(it.value) }),
        "queries" to queries,
    ).toJson()

    companion object {
        fun fromJson(json: String): SavedSession? {
            val o = runCatching { OpenUIValue.fromJson(json) }.getOrNull() as? OpenUIObject ?: return null
            val view = o["view"] as? OpenUIObject
            return SavedSession(
                source = o["source"]?.stringOrNull() ?: return null,
                streaming = o["streaming"]?.boolOrNull() == true,
                state = o["state"] as? OpenUIObject ?: OpenUIObject.Empty,
                view = view?.keys?.mapNotNull { k -> view[k]?.stringOrNull()?.let { k to it } }?.toMap() ?: emptyMap(),
                queries = o["queries"] as? OpenUIObject ?: OpenUIObject.Empty,
            )
        }
    }
}

/**
 * The headless runtime of one OpenUI Lang message: it parses the text as it streams, holds the
 * state store, runs queries, mutations and action plans, and publishes a [Frame] after every
 * change. It draws nothing and imports nothing from Android, so the same code runs behind a
 * notification and in a JVM test.
 *
 * All work is confined to one thread at a time. Tools and [onAction] are suspended calls made
 * from that confinement; other events interleave while they wait, as on a JavaScript event loop.
 */
class OpenUISession(
    private val library: RuntimeLibrary,
    private val tools: ToolProvider = ToolProvider.None,
    saved: SavedSession? = null,
    private val onAction: suspend (ActionEvent) -> Unit = {},
) {
    private val confined = Dispatchers.Default.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + confined)

    private val text = StringBuilder()
    private var parser: StreamParser? = null
    private var result: ParseResult? = null
    private var streaming = false

    private val store = Store()
    /** Restored `$variable` values, applied when their declaration has arrived. */
    private var restored: OpenUIObject = OpenUIObject.Empty
    /** Store keys the person wrote; only these are saved, so a later default can still change the rest. */
    private val written = LinkedHashSet<String>()
    private val view = LinkedHashMap<String, String>()
    private var fieldErrors: Map<String, Map<String, String>> = emptyMap()

    private class Query(var key: String, var value: OpenUIValue?, var job: Job? = null, var error: OpenUIError? = null)

    private val queries = LinkedHashMap<String, Query>()
    private val mutations = HashMap<String, MutationResult>()
    private val mutationErrors = LinkedHashMap<String, OpenUIError>()
    private var revision = 0

    private val frames = MutableStateFlow(Frame.Empty)
    val frame: StateFlow<Frame> get() = frames

    init {
        if (saved != null) {
            val bindings = ArrayList<Pair<String, OpenUIValue>>()
            for (k in saved.state.keys) {
                val v = saved.state[k] ?: continue
                written.add(k)
                if (k.startsWith("$")) bindings.add(k to v) else store.set(k, v)
            }
            restored = OpenUIObject(bindings)
            view.putAll(saved.view)
            for (id in saved.queries.keys) {
                val q = saved.queries[id] as? OpenUIObject ?: continue
                queries[id] = Query(q["key"]?.stringOrNull() ?: continue, q["value"])
            }
            text.append(saved.source)
            streaming = saved.streaming
            parse { library.lang.stream().also { if (streaming) parser = it }.set(saved.source, complete = !streaming) }
            refresh()
        }
    }

    // ---- The stream ----

    /** Starts a new message, dropping the text and query results of the last one. Entered values stay. */
    suspend fun replace(source: String, streaming: Boolean) = withContext(confined) {
        text.setLength(0)
        text.append(source)
        this@OpenUISession.streaming = streaming
        fieldErrors = emptyMap()
        val s = library.lang.stream()
        parser = if (streaming) s else null
        parse { s.set(source, complete = !streaming) }
        refresh()
    }

    /** Adds a chunk of the answer as it arrives. */
    suspend fun append(chunk: String) = withContext(confined) {
        if (chunk.isEmpty()) return@withContext
        text.append(chunk)
        streaming = true
        parse { parser?.push(chunk) ?: library.lang.stream().also { parser = it }.set(text.toString()) }
        refresh()
    }

    /** The answer is complete: queries start and buttons run. */
    suspend fun finish() = withContext(confined) {
        if (!streaming) return@withContext
        streaming = false
        parse { parser?.finish() ?: library.lang.stream().set(text.toString(), complete = true) }
        parser = null
        refresh()
    }

    private var parseError: OpenUIError? = null

    private fun parse(run: () -> ParseResult) {
        result = try {
            run().also { parseError = null }
        } catch (e: Exception) {
            parser = null
            parseError = OpenUIError(OpenUIErrorSource.Parser, OpenUIErrorCode.ParseException, "Parser crashed: ${e.message ?: e}")
            null
        }
    }

    // ---- Evaluation ----

    /** The state the evaluator reads: a stored field entry `{value: x}` reads as `x`. */
    private fun evaluationState(): OpenUIObject {
        val snap = store.snapshot
        if (snap.keys.none { (snap[it] as? OpenUIObject)?.get("value") != null }) return snap
        return OpenUIObject(snap.keys.map { k -> val v = snap[k]!!; k to ((v as? OpenUIObject)?.get("value") ?: v) })
    }

    private fun context(errors: MutableList<OpenUIError>?): EvaluationContext = EvaluationContext(
        state = evaluationState(),
        queryResults = queries.mapNotNull { (id, q) -> q.value?.let { id to it } }.toMap(),
        mutationResults = mutations,
        reportError = { errors?.add(it) },
        // While the answer streams no query is registered, so a reference reads null (as react-lang).
        registeredQueries = if (streaming) emptySet() else queries.keys,
    )

    /** Evaluates the tree, starts the queries it needs, and publishes the frame. */
    private fun refresh() {
        val r = result
        val errors = ArrayList<OpenUIError>()
        val root = if (r == null) null else {
            store.initialize(r.stateDeclarations, restored)
            if (!streaming) syncQueries(r)
            if (r.hasRoot) evaluate(r, errors) else null
        }
        val all = buildList {
            parseError?.let(::add)
            if (!streaming && r != null) {
                addAll(r.meta.errors)
                addAll(errors)
                queries.values.mapNotNullTo(this) { it.error }
                addAll(mutationErrors.values)
            }
        }
        val state = FrameState(library, store.snapshot, view.toMap(), fieldErrors)
        frames.value = Frame(
            root = root?.let { Node("root", it, null, state) },
            streaming = streaming,
            errors = all,
            loading = queries.values.any { it.job?.isActive == true },
            revision = ++revision,
        )
    }

    private fun evaluate(r: ParseResult, errors: MutableList<OpenUIError>) = try {
        r.evaluateRoot(context(errors))
    } catch (e: Exception) {
        errors.add(OpenUIError(OpenUIErrorSource.Runtime, OpenUIErrorCode.RuntimeError, "Prop evaluation failed: ${e.message ?: e}"))
        frames.value.root?.element
    }

    /** Registers every query statement and fetches the ones whose tool or arguments changed. */
    private fun syncQueries(r: ParseResult) {
        val declared = r.queryStatements.map { it.statementId }.toSet()
        queries.keys.retainAll { id -> (id in declared).also { if (!it) queries[id]?.job?.cancel() } }
        // A query may read another query's result, so every query is registered before any is evaluated.
        for (id in declared) queries.getOrPut(id) { Query(key = "", value = null) }
        for (statement in r.queryStatements) {
            val node = r.toQueryNode(statement, context(null))
            val query = queries.getValue(statement.statementId)
            if (query.key != node.cacheKey) fetch(query, node.cacheKey, node.toolName, node.args, statement.statementId)
        }
    }

    private fun fetch(query: Query, key: String, toolName: String, args: OpenUIValue, id: String) {
        query.job?.cancel()
        query.key = key
        query.job = scope.launch {
            val outcome = call(OpenUIErrorSource.Query, "Query", id, toolName, args)
            query.error = outcome.exceptionOrNull()?.let { (it as ToolFailure).error }
            outcome.getOrNull()?.let { query.value = it }
            query.job = null
            refresh()
        }
    }

    private class ToolFailure(val error: OpenUIError) : Exception(error.message)

    private suspend fun call(source: OpenUIErrorSource, kind: String, id: String, toolName: String, args: OpenUIValue): Result<OpenUIValue> {
        val tool = tools.tool(toolName) ?: return Result.failure(ToolFailure(OpenUIError(
            source, OpenUIErrorCode.ToolNotFound, "$kind tool \"$toolName\" not found", id, kind, toolName = toolName)))
        return try {
            Result.success(tool(args))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(ToolFailure(OpenUIError(
                source, OpenUIErrorCode.ToolError, "$kind \"$toolName\" failed: ${e.message ?: e}", id, kind, toolName = toolName)))
        }
    }

    // ---- Interactions ----

    /** Applies what the person did. Returns when its action plan has run (mutations included). */
    suspend fun dispatch(interaction: Interaction) = withContext(confined) {
        if (interaction is Interaction.SetView) {
            if (interaction.value == null) view.remove(interaction.node) else view[interaction.node] = interaction.value
            return@withContext refresh()
        }
        val node = frames.value.find(interaction.node) ?: return@withContext
        when (interaction) {
            is Interaction.Press -> press(node, interaction)
            is Interaction.SetField -> setField(node, interaction.prop, interaction.value, interaction.componentType)
            is Interaction.SetFieldEntry -> {
                val current = node.fieldValue(interaction.prop) as? OpenUIObject
                val entries = current?.keys.orEmpty().filter { it != interaction.entry }.map { it to current!![it]!! }
                setField(node, interaction.prop, OpenUIObject(entries + (interaction.entry to interaction.value)), null)
            }
            is Interaction.SetView -> Unit
        }
        refresh()
    }

    private fun write(key: String, value: OpenUIValue, pristine: Boolean = false) {
        store.set(key, value, pristine)
        if (pristine) written.remove(key) else written.add(key)
        // The store now holds the newer value; a restored one must not win again at the next parse.
        if (restored[key] != null) restored = OpenUIObject(restored.keys.filter { it != key }.map { it to restored[it]!! })
    }

    private fun setField(node: Node, prop: String, value: OpenUIValue, componentType: String?) {
        val binding = node.element.props[prop] as? ReactiveAssign
        when {
            binding != null -> write(binding.target, (result ?: return).setValue(binding, value, context(null)))
            library.role(node.type) != Role.Field -> return
            else -> {
                val name = node.string("name") ?: return
                val wrapped = OpenUIObject(listOfNotNull("value" to value, componentType?.let { "componentType" to OpenUIValue.of(it) }))
                val form = node.form?.name
                if (form == null) write(name, wrapped) else {
                    val fields = LinkedHashMap<String, OpenUIValue>()
                    (store.get(form) as? OpenUIObject)?.let { entry -> for (k in entry.keys) fields[k] = entry[k]!! }
                    fields[name] = wrapped
                    write(form, OpenUIObject(fields.toList()))
                }
            }
        }
        node.form?.let { validateField(it, node, value) }
    }

    private fun rulesOf(field: Node) = field["rules"]?.let(::parseStructuredRules).orEmpty()

    /** An edit re-checks only its own field, so a fixed mistake clears at once. */
    private fun validateField(form: FormScope, field: Node, value: OpenUIValue) {
        val name = field.string("name") ?: return
        val rules = rulesOf(field).ifEmpty { return }
        val errors = fieldErrors[form.key].orEmpty().toMutableMap()
        validateRules(value, rules)?.let { errors[name] = it } ?: errors.remove(name)
        fieldErrors = fieldErrors + (form.key to errors)
    }

    /** Checks every field of the form against its `rules`; true when all pass. */
    private fun validateForm(form: FormScope): Boolean {
        val formNode = frames.value.find(form.key) ?: return true
        val errors = LinkedHashMap<String, String>()
        for (field in formNode.descendants()) {
            if (library.role(field.type) != Role.Field || field.form != form) continue
            val name = field.string("name") ?: continue
            val rules = rulesOf(field).ifEmpty { continue }
            validateRules(field.fieldValue() ?: OpenUIValue.NULL, rules)?.let { errors[name] = it }
        }
        fieldErrors = fieldErrors + (form.key to errors)
        return errors.isEmpty()
    }

    /**
     * Stores each untouched field's `defaultValue`. The notification shows a default as the answer,
     * so the form is checked and sent with it.
     */
    private fun keepDefaults(form: FormScope) {
        val formNode = frames.value.find(form.key) ?: return
        var kept = false
        for (field in formNode.descendants()) {
            if (library.role(field.type) != Role.Field || field.form != form || field.fieldValue() != null) continue
            val default = field["defaultValue"]?.takeUnless { it.isNull } ?: continue
            setField(field, "value", default, null)
            kept = true
        }
        // The form is checked against the frame, which must now hold the defaults.
        if (kept) refresh()
    }

    /** The form state an event carries: the form's entry when it has one, else the whole store. */
    private fun formState(form: String?): OpenUIObject {
        val snapshot = store.snapshot
        val entry = form?.let { snapshot[it] } as? OpenUIObject ?: return snapshot
        return OpenUIObject.of(form to entry)
    }

    private suspend fun press(node: Node, press: Interaction.Press) {
        // A button does nothing until the whole answer has arrived: its plan may still be half written.
        if (streaming) return
        val form = node.form
        form?.let(::keepDefaults)
        if (press.validate && form != null && !validateForm(form)) return
        val plan = node.element.props[press.prop] as? OpenUIActionPlanValue
        suspend fun emit(type: String, params: OpenUIObject, message: String) =
            onAction(ActionEvent(type, params, message, formState(form?.name), form?.name))
        if (plan == null) return emit(ActionEvent.ContinueConversation, OpenUIObject.Empty, press.label)
        for (step in plan.steps) when (step) {
            is ActionStep.SetState -> write(step.target, result?.evaluate(step.valueAst, context(null)) ?: OpenUIValue.NULL)
            is ActionStep.Reset -> for (target in step.targets) write(target, result?.stateDeclarations?.get(target) ?: OpenUIValue.NULL, pristine = true)
            is ActionStep.Run -> when (step.refType) {
                RefType.Query -> queries[step.statementId]?.key = ""
                RefType.Mutation -> if (!mutate(step.statementId)) return
            }
            is ActionStep.ContinueConversation ->
                emit(ActionEvent.ContinueConversation, step.context?.let { OpenUIObject.of("context" to it) } ?: OpenUIObject.Empty, step.message)
            is ActionStep.OpenUrl -> emit(ActionEvent.OpenUrl, OpenUIObject.of("url" to OpenUIValue.of(step.url)), "")
            is ActionStep.Custom -> emit(step.name, step.params, "")
            is ActionStep.Unknown -> Unit
        }
    }

    /**
     * The person spoke to the assistant directly (a free reply in the shade): the next user turn,
     * with the whole page state as its form state. Not part of openui-glance's runtime.
     */
    suspend fun say(message: String) = withContext(confined) {
        if (!streaming) onAction(ActionEvent(ActionEvent.ContinueConversation, OpenUIObject.Empty, message, formState(null), null))
    }

    /** Runs a mutation and waits for its tool. False stops the plan: the tool is missing or it threw. */
    private suspend fun mutate(id: String): Boolean {
        val r = result ?: return false
        val statement = r.mutationStatements.firstOrNull { it.statementId == id } ?: return false
        if (mutations[id]?.status == MutationResult.Status.Loading) return false
        val node = r.toMutationNode(statement, context(null))
        mutations[id] = MutationResult(MutationResult.Status.Loading)
        refresh()
        val outcome = call(OpenUIErrorSource.Mutation, "Mutation", id, node.toolName, node.args)
        val failure = outcome.exceptionOrNull() as ToolFailure?
        if (failure == null) mutationErrors.remove(id) else mutationErrors[id] = failure.error
        mutations[id] = outcome.fold(
            { MutationResult(MutationResult.Status.Success, it) },
            { MutationResult(MutationResult.Status.Error, error = OpenUIValue.of(it.message.orEmpty())) },
        )
        return failure == null
    }

    // ---- Reading it back ----

    /** The parse of the text so far (for a conformance runner or a debugger). */
    val parseResult: ParseResult? get() = result

    /** The value stored under [key], as the program state holds it. */
    suspend fun state(key: String): OpenUIValue? = withContext(confined) { store.get(key) }

    suspend fun save(): SavedSession = withContext(confined) {
        val snapshot = store.snapshot
        SavedSession(
            source = text.toString(),
            streaming = streaming,
            state = OpenUIObject(written.mapNotNull { k -> snapshot[k]?.let { k to it } }),
            view = view.toMap(),
            queries = OpenUIObject(queries.mapNotNull { (id, q) ->
                q.value?.let { id to OpenUIObject.of("key" to OpenUIValue.of(q.key), "value" to it) }
            }),
        )
    }

    /** Waits until no query is fetching. */
    suspend fun awaitIdle() {
        while (true) {
            val running = withContext(confined) { queries.values.mapNotNull { it.job } }
            if (running.isEmpty()) return
            running.joinAll()
        }
    }

    fun close() = scope.cancel()
}
