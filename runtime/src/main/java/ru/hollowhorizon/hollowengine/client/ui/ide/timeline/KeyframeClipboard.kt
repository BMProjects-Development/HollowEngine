package ru.hollowhorizon.hollowengine.client.ui.ide.timeline

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ru.hollowhorizon.hollowengine.common.animation.DiscreteValue

/** Editors that share this buffer exchange values without retaining the source document. */
internal class TimelineClipboard {
    var keys by mutableStateOf<KeyframeClipboard?>(null)
}

/** A lazy track can be checked while composing a menu and attached only on a successful paste. */
internal class PasteTrack(val property: AnimProperty<*>, val attach: (() -> Unit)? = null)

/** A snapshot of keyed channels. The editor may rebuild the tracks between copy and paste. */
internal class KeyframeClipboard private constructor(
    private val owner: Any,
    private val sources: List<Source>,
    private val first: Float,
    private val span: Float,
) {
    private data class Address(val property: String, val index: Int)
    private data class Format(
        val type: String,
        val size: Int,
        val sampling: ChannelSampling,
        val options: List<ChannelValueOption>,
        val discreteType: String?,
    )

    private class Track(val property: AnimProperty<*>, val index: Int, val attach: (() -> Unit)? = null) {
        val curve get() = property.curves[index]
        val address get() = Address(property.id, index)
        val format get() = Format(
            property.type.id, property.curves.size, curve.spec.sampling, curve.spec.valueOptions,
            (property.defaultValue as? DiscreteValue)?.typeId,
        )
    }

    private class Source(val address: Address, val format: Format, val keys: List<KeyframeState>)
    private class Transfer(val source: Source, val target: Track)

    private fun plan(timeline: TimelineController, destination: ChannelCurve?): List<Transfer>? {
        if (!timeline.canEditKeys() || (owner === timeline.clipboardOwner && span > timeline.workAreaEnd)) return null
        val tracks = timeline.tracks()
        val explicit = destination?.let { setOf(it) } ?: timeline.targetTracks.toSet()
        val selected = if (explicit.isEmpty()) timeline.selectedKeyframes.toSet() else emptySet()
        val targets = tracks.filter { it.curve in explicit || selected.isNotEmpty() && it.curve.keyframes.any(selected::contains) }
        if (explicit.isNotEmpty() && targets.size != explicit.size) return null

        val transfers = when {
            targets.isEmpty() -> {
                val byAddress = tracks.groupBy { it.address }
                val missing = sources.mapNotNullTo(mutableSetOf()) {
                    if (it.address in byAddress) null else it.address.property
                }
                val resolved = if (missing.isEmpty()) emptyMap() else timeline.resolvePasteTracks(missing)
                sources.map { source ->
                    val address = source.address
                    val target = byAddress[address]?.singleOrNull() ?: run {
                        val pending = resolved[address.property] ?: return null
                        if (address.index !in pending.property.curves.indices) return null
                        Track(pending.property, address.index, pending.attach)
                    }
                    Transfer(source, target)
                }
            }
            sources.size == 1 -> targets.map { Transfer(sources.single(), it) }
            targets.size == 1 && sources.all { it.address.property == sources.first().address.property } -> {
                val property = targets.single().property
                sources.map {
                    if (it.address.index !in property.curves.indices) return null
                    Transfer(it, Track(property, it.address.index))
                }
            }
            targets.size == sources.size -> {
                val byAddress = targets.associateBy { it.address }
                if (sources.all { it.address in byAddress }) {
                    sources.map { Transfer(it, byAddress.getValue(it.address)) }
                } else sources.zip(targets, ::Transfer)
            }
            else -> return null
        }
        if (transfers.mapTo(hashSetOf()) { it.target.curve }.size != transfers.size) return null
        if (transfers.any { it.source.format != it.target.format || timeline.isLocked(it.target.property) }) return null
        return transfers
    }

    fun canPaste(timeline: TimelineController, destination: ChannelCurve?) = plan(timeline, destination) != null

    fun paste(timeline: TimelineController, time: Float, destination: ChannelCurve?) {
        val transfers = plan(timeline, destination) ?: return
        val imported = owner !== timeline.clipboardOwner
        val start = if (imported) time.coerceAtLeast(0f) else time.coerceIn(0f, timeline.workAreaEnd - span)
        val pending = transfers.mapNotNull { it.target.attach }.distinct()
        pending.forEach { it() }
        if (pending.isNotEmpty() && transfers.any { timeline.isLocked(it.target.property) }) return
        timeline.edit(TimelineEdits.PASTE_KEYS) {
            if (imported) timeline.workAreaEnd = maxOf(timeline.workAreaEnd, start + span)
            val inserted = mutableListOf<Keyframe>()
            for (transfer in transfers) {
                val target = transfer.target
                val curve = target.curve
                val bounds = target.property.bounds(target.index)
                val copies = transfer.source.keys.map { state ->
                    state.toKeyframe().apply {
                        this.time = start + (state.time - first)
                        value = curve.spec.normalize(bounds.clamp(value))
                    }
                }
                curve.keyframes.removeAll { key ->
                    val index = copies.binarySearchBy(key.time - ChannelCurve.KEY_TIME_EPSILON) { it.time }
                    val next = if (index < 0) -index - 1 else index
                    next < copies.size && copies[next].time <= key.time + ChannelCurve.KEY_TIME_EPSILON
                }
                curve.keyframes.addAll(copies)
                curve.sort()
                inserted.addAll(copies)
            }
            timeline.select(inserted, additive = false)
            timeline.targetTracks.addAll(transfers.map { it.target.curve })
        }
    }

    companion object {
        private fun TimelineController.tracks() = allProperties().flatMap { property ->
            property.curves.indices.map { Track(property, it) }
        }

        fun copy(timeline: TimelineController): KeyframeClipboard? {
            val picked = timeline.selectedKeyframes.toSet()
            if (picked.isEmpty()) return null
            val sources = timeline.tracks().mapNotNull { track ->
                val keys = track.curve.keyframes.filter(picked::contains).sortedBy { it.time }
                if (keys.isEmpty()) null else Source(track.address, track.format, keys.map(KeyframeState::of))
            }
            if (sources.sumOf { it.keys.size } != picked.size) return null
            val first = picked.minOf { it.time }
            return KeyframeClipboard(timeline.clipboardOwner, sources, first, picked.maxOf { it.time } - first)
        }
    }
}
