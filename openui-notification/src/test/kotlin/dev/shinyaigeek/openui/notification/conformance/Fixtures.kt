package dev.shinyaigeek.openui.notification.conformance

import com.openui.lang.OpenUIArray
import com.openui.lang.OpenUIFunctionImpl
import com.openui.lang.OpenUIObject
import com.openui.lang.OpenUIValue
import dev.shinyaigeek.openui.notification.runtime.Role
import dev.shinyaigeek.openui.notification.runtime.RuntimeLibrary
import java.io.File

/** The upstream `spec/fixtures/1.0` cases, vendored under `src/test/resources/fixtures`. */
object Fixtures {
    val dir = File(System.getProperty("openui.fixtures") ?: "src/test/resources/fixtures/1.0")

    val spec = OpenUIValue.fromJson(File(dir, "library.json").readText()) as OpenUIObject

    /** The fixtures' own twelve-component library, with the one function a runner must supply. */
    val library: RuntimeLibrary = RuntimeLibrary.fromSpec(
        File(dir, "library.json").readText(),
        roles = mapOf("Form" to Role.Form, "Input" to Role.Field, "Select" to Role.Field),
        functions = mapOf("Upper" to OpenUIFunctionImpl { args -> OpenUIValue.of(args["text"]?.stringOrNull().orEmpty().uppercase()) }),
    )

    /** A custom action's parameter names in schema order: the order its summary lists them in. */
    fun actionParams(name: String): List<String>? =
        (spec["schema"]["actions"][name]["params"]["properties"] as? OpenUIObject)?.keys

    class Case(val id: String, val folder: File) {
        fun has(file: String) = File(folder, file).exists()
        fun read(file: String) = File(folder, file).readText()
        fun json(file: String) = OpenUIValue.fromJson(read(file))
        override fun toString() = id
    }

    fun cases(): List<Case> = dir.listFiles { f -> f.isDirectory }!!.sorted().flatMap { area ->
        area.listFiles { f -> f.isDirectory }!!.sorted().map { Case("${area.name}/${it.name}", it) }
    }

    /** JSON as plain Kotlin values, so comparison ignores key order and number spelling. */
    fun plain(v: OpenUIValue?): Any? = when (v) {
        null -> null
        is OpenUIValue.Bool -> v.value
        is OpenUIValue.Num -> v.value
        is OpenUIValue.Str -> v.value
        is OpenUIArray -> v.items.map(::plain)
        is OpenUIObject -> v.keys.associateWith { plain(v[it]) }
        else -> if (v.isNull) null else plain(OpenUIValue.fromJson(v.toJson()))
    }
}

operator fun OpenUIValue?.get(key: String): OpenUIValue? = (this as? OpenUIObject)?.get(key)
