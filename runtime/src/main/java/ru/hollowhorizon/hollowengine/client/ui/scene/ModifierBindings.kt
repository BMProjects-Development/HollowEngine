package ru.hollowhorizon.hollowengine.client.ui.scene

import ru.hollowhorizon.hollowengine.api.schema.ComponentSchema
import ru.hollowhorizon.hollowengine.api.schema.GeneratedAccess
import ru.hollowhorizon.hollowengine.client.ui.Modifier
import ru.hollowhorizon.hollowengine.client.ui.authoredProperty
import ru.hollowhorizon.hollowengine.client.ui.style.UiStyleProp
import ru.hollowhorizon.hollowengine.common.ui.scene.UiStyleModifier

/** Registration and the component class belong in the same file for incremental compilation. */
abstract class ModifierBindings {
    private val declarations = mutableMapOf<Class<*>, List<UiStyleProp<*>>>()

    protected inline fun <reified C : UiStyleModifier> registerModifier(vararg properties: UiStyleProp<*>) =
        bind(C::class.java, properties.toList())

    @PublishedApi
    internal fun bind(type: Class<*>, properties: List<UiStyleProp<*>>) {
        val fields = ComponentSchema.forClass(type).fields
        check(fields.size == properties.size && properties.distinct().size == properties.size) {
            "Invalid style registration for ${type.name}"
        }
        check(declarations.putIfAbsent(type, properties) == null)
    }

    private fun index(component: UiStyleModifier, property: UiStyleProp<*>): Int {
        val index = declarations.getValue(component.javaClass).indexOf(property)
        require(index >= 0) { "${property.name} does not belong to ${component.javaClass.simpleName}" }
        return index
    }

    @Suppress("UNCHECKED_CAST")
    fun <T> read(component: UiStyleModifier, property: UiStyleProp<T>): T? =
        (component as GeneratedAccess).heRead(index(component, property)) as T?

    fun <T> write(component: UiStyleModifier, property: UiStyleProp<T>, value: T?) {
        (component as GeneratedAccess).heAssign(index(component, property), value)
    }

    internal fun defaultValue(type: Class<*>, index: Int): Any? =
        declarations[type]?.get(index)?.defaultFor(null)

    /** Null leaves the declaration to the stylesheet, including inherited properties. */
    fun apply(component: UiStyleModifier, base: Modifier = Modifier): Modifier {
        val access = component as GeneratedAccess
        var result = base
        declarations.getValue(component.javaClass).forEachIndexed { index, property ->
            val value = access.heRead(index) ?: return@forEachIndexed
            @Suppress("UNCHECKED_CAST")
            result = result.authoredProperty(property as UiStyleProp<Any>, value)
        }
        return result
    }
}
