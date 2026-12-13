package ru.hollowhorizon.hollowengine.common.scene

import net.minecraft.nbt.CompoundTag
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.api.schema.schema
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.HexFormat

internal var SceneObject.worldVariant: SceneWorldVariant?
    get() = scene.extensionOrNull<SceneWorldState>()?.variants?.get(createdId)
    set(value) {
        val id = requireNotNull(createdId)
        if (value == null) scene.extensionOrNull<SceneWorldState>()?.variants?.remove(id)
        else scene.extension(::SceneWorldState).variants[id] = value
    }

/** Immutable project resources. Private editor data is never advertised in the client prefab catalog. */
internal class SceneWorldVariant private constructor(val id: String, val document: ScenePrefab?) {
    internal val nodes = document?.ops.orEmpty().mapNotNullTo(hashSetOf()) { (it as? PrefabOp.AddNode)?.id }

    fun mount(root: SceneObject) {
        val prefab = document ?: return
        root.setSceneSource(prefab.base?.let(::SceneSource))
        val structure = prefab.ops.filterNot { it is PrefabOp.SetComponent && it.component.getBoolean("patch") }
        ScenePrefab.of(ops = structure).applyTo(root, syncOnly = false, preserveIds = true)
        applyPatches(root)
    }

    fun applyPatches(root: SceneObject) {
        for (op in document?.ops.orEmpty()) {
            if (op !is PrefabOp.SetComponent || !op.component.getBoolean("patch")) continue
            val address = op.component.getString("address")
            val target = root.resolveRelative(op.path)
            val node = if (address.isEmpty() || target?.componentAddress(op.id)?.second == address) target
                else root.scene.extensionOrNull<SceneWorldState>()?.resolve(root, op.id, address)
            if (node == null) continue
            if (node.component(op.id) !is Component) continue
            val data = op.component.copy()
            if (!data.contains("enabled")) data.putBoolean("enabled", node.componentEnabled(op.id))
            SceneComponentData.set(node, op.id, data, syncOnly = false)
        }
    }

    companion object {
        private val directory get() = ScenePrefabs.sandbox.directory.toPath().resolveSibling("scene_variants")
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
            val added = doc.ops.filterIsInstance<PrefabOp.AddNode>().singleOrNull { it.id == child.createdId } ?: return null
            val path = PrefabOpEditor.relativePath(root, child)
            val ops = doc.ops.filter { it.affectsSubtree(path) }.map { it.replacePathPrefix(path, emptyList()) }
            return ScenePrefab.of(added.source, ops)
        }

        fun without(root: SceneObject, child: SceneObject): SceneWorldVariant? =
            publish(PrefabOpEditor.removeNode(authored(root), requireNotNull(child.createdId), PrefabOpEditor.relativePath(root, child)))

        fun spawn(root: SceneObject, prefab: ScenePrefab) {
            require(prefab.ops.all(::allowed)) { "Invalid network prefab" }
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

        fun edit(root: SceneObject, edit: SceneEdit, syncOnly: Boolean, apply: () -> Boolean): Boolean {
            val node = root.resolveEditTarget(edit.target) ?: return false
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
                !SceneTreeData.readPayload(edit.after).ops.all(::allowed)) return false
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

        private fun patch(prefab: ScenePrefab, root: SceneObject, node: SceneObject, edit: SceneEdit.Component): ScenePrefab {
            val path = PrefabOpEditor.relativePath(root, node)
            val address = node.componentAddress(edit.id)?.second
            val previous = prefab.ops.filterIsInstance<PrefabOp.SetComponent>().lastOrNull {
                it.id == edit.id && (it.path == path || address != null && it.component.getString("address") == address)
            }
            val base = if (previous != null && previous.path != path) {
                PrefabOpEditor.resetComponent(prefab, previous.path, edit.id)
            } else prefab
            val before = requireNotNull(edit.before)
            val after = requireNotNull(edit.after)
            val data = previous?.component?.copy() ?: CompoundTag().apply {
                putString("type", before.getString("type"))
                putBoolean("patch", true)
                if (address != null) putString("address", address)
                put("data", CompoundTag())
            }
            val schema = (node.component(edit.id) as Component).schema()
            val fields = data.getCompound("data")
            val old = before.getCompound("data")
            val updated = after.getCompound("data")
            val inherited = if (data.getBoolean("patch")) inheritedComponent(prefab, path, edit) else null
            for (key in updated.allKeys) {
                if (schema[key] == null) continue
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
            if (fields.isEmpty && !data.contains("enabled")) return PrefabOpEditor.resetComponent(base, path, edit.id)
            return PrefabOpEditor.setComponent(base, path, edit.id, data)
        }

        private fun inheritedComponent(prefab: ScenePrefab, path: List<ScenePathSegment>, edit: SceneEdit.Component): CompoundTag? {
            val base = prefab.base?.let(ScenePrefabs::parse) ?: return null
            var node = ScenePrefabs.evaluate(base)?.root ?: return null
            for (segment in path) {
                node = node.children[segment] ?: return null
                node.source?.let { node = ScenePrefabs.evaluate(ScenePrefab.of(it, node.mountedOps)).root }
            }
            return node.components[edit.id]
        }
    }
}
