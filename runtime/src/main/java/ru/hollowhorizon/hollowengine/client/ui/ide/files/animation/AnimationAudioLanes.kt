package ru.hollowhorizon.hollowengine.client.ui.ide.files.animation

import androidx.compose.runtime.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.history.UndoLabel
import ru.hollowhorizon.hollowengine.client.sounds.SoundDecoders
import ru.hollowhorizon.hollowengine.client.ui.ide.IdeInspectorHost
import ru.hollowhorizon.hollowengine.client.ui.ide.files.sounds.AudioWaveform
import ru.hollowhorizon.hollowengine.client.ui.ide.files.sounds.analyzeAudio
import ru.hollowhorizon.hollowengine.client.ui.ide.files.sounds.audioSourceOf
import ru.hollowhorizon.hollowengine.client.ui.ide.projectPathReference
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.*
import ru.hollowhorizon.hollowengine.client.ui.inspector.soundCandidates
import ru.hollowhorizon.hollowengine.client.ui.notification.HollowNotifications
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.sounds.MediaSource
import ru.hollowhorizon.hollowengine.common.sounds.SoundSource
import ru.hollowhorizon.hollowengine.common.utils.Color

internal fun SoundSource.displayPath() = when (this) {
    is SoundSource.Event -> "event:$id"
    is MediaSource.Resource -> if (id.path.startsWith("sounds/")) id.toString() else externalForm()
    is MediaSource -> externalForm()
}

internal fun AudioPlacement.title() = source.displayPath().removePrefix("event:").removePrefix("file:").substringAfterLast('/')

internal class AnimationAudioLanes(private val session: AnimationTimelineSession) {
    private val timeline get() = session.timeline
    private val document get() = session.document
    private val asset get() = document.animation
    private val byTarget = mutableMapOf<SceneAddress, SegmentLane>()
    private val mute = mutableStateMapOf<SceneAddress, Boolean>()
    private val solo = mutableStateMapOf<SceneAddress, Boolean>()
    private val waves = mutableStateMapOf<MediaSource, Result<AudioWaveform>>()
    private class Request(val target: SceneAddress, val source: MediaSource, val time: Float)
    private val requests = mutableStateListOf<Request>()
    private var reserved = SceneAddress.self()
    val lanes get() = byTarget.values
    val selectedOwner get() = timeline.selectedLane?.let(::target)

    fun reserve(owner: SceneAddress): SegmentLane {
        if (reserved != owner || owner !in byTarget) {
            reserved = owner
            syncOwners()
        }
        return byTarget.getValue(owner)
    }

    fun moveTrack(owner: SceneAddress, target: SceneAddress) {
        if (document.readOnly || target == owner || asset.audio.any { it.target == target }) return
        val wasMuted = muted(owner)
        val wasSoloed = soloed(owner)
        val pinned = byTarget[owner]?.isPinned == true
        byTarget[owner]?.isPinned = false
        mute.remove(owner)
        solo.remove(owner)
        if (wasMuted) mute[target] = true
        if (wasSoloed) solo[target] = true
        reserved = target
        if (asset.audio.any { it.target == owner }) edit { it.moveSoundTrack(owner, target) }
        syncOwners()
        val lane = byTarget.getValue(target)
        lane.isPinned = pinned || lane.isPinned
        session.listing.selectLane(lane)
        timeline.selectLane(lane)
    }

    fun muted(target: SceneAddress) = mute[target] == true
    fun soloed(target: SceneAddress) = solo[target] == true
    fun toggleMute(target: SceneAddress) = toggle(mute, target)
    fun toggleSolo(target: SceneAddress) = toggle(solo, target)
    private fun toggle(flags: MutableMap<SceneAddress, Boolean>, target: SceneAddress) {
        if (flags.remove(target) == null) flags[target] = true
    }

    fun audible(target: SceneAddress) = !muted(target) && (solo.isEmpty() || soloed(target))
    fun wave(source: SoundSource) = (source as? MediaSource)?.let { waves[it] }
    fun laneFor(owner: SceneAddress) = byTarget[owner]
    fun target(lane: SegmentLane) = byTarget.entries.firstOrNull { it.value === lane }?.key

    fun install() {
        timeline.laneEffects = { Analysis() }
        timeline.acceptsFile = { path ->
            !document.readOnly && path.substringAfterLast('.').lowercase() in SoundDecoders.extensions
        }
        timeline.dropFile = { lane, path, time ->
            val owner = lane?.let { target(it) ?: session.clips.laneTarget(it) } ?: SceneAddress.self()
            val source = if (path.startsWith("assets/")) MediaSource.Resource(ResourceLocation.parse(projectPathReference(path)))
                else audioSourceOf(path)
            add(owner, source, time)
        }
    }

    @Composable
    private fun Analysis() {
        document.revision
        val clips = asset.audio.flatMap { it.clips }
        val sources = clips.mapNotNull { it.source as? MediaSource }.toSet() + requests.map { it.source }
        for (source in sources) key(source) {
            val limit = if (source is MediaSource.Url) clips.filter { it.source == source }.maxOf { clip ->
                clip.trimIn.toDouble() + (clip.loopLength ?: requireNotNull(clip.length) * clip.playback.pitch)
            } else null
            LaunchedEffect(source, limit) {
                if (limit != null) delay(300) // Wait for trim gestures before reopening a network stream.
                val result = analyzeAudio(source, limit)
                ensureActive()
                waves[source] = result
            }
            DisposableEffect(source) { onDispose { waves.remove(source) } }
        }
        for (request in requests.toList()) key(request) {
            val result = waves[request.source]
            if (result != null) LaunchedEffect(request) {
                if (!requests.remove(request) || document.readOnly) return@LaunchedEffect
                result.fold({ data ->
                    insert(request.target, AudioPlacement(request.source, start = request.time, length = data.duration.toFloat()))
                }, { HollowNotifications.info(animationText("audio_failed") + " " + it.message.orEmpty()) })
            }
        }
    }

    fun addMenu(owner: SceneAddress, time: Float): UiDropdownItem {
        return UiDropdownItem(animationText("audio_add"), children = choices(owner, time),
            childSearch = animationText("audio_search"))
    }

    fun choices(owner: SceneAddress, time: Float) = soundCandidates(IdeInspectorHost).map { path ->
        UiDropdownItem(path) { add(owner, SoundSource.parse(path), time) }
    }

    fun add(target: SceneAddress, source: SoundSource, at: Float) {
        if (document.readOnly) return
        val start = at.coerceAtLeast(0f)
        when (source) {
            is MediaSource.Url -> insert(target, AudioPlacement(source, start = start,
                length = (asset.duration - start).coerceAtLeast(0.01f)))
            is MediaSource -> requests.add(Request(target, source, start))
            is SoundSource.Event -> insert(target, AudioPlacement(source, start = start))
        }
    }

    fun insert(target: SceneAddress, clip: AudioPlacement) {
        edit { it.withSound(AnimationAudioTrack(target), clip) }
        select(clip.id)
    }

    fun select(id: String) {
        val track = asset.locateSound(id)?.track ?: return
        val lane = byTarget[track.target] ?: return
        lane.isListed = true
        timeline.selectSegment(lane, lane.segments.firstOrNull { it.id == id })
    }

    fun edit(merge: String? = null, block: (AnimationAsset) -> AnimationAsset) {
        if (document.readOnly) return
        document.edit(mergeKey = merge, label = UndoLabel(animationKey("audio_edit")), change = block)
        session.sync()
    }

    fun editClip(id: String, merge: String? = null, change: (AudioPlacement) -> AudioPlacement) = edit(merge) { data ->
        val tracks = data.audio.map { track ->
            track.copy(clips = track.clips.map { if (it.id == id) change(it) else it })
        }
        data.copy(audio = tracks, duration = maxOf(data.duration, tracks.flatMap { it.clips }.maxOfOrNull { it.end } ?: 0f))
    }

    fun split(id: String, at: Float) = edit { data ->
        data.copy(audio = data.audio.map { track ->
            track.copy(clips = track.clips.flatMap { if (it.id == id) it.split(at) else listOf(it) })
        })
    }

    fun volumeTracks(add: (SceneAddress, AudioPlacement) -> Unit) {
        for (track in asset.audio) for (clip in track.clips) if (clip.volumeCurve.isNotEmpty()) add(track.target, clip)
    }

    private fun syncOwners() {
        val owners = linkedSetOf(SceneAddress.self(), reserved)
        asset.audio.mapTo(owners) { it.target }
        byTarget.forEach { (owner, lane) -> if (lane.isPinned) owners.add(owner) }
        mute.keys.retainAll(owners)
        solo.keys.retainAll(owners)
        for (owner in byTarget.keys.toList()) if (owner !in owners) {
            val removed = byTarget.remove(owner)
            if (timeline.selectedLane === removed) timeline.clearSelection()
            timeline.lanes.remove(removed)
        }
        for (owner in owners) {
            val lane = byTarget.getOrPut(owner) { lane(owner).also { timeline.lanes.add(it) } }
            lane.nameState = listOfNotNull(animationText("audio"), label(owner).takeUnless { owner.isSelfRoot }).joinToString(" / ")
        }
    }

    fun refresh() {
        syncOwners()
        lanes.forEach { it.segments.clear() }
        for (track in asset.audio) {
            val lane = byTarget.getValue(track.target)
            for (clip in track.clips) {
                lane.segments.add(TimelineSegment(
                    clip.id, clip.start, clip.length ?: 0f, clip.title(), Color("55CBB4"),
                    clip.playback.fadeIn, clip.playback.fadeOut, fades = clip.length != null,
                    row = clip.row, trimIn = clip.trimIn, speed = clip.playback.pitch, point = clip.length == null,
                ))
            }
        }
        session.listing.applyListing()
    }

    fun label(address: SceneAddress): String {
        val actor = address.owner?.let { session.actorLabels[it] ?: it.toString() }
        return (listOfNotNull(actor) + address.path).joinToString(" / ").ifEmpty { animationText("audio_root") }
    }

    private fun lane(owner: SceneAddress) = SegmentLane("audio|${owner.storageKey()}", "", arranged = true).apply {
        crossfades = false
        selectable = true
        headerControls = { AudioLaneControls(session, owner) }
        waveform = { segment ->
            val clip = asset.locateSound(segment.id)?.clip
            clip?.let { wave(it.source)?.getOrNull() }?.let {
                SegmentWaveform(it.peaks, it.duration, clip.loopLength, clip.phase)
            }
        }
        onSelect = { segment -> session.onPick?.invoke(segment?.let { AnimationPick.Audio(it.id) }) }
        onEdit = { segment -> editClip(segment.id) { it.edited(segment) } }
        menu = { time, segment ->
            val clip = segment?.let { asset.locateSound(it.id)?.clip }
            val others = byTarget.keys.filter { it != owner }
            if (clip == null) listOf(addMenu(owner, time)) else listOfNotNull(
                if (others.isEmpty()) null else UiDropdownItem(animationText("audio_move"), children = others.map { target ->
                    UiDropdownItem(label(target)) {
                        edit { it.moveSound(clip.id, target) }
                        select(clip.id)
                    }
                }),
                UiDropdownItem(animationText("audio_split"), enabled = clip.source is MediaSource &&
                    time > clip.start && time < clip.end) { split(clip.id, time) },
                UiDropdownItem(animationText("audio_delete")) { edit { it.withoutSounds(setOf(clip.id)) } },
            )
        }
    }
}
