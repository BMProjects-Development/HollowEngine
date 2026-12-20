package ru.hollowhorizon.hollowengine.client.ui.ide.files

import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.common.animation.AnimationAsset
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.scene.UiButton
import ru.hollowhorizon.hollowengine.common.vfx.VfxBranch
import ru.hollowhorizon.hollowengine.common.vfx.VfxEmitterSpec
import ru.hollowhorizon.hollowengine.common.vfx.VfxPlaneSpec
import java.util.UUID

internal enum class PrefabTemplate(val fileName: String) {
    OBJECT("prefab"), SCENE("scene"), WIDGET("widget"), PARTICLE("particle");

    fun create(): ScenePrefab = when (this) {
        OBJECT -> ScenePrefab.empty()
        SCENE -> ScenePrefab.of(ownerType = PrefabOwner.SCENE)
        WIDGET -> ScenePrefab.of(ops = listOf(component(UiButton(), UUID.randomUUID())))
        PARTICLE -> {
            val plane = VfxPlaneSpec()
            val emitter = requireNotNull(ComponentRegistry.idFor(VfxEmitterSpec::class))
            ScenePrefab.of(
                ops = listOf(component(plane, VfxBranch.settingsId), component(requireNotNull(VfxBranch.mesh(plane)), VfxBranch.meshId)),
                conditions = listOf(PrefabCondition(listOf(emitter.toString()), ComponentSearch.PARENT)),
            )
        }
    }

    private fun component(value: Component, id: UUID) =
        PrefabOp.SetComponent(emptyList(), id, requireNotNull(SceneComponentData.encode(value, true)))
}

internal fun ScenePrefab.convertOwner(
    next: PrefabOwner, root: SceneObject, animations: Map<String, AnimationAsset>,
): ScenePrefab {
    if (ownerType == next) return this
    if (next == PrefabOwner.SCENE) {
        require(conditions.none { it.search != ComponentSearch.SELF }) { "Remove node-specific conditions first" }
    }
    val moved = mutableSetOf<UUID>()
    val converted = ops.map { op ->
        if (op is PrefabOp.SetComponent) {
            SceneAddressRewriter.remapBindings(op.component.copy()) { address ->
                if (!address.isExternal) {
                    val referencesOwner = if (ownerType == PrefabOwner.SCENE) address.isScene
                        else address.isSelfRoot || address == root.address
                    require(!referencesOwner) { "Component ${op.id} references the current root" }
                }
                address
            }
        }
        if (op.targetPath.isNotEmpty() || op is PrefabOp.AddNode) return@map op
        when (op) {
            is PrefabOp.SetComponent -> {
                val id = ResourceLocation.tryParse(op.component.getString("type"))
                val descriptor = requireNotNull(id?.let { ComponentRegistry.ofOrNull(it) }) { "Unknown component ${op.id}" }
                val type = if (next == PrefabOwner.SCENE) Scene::class else SceneObject::class
                require(descriptor.rules.acceptsType(type)) { "${descriptor.id} cannot be attached to $next" }
                moved.add(op.id)
                op.copy(isScene = next == PrefabOwner.SCENE)
            }
            is PrefabOp.RemoveComponent -> op.copy(isScene = next == PrefabOwner.SCENE)
            else -> error("The root has a node transform, switch or source")
        }
    }
    for ((name, animation) in animations) {
        val rootPose = animation.nodes.any {
            it.target?.isSelfRoot == true || it.target == root.address || it.target == null && it.node.isBlank()
        }
        val rootClip = animation.clips.any { it.target == null || it.target?.isSelfRoot == true || it.target == root.address }
        val rootField = animation.properties.firstOrNull {
            it.componentId in moved && (it.target == null || it.target.path.isEmpty() || it.target == root.address)
        }
        val rootAttachment = animation.attachments.any { it.target.isSelfRoot || it.target == SceneAddress.scene() }
        require(!rootPose && !rootClip && rootField == null && !rootAttachment) {
            "Animation '$name' targets the current root${rootField?.let { " (${it.property})" }.orEmpty()}"
        }
    }
    val candidate = withOwnerType(next, converted)
    val result = ScenePrefabs.evaluate(candidate, side = root.scene.context.side)
    require(result.diagnostics.isEmpty()) { result.diagnostics.joinToString { it.message } }
    require(!result.pending) { "The base is still loading" }
    Scene(SceneContext.data(root.scene.context.side)).use { test ->
        if (next == PrefabOwner.SCENE) {
            candidate.applyTo(test)
            for (branch in test.children) {
                val issues = ComponentHierarchy.diagnostics(branch)
                require(issues.isEmpty()) { issues.joinToString { it.message } }
            }
        } else {
            val node = test.create(root.name)
            val issues = PrefabOpApplier.mountForEditing(node, candidate)
            require(issues.isEmpty()) { issues.joinToString { it.message } }
        }
    }
    return candidate
}

/** A particle starts as an ordinary node with an editable emitter requirement. */
internal fun ScenePrefab.previewEmitter(): Boolean {
    val emitter = ComponentRegistry.idFor(VfxEmitterSpec::class)?.toString() ?: return false
    return conditions.any { !it.excluded && it.search in setOf(ComponentSearch.PARENT, ComponentSearch.SCOPE, ComponentSearch.ANCESTORS) &&
        emitter in it.components }
}
