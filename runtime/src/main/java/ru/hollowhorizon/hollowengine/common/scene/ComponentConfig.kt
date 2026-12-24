package ru.hollowhorizon.hollowengine.common.scene

import net.minecraft.nbt.CompoundTag
import ru.hollowhorizon.hollowengine.api.schema.GeneratedAccess
import ru.hollowhorizon.hollowengine.api.schema.SchemaField
import java.util.UUID
import java.util.WeakHashMap
import kotlin.reflect.KMutableProperty1
import kotlin.reflect.KProperty1

/** A detached attachment. Only explicit overrides are stored, including explicit nulls. */
class ComponentConfig private constructor(
    val type: ComponentType<*>,
    private val raw: CompoundTag,
    private val values: Map<Int, Any?>,
    private val defaults: Map<Int, Any?> = emptyMap(),
) {
    internal constructor(type: ComponentType<*>) : this(type, SceneComponentData.initial(type), emptyMap())

    operator fun contains(field: SchemaField) = field.index in values
    operator fun get(field: SchemaField) = values.getOrDefault(field.index, defaults[field.index])
    inline fun <reified T : Any> isType() = T::class.java.isAssignableFrom(type.type.java)

    @Suppress("UNCHECKED_CAST")
    operator fun <T> get(property: KProperty1<*, T>): T = get(property.name) as T

    fun <T> with(property: KMutableProperty1<*, T>, value: T) = with(property.name, value)

    fun refAddress(name: String) = get(name) as? SceneAddress

    internal fun withDefaults(defaults: Map<Int, Any?>): ComponentConfig =
        if (defaults.isEmpty()) this else ComponentConfig(type, raw, values, defaults)

    internal val fullySpecified get() = values.size == type.schema.configuration.size
    internal val complete get() = type.schema.configuration.all {
        it.codec?.descriptor?.isNullable == true || it in this || it.index in defaults
    }

    operator fun get(name: String) = get(type.schema.property(name))

    fun with(name: String, value: Any?) = with(type.schema.property(name), value)

    fun with(field: SchemaField, value: Any?): ComponentConfig {
        require(type.schema[field.key] === field)
        val fields = type.codec.saveFields(setOf(field.key), { value })
        return changed(field, fields)
    }

    fun reset(field: SchemaField): ComponentConfig {
        require(type.schema[field.key] === field)
        return changed(field, null)
    }

    private fun changed(field: SchemaField, fields: CompoundTag?): ComponentConfig {
        val copy = raw.copy()
        val data = copy.getCompound("data")
        data.remove(field.key)
        if (fields != null) data.merge(fields)
        val next = if (fields == null) values - field.index else values + type.codec.readFields(fields)
        return ComponentConfig(type, copy, next, defaults)
    }

    internal fun operation(path: List<String> = emptyList(), id: UUID = UUID.randomUUID()) =
        PrefabOp.SetComponent(path, id, encode(true))

    internal fun encode(enabled: Boolean) = raw.copy().apply { putBoolean("enabled", enabled) }

    internal fun sameFields(other: ComponentConfig) =
        type.id == other.type.id && raw.get("data") == other.raw.get("data")

    internal companion object {
        inline fun <reified T : Component> of() = ComponentConfig(requireNotNull(ComponentRegistry.ofOrNull(T::class)))

        fun snapshot(component: Component, syncOnly: Boolean = false): ComponentConfig {
            val type = requireNotNull(ComponentRegistry.typeOf(component))
            return read(type, requireNotNull(SceneComponentData.encode(component, true, syncOnly)))
        }

        fun read(type: ComponentType<*>, tag: CompoundTag): ComponentConfig {
            val raw = tag.copy()
            val data = requireNotNull(raw.get("data") as? CompoundTag)
            return ComponentConfig(type, raw, type.codec.readFields(data))
        }
    }
}

internal val Any.componentClass: Class<*>
    get() = if (this is ComponentConfig) type.type.java else javaClass

internal inline fun <reified T : Any> Any.hasComponentType() = T::class.java.isAssignableFrom(componentClass)

internal inline fun <reified T : Component> ComponentOwner.configEntry(includeDisabled: Boolean = false) =
    components.entries.firstOrNull { (id, value) ->
        value is ComponentConfig && value.isType<T>() && (includeDisabled || componentEnabled(id))
    }

internal inline fun <reified T : Component> ComponentOwner.config(includeDisabled: Boolean = false) =
    configEntry<T>(includeDisabled)?.value as? ComponentConfig

internal inline fun <reified T : Component> ComponentOwner.hasType(includeDisabled: Boolean = false) =
    components.any { (id, value) -> value.hasComponentType<T>() && (includeDisabled || componentEnabled(id)) }

/** Store authored values without binding components to a runtime. */
internal interface ComponentDocument

/** Captured once, before applying authored values. Only the simulation installs this extension. */
internal class ComponentDefaults {
    private val values = WeakHashMap<Component, Map<Int, Any?>>()

    fun capture(instance: Component, type: ComponentType<*>) {
        val fields = instance as GeneratedAccess
        values[instance] = type.schema.configuration.associate { field ->
            field.index to fields.heCopyField(field.index, fields.heRead(field.index))
        }
    }

    fun resolve(instance: Component, config: ComponentConfig): ComponentConfig =
        values[instance]?.let(config::withDefaults) ?: config

    fun resetMissing(instance: Component, type: ComponentType<*>, data: CompoundTag) {
        val defaults = values[instance] ?: return
        val access = instance as GeneratedAccess
        for (field in type.schema.configuration) {
            if (!data.contains(field.key)) access.heAssign(field.index, access.heCopyField(field.index, defaults[field.index]))
        }
    }
}
