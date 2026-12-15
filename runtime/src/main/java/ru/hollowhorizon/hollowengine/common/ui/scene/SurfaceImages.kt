package ru.hollowhorizon.hollowengine.common.ui.scene

import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.common.scene.*

internal fun UiSurface.availableTo(consumer: Scene): Boolean {
    val node = sceneObject ?: return false
    if (!node.isActive || !node.isVisible || node.component(componentId) !== this || !node.componentEnabled(componentId)) return false
    if (node.scene === consumer) return true
    if (node.scene.context.side != consumer.context.side) return false
    val host = node.scene.extensionOrNull<Entity>() ?: return false
    val viewer = consumer.extensionOrNull<Entity>() ?: return false
    return !host.isRemoved && !viewer.isRemoved && host.level() === viewer.level()
}

internal fun SceneObject.surfaceAt(address: SceneAddress): UiSurface? =
    resolveAddress(address)?.componentOfType<UiSurface>(includeDisabled = true)

internal object SurfaceImages {
    fun inputs(value: Any): Collection<SceneAddress> = when (value) {
        is UiImage -> listOfNotNull(value.refAddress("surface"))
        is UiFilter -> value.surfaces.values
        else -> emptyList()
    }

    fun problem(node: SceneObject, value: Any): String? =
        if (value is UiImage || value is UiFilter) cycle(node, inputs(value)) else null

    fun placementProblem(branch: SceneObject, parent: SceneObject): String? {
        val surface = containingSurface(parent) ?: return null
        if (surface === containingSurface(branch.parent)) return null
        fun check(node: SceneObject): String? {
            for (value in node.components.values) {
                cycle(node, inputs(value), surface)?.let { return it }
            }
            return node.children.firstNotNullOfOrNull(::check)
        }
        return check(branch)
    }

    private fun containingSurface(start: SceneObject?): SceneObject? =
        generateSequence(start) { it.parent }.firstOrNull { it.componentOfType<UiSurface>(true) != null }

    /** Follow only outgoing links of the proposed target. The owner has not been mutated yet. */
    fun cycle(
        node: SceneObject, inputs: Collection<SceneAddress>, destination: SceneObject? = null,
    ): String? {
        if (inputs.isEmpty()) return null
        val owner = destination ?: containingSurface(node.parent) ?: return null
        val visited = hashSetOf<SceneObject>()
        val path = mutableListOf(owner)
        fun visit(surface: SceneObject): String? {
            path.add(surface)
            if (surface === owner) return "Cyclic UI image dependency: " +
                path.joinToString(" -> ") { it.address.path.joinToString("/") }
            fun scan(widget: SceneObject): String? {
                for (value in widget.components.values) for (ref in inputs(value)) {
                    val target = widget.surfaceAt(ref)?.sceneObject ?: continue
                    visit(target)?.let { return it }
                }
                return widget.children.firstNotNullOfOrNull(::scan)
            }
            if (visited.add(surface)) surface.children.firstNotNullOfOrNull(::scan)?.let { return it }
            path.removeAt(path.lastIndex)
            return null
        }
        return inputs.firstNotNullOfOrNull { address -> node.surfaceAt(address)?.sceneObject?.let(::visit) }
    }
}
