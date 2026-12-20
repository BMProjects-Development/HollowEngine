package ru.hollowhorizon.hollowengine.common.scene

import net.minecraft.nbt.CompoundTag

/** Projects a scene document into named top-level branches without introducing a transform node. */
internal object ScenePrefabPlacement {
    fun apply(scene: Scene, document: ScenePrefab) {
        val asset = ScenePrefabs.evaluate(document, side = scene.context.side)
        PrefabPlacement.check(asset, scene)?.let { throw IllegalArgumentException(it) }
        require(asset.diagnostics.isEmpty()) { asset.diagnostics.joinToString { it.message } }
        val root = asset.root
        for (name in root.children.keys) require(scene.children.none { it.name == name }) {
            "A root named '$name' already exists"
        }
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

    private fun absolute(raw: CompoundTag) = raw.copy().also {
        SceneAddressRewriter.remapSelfAddresses(it, SceneAddress())
    }

    private fun branch(node: EvaluatedNode): ScenePrefab {
        val ops = mutableListOf<PrefabOp>()
        fun emit(current: EvaluatedNode, path: List<String>) {
            require(current.sceneComponents.isEmpty() && current.removedSceneComponents.isEmpty()) {
                "Scene components must be placed directly on the scene"
            }
            for ((id, tag) in current.components) ops += PrefabOp.SetComponent(path, id, absolute(tag))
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

    fun replace(scene: Scene, document: ScenePrefab) = scene.loadComponents {
        require(document.ownerType == PrefabOwner.SCENE)
        val asset = ScenePrefabs.evaluate(document, side = scene.context.side)
        require(asset.diagnostics.isEmpty()) { asset.diagnostics.joinToString { it.message } }
        val root = asset.root
        val data = CompoundTag()
        for ((id, tag) in root.sceneComponents) data.put(id.toString(), absolute(tag))
        SceneComponentData.apply(scene, data, false, root.removedSceneComponents)
        for (old in scene.children.toList()) if (old.name !in root.children) old.remove()
        for ((name, child) in root.children) {
            val node = scene.children.find { it.name == name } ?: scene.create(name)
            PrefabOverrides.replace(node, branch(child))
        }
    }
}

/** One live source per scene. A failed reload leaves the last valid instance in place. */
fun Scene.setSceneSource(source: SceneSource?) {
    if (source == sceneSource && sourceProblem == null) return
    val next = source?.let {
        val id = requireNotNull(ScenePrefabs.parse(it.location)) { "Invalid source '${it.location}'" }
        requireNotNull(ScenePrefabs.evaluate(id, side = context.side)) { "Missing scene prefab '$id'" }
    }
    if (next != null) sceneSourceProblem(next)?.let { throw IllegalArgumentException(it) }
    loadComponents {
        PrefabOpApplier.mountScene(this, next ?: EvaluatedPrefab(EvaluatedNode(), emptyList(), emptySet(), false))
        if (source != sceneSource) extensionOrNull<SceneWorldState>()?.linkedOverrides = CompoundTag()
        prefabMount.source = source
        if (source != null) extensionOrNull<SceneWorldState>()?.ownerVariant?.mountOwner(this)
        prefabMount.problem = null
        hierarchyChanged(true)
    }
}

private fun Scene.sceneSourceProblem(asset: EvaluatedPrefab): String? {
    asset.diagnostics.firstOrNull()?.let { return it.message }
    val conflict = children.firstOrNull { it !in prefabMount.imported && it.name in asset.root.children }
    if (conflict != null) return "Root '${conflict.name}' already exists"
    return PrefabPlacement.check(asset, this, replace = true)
}

internal fun Scene.reloadSceneSource() {
    val source = sceneSource ?: return
    val id = ScenePrefabs.parse(source.location) ?: return
    val asset = ScenePrefabs.evaluate(id, side = context.side)
    val problem = if (asset == null) "Missing scene prefab '$id'" else sceneSourceProblem(asset)
    if (prefabMount.problem != problem) {
        prefabMount.problem = problem
        hierarchyChanged(false)
    }
    if (problem == null && asset != null) loadComponents {
        PrefabOpApplier.mountScene(this, asset)
        extensionOrNull<SceneWorldState>()?.let { state ->
            state.restoreLinked(this)
            state.ownerVariant?.mountOwner(this)
            extensionOrNull<ComponentLoad>()?.restoreWorld(this)
        }
    }
}
