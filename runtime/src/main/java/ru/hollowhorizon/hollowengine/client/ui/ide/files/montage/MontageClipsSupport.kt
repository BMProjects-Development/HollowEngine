package ru.hollowhorizon.hollowengine.client.ui.ide.files.montage

import androidx.compose.runtime.*
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.keymap.HollowKeys
import ru.hollowhorizon.hollowengine.client.models.internal.Model
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AnimationClip
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AnimationClipConverter
import ru.hollowhorizon.hollowengine.client.models.internal.manager.HollowModelManager
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeOverlay
import ru.hollowhorizon.hollowengine.client.ui.ide.WorldObjectParts
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.ui.TimelineIcons
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdown
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiMenuParts
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.animation.AnimationAssets
import ru.hollowhorizon.hollowengine.common.animation.AnimationClipPlacement
import ru.hollowhorizon.hollowengine.common.animation.AnimationFormat
import ru.hollowhorizon.hollowengine.common.animation.CurveKey
import ru.hollowhorizon.hollowengine.common.files.CompanionMeta
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.ScenePathSegment
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefabs
import ru.hollowhorizon.hollowengine.common.scene.hasMountedModel
import ru.hollowhorizon.hollowengine.common.scene.pose.poseEngineOrNull
import ru.hollowhorizon.hollowengine.common.scene.resolveRelative
import ru.hollowhorizon.hollowengine.common.utils.Color
import java.nio.file.Files
import java.nio.file.Path
import kotlin.math.abs

internal val OverrideClipColor = Color("3B82F6")
internal val AdditiveClipColor = Color("9B51E0")

// TODO: Вынести в .hss или возможно стоит позволить настраивать такие штуки. Либо генерировать как цвета DslMarker-функций
private val ClipPalette = listOf(
    Color("E04F54"), Color("3B82F6"), Color("26B85C"),
    Color("9B51E0"), Color("D9821E")
)

internal data class ClipTargetOption(
    val path: List<ScenePathSegment>,
    val label: String,
)

internal object MontageClipCatalog {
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
                node !== root && node.isPersistent -> node.name
                else -> ""
            }
            if (name.isNotBlank()) result += name
            for (child in node.physicalChildren) walk(child)
        }
        walk(root)
        return result.toList()
    }

    /** Lists the root and persistent non-synthetic descendant scene objects (including models attached under bones) that an NLA clip can target. */
    fun collectTargetOptions(root: SceneObject?): List<ClipTargetOption> {
        val options = ArrayList<ClipTargetOption>()
        options += ClipTargetOption(emptyList(), montageText("target_root"))
        if (root == null || root.isRemoved || root.scene.isClosed) return options
        fun walk(node: SceneObject, path: List<ScenePathSegment>, trail: List<String>) {
            for (child in node.physicalChildren) {
                if (child.isRemoved || child.isSynthetic || !child.isPersistent) continue
                val childPath = path + ScenePathSegment(child.name, child.importedOccurrence ?: 1)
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
     * Discovers every persistent non-bone descendant object under [root] that owns a mounted model,
     * a model/prefab [SceneSource], or an [AnimatorComponent], so each nested actor gets its own clip lane.
     */
    fun collectAnimatableActorPaths(root: SceneObject?): List<List<ScenePathSegment>> {
        if (root == null || root.isRemoved || root.scene.isClosed) return emptyList()
        val engine = root.scene.poseEngineOrNull
        val result = ArrayList<List<ScenePathSegment>>()
        fun walk(node: SceneObject, path: List<ScenePathSegment>) {
            for (child in node.physicalChildren) {
                if (child.isRemoved || child.isSynthetic || !child.isPersistent) continue
                val childPath = path + ScenePathSegment(child.name, child.importedOccurrence ?: 1)
                if (child.modelSource == null) {
                    val hasModel =
                        child.hasMountedModel || engine?.modelOf(child) != null || child.sceneSource?.location?.let(
                            ModelPrefabImporter::isModelPath
                        ) == true || child.persistedComponents().values.any { it is AnimatorComponent }
                    if (hasModel) result += childPath
                }
                walk(child, childPath)
            }
        }
        walk(root, emptyList())
        return result
    }

    fun pathDisplayLabel(path: List<ScenePathSegment>): String =
        if (path.isEmpty()) montageText("target_root") else path.joinToString(" / ") { it.name }

    fun embeddedModelClips(root: SceneObject?, previewTarget: String): Map<String, Float> {
        val out = LinkedHashMap<String, Float>()
        val liveRoot = root?.takeUnless { it.isRemoved || it.scene.isClosed }
        if (liveRoot != null) {
            liveRoot.scene.poseEngineOrNull?.modelOf(liveRoot)
                ?.prepareInstance()?.model?.animationsByName?.forEach { (name, clip) ->
                    out.putIfAbsent(
                        name,
                        clip.duration
                    )
                }
            liveRoot.sceneSource?.location?.takeIf(ModelPrefabImporter::isModelPath)?.let(ResourceLocation::tryParse)
                ?.let { loc ->
                    runCatching { HollowModelManager.getOrCreate(loc).value.animationsByName }.getOrNull()
                        ?.forEach { (name, clip) -> out.putIfAbsent(name, clip.duration) }
                }
        }
        val isRootScope = liveRoot == null || liveRoot.parent == null
        if (isRootScope && previewTarget.isNotBlank()) {
            ResourceLocation.tryParse(previewTarget)?.let { loc ->
                runCatching { HollowModelManager.getOrCreate(loc).value.animationsByName }.getOrNull()
                    ?.forEach { (name, clip) -> out.putIfAbsent(name, clip.duration) }
            }
        }
        return out
    }

    fun candidates(root: SceneObject?, previewTarget: String, excludeId: String? = null): List<String> {
        val embedded = embeddedModelClips(root, previewTarget).keys
        val files = listAvailableAnimAssets().filterNot { excludeId != null && it.equals(excludeId, ignoreCase = true) }
        return (embedded + files).distinct()
    }

    fun sourceDurationOf(clipRef: String, root: SceneObject?, previewTarget: String): Float? {
        val trimmed = clipRef.trim()
        if (trimmed.isEmpty()) return null
        embeddedModelClips(root, previewTarget)[trimmed]?.takeIf { it > 0f }?.let { return it }
        if (CompanionMeta.expandHashReference(trimmed, ".anim", ".montage") == null) {
            val hash = trimmed.indexOf('#')
            if (hash > 0) {
                val modelLoc = ResourceLocation.tryParse(trimmed.substring(0, hash))
                val clipName = trimmed.substring(hash + 1)
                if (modelLoc != null && clipName.isNotBlank()) {
                    return runCatching { HollowModelManager.getOrCreate(modelLoc).value.animationsByName[clipName]?.duration }.getOrNull()
                        ?.takeIf { it > 0f }
                }
            }
        }
        return resolveAnimAsset(trimmed)?.duration?.takeIf { it > 0f }
    }

    fun clipLabel(clipRef: String): String {
        val trimmed = clipRef.trim()
        if (trimmed.isEmpty()) return montageText("unnamed_clip")
        return trimmed.substringAfter('#').substringAfterLast('/').removeSuffix(".anim").removeSuffix(".montage")
    }

    fun clipBadge(placement: AnimationClipPlacement): String? {
        val parts = ArrayList<String>(3)
        if (placement.blendMode == LayerBlendMode.Additive) parts += "+"
        if (placement.mask.includes.isNotEmpty() || placement.mask.excludes.isNotEmpty()) parts += "M"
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
        val trimmed = clipRef.trim()
        if (trimmed.isEmpty()) return true
        if (trimmed in embeddedModelClips(root, previewTarget)) return true
        if (resolveAnimAsset(trimmed) != null) return true
        if (resolveEmbeddedModelClip(trimmed, root, previewTarget) != null) return true
        return resolveIdePath(trimmed, previewTarget) != null
    }

    fun canOpenInIde(clipRef: String, previewTarget: String, root: SceneObject? = null): Boolean {
        val trimmed = clipRef.trim()
        if (trimmed.isEmpty()) return false
        if (resolveIdePath(trimmed, previewTarget) != null) return true
        if (AnimationAssets.locationOf(trimmed) != null) return true
        return resolveEmbeddedModelClip(trimmed, root, previewTarget) != null
    }

    /** Opens [clipRef] in a neighbor IDE tab (project `.anim`, companion `#`/`.hemeta`, pack resource, or read-only embedded model clip). */
    fun openInIde(clipRef: String, previewTarget: String, root: SceneObject? = null): Boolean {
        val trimmed = clipRef.trim()
        if (trimmed.isEmpty()) return false
        resolveIdePath(trimmed, previewTarget)?.let { projectPath ->
            if (HollowIdeOverlay.openPath(projectPath)) return true
        }
        AnimationAssets.locationOf(trimmed)?.let { location ->
            if (HollowIdeOverlay.openResourceAsset(location)) return true
            AnimationAssets.of(trimmed, client = true)?.let { asset ->
                val bytes = AnimationFormat.write(asset).toByteArray(Charsets.UTF_8)
                val virtualPath = "resource://client/assets/${location.namespace}/${location.path}"
                if (HollowIdeOverlay.openVirtualAsset(virtualPath, "anim", bytes)) return true
            }
        }
        resolveEmbeddedModelClip(trimmed, root, previewTarget)?.let { (modelId, model, clip) ->
            val asset = AnimationClipConverter.toAnimationAsset(clip, model = model, previewTarget = modelId)
            val bytes = AnimationFormat.write(asset).toByteArray(Charsets.UTF_8)
            val virtualPath = "resource://client/$modelId#${clip.name}.anim"
            return HollowIdeOverlay.openVirtualAsset(virtualPath, "anim", bytes)
        }
        return false
    }

    private fun resolveEmbeddedModelClip(
        clipRef: String,
        root: SceneObject?,
        previewTarget: String,
    ): Triple<String, Model, AnimationClip>? {
        if (CompanionMeta.expandHashReference(clipRef, ".anim", ".montage") != null) return null
        val hash = clipRef.indexOf('#')
        if (hash > 0) {
            val modelId = clipRef.substring(0, hash)
            val clipName = clipRef.substring(hash + 1).removeSuffix(".anim")
            val modelLoc = ResourceLocation.tryParse(modelId) ?: return null
            val model = runCatching { HollowModelManager.getOrCreate(modelLoc).value }.getOrNull() ?: return null
            val clip = model.animationsByName[clipName] ?: return null
            return Triple(modelLoc.toString(), model, clip)
        }
        if (':' in clipRef || '/' in clipRef) return null
        val liveRoot = root?.takeUnless { it.isRemoved || it.scene.isClosed }
        if (liveRoot != null) {
            liveRoot.scene.poseEngineOrNull?.modelOf(liveRoot)?.prepareInstance()?.model?.let { model ->
                model.animationsByName[clipRef]?.let { clip ->
                    val modelId = liveRoot.sceneSource?.location?.takeIf { it.isNotBlank() } ?: liveRoot.name
                    return Triple(modelId, model, clip)
                }
            }
            liveRoot.sceneSource?.location?.takeIf(ModelPrefabImporter::isModelPath)?.let(ResourceLocation::tryParse)
                ?.let { modelLoc ->
                    val model = runCatching { HollowModelManager.getOrCreate(modelLoc).value }.getOrNull()
                    val clip = model?.animationsByName?.get(clipRef)
                    if (model != null && clip != null) return Triple(modelLoc.toString(), model, clip)
                }
        }
        if ((liveRoot == null || liveRoot.parent == null) && previewTarget.isNotBlank()) {
            ResourceLocation.tryParse(previewTarget)?.let { modelLoc ->
                val model = runCatching { HollowModelManager.getOrCreate(modelLoc).value }.getOrNull()
                val clip = model?.animationsByName?.get(clipRef)
                if (model != null && clip != null) return Triple(modelLoc.toString(), model, clip)
            }
        }
        return null
    }

    private fun resolveIdePath(clipRef: String, previewTarget: String): String? {
        val projectRoot = DirectoryManager.HOLLOW_ENGINE
        val expandedCompanion = CompanionMeta.expandHashReference(clipRef, ".anim", ".montage")
        if (expandedCompanion == null && '#' in clipRef) {
            val modelId = clipRef.substringBefore('#')
            val clipName = clipRef.substringAfter('#').removeSuffix(".anim")
            val modelPath = resolveAssetProjectFile(projectRoot, modelId) ?: return null
            return "$modelPath#$clipName.anim"
        }
        val loc = ResourceLocation.tryParse(expandedCompanion ?: clipRef)
        if (loc != null) {
            val candidates = buildList {
                val base = loc.path.removeSuffix(".anim").removeSuffix(".montage")
                if (loc.path.startsWith(ScenePrefabs.PREFIX)) {
                    add("$base.anim")
                    add("$base.montage")
                }
                add("assets/${loc.namespace}/$base.anim")
                add("assets/${loc.namespace}/$base.montage")
            }
            candidates.firstOrNull { Files.isRegularFile(projectRoot.resolve(it)) }?.let { return it }
        }
        if (':' !in clipRef && '/' !in clipRef && previewTarget.isNotBlank()) {
            val modelPath = resolveAssetProjectFile(projectRoot, previewTarget)
            if (modelPath != null) return "$modelPath#${clipRef.removeSuffix(".anim")}.anim"
        }
        return null
    }

    private fun resolveAssetProjectFile(projectRoot: Path, assetId: String): String? {
        val loc = ResourceLocation.tryParse(assetId) ?: return null
        val candidates = listOf(loc.path, "assets/${loc.namespace}/${loc.path}")
        return candidates.firstOrNull { Files.isRegularFile(projectRoot.resolve(it)) }
    }
}

internal fun buildClipContextMenu(
    session: MontageTimelineSession,
    time: Float,
    clipId: String?,
    targetPath: List<ScenePathSegment> = emptyList(),
): List<UiDropdownItem> {
    val placement = clipId?.let(session::clipById)
    if (placement == null) {
        val scopeRoot = targetPath.takeIf { it.isNotEmpty() }?.let { session.currentSceneRoot()?.resolveRelative(it) }
            ?: session.currentSceneRoot()
        val choices = MontageClipCatalog.candidates(scopeRoot, session.previewTargetId(), session.selfAnimationId())
        val quickChoices = choices.take(20).map { candidate ->
            UiDropdownItem(MontageClipCatalog.clipLabel(candidate)) {
                session.addClip(candidate, time, targetPath)
            }
        }
        return if (quickChoices.isNotEmpty()) {
            listOf(
                UiDropdownItem(
                    label = montageText("add_clip"),
                    children = quickChoices,
                ),
            )
        } else {
            listOf(
                UiDropdownItem(montageText("add_clip")) {
                    session.addClip("", time, targetPath)
                },
            )
        }
    }

    val scopeRoot = placement.path.takeIf { it.isNotEmpty() }?.let { session.currentSceneRoot()?.resolveRelative(it) }
        ?: session.currentSceneRoot()
    val sourceDuration = MontageClipCatalog.sourceDurationOf(placement.clip, scopeRoot, session.previewTargetId())
    val canSplit = time > placement.start + 0.05f && time < placement.end - 0.05f
    val canOpen = placement.clip.isNotBlank() && MontageClipCatalog.canOpenInIde(
        placement.clip,
        session.previewTargetId(),
        scopeRoot
    )
    return listOfNotNull(
        UiDropdownItem(
            montageText("open_clip"),
            mark = UiMenuParts.icon(TimelineIcons.FILM),
            tail = UiMenuParts.shortcut(HollowKeys.TIMELINE_OPEN_SOURCE.shortcut),
        ) {
            MontageClipCatalog.openInIde(placement.clip, session.previewTargetId(), scopeRoot)
        }.takeIf { canOpen },
        UiDropdownItem(montageText("split_window"), separatorBefore = canOpen) {
            session.splitClip(placement.id, time)
        }.takeIf { canSplit },
        UiDropdownItem(
            montageText("duplicate_clip"),
            tail = UiMenuParts.shortcut(HollowKeys.DUPLICATE.shortcut),
        ) {
            session.duplicateClip(placement.id)
        },
        sourceDuration?.let { dur ->
            UiDropdownItem(montageText("fit_cycle")) {
                session.editClip(placement.id) { current ->
                    val cycle = (dur / current.safeSpeed).coerceAtLeast(0.05f)
                    current.copy(
                        length = cycle,
                        fadeIn = current.fadeIn.coerceAtMost(cycle),
                        fadeOut = (current.fadeOut).coerceAtMost((cycle - current.fadeIn).coerceAtLeast(0f)),
                    )
                }
            }
        },
        UiDropdownItem(montageText("reset_speed")) {
            session.editClip(placement.id) { it.copy(speed = 1f) }
        }.takeIf { abs(placement.speed - 1f) >= 0.01f },
        UiDropdownItem(
            montageText("remove_clip"),
            mark = UiMenuParts.icon(TimelineIcons.DELETE),
            tail = UiMenuParts.shortcut(HollowKeys.DELETE.shortcut),
            separatorBefore = true,
        ) {
            session.removeClip(placement.id)
        },
    )
}

/**
 * Shared inspector panel for a picked NLA [AnimationClipPlacement], used by both the standalone `.anim`
 * editor and the `.prefab` / `.vfx` scene animation timeline.
 */
internal fun clipInspectorTarget(
    session: MontageTimelineSession,
    clipId: String,
    bones: List<String>,
    onRemoved: () -> Unit,
): InspectorTarget {
    val current = session.clipById(clipId)
    val title = current?.let { MontageClipCatalog.clipLabel(it.clip) } ?: montageText("section_clip")
    return InspectorTarget(
        id = "montage-nla-clip-$clipId",
        title = title,
        icon = TimelineIcons.FILM,
        subtitle = montageText("section_clip"),
        history = session.timeline.history,
    ) {
        val placement = session.clipById(clipId)
        if (placement == null) {
            Column(tags = listOf("insp-body")) {
                Section(montageText("section_clip")) {
                    Hint(montageText("clip_removed"))
                }
            }
            return@InspectorTarget
        }

        val root = session.currentSceneRoot()
        val previewTarget = session.previewTargetId()
        val targetOptions = MontageClipCatalog.collectTargetOptions(root)
        val scopeRoot = placement.path.takeIf { it.isNotEmpty() }?.let { root?.resolveRelative(it) } ?: root
        val effectiveBones =
            if (placement.path.isNotEmpty()) MontageClipCatalog.collectAnimatableNodeNames(scopeRoot) else bones
        val sourceDuration = MontageClipCatalog.sourceDurationOf(placement.clip, scopeRoot, previewTarget)
        val hasWeightCurve = placement.weightCurve.isNotEmpty()

        Column(tags = listOf("insp-body")) {
            Section(montageText("section_clip"), help = montageText("clip_gestures_hint")) {
                if (targetOptions.size > 1 || placement.path.isNotEmpty()) {
                    var targetOpen by remember(clipId) { mutableStateOf(false) }
                    FieldLabel(montageText("target_object"), null)
                    UiDropdown(
                        id = "nla-clip-target-$clipId",
                        label = MontageClipCatalog.pathDisplayLabel(placement.path),
                        expanded = targetOpen,
                        onExpandedChange = { targetOpen = it },
                        items = targetOptions.map { option ->
                            UiDropdownItem(
                                label = option.label,
                                mark = UiMenuParts.radio(option.path == placement.path),
                            ) {
                                session.editClip(clipId) { it.copy(path = option.path) }
                            }
                        },
                    )
                }

                FieldLabel(montageText("animation"), null)
                AssetPathField(
                    value = placement.clip,
                    label = montageText("animation"),
                    id = "nla-clip-source-$clipId",
                    candidates = { MontageClipCatalog.candidates(scopeRoot, previewTarget, session.selfAnimationId()) },
                    exists = { ref -> MontageClipCatalog.clipExists(ref, scopeRoot, previewTarget) },
                ) { next ->
                    val cleaned = next.trim()
                    val nextDuration = MontageClipCatalog.sourceDurationOf(cleaned, scopeRoot, previewTarget)
                    session.editClip(clipId, mergeKey = "clip-src-$clipId") { old ->
                        val adoptLength = old.clip.isBlank() && nextDuration != null
                        old.copy(
                            clip = cleaned,
                            length = if (adoptLength) nextDuration else old.length,
                        )
                    }
                }
                if (placement.clip.isNotBlank() && MontageClipCatalog.canOpenInIde(
                        placement.clip,
                        previewTarget,
                        scopeRoot
                    )
                ) {
                    InspectorButton(montageText("open_clip")) {
                        MontageClipCatalog.openInIde(placement.clip, previewTarget, scopeRoot)
                    }
                }

                NumberRow(montageText("start"), placement.start, id = "nla-clip-start-$clipId", min = 0f) { v ->
                    session.editClip(clipId, mergeKey = "clip-start-$clipId") { it.copy(start = v.coerceAtLeast(0f)) }
                }
                NumberRow(montageText("length"), placement.length, id = "nla-clip-len-$clipId", min = 0.05f) { v ->
                    val len = v.coerceAtLeast(0.05f)
                    session.editClip(clipId, mergeKey = "clip-len-$clipId") {
                        it.copy(
                            length = len,
                            fadeIn = it.fadeIn.coerceAtMost(len),
                            fadeOut = it.fadeOut.coerceAtMost((len - it.fadeIn).coerceAtLeast(0f)),
                        )
                    }
                }
                NumberRow(montageText("from"), placement.trimIn, id = "nla-clip-trim-$clipId", min = 0f) { v ->
                    session.editClip(clipId, mergeKey = "clip-trim-$clipId") { it.copy(trimIn = v.coerceAtLeast(0f)) }
                }
                NumberRow(
                    montageText("speed"),
                    placement.speed,
                    id = "nla-clip-speed-$clipId",
                    min = AnimationClipPlacement.MIN_SPEED,
                    max = AnimationClipPlacement.MAX_SPEED,
                ) { v ->
                    session.editClip(clipId, mergeKey = "clip-speed-$clipId") {
                        it.copy(speed = v.coerceIn(AnimationClipPlacement.MIN_SPEED, AnimationClipPlacement.MAX_SPEED))
                    }
                }
                if (sourceDuration != null || abs(placement.speed - 1f) >= 0.01f) {
                    Row(modifier = Modifier.size(100.percent, UiLength.Fit).gap(4.px)) {
                        if (sourceDuration != null) {
                            InspectorButton(montageText("fit_cycle")) {
                                session.editClip(clipId) { cur ->
                                    val cycle = (sourceDuration / cur.safeSpeed).coerceAtLeast(0.05f)
                                    cur.copy(length = cycle)
                                }
                            }
                        }
                        if (abs(placement.speed - 1f) >= 0.01f) {
                            InspectorButton(montageText("reset_speed")) {
                                session.editClip(clipId) { it.copy(speed = 1f) }
                            }
                        }
                    }
                }

                FieldLabel(montageText("play_mode"), montageText("loop_hint"))
                Pills(
                    AnimationPlayMode.entries,
                    placement.playMode,
                    { mode -> playModeLabel(mode) },
                ) { mode ->
                    session.editClip(clipId) { it.copy(playMode = mode) }
                }
            }

            Section(montageText("section_layering"), help = montageText("fade_hint")) {
                FieldLabel(montageText("blend_mode"), null)
                Pills(
                    LayerBlendMode.entries,
                    placement.blendMode,
                    { mode -> blendModeLabel(mode) },
                ) { mode ->
                    session.editClip(clipId) { it.copy(blendMode = mode) }
                }

                NumberRow(
                    montageText("clip_row"),
                    placement.row.toFloat(),
                    id = "nla-clip-row-$clipId",
                    min = 0f,
                    max = 32f,
                ) { v ->
                    session.editClip(clipId, mergeKey = "clip-row-$clipId") {
                        it.copy(row = v.toInt().coerceAtLeast(0))
                    }
                }

                if (!hasWeightCurve) {
                    NumberRow(
                        montageText("weight"),
                        placement.weight,
                        id = "nla-clip-weight-$clipId",
                        min = 0f,
                        max = 1f,
                    ) { v ->
                        session.editClip(clipId, mergeKey = "clip-weight-$clipId") {
                            it.copy(weight = v.coerceIn(0f, 1f))
                        }
                    }
                    InspectorButton(montageText("animate_weight")) {
                        session.toggleClipWeightCurve(clipId, enable = true)
                    }
                } else {
                    Readonly(montageText("weight"), montageText("weight_keyed"))
                    Hint(montageText("weight_hint"))
                    InspectorButton(montageText("clear_weight_curve")) {
                        session.toggleClipWeightCurve(clipId, enable = false)
                    }
                }

                NumberRow(
                    montageText("fade_in"),
                    placement.fadeIn,
                    id = "nla-clip-fadein-$clipId",
                    min = 0f,
                    max = (placement.length - placement.fadeOut).coerceAtLeast(0f),
                ) { v ->
                    session.editClip(clipId, mergeKey = "clip-fadein-$clipId") {
                        it.copy(fadeIn = v.coerceIn(0f, (it.length - it.fadeOut).coerceAtLeast(0f)))
                    }
                }
                NumberRow(
                    montageText("fade_out"),
                    placement.fadeOut,
                    id = "nla-clip-fadeout-$clipId",
                    min = 0f,
                    max = (placement.length - placement.fadeIn).coerceAtLeast(0f),
                ) { v ->
                    session.editClip(clipId, mergeKey = "clip-fadeout-$clipId") {
                        it.copy(fadeOut = v.coerceIn(0f, (it.length - it.fadeIn).coerceAtLeast(0f)))
                    }
                }

                BoneMaskEditor(clipId, placement.mask, effectiveBones) { nextMask ->
                    session.editClip(clipId, mergeKey = "clip-mask-$clipId") { it.copy(mask = nextMask) }
                }
            }

            InspectorButton(montageText("remove_clip"), tags = listOf("danger")) {
                session.removeClip(clipId)
                onRemoved()
            }
        }
    }
}

@Composable
private fun BoneMaskEditor(
    clipId: String,
    mask: BoneMask,
    bones: List<String>,
    onChange: (BoneMask) -> Unit,
) {
    FieldLabel(montageText("mask"), montageText("mask_hint"))
    val serialized = formatBoneMask(mask)
    TextField(
        value = serialized,
        id = "nla-clip-mask-$clipId",
        fontSize = 9f,
        placeholder = montageText("import_nodes_filter_placeholder"),
        tags = listOf("insp-input", "insp-inline-input"),
        modifier = Modifier.size(100.percent, 22.px),
        onChange = { typed -> onChange(parseBoneMask(typed)) },
    )
    if (bones.isNotEmpty() && bones.size <= 36) {
        PillFlow(id = "nla-clip-mask-pills-$clipId") {
            bones.distinct().forEach { bone ->
                val included = bone in mask.includes
                Pill(bone, included, id = "nla-mask-pill-$clipId-$bone") {
                    val nextIncludes = if (included) mask.includes - bone else mask.includes + bone
                    onChange(mask.copy(includes = nextIncludes, excludes = mask.excludes - bone))
                }
            }
        }
    }
}

private fun formatBoneMask(mask: BoneMask): String = (mask.includes + mask.excludes.map { "!$it" }).joinToString(", ")

private fun parseBoneMask(raw: String): BoneMask {
    val tokens = raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
    if (tokens.isEmpty()) return BoneMask.full()
    return BoneMask.of(*tokens.toTypedArray())
}

private fun playModeLabel(mode: AnimationPlayMode): String = when (mode) {
    AnimationPlayMode.Loop -> "hollowengine.component.hollowengine.animator.layer.play_mode.loop".lang
    AnimationPlayMode.Once -> "hollowengine.component.hollowengine.animator.layer.play_mode.once".lang
    AnimationPlayMode.ClampForever -> "hollowengine.component.hollowengine.animator.layer.play_mode.clamp_forever".lang
    AnimationPlayMode.PingPong -> "hollowengine.component.hollowengine.animator.layer.play_mode.ping_pong".lang
}

private fun blendModeLabel(mode: LayerBlendMode): String = when (mode) {
    LayerBlendMode.Override -> "hollowengine.component.hollowengine.animator.layer.blend_mode.override".lang
    LayerBlendMode.Additive -> "hollowengine.component.hollowengine.animator.layer.blend_mode.additive".lang
}

internal fun initialWeightCurveKeys(placement: AnimationClipPlacement): List<CurveKey> = listOf(
    CurveKey(0f, placement.weight),
    CurveKey(placement.length.coerceAtLeast(0.1f), placement.weight),
)
