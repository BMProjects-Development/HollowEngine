package ru.hollowhorizon.hollowengine.common.scripting.story.functions.entities

import kotlinx.coroutines.delay
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.Vec3
import ru.hollowhorizon.hollowengine.client.utils.math.rotateBy
import ru.hollowhorizon.hollowengine.common.attachments.api.scene
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneOrNull
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneObject
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneObjectOrNull
import ru.hollowhorizon.hollowengine.common.entities.objects.WorldObjectEntity
import ru.hollowhorizon.hollowengine.common.entities.objects.registry.worldObjects
import ru.hollowhorizon.hollowengine.common.entities.objects.registry.worldObjectsOrNull
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scene.pose.ScenePoseEngine
import ru.hollowhorizon.hollowengine.common.scene.pose.evaluatePoses
import ru.hollowhorizon.hollowengine.common.utils.literal
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3d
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
        objects[id]?.let { existing ->
            return checkNotNull(objects.teleport(existing.uuid, this, pos)) {
                "Cannot restore or move world object '$id' (${existing.uuid}). Its saved record was retained."
            }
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
fun Entity.node(pathOrName: String = ""): SceneObject? = findNode(sceneObject, pathOrName)

private fun findNode(root: SceneObject, pathOrName: String): SceneObject? {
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
    val resolved = node(trimmed)
    if (resolved != null) {
        return sceneObject.targetAddressOf(resolved).withOwner(uuid)
    }
    return SceneAddress(parseScenePathSegments(trimmed), owner = uuid, relative = true)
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
 * Follows a bone with the physical owner, moving all its roots together.
 * Use [attachTo] for a purely visual node constraint.
 */
fun Entity.attachSceneTo(
    targetEntity: Entity,
    targetNode: String = "",
    positionOffset: Vec3f = Vec3f.ZERO,
    rotationOffset: Vec3f = Vec3f.ZERO,
    keepPose: Boolean = false,
    collision: SceneCollision = SceneCollision.RESPECT,
    id: UUID = DEFAULT_SCRIPT_CHILD_OF_ID,
): UUID {
    require(!level().isClientSide && level() === targetEntity.level() && this !== targetEntity)
    require(!isRemoved && !targetEntity.isRemoved)
    val targetRoot = if (targetNode.isBlank()) targetEntity.sceneObject
        else requireNotNull(targetEntity.sceneObjectOrNull) { "Target has no scene root" }
    val target = requireNotNull(findNode(targetRoot, targetNode)) { "Missing target node '$targetNode'" }
    val address = targetRoot.targetAddressOf(target).withOwner(targetEntity.uuid)
    val holder = scene
    val previous = holder.component(id)
    require(previous == null || previous is ChildOf) { "Component $id is not a Child Of constraint" }
    if (keepPose) {
        requireNotNull(ChildOfKeepPose.applyAttachKeepingPose(holder, id, address, collision)) {
            "Cannot capture target '$address'"
        }
        return id
    }
    val link = ChildOf(address, positionOffset, rotationOffset, collision = collision)
    if (previous == null) holder.attach(link, id) else {
        holder.setComponent(id, link)
        holder.setComponentEnabled(id, true)
    }
    return id
}

fun Entity.detachSceneConstraint(
    id: UUID = DEFAULT_SCRIPT_CHILD_OF_ID,
    keepPose: Boolean = false,
    remove: Boolean = false,
): Boolean {
    val owner = sceneOrNull ?: return false
    if (level().isClientSide || owner.component(id) !is ChildOf) return false
    if (keepPose) return ChildOfKeepPose.applyDetachKeepingPose(owner, id, remove)
    if (remove) owner.detach(id) else owner.setComponentEnabled(id, false)
    return true
}

/**
 * Constrains a visual node to follow [targetEntity]'s [targetNode] via [ChildOf].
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
            holder.attach(ChildOf(target = targetAddress), id = id, enabled = false)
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
        holder.setComponent(id, constraint)
        holder.setComponentEnabled(id, true)
    } else {
        holder.attach(constraint, id = id, enabled = true)
    }
    SceneConstraintSolver.evaluate(holder)
    return id
}

/**
 * Disables (or removes when [remove] is `true`) a script [ChildOf] constraint on [nodePath].
 *
 * Keeping the pose bakes the local transform without moving the entity.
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
        existing.target?.scene?.let { scenes += it }
        scenes += holder.scene
        ScenePoseEngine.evaluateAll(scenes, force = true)
        if (ChildOfKeepPose.applyDetachKeepingPose(holder, id) == null) return false
        if (remove) holder.detach(id)
        return true
    }
    if (remove) {
        holder.detach(id)
    } else {
        holder.setComponentEnabled(id, false)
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
): UUID = installIk(bone, id, bones, weight, blend, stretch, end, pole, target = target)

/** Reaches a point in world or owner coordinates. TARGET aligns the tip with the chosen axes. */
fun Entity.setIk(
    bone: String,
    target: Vec3,
    space: IkPointSpace = IkPointSpace.WORLD,
    bones: Int = 2,
    weight: Float = 1f,
    blend: Float = 0.25f,
    stretch: Float = 1f,
    end: IkEndRotation = IkEndRotation.KEEP,
    pole: SceneAddress? = null,
    id: UUID = defaultIkId(bone),
): UUID {
    return installIk(bone, id, bones, weight, blend, stretch, end, pole, point = target.ikPoint(), space = space)
}

private fun Vec3.ikPoint(): Vec3d {
    require(x.isFinite() && y.isFinite() && z.isFinite()) { "Expected a finite IK target" }
    return Vec3d(x, y, z)
}

/** Moves a point target without replacing its chain. The server and renderer interpolate independently. */
suspend fun Entity.moveIkTarget(
    bone: String, target: Vec3, duration: Duration,
    space: IkPointSpace = IkPointSpace.WORLD, id: UUID = defaultIkId(bone),
) {
    val chain = requireNotNull(node(bone)?.component(id) as? IkChain) { "Missing IK chain on '$bone'" }
    require(chain.targetPoint != null && chain.targetAddress == null) { "Expected a point target on '$bone'" }
    require(duration.isFinite() && !duration.isNegative()) { "Expected a finite nonnegative duration" }
    val point = target.ikPoint()
    chain.blend = duration.inWholeMilliseconds / 1000f
    chain.pointSpace = space
    chain.targetPoint = point
    if (duration.isPositive()) delay(duration)
}

private fun Entity.installIk(
    bone: String, id: UUID, bones: Int, weight: Float, blend: Float, stretch: Float, end: IkEndRotation,
    pole: SceneAddress?, target: SceneAddress? = null, point: Vec3d? = null,
    space: IkPointSpace = IkPointSpace.WORLD,
): UUID {
    val holder = requireNotNull(node(bone)) {
        "Bone or scene node '$bone' not found on entity '${name.string}'"
    }
    val chain = IkChain(
        bones = bones.coerceIn(1, IkChain.MAX_BONES),
        target = target,
        targetPoint = point,
        pointSpace = space,
        pole = pole,
        blend = blend.coerceIn(0f, 2f),
        weight = weightExpression(weight),
        stretch = stretch.coerceIn(1f, 4f),
        end = end,
    )
    if (holder.component(id) is IkChain) {
        holder.setComponent(id, chain)
        holder.setComponentEnabled(id, true)
    } else {
        holder.attach(chain, id = id, enabled = true)
    }
    return id
}

/** Updates the target weight and optional blend duration in seconds. */
fun Entity.setIkWeight(
    bone: String,
    weight: Float,
    blend: Float? = null,
    id: UUID = defaultIkId(bone),
): Boolean {
    val holder = node(bone) ?: return false
    val existing = holder.component(id) as? IkChain ?: return false
    existing.weight = weightExpression(weight)
    if (blend != null) existing.blend = blend.coerceIn(0f, 2f)
    return true
}

/**
 * Both sides ease the same weight after a single change. Suspends for the requested duration.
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

/** Kept for scripts that supply [from]. Blending starts at the current weight. */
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
    if (remove) holder.detach(id) else holder.setComponentEnabled(id, false)
    return true
}

private fun weightExpression(weight: Float): AnimationExpression {
    return when (val clamped = weight.coerceIn(0f, 1f)) {
        0f -> AnimationExpression.ZERO
        1f -> AnimationExpression.ONE
        else -> AnimationExpression(String.format(Locale.ROOT, "%.4f", clamped))
    }
}

private fun parseScenePathSegments(path: String): List<String> =
    path.split('/').mapNotNull { it.trim().takeIf(String::isNotEmpty) }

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

private fun findNodeByPathSuffix(root: SceneObject, suffix: List<String>): SceneObject? {
    if (suffix.isEmpty()) return root
    val leaf = suffix.last()
    fun matchesSuffix(candidate: SceneObject): Boolean {
        var cursor: SceneObject? = candidate
        for (index in suffix.lastIndex downTo 0) {
            val node = cursor ?: return false
            if (node === root) return false
            val expected = suffix[index]
            val nodeName = if (node.modelSource != null) node.poseName else node.name
            if (node.name != expected && nodeName != expected) return false
            cursor = node.physicalParent
        }
        return true
    }

    fun search(current: SceneObject): SceneObject? {
        if (current.isRemoved) return null
        val currentName = if (current.modelSource != null) current.poseName else current.name
        if (current !== root && (current.name == leaf || currentName == leaf) && matchesSuffix(current)) return current
        for (child in current.children) {
            search(child)?.let { return it }
        }
        return null
    }
    return search(root)
}
