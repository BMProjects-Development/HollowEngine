package ru.hollowhorizon.hollowengine.client.ui.inspector

import androidx.compose.runtime.*
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.widgets.ContextMenu
import ru.hollowhorizon.hollowengine.client.ui.widgets.LocalNumberFieldHistory
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiMenuParts
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.models.ComponentFields
import ru.hollowhorizon.hollowengine.common.scene.*
import java.util.UUID

/** Null configuration selects an existing driver. The owning editor handles persistence and undo. */
internal typealias OpenDriver = (SceneObject, UUID, ComponentConfig?) -> Unit

internal class DriverMenu(
    val node: SceneObject,
    val componentId: UUID?,
    val spec: Any?,
    val open: OpenDriver,
) {
    private val fields by lazy {
        spec?.let { ComponentFields.animatable(it).associateBy(ComponentFields.Field::name) }.orEmpty()
    }

    fun property(name: String): DriverProperty? {
        val address = node.addressOf(node)
        if (componentId == null) {
            val part = DriverTransform.entries.find { it.name.equals(name, ignoreCase = true) } ?: return null
            return DriverProperty(address, part, 0)
        }
        return DriverProperty(ComponentAddress(address, componentId), name)
    }

    fun field(path: String) = fields[path]?.takeIf { it.values.isNotEmpty() }

    fun existing(output: DriverProperty): SceneComponentRef<SceneObject>? {
        fun find(owner: SceneObject): SceneComponentRef<SceneObject>? {
            for ((key, component) in owner.components) {
                val value = component.driverOutput() ?: continue
                if (value.channel == output.channel && value.property == output.property &&
                    value.target.id == componentId && owner.resolveOwner(value.target.node) === node)
                    return SceneComponentRef(owner, key)
            }
            return owner.children.firstNotNullOfOrNull(::find)
        }
        return node.scene.children.firstNotNullOfOrNull(::find)
    }

    fun edit(output: DriverProperty, prepare: (() -> Unit)? = null) {
        if (node.isRemoved) return
        val current = existing(output)
        if (current != null) {
            open(current.owner, current.id, null)
            return
        }
        val type = ComponentRegistry.ofOrNull(Driver::class) ?: return
        if (!node.canOfferInEditor(type)) return
        prepare?.invoke()
        open(node, UUID.randomUUID(), ComponentConfig(type).with(Driver::output, output))
    }
}

internal val LocalDriverMenu = compositionLocalOf<DriverMenu?> { null }
internal val LocalDriverPath = compositionLocalOf { "" }

internal fun driverMenu(node: ComponentOwner?, id: UUID?, spec: Any?, open: OpenDriver?): DriverMenu? {
    if (node !is SceneObject || node.isRemoved || open == null || spec?.hasComponentType<Driver>() == true) return null
    if (id == null && spec != null) return null
    val type = ComponentRegistry.ofOrNull(Driver::class) ?: return null
    if (!node.canOfferInEditor(type)) return null
    return DriverMenu(node, id, spec, open)
}

@Composable
internal fun Modifier.driverMenu(
    name: String?, channel: Int? = null, defaults: String? = null, prepare: (() -> Unit)? = null,
): Modifier {
    val menu = LocalDriverMenu.current ?: return this
    if (name.isNullOrBlank()) return this
    val prefix = LocalDriverPath.current
    val path = if (prefix.isEmpty()) name else "$prefix.$name"
    val property = menu.property(path) ?: return this
    val field = menu.field(path)
    val axes = when {
        menu.componentId == null -> "XYZ"
        field == null -> defaults ?: return this
        field.kind == ComponentFields.Kind.COLOR -> "RGBA"
        field.values.size == 1 -> ""
        else -> "XYZW".take(field.values.size)
    }
    val history = LocalNumberFieldHistory.current
    val id = "driver-menu-${menu.componentId}-$path-$channel"
    var anchor by remember(id) { mutableStateOf<UiRect?>(null) }
    anchor?.let { bounds ->
        val indices = when {
            channel != null -> listOf(channel)
            axes.isEmpty() -> listOf(0)
            else -> axes.indices.toList()
        }
        val items = indices.map { index ->
            val output = property.copy(channel = index)
            val action = driverText(if (menu.existing(output) == null) "add" else "open")
            UiDropdownItem(action, mark = UiMenuParts.icon(InspectorIcons.DRIVER),
                tail = UiMenuParts.shortcut(axes.getOrNull(index)?.toString())) {
                if (history == null || prepare == null) menu.edit(output, prepare)
                else history.transaction { menu.edit(output, prepare) }
            }
        }
        ContextMenu(id, bounds, items, onExpandedChange = { if (!it) anchor = null })
    }
    return input(hoverable = true).capturePointerButtons(GLFW.GLFW_MOUSE_BUTTON_RIGHT).onPress { event ->
        if (event.button == GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
            anchor = UiRect(event.x, event.y, 0f, 0f)
            event.consume()
        }
    }
}
