package ru.hollowhorizon.hollowengine.client.ui.inspector

import net.minecraft.client.Minecraft
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.models.internal.manager.AnimatorAssets
import ru.hollowhorizon.hollowengine.client.models.internal.manager.HollowModelManager
import ru.hollowhorizon.hollowengine.client.sounds.SoundDecoders
import ru.hollowhorizon.hollowengine.client.ui.ide.files.bytes
import ru.hollowhorizon.hollowengine.client.vfx.VfxAssets
import ru.hollowhorizon.hollowengine.common.animation.AnimationAsset
import ru.hollowhorizon.hollowengine.common.animation.AnimationAssets
import ru.hollowhorizon.hollowengine.common.animation.AnimationFormat
import ru.hollowhorizon.hollowengine.common.colliders.ServerColliderAssets
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.files.CompanionMeta
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager.fromReadablePath
import ru.hollowhorizon.hollowengine.common.models.Animator
import ru.hollowhorizon.hollowengine.common.models.AnimatorNbt
import ru.hollowhorizon.hollowengine.common.models.ModelPrefabImporter
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefab
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefabs
import ru.hollowhorizon.hollowengine.common.sounds.SoundSource
import ru.hollowhorizon.hollowengine.common.vfx.VfxFormat

/**
 * Registers all built-in engine asset types in [EditorAssetRegistry].
 */
internal fun registerBuiltinEditorAssetTypes() {
    EditorAssetRegistry.register(ModelAssetType)
    EditorAssetRegistry.register(SimpleEditorAssetType("material", listOf("material"),
        resourceRoots = listOf("materials"), supportsVirtualResourceOpen = true))
    EditorAssetRegistry.register(SimpleEditorAssetType("shadergraph", listOf("shadergraph"),
        resourceRoots = listOf("shaders"), supportsVirtualResourceOpen = true))
    EditorAssetRegistry.register(PrefabAssetType)
    EditorAssetRegistry.register(VfxAssetType)
    EditorAssetRegistry.register(AnimationAssetType)
    EditorAssetRegistry.register(AnimatorAssetType)
    EditorAssetRegistry.register(SimpleEditorAssetType("texture", listOf("png"), resourceRoots = listOf("textures")))
    EditorAssetRegistry.register(SoundAssetType)
    EditorAssetRegistry.register(
        SimpleEditorAssetType("video", Decal.VideoExtensions, resourceRoots = listOf("videos"), supportsVirtualResourceOpen = true),
    )
}

private object ModelAssetType : EditorAssetType {
    override val id: String = "model"
    override val extensions: List<String>
        get() = (HollowModelManager.allSupportedFormats + ModelPrefabImporter.MODEL_EXTENSIONS)
            .map(::normalizeAssetExtension)
            .distinct()
    override val supportsCompanionDir: Boolean = true
    override val supportsVirtualResourceOpen: Boolean = true

    override fun listCandidates(): Collection<String> = HollowModelManager.allModels.map(ResourceLocation::toString)
}

private object SoundAssetType : EditorAssetType {
    override val id: String = "sound"
    override val extensions: List<String>
        get() = (SoundSource.fileExtensions + SoundDecoders.extensions)
            .map(::normalizeAssetExtension)
            .filter(String::isNotEmpty)
            .distinct()
    override val resourceRoots: List<String> = listOf("sounds")
    override val supportsVirtualResourceOpen: Boolean = true
}

private object PrefabAssetType : EditorAssetType {
    override val id: String = "prefab"
    override val extensions: List<String> = listOf(normalizeAssetExtension(ScenePrefab.EXTENSION))
    override val supportsCompanionDir: Boolean = true
    override val defaultFileName: String = "prefab"
    override val creationLocation: AssetCreationLocation = AssetCreationLocation.ProjectFolder(ScenePrefabs.PREFIX)

    override fun listCandidates(): Collection<String> = ScenePrefabs.list().map(ResourceLocation::toString)

    override fun createBytes(context: AssetCreateContext): ByteArray = ScenePrefab.empty().bytes()
}

private object VfxAssetType : EditorAssetType {
    override val id: String = "vfx"
    override val extensions: List<String> = listOf(normalizeAssetExtension(VfxFormat.EXTENSION))
    override val supportsCompanionDir: Boolean = true
    override val defaultFileName: String = "effect"
    override val creationLocation: AssetCreationLocation = AssetCreationLocation.SandboxAssets("vfx")

    override fun listCandidates(): Collection<String> = VfxAssets.ids.map(ResourceLocation::toString)

    override fun createBytes(context: AssetCreateContext): ByteArray = ScenePrefab.empty().bytes()

    override fun onLocalSaved(projectPath: String, reference: String?) {
        val id = reference?.takeIf { projectPath.startsWith("assets/") }?.let(ResourceLocation::tryParse) ?: return
        val client = runCatching { Minecraft.getInstance() }.getOrNull() ?: return
        client.execute { ScenePrefabs.reloadEffect(id, LogicalSide.CLIENT, client.resourceManager) }
        client.singleplayerServer?.let { server ->
            server.execute { ScenePrefabs.reloadEffect(id, LogicalSide.SERVER, server.resourceManager) }
        }
    }
}

private object AnimationAssetType : EditorAssetType {
    override val id: String = "anim"
    override val extensions: List<String> = listOf(
        normalizeAssetExtension(AnimationAssets.SUFFIX),
    )
    override val preferCompanionOfOwner: Boolean = true
    override val supportsVirtualResourceOpen: Boolean = true
    override val defaultFileName: String = "animation"
    override val creationLocation: AssetCreationLocation = AssetCreationLocation.SandboxAssets("animations")

    override fun createBytes(context: AssetCreateContext): ByteArray =
        AnimationFormat.write(AnimationAsset(previewTarget = context.ownerReference.orEmpty(), duration = 5f))

    override fun onCreated(context: AssetCreateContext, bytes: ByteArray) {
        runCatching { AnimationFormat.read(bytes) }.onSuccess { asset ->
            AnimationAssets.put(context.reference, asset)
        }
    }

    override fun toReference(projectPath: String): String? {
        val raw = when {
            projectPath.startsWith("assets/") -> {
                val withoutAssets = projectPath.removePrefix("assets/")
                val namespace = withoutAssets.substringBefore('/', "")
                val path = withoutAssets.substringAfter('/', "")
                if (namespace.isNotEmpty() && path.isNotEmpty()) "$namespace:$path" else null
            }

            projectPath.startsWith(ScenePrefabs.PREFIX) || CompanionMeta.isInsideCompanionFolder(projectPath) ->
                ResourceLocation.tryBuild(ScenePrefabs.sandboxNamespace, projectPath)?.toString()
            else -> null
        } ?: return null
        return CompanionMeta.toHashReference(raw)
    }

    override fun toLocalPaths(location: ResourceLocation): List<String> = buildList {
        val base = location.path.removeSuffix(".anim")
        if (location.path.startsWith(ScenePrefabs.PREFIX) ||
            location.namespace == ScenePrefabs.sandboxNamespace && CompanionMeta.isInsideCompanionFolder(location.path)) {
            add("$base.anim")
        }
        add("assets/${location.namespace}/$base.anim")
    }

    override fun onLocalSaved(projectPath: String, reference: String?) {
        if (reference == null) return
        runCatching { AnimationFormat.read(projectPath.fromReadablePath().readBytes()) }.onSuccess { asset ->
            AnimationAssets.put(reference, asset)
        }
    }

    override fun onLocalRemoved(projectPath: String, reference: String?) {
        reference?.let(AnimationAssets::invalidate)
    }
}

private object AnimatorAssetType : EditorAssetType {
    override val id: String = "animator"
    override val extensions: List<String> = listOf("animator")
    override val preferCompanionOfOwner: Boolean = true
    override val supportsVirtualResourceOpen: Boolean = true
    override val implicitSuffix: String = AnimatorAssets.SUFFIX
    override val resourceRoots: List<String> = AnimatorAssets.ROOTS
    override val scanLocalProject: Boolean = true
    override val defaultFileName: String = "animator"
    override val creationLocation: AssetCreationLocation = AssetCreationLocation.SandboxAssets("animations")

    override fun listCandidates(): Collection<String> = AnimatorAssets.ids()

    override fun createBytes(context: AssetCreateContext): ByteArray = AnimatorNbt.write(Animator())

    override fun onCreated(context: AssetCreateContext, bytes: ByteArray) {
        ResourceLocation.tryParse(context.reference)?.let { AnimatorAssets.register(it, Animator()) }
    }

    override fun onLocalSaved(projectPath: String, reference: String?) {
        val animatorId = reference?.let(ResourceLocation::tryParse) ?: return
        runCatching { AnimatorNbt.read(projectPath.fromReadablePath().readBytes()) }.onSuccess { animator ->
            AnimatorAssets.register(animatorId, animator)
            ServerColliderAssets.invalidateAnimator(animatorId.toString())
        }
    }

    override fun resolveVirtual(location: ResourceLocation): VirtualAssetContent? =
        AnimatorAssets.get(location)?.let { animator ->
            VirtualAssetContent(
                virtualPath = "resource://animator/${location.namespace}/${location.path}",
                fileTypeId = "animator",
                bytes = AnimatorNbt.write(animator),
            )
        }
}
