package ru.hollowhorizon.hollowengine.client.ui.ide.files.animation

import ru.hollowhorizon.hollowengine.client.history.UndoLabel
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeAnimationDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.*
import ru.hollowhorizon.hollowengine.common.animation.AnimationClipPlacement
import ru.hollowhorizon.hollowengine.common.animation.TrackCurve
import ru.hollowhorizon.hollowengine.common.animation.sceneTargetOf
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.ScenePathSegment
import ru.hollowhorizon.hollowengine.common.scene.resolveRelative
import java.util.*

/**
 * Owns NLA [AnimationClipPlacement] lanes (root + per-actor), clipboard, CRUD operations,
 * weight curves, and segment batch commits for [AnimationTimelineSession] — mirroring [PlaybackLanes].
 */
internal class AnimationClipLanes(
    private val document: HollowIdeAnimationDocument,
    private val timeline: TimelineController,
    private val sceneRoot: () -> SceneObject?,
    private val selfIdProvider: () -> String?,
    private val onTouchTarget: (List<ScenePathSegment>) -> Unit,
    private val onSyncRequested: () -> Unit,
    private val onPickClip: (String?) -> Unit,
) {
    val rootLane = SegmentLane(
        id = "nla-clips",
        name = animationText("lane_clips"),
        arranged = true,
        exclusive = false,
    )

    private val objectLanes = LinkedHashMap<List<ScenePathSegment>, SegmentLane>()
    private var clipboard: List<AnimationClipPlacement> = emptyList()

    private val animation get() = document.animation

    init {
        rootLane.onSelect = { segment -> onPickClip(segment?.id) }
        rootLane.onEdit = ::onSegmentEdited
        rootLane.menu = { time, segment -> buildClipContextMenu(this, time, segment?.id) }
    }

    val allLanes: List<SegmentLane>
        get() = buildList(1 + objectLanes.size) {
            add(rootLane)
            addAll(objectLanes.values)
        }

    fun isClipLane(lane: SegmentLane): Boolean = lane === rootLane || lane in objectLanes.values

    fun isObjectClipLane(lane: SegmentLane): Boolean = lane in objectLanes.values

    fun laneFor(path: List<ScenePathSegment>): SegmentLane =
        if (path.isEmpty()) rootLane else objectLanes[path] ?: rootLane

    fun clipById(id: String): AnimationClipPlacement? = animation.clips.firstOrNull { it.id == id }

    fun currentSceneRoot(): SceneObject? = sceneRoot()?.takeUnless { it.isRemoved || it.scene.isClosed }

    fun previewTargetId(): String = animation.previewTarget

    fun selfAnimationId(): String? = selfIdProvider()

    fun clearObjectLanes() {
        objectLanes.clear()
    }

    fun addClip(
        clipRef: String,
        time: Float,
        targetPath: List<ScenePathSegment> = emptyList(),
    ): AnimationClipPlacement {
        val start = time.coerceAtLeast(0f)
        val scopeRoot =
            targetPath.takeIf { it.isNotEmpty() }?.let { currentSceneRoot()?.resolveRelative(it) } ?: currentSceneRoot()
        val sourceLen = AnimationClipCatalog.sourceDurationOf(clipRef, scopeRoot, animation.previewTarget) ?: 1f
        val length = sourceLen.coerceAtLeast(MIN_DURATION)
        val targetAddress = sceneTargetOf(targetPath)
        val sameTargetClips = animation.clips.filter { it.target == targetAddress }
        val freeRow = run {
            var r = 0
            while (sameTargetClips.any { it.row == r && it.start < start + length - EPSILON && it.end > start + EPSILON }) {
                r++
            }
            r
        }
        val created = AnimationClipPlacement(
            clip = clipRef,
            target = targetAddress,
            row = freeRow,
            start = start,
            length = length,
        )
        document.edit(label = UndoLabel(animationKey("add_clip"))) { current ->
            current.copy(clips = current.clips + created, duration = maxOf(current.duration, created.end))
        }
        if (targetPath.isEmpty()) rootLane.isListed = true else onTouchTarget(targetPath)
        onSyncRequested()
        val targetLane = laneFor(targetPath)
        targetLane.segments.firstOrNull { it.id == created.id }?.let { seg ->
            timeline.selectSegment(targetLane, seg)
        }
        onPickClip(created.id)
        return created
    }

    fun editClip(
        id: String,
        mergeKey: String? = null,
        change: (AnimationClipPlacement) -> AnimationClipPlacement,
    ) {
        document.edit(mergeKey = mergeKey, label = UndoLabel(animationKey("edit_clip"))) { current ->
            current.copy(clips = current.clips.map { if (it.id == id) change(it) else it })
        }
    }

    fun splitClip(id: String, time: Float) {
        val target = clipById(id) ?: return
        if (time <= target.start + 0.05f || time >= target.end - 0.05f) return
        val leftLen = time - target.start
        val rightLen = target.end - time
        val left = target.copy(
            length = leftLen,
            fadeIn = target.fadeIn.coerceAtMost(leftLen),
            fadeOut = 0f,
            weightCurve = emptyList(),
        )
        val right = target.copy(
            id = UUID.randomUUID().toString(),
            start = time,
            length = rightLen,
            trimIn = (target.trimIn + leftLen * target.safeSpeed).coerceAtLeast(0f),
            fadeIn = 0f,
            fadeOut = target.fadeOut.coerceAtMost(rightLen),
            weightCurve = emptyList(),
        )
        document.edit(label = UndoLabel(animationKey("split_window"))) { current ->
            val idx = current.clips.indexOfFirst { it.id == id }
            if (idx < 0) current else {
                val next = current.clips.toMutableList()
                next[idx] = left
                next.add(idx + 1, right)
                current.copy(clips = next)
            }
        }
    }

    fun duplicateClip(id: String) {
        val target = clipById(id) ?: return
        val copyStart = target.end
        val siblings = animation.clips.filter { it.target == target.target }
        val freeRow =
            if (siblings.none { it.row == target.row && it.start < copyStart + target.length - EPSILON && it.end > copyStart + EPSILON }) {
                target.row
            } else {
                (siblings.maxOfOrNull { it.row } ?: 0) + 1
            }
        val copy = target.copy(
            id = UUID.randomUUID().toString(),
            start = copyStart,
            row = freeRow,
        )
        document.edit(label = UndoLabel(animationKey("duplicate_clip"))) { current ->
            current.copy(
                clips = current.clips + copy,
                duration = maxOf(current.duration, copy.end),
            )
        }
        onSyncRequested()
        val targetLane = laneFor(copy.target?.selfPathOrEmpty().orEmpty())
        targetLane.segments.firstOrNull { it.id == copy.id }?.let { seg ->
            timeline.selectSegment(targetLane, seg)
        }
        onPickClip(copy.id)
    }

    fun duplicateClips(ids: List<String>): List<AnimationClipPlacement> {
        val targets = ids.mapNotNull(::clipById)
        if (targets.isEmpty()) return emptyList()
        val minStart = targets.minOf { it.start }
        val maxEnd = targets.maxOf { it.end }
        val shift = (maxEnd - minStart).coerceAtLeast(0.05f)
        val copies = targets.map { target ->
            target.copy(
                id = UUID.randomUUID().toString(),
                start = target.start + shift,
            )
        }
        document.edit(label = UndoLabel(animationKey("duplicate_clip"))) { current ->
            val maxCopyEnd = copies.maxOf { it.end }
            current.copy(
                clips = current.clips + copies,
                duration = maxOf(current.duration, maxCopyEnd),
            )
        }
        onSyncRequested()
        selectClipsById(copies.map { it.id })
        return copies
    }

    fun removeClip(id: String) = removeClips(setOf(id))

    fun removeClips(ids: Set<String>) {
        if (ids.isEmpty()) return
        document.edit(label = UndoLabel(animationKey("remove_clip"))) { current ->
            current.copy(clips = current.clips.filterNot { it.id in ids })
        }
        if (timeline.selectedSegments.any { it.segment.id in ids }) {
            val remaining = timeline.selectedSegments.filterNot { it.segment.id in ids }
            timeline.selectSegments(remaining, additive = false)
            if (remaining.isEmpty()) onPickClip(null)
        }
    }

    fun pasteClips(atTime: Float): List<AnimationClipPlacement> {
        if (clipboard.isEmpty()) return emptyList()
        val anchor = atTime.coerceAtLeast(0f)
        val minStart = clipboard.minOf { it.start }
        val pasted = clipboard.map { clip ->
            clip.copy(
                id = UUID.randomUUID().toString(),
                start = (anchor + (clip.start - minStart)).coerceAtLeast(0f),
            )
        }
        document.edit(label = UndoLabel(animationKey("add_clip"))) { current ->
            val maxCopyEnd = pasted.maxOf { it.end }
            current.copy(
                clips = current.clips + pasted,
                duration = maxOf(current.duration, maxCopyEnd),
            )
        }
        pasted.forEach { clip ->
            val path = clip.target?.selfPathOrEmpty().orEmpty()
            if (path.isEmpty()) rootLane.isListed = true else onTouchTarget(path)
        }
        onSyncRequested()
        selectClipsById(pasted.map { it.id })
        return pasted
    }

    fun toggleWeightCurve(id: String, enable: Boolean) {
        document.edit(label = UndoLabel(animationKey("weight"))) { current ->
            current.copy(
                clips = current.clips.map { clip ->
                    if (clip.id != id) clip
                    else clip.copy(weightCurve = if (enable) initialWeightCurveKeys(clip) else emptyList())
                },
            )
        }
    }

    fun addObjectLanes(
        ensureActorGroup: (List<ScenePathSegment>) -> TrackGroup,
    ) {
        val discovered = AnimationClipCatalog.collectAnimatableActorPaths(currentSceneRoot())
        val paths = (discovered + animation.clips.mapNotNull { it.target?.selfPathOrEmpty()?.takeIf(List<*>::isNotEmpty) }).distinct()
        for (path in paths) {
            val group = ensureActorGroup(path)
            val pathId = SceneAddress(SceneAddress.SELF, path).storageKey()
            val lane = SegmentLane(
                id = "nla-clips-$pathId",
                name = animationText("lane_clips"),
                arranged = true,
                exclusive = false,
            ).apply {
                onSelect = { segment -> onPickClip(segment?.id) }
                onEdit = ::onSegmentEdited
                menu = { time, segment -> buildClipContextMenu(this@AnimationClipLanes, time, segment?.id, path) }
            }
            objectLanes[path] = lane
            group.lanes.add(0, lane)
        }
    }

    fun refreshSegments() {
        val root = currentSceneRoot()
        val previewTarget = animation.previewTarget
        rootLane.segments.clear()
        objectLanes.values.forEach { it.segments.clear() }
        for (placement in animation.clips) {
            val placementPath = placement.target?.selfPathOrEmpty().orEmpty()
            val scopeRoot = placement.target?.let { root?.resolveAddress(it) } ?: root
            val sourceDuration = AnimationClipCatalog.sourceDurationOf(placement.clip, scopeRoot, previewTarget)
            val targetLane = if (placementPath.isEmpty()) rootLane else objectLanes[placementPath] ?: rootLane
            targetLane.segments += TimelineSegment(
                id = placement.id,
                start = placement.start,
                length = placement.length.coerceAtLeast(0.05f),
                label = AnimationClipCatalog.clipLabel(placement.clip),
                color = AnimationClipCatalog.clipColor(placement),
                fadeIn = placement.fadeIn,
                fadeOut = placement.fadeOut,
                fades = true,
                row = placement.row.coerceAtLeast(0),
                trimIn = placement.trimIn,
                speed = placement.speed,
                sourceDuration = sourceDuration,
                playMode = placement.playMode,
                supportsTimeStretch = true,
                badge = AnimationClipCatalog.clipBadge(placement),
                onOpenSource = {
                    if (placement.clip.isNotBlank()) {
                        AnimationClipCatalog.openInIde(placement.clip, animation.previewTarget, scopeRoot)
                    }
                },
            )
        }
    }

    fun addWeightTracks(
        registerGroup: (TrackGroup) -> Unit,
        fillProperty: (AnimProperty<*>, List<TrackCurve>?) -> Unit,
    ) {
        val weighted = animation.clips.filter { it.weightCurve.isNotEmpty() }
        if (weighted.isEmpty()) return
        val path = listOf(animationText("group_weights"))
        val group = timeline.group(path)
        registerGroup(group)
        for (placement in weighted) {
            val prop = timeline.addProperty(
                path,
                AnimProperty(
                    id = weightPropertyId(placement.id),
                    name = AnimationClipCatalog.clipLabel(placement.clip),
                    type = FloatPropertyType(animationText("weight"), ChannelBounds(0f, 1f)),
                    defaultValue = placement.weight,
                ),
            )
            val shifted = placement.weightCurve.map { key -> key.copy(time = placement.start + key.time) }
            fillProperty(prop, listOf(TrackCurve(0, true, shifted)))
        }
    }

    fun collectUpdatedClips(propertyById: (String) -> AnimProperty<*>?): List<AnimationClipPlacement> =
        animation.clips.map { placement ->
            if (placement.weightCurve.isEmpty()) placement
            else {
                val prop = propertyById(weightPropertyId(placement.id))
                val updatedCurve = prop?.curves?.firstOrNull()?.keyframes?.map { key ->
                    key.toStored(prop.curves.first()).let { stored ->
                        stored.copy(time = (stored.time - placement.start).coerceIn(0f, placement.length))
                    }
                }?.sortedBy { it.time }
                if (!updatedCurve.isNullOrEmpty()) placement.copy(weightCurve = updatedCurve) else placement
            }
        }

    fun createSegmentActions(): SegmentActions = object : SegmentActions {
        override val hasClipboard: Boolean get() = clipboard.isNotEmpty()

        override fun clearClipboard() {
            clipboard = emptyList()
        }

        override fun copy(picks: List<TimelineController.SegmentPick>): Boolean {
            val clips = picks.filter { isClipLane(it.lane) }.mapNotNull { clipById(it.segment.id) }
            if (clips.isEmpty()) return false
            clipboard = clips
            return true
        }

        override fun cut(picks: List<TimelineController.SegmentPick>): Boolean {
            if (!copy(picks)) return false
            val ids = picks.filter { isClipLane(it.lane) }.mapTo(LinkedHashSet()) { it.segment.id }
            removeClips(ids)
            return true
        }

        override fun paste(atTime: Float): Boolean = pasteClips(atTime).isNotEmpty()

        override fun duplicate(picks: List<TimelineController.SegmentPick>): Boolean {
            val ids = picks.filter { isClipLane(it.lane) }.map { it.segment.id }
            return duplicateClips(ids).isNotEmpty()
        }

        override fun delete(picks: List<TimelineController.SegmentPick>): Boolean {
            val clipIds = picks.filter { isClipLane(it.lane) }.mapTo(LinkedHashSet()) { it.segment.id }
            if (clipIds.isEmpty()) return false
            removeClips(clipIds)
            return true
        }

        override fun commitBatch(picks: List<TimelineController.SegmentPick>): Boolean {
            val clipEdits = picks.filter { isClipLane(it.lane) }.associate { it.segment.id to it.segment }
            val otherEdits = picks.filterNot { isClipLane(it.lane) }
            if (clipEdits.isNotEmpty()) {
                document.edit(label = UndoLabel(animationKey("edit_clip"))) { current ->
                    val updated = current.clips.map { clip ->
                        val seg = clipEdits[clip.id]
                        if (seg != null) applySegmentToPlacement(clip, seg) else clip
                    }
                    val maxEnd = updated.maxOfOrNull { it.end } ?: 0f
                    current.copy(clips = updated, duration = maxOf(current.duration, maxEnd))
                }
            }
            if (otherEdits.isNotEmpty()) {
                document.beginGesture()
                otherEdits.forEach { it.lane.onEdit?.invoke(it.segment) }
                document.endGesture()
            }
            return true
        }
    }

    private fun onSegmentEdited(segment: TimelineSegment) {
        editClip(segment.id) { current -> applySegmentToPlacement(current, segment) }
    }

    private fun selectClipsById(ids: List<String>) {
        val picks = ids.mapNotNull { id ->
            val clip = clipById(id) ?: return@mapNotNull null
            val lane = laneFor(clip.target?.selfPathOrEmpty().orEmpty())
            lane.segments.firstOrNull { it.id == id }?.let { TimelineController.SegmentPick(lane, it) }
        }
        if (picks.isNotEmpty()) {
            timeline.selectSegments(picks, additive = false)
            onPickClip(picks.last().segment.id)
        }
    }

    private fun applySegmentToPlacement(
        current: AnimationClipPlacement,
        segment: TimelineSegment,
    ): AnimationClipPlacement = current.copy(
        start = segment.start.coerceAtLeast(0f),
        length = segment.length.coerceAtLeast(0.05f),
        fadeIn = segment.fadeIn.coerceAtLeast(0f),
        fadeOut = segment.fadeOut.coerceAtLeast(0f),
        trimIn = segment.trimIn.coerceAtLeast(0f),
        speed = segment.speed.coerceIn(AnimationClipPlacement.MIN_SPEED, AnimationClipPlacement.MAX_SPEED),
        row = segment.row.coerceAtLeast(0),
    )

    companion object {
        private const val CLIP_WEIGHT_PREFIX = "clip_weight|"
        private const val EPSILON = 1e-4f
        private const val MIN_DURATION = 0.1f

        fun weightPropertyId(clipId: String): String = "$CLIP_WEIGHT_PREFIX$clipId"
    }
}
