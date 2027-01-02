package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import androidx.compose.runtime.*
import net.minecraft.client.Minecraft
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.scene.SceneAnimationPlayback
import ru.hollowhorizon.hollowengine.client.models.internal.animator.*
import ru.hollowhorizon.hollowengine.client.models.internal.manager.AnimatorAssets
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeFileDrag
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeOverlay
import ru.hollowhorizon.hollowengine.client.ui.ide.SceneAssetDrop
import ru.hollowhorizon.hollowengine.client.ui.ide.files.EmbeddedSceneDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.EditableAnimation
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeAnimationDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdePrefabDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animation.AnimationComponentKey
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animation.AnimationPick
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animation.AnimationTimelineSession
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.VfxDrivenValue
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.VfxPreviewState
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.KeyParts
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.playback.PlaybackPick
import ru.hollowhorizon.hollowengine.client.ui.inspector.EditorAssetRegistry
import ru.hollowhorizon.hollowengine.client.ui.inspector.FieldLabel
import ru.hollowhorizon.hollowengine.client.ui.inspector.InspectorButton
import ru.hollowhorizon.hollowengine.client.ui.inspector.InspectorDialog
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.animation.AnimationAsset
import ru.hollowhorizon.hollowengine.common.animation.AnimationBlend
import ru.hollowhorizon.hollowengine.common.utils.math.Easing.Easing as Curve
import ru.hollowhorizon.hollowengine.common.animation.AnimationAssets
import ru.hollowhorizon.hollowengine.common.animation.AnimationFormat
import ru.hollowhorizon.hollowengine.common.files.CompanionMeta
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager
import ru.hollowhorizon.hollowengine.common.files.writeProjectFile
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.vfx.VfxBranch
import ru.hollowhorizon.hollowengine.common.ui.scene.*
import java.nio.file.Files
import java.nio.file.Path
import java.util.*
import kotlin.io.path.extension
import ru.hollowhorizon.hollowengine.generated.Lang

/** One `.anim` clip available in the scene/prefab editor (from `<asset>.hemeta/` or an [AnimatorComponent]). */
internal data class SceneAnimOption(
    val label: String,
    val filePath: String?,
    val animId: String,
    val isCompanion: Boolean,
    val embedded: Boolean = false,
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

    var document by mutableStateOf<EditableAnimation?>(null)
        private set

    var session by mutableStateOf<AnimationTimelineSession?>(null)
        private set

    var playbackPick by mutableStateOf<PlaybackPick?>(null)
    var audioPickId by mutableStateOf<String?>(null)
    var clipPickId by mutableStateOf<String?>(null)

    val hasActiveTimeline: Boolean get() = session != null

    private val playback = SceneAnimationPlayback()
    val participants = SceneParticipants()
    private var transition: AnimationBlend? = null
    private var transitionSeek = 0

    private fun transitionTo(blend: AnimationBlend?) {
        transition = blend
        playback.beginTransition(blend)
        for (actor in participants.actors.values) actor.player.beginTransition(blend)
    }

    init {
        preview.configurePreview = { scene ->
            scene.setExtension(SceneTimelinePreview::class, object : SceneTimelinePreview {
                override fun jumpTo(marker: String, blend: Float, easing: Curve): Boolean {
                    val time = document?.animation?.events?.firstOrNull { it.name == marker }?.time ?: return false
                    return seek(time, blend, easing)
                }

                override fun seek(seconds: Float, blend: Float, easing: Curve): Boolean {
                    val timeline = session?.timeline ?: return false
                    if (scene.isClosed || seconds !in 0f..timeline.workAreaEnd) return false
                    val clock = AnimationBlend(blend, easing).takeUnless { it.finished }
                    transitionTo(clock)
                    timeline.applyCurrentTime(seconds)
                    transitionSeek = timeline.seekGeneration
                    return true
                }
            })
        }
        preview.onSourceChanged = {
            transitionTo(null)
            playback.invalidate()
            participants.invalidate()
        }
    }

    var embedded by mutableStateOf<EmbeddedSceneDocument<*>?>(null)
        private set
    val hasPrimary get() = embedded != null

    fun bindPrimary(document: EmbeddedSceneDocument<*>) {
        embedded = document
        preview.viewport.hasPreviewFloor = false
    }

    fun refreshOptions() {
        val discovered = ArrayList<SceneAnimOption>()
        val seenIds = HashSet<String>()
        embedded?.let {
            discovered += SceneAnimOption(it.title, assetPath, assetPath, isCompanion = false, embedded = true)
        }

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

        val rootAnimators = prefabDocument.root.components.values.filterIsInstance<ComponentConfig>().filter { it.isType<AnimatorComponent>() }
        for (component in rootAnimators) {
            val referenced =
                (component["animator"] as? String)?.takeIf(String::isNotBlank)?.let(ResourceLocation::tryParse)?.let(AnimatorAssets::get)
            if (referenced != null) {
                for (layer in referenced.layers) {
                    when (layer) {
                        is ClipAnimationLayerSpec -> addClipOption(layer.animation, seenIds, discovered)
                        is AnimationControllerLayerSpec -> layer.states.filterIsInstance<ClipStateSpec>()
                            .forEach { addClipOption(it.animation, seenIds, discovered) }
                    }
                }
            }
            (component["layers"] as? List<*>).orEmpty().filterIsInstance<ClipAnimationLayerSpec>().forEach { layer ->
                addClipOption(layer.animation, seenIds, discovered)
            }
        }

        options = discovered
        val current = activeOption
        if (current != null) {
            activeOption = discovered.firstOrNull { it.animId == current.animId } ?: current
        }
    }

    fun linkedAnimations(): Map<String, AnimationAsset> = buildMap {
        refreshOptions()
        for (option in options) {
            val current = if (option == activeOption) document?.animation else null
            val asset = current ?: option.filePath?.let(rootDir::resolve)?.takeIf(Files::isRegularFile)
                ?.let { AnimationFormat.read(Files.readAllBytes(it)) } ?: AnimationAssets.of(option.animId, client = true)
            put(option.label, requireNotNull(asset) { "Cannot inspect animation '${option.label}'" })
        }
    }

    fun select(option: SceneAnimOption?) {
        transition = null
        participants.close()
        saveIfModified()
        playbackPick = null
        audioPickId = null
        clipPickId = null
        playback.close()
        if (option == null) {
            activeOption = null
            document = null
            session = null
            return
        }

        val doc = if (option.embedded) checkNotNull(embedded).timeline else {
            val bytes = option.filePath?.let(rootDir::resolve)?.takeIf { Files.isRegularFile(it) }?.let(Files::readAllBytes)
                ?: AnimationAssets.of(option.animId, client = true)?.let(AnimationFormat::write)
                ?: AnimationFormat.write(AnimationAsset(duration = 5f))
            HollowIdeAnimationDocument(bytes, locked = option.filePath == null, history = prefabDocument.history, sourceId = option.animId)
        }
        val nextSession = AnimationTimelineSession(
            doc, selfIdProvider = { option.animId },
            previewView = if (option.embedded) null else preview.viewport::viewMatrix,
        ) { preview.previewRoot }.apply {
            onPick = { pick ->
                playbackPick = if (pick is AnimationPick.Playback) pick.pick else null
                audioPickId = (pick as? AnimationPick.Audio)?.id
                clipPickId = if (pick is AnimationPick.Clip) pick.id else null
            }
            sync(prefabDocument.configurationRevision)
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
        writeProjectFile(targetFile, AnimationFormat.write(initial))
        AnimationAssets.put(animId, initial)

        refreshOptions()
        val created = options.firstOrNull { it.animId == animId } ?: SceneAnimOption(
            label = name, filePath = subPath, animId = animId, isCompanion = true
        )
        if (options.singleOrNull() == created) initializeAnimator(created)
        onProjectFilesChanged()
        select(created)
        return created
    }

    private fun initializeAnimator(first: SceneAnimOption) {
        if (prefabDocument.prefab.ownerType == PrefabOwner.SCENE) return
        val root = prefabDocument.root
        val entries = root.components.entries.filter { it.value.hasComponentType<AnimatorComponent>() }
        if (entries.size > 1) return
        val entry = entries.singleOrNull()
        val existing = entry?.value as? ComponentConfig
        if (!(existing?.get("layers") as? List<*>).isNullOrEmpty()) return
        val linked = (existing?.get("animator") as? String)?.takeIf(String::isNotBlank)
        val path = if (linked == null) CompanionMeta.subfilePath(assetPath, "animator.animator")
            else EditorAssetRegistry.resolveLocalProjectFile(linked, rootDir) ?: return
        val id = SceneAssetDrop.assetPathReference(path) ?: return
        val file = rootDir.resolve(path)
        val base = if (Files.exists(file)) {
            runCatching { AnimatorNbt.read(Files.readAllBytes(file)) }.getOrNull() ?: return
        } else Animator()
        if (base.layers.isNotEmpty()) return

        val animator = base.withLayer(ClipAnimationLayerSpec(id = first.label, animation = first.animId))
        writeProjectFile(file, AnimatorNbt.write(animator))
        ResourceLocation.tryParse(id)?.let { AnimatorAssets.put(it, animator) }
        if (runCatching { Minecraft.getInstance() }.getOrNull() != null) HollowIdeOverlay.reloadOpenFile(path)

        if (linked == null) {
            val component = (existing ?: ComponentConfig.of<AnimatorComponent>()).with(AnimatorComponent::animator, id)
            val encoded = SceneComponentData.encode(component, enabled = entry == null || root.componentEnabled(entry.key)) ?: return
            val before = entry?.let { root.editComponentData(it.key, false) }
            prefabDocument.edit(SceneEdit.Component(root.address, entry?.key ?: UUID.randomUUID(), before, encoded))
        }
    }

    fun saveIfModified(): Boolean {
        val doc = document ?: return false
        val option = activeOption ?: return false
        if (option.embedded) return false
        val filePath = option.filePath ?: return false
        if (!doc.isModified) return false

        val targetFile = rootDir.resolve(filePath)
        targetFile.parent?.let { Files.createDirectories(it) }
        writeProjectFile(targetFile, AnimationFormat.write(doc.animation))
        doc.markSaved()
        AnimationAssets.put(option.animId, doc.animation)
        return true
    }

    val canMoveScene: Boolean get() = session != null && document?.readOnly == false &&
        preview.previewRoot?.scene?.movement != null

    fun syncSelection(selectedAddress: SceneAddress?, selectedComponent: UUID?) {
        val activeSession = session ?: return
        if (selectedAddress?.isExternal == true) {
            val keys = activeSession.componentEntries().map { it.key }.filter { it.target == selectedAddress }
            activeSession.listing.select(selectedAddress.path, keys, keys.find { it.id == selectedComponent }, external = selectedAddress)
            activeSession.timeline.clearSelection()
            return
        }
        val (path, entries, pickedKey) = resolveSelection(selectedAddress, selectedComponent)
        activeSession.listing.select(path, entries, selectedComponent = pickedKey,
            sceneMotion = selectedAddress == null && selectedComponent == null && canMoveScene)
        activeSession.timeline.clearSelection()
    }

    fun keyPicked(selectedAddress: SceneAddress?, selectedComponent: UUID?, parts: KeyParts? = null) {
        val activeSession = session ?: return
        if (selectedAddress?.isExternal == true) {
            val key = selectedComponent?.let { AnimationComponentKey(selectedAddress.path, it, selectedAddress.isScene, selectedAddress.owner) }
            activeSession.keyPicked(selectedAddress.path, key, parts ?: KeyParts.ALL, external = selectedAddress)
            return
        }
        val (path, _, pickedKey) = resolveSelection(selectedAddress, selectedComponent)
        activeSession.keyPicked(path, pickedKey, parts ?: KeyParts.ALL,
            sceneMotion = selectedAddress == null && selectedComponent == null && canMoveScene)
    }

    private fun resolveSelection(
        selectedAddress: SceneAddress?,
        selectedComponent: UUID?,
    ): Triple<List<String>, List<AnimationComponentKey>, AnimationComponentKey?> {
        if (selectedAddress?.isScene == true) {
            val scene = prefabDocument.root.scene
            val keys = scene.components.keys.map { componentKey(scene, it) }
            return Triple(emptyList(), keys, selectedComponent?.let { componentKey(scene, it) })
        }
        val node = selectedAddress?.let(prefabDocument.root.scene::resolve)
        val path = if (node == null || node === prefabDocument.root) emptyList()
        else PrefabOpEditor.relativePath(prefabDocument.root, node)
        val componentIds = node?.components?.keys.orEmpty()
        val entries = componentIds.map { AnimationComponentKey(path, it) }
        val activeId = selectedComponent ?: node?.let(VfxBranch::settingsBinding)
        val pickedKey =
            activeId?.takeIf { path.isNotEmpty() || selectedComponent != null }?.let { AnimationComponentKey(path, it) }
        return Triple(path, entries, pickedKey)
    }

    fun stepPreview(deltaSeconds: Float) {
        val activeSession = session ?: return
        if (document == null) return
        transition?.let { clock ->
            val timeline = activeSession.timeline
            if (timeline.seekGeneration != transitionSeek) transitionTo(null)
            else {
                clock.advance(deltaSeconds.coerceAtLeast(0f) * if (timeline.isPlaying) timeline.playbackSpeed.value else 1f)
                if (clock.finished) transition = null
            }
        }
        if (activeSession.timeline.isPlaying && deltaSeconds > 0f) {
            activeSession.timeline.onUpdate(deltaSeconds)
        }
        val displayRoot = preview.previewRoot ?: return
        if (displayRoot.isRemoved || displayRoot.scene.isClosed) return
        val actors = embedded?.takeIf { activeOption?.embedded == true }?.participants.orEmpty()
        participants.sync(displayRoot, actors, activeSession)
        participants.evaluate(playback, displayRoot, activeSession, preview.data)
        preview.timelineAdvanced(activeSession.time)
    }

    fun componentKey(owner: ComponentOwner, id: UUID): AnimationComponentKey {
        val path = if (owner is SceneObject) PrefabOpEditor.relativePath(prefabDocument.root, owner) else emptyList()
        return AnimationComponentKey(path, id, owner is Scene)
    }

    private fun restConfig(node: ComponentOwner, id: UUID): ComponentConfig? {
        val config = node.component(id) as? ComponentConfig ?: return null
        return preview.resolve(node, id, config)
    }

    fun inspectorSpec(node: ComponentOwner, id: UUID): ComponentConfig? {
        val rest = restConfig(node, id) ?: return null
        val active = session?.takeIf { it.isRecording && document?.readOnly == false } ?: return rest
        return active.shownSpec(componentKey(node, id), rest) as ComponentConfig
    }

    fun drivenValue(node: ComponentOwner, componentId: UUID, fieldPath: String): VfxDrivenValue? {
        val activeSession = session ?: return null
        val baseSpec = restConfig(node, componentId) ?: return null
        return activeSession.drivenValue(componentKey(node, componentId), fieldPath, baseSpec)
    }

    fun focusField(node: ComponentOwner, componentId: UUID, fieldPath: String) {
        val activeSession = session ?: return
        activeSession.focusField(componentKey(node, componentId), fieldPath)
    }

    /** Records keyed channels and returns only the edit still owed to the prefab. */
    fun recordEdit(node: ComponentOwner, componentId: UUID, afterSpec: ComponentConfig): ComponentConfig? {
        val activeSession = session?.takeIf { it.isRecording && document?.readOnly == false } ?: return afterSpec
        val beforeSpec = restConfig(node, componentId) ?: return null
        val key = componentKey(node, componentId)
        val shown = activeSession.shownSpec(key, beforeSpec)
        val changed = ComponentFields.changed(shown, afterSpec)
        if (changed.isEmpty()) return null
        val animatable = ComponentFields.keyableChanges(beforeSpec, afterSpec)
        val (animChanges, staticChanges) = changed.partition { it in animatable }
        if (animChanges.isEmpty() && shown === beforeSpec) return afterSpec

        activeSession.recordComponentFields(key, beforeSpec, afterSpec, animChanges)
        if (staticChanges.isEmpty()) return null
        return ComponentFields.copy(afterSpec, beforeSpec, staticChanges) as ComponentConfig
    }

    fun close() {
        transition = null
        participants.close()
        saveIfModified()
        playback.close()
    }

    private fun addClipOption(
        animId: String,
        seenIds: MutableSet<String>,
        discovered: MutableList<SceneAnimOption>,
    ) {
        if (animId.isBlank() || !seenIds.add(animId)) return
        if ('#' in animId && CompanionMeta.expandHashReference(animId, ".anim") == null) return
        discovered += SceneAnimOption(
            label = animId.substringAfter('#').substringAfterLast('/').removeSuffix(".anim"),
            filePath = EditorAssetRegistry.resolveLocalProjectFile(animId, rootDir),
            animId = animId,
            isCompanion = false,
        )
    }

    private fun cleanAnimName(raw: String): String? {
        val trimmed = raw.trim().removeSuffix(".anim").trim()
        if (trimmed.isEmpty()) return null
        if ('/' in trimmed || '\\' in trimmed || ".." in trimmed || ':' in trimmed) return null
        return trimmed
    }
}

/** Modal dialog prompting for the name of a new companion `<prefab>.hemeta/<name>.anim` animation. */
@Composable
internal fun NewSceneAnimationDialog(state: SceneEditorState, onClose: () -> Unit) {
    var name by remember(state) { mutableStateOf(state.animations.suggestNewName()) }
    val valid = state.animations.isValidNewName(name)

    InspectorDialog("scene-new-anim-dialog", Lang.Hollowengine.Gui.PrefabEditor.NEW_ANIMATION_TITLE.lang, 320f, onClose) {
        Column(modifier = Modifier.size(100.percent, UiLength.Fit).gap(6.px)) {
            FieldLabel(Lang.Hollowengine.Gui.PrefabEditor.NEW_ANIMATION_NAME.lang, null)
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
                InspectorButton(Lang.Hollowengine.Gui.PrefabEditor.CANCEL.lang) { onClose() }
                InspectorButton(Lang.Hollowengine.Gui.PrefabEditor.CREATE.lang, tags = listOf("primary")) {
                    if (!valid) return@InspectorButton
                    if (state.animations.createNewAnimation(name) != null) onClose()
                }
            }
        }
    }
}
