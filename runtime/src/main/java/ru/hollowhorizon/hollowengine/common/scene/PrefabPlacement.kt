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

internal fun ComponentCondition.description(): String {
    val join = if (match == ComponentMatch.ALL) " and " else " or "
    val verb = if (excluded) "Excludes" else "Requires"
    return "$verb ${components.joinToString(join) { it.java.simpleName }} ($search)"
}

fun ScenePrefab.placementProblem(owner: ComponentOwner): String? =
    PrefabPlacement.check(ScenePrefabs.evaluate(this, side = owner.scene.context.side), owner)

fun ScenePrefab.childProblem(parent: SceneObject): String? =
    PrefabPlacement.child(ScenePrefabs.evaluate(this, side = parent.scene.context.side), parent)

/** Checks the destination before mounting, then the combined hierarchy without running any callbacks. */
internal class PrefabPlacement private constructor(private val scene: Scene) {
    private var projectedScene: List<ComponentPath.Member>? = null
    private var previous: SceneSourceMount? = null
    companion object {
        fun child(asset: EvaluatedPrefab, parent: SceneObject) =
            PrefabPlacement(parent.scene).validate(asset, null, ComponentPath.of(parent), false)

        fun check(asset: EvaluatedPrefab, owner: ComponentOwner, replace: Boolean = false): String? {
            val parent = (owner as? SceneObject)?.parent?.let { ComponentPath.of(it) }
            return PrefabPlacement(owner.scene).validate(asset, owner, parent, replace)
        }
    }

    private fun validate(
        asset: EvaluatedPrefab, owner: ComponentOwner?, parent: ComponentPath?, replace: Boolean,
    ): String? {
        val sceneOwner = owner is Scene
        if (replace) previous = if (owner is Scene) owner.prefabMount else (owner as? SceneObject)?.sourceMount
        if (sceneOwner != (asset.ownerType == PrefabOwner.SCENE))
            return "Expected a ${asset.ownerType} destination"
        asset.diagnostics.firstOrNull { it.kind == PrefabDiagnosticKind.INVALID_DATA }?.let { return it.message }
        val root = asset.root
        if (sceneOwner && (root.pose != null || root.enabled != null || root.source != null))
            return "A scene has no local node transform, switch or node source"
        if (!sceneOwner && parent != null && (root.sceneComponents.isNotEmpty() || root.removedSceneComponents.isNotEmpty()))
            return "An embedded prefab cannot change components of the containing scene"
        val before = members(owner, replace)
        val destination = ComponentPath(scene, parent, before, if (sceneOwner) before else members(scene, replace))
        for (definition in asset.definitions) {
            for (condition in definition.conditions) condition.problem(destination, asset.ownerType)?.let { return it }
        }
        if (asset.pending) return null
        if (sceneOwner && root.components.isNotEmpty()) return "A scene cannot contain node components on its owner"
        if (!sceneOwner && root.sceneComponents.isNotEmpty()) {
            val services = members(scene, replace)
            combine(services, root.sceneComponents, root.removedSceneComponents)?.let { return it }
            projectedScene = services
            verify(ComponentPath(scene, null, services, services), true)?.let { return it }
        }
        val tags = if (sceneOwner) root.sceneComponents else root.components
        val removed = if (sceneOwner) root.removedSceneComponents else root.removedComponents
        combine(before, tags, removed)?.let { return it }
        val inherited = parent ?: owner?.let { UiHierarchy.previewParent(it, before) }?.let {
            ComponentPath(scene, null, listOf(ComponentPath.Member(it, true)))
        }
        if (sceneOwner) projectedScene = before
        val path = ComponentPath(scene, inherited, before, projectedScene)
        verify(path, sceneOwner)?.let { return it }
        return children(root, owner, if (sceneOwner) null else path, asset.dependencies)
    }

    private fun members(owner: ComponentOwner?, replace: Boolean): MutableList<ComponentPath.Member> {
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
            if (previous != null && current != null && !current.isImported && current !in previous!!.imported)
                return "A local child named '$name' already exists"
            val combined = members(current, true)
            if (child.sceneComponents.isNotEmpty()) return "$name cannot contain scene components"
            if (child.source != null) {
                val id = ScenePrefabs.parse(child.source!!) ?: return "Invalid source on $name"
                if (id in ancestors || SceneSource(child.source!!).isModelAsset) continue
                val nested = ScenePrefabs.evaluate(ScenePrefab.of(id.toString(), child.mountedOps), ancestorIds = ancestors,
                    side = scene.context.side)
                nested.diagnostics.firstOrNull { it.kind == PrefabDiagnosticKind.INVALID_DATA }?.let { return it.message }
                if (nested.ownerType == PrefabOwner.SCENE || nested.root.sceneComponents.isNotEmpty())
                    return "$name requires a node prefab"
                for (layer in nested.definitions) for (rule in layer.conditions)
                    rule.problem(ComponentPath(scene, parent, combined, projectedScene), PrefabOwner.OBJECT)?.let { return "$name: $it" }
                combine(combined, nested.root.components, nested.root.removedComponents)?.let { return "$name: $it" }
                combine(combined, child.components, child.removedComponents)?.let { return "$name: $it" }
                val path = ComponentPath(scene, parent, combined, projectedScene)
                verify(path, false)?.let { return "$name: $it" }
                children(nested.root, current, path, ancestors + nested.dependencies)?.let { return "$name/$it" }
            } else {
                combine(combined, child.components, child.removedComponents)?.let { return "$name: $it" }
                val path = ComponentPath(scene, parent, combined, projectedScene)
                verify(path, false)?.let { return "$name: $it" }
                children(child, current, path, ancestors)?.let { return "$name/$it" }
            }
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
