package ru.hollowhorizon.hollowengine.api.schema

import kotlinx.serialization.KSerializer
import kotlinx.serialization.serializer
import java.lang.invoke.MethodHandles
import java.lang.invoke.MethodType

/** Marker added to data classes by the FIR plugin, also available in the scripting IDE. */
interface ComponentSpec

/** Binary contract between the compiler plugin and runtime. Indices never escape their schema. */
interface GeneratedAccess {
    fun heDescribe(sink: SchemaBuilder)
    fun heRead(index: Int): Any?
    fun heWrite(index: Int, value: Any?)
    fun heAssign(index: Int, value: Any?) {
        val observer = heBinding()
        if (observer == null) heWrite(index, value) else observer.write(index, value)
    }
    fun heBinding(): SchemaBinding?
    fun heBind(binding: SchemaBinding?)
}

/** Only values nested in a component and data specs may be copied. */
interface GeneratedData : GeneratedAccess {
    fun heSnapshot(mode: SnapshotMode): GeneratedAccess
    fun heCopy(source: SchemaValues): Any
}

fun interface SchemaValues {
    fun value(index: Int): Any?
}

interface SchemaBinding {
    fun checkAccess() = Unit
    fun write(index: Int, value: Any?)
}

fun readFieldValue(owner: GeneratedAccess, value: Any?): Any? {
    owner.heBinding()?.checkAccess()
    return if (value != null && value.javaClass.isArray && owner.heBinding() != null) detached(value) else value
}

data class SchemaField(
    val index: Int,
    val name: String,
    val key: String,
    val mutable: Boolean,
    val serialized: Boolean,
    val synced: Boolean,
    val persistent: Boolean,
    val codec: KSerializer<Any?>?,
    val animatable: Boolean,
)

class SchemaBuilder internal constructor() {
    internal val fields = mutableListOf<SchemaField>()

    fun field(
        name: String, key: String, mutable: Boolean, serialized: Boolean, synced: Boolean,
        persistent: Boolean, codec: KSerializer<Any?>?, animatable: Boolean,
    ) {
        fields += SchemaField(fields.size, name, key, mutable, serialized, synced, persistent, codec, animatable)
    }
}

@Suppress("UNCHECKED_CAST", "unused")
inline fun <reified T> fieldCodec(): KSerializer<Any?> = serializer<T>() as KSerializer<Any?>

/** Per-class metadata. No global class-keyed registry keeps unloaded addon classes alive. */
class ComponentSchema private constructor(val fields: List<SchemaField>) {
    private val byKey = fields.filter { it.serialized }.associateBy { it.key }
    private val byName = fields.associateBy { it.name }
    val configuration = fields.filter { it.serialized }
    val persistent = fields.filter { it.persistent }
    internal val stateCodec by lazy { ComponentCodec<Any>("ComponentState", persistent) }
    val synced = fields.filter { it.synced }.sortedBy { it.key }
    internal val syncCodec by lazy { ComponentCodec<Any>("ComponentSync", synced) }

    init {
        require(fields.distinctBy { it.key }.size == fields.size) { "Duplicate field key in $fields" }
    }

    operator fun get(serialKey: String): SchemaField? = byKey[serialKey]
    fun property(name: String): SchemaField = byName.getValue(name)

    companion object {
        private class Slot {
            @Volatile
            var schema: ComponentSchema? = null
        }

        private val schemas = object : ClassValue<Slot>() {
            override fun computeValue(type: Class<*>) = Slot()
        }

        fun of(value: Any): ComponentSchema? {
            if (value !is GeneratedAccess) return null
            return of(value.javaClass, value::heDescribe)
        }

        fun forClass(type: Class<*>): ComponentSchema = of(type) { builder ->
            val signature = MethodType.methodType(Void.TYPE, SchemaBuilder::class.java)
            MethodHandles.publicLookup().findStatic(type, "heFields", signature).invoke(builder)
        }

        private fun of(type: Class<*>, describe: (SchemaBuilder) -> Unit): ComponentSchema {
            val slot = schemas.get(type)
            return slot.schema ?: synchronized(slot) {
                slot.schema ?: ComponentSchema(SchemaBuilder().also(describe).fields.toList()).also {
                    slot.schema = it
                }
            }
        }
    }
}

fun ComponentSpec.schema(): ComponentSchema = requireNotNull(ComponentSchema.of(this))
