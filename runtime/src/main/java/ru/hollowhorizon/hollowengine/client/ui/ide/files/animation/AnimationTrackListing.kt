package ru.hollowhorizon.hollowengine.client.ui.ide.files.animation

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.*
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.ui.TimelineLang
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.scene.*

internal class AnimationTrackListing(
    private val timeline: TimelineController,
    private val clips: AnimationClipLanes,
    private val tracks: AnimationTimelineTracks,
    private val audio: AnimationAudioLanes,
) : TrackListing {
    private val groupKeys get() = tracks.groupKeys
    private val hidden = mutableSetOf<String>()
    private val pinned = mutableSetOf<String>()
    private val touchedBones = linkedMapOf<String, SceneAddress>()
    private val touched = mutableSetOf<String>()

    /** What is selected in the scene now, as group keys, or the key of a lane picked there. */
    private var selection: Set<String> = emptySet()
    private var pickedGroup: String? = null
    private var onlySelectedState by mutableStateOf(false)
    private var activeScopeState by mutableStateOf(TrackListing.ALL_SCOPE)
    private var showAllActive = false

    override val scopes: List<TrackScopeOption> = listOf(
        TrackScopeOption(TrackListing.ALL_SCOPE, TimelineLang.TRACKS_SCOPE_ALL),
        TrackScopeOption(AUDIO, animationKey("audio_scope")),
        TrackScopeOption(SCOPE_CLIPS, TimelineLang.TRACKS_SCOPE_CLIPS),
        TrackScopeOption(SCOPE_PLAYBACK, TimelineLang.TRACKS_SCOPE_PLAYBACK),
        TrackScopeOption(SCOPE_BONES, TimelineLang.TRACKS_SCOPE_BONES),
        TrackScopeOption(SCOPE_COMPONENTS, TimelineLang.TRACKS_SCOPE_COMPONENTS),
    )

    override var activeScope: String
        get() = activeScopeState
        set(value) {
            activeScopeState = value
            applyListing()
        }

    override var onlySelected: Boolean
        get() = onlySelectedState
        set(value) {
            if (value) showAllActive = false
            onlySelectedState = value
            applyListing()
        }

    init {
        timeline.listing = this
        timeline.onHideProperty = { property ->
            pinned -= property.id
            hidden += property.id
            applyListing()
        }
        timeline.onHideGroup = { group ->
            closeTree(group)
            applyListing()
        }
        timeline.onHideLane = { lane ->
            if (lane !in timeline.lanes) hidden += laneKey(lane)
            lane.isPinned = false
            lane.isListed = false
        }
    }

    fun pin(id: String) {
        pinned += id
        hidden -= id
    }

    fun unpin(id: String) {
        pinned -= id
    }

    fun reload(entries: List<AnimationComponentEntry>) {
        val addresses = if (showAllActive) touchedBones.values + sceneBones() else touchedBones.values
        tracks.load(entries, addresses)
        applyListing()
    }

    /** Opens [lane], picked in the scene in place of a bone, as what is selected now. */
    fun selectLane(lane: SegmentLane) {
        pickedGroup = null
        selection = setOf(laneKey(lane))
        hidden -= laneKey(lane)
        lane.isListed = true
        applyListing()
    }

    /** Opens the rows of what is selected in the scene: [path], or the root, and [components] on it. */
    fun select(
        path: List<String>,
        components: Collection<AnimationComponentKey>,
        selectedComponent: AnimationComponentKey? = null,
        sceneMotion: Boolean = false,
        external: SceneAddress? = null,
    ) {
        val nodeAddress = external ?: if (sceneMotion) SceneAddress.scene() else path.takeIf { it.isNotEmpty() }?.let { tracks.addressFor(it) }
        val sound = audio.reserve(external ?: SceneAddress.self(path))
        pickedGroup = selectedComponent?.let(::componentKey) ?: nodeAddress?.let(::boneKey)
        selection = buildSet {
            add(laneKey(sound))
            if (selectedComponent != null) add(componentKey(selectedComponent))
            else {
                add(boneKey(nodeAddress ?: SceneAddress.self()))
                if (external == null) add(boneKey(SceneAddress.self(path)))
                components.forEach { add(componentKey(it)) }
            }
        }
        audio.lanes.filter(::selected).forEach { it.isListed = true }
        tracks.volumeOwners.forEach { (id, owner) -> if (selected(owner)) hidden -= id }
        nodeAddress?.let { rememberBone(it) }
        components.forEach { remember(componentKey(it)) }
        applyListing()
    }

    private val movable get() = clips.currentSceneRoot()?.scene?.movement != null

    private fun sceneBones() = buildList {
        if (movable) add(SceneAddress.scene())
        scenePaths().mapTo(this) { tracks.addressFor(it) }
    }

    /** Imported model clips may address a bone by name alone. Only use that alias when it is unique. */
    fun resolvePasteTracks(ids: Set<String>): Map<String, PasteTrack> {
        if (ids.none { it.startsWith(BONE) }) return emptyMap()
        val paths = scenePaths()
        val counts = paths.groupingBy { it.last() }.eachCount()
        val result = mutableMapOf<String, PasteTrack>()
        if (movable) {
            val scene = SceneAddress.scene()
            for ((property, track) in tracks.pasteTracks(scene)) {
                val id = boneId(scene, property)
                if (id in ids) result[id] = track
            }
        }
        for (path in paths) {
            val full = SceneAddress.self(path)
            val short = if (path.size > 1 && counts[path.last()] == 1) SceneAddress.self(path.last()) else null
            val matches = mutableMapOf<String, NodeTrackProperty>()
            for (property in NodeTrackProperty.entries) {
                val id = boneId(full, property)
                if (id in ids) matches[id] = property
                if (short != null) {
                    val alias = boneId(short, property)
                    if (alias in ids) matches[alias] = property
                }
            }
            if (matches.isEmpty()) continue
            val pending = tracks.pasteTracks(tracks.addressFor(path))
            for ((id, property) in matches) pending[property]?.let { result[id] = it }
        }
        return result
    }

    private fun scenePaths() = buildList {
        fun collectBones(parent: SceneObject, path: List<String>) {
            for (child in parent.children) {
                if (child.isRemoved) continue
                val childPath = path + child.name
                add(childPath)
                collectBones(child, childPath)
            }
        }
        clips.currentSceneRoot()?.let { collectBones(it, emptyList()) }
    }

    override fun showAll() {
        sceneBones().forEach { tracks.addBone(it) }
        showAllActive = true
        activeScopeState = TrackListing.ALL_SCOPE
        hidden.clear()
        timeline.lanes.forEach { it.isListed = true }
        timeline.onlyKeyed = false
        timeline.onlyAtPlayhead = false
        timeline.trackSearchQuery = ""
        timeline.relistChannels()
        onlySelected = false
    }

    override fun hideUnselected() {
        showAllActive = false
        fun closeUnselected(group: TrackGroup) {
            group.children.forEach(::closeUnselected)
            if (groupKeys[group] == AUDIO) {
                for (property in group.properties) {
                    if (tracks.volumeOwners[property.id]?.let(::selected) != true) hidden += property.id
                }
            } else if (groupKeys[group]?.let { it !in selection } == true) {
                close(group)
            }
        }
        timeline.groups.forEach(::closeUnselected)
        timeline.lanes.filterNot(::selected).forEach { it.isListed = false }
        applyListing()
    }

    private fun closeTree(group: TrackGroup) {
        group.children.forEach(::closeTree)
        close(group)
    }

    /** Takes the rows of [group] off the list, keys and all, until the author picks it again. */
    private fun close(group: TrackGroup) {
        groupKeys[group]?.let {
            touched.remove(it)
            touchedBones.remove(it)
        }
        group.lanes.forEach { hidden += laneKey(it) }
        group.properties.forEach { property ->
            pinned -= property.id
            hidden += property.id
        }
    }

    fun touchComponent(key: AnimationComponentKey) {
        if (remember(componentKey(key))) applyListing()
    }

    fun touchBone(address: SceneAddress) {
        if (rememberBone(address)) applyListing()
    }

    private fun rememberBone(address: SceneAddress): Boolean {
        touchedBones[boneKey(address)] = address
        tracks.addBone(address)
        return remember(boneKey(address))
    }

    private fun remember(key: String): Boolean {
        var changed = touched.add(key)
        if (hidden.isEmpty()) return changed
        val group = groupKeys.entries.firstOrNull { it.value == key }?.key ?: return changed
        for (property in group.properties) if (hidden.remove(property.id)) changed = true
        for (lane in group.lanes) if (hidden.remove(laneKey(lane))) changed = true
        return changed
    }

    private fun selected(owner: SceneAddress) =
        boneKey(owner) in selection || audio.laneFor(owner)?.let { laneKey(it) in selection } == true

    private fun selected(lane: SegmentLane) =
        laneKey(lane) in selection || audio.target(lane)?.let { boneKey(it) in selection } == true

    fun applyListing() {
        timeline.groups.forEach(::applyListing)
        timeline.lanes.forEach { lane ->
            val owner = audio.target(lane)
            val scope = when {
                owner != null -> AUDIO
                clips.isClipLane(lane) -> SCOPE_CLIPS
                else -> SCOPE_PLAYBACK
            }
            lane.isFiltered = (activeScopeState != TrackListing.ALL_SCOPE && activeScopeState != scope) ||
                (onlySelectedState && !selected(lane))
        }
    }

    private fun applyListing(group: TrackGroup) {
        group.isSelected = pickedGroup != null && groupKeys[group] == pickedGroup
        group.children.forEach(::applyListing)
        val key = groupKeys[group]
        val propertiesMatchScope = when (activeScopeState) {
            AUDIO -> key == AUDIO
            SCOPE_CLIPS -> key == CLIP_WEIGHTS_GROUP_KEY
            SCOPE_PLAYBACK -> false
            SCOPE_BONES -> key != null && key.startsWith(BONE)
            SCOPE_COMPONENTS -> key != null && key.startsWith(FIELD)
            else -> true
        }
        val selectionAllows = key == null || !onlySelectedState || key in selection ||
            (key == CLIP_WEIGHTS_GROUP_KEY && laneKey(clips.rootLane) in selection)
        val isTouched = key != null && (key in touched || key == CLIP_WEIGHTS_GROUP_KEY)
        val showGroup = showAllActive || group.isSelected || (isTouched && selectionAllows)
        for (property in group.properties) {
            val matches = selectionAllows || key == AUDIO && tracks.volumeOwners[property.id]?.let(::selected) == true
            property.isListed = propertiesMatchScope && matches && property.id !in hidden &&
                (showGroup || property.id in pinned || property.isKeyed())
        }
        group.isListed = false
        group.lanes.forEach { lane ->
            lane.isListed = if (laneKey(lane) in hidden) {
                false
            } else if (clips.isObjectClipLane(lane)) {
                val scopeAllowsClips = activeScopeState == TrackListing.ALL_SCOPE || activeScopeState == SCOPE_CLIPS
                scopeAllowsClips && selectionAllows
            } else {
                val scopeAllowsWindows =
                    activeScopeState == TrackListing.ALL_SCOPE || activeScopeState == SCOPE_COMPONENTS
                scopeAllowsWindows && selectionAllows && (showAllActive || (key != null && key in touched))
            }
        }
    }

    private fun laneKey(lane: SegmentLane) = "$LANE${lane.id}"

    private companion object {
        private const val SCOPE_PLAYBACK = "playback"
        private const val SCOPE_CLIPS = "clips"
        private const val SCOPE_BONES = "bones"
        private const val SCOPE_COMPONENTS = "components"
        private const val LANE = "lane|"
    }
}
