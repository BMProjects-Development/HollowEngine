package ru.hollowhorizon.hollowengine.client.ui.ide.files.animation

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.keymap.HollowKeys
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.ui.TimelineIcons
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdown
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiMenuParts
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.animation.AnimationClipPlacement
import ru.hollowhorizon.hollowengine.common.animation.CurveKey
import ru.hollowhorizon.hollowengine.common.animation.sceneTargetOf
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import kotlin.math.abs

internal fun clipMenuItems(choices: List<String>, select: (String) -> Unit): List<UiDropdownItem> {
    val labels = choices.groupingBy(AnimationClipCatalog::clipLabel).eachCount()
    return choices.map { ref ->
        val label = AnimationClipCatalog.clipLabel(ref)
        UiDropdownItem(if (labels[label] == 1) label else ref, searchText = ref) { select(ref) }
    }
}

internal fun buildClipContextMenu(
    clips: AnimationClipLanes,
    time: Float,
    clipId: String?,
    targetPath: List<String> = emptyList(),
): List<UiDropdownItem> {
    val placement = clipId?.let(clips::clipById)
    if (placement == null) {
        val scopeRoot = targetPath.takeIf { it.isNotEmpty() }?.let { clips.currentSceneRoot()?.resolveRelative(it) }
            ?: clips.currentSceneRoot()
        val choices = AnimationClipCatalog.candidates(scopeRoot, clips.previewTargetId(), clips.selfAnimationId())
        val menu = if (choices.isNotEmpty()) {
            val items = clipMenuItems(choices) { clips.addClip(it, time, targetPath) }
            listOf(UiDropdownItem(animationText("add_clip"), children = items, childSearch = animationText("search_clip")))
        } else {
            listOf(UiDropdownItem(animationText("add_clip")) { clips.addClip("", time, targetPath) })
        }
        return menu + listOfNotNull(clips.audioMenu?.invoke(SceneAddress.self(targetPath), time))
    }

    val scopeRoot = placement.target?.let { clips.currentSceneRoot()?.resolveAddress(it) }
        ?: clips.currentSceneRoot()
    val sourceDuration = AnimationClipCatalog.sourceDurationOf(placement.clip, scopeRoot, clips.previewTargetId())
    val canSplit = time > placement.start + 0.05f && time < placement.end - 0.05f
    val canOpen = placement.clip.isNotBlank() && AnimationClipCatalog.canOpenInIde(
        placement.clip,
        clips.previewTargetId(),
        scopeRoot,
    )
    return buildList {
        if (canOpen) {
            add(
                UiDropdownItem(
                    animationText("open_clip"),
                    mark = UiMenuParts.icon(TimelineIcons.FILM),
                    tail = UiMenuParts.shortcut(HollowKeys.TIMELINE_OPEN_SOURCE.shortcut),
                ) {
                    AnimationClipCatalog.openInIde(placement.clip, clips.previewTargetId(), scopeRoot)
                },
            )
        }
        if (canSplit) {
            add(
                UiDropdownItem(animationText("split_window"), separatorBefore = canOpen) {
                    clips.splitClip(placement.id, time)
                },
            )
        }
        add(
            UiDropdownItem(
                animationText("duplicate_clip"),
                tail = UiMenuParts.shortcut(HollowKeys.DUPLICATE.shortcut),
            ) {
                clips.duplicateClip(placement.id)
            },
        )
        if (sourceDuration != null) {
            add(
                UiDropdownItem(animationText("fit_cycle")) {
                    clips.editClip(placement.id) { current ->
                        val cycle = (sourceDuration / current.safeSpeed).coerceAtLeast(0.05f)
                        current.copy(
                            length = cycle,
                            fadeIn = current.fadeIn.coerceAtMost(cycle),
                            fadeOut = current.fadeOut.coerceAtMost((cycle - current.fadeIn).coerceAtLeast(0f)),
                        )
                    }
                },
            )
        }
        if (abs(placement.speed - 1f) >= 0.01f) {
            add(
                UiDropdownItem(animationText("reset_speed")) {
                    clips.editClip(placement.id) { it.copy(speed = 1f) }
                },
            )
        }
        add(
            UiDropdownItem(
                animationText("remove_clip"),
                mark = UiMenuParts.icon(TimelineIcons.DELETE),
                tail = UiMenuParts.shortcut(HollowKeys.DELETE.shortcut),
                separatorBefore = true,
            ) {
                clips.removeClip(placement.id)
            },
        )
    }
}

/**
 * Shared inspector panel for a picked NLA [AnimationClipPlacement], used by both the standalone `.anim`
 * editor and the `.prefab` / `.vfx` scene animation timeline.
 */
internal fun clipInspectorTarget(
    session: AnimationTimelineSession,
    clipId: String,
    bones: List<String>,
    onRemoved: () -> Unit,
): InspectorTarget {
    val clips = session.clips
    val current = clips.clipById(clipId)
    val title = current?.let { AnimationClipCatalog.clipLabel(it.clip) } ?: animationText("section_clip")
    return InspectorTarget(
        id = "anim-nla-clip-$clipId",
        title = title,
        icon = TimelineIcons.FILM,
        subtitle = animationText("section_clip"),
        history = session.timeline.history,
    ) {
        val placement = clips.clipById(clipId)
        if (placement == null) {
            Column(tags = listOf("insp-body")) {
                Section(animationText("section_clip")) {
                    Hint(animationText("clip_removed"))
                }
            }
            return@InspectorTarget
        }

        val root = clips.currentSceneRoot()
        val previewTarget = clips.previewTargetId()
        val targetOptions = AnimationClipCatalog.collectTargetOptions(root)
        val placementPath = placement.target?.selfPathOrEmpty().orEmpty()
        val scopeRoot = placement.target?.let { root?.resolveAddress(it) } ?: root
        val effectiveBones =
            if (placement.target != null) AnimationClipCatalog.collectAnimatableNodeNames(scopeRoot) else bones
        val sourceDuration = AnimationClipCatalog.sourceDurationOf(placement.clip, scopeRoot, previewTarget)
        val hasWeightCurve = placement.weightCurve.isNotEmpty()

        Column(tags = listOf("insp-body")) {
            Section(animationText("section_clip"), help = animationText("clip_gestures_hint")) {
                if (targetOptions.size > 1 || placementPath.isNotEmpty()) {
                    var targetOpen by remember(clipId) { mutableStateOf(false) }
                    FieldLabel(animationText("target_object"), null)
                    UiDropdown(
                        id = "nla-clip-target-$clipId",
                        label = AnimationClipCatalog.pathDisplayLabel(placementPath),
                        expanded = targetOpen,
                        onExpandedChange = { targetOpen = it },
                        items = targetOptions.map { option ->
                            UiDropdownItem(
                                label = option.label,
                                mark = UiMenuParts.radio(option.path == placementPath),
                            ) {
                                clips.editClip(clipId) { it.copy(target = sceneTargetOf(option.path)) }
                            }
                        },
                    )
                }

                FieldLabel(animationText("animation"), null)
                AssetPathField(
                    value = placement.clip,
                    label = animationText("animation"),
                    id = "nla-clip-source-$clipId",
                    candidates = { AnimationClipCatalog.candidates(scopeRoot, previewTarget, clips.selfAnimationId()) },
                    exists = { ref -> AnimationClipCatalog.clipExists(ref, scopeRoot, previewTarget) },
                ) { next ->
                    val cleaned = next.trim()
                    val nextDuration = AnimationClipCatalog.sourceDurationOf(cleaned, scopeRoot, previewTarget)
                    clips.editClip(clipId, mergeKey = "clip-src-$clipId") { old ->
                        val adoptLength = old.clip.isBlank() && nextDuration != null
                        old.copy(
                            clip = cleaned,
                            length = if (adoptLength) nextDuration else old.length,
                        )
                    }
                }
                if (placement.clip.isNotBlank() && AnimationClipCatalog.canOpenInIde(
                        placement.clip,
                        previewTarget,
                        scopeRoot,
                    )
                ) {
                    InspectorButton(animationText("open_clip")) {
                        AnimationClipCatalog.openInIde(placement.clip, previewTarget, scopeRoot)
                    }
                }

                NumberRow(animationText("start"), placement.start, id = "nla-clip-start-$clipId", min = 0f) { v ->
                    clips.editClip(clipId, mergeKey = "clip-start-$clipId") { it.copy(start = v.coerceAtLeast(0f)) }
                }
                NumberRow(animationText("length"), placement.length, id = "nla-clip-len-$clipId", min = 0.05f) { v ->
                    val len = v.coerceAtLeast(0.05f)
                    clips.editClip(clipId, mergeKey = "clip-len-$clipId") {
                        it.copy(
                            length = len,
                            fadeIn = it.fadeIn.coerceAtMost(len),
                            fadeOut = it.fadeOut.coerceAtMost((len - it.fadeIn).coerceAtLeast(0f)),
                        )
                    }
                }
                NumberRow(animationText("from"), placement.trimIn, id = "nla-clip-trim-$clipId", min = 0f) { v ->
                    clips.editClip(clipId, mergeKey = "clip-trim-$clipId") { it.copy(trimIn = v.coerceAtLeast(0f)) }
                }
                NumberRow(
                    animationText("speed"),
                    placement.speed,
                    id = "nla-clip-speed-$clipId",
                    min = AnimationClipPlacement.MIN_SPEED,
                    max = AnimationClipPlacement.MAX_SPEED,
                ) { v ->
                    clips.editClip(clipId, mergeKey = "clip-speed-$clipId") {
                        it.copy(speed = v.coerceIn(AnimationClipPlacement.MIN_SPEED, AnimationClipPlacement.MAX_SPEED))
                    }
                }
                if (sourceDuration != null || abs(placement.speed - 1f) >= 0.01f) {
                    Row(modifier = Modifier.size(100.percent, UiLength.Fit).gap(4.px)) {
                        if (sourceDuration != null) {
                            InspectorButton(animationText("fit_cycle")) {
                                clips.editClip(clipId) { cur ->
                                    val cycle = (sourceDuration / cur.safeSpeed).coerceAtLeast(0.05f)
                                    cur.copy(length = cycle)
                                }
                            }
                        }
                        if (abs(placement.speed - 1f) >= 0.01f) {
                            InspectorButton(animationText("reset_speed")) {
                                clips.editClip(clipId) { it.copy(speed = 1f) }
                            }
                        }
                    }
                }

                FieldLabel(animationText("play_mode"), animationText("loop_hint"))
                Pills(
                    AnimationPlayMode.entries,
                    placement.playMode,
                    { mode -> playModeLabel(mode) },
                ) { mode ->
                    clips.editClip(clipId) { it.copy(playMode = mode) }
                }
            }

            Section(animationText("section_layering"), help = animationText("fade_hint")) {
                FieldLabel(animationText("blend_mode"), null)
                Pills(
                    LayerBlendMode.entries,
                    placement.blendMode,
                    { mode -> blendModeLabel(mode) },
                ) { mode ->
                    clips.editClip(clipId) { it.copy(blendMode = mode) }
                }

                if (placement.blendMode == LayerBlendMode.Override && placement.target == null &&
                    placement.mask.includes.isEmpty() && placement.mask.excludes.isEmpty()) {
                    ToggleRow(animationText("channel_override"), placement.channelOverride) { enabled ->
                        clips.editClip(clipId) { it.copy(channelOverride = enabled) }
                    }
                }
                NumberRow(
                    animationText("clip_row"),
                    placement.row.toFloat(),
                    id = "nla-clip-row-$clipId",
                    min = 0f,
                    max = 32f,
                ) { v ->
                    clips.editClip(clipId, mergeKey = "clip-row-$clipId") {
                        it.copy(row = v.toInt().coerceAtLeast(0))
                    }
                }

                if (!hasWeightCurve) {
                    NumberRow(
                        animationText("weight"),
                        placement.weight,
                        id = "nla-clip-weight-$clipId",
                        min = 0f,
                        max = 1f,
                    ) { v ->
                        clips.editClip(clipId, mergeKey = "clip-weight-$clipId") {
                            it.copy(weight = v.coerceIn(0f, 1f))
                        }
                    }
                    InspectorButton(animationText("animate_weight")) {
                        clips.toggleWeightCurve(clipId, enable = true)
                    }
                } else {
                    Readonly(animationText("weight"), animationText("weight_keyed"))
                    Hint(animationText("weight_hint"))
                    InspectorButton(animationText("clear_weight_curve")) {
                        clips.toggleWeightCurve(clipId, enable = false)
                    }
                }

                NumberRow(
                    animationText("fade_in"),
                    placement.fadeIn,
                    id = "nla-clip-fadein-$clipId",
                    min = 0f,
                    max = (placement.length - placement.fadeOut).coerceAtLeast(0f),
                ) { v ->
                    clips.editClip(clipId, mergeKey = "clip-fadein-$clipId") {
                        it.copy(fadeIn = v.coerceIn(0f, (it.length - it.fadeOut).coerceAtLeast(0f)))
                    }
                }
                NumberRow(
                    animationText("fade_out"),
                    placement.fadeOut,
                    id = "nla-clip-fadeout-$clipId",
                    min = 0f,
                    max = (placement.length - placement.fadeIn).coerceAtLeast(0f),
                ) { v ->
                    clips.editClip(clipId, mergeKey = "clip-fadeout-$clipId") {
                        it.copy(fadeOut = v.coerceIn(0f, (it.length - it.fadeIn).coerceAtLeast(0f)))
                    }
                }

                BoneMaskEditor(clipId, placement.mask, effectiveBones) { nextMask ->
                    clips.editClip(clipId, mergeKey = "clip-mask-$clipId") { it.copy(mask = nextMask) }
                }
            }

            InspectorButton(animationText("remove_clip"), tags = listOf("danger")) {
                clips.removeClip(clipId)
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
    FieldLabel(animationText("mask"), animationText("mask_hint"))
    if (mask.includes.isEmpty()) ToggleRow(animationText("scene_motion"), mask.includeScene) {
        onChange(mask.copy(includeScene = it))
    }
    if (mask.includes.isEmpty() && mask.includeScene) {
        PillFlow(id = "nla-motion-$clipId") {
            Pill("X", mask.sceneX, id = "nla-motion-x-$clipId") { onChange(mask.copy(sceneX = !mask.sceneX)) }
            Pill("Y", mask.sceneY, id = "nla-motion-y-$clipId") { onChange(mask.copy(sceneY = !mask.sceneY)) }
            Pill("Z", mask.sceneZ, id = "nla-motion-z-$clipId") { onChange(mask.copy(sceneZ = !mask.sceneZ)) }
            Pill("hollowengine.component.hollowengine.animator.layer.mask.scene_rotation".lang, mask.sceneRotation,
                id = "nla-motion-rotation-$clipId") { onChange(mask.copy(sceneRotation = !mask.sceneRotation)) }
        }
    }
    val serialized = formatBoneMask(mask)
    TextField(
        value = serialized,
        id = "nla-clip-mask-$clipId",
        fontSize = 9f,
        placeholder = animationText("import_nodes_filter_placeholder"),
        tags = listOf("insp-input", "insp-inline-input"),
        modifier = Modifier.size(100.percent, 22.px),
        onChange = { typed ->
            val parsed = parseBoneMask(typed)
            onChange(mask.copy(includes = parsed.includes, excludes = parsed.excludes))
        },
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
