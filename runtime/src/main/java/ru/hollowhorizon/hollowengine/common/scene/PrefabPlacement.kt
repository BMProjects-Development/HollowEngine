package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.serialization.Serializable
import net.minecraft.nbt.CompoundTag
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.common.ui.scene.UiHierarchy
import java.util.UUID

@Serializable
enum class PrefabOwner { OBJECT, SCENE }

/** Author requirements refer to registered component IDs so absent addons can be restored. */
@Serializable
data class PrefabCondition(
    val components: List<String>,
    val search: ComponentSearch = ComponentSearch.SELF,
    val match: ComponentMatch = ComponentMatch.ALL,
    val excluded: Boolean = false,
) {
    internal fun equivalentTo(other: PrefabCondition): Boolean {
        if (search != other.search || excluded != other.excluded) return false
        val types = components.toSet()
        return (types.size <= 1 || match == other.match) && types == other.components.toSet()
    }

    internal fun problem(path: ComponentPath, owner: PrefabOwner): String? {
        if (components.isEmpty()) return "Select at least one component"
        if (owner == PrefabOwner.SCENE && search != ComponentSearch.SELF)
            return "A scene condition must refer to the scene itself"
        val types = components.map { id ->
            ResourceLocation.tryParse(id)?.let { ComponentRegistry.ofOrNull(it) }?.type
                ?: return "Unknown component '$id'"
        }
        val rule = ComponentCondition(types, search, match, excluded)
        return if (path.matches(rule) == excluded) rule.description() else null
    }
}

internal fun List<PrefabCondition>.distinctConditions(): List<PrefabCondition> = buildList {
    for (condition in this@distinctConditions) {
        val types = condition.components.distinct()
        val rule = condition.copy(components = types, match = if (types.size < 2) ComponentMatch.ALL else condition.match)
        if (none(rule::equivalentTo)) add(rule)
    }
}

internal fun ComponentCondition.description(): String {
    val join = if (match == ComponentMatch.ALL) " and " else " or "
    val verb = if (excluded) "Excludes" else "Requires"
    return "$verb ${components.joinToString(join) { it.java.simpleName }} ($search)"
}

internal fun ScenePrefab.conditionProblem(path: ComponentPath): String? =
    conditions.firstNotNullOfOrNull { it.problem(path, ownerType) }

fun ScenePrefab.placementProblem(owner: ComponentOwner): String? =
    PrefabPlacement.check(ScenePrefabs.evaluate(this, side = owner.scene.context.side), owner)

fun ScenePrefab.childProblem(parent: SceneObject): String? =
    PrefabPlacement.child(ScenePrefabs.evaluate(this, side = parent.scene.context.side), parent)

internal object PrefabPlacement {
    fun child(asset: EvaluatedPrefab, parent: SceneObject) =
        PlacementValidation(parent.scene).validate(asset, null, ComponentPath.of(parent))

    fun check(asset: EvaluatedPrefab, owner: ComponentOwner, replace: Boolean = false): String? {
        val parent = (owner as? SceneObject)?.parent?.let { ComponentPath.of(it) }
        val previous = if (!replace) null else when (owner) {
            is Scene -> owner.prefabMount
            is SceneObject -> owner.sourceMount
            else -> null
        }
        return PlacementValidation(owner.scene, previous).validate(asset, owner, parent)
    }

    fun apply(scene: Scene, document: ScenePrefab) {
        val asset = ScenePrefabs.evaluate(document, side = scene.context.side)
        check(asset, scene)?.let { throw IllegalArgumentException(it) }
        val root = asset.root
        val components = root.sceneComponents.mapValues { (_, tag) -> SceneComponentData.readSceneComponent(tag, scene) }
        val branches = root.children.mapValues { (_, node) -> branch(node) }
        scene.loadComponents {
            val created = mutableListOf<SceneObject>()
            try {
                for ((name, prefab) in branches) {
                    val node = scene.create(name)
                    created.add(node)
                    prefab.applyTo(node, syncOnly = false, preserveIds = true)
                }
                for ((id, data) in components) SceneComponentData.put(scene, id, data)
            } catch (failure: Exception) {
                for (node in created.asReversed()) node.remove()
                throw failure
            }
        }
    }

    private fun branch(node: EvaluatedNode): ScenePrefab {
        val ops = mutableListOf<PrefabOp>()
        fun emit(current: EvaluatedNode, path: List<String>) {
            require(current.sceneComponents.isEmpty() && current.removedSceneComponents.isEmpty()) {
                "Scene components must be placed directly on the scene"
            }
            for ((id, tag) in current.components) ops += PrefabOp.SetComponent(path, id, SceneComponentData.absolute(tag))
            for (id in current.removedComponents) ops += PrefabOp.RemoveComponent(path, id)
            for (op in current.mountedOps) ops += op.reroot(path + op.targetPath)
            for ((name, child) in current.children) {
                ops += PrefabOp.AddNode(path, name, child.pose, child.enabled ?: true, child.source)
                emit(child, path + name)
            }
        }
        node.pose?.let { ops += PrefabOp.SetPose(emptyList(), it) }
        node.enabled?.let { ops += PrefabOp.SetEnabled(emptyList(), it) }
        emit(node, emptyList())
        return ScenePrefab.of(node.source, ops)
    }

    fun capture(scene: Scene, projection: ComponentProjection): ScenePrefab {
        val ops = mutableListOf<PrefabOp>()
        val snapshot = scene.extensionOrNull<SceneProjection>()
        for ((id, value) in scene.components) {
            val entry = scene.componentSet.entry(id) ?: continue
            if (snapshot?.includes(entry) == false) continue
            val tag = if (projection == ComponentProjection.NETWORK) SceneComponentData.network(scene, id)
                else SceneComponentData.encode(value, snapshot?.enabled(entry) ?: entry.enabled, projection, snapshot?.fields(entry))
            if (tag != null) ops += PrefabOp.SetComponent(emptyList(), id, tag, isScene = true)
        }
        for (node in scene.children) {
            val branch = ScenePrefab.branch(node, projection, projectScene = true)
            val addresses = branch.ops.map { op ->
                if (op !is PrefabOp.SetComponent) return@map op
                val scope = node.resolveRelative(op.path)?.enclosingSourceRoot() ?: node
                val raw = op.component.copy()
                SceneAddressRewriter.remapSelfAddresses(raw, scope.address)
                op.copy(component = raw)
            }
            ops += branch.withOps(addresses).insertOps(emptyList(), node.name)
        }
        return ScenePrefab.of(ops = ops, ownerType = PrefabOwner.SCENE)
    }

    /** Restoring a snapshot replaces its destination, so placement conditions no longer apply. */
    fun replace(scene: Scene, document: ScenePrefab) = scene.loadComponents {
        require(document.ownerType == PrefabOwner.SCENE)
        val asset = ScenePrefabs.evaluate(document, side = scene.context.side)
        require(asset.diagnostics.isEmpty()) { asset.diagnostics.joinToString { it.message } }
        val root = asset.root
        val data = CompoundTag()
        for ((id, tag) in root.sceneComponents) data.put(id.toString(), SceneComponentData.absolute(tag))
        SceneComponentData.apply(scene, data, false, root.removedSceneComponents)
        for (old in scene.children.toList()) if (old.name !in root.children) old.remove()
        for ((name, child) in root.children) {
            val node = scene.children.find { it.name == name } ?: scene.create(name)
            PrefabOverrides.replace(node, branch(child))
        }
    }
}

/** Simulates one placement without mutating the destination or invoking lifecycle callbacks. */
private class PlacementValidation(private val scene: Scene, private val previous: SceneSourceMount? = null) {
    private var projectedScene: List<ComponentPath.Member>? = null

    fun validate(
        asset: EvaluatedPrefab, owner: ComponentOwner?, parent: ComponentPath?,
    ): String? {
        val sceneOwner = owner is Scene
        if (sceneOwner != (asset.ownerType == PrefabOwner.SCENE))
            return "Expected a ${asset.ownerType} destination"
        asset.diagnostics.firstOrNull { sceneOwner || it.kind == PrefabDiagnosticKind.INVALID_DATA }?.let { return it.message }
        val root = asset.root
        if (sceneOwner && (root.pose != null || root.enabled != null || root.source != null))
            return "A scene has no local node transform, switch or node source"
        if (owner is Scene) {
            val conflict = owner.children.firstOrNull { it.name in root.children && previous?.imported?.contains(it) != true }
            if (conflict != null) return "Root '${conflict.name}' already exists"
        }
        if (!sceneOwner && parent != null && (root.sceneComponents.isNotEmpty() || root.removedSceneComponents.isNotEmpty()))
            return "An embedded prefab cannot change components of the containing scene"
        val before = members(owner)
        val services = if (sceneOwner) before else members(scene)
        val destination = ComponentPath(scene, parent, before, services)
        for (definition in asset.definitions) definition.conditionProblem(destination)?.let { return it }
        if (asset.pending) return null
        if (sceneOwner && root.components.isNotEmpty()) return "A scene cannot contain node components on its owner"
        if (!sceneOwner && (root.sceneComponents.isNotEmpty() || root.removedSceneComponents.isNotEmpty())) {
            combine(services, root.sceneComponents, root.removedSceneComponents)?.let { return it }
            verify(ComponentPath(scene, null, services, services), true)?.let { return it }
        }
        val tags = if (sceneOwner) root.sceneComponents else root.components
        val removed = if (sceneOwner) root.removedSceneComponents else root.removedComponents
        combine(before, tags, removed)?.let { return it }
        val inherited = parent ?: owner?.let { UiHierarchy.previewParent(it, before) }?.let {
            ComponentPath(scene, null, listOf(ComponentPath.Member(it, true)))
        }
        projectedScene = services
        val path = ComponentPath(scene, inherited, before, projectedScene)
        verify(path, sceneOwner)?.let { return it }
        return children(root, owner, if (sceneOwner) null else path, asset.dependencies)
    }

    private fun members(owner: ComponentOwner?, replace: Boolean = true): MutableList<ComponentPath.Member> {
        val result = mutableListOf<ComponentPath.Member>()
        if (owner == null) return result
        for ((id, value) in owner.components) {
            if (value !is Component) continue
            if (replace && previous?.defaults?.contains(SceneComponentRef(owner, id)) == true) {
                val incoming = owner.createDefaultComponent(id)?.data
                if (incoming == null || sameComponentConfig(incoming, value)) continue
            }
            result += ComponentPath.Member(value.javaClass, owner.componentEnabled(id), id, value as? SceneScope)
        }
        return result
    }

    private fun combine(
        list: MutableList<ComponentPath.Member>, incoming: Map<UUID, CompoundTag>, removed: Set<UUID>,
    ): String? {
        list.removeAll { it.id in removed }
        for ((id, tag) in incoming) {
            val type = ResourceLocation.tryParse(tag.getString("type"))?.let { ComponentRegistry.ofOrNull(it) } ?: continue
            val existing = list.firstOrNull { it.id == id }
            if (existing != null && ComponentRegistry.canonicalType(existing.type.kotlin) != type.type)
                return "Component '$id' already has another type"
            val scope = if (SceneScope::class.java.isAssignableFrom(type.type.java)) type.create() as SceneScope else null
            if (existing != null) list.remove(existing)
            list += ComponentPath.Member(type.type.java, tag.getBoolean("enabled"), id, scope)
        }
        return null
    }

    private fun verify(path: ComponentPath, sceneOwner: Boolean): String? {
        path.parent?.childProblem()?.let { return it }
        if (path.members.count { it.scope != null } > 1) return "Only one scope is allowed per node"
        val unique = hashSetOf<Class<*>>()
        for (member in path.members) {
            val type = ComponentRegistry.canonicalType(member.type.kotlin).java
            val rules = ComponentRules.of(type)
            if (!rules.acceptsType(if (sceneOwner) Scene::class else SceneObject::class))
                return "${type.simpleName} cannot be attached to this owner"
            if (rules.isUnique && !unique.add(type)) return "Duplicate component ${type.simpleName}"
            if (!rules.acceptsExtensions(scene, path.scope)) return "${type.simpleName} requires ${rules.extensions.joinToString { it.java.simpleName }}"
            path.parent?.childProblem(type)?.let { return it }
            path.violation(member)?.let { return "${type.simpleName} ${it.description()}" }
        }
        return null
    }

    private fun children(
        root: EvaluatedNode, owner: ComponentOwner?, parent: ComponentPath?, ancestors: Set<ResourceLocation>,
    ): String? {
        val live = when (owner) {
            is SceneObject -> owner.children
            is Scene -> owner.children
            else -> emptyList()
        }
        for ((name, child) in root.children) {
            val current = live.find { it.name == name }
            if (previous != null && current != null && !current.isImported && current !in previous.imported)
                return "A local child named '$name' already exists"
            val combined = members(current)
            if (child.sceneComponents.isNotEmpty() || child.removedSceneComponents.isNotEmpty()) return "$name cannot contain scene components"
            val source = child.source
            val nested = if (source != null) {
                val id = ScenePrefabs.parse(source) ?: return "Invalid source on $name"
                if (id in ancestors || SceneSource(source).isModelAsset) continue
                val nested = ScenePrefabs.evaluate(ScenePrefab.of(id.toString(), child.mountedOps), ancestorIds = ancestors,
                    side = scene.context.side)
                nested.diagnostics.firstOrNull { it.kind == PrefabDiagnosticKind.INVALID_DATA }?.let { return it.message }
                if (nested.ownerType == PrefabOwner.SCENE || nested.root.sceneComponents.isNotEmpty() || nested.root.removedSceneComponents.isNotEmpty())
                    return "$name requires a node prefab"
                val destination = ComponentPath(scene, parent, combined, projectedScene)
                for (layer in nested.definitions) layer.conditionProblem(destination)?.let { return "$name: $it" }
                combine(combined, nested.root.components, nested.root.removedComponents)?.let { return "$name: $it" }
                nested
            } else null
            combine(combined, child.components, child.removedComponents)?.let { return "$name: $it" }
            val path = ComponentPath(scene, parent, combined, projectedScene)
            verify(path, false)?.let { return "$name: $it" }
            val dependencies = if (nested == null) ancestors else ancestors + nested.dependencies
            children(nested?.root ?: child, current, path, dependencies)?.let { return "$name/$it" }
        }
        for (child in live) {
            if (child.isImported || child.name in root.children) continue
            val path = ComponentPath(scene, parent, members(child, false), projectedScene)
            verify(path, false)?.let { return "${child.name}: $it" }
            children(EvaluatedNode(), child, path, ancestors)?.let { return "${child.name}/$it" }
        }
        return null
    }
}
