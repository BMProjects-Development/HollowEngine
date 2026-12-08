package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import androidx.compose.runtime.*
import net.minecraft.client.Minecraft
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AuthoredAnimationClip
import ru.hollowhorizon.hollowengine.client.models.internal.animator.*
import ru.hollowhorizon.hollowengine.client.models.internal.manager.AnimatorAssets
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeFileDrag
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeOverlay
import ru.hollowhorizon.hollowengine.client.ui.ide.SceneAssetDrop
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeAnimationDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdePrefabDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.PrefabOpEditor
import ru.hollowhorizon.hollowengine.client.ui.ide.files.montage.MontageComponentKey
import ru.hollowhorizon.hollowengine.client.ui.ide.files.montage.MontagePick
import ru.hollowhorizon.hollowengine.client.ui.ide.files.montage.MontageTimelineSession
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.VfxDrivenValue
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.VfxPreviewState
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.KeyParts
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.playback.PlaybackPick
import ru.hollowhorizon.hollowengine.client.ui.inspector.FieldLabel
import ru.hollowhorizon.hollowengine.client.ui.inspector.InspectorButton
import ru.hollowhorizon.hollowengine.client.ui.inspector.InspectorDialog
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.animation.AnimationAsset
import ru.hollowhorizon.hollowengine.common.animation.AnimationAssets
import ru.hollowhorizon.hollowengine.common.animation.AnimationFormat
import ru.hollowhorizon.hollowengine.common.animation.AnimationNla
import ru.hollowhorizon.hollowengine.common.files.CompanionMeta
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager
import ru.hollowhorizon.hollowengine.common.files.writeProjectFile
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scene.pose.evaluatePoses
import ru.hollowhorizon.hollowengine.common.scene.pose.poseDriver
import ru.hollowhorizon.hollowengine.common.scene.pose.poseDriverOrNull
import ru.hollowhorizon.hollowengine.common.scene.pose.poseEngineOrNull
import ru.hollowhorizon.hollowengine.common.vfx.VfxBranch
import java.nio.file.Files
import java.nio.file.Path
import java.util.*
import kotlin.io.path.extension

/** One `.anim` clip available in the scene/prefab editor (from `<asset>.hemeta/` or an [AnimatorComponent]). */
internal data class SceneAnimOption(
    val label: String,
    val filePath: String?,
    val animId: String,
    val isCompanion: Boolean,
)

/**
 * Owns the active `.anim` [HollowIdeAnimationDocument] and [MontageTimelineSession] for an open
 * `.prefab` or `.vfx` scene, discovering companion `.anim` files in `<asset>.hemeta/`, creating new
 * animations, driving the preview scene via [ru.hollowhorizon.hollowengine.common.scene.pose.ScenePoseEngine], and bridging [VfxDrivenValue] lookups.
 */
internal class SceneAnimationHost(
    val assetPath: String,
    private val prefabDocument: HollowIdePrefabDocument,
    private val preview: VfxPreviewState,
    private val rootDir: Path = DirectoryManager.HOLLOW_ENGINE,
    private val onProjectFilesChanged: () -> Unit = {},
) {
    var options by mutableStateOf<List<SceneAnimOption>>(emptyList())
        private set

    var activeOption by mutableStateOf<SceneAnimOption?>(null)
        private set

    var document by mutableStateOf<HollowIdeAnimationDocument?>(null)
        private set

    var session by mutableStateOf<MontageTimelineSession?>(null)
        private set

    var playbackPick by mutableStateOf<PlaybackPick?>(null)
    var clipPickId by mutableStateOf<String?>(null)

    val hasActiveTimeline: Boolean get() = session != null

    private val previewAnimator = ModelAnimator().apply { add(PreviewLayer()) }
    private var boundPreviewRoot: SceneObject? = null
    private val evalContext = AnimatorEvaluationContext()
    private var frameCounter = 0L

    private fun detachPreviewAnimator() {
        val previous = boundPreviewRoot ?: return
        boundPreviewRoot = null
        if (!previous.isRemoved && !previous.scene.isClosed) {
            previous.poseDriverOrNull()?.let { driver ->
                driver.pipeline.unregister(previewAnimator)
                driver.reset()
            }
        }
    }

    fun refreshOptions() {
        val discovered = ArrayList<SceneAnimOption>()
        val seenIds = HashSet<String>()

        if (assetPath.isNotBlank()) {
            val metaDir = rootDir.resolve(CompanionMeta.companionFolderPath(assetPath))
            if (Files.isDirectory(metaDir)) {
                val files = Files.list(metaDir).use { stream ->
                    stream.filter { Files.isRegularFile(it) && it.extension.equals("anim", ignoreCase = true) }
                        .sorted(Comparator.comparing { it.fileName.toString().lowercase() }).toList()
                }
                for (file in files) {
                    val fileName = file.fileName.toString()
                    val subPath = CompanionMeta.subfilePath(assetPath, fileName)
                    val animId = SceneAssetDrop.animationReference(subPath) ?: continue
                    if (seenIds.add(animId)) {
                        discovered += SceneAnimOption(
                            label = fileName.removeSuffix(".anim"),
                            filePath = subPath,
                            animId = animId,
                            isCompanion = true,
                        )
                    }
                }
            }
        }

        val rootAnimators = prefabDocument.root.persistedComponents().values.filterIsInstance<AnimatorComponent>()
        for (component in rootAnimators) {
            val referenced =
                component.animator.takeIf(String::isNotBlank)?.let(ResourceLocation::tryParse)?.let(AnimatorAssets::get)
            if (referenced != null) {
                for (layer in referenced.layers) {
                    when (layer) {
                        is ClipAnimationLayerSpec -> addClipOption(layer.animation, seenIds, discovered)
                        is AnimationControllerLayerSpec -> layer.states.filterIsInstance<ClipStateSpec>()
                            .forEach { addClipOption(it.animation, seenIds, discovered) }
                    }
                }
            }
            component.layers.filterIsInstance<ClipAnimationLayerSpec>().forEach { layer ->
                addClipOption(layer.animation, seenIds, discovered)
            }
        }

        options = discovered
        val current = activeOption
        if (current != null) {
            activeOption = discovered.firstOrNull { it.animId == current.animId } ?: current
        }
    }

    fun select(option: SceneAnimOption?) {
        saveIfModified()
        playbackPick = null
        clipPickId = null
        detachPreviewAnimator()
        if (option == null) {
            activeOption = null
            document = null
            session = null
            return
        }

        val bytes = option.filePath?.let(rootDir::resolve)?.takeIf { Files.isRegularFile(it) }?.let(Files::readAllBytes)
            ?: AnimationAssets.of(option.animId, client = true)?.let(AnimationFormat::write)
                ?.toByteArray(Charsets.UTF_8) ?: AnimationFormat.write(AnimationAsset(duration = 5f))
                .toByteArray(Charsets.UTF_8)

        val doc = HollowIdeAnimationDocument(bytes, locked = option.filePath == null, history = prefabDocument.history)
        val nextSession = MontageTimelineSession(doc, selfIdProvider = { option.animId }) { preview.displayRoot(prefabDocument.root) }.apply {
            onPick = { pick ->
                playbackPick = if (pick is MontagePick.Playback) pick.pick else null
                clipPickId = if (pick is MontagePick.Clip) pick.id else null
            }
            playback.condition = { source ->
                evalContext.data = preview.data
                AnimatorExpressionEvaluator.condition(source, evalContext)
            }
            val prevTimeChanged = timeline.onTimeChanged
            timeline.onTimeChanged = {
                prevTimeChanged?.invoke()
                if (!timeline.isPlaying) {
                    preview.requestSeek(timeline.currentTime)
                }
            }
            sync(prefabDocument.revision)
        }
        activeOption = option
        document = doc
        session = nextSession
    }

    fun suggestNewName(): String {
        val taken = options.mapTo(HashSet()) { it.label.lowercase() }
        if ("animation" !in taken) return "animation"
        var index = 2
        while ("animation_$index" in taken) index++
        return "animation_$index"
    }

    fun isValidNewName(rawName: String): Boolean {
        val clean = cleanAnimName(rawName) ?: return false
        return options.none { it.label.equals(clean, ignoreCase = true) }
    }

    fun createNewAnimation(rawName: String): SceneAnimOption? {
        if (assetPath.isBlank() || prefabDocument.readOnly) return null
        val name = cleanAnimName(rawName) ?: return null
        val subPath = CompanionMeta.subfilePath(assetPath, "$name.anim")
        val animId = SceneAssetDrop.animationReference(subPath) ?: return null
        val targetFile = rootDir.resolve(subPath)
        if (Files.exists(targetFile)) return null

        val previewTarget = SceneAssetDrop.assetReference(HollowIdeFileDrag(assetPath)).orEmpty()
        val initial = AnimationAsset(previewTarget = previewTarget, duration = 5f)
        targetFile.parent?.let { Files.createDirectories(it) }
        writeProjectFile(targetFile, AnimationFormat.write(initial).toByteArray(Charsets.UTF_8))
        AnimationAssets.put(animId, initial)

        val existingEntry =
            prefabDocument.root.persistedComponents().entries.firstOrNull { it.value is AnimatorComponent }
        val compId = existingEntry?.key ?: UUID.randomUUID()
        val existingAnimator = existingEntry?.value as? AnimatorComponent
        val animatorPath = existingAnimator?.animator?.takeIf(String::isNotBlank)
            ?.let { resolveLocalProjectPath(it, AnimatorAssets.SUFFIX) } ?: CompanionMeta.subfilePath(
            assetPath, "animator.animator"
        )
        val animatorId = SceneAssetDrop.assetPathReference(animatorPath)
        if (animatorId != null) {
            val animatorFile = rootDir.resolve(animatorPath)
            val baseAnimator = if (Files.isRegularFile(animatorFile)) {
                runCatching { AnimatorNbt.read(Files.readAllBytes(animatorFile)) }.getOrDefault(Animator())
            } else {
                Animator()
            }
            val updatedAnimator = baseAnimator.withLayer(ClipAnimationLayerSpec(id = name, animation = animId))
            animatorFile.parent?.let { Files.createDirectories(it) }
            writeProjectFile(animatorFile, AnimatorNbt.write(updatedAnimator))
            ResourceLocation.tryParse(animatorId)?.let { AnimatorAssets.register(it, updatedAnimator) }
            if (runCatching { Minecraft.getInstance() }.getOrNull() != null) {
                HollowIdeOverlay.reloadOpenFile(animatorPath)
            }

            if (existingAnimator == null || existingAnimator.animator != animatorId) {
                val nextAnimator = (existingAnimator ?: AnimatorComponent()).copy(animator = animatorId)
                val encoded = SceneComponentData.encode(nextAnimator, enabled = true)
                if (encoded != null) {
                    val beforeTag = existingEntry?.let { prefabDocument.root.editComponentData(compId, false) }
                    prefabDocument.edit(SceneEdit.Component(prefabDocument.root.address, compId, beforeTag, encoded))
                }
            }
        }

        onProjectFilesChanged()
        refreshOptions()
        val created = options.firstOrNull { it.animId == animId } ?: SceneAnimOption(
            label = name, filePath = subPath, animId = animId, isCompanion = true
        )
        select(created)
        return created
    }

    fun saveIfModified(): Boolean {
        val doc = document ?: return false
        val option = activeOption ?: return false
        val filePath = option.filePath ?: return false
        if (!doc.isModified) return false

        val targetFile = rootDir.resolve(filePath)
        targetFile.parent?.let { Files.createDirectories(it) }
        writeProjectFile(targetFile, doc.encode())
        doc.markSaved()
        AnimationAssets.put(option.animId, doc.montage)
        return true
    }

    fun syncSelection(selectedAddress: SceneAddress?, selectedComponent: UUID?) {
        val activeSession = session ?: return
        val (path, entries, pickedKey) = resolveSelection(selectedAddress, selectedComponent)
        activeSession.select(path, entries, selectedComponent = pickedKey)
        activeSession.timeline.clearSelection()
    }

    fun keyPicked(selectedAddress: SceneAddress?, selectedComponent: UUID?, parts: KeyParts? = null) {
        val activeSession = session ?: return
        val (path, _, pickedKey) = resolveSelection(selectedAddress, selectedComponent)
        if (parts != null) {
            activeSession.keyPicked(path, pickedKey, parts)
        } else {
            activeSession.keyPicked(path, pickedKey)
        }
    }

    private fun resolveSelection(
        selectedAddress: SceneAddress?,
        selectedComponent: UUID?,
    ): Triple<List<ScenePathSegment>, List<MontageComponentKey>, MontageComponentKey?> {
        val node = selectedAddress?.let(prefabDocument.root.scene::resolve)
        val path = if (node == null || node === prefabDocument.root) emptyList()
        else PrefabOpEditor.relativePath(prefabDocument.root, node)
        val componentIds = node?.persistedComponents()?.keys.orEmpty()
        val entries = componentIds.map { MontageComponentKey(path, it) }
        val activeId = selectedComponent ?: node?.let(VfxBranch::settingsBinding)
        val pickedKey =
            activeId?.takeIf { path.isNotEmpty() || selectedComponent != null }?.let { MontageComponentKey(path, it) }
        return Triple(path, entries, pickedKey)
    }

    fun stepPreview(deltaSeconds: Float) {
        val activeSession = session ?: return
        if (document == null) return
        if (activeSession.timeline.isPlaying && deltaSeconds > 0f) {
            activeSession.timeline.onUpdate(deltaSeconds)
        }
        val displayRoot = preview.displayRoot(prefabDocument.root)
        if (displayRoot.isRemoved || displayRoot.scene.isClosed) return
        if (boundPreviewRoot !== displayRoot) {
            detachPreviewAnimator()
            displayRoot.poseDriver().pipeline.register(
                previewAnimator,
                previewAnimator.asContributor(PosePriorities.EXTRA_LAYERS),
            )
            boundPreviewRoot = displayRoot
        }
        evalContext.data = preview.data
        displayRoot.scene.evaluatePoses(
            frame = ++frameCounter,
            scopeRoot = displayRoot,
            extraTargets = listOf(displayRoot),
        ) { evalContext }
    }

    fun drivenValue(node: SceneObject, componentId: UUID, fieldPath: String): VfxDrivenValue? {
        val activeSession = session ?: return null
        val baseSpec = node.persistedComponent(componentId) ?: node.component(componentId) ?: return null
        val path = PrefabOpEditor.relativePath(prefabDocument.root, node)
        return activeSession.drivenValue(MontageComponentKey(path, componentId), fieldPath, baseSpec)
    }

    fun focusField(node: SceneObject, componentId: UUID, fieldPath: String) {
        val activeSession = session ?: return
        val path = PrefabOpEditor.relativePath(prefabDocument.root, node)
        activeSession.focusField(MontageComponentKey(path, componentId), fieldPath)
    }

    /**
     * When auto-keying in an active `.anim` timeline, keys animatable changes on [node]/[componentId]
     * in `.anim` rather than mutating the prefab's rest spec. Returns null if no changes remain
     * for the prefab, or the remaining non-animatable spec to apply to the prefab.
     */
    fun recordSpecEditIfRecording(node: SceneObject, componentId: UUID, afterSpec: Any): SpecRecordResult {
        val activeSession = session ?: return SpecRecordResult.ApplyToPrefab(afterSpec)
        if (!activeSession.isRecording) return SpecRecordResult.ApplyToPrefab(afterSpec)
        val beforeSpec = node.persistedComponent(componentId) ?: node.component(componentId)
        ?: return SpecRecordResult.ApplyToPrefab(afterSpec)
        val changed = ComponentFields.changed(beforeSpec, afterSpec)
        if (changed.isEmpty()) return SpecRecordResult.HandledByAnimation
        val animatable = ComponentFields.animatable(beforeSpec).mapTo(HashSet()) { it.name }
        val (animChanges, staticChanges) = changed.partition { it in animatable }
        if (animChanges.isEmpty()) return SpecRecordResult.ApplyToPrefab(afterSpec)

        val path = PrefabOpEditor.relativePath(prefabDocument.root, node)
        val key = MontageComponentKey(path, componentId)
        val keyed = activeSession.keyedSpec(key, beforeSpec)
        animChanges.forEach { field ->
            val now = ComponentFields.read(afterSpec, field) ?: return@forEach
            val was = ComponentFields.read(keyed, field) ?: return@forEach
            activeSession.keyField(key, field, now, was)
        }
        if (staticChanges.isEmpty()) return SpecRecordResult.HandledByAnimation
        val partial =
            ComponentFields.copy(afterSpec, beforeSpec, staticChanges) ?: return SpecRecordResult.ApplyToPrefab(
                afterSpec
            )
        return SpecRecordResult.ApplyToPrefab(partial)
    }

    fun close() {
        saveIfModified()
        detachPreviewAnimator()
    }

    private fun addClipOption(
        animId: String,
        seenIds: MutableSet<String>,
        discovered: MutableList<SceneAnimOption>,
    ) {
        if (animId.isBlank() || !seenIds.add(animId)) return
        if ('#' in animId && CompanionMeta.expandHashReference(animId, ".anim", ".montage") == null) return
        discovered += SceneAnimOption(
            label = animId.substringAfter('#').substringAfterLast('/').removeSuffix(".anim").removeSuffix(".montage"),
            filePath = resolveLocalProjectPath(animId, ".anim", ".montage"),
            animId = animId,
            isCompanion = false,
        )
    }

    private fun cleanAnimName(raw: String): String? {
        val trimmed = raw.trim().removeSuffix(".anim").removeSuffix(".montage").trim()
        if (trimmed.isEmpty()) return null
        if ('/' in trimmed || '\\' in trimmed || ".." in trimmed || ':' in trimmed) return null
        return trimmed
    }

    private fun resolveLocalProjectPath(assetId: String, vararg extensions: String): String? {
        val expanded = CompanionMeta.expandHashReference(assetId, *extensions) ?: assetId
        val loc = ResourceLocation.tryParse(expanded) ?: return null
        val pathWithExt = if (extensions.any { loc.path.endsWith(it, ignoreCase = true) }) {
            loc.path
        } else {
            loc.path + extensions.firstOrNull().orEmpty()
        }
        if (loc.path.startsWith(ScenePrefabs.PREFIX) && Files.isRegularFile(rootDir.resolve(pathWithExt))) {
            return pathWithExt
        }
        val underAssets = "assets/${loc.namespace}/$pathWithExt"
        if (Files.isRegularFile(rootDir.resolve(underAssets))) return underAssets
        return null
    }

    private inner class PreviewLayer : AnimationLayer {
        override val id: String = "scene-anim-preview"
        override val priority: Int = 200
        override val blendMode: LayerBlendMode = LayerBlendMode.Override

        override fun sample(target: PoseTarget, context: AnimatorEvaluationContext): LayerPose {
            val activeSession = session ?: return LayerPose(AnimationPose())
            val doc = document ?: return LayerPose(AnimationPose())
            val root = target.root
            if (root != null && !root.isRemoved && !root.scene.isClosed) {
                root.scene.poseEngineOrNull?.activeModels?.forEach { subModel ->
                    if (subModel.isMounted && subModel.root !== root && subModel.root.isInBranch(root)) {
                        val subDriver = subModel.root.poseDriverOrNull()
                        if (subDriver == null || subDriver.pipeline.isEmpty) {
                            subModel.prepareInstance()?.resetPose()
                            subModel.onPosed()
                        }
                    }
                }
            }
            val animation = activeSession.withHeldMontage(doc.montage)
            val time = activeSession.timeline.currentTime.coerceIn(0f, animation.duration)
            AnimationNla.collectMoments(animation, time, 1f, target, context.isClientSide, context.animations)
            return LayerPose(
                AuthoredAnimationClip("preview", animation).samplePose(target, time, target.poseNodesByIndex.keys),
            )
        }
    }

    sealed interface SpecRecordResult {
        data object HandledByAnimation : SpecRecordResult
        data class ApplyToPrefab(val spec: Any) : SpecRecordResult
    }
}

/** Modal dialog prompting for the name of a new companion `<prefab>.hemeta/<name>.anim` animation. */
@Composable
internal fun NewSceneAnimationDialog(state: SceneEditorState, onClose: () -> Unit) {
    var name by remember(state) { mutableStateOf(state.animations.suggestNewName()) }
    val valid = state.animations.isValidNewName(name)

    InspectorDialog("scene-new-anim-dialog", "hollowengine.gui.prefab_editor.new_animation_title".lang, 320f, onClose) {
        Column(modifier = Modifier.size(100.percent, UiLength.Fit).gap(6.px)) {
            FieldLabel("hollowengine.gui.prefab_editor.new_animation_name".lang, null)
            TextField(
                value = name,
                id = "scene-new-anim-name",
                fontSize = 9f,
                tags = listOf("insp-input", "insp-inline-input"),
                modifier = Modifier.size(100.percent, 22.px),
                onChange = { name = it },
            )
            Row(modifier = Modifier.size(100.percent, UiLength.Fit).gap(4.px)) {
                Box(modifier = Modifier.grow(1f))
                InspectorButton("hollowengine.gui.prefab_editor.cancel".lang) { onClose() }
                InspectorButton("hollowengine.gui.prefab_editor.create".lang, tags = listOf("primary")) {
                    if (!valid) return@InspectorButton
                    if (state.animations.createNewAnimation(name) != null) onClose()
                }
            }
        }
    }
}
