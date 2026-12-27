package ru.hollowhorizon.hollowengine.common.scene

import net.minecraft.nbt.CompoundTag
import ru.hollowhorizon.hollowengine.common.scripting.nodes.ClientNodeBinding
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.api.schema.schema
import ru.hollowhorizon.hollowengine.common.files.EngineAssets
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.HexFormat
import java.util.UUID

internal var SceneObject.worldVariant: SceneWorldVariant?
    get() = scene.extensionOrNull<SceneWorldState>()?.variants?.get(this)
    set(value) {
        if (value == null) scene.extensionOrNull<SceneWorldState>()?.variants?.remove(this)
        else scene.extension(::SceneWorldState).variants[this] = value
    }

/** Immutable project resources. Private editor data is never advertised in the client prefab catalog. */
internal class SceneWorldVariant private constructor(val id: String, val document: ScenePrefab?) {
    internal val nodes: Set<List<String>> =
        document?.ops.orEmpty().mapNotNullTo(hashSetOf()) { (it as? PrefabOp.AddNode)?.let { op -> op.parent + op.name } }

    private data class Slot(val path: List<String>, val id: UUID, val isScene: Boolean)
    private val components = buildMap<Slot, Boolean> {
        for (op in document?.ops.orEmpty()) when (op) {
            is PrefabOp.SetComponent -> if (!op.component.getBoolean("patch")) put(Slot(op.path, op.id, op.isScene), true)
            is PrefabOp.RemoveComponent -> put(Slot(op.path, op.id, op.isScene), false)
            else -> Unit
        }
    }

    fun componentPresence(path: List<String>, id: UUID, isScene: Boolean = false): Boolean? = components[Slot(path, id, isScene)]

    fun mountOwner(scene: Scene) {
        val prefab = document ?: return
        require(prefab.ownerType == PrefabOwner.SCENE)
        for (op in prefab.ops) {
            require(op.targetPath.isEmpty())
            when (op) {
                is PrefabOp.SetComponent -> {
                    if (!op.component.getBoolean("patch") || scene.component(op.id) != null) {
                        val tag = op.component.copy()
                        if (!tag.contains("enabled")) tag.putBoolean("enabled", scene.componentEnabled(op.id))
                        SceneComponentData.applyEntry(scene, op.id, tag, false)
                    }
                }
                is PrefabOp.RemoveComponent -> scene.detach(op.id)
                else -> error("Invalid scene override")
            }
        }
    }

    fun mount(root: SceneObject) {
        val prefab = document ?: return
        root.setSceneSource(prefab.base?.let(::SceneSource))
        val structure = prefab.ops.filterNot { it is PrefabOp.SetComponent && it.component.getBoolean("patch") }
        ScenePrefab.of(ops = structure).applyTo(root, syncOnly = false, preserveIds = true)
        requireNotNull(root.scene.extensionOrNull<ComponentLoad>()).patchVariant(root)
    }

    fun applyPatches(root: SceneObject) {
        for (op in document?.ops.orEmpty()) {
            if (op !is PrefabOp.SetComponent || !op.component.getBoolean("patch")) continue
            val node = root.resolveRelative(op.path)?.componentOwner(op.isScene) ?: continue
            if (node.component(op.id) !is Component) continue
            val data = op.component.copy()
            if (!data.contains("enabled")) data.putBoolean("enabled", node.componentEnabled(op.id))
            SceneComponentData.set(node, op.id, data, syncOnly = false)
        }
    }

    companion object {
        private val directory get() = EngineAssets.projectRoot.resolve("scene_variants")
        private val digestPattern = Regex("[0-9a-f]{64}")

        fun valid(id: String) = digestPattern.matches(id)

        private fun digest(bytes: ByteArray): String =
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

        fun read(id: String): SceneWorldVariant {
            require(valid(id))
            val prefab = runCatching {
                val bytes = Files.readAllBytes(directory.resolve(id + ScenePrefab.EXTENSION))
                require(digest(bytes) == id) { "Modified scene variant $id" }
                ScenePrefab.read(bytes.inputStream())
            }.onFailure { HollowEngine.LOGGER.error("Cannot load scene variant {}", id, it) }.getOrNull()
            return SceneWorldVariant(id, prefab)
        }

        internal fun publish(prefab: ScenePrefab): SceneWorldVariant? {
            if (prefab.ops.isEmpty() && prefab.base != null) return null
            val bytes = ByteArrayOutputStream().also(prefab::write).toByteArray()
            val id = digest(bytes)
            val dir = directory
            Files.createDirectories(dir)
            require(!Files.isSymbolicLink(dir)) { "Invalid scene variant directory $dir" }
            val file = dir.resolve(id + ScenePrefab.EXTENSION)
            if (Files.exists(file)) {
                require(!Files.isSymbolicLink(file) && bytes.contentEquals(Files.readAllBytes(file)))
            } else {
                val temp = Files.createTempFile(dir, id, ".tmp")
                try {
                    Files.write(temp, bytes)
                    Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE)
                } finally {
                    Files.deleteIfExists(temp)
                }
            }
            return SceneWorldVariant(id, prefab)
        }

        fun authored(root: SceneObject): ScenePrefab {
            val variant = root.worldVariant ?: return ScenePrefab.of(root.sceneSource?.location)
            return checkNotNull(variant.document) { "Unavailable scene variant ${variant.id}" }
        }

        /** Only editor-created branches participate. Runtime attachments have no authoring document. */
        fun branch(root: SceneObject, child: SceneObject): ScenePrefab? {
            val doc = authored(root)
            val path = PrefabOpEditor.relativePath(root, child)
            val added = doc.ops.filterIsInstance<PrefabOp.AddNode>().singleOrNull { it.parent + it.name == path } ?: return null
            val ops = doc.ops.filter { it.affectsSubtree(path) }.map { it.replacePathPrefix(path, emptyList()) }
            return ScenePrefab.of(added.source, ops)
        }

        fun without(root: SceneObject, child: SceneObject): SceneWorldVariant? =
            publish(PrefabOpEditor.removeNode(authored(root), PrefabOpEditor.relativePath(root, child)))

        fun spawn(scene: Scene, prefab: ScenePrefab) {
            require(prefab.ownerType == PrefabOwner.SCENE && prefab.ops.all(::allowed)) { "Invalid network scene" }
            if (prefab.base != null && prefab.ops.isEmpty()) {
                prefab.conditionProblem(ComponentPath.of(scene))?.let { throw IllegalArgumentException(it) }
                scene.setSceneSource(SceneSource(prefab.base))
                return
            }
            prefab.applyTo(scene)
            val snapshot = ScenePrefab.capture(scene)
            val services = snapshot.ops.filter { it is PrefabOp.SetComponent && it.isScene }
            if (services.isNotEmpty()) scene.extension(::SceneWorldState).ownerVariant = publish(snapshot.withOps(services))
            for (root in scene.children) root.worldVariant = publish(ScenePrefab.capture(root))
        }

        fun spawn(root: SceneObject, prefab: ScenePrefab) {
            require(prefab.ownerType == PrefabOwner.OBJECT && prefab.ops.all(::allowed)) { "Invalid network prefab" }
            prefab.placementProblem(root)?.let { throw IllegalArgumentException(it) }
            root.scene.loadComponents {
                root.setSceneSource(prefab.base?.let(::SceneSource))
                ScenePrefab.of(ops = prefab.ops).applyTo(root, syncOnly = true, preserveIds = true)
                root.worldVariant = publish(prefab)
            }
        }

        private fun allowed(op: PrefabOp): Boolean = when (op) {
            is PrefabOp.SetComponent -> !op.component.contains("patch") && !op.component.contains("state") &&
                SceneComponentData.forNetwork(op.component) == op.component
            else -> true
        }

        fun edit(scene: Scene, edit: SceneEdit, syncOnly: Boolean): Boolean {
            if (edit.target.isExternal) return false
            if (!edit.target.isScene) {
                val root = scene.resolve(edit.target)?.placementRoot() ?: return false
                return edit(root, edit, syncOnly) { edit.applyTo(root, syncOnly) }
            }
            if (edit !is SceneEdit.Component) return edit.applyTo(scene, syncOnly)
            if (scene.editComponentData(edit.id, syncOnly) != edit.before) return false
            val after = edit.after
            if (after != null && (after.contains("patch") || after.contains("state") ||
                    syncOnly && SceneComponentData.forNetwork(after) != after)) return false
            val state = scene.extension(::SceneWorldState)
            val prefab = state.ownerVariant?.let { checkNotNull(it.document) }
                ?: ScenePrefab.of(ownerType = PrefabOwner.SCENE)
            val next = when {
                after == null -> PrefabOpEditor.removeComponent(prefab, scene, emptyList(), edit.id)
                scene.component(edit.id) is Component -> patch(prefab, null, scene, edit)
                else -> PrefabOpEditor.setComponent(prefab, emptyList(), edit.id, after, true)
            }
            val version = if (next.ops.isEmpty()) null else publish(next)
            if (!edit.applyTo(scene, syncOnly)) return false
            state.ownerVariant = version
            return true
        }

        fun edit(root: SceneObject, edit: SceneEdit, syncOnly: Boolean, apply: () -> Boolean): Boolean {
            val node = root.resolveEditOwner(edit.target) ?: return false
            if (node is Scene && edit !is SceneEdit.Component) return false
            if (node === root && (edit is SceneEdit.Pose || edit is SceneEdit.Enable || edit is SceneEdit.Rename)) {
                return apply()
            }
            if (edit is SceneEdit.Component) {
                if (node.editComponentData(edit.id, syncOnly) != edit.before) return false
                if (edit.after?.contains("patch") == true || edit.after?.contains("state") == true) return false
                if (syncOnly && edit.after != null && SceneComponentData.forNetwork(edit.after) != edit.after) return false
            }
            val prefab = authored(root)
            val next = if (edit is SceneEdit.Component && node.component(edit.id) is Component && edit.after != null) {
                patch(prefab, root, node, edit)
            } else PrefabOpEditor.applySceneEdit(prefab, root, edit)
            if (syncOnly && edit is SceneEdit.Branch && edit.after != null &&
                !edit.after.ops.all(::allowed)) return false
            val version = try {
                publish(next)
            } catch (failure: Exception) {
                HollowEngine.LOGGER.error("Failed to publish variant for {}", root.address, failure)
                return false
            }
            if (!apply()) return false
            root.worldVariant = version
            return true
        }

        private fun patch(prefab: ScenePrefab, root: SceneObject?, node: ComponentOwner, edit: SceneEdit.Component): ScenePrefab {
            val path = if (node is SceneObject) PrefabOpEditor.relativePath(requireNotNull(root), node) else emptyList()
            val previous = prefab.ops.filterIsInstance<PrefabOp.SetComponent>().lastOrNull {
                it.id == edit.id && it.path == path && it.isScene == edit.target.isScene
            }
            val before = requireNotNull(edit.before)
            val after = requireNotNull(edit.after)
            val data = previous?.component?.copy() ?: CompoundTag().apply {
                putString("type", before.getString("type"))
                putBoolean("patch", true)
                put("data", CompoundTag())
            }
            val component = node.component(edit.id) as Component
            val schema = component.schema()
            val fields = data.getCompound("data")
            val old = before.getCompound("data")
            val updated = after.getCompound("data")
            val inherited = if (data.getBoolean("patch")) inheritedComponent(prefab, path, edit) else null
            for (key in updated.allKeys) {
                if (component !is ClientNodeBinding && schema[key] == null) continue
                val value = updated.get(key) ?: continue
                if (old.get(key) == value) continue
                if (inherited?.getCompound("data")?.get(key) == value) fields.remove(key)
                else fields.put(key, value.copy())
            }
            val enabled = after.getBoolean("enabled")
            if (enabled != before.getBoolean("enabled")) {
                if (inherited?.getBoolean("enabled") == enabled) data.remove("enabled")
                else data.putBoolean("enabled", enabled)
            }
            if (fields.isEmpty && !data.contains("enabled")) return PrefabOpEditor.resetComponent(prefab, path, edit.id, edit.target.isScene)
            return PrefabOpEditor.setComponent(prefab, path, edit.id, data, edit.target.isScene)
        }

        private fun inheritedComponent(prefab: ScenePrefab, path: List<String>, edit: SceneEdit.Component): CompoundTag? {
            val base = prefab.base?.let(ScenePrefabs::parse) ?: return null
            var node = ScenePrefabs.evaluate(base)?.root ?: return null
            for (segment in path) {
                node = node.children[segment] ?: return null
                node.source?.let { node = ScenePrefabs.evaluate(ScenePrefab.of(it, node.mountedOps)).root }
            }
            return if (edit.target.isScene) node.sceneComponents[edit.id] else node.components[edit.id]
        }
    }
}
