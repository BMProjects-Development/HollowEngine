package ru.hollowhorizon.hollowengine.common.scene

import ru.hollowhorizon.hollowengine.api.schema.ComponentSchema
import ru.hollowhorizon.hollowengine.api.schema.ComponentSpec
import ru.hollowhorizon.hollowengine.api.schema.GeneratedAccess
import ru.hollowhorizon.hollowengine.api.schema.SchemaPath
import ru.hollowhorizon.hollowengine.api.schema.detached
import ru.hollowhorizon.hollowengine.api.schema.schema
import java.util.UUID
import kotlin.reflect.KProperty1

sealed interface SourceValue<out T> {
    data object Absent : SourceValue<Nothing>
    data class Present<T>(val value: T) : SourceValue<T>
}

interface SceneValue<T> {
    val definition: SourceValue<T>
    val persisted: SourceValue<T>
    var current: T
    val previous: T
    fun set(value: T)
    fun modify(change: (T) -> T) { current = change(current) }
    fun setPersisted(value: T)
    fun commit() = setPersisted(current)
    fun restore() { current = persisted.requireSource("persisted") }
    fun reset() = setPersisted(definition.requireSource("definition"))
}

private fun <T> SourceValue<T>.requireSource(name: String): T = when (this) {
    is SourceValue.Present -> value
    SourceValue.Absent -> error("Component has no $name source")
}

class ComponentRef<T : Any> internal constructor(private val state: ManagedComponent) {
    val owner get() = state.owner
    val id get() = state.id
    val data: SceneValue<T> = ComponentPathValue(state, SchemaPath())
    val enabled: SceneValue<Boolean> = ComponentEnabled(state)

    @Suppress("UNCHECKED_CAST")
    val live: T get() = state.input() as T

    operator fun <V> get(property: KProperty1<T, V>): SceneValue<V> = data.child(property)

    @Suppress("UNCHECKED_CAST")
    fun edit(block: T.() -> Unit) = state.edit(SchemaPath(), false) { block(it as T) }
}

/** Access the storage behind the ordinary Kotlin property. */
@Suppress("UNCHECKED_CAST")
operator fun <T : ComponentSpec, V> T.get(property: KProperty1<T, V>): ComponentValue<V> {
    val access = this as GeneratedAccess
    access.heBinding()?.checkAccess()
    return access.heValue(schema().property(property.name).index) as ComponentValue<V>
}

@Suppress("UNCHECKED_CAST")
fun <T : Any, V> SceneValue<T>.child(property: KProperty1<T, V>): SceneValue<V> {
    return when (this) {
        is ComponentPathValue<T> -> {
            val schema = requireNotNull(ComponentSchema.of(requireNotNull(path.read(state.input()))))
            ComponentPathValue(state, path.child(schema, schema.property(property.name).index))
        }
        is ComponentValue<T> -> {
            binding?.checkAccess()
            val child = exact as? GeneratedAccess ?: error("A child property needs a component schema")
            val schema = requireNotNull(ComponentSchema.of(child))
            child.heValue(schema.property(property.name).index) as ComponentValue<V>
        }
        else -> error("Only schema-backed values have child properties")
    }
}

inline fun <reified T : Any> ComponentOwner.componentRef(id: UUID): ComponentRef<T>? =
    if (component(id) is T) findManagedRef(id) else null

@PublishedApi
internal fun <T : Any> ComponentOwner.findManagedRef(id: UUID): ComponentRef<T>? {
    val store = when (this) {
        is SceneObject -> componentSet
        is Scene -> componentSet
        else -> return null
    }
    return store.managed(id)?.let { ComponentRef(it) }
}

inline fun <reified T : Any> ComponentOwner.componentRefs(): List<ComponentRef<T>> =
    components.keys.mapNotNull { componentRef<T>(it) }

inline fun <reified T : Any> ComponentOwner.requireSingleComponent(): ComponentRef<T> =
    componentRefs<T>().single()

@Suppress("UNCHECKED_CAST")
private class ComponentPathValue<T>(
    val state: ManagedComponent,
    val path: SchemaPath,
) : SceneValue<T> {
    private fun source(root: Any?): SourceValue<T> =
        if (root == null || !path.matches(root)) SourceValue.Absent
        else SourceValue.Present(detached(path.read(root)) as T)

    override val definition get() = source(state.definition()?.value)
    override val persisted get() = source(state.persisted())
    override val previous get() = state.previous(path) as T
    override var current: T
        get() = detached(path.read(state.input())) as T
        set(value) = state.write(path, value)
    override fun set(value: T) = state.write(path, value, immediate = true)
    override fun setPersisted(value: T) = state.write(path, value, persist = true)
}

private class ComponentEnabled(private val state: ManagedComponent) : SceneValue<Boolean> {
    override val definition get() = state.definition()?.let { SourceValue.Present(it.enabled) } ?: SourceValue.Absent
    override val persisted get() = if (state.persisted() == null) SourceValue.Absent
        else SourceValue.Present(state.owner.persistedComponentEnabled(state.id))
    override val previous get() = current
    override var current: Boolean
        get() = state.enabled()
        set(value) = state.enable(value, false)
    override fun set(value: Boolean) { current = value }
    override fun setPersisted(value: Boolean) = state.enable(value, true)
}
