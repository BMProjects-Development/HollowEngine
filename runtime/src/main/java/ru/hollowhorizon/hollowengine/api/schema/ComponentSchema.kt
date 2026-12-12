package ru.hollowhorizon.hollowengine.api.schema

import ru.hollowhorizon.hollowengine.common.scene.ComponentValue
import ru.hollowhorizon.hollowengine.common.scene.SourceValue
import kotlin.reflect.KProperty1

/** Marker added to data classes by the FIR plugin, also available in the scripting IDE. */
interface ComponentSpec

/** Binary contract between the compiler plugin and runtime. Indices never escape their schema. */
interface GeneratedAccess {
    fun heDescribe(sink: SchemaBuilder)
    fun heValue(index: Int): ComponentValue<Any?>
    fun heRead(index: Int): Any? = heValue(index).exact
    fun heWrite(index: Int, value: Any?) = heValue(index).replaceExact(value)
    fun heCopy(source: SchemaValues): Any
    fun heBinding(): SchemaBinding?
    fun heBind(binding: SchemaBinding?)
    fun heInvalidIndex(index: Int): Nothing = error("No accessible component property at index $index")
}

fun interface SchemaValues {
    fun value(index: Int): Any?
}

interface SchemaBinding {
    fun checkAccess() = Unit
    fun read(value: ComponentValue<*>): Any?
    fun write(index: Int, value: Any?, immediate: Boolean, persist: Boolean)
    fun source(index: Int, persisted: Boolean): SourceValue<Any?> = SourceValue.Absent
    fun previous(value: ComponentValue<*>): Any? = read(value)
    fun edit(block: (Any) -> Unit, immediate: Boolean)
}

/** Runtime entry points used by the compiler-generated accessors. */
fun createComponentValue(value: Any?, index: Int, mutable: Boolean): ComponentValue<Any?> =
    ComponentValue(value, index, mutable)

fun GeneratedAccess.bindComponentValues(binding: SchemaBinding?) {
    val schema = requireNotNull(ComponentSchema.of(this))
    for (field in schema.fields) heValue(field.index).binding = binding
}

fun ComponentValue<Any?>.readComponentValueExact(): Any? = exact

data class SchemaField(
    val index: Int,
    val name: String,
    val key: String,
    val mutable: Boolean,
    val serialized: Boolean,
    val synced: Boolean,
)

class SchemaBuilder internal constructor() {
    internal val fields = mutableListOf<SchemaField>()

    fun field(name: String, key: String, mutable: Boolean, serialized: Boolean, synced: Boolean) {
        fields += SchemaField(fields.size, name, key, mutable, serialized, synced)
    }
}

/** Per-class metadata. No global class-keyed registry keeps unloaded addon classes alive. */
class ComponentSchema private constructor(val fields: List<SchemaField>) {
    private val byKey = fields.filter { it.serialized }.associateBy { it.key }
    private val byName = fields.associateBy { it.name }
    val synced = fields.filter { it.synced }.sortedBy { it.key }

    init {
        require(byKey.size == fields.count { it.serialized }) { "Duplicate serialized field in $fields" }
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
            val slot = schemas.get(value.javaClass)
            return slot.schema ?: synchronized(slot) {
                slot.schema ?: ComponentSchema(SchemaBuilder().also(value::heDescribe).fields.toList()).also {
                        slot.schema = it
                    }
            }
        }
    }
}

fun ComponentSpec.schema(): ComponentSchema = requireNotNull(ComponentSchema.of(this))

@Suppress("UNCHECKED_CAST")
fun <T : ComponentSpec> T.set(block: T.() -> Unit) {
    val binding = (this as GeneratedAccess).heBinding()
    if (binding == null) block() else binding.edit({ block(it as T) }, immediate = true)
}

@Suppress("UNCHECKED_CAST")
fun <T : ComponentSpec, V> T.readExact(property: KProperty1<T, V>): V {
    return (this as GeneratedAccess).heValue(schema().property(property.name).index).current as V
}
