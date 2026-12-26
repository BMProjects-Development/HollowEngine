package ru.hollowhorizon.hollowengine.common.animation

import ru.hollowhorizon.hollowengine.client.models.internal.animations.AnimationClip
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AuthoredAnimationClip
import ru.hollowhorizon.hollowengine.client.models.internal.animator.PoseTarget
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.models.ComponentFields
import ru.hollowhorizon.hollowengine.common.models.BoneMask
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scene.pose.poseEngineOrNull
import java.util.Collections
import java.util.IdentityHashMap
import java.util.UUID

/** Projects each clip into owner-local coordinates once, before installing any pose contributor. */
internal class BoundAnimationPlan(
    stage: SceneObject, private val roles: List<AnimationRole>, isolatedStage: Boolean,
    private val untracked: Set<UUID> = emptySet(),
) {
    private val client = stage.scene.context.side == LogicalSide.CLIENT
    private val dependencies = if (isolatedStage) AnimationDependencies(roles, untracked) else null
    private val stack = Collections.newSetFromMap(IdentityHashMap<AnimationAsset, Boolean>())
    private val temporary = mutableMapOf<Pair<ComponentOwner, UUID>, Component>()
    private val checks = mutableListOf<() -> Unit>()
    private val targets = mutableMapOf<SceneObject, PoseTarget>()

    private class Scope(val role: AnimationRole, val path: SceneAddress, val node: SceneObject) {
        val owner: ComponentOwner get() = if (path.isScene) node.scene else node
        fun base(other: AnimationRole) = if (other === role) node else other.root
        fun relative(destination: Scope): SceneAddress =
            if (destination.path.isScene) SceneAddress.scene() else requireNotNull(base(destination.role).selfAddressOf(destination.node)) {
                "Target '${destination.path}' escapes clip scope '$path'"
            }
    }

    private class Part {
        val clips = mutableListOf<AnimationClipPlacement>()
        val nodes = mutableListOf<NodeAnimationTrack>()
        val fields = mutableListOf<PropertyAnimationTrack>()
        val attachments = mutableListOf<AnimationAttachment>()
    }

    fun compile(animation: AnimationAsset): Map<AnimationRole, AnimationAsset> {
        val stage = roles.single { it.address.isSelfRoot }
        val result = project(animation, Scope(stage, stage.address, stage.root))
        checks.forEach { it() }
        dependencies?.validate()
        return result
    }

    private fun target(node: SceneObject) = targets.getOrPut(node) {
        node.scene.poseEngineOrNull?.modelOf(node)?.prepareInstance()?.poseTarget() ?: PoseTarget.forHierarchy(node)
    }

    private fun resolve(scope: Scope, address: SceneAddress?): Scope {
        if (address == null || address.isSelfRoot) return scope
        if (address.isScene) {
            val role = if (!address.isExternal) scope.role else roles.singleOrNull {
                it.address.owner == address.owner && it.address.path.isEmpty()
            }
            requireNotNull(role) { "Unbound scene owner '$address'" }
            require(role.root.spatialScope == null) { "Scene owner is outside the animation space" }
            return Scope(role, address, role.root)
        }
        val path = when {
            address.isExternal -> address
            address.relative -> scope.path.copy(path = scope.path.path + address.path)
            else -> {
                val root = roles.first().root
                val local = root.scene.resolve(address)?.let(root::selfAddressOf)
                requireNotNull(local) { "Unknown absolute animation target '$address'" }
            }
        }
        val role = roles.filter { candidate ->
            val prefix = candidate.address
            prefix.owner == path.owner && prefix.relative == path.relative &&
                prefix.path.size <= path.path.size && path.path.take(prefix.path.size) == prefix.path
        }.maxByOrNull { it.address.path.size }
        requireNotNull(role) { "Unbound external animation target '$path'" }
        val suffix = path.path.drop(role.address.path.size)
        val node = role.root.resolveRelative(suffix)
        requireNotNull(node) { "Missing animation target '${path.path.joinToString("/")}' for '${role.label}'" }
        return Scope(role, path, node)
    }

    private fun reference(scope: Scope, owner: AnimationRole, address: SceneAddress): SceneAddress {
        if (address.owner in untracked) return address
        val dest = resolve(scope, address)
        val base = scope.base(owner)
        if (address.isScene) {
            if (base.scene === dest.owner.scene) return SceneAddress.scene()
            val external = SceneAddress.scene(requireNotNull(dest.role.actor.entity?.uuid ?: dest.role.address.owner))
            require(base.resolveOwner(external) === dest.owner) { "Unreachable animation reference '$external'" }
            return external
        }
        base.selfAddressOf(dest.node)?.let { return it }
        if (base.scene === dest.node.scene) return dest.node.address
        val id = dest.role.actor.entity?.uuid ?: dest.role.address.owner
        requireNotNull(id) { "No external owner for '${dest.role.label}' referenced by '${owner.label}'" }
        val external = SceneAddress.external(id, requireNotNull(dest.role.root.selfAddressOf(dest.node)))
        require(base.resolveAddress(external) === dest.node) { "Unreachable animation reference '$external'" }
        return external
    }

    private fun project(
        asset: AnimationAsset, scope: Scope, mask: BoneMask? = null, clock: AnimationWindowClock? = null,
    ): Map<AnimationRole, AnimationAsset> {
        require(stack.size < AnimationNla.MAX_NESTING_DEPTH && stack.add(asset)) {
            "Cyclic or too deeply nested animation at '${scope.path}'"
        }
        val parts = linkedMapOf<AnimationRole, Part>()
        fun part(role: AnimationRole) = parts.getOrPut(role, ::Part)
        for (binding in asset.attachments) {
            if (binding.target.owner in untracked) continue
            val dest = resolve(scope, binding.target)
            val payload = binding.component.copy()
            SceneAddressRewriter.remapBindings(payload.getCompound("data")) { reference(scope, dest.role, it) }
            val decoded = SceneComponentData.readPrefabResolvingSelf(payload, scope.base(dest.role))?.data
            require(decoded is Component) { "Invalid attachment '${binding.id}' at '${dest.path}'" }
            val existing = dest.owner.component(binding.id)
            require(existing == null || ComponentRegistry.canonicalType(existing::class) == ComponentRegistry.canonicalType(decoded::class)) {
                "Incompatible attachment '${binding.id}' at '${dest.path}'"
            }
            val problem = dest.owner.attachmentProblem(decoded, local = true, replacing = binding.id)
            require(problem == null) { "Attachment '${binding.id}' at '${dest.path}': $problem" }
            require(binding.windows.all { window ->
                window.start.isFinite() && (window.end?.let { it.isFinite() && it >= window.start } != false)
            }) { "Invalid attachment window '${binding.id}'" }
            dependencies?.constraint(dest.owner, decoded, true, binding.windows, clock)
            temporary[dest.owner to binding.id] = decoded
            if (dest.owner is Scene && decoded is ChildOf) dest.role.placementConstraints += binding.id
            dest.role.claim(dest.owner, "", binding.id)
            part(dest.role).attachments += binding.copy(target = scope.relative(dest), component = payload)
        }
        for (track in asset.properties) {
            if (track.target?.owner in untracked) continue
            if ((!track.discreteVisible || track.discrete.isEmpty()) && track.curves.none { it.visible && it.keys.isNotEmpty() }) continue
            val dest = resolve(scope, track.target)
            val id = requireNotNull(track.componentId) { "Missing component ID at '${dest.path}'" }
            checks += { validateField(dest, id, track) }
            val steps = track.discrete.map { key ->
                key.copy(value = key.value.remap { reference(scope, dest.role, it) })
            }
            part(dest.role).fields += track.copy(target = scope.relative(dest), discrete = steps)
        }
        for (source in asset.nodes) {
            if (source.target?.owner in untracked) continue
            val track = source.maskedBy(mask) ?: continue
            val dest = when {
                track.target != null || track.node.isBlank() -> resolve(scope, track.target)
                else -> {
                    val named = target(scope.node).node(track.node)
                    val path = named?.let(scope.node::selfAddressOf) ?: SceneAddress.self(track.node)
                    resolve(scope, path)
                }
            }
            if (track.curves.none { it.visible && it.keys.isNotEmpty() }) continue
            dest.role.claim(dest.owner, track.property.name)
            part(dest.role).nodes += track.copy(target = scope.relative(dest), node = dest.node.name)
        }
        for (placement in asset.clips) {
            if (placement.target?.owner in untracked) continue
            require(placement.target?.isScene != true) { "A clip placement requires a node" }
            require(placement.start.isFinite() && placement.end.isFinite() && placement.length >= 0f &&
                placement.trimIn.isFinite() && placement.speed.isFinite()) { "Invalid timing for clip '${placement.clip}'" }
            val dest = resolve(scope, placement.target)
            val pose = target(dest.node)
            val resolved = requireNotNull(placement.resolveClip(pose, client)) {
                "Missing clip '${placement.clip}' at '${dest.path}'"
            }
            val child = resolved.asset
            require(resolved.duration.isFinite() && resolved.duration >= 0f) { "Invalid duration for clip '${placement.clip}'" }
            if (child == null) {
                claimModelClip(dest, pose, placement, resolved)
                part(dest.role).clips += placement.bound(scope.relative(dest).takeUnless { it.isSelfRoot }, resolved)
            } else {
                val window = if (dependencies != null) AnimationWindowClock(asset, placement, child.duration, clock) else null
                for ((role, projected) in project(child, dest, placement.mask.sceneChannels(mask), window)) {
                    val relative = if (role === dest.role) scope.relative(dest).takeUnless { it.isSelfRoot } else null
                    part(role).clips += placement.bound(relative, AuthoredAnimationClip(placement.clip, projected))
                }
            }
        }
        stack.remove(asset)
        return parts.mapValues { (_, part) ->
            asset.copy(clips = part.clips, nodes = part.nodes, properties = part.fields,
                attachments = part.attachments, events = emptyList(), audio = emptyList())
        }
    }

    private fun validateField(dest: Scope, id: UUID, track: PropertyAnimationTrack) {
        val data = temporary[dest.owner to id] ?: dest.owner.component(id)
        requireNotNull(data) { "Missing component '$id' at '${dest.path}'" }
        val name = ComponentFields.fieldName(data, track.property)
        if (name == ComponentFields.ENABLED_PROPERTY) {
            require(track.discrete.isEmpty() && track.curves.all { it.channel == 0 }) {
                "Invalid enabled track on '$id' at '${dest.path}'"
            }
        } else {
            val field = ComponentFields.animatable(data, setOf(name)).singleOrNull { it.name == name }
            requireNotNull(field) { "Missing animation field '$name' on '$id' at '${dest.path}'" }
            require((track.valueType.isBlank() || track.valueType == field.type.id) &&
                track.acceptsSteps(field) &&
                track.curves.all { it.channel in field.values.indices }) {
                "Incompatible animation field '$name' on '$id' at '${dest.path}'"
            }
        }
        if (dest.owner is Scene && data is ChildOf) dest.role.placementConstraints += id
        dest.role.claim(dest.owner, name, id)
    }

    private fun PropertyAnimationTrack.acceptsSteps(field: ComponentFields.Field): Boolean {
        if (discrete.isEmpty()) return true
        val type = field.type as? DiscreteType<*> ?: return false
        val codec = type.serializer(field.schema, field.current) ?: return false
        return discrete.all { key ->
            val bound = key.value.boundTo(type, field.schema, field.current) ?: return@all false
            type.type.isInstance(bound.decode(codec))
        }
    }

    private fun claimModelClip(dest: Scope, pose: PoseTarget, placement: AnimationClipPlacement, clip: AnimationClip) {
        val allowed = pose.mask(placement.mask)
        for ((index, data) in clip.nodes) {
            val bone = requireNotNull(pose.poseNodesByIndex[index]) {
                "Missing bone #$index for '${clip.name}' at '${dest.path}'"
            }
            if (index !in allowed) continue
            if (data.translation != null) dest.role.claim(bone, NodeTrackProperty.POSITION.name)
            if (data.rotation != null) dest.role.claim(bone, NodeTrackProperty.ROTATION.name)
            if (data.scale != null) dest.role.claim(bone, NodeTrackProperty.SCALE.name)
            if (data.weights != null) dest.role.claim(bone, NodeTrackProperty.WEIGHTS.name)
        }
        if (clip.nodes.isEmpty() || clip.poseTransform != null) {
            for (index in allowed) dest.role.claim(pose.poseNodesByIndex.getValue(index), "")
        }
    }
}
