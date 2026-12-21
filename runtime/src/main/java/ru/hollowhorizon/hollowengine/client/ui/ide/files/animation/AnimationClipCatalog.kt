package ru.hollowhorizon.hollowengine.client.ui.ide.files.animation

import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.models.internal.Model
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AnimationClip
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AnimationClipConverter
import ru.hollowhorizon.hollowengine.client.models.internal.manager.HollowModelManager
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeOverlay
import ru.hollowhorizon.hollowengine.client.ui.ide.WorldObjectParts
import ru.hollowhorizon.hollowengine.client.ui.inspector.EditorAssetRegistry
import ru.hollowhorizon.hollowengine.common.animation.AnimationAssets
import ru.hollowhorizon.hollowengine.common.animation.AnimationClipPlacement
import ru.hollowhorizon.hollowengine.common.animation.AnimationFormat
import ru.hollowhorizon.hollowengine.common.animation.ModelAnimations
import ru.hollowhorizon.hollowengine.common.files.CompanionMeta
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.hasMountedModel
import ru.hollowhorizon.hollowengine.common.scene.pose.poseEngineOrNull
import ru.hollowhorizon.hollowengine.common.utils.Color

internal val OverrideClipColor = Color("3B82F6")
internal val AdditiveClipColor = Color("9B51E0")

private val ClipPalette = listOf(
    Color("E04F54"), Color("3B82F6"), Color("26B85C"),
    Color("9B51E0"), Color("D9821E"),
)

internal data class ClipTargetOption(
    val path: List<String>,
    val label: String,
)

internal object AnimationClipCatalog {
    /**
     * Safely collects animatable bone and node names under [root] without assuming [root] has a [modelSource].
     */
    fun collectAnimatableNodeNames(root: SceneObject?): List<String> {
        if (root == null || root.isRemoved || root.scene.isClosed) return emptyList()
        val result = LinkedHashSet<String>()
        fun walk(node: SceneObject) {
            if (node.isRemoved || node.isSynthetic) return
            val name = when {
                node.modelSource != null -> node.poseName
                node !== root -> node.name
                else -> ""
            }
            if (name.isNotBlank()) result += name
            for (child in node.children) walk(child)
        }
        walk(root)
        return result.toList()
    }

    /** Lists the root and descendant objects (including models attached under bones) that an NLA clip can target. */
    fun collectTargetOptions(root: SceneObject?): List<ClipTargetOption> {
        val options = ArrayList<ClipTargetOption>()
        options += ClipTargetOption(emptyList(), animationText("target_root"))
        if (root == null || root.isRemoved || root.scene.isClosed) return options
        fun walk(node: SceneObject, path: List<String>, trail: List<String>) {
            for (child in node.children) {
                if (child.isRemoved) continue
                val childPath = path + child.name
                val childLabel = WorldObjectParts.nodeLabel(child)
                val nextTrail = trail + childLabel
                if (child.modelSource == null) {
                    options += ClipTargetOption(childPath, nextTrail.joinToString(" / "))
                }
                walk(child, childPath, nextTrail)
            }
        }
        walk(root, emptyList(), emptyList())
        return options
    }

    /**
     * Discovers every non-bone descendant object under [root] that owns a mounted model,
     * a model source, or an [AnimatorComponent], so each nested actor gets its own clip lane.
     */
    fun collectAnimatableActorPaths(root: SceneObject?): List<List<String>> {
        if (root == null || root.isRemoved || root.scene.isClosed) return emptyList()
        val engine = root.scene.poseEngineOrNull
        val result = ArrayList<List<String>>()
        fun walk(node: SceneObject, path: List<String>) {
            for (child in node.children) {
                if (child.isRemoved) continue
                val childPath = path + child.name
                if (child.modelSource == null) {
                    val hasModel =
                        child.hasMountedModel || engine?.modelOf(child) != null || child.sceneSource?.location?.let(
                            ModelPrefabImporter::isModelPath,
                        ) == true || child.components.values.any { it is AnimatorComponent }
                    if (hasModel) result += childPath
                }
                walk(child, childPath)
            }
        }
        walk(root, emptyList())
        return result
    }

    fun pathDisplayLabel(path: List<String>): String =
        if (path.isEmpty()) animationText("target_root") else path.joinToString(" / ")

    private fun loadModel(location: ResourceLocation): Model? =
        runCatching { HollowModelManager.getOrCreate(location).value }.getOrNull()

    /** Nested actors only inherit clips from their own model. */
    private inline fun visitModels(root: SceneObject?, previewTarget: String, visit: (String, Model) -> Unit) {
        val live = root?.takeUnless { it.isRemoved || it.scene.isClosed }
        val source = ModelAnimations.owner(live)
        if (live != null) {
            live.scene.poseEngineOrNull?.modelOf(live)?.prepareInstance()?.model?.let {
                visit(source?.takeIf(String::isNotBlank) ?: live.name, it)
            }
            source?.takeIf(ModelPrefabImporter::isModelPath)?.let(ResourceLocation::tryParse)?.let { location ->
                loadModel(location)?.let { visit(location.toString(), it) }
            }
        }
        if (live?.parent == null && previewTarget.isNotBlank() && previewTarget != source) {
            ResourceLocation.tryParse(previewTarget)?.let { location ->
                loadModel(location)?.let { visit(location.toString(), it) }
            }
        }
    }

    fun embeddedModelClips(root: SceneObject?, previewTarget: String): Map<String, Float> {
        val clips = linkedMapOf<String, Float>()
        visitModels(root, previewTarget) { id, model ->
            ModelAnimations.catalog(id, model.animationsByName).forEach { clips.putIfAbsent(it.name, it.duration) }
        }
        return clips
    }

    fun candidates(root: SceneObject?, previewTarget: String, excludeId: String? = null): List<String> {
        val exclude = excludeId?.let(CompanionMeta::toHashReference)
        val local = linkedSetOf<String>()
        val paths = hashSetOf<String>()
        visitModels(root, previewTarget) { id, model ->
            for (name in ModelAnimations.names(id, model.animationsByName.keys, client = true)) {
                val path = ModelAnimations.companion(id, name)
                if (path != null) paths.add(path)
                if (path == null || !path.equals(exclude, ignoreCase = true)) local.add(name)
            }
        }
        return (local + listAvailableAnimAssets().filterNot { it in paths || it.equals(exclude, ignoreCase = true) }).toList()
    }

    private fun effectiveId(id: String, root: SceneObject?, previewTarget: String): String {
        val model = ModelAnimations.owner(root) ?: previewTarget.takeIf { root?.parent == null && it.isNotBlank() }
        val reference = ModelAnimations.reference(id, model) ?: return id
        return if (AnimationAssets.of(reference, true) != null) reference else id
    }

    fun sourceDurationOf(clipRef: String, root: SceneObject?, previewTarget: String): Float? {
        val trimmed = effectiveId(clipRef.trim(), root, previewTarget)
        if (trimmed.isEmpty()) return null
        val embedded = resolveEmbeddedModelClip(trimmed, root, previewTarget)
        return embedded?.clip?.duration?.takeIf { it > 0f }
            ?: resolveAnimAsset(trimmed)?.duration?.takeIf { it > 0f }
    }

    fun clipLabel(clipRef: String): String {
        val trimmed = clipRef.trim()
        if (trimmed.isEmpty()) return animationText("unnamed_clip")
        return trimmed.substringAfter('#').substringAfterLast('/').removeSuffix(AnimationAssets.SUFFIX)
    }

    fun clipBadge(placement: AnimationClipPlacement): String? {
        val parts = ArrayList<String>(3)
        if (placement.blendMode == LayerBlendMode.Additive) parts += "+"
        if (!placement.mask.includeScene || placement.mask.includes.isNotEmpty() || placement.mask.excludes.isNotEmpty()) parts += "M"
        if (placement.weightCurve.isNotEmpty()) parts += "~"
        return parts.takeIf { it.isNotEmpty() }?.joinToString("")
    }

    fun clipColor(placement: AnimationClipPlacement): Color {
        if (placement.blendMode == LayerBlendMode.Additive) return AdditiveClipColor
        val label = clipLabel(placement.clip).lowercase()
        if (placement.clip.isBlank()) return OverrideClipColor
        val index = Math.floorMod(label.hashCode(), ClipPalette.size)
        return ClipPalette[index]
    }

    fun clipExists(clipRef: String, root: SceneObject?, previewTarget: String): Boolean {
        val trimmed = effectiveId(clipRef.trim(), root, previewTarget)
        if (trimmed.isEmpty()) return true
        if (resolveEmbeddedModelClip(trimmed, root, previewTarget) != null) return true
        if (resolveAnimAsset(trimmed) != null) return true
        return EditorAssetRegistry.resolveIdePath(trimmed, previewTarget, AnimationAssets.SUFFIX) != null
    }

    fun canOpenInIde(clipRef: String, previewTarget: String, root: SceneObject? = null): Boolean {
        val trimmed = effectiveId(clipRef.trim(), root, previewTarget)
        if (trimmed.isEmpty()) return false
        if (EditorAssetRegistry.resolveIdePath(trimmed, previewTarget, AnimationAssets.SUFFIX) != null) return true
        if (AnimationAssets.locationOf(trimmed) != null) return true
        return resolveEmbeddedModelClip(trimmed, root, previewTarget) != null
    }

    /** Opens [clipRef] in a neighbor IDE tab (project `.anim`, companion `#`, pack resource, or read-only embedded model clip). */
    fun openInIde(clipRef: String, previewTarget: String, root: SceneObject? = null): Boolean {
        val trimmed = effectiveId(clipRef.trim(), root, previewTarget)
        if (trimmed.isEmpty()) return false
        EditorAssetRegistry.resolveIdePath(trimmed, previewTarget, AnimationAssets.SUFFIX)?.let { projectPath ->
            if (HollowIdeOverlay.openPath(projectPath)) return true
        }
        AnimationAssets.locationOf(trimmed)?.let { location ->
            if (HollowIdeOverlay.openResourceAsset(location)) return true
            AnimationAssets.of(trimmed, client = true)?.let { asset ->
                val bytes = AnimationFormat.write(asset)
                val virtualPath = "resource://client/assets/${location.namespace}/${location.path}"
                if (HollowIdeOverlay.openVirtualAsset(virtualPath, "anim", bytes)) return true
            }
        }
        resolveEmbeddedModelClip(trimmed, root, previewTarget)?.let { (modelId, model, clip) ->
            val asset = AnimationClipConverter.toAnimationAsset(clip, model = model, previewTarget = modelId)
            val bytes = AnimationFormat.write(asset)
            val virtualPath = "resource://client/$modelId#${clip.name}.anim"
            return HollowIdeOverlay.openVirtualAsset(virtualPath, "anim", bytes)
        }
        return false
    }

    private data class EmbeddedClip(val modelId: String, val model: Model, val clip: AnimationClip)

    private fun resolveEmbeddedModelClip(
        clipRef: String,
        root: SceneObject?,
        previewTarget: String,
    ): EmbeddedClip? {
        visitModels(root, previewTarget) { id, model ->
            model.animationsByName[clipRef]?.let { return EmbeddedClip(id, model, it) }
        }
        val hash = clipRef.indexOf('#')
        if (hash <= 0 || CompanionMeta.expandHashReference(clipRef, AnimationAssets.SUFFIX) != null) return null
        val location = ResourceLocation.tryParse(clipRef.substring(0, hash)) ?: return null
        val model = loadModel(location) ?: return null
        val name = clipRef.substring(hash + 1).removeSuffix(AnimationAssets.SUFFIX)
        val clip = model.animationsByName[name] ?: return null
        return EmbeddedClip(location.toString(), model, clip)
    }
}
