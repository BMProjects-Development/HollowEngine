package ru.hollowhorizon.hollowengine.common.models

import ru.hollowhorizon.hollowengine.api.extensions.ExtensionPoints
import ru.hollowhorizon.hollowengine.api.schema.*
import ru.hollowhorizon.hollowengine.common.ui.scene.registerUiFieldAdapters
import ru.hollowhorizon.hollowengine.common.utils.rl
import kotlin.reflect.KClass

/** Maps serialized fields to logical properties. Paired slots must be retained and restored together. */
abstract class AnimationFieldAdapter<T : Any>(val type: KClass<T>) {
    open fun include(owner: T, field: SchemaField, after: T?): Boolean = true
    open fun read(owner: T, field: SchemaField, stored: Any?): Any? = stored
    open fun write(owner: T, field: SchemaField, value: Any?): Any = owner.writeStoredField(field, value)
    open fun companions(name: String): List<String> = emptyList()
}

object AnimationFieldAdapters {
    val point = ExtensionPoints.create<AnimationFieldAdapter<*>>("hollowengine:animation/field_adapters".rl)

    init {
        registerUiFieldAdapters()
    }

    @Suppress("UNCHECKED_CAST")
    internal fun of(owner: Any) = point.extensions.firstOrNull { it.type.isInstance(owner) } as? AnimationFieldAdapter<Any>
}

internal fun GeneratedAccess.animationFields(after: Any? = null): List<SchemaField> {
    val fields = checkNotNull(ComponentSchema.of(this)).configuration
    val adapter = AnimationFieldAdapters.of(this) ?: return fields
    return fields.filter { adapter.include(this, it, after) }
}

internal fun GeneratedAccess.animationValue(field: SchemaField): Any? {
    val stored = heRead(field.index)
    val adapter = AnimationFieldAdapters.of(this) ?: return stored
    return adapter.read(this, field, stored)
}

internal fun GeneratedAccess.writeAnimationValue(field: SchemaField, next: Any?): Any =
    AnimationFieldAdapters.of(this)?.write(this, field, next) ?: writeStoredField(field, next)

private fun Any.writeStoredField(field: SchemaField, next: Any?): Any =
    if (this is GeneratedData) heCopy { if (it == field.index) next else heRead(it) }
    else also { (this as GeneratedAccess).setLocal(field.index, next) }
