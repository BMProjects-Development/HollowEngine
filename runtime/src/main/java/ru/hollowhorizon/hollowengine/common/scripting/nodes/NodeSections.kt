package ru.hollowhorizon.hollowengine.common.scripting.nodes

import net.minecraft.nbt.CompoundTag

/** Script sections survive a pause. Addons registered by ScriptStartedEvent own one activation. */
internal class NodeSections {
    private val permanent = linkedMapOf<String, NodeSection>()
    private val active = linkedMapOf<String, NodeSection>()
    private var paused = CompoundTag()
    private var registering = false

    fun add(key: String, section: NodeSection) {
        require(key !in permanent && key !in active) { "Duplicate node section '$key'" }
        val entries = if (registering) active else permanent
        entries[key] = section
    }

    fun activate(initial: CompoundTag?, announce: () -> Unit) {
        check(!registering && active.isEmpty())
        registering = true
        try {
            announce()
        } finally {
            registering = false
        }
        if (initial != null) permanent.restore(initial)
        active.restore(initial ?: paused)
        paused = CompoundTag()
    }

    fun pause() {
        if (active.isEmpty()) return
        try {
            active.saveInto(paused)
        } finally {
            active.clear()
        }
    }

    fun save(): CompoundTag = paused.copy().also {
        permanent.saveInto(it)
        active.saveInto(it)
    }

    private fun Map<String, NodeSection>.restore(saved: CompoundTag) {
        for ((key, section) in this) saved.get(key)?.let(section::load)
    }

    private fun Map<String, NodeSection>.saveInto(tag: CompoundTag) {
        for ((key, section) in this) section.save()?.let { tag.put(key, it) }
    }
}
