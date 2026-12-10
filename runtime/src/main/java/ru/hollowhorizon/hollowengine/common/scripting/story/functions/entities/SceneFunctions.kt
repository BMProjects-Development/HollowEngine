package ru.hollowhorizon.hollowengine.common.scripting.story.functions.entities

import kotlinx.coroutines.delay
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.Vec3
import ru.hollowhorizon.hollowengine.client.utils.math.rotateBy
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneObject
import ru.hollowhorizon.hollowengine.common.entities.objects.WorldObjectEntity
import ru.hollowhorizon.hollowengine.common.entities.objects.registry.worldObjects
import ru.hollowhorizon.hollowengine.common.entities.objects.registry.worldObjectsOrNull
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scene.pose.ScenePoseEngine
import ru.hollowhorizon.hollowengine.common.scene.pose.evaluatePoses
import ru.hollowhorizon.hollowengine.common.utils.literal
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import java.nio.charset.StandardCharsets
import java.util.*
import kotlin.time.Duration

private val DEFAULT_SCRIPT_CHILD_OF_ID: UUID =
    UUID.nameUUIDFromBytes("hollowengine:script_child_of".toByteArray(StandardCharsets.UTF_8))

/** Deterministic component UUID for script-driven [IkChain] bindings on [bone]. */
fun defaultIkId(bone: String): UUID =
    UUID.nameUUIDFromBytes("hollowengine:script_ik:$bone".toByteArray(StandardCharsets.UTF_8))

/**
 * Spawns (or returns existing when [id] is already registered) a [WorldObjectEntity] at [pos].
 */
fun ServerLevel.worldObject(
    pos: Vec3,
    id: String? = null,
    model: String? = null,
    name: String? = null,
    builder: WorldObjectEntity.() -> Unit = {},
): WorldObjectEntity {
    val objects = server.worldObjects
    if (id != null) {
        objects.resolve(id)?.let { existing ->
            objects.teleport(existing.uuid, this, pos)
            return existing
        }
    }
    return WorldObjectEntity(this).apply {
        snapPosition(pos.x, pos.y, pos.z)
        if (!name.isNullOrBlank()) customName = name.literal
        if (!model.isNullOrBlank()) setModel(model)
        builder()
    }.also { objects.spawn(it, id) }
}

/** Permanently removes this [WorldObjectEntity] from the world and its server registry. */
fun WorldObjectEntity.despawn() {
    val registry = server?.worldObjectsOrNull
    if (registry != null) registry.despawn(uuid) else discard()
}

/**
 * Finds a [SceneObject] inside this entity's scene by relative path (`"Body/BodyUp/RightHandItem"`)
 * or by bone/node name (`"RightHandItem"`). Blank returns the scene root.
 */
fun Entity.node(pathOrName: String = ""): SceneObject? {
    val root = sceneObject
    val trimmed = pathOrName.trim()
    if (trimmed.isEmpty()) return root
    if ('/' in trimmed) {
        val segments = parseScenePathSegments(trimmed)
        root.resolveRelative(segments)?.let { return it }
        return findNodeByPathSuffix(root, segments)
    }
    return findNodeByName(root, trimmed)
}

/**
 * Builds a cross-scene [SceneAddress] referring to [pathOrName] inside this entity's scene (using its entity UUID).
 */
fun Entity.nodeAddress(pathOrName: String = ""): SceneAddress {
    val trimmed = pathOrName.trim()
    if (trimmed.isEmpty()) return SceneAddress.external(uuid)
    val resolved = node(trimmed)
    if (resolved != null) {
        return sceneObject.targetAddressOf(resolved).withOwner(uuid)
    }
    return SceneAddress(SceneAddress.SELF, parseScenePathSegments(trimmed), uuid)
}

/**
 * Returns the world-space position of [pathOrName] on this entity (optionally forcing a fresh pose evaluation).
 */
fun Entity.nodeWorldPosition(pathOrName: String = "", evaluatePose: Boolean = false): Vec3? {
    if (evaluatePose) sceneObject.scene.evaluatePoses(force = true)
    val target = node(pathOrName) ?: return null
    val worldSpace = SceneWorldSpace.ofEntity(this)
    val m = target.worldTransform
    val local = Vec3f(m.m03 * worldSpace.scale.x, m.m13 * worldSpace.scale.y, m.m23 * worldSpace.scale.z)
    val rotated = local.rotateBy(worldSpace.rotation)
    return Vec3(
        worldSpace.position.x + rotated.x,
        worldSpace.position.y + rotated.y,
        worldSpace.position.z + rotated.z,
    )
}

/**
 * Constrains this entity (or its child node [nodePath]) to follow [targetEntity]'s [targetNode] via [ChildOf].
 *
 * When [keepPose] is `true`, both scenes are evaluated first and offsets are computed via [ChildOfKeepPose]
 * so the world transform stays visually continuous across the attach frame.
 */
fun Entity.attachTo(
    targetEntity: Entity,
    targetNode: String = "",
    nodePath: String = "",
    positionOffset: Vec3f = Vec3f.ZERO,
    rotationOffset: Vec3f = Vec3f.ZERO,
    scaleOffset: Vec3f = Vec3f.ONES,
    keepPose: Boolean = false,
    id: UUID = DEFAULT_SCRIPT_CHILD_OF_ID,
): UUID {
    val holder = requireNotNull(node(nodePath)) {
        "Scene node '$nodePath' not found on entity '${name.string}'"
    }
    val targetAddress = if (targetEntity === this) {
        val localTarget = requireNotNull(targetEntity.node(targetNode)) {
            "Scene node '$targetNode' not found on entity '${targetEntity.name.string}'"
        }
        holder.targetAddressOf(localTarget)
    } else {
        targetEntity.nodeAddress(targetNode)
    }

    if (keepPose) {
        val scenes = LinkedHashSet<Scene>(2).apply {
            add(targetEntity.sceneObject.scene)
            add(holder.scene)
        }
        ScenePoseEngine.evaluateAll(scenes, force = true)
        if (holder.component(id) !is ChildOf) {
            holder.attach(ChildOf(target = targetAddress), id = id, enabled = false, persistent = true)
        }
        val applied = ChildOfKeepPose.applyAttachKeepingPose(holder, id, targetAddress)
        if (applied != null) return id
    }

    val constraint = ChildOf(
        target = targetAddress,
        positionOffset = positionOffset,
        rotationOffset = rotationOffset,
        scaleOffset = scaleOffset,
    )
    if (holder.component(id) is ChildOf) {
        holder.setComponent(id, constraint, persist = true)
        holder.setComponentEnabled(id, true, persist = true)
    } else {
        holder.attach(constraint, id = id, enabled = true, persistent = true)
    }
    SceneConstraintSolver.evaluate(holder)
    return id
}

/**
 * Disables (or removes when [remove] is `true`) a script [ChildOf] constraint on [nodePath].
 *
 * When [keepPose] is `true`, the linked scenes are evaluated first so the world transform stays continuous:
 * - For a root [WorldObjectEntity] (`nodePath` is blank / targets the root), the physical entity is relocated
 *   to the final world position and only rotation/scale remain in [SceneObject.persistedTransform].
 * - For child nodes inside a scene (e.g. a hat inside a character prefab) or non-[WorldObjectEntity] hosts,
 *   the full transform is baked into [SceneObject.persistedTransform].
 */
fun Entity.detachConstraint(
    nodePath: String = "",
    id: UUID = DEFAULT_SCRIPT_CHILD_OF_ID,
    keepPose: Boolean = false,
    remove: Boolean = false,
): Boolean {
    val holder = node(nodePath) ?: return false
    val existing = holder.component(id) as? ChildOf ?: return false
    if (keepPose) {
        val scenes = LinkedHashSet<Scene>(2)
        existing.target?.let { addr ->
            holder.resolveAddress(addr)?.scene?.let { scenes += it }
        }
        scenes += holder.scene
        ScenePoseEngine.evaluateAll(scenes, force = true)
        if (this is WorldObjectEntity && holder === sceneObject) {
            ChildOfKeepPose.applyRootDetachRelocatingHost(holder, id, remove = remove) { delta ->
                relocateAndSync(
                    Vec3(
                        x + delta.x.toDouble(),
                        y + delta.y.toDouble(),
                        z + delta.z.toDouble(),
                    ),
                )
            }
        } else {
            ChildOfKeepPose.applyDetachKeepingPose(holder, id)
            if (remove) holder.detach(id)
        }
        return true
    }
    if (remove) {
        holder.detach(id)
    } else {
        holder.setComponentEnabled(id, false, persist = true)
    }
    SceneConstraintSolver.evaluate(holder)
    return true
}

/**
 * Attaches or updates an [IkChain] on [bone] targeting [targetNode] of [targetEntity].
 */
fun Entity.setIk(
    bone: String,
    targetEntity: Entity,
    targetNode: String = "",
    bones: Int = 2,
    weight: Float = 1f,
    blend: Float = 0.25f,
    stretch: Float = 1f,
    end: IkEndRotation = IkEndRotation.KEEP,
    poleEntity: Entity? = null,
    poleNode: String = "",
    id: UUID = defaultIkId(bone),
): UUID {
    val holder = requireNotNull(node(bone)) {
        "Bone or scene node '$bone' not found on entity '${name.string}'"
    }
    val targetAddress = if (targetEntity === this) {
        val localTarget = requireNotNull(targetEntity.node(targetNode)) {
            "Scene node '$targetNode' not found on entity '${targetEntity.name.string}'"
        }
        holder.targetAddressOf(localTarget)
    } else {
        targetEntity.nodeAddress(targetNode)
    }
    val poleAddress = poleEntity?.let { poleHost ->
        if (poleHost === this) {
            poleHost.node(poleNode)?.let(holder::targetAddressOf)
        } else {
            poleHost.nodeAddress(poleNode)
        }
    }
    return setIk(
        bone = bone,
        target = targetAddress,
        bones = bones,
        weight = weight,
        blend = blend,
        stretch = stretch,
        end = end,
        pole = poleAddress,
        id = id,
    )
}

/**
 * Attaches or updates an [IkChain] on [bone] targeting an arbitrary [SceneAddress] (local or cross-scene).
 */
fun Entity.setIk(
    bone: String,
    target: SceneAddress,
    bones: Int = 2,
    weight: Float = 1f,
    blend: Float = 0.25f,
    stretch: Float = 1f,
    end: IkEndRotation = IkEndRotation.KEEP,
    pole: SceneAddress? = null,
    id: UUID = defaultIkId(bone),
): UUID {
    val holder = requireNotNull(node(bone)) {
        "Bone or scene node '$bone' not found on entity '${name.string}'"
    }
    val chain = IkChain(
        bones = bones.coerceIn(1, IkChain.MAX_BONES),
        target = target,
        pole = pole,
        blend = blend.coerceIn(0f, 2f),
        weight = weightExpression(weight),
        stretch = stretch.coerceIn(1f, 4f),
        end = end,
    )
    if (holder.component(id) is IkChain) {
        holder.setComponent(id, chain, persist = true)
        holder.setComponentEnabled(id, true, persist = true)
    } else {
        holder.attach(chain, id = id, enabled = true, persistent = true)
    }
    return id
}

/** Updates the target [weight] (`0f..1f`) and optional client-side [blend] duration of an existing [IkChain] on [bone]. */
fun Entity.setIkWeight(
    bone: String,
    weight: Float,
    blend: Float? = null,
    id: UUID = defaultIkId(bone),
): Boolean {
    val holder = node(bone) ?: return false
    val existing = holder.component(id) as? IkChain ?: return false
    val next = existing.copy(
        weight = weightExpression(weight),
        blend = blend?.coerceIn(0f, 2f) ?: existing.blend,
    )
    holder.setComponent(id, next, persist = true)
    return true
}

/**
 * Smoothly blends an existing [IkChain] on [bone] toward [to] over [duration] using client-side per-frame easing
 * (one state sync instead of 20 Hz server stepping), then suspends until the transition finishes.
 */
suspend fun Entity.blendIkWeight(
    bone: String,
    to: Float,
    duration: Duration,
    id: UUID = defaultIkId(bone),
) {
    val seconds = (duration.inWholeMilliseconds / 1000f).coerceIn(0f, 2f)
    if (!setIkWeight(bone, to, blend = seconds, id = id)) return
    if (duration.isPositive()) delay(duration)
}

/** Overload accepting an explicit [from] weight for compatibility; delegates to client-side per-frame blending. */
suspend fun Entity.blendIkWeight(
    bone: String,
    @Suppress("UNUSED_PARAMETER") from: Float,
    to: Float,
    duration: Duration,
    id: UUID = defaultIkId(bone),
) = blendIkWeight(bone, to, duration, id)

/** Removes (or disables when [remove] is `false`) an [IkChain] on [bone]. */
fun Entity.clearIk(bone: String, id: UUID = defaultIkId(bone), remove: Boolean = true): Boolean {
    val holder = node(bone) ?: return false
    if (holder.component(id) !is IkChain) return false
    if (remove) holder.detach(id) else holder.setComponentEnabled(id, false, persist = true)
    return true
}

private fun weightExpression(weight: Float): AnimationExpression {
    return when (val clamped = weight.coerceIn(0f, 1f)) {
        0f -> AnimationExpression.ZERO
        1f -> AnimationExpression.ONE
        else -> AnimationExpression(String.format(Locale.ROOT, "%.4f", clamped))
    }
}

private fun parseScenePathSegments(path: String): List<ScenePathSegment> = path.split('/').mapNotNull { raw ->
    val part = raw.trim()
    if (part.isEmpty()) return@mapNotNull null
    val hash = part.lastIndexOf('#')
    if (hash <= 0) ScenePathSegment(part, 1)
    else ScenePathSegment(part.substring(0, hash), part.substring(hash + 1).toIntOrNull() ?: 1)
}

private fun findNodeByName(root: SceneObject, name: String): SceneObject? {
    fun search(current: SceneObject): SceneObject? {
        if (current.isRemoved) return null
        if (current !== root && (current.name == name || (current.modelSource != null && current.poseName == name))) {
            return current
        }
        for (child in current.children) {
            search(child)?.let { return it }
        }
        return null
    }
    return search(root)
}

private fun findNodeByPathSuffix(root: SceneObject, suffix: List<ScenePathSegment>): SceneObject? {
    if (suffix.isEmpty()) return root
    val leaf = suffix.last()
    fun matchesSuffix(candidate: SceneObject): Boolean {
        var cursor: SceneObject? = candidate
        for (index in suffix.lastIndex downTo 0) {
            val node = cursor ?: return false
            if (node === root) return false
            val expected = suffix[index]
            val nodeName = if (node.modelSource != null) node.poseName else node.name
            val occ = node.importedOccurrence ?: 1
            if (nodeName != expected.name || occ != expected.occurrence) return false
            cursor = node.physicalParent
        }
        return true
    }

    fun search(current: SceneObject): SceneObject? {
        if (current.isRemoved) return null
        val currentName = if (current.modelSource != null) current.poseName else current.name
        if (current !== root && currentName == leaf.name && matchesSuffix(current)) return current
        for (child in current.children) {
            search(child)?.let { return it }
        }
        return null
    }
    return search(root)
}
