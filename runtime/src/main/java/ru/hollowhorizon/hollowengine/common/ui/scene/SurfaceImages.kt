package ru.hollowhorizon.hollowengine.common.ui.scene

import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.client.ui.style.UiFilterEffect
import ru.hollowhorizon.hollowengine.client.ui.style.UiPaint
import ru.hollowhorizon.hollowengine.api.schema.GeneratedAccess
import ru.hollowhorizon.hollowengine.api.schema.schema
import ru.hollowhorizon.hollowengine.common.scene.*

internal fun UiSurface.availableTo(consumer: Scene) = availableTexture(consumer)

internal fun Component.availableTexture(consumer: Scene): Boolean {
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

/** Includes image, paint, filter and mask samplers, without resolving any GPU resources. */
fun textureOutputsOf(value: Any): List<TextureSource.Output> = SurfaceImages.outputs(value)

internal object SurfaceImages {
    fun outputs(value: Any): List<TextureSource.Output> = buildList {
        when (value) {
            is ComponentConfig -> when {
                value.isType<UiImage>() -> value[UiImage::provider]?.let(::add)
                value.isType<UiFilter>() -> {
                    (value["effect"] as? UiFilterEffect.Shader)?.let { addAll(it.providers.values) }
                    value[UiFilter::mask]?.provider?.let(::add)
                }
                value.isType<UiBackground>() -> {
                    val paint = value["background"]
                    if (paint is UiPaint.Shader) addAll(paint.material.providers.values)
                    if (paint is UiPaint.Image) paint.provider?.let(::add)
                }
            }
            is TextureSource.Output -> add(value)
            is UiImage -> value.provider?.let(::add)
            is UiFilter -> {
                (value.effect as? UiFilterEffect.Shader)?.let { addAll(it.providers.values) }
                value.mask?.provider?.let(::add)
            }
            is UiBackground -> {
                val paint = (value as GeneratedAccess).heRead(value.schema().property("background").index)
                if (paint is UiPaint.Shader) addAll(paint.material.providers.values)
                if (paint is UiPaint.Image) paint.provider?.let(::add)
            }
        }
    }

    private fun inputs(node: SceneObject, value: Any): Collection<SceneAddress> = buildList {
        when (value) {
            is ComponentConfig -> when {
                value.isType<UiImage>() && value[UiImage::provider] == null -> value.refAddress("surface")?.let(::add)
                value.isType<UiFilter>() -> if (value.type.schema.property("surfaces") in value) addAll(value[UiFilter::surfaces].values)
            }
            is UiImage -> if (value.provider == null) value.refAddress("surface")?.let(::add)
            is UiFilter -> addAll(value.surfaces.values)
        }
        for (link in outputs(value)) if (link.target.resolveComponent(node)?.hasComponentType<UiSurface>() == true) add(link.target.node)
    }

    fun problem(node: SceneObject, value: Any): String? {
        for (link in outputs(value)) {
            val component = node.resolveAddress(link.target.node)?.component(link.target.id) ?: continue
            if (link.output !in component.declaredTextureOutputs()) {
                return "Invalid texture output '${link.output}' on ${link.target.node.path.joinToString("/")}"
            }
        }
        return cycle(node, inputs(node, value))
    }

    fun placementProblem(branch: SceneObject, parent: SceneObject): String? {
        if (parent.hasType<UiSceneView>(true)) return null
        val surface = UiHierarchy.surfaceOf(parent) ?: return null
        if (surface === UiHierarchy.surfaceOf(branch.parent)) return null
        fun check(node: SceneObject): String? {
            for (value in node.components.values) {
                cycle(node, inputs(node, value), surface)?.let { return it }
            }
            return if (!node.components.values.any { it.hasComponentType<SceneScope>() }) node.children.firstNotNullOfOrNull(::check) else null
        }
        return check(branch)
    }

    /** Follow only outgoing links of the proposed target. The owner has not been mutated yet. */
    fun cycle(
        node: SceneObject, inputs: Collection<SceneAddress>, destination: SceneObject? = null,
    ): String? {
        if (inputs.isEmpty()) return null
        val owner = destination ?: UiHierarchy.surfaceOf(node.parent) ?: return null
        val visited = hashSetOf<SceneObject>()
        val path = mutableListOf(owner)
        fun visit(surface: SceneObject): String? {
            path.add(surface)
            if (surface === owner) return "Cyclic UI image dependency: " +
                path.joinToString(" -> ") { it.address.path.joinToString("/") }
            fun scan(widget: SceneObject): String? {
                for (value in widget.components.values) for (ref in inputs(widget, value)) {
                    val target = widget.resolveAddress(ref)?.takeIf { it.hasType<UiSurface>(true) } ?: continue
                    visit(target)?.let { return it }
                }
                return if (!widget.components.values.any { it.hasComponentType<SceneScope>() }) widget.children.firstNotNullOfOrNull(::scan) else null
            }
            if (visited.add(surface)) surface.children.firstNotNullOfOrNull(::scan)?.let { return it }
            path.removeAt(path.lastIndex)
            return null
        }
        return inputs.firstNotNullOfOrNull { address -> node.resolveAddress(address)?.takeIf { it.hasType<UiSurface>(true) }?.let(::visit) }
    }
}
