package ru.hollowhorizon.hollowengine.common.ui.scene

import ru.hollowhorizon.hollowengine.common.textures.TextureConsumer
import ru.hollowhorizon.hollowengine.common.textures.TextureSource
import ru.hollowhorizon.hollowengine.common.textures.declaredTextureOutputs
import ru.hollowhorizon.hollowengine.common.textures.availableTexture
import ru.hollowhorizon.hollowengine.client.ui.style.UiFilterEffect
import ru.hollowhorizon.hollowengine.client.ui.style.UiPaint
import ru.hollowhorizon.hollowengine.api.schema.GeneratedAccess
import ru.hollowhorizon.hollowengine.api.schema.schema
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.models.MaterialInstance
import ru.hollowhorizon.hollowengine.common.models.MaterialRef
import ru.hollowhorizon.hollowengine.common.models.MaterialSpec
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.models.textureInputs
import ru.hollowhorizon.hollowengine.common.scene.*
import java.util.UUID

internal fun UiSurface.availableTo(consumer: Scene) = availableTexture(consumer)

internal fun SceneObject.surfaceAt(address: SceneAddress): UiSurface? =
    resolveAddress(address)?.componentOfType<UiSurface>(includeDisabled = true)

/** Includes texture dependencies of UI, meshes, materials and effects without resolving GPU resources. */
fun textureOutputsOf(value: Any): List<TextureSource.Output> = SurfaceImages.outputs(value)

internal object SurfaceImages {
    fun outputs(value: Any): List<TextureSource.Output> = buildList {
        when (value) {
            is ComponentConfig -> when {
                value.isType<MaterialInstance>() -> (value[MaterialInstance::material.name] as? MaterialSpec)
                    ?.textures?.values?.filterIsInstanceTo(this)
                value.isType<Mesh>() -> {
                    (value[Mesh::material.name] as? MaterialRef)?.textureInputs()?.filterIsInstanceTo(this)
                    for (layer in (value[Mesh::layers.name] as? List<*>).orEmpty()) {
                        (layer as? MaterialRef)?.textureInputs()?.filterIsInstanceTo(this)
                    }
                }
                value.isType<Decal>() -> (value[Decal::material.name] as? MaterialRef)
                    ?.textureInputs()?.filterIsInstanceTo(this)
                value.isType<LightSource>() -> {
                    val medium = value[LightSource::volume.name] as? LightMedium
                    medium?.material?.textureInputs()?.filterIsInstanceTo(this)
                    if (value.isType<SpotLight>()) (value[SpotLight::projection]?.texture as? TextureSource.Output)?.let(::add)
                }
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
            is TextureConsumer -> value.textureInputs().filterIsInstanceTo(this)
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

    private data class Target(val node: SceneObject, val material: UUID? = null)

    private fun inputs(node: SceneObject, value: Any): List<Target> = buildList {
        fun surface(address: SceneAddress) {
            val root = node.resolveAddress(address) ?: return
            if (root.hasType<UiSurface>(true)) add(Target(root))
        }
        when (value) {
            is ComponentConfig -> when {
                value.isType<UiImage>() && value[UiImage::provider] == null -> value.refAddress("surface")?.let(::surface)
                value.isType<UiFilter>() -> if (value.type.schema.property("surfaces") in value) {
                    value[UiFilter::surfaces].values.forEach(::surface)
                }
            }
            is UiImage -> if (value.provider == null) value.refAddress("surface")?.let(::surface)
            is UiFilter -> value.surfaces.values.forEach(::surface)
        }
        for (link in outputs(value)) {
            val owner = node.resolveAddress(link.target.node) ?: continue
            val component = owner.component(link.target.id) ?: continue
            when {
                component.hasComponentType<UiSurface>() -> add(Target(owner))
                component.hasComponentType<MaterialInstance>() -> add(Target(owner, link.target.id))
            }
        }
    }

    fun problem(node: SceneObject, value: Any, consumer: UUID? = null): String? {
        for (link in outputs(value)) {
            val component = link.target.resolveComponent(node) ?: continue
            if (link.output !in component.declaredTextureOutputs()) {
                return "Invalid texture output '${link.output}' on ${link.target.node.path.joinToString("/")}"
            }
        }
        val destination = if (consumer != null && node.component(consumer)?.hasComponentType<MaterialInstance>() == true)
            Target(node, consumer) else UiHierarchy.surfaceOf(node.parent)?.let { Target(it) }
        return cycle(inputs(node, value), destination)
    }

    fun placementProblem(branch: SceneObject, parent: SceneObject): String? {
        if (parent.hasType<UiSceneView>(true)) return null
        val surface = UiHierarchy.surfaceOf(parent) ?: return null
        if (surface === UiHierarchy.surfaceOf(branch.parent)) return null
        fun check(node: SceneObject): String? {
            for (value in node.components.values) {
                cycle(inputs(node, value), Target(surface))?.let { return it }
            }
            return if (!node.components.values.any { it.hasComponentType<SceneScope>() }) node.children.firstNotNullOfOrNull(::check) else null
        }
        return check(branch)
    }

    /** Follow each material in its own scope, even when several share a node. */
    private fun cycle(sources: List<Target>, destination: Target?): String? {
        if (sources.isEmpty()) return null
        val visited = hashSetOf<Target>()
        val path = linkedSetOf<Target>()
        if (destination != null) path.add(destination)
        fun visit(target: Target): String? {
            if (target in visited) return null
            if (!path.add(target)) return "Cyclic UI image dependency: " +
                (path.toList() + target).joinToString(" -> ") {
                    val name = it.node.address.path.joinToString("/")
                    if (it.material == null) name else "$name/${it.material}"
                }

            fun scan(widget: SceneObject): String? {
                for (value in widget.components.values) {
                    inputs(widget, value).firstNotNullOfOrNull(::visit)?.let { return it }
                }
                return if (!widget.components.values.any { it.hasComponentType<SceneScope>() }) widget.children.firstNotNullOfOrNull(::scan) else null
            }

            val id = target.material
            val result = if (id == null) target.node.children.firstNotNullOfOrNull(::scan)
            else target.node.component(id)?.let { inputs(target.node, it).firstNotNullOfOrNull(::visit) }
            visited.add(target)
            path.remove(target)
            return result
        }
        return sources.firstNotNullOfOrNull(::visit)
    }
}
