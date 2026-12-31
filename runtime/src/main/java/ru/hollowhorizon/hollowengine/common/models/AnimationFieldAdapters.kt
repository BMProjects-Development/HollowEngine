package ru.hollowhorizon.hollowengine.common.models

import ru.hollowhorizon.hollowengine.api.extensions.ExtensionPoints
import ru.hollowhorizon.hollowengine.api.schema.*
import ru.hollowhorizon.hollowengine.common.scene.Component
import ru.hollowhorizon.hollowengine.common.scene.ComponentConfig
import ru.hollowhorizon.hollowengine.common.scene.componentClass
import ru.hollowhorizon.hollowengine.common.ui.scene.registerUiFieldAdapters
import ru.hollowhorizon.hollowengine.common.utils.rl
import kotlin.reflect.KClass

/** Maps serialized fields to logical properties. Paired slots must be retained and restored together. */
abstract class AnimationFieldAdapter<T : Any>(val type: KClass<out T>) {
    internal open fun accepts(owner: Any) = type.isInstance(owner)
    open fun include(owner: T, field: SchemaField, after: T?): Boolean = true
    open fun read(owner: T, field: SchemaField, stored: Any?): Any? = stored
    open fun write(owner: T, field: SchemaField, value: Any?): Any = owner.writeStoredField(field, value)
    open fun companions(name: String): List<String> = emptyList()
}

/** Read the same logical property from stored overrides or a bound component. */
internal abstract class ComponentAnimationFields(type: KClass<out Component>) : AnimationFieldAdapter<Any>(type) {
    override fun accepts(owner: Any) = type.java.isAssignableFrom(owner.componentClass)

    protected fun Any.slot(name: String): Any? = when (this) {
        is ComponentConfig -> this[name]
        else -> (this as GeneratedAccess).heRead(requireNotNull(ComponentSchema.of(this)).property(name).index)
    }

    protected fun Any.writeSlot(name: String, value: Any?) =
        writeStoredField(requireNotNull(animationSchema()).property(name), value)
}

object AnimationFieldAdapters {
    val point = ExtensionPoints.create<AnimationFieldAdapter<*>>("hollowengine:animation/field_adapters".rl)

    init {
        registerUiFieldAdapters()
    }

    @Suppress("UNCHECKED_CAST")
    internal fun of(owner: Any) = point.extensions.firstOrNull { it.accepts(owner) } as? AnimationFieldAdapter<Any>
}

internal fun Any.animationSchema() = if (this is ComponentConfig) type.schema else ComponentSchema.of(this)

internal fun Any.animationFields(after: Any? = null): List<SchemaField> {
    val fields = checkNotNull(animationSchema()).configuration
    val adapter = AnimationFieldAdapters.of(this) ?: return fields
    return fields.filter { adapter.include(this, it, after) }
}

internal fun Any.animationValue(field: SchemaField): Any? {
    val stored = if (this is ComponentConfig) this[field] else (this as GeneratedAccess).heRead(field.index)
    val adapter = AnimationFieldAdapters.of(this) ?: return stored
    return adapter.read(this, field, stored)
}

internal fun Any.writeAnimationValue(field: SchemaField, next: Any?): Any =
    AnimationFieldAdapters.of(this)?.write(this, field, next) ?: writeStoredField(field, next)

private fun Any.writeStoredField(field: SchemaField, next: Any?): Any = when (this) {
    is ComponentConfig -> with(field, next)
    is GeneratedData -> heCopy { if (it == field.index) next else heRead(it) }
    else -> also { (this as GeneratedAccess).setLocal(field.index, next) }
}
