package ru.hollowhorizon.hollowengine.api.schema

import kotlinx.serialization.KSerializer
import kotlinx.serialization.serializer
import ru.hollowhorizon.hollowengine.common.utils.nbt.ContextualTagModule
import java.lang.invoke.MethodHandles
import java.lang.invoke.MethodType
import kotlin.reflect.KType
import kotlin.reflect.full.memberProperties
import kotlin.reflect.typeOf

interface ComponentSpec

/** FIR exposes the copy contract before IR generates indexed access to constructor fields. */
interface SchemaData : ComponentSpec, SchemaCopyable {
    override fun copyForSchema(): Any {
        val fields = this as GeneratedData
        return fields.heCopy { i -> fields.heCopyField(i, fields.heRead(i)) }
    }
}

/** Added by the compiler to components overriding onSave or onLoad. */
interface CustomPersistence

/** Binary contract between the compiler plugin and runtime. Indices never escape their schema. */
interface GeneratedAccess {
    fun heDescribe(sink: SchemaBuilder)
    fun heRead(index: Int): Any?
    fun heCopyField(index: Int, value: Any?): Any?
    fun heCopyElement(index: Int, value: Any?): Any? = error("Field $index is not a collection")
    fun heWrite(index: Int, value: Any?)
    fun heAssign(index: Int, value: Any?) {
        val observer = heBinding()
        if (observer == null) heWrite(index, value) else observer.write(index, value)
    }
    fun heBinding(): SchemaBinding?
    fun heBind(binding: SchemaBinding?)
}

/** Copies configuration without bindings, runtime state or lifecycle callbacks. */
interface GeneratedComponentConfig : GeneratedAccess {
    fun heCopyConfig(): GeneratedComponentConfig
}

interface GeneratedData : GeneratedAccess {
    fun heCopy(source: SchemaValues): Any
}

fun interface SchemaValues {
    fun value(index: Int): Any?
}

interface SchemaBinding {
    fun checkAccess() = Unit
    fun markChanged(index: Int)
    fun write(index: Int, value: Any?, replicate: Boolean = true)
}

internal fun GeneratedAccess.setLocal(index: Int, value: Any?) {
    val binding = heBinding()
    if (binding == null) heWrite(index, value) else binding.write(index, value, replicate = false)
}

fun readFieldValue(owner: GeneratedAccess, index: Int, value: Any?): Any? {
    owner.heBinding()?.checkAccess()
    return if (value != null && value.javaClass.isArray && owner.heBinding() != null) owner.heCopyField(index, value) else value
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
    val annotations: List<Annotation> = emptyList(),
    val declaredType: KType? = null,
)

class SchemaBuilder internal constructor() {
    internal val fields = mutableListOf<SchemaField>()
    internal var persistent = false
        private set
    internal var syncable = false
        private set

    fun component(persistent: Boolean, syncable: Boolean) {
        this.persistent = persistent
        this.syncable = syncable
    }

    fun field(
        name: String, key: String, mutable: Boolean, serialized: Boolean, synced: Boolean,
        persistent: Boolean, codec: KSerializer<Any?>?, animatable: Boolean,
    ) {
        fields += SchemaField(fields.size, name, key, mutable, serialized, synced, persistent, codec, animatable)
    }
}

@Suppress("unused")
inline fun <reified T> fieldCodec(): KSerializer<Any?> =
    ContextualTagModule.serializer(typeOf<T>())

/** Per-class metadata. No global class-keyed registry keeps unloaded addon classes alive. */
class ComponentSchema private constructor(
    val fields: List<SchemaField>,
    val annotations: List<Annotation>,
    retainComponent: Boolean,
    syncComponent: Boolean,
) {
    private val byKey = fields.filter { it.serialized }.associateBy { it.key }
    private val byName = fields.associateBy { it.name }
    val configuration = fields.filter { it.serialized }
    val persistentFields = fields.filter { it.persistent }
    val syncedFields = fields.filter { it.synced }.sortedBy { it.key }
    val persistent = retainComponent || persistentFields.isNotEmpty()
    val syncable = syncComponent || syncedFields.isNotEmpty()
    internal val stateCodec by lazy { ComponentCodec<Any>("ComponentState", persistentFields) }
    internal val syncCodec by lazy { ComponentCodec<Any>("ComponentSync", syncedFields) }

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
            val lookup = MethodHandles.privateLookupIn(type, MethodHandles.lookup())
            val signature = MethodType.methodType(Void.TYPE, SchemaBuilder::class.java)
            lookup.findStatic(type, "heFields", signature).invoke(builder)
        }

        private fun of(type: Class<*>, describe: (SchemaBuilder) -> Unit): ComponentSchema {
            val slot = schemas.get(type)
            return slot.schema ?: synchronized(slot) {
                slot.schema ?: run {
                    val builder = SchemaBuilder().also(describe)
                    val properties = runCatching {
                        type.kotlin.memberProperties.associateBy { it.name }
                    }.getOrDefault(emptyMap())
                    val enriched = builder.fields.map { field ->
                        val property = properties[field.name] ?: return@map field
                        field.copy(annotations = property.annotations, declaredType = property.returnType)
                    }
                    ComponentSchema(
                        enriched,
                        type.declaredAnnotations.filterNot { it is Metadata },
                        builder.persistent || CustomPersistence::class.java.isAssignableFrom(type),
                        builder.syncable,
                    )
                }.also {
                    slot.schema = it
                }
            }
        }
    }
}

fun ComponentSpec.schema(): ComponentSchema = requireNotNull(ComponentSchema.of(this))
