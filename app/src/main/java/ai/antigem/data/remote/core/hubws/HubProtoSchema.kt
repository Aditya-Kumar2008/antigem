package ai.antigem.data.remote.core.hubws

import com.squareup.wire.ProtoAdapter
import com.squareup.wire.WireEnum
import com.squareup.wire.WireField
import java.util.concurrent.ConcurrentHashMap

/*
 * What the hub's proto3 JSON looks like for each of the app's Wire messages, read once per class from the generated
 * code (@WireField). HubProtoJson turns JSON into protobuf bytes with it (and back), so the generated ADAPTERs still
 * build every message, exactly as on the gRPC path.
 *
 * The app's proto is a flattened copy of the hub's (proto_generator), which differs from the hub's JSON in a few ways,
 * all checked against agy 1.5.20 (its web UI's descriptors and a fresh proto_generator dump):
 *  - Timestamp, Duration, Any and Empty are local copies of google.protobuf's, which have their own JSON forms
 *    ("2026-11-29T12:52:37.696Z", "1.5s", {"@type": …}). Every field of these types is the google.protobuf one.
 *    Struct / Value / ListValue / Field are NOT: they are genai.* messages with plain message JSON.
 *  - Enum constants that collided in the single package were renamed with the enum's name in front
 *    (MODELTIER_MODEL_TIER_FLASH for MODEL_TIER_FLASH): the hub's name is accepted too (enumAliases).
 *  - Three fields Google renamed since the proto was made (same number): renamedFields.
 *  - grouped_models (newer than the proto) is kept in the unknown fields, where AgyModelService reads it: extraFields.
 */

internal enum class ScalarType { BOOL, INT32, UINT32, SINT32, FIXED32, SFIXED32, INT64, UINT64, SINT64, FIXED64, SFIXED64, FLOAT, DOUBLE, STRING, BYTES }

internal sealed class ValueKind {
    class Scalar(val type: ScalarType) : ValueKind()
    class Enum(val info: EnumInfo) : ValueKind()
    /** Lazy, so messages that contain themselves (Value → Struct → Field → Value) can be described. */
    class Msg(private val load: () -> MessageSchema) : ValueKind() {
        val schema: MessageSchema by lazy(load)
    }
}

internal class FieldSchema(
    val tag: Int,
    /** The name written to the hub: its current JSON name. */
    val jsonName: String,
    /** Every name accepted from the hub (the JSON name, the proto name, the old name of a renamed field). */
    val acceptNames: List<String>,
    val repeated: Boolean,
    /** Map fields: the key's type (the value is [value]). */
    val mapKey: ScalarType?,
    val value: ValueKind,
)

internal enum class WellKnown { NONE, TIMESTAMP, DURATION, ANY, EMPTY }

internal class MessageSchema(val name: String, val wellKnown: WellKnown, val fields: List<FieldSchema>) {
    val byTag: Map<Int, FieldSchema> = fields.associateBy { it.tag }
    val byName: Map<String, FieldSchema> = HashMap<String, FieldSchema>().also { m ->
        for (f in fields) for (n in f.acceptNames) m.putIfAbsent(n, f)
    }
}

internal class EnumInfo(
    val name: String,
    /** Names (ours and the hub's) → number. */
    val byName: Map<String, Int>,
    /** Number → the hub's name, for readable output (tests). The hub is sent numbers. */
    val hubName: Map<Int, String>,
    /** google.protobuf.NullValue: JSON `null`. */
    val isNullValue: Boolean,
)

internal object HubProtoSchema {
    private const val PKG = "exa.language_server_pb."
    private const val WIRE_ADAPTER = "com.squareup.wire.ProtoAdapter#"

    private val messages = ConcurrentHashMap<Class<*>, MessageSchema>()
    private val enums = ConcurrentHashMap<Class<*>, EnumInfo>()

    /**
     * Fields Google renamed after the app's proto was made, by number: our class → (field number → the hub's JSON
     * name). From comparing the app proto with a proto_generator dump of agy 1.5.20 (3 renames, all strings).
     */
    private val renamedFields: Map<String, Map<Int, String>> = mapOf(
        "${PKG}ManageTaskCallStep" to mapOf(2 to "taskId"),
        "${PKG}Task" to mapOf(1 to "taskId"),
        "${PKG}ToolSourceMetadata" to mapOf(4 to "title"),
    )

    /**
     * Fields newer than the app's proto that the app still reads from a message's unknown fields. Written into the
     * protobuf bytes with their field numbers, so they land in unknownFields exactly as they do over gRPC.
     */
    private val extraFields: Map<String, () -> List<FieldSchema>> = mapOf(
        // FetchAvailableModelsResponse.grouped_models = 16: map<string, ModelVariantList{1 display_name,
        // 2 repeated supported_thinking_levels{1 thinking_suffix, 2 thinking_display_name}}> (AgyModelService)
        "${PKG}FetchAvailableModelsResponse" to {
            val level = MessageSchema(
                "ThinkingLevel", WellKnown.NONE,
                listOf(synthetic(1, "thinking_suffix", ScalarType.STRING), synthetic(2, "thinking_display_name", ScalarType.STRING)),
            )
            val variants = MessageSchema(
                "ModelVariantList", WellKnown.NONE,
                listOf(
                    synthetic(1, "display_name", ScalarType.STRING),
                    FieldSchema(2, "supportedThinkingLevels", listOf("supportedThinkingLevels", "supported_thinking_levels"), true, null, ValueKind.Msg { level }),
                ),
            )
            listOf(FieldSchema(16, "groupedModels", listOf("groupedModels", "grouped_models"), false, ScalarType.STRING, ValueKind.Msg { variants }))
        },
    )

    private fun synthetic(tag: Int, protoName: String, type: ScalarType): FieldSchema {
        val json = jsonNameOf(protoName)
        return FieldSchema(tag, json, listOf(json, protoName).distinct(), false, null, ValueKind.Scalar(type))
    }

    fun of(adapter: ProtoAdapter<*>): MessageSchema =
        of(adapter.type?.java ?: throw IllegalArgumentException("adapter without a type: $adapter"))

    fun of(cls: Class<*>): MessageSchema = messages[cls] ?: build(cls).let { messages.putIfAbsent(cls, it) ?: it }

    fun enumOf(cls: Class<*>): EnumInfo = enums[cls] ?: buildEnum(cls).let { enums.putIfAbsent(cls, it) ?: it }

    /**
     * protoc's JSON name: underscores dropped, the letter after one upper-cased ("null_value" → "nullValue"). Wire
     * writes the same into @WireField.jsonName, but only when it differs from the field name.
     */
    fun jsonNameOf(protoName: String): String {
        val sb = StringBuilder(protoName.length)
        var upper = false
        for (c in protoName) {
            if (c == '_') upper = true
            else if (upper) { sb.append(c.uppercaseChar()); upper = false }
            else sb.append(c)
        }
        return sb.toString()
    }

    private fun build(cls: Class<*>): MessageSchema {
        val wellKnown = if (cls.name.startsWith(PKG)) when (cls.name.removePrefix(PKG)) {
            "Timestamp" -> WellKnown.TIMESTAMP
            "Duration" -> WellKnown.DURATION
            "Any" -> WellKnown.ANY
            "Empty" -> WellKnown.EMPTY
            else -> WellKnown.NONE
        } else WellKnown.NONE
        val renamed = renamedFields[cls.name].orEmpty()
        val fields = ArrayList<FieldSchema>()
        for (f in cls.declaredFields) {
            val wf = f.getAnnotation(WireField::class.java) ?: continue
            val protoName = wf.declaredName.ifEmpty { f.name }
            val ourJson = wf.jsonName.ifEmpty { jsonNameOf(protoName) }
            val hubJson = renamed[wf.tag]
            val accept = listOfNotNull(hubJson, ourJson, protoName, hubJson?.let(::protoNameOf)).distinct()
            val isMap = wf.keyAdapter.isNotEmpty()
            fields += FieldSchema(
                tag = wf.tag,
                jsonName = hubJson ?: ourJson,
                acceptNames = accept,
                repeated = !isMap && wf.label.isRepeated,
                mapKey = if (isMap) scalarOf(wf.keyAdapter) ?: continue else null,
                value = kindOf(wf.adapter, cls.classLoader) ?: continue,
            )
        }
        extraFields[cls.name]?.invoke()?.let { extra -> fields += extra.filter { e -> fields.none { it.tag == e.tag } } }
        fields.sortBy { it.tag }
        return MessageSchema(cls.name, wellKnown, fields)
    }

    /** "taskId" → "task_id": the hub accepts both, and the old proto name of a renamed field is tried too. */
    private fun protoNameOf(json: String): String = buildString {
        for (c in json) if (c.isUpperCase()) append('_').append(c.lowercaseChar()) else append(c)
    }

    private fun scalarOf(adapter: String): ScalarType? {
        if (!adapter.startsWith(WIRE_ADAPTER)) return null
        return when (adapter.removePrefix(WIRE_ADAPTER)) {
            "BOOL" -> ScalarType.BOOL
            "INT32" -> ScalarType.INT32
            "UINT32" -> ScalarType.UINT32
            "SINT32" -> ScalarType.SINT32
            "FIXED32" -> ScalarType.FIXED32
            "SFIXED32" -> ScalarType.SFIXED32
            "INT64" -> ScalarType.INT64
            "UINT64" -> ScalarType.UINT64
            "SINT64" -> ScalarType.SINT64
            "FIXED64" -> ScalarType.FIXED64
            "SFIXED64" -> ScalarType.SFIXED64
            "FLOAT" -> ScalarType.FLOAT
            "DOUBLE" -> ScalarType.DOUBLE
            "STRING" -> ScalarType.STRING
            "BYTES" -> ScalarType.BYTES
            else -> null // Wire's own well-known-type adapters: the app's proto has none
        }
    }

    private fun kindOf(adapter: String, loader: ClassLoader?): ValueKind? {
        scalarOf(adapter)?.let { return ValueKind.Scalar(it) }
        if (adapter.startsWith(WIRE_ADAPTER)) return null
        val type = classOf(adapter.substringBefore('#'), loader) ?: return null
        return if (WireEnum::class.java.isAssignableFrom(type)) ValueKind.Enum(enumOf(type))
        else ValueKind.Msg { of(type) }
    }

    /** "pkg.Outer.Inner" may name a nested class ("pkg.Outer$Inner"). */
    private fun classOf(name: String, loader: ClassLoader?): Class<*>? {
        var n = name
        while (true) {
            runCatching { return Class.forName(n, false, loader) }
            val dot = n.lastIndexOf('.')
            if (dot < 0) return null
            n = n.substring(0, dot) + '$' + n.substring(dot + 1)
        }
    }

    private fun buildEnum(cls: Class<*>): EnumInfo {
        val byName = HashMap<String, Int>()
        val hubName = HashMap<Int, String>()
        val constants = cls.enumConstants.orEmpty()
        for (c in constants) byName[(c as Enum<*>).name] = (c as WireEnum).value
        // the flattener's prefix for colliding constants: the enum's name upper-cased ("ModelTier" → "MODELTIER_",
        // "LanguageServer_ClientTrajectoryVerbosity" → "LANGUAGESERVER_CLIENTTRAJECTORYVERBOSITY_")
        val prefix = cls.simpleName.uppercase() + "_"
        // for a one-word enum ("Model") the same prefix is also the usual one ("MODEL_PLACEHOLDER_M26" is the hub's
        // own name): there only a doubled one ("MODEL_MODEL_X") is the flattener's
        val natural = prefix == snakeOf(cls.simpleName) + "_"
        for (c in constants) {
            val name = (c as Enum<*>).name
            val value = (c as WireEnum).value
            val stripped = name.removePrefix(prefix).takeIf { name.startsWith(prefix) && it.isNotEmpty() && it !in byName }
            // both names are accepted from the hub either way
            if (stripped != null) byName.putIfAbsent(stripped, value)
            val hub = stripped?.takeIf { !natural || it.startsWith(prefix) }
            hubName.putIfAbsent(value, hub ?: name)
        }
        return EnumInfo(cls.name, byName, hubName, cls.name == "${PKG}NullValue")
    }

    /** "ModelTier" → "MODEL_TIER", "Genai_MediaResolution" → "GENAI_MEDIA_RESOLUTION". */
    private fun snakeOf(name: String): String = buildString {
        name.forEachIndexed { i, c ->
            if (c.isUpperCase() && i > 0 && name[i - 1] != '_' && !name[i - 1].isUpperCase()) append('_')
            append(c.uppercaseChar())
        }
    }
}
