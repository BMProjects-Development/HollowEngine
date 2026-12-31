package ru.hollowhorizon.hollowengine.common.scene

import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import java.lang.ref.ReferenceQueue
import java.lang.ref.WeakReference
import java.util.concurrent.TimeUnit

/** Resource readers and the expiry worker share the index. Parsing never holds the index lock. */
internal class PrefabCache(private val retentionNanos: Long = TimeUnit.MINUTES.toNanos(5)) {
    private data class Key(val side: LogicalSide, val id: ResourceLocation)
    private class Entry(val key: Key, prefab: ScenePrefab, queue: ReferenceQueue<ScenePrefab>) :
        WeakReference<ScenePrefab>(prefab, queue) {
        var retained: ScenePrefab? = prefab
        var deadline = 0L
    }

    private val references = ReferenceQueue<ScenePrefab>()
    private val entries = HashMap<Key, Entry>()
    private val expiry = LinkedHashSet<Entry>()
    private var generation = 0L
    private var worker: Thread? = null

    fun get(side: LogicalSide, id: ResourceLocation, load: () -> ScenePrefab?): ScenePrefab? {
        val key = Key(side, id)
        while (true) {
            val version = synchronized(this) {
                lookup(key)?.let { return it }
                generation
            }
            val prefab = load()
            synchronized(this) {
                if (version == generation) {
                    lookup(key)?.let { return it }
                    if (prefab == null || prefab.pending) return prefab
                    entries[key] = Entry(key, prefab, references)
                    return lookup(key)
                }
            }
        }
    }

    private fun lookup(key: Key): ScenePrefab? {
        val entry = entries[key] ?: return null
        val value = entry.get() ?: return null
        entry.retained = value
        entry.deadline = System.nanoTime() + retentionNanos
        val sleeping = expiry.isEmpty()
        expiry.remove(entry)
        expiry.add(entry)
        if (worker == null) {
            worker = Thread(::expire, "HollowEngine prefab cache").apply {
                isDaemon = true
                start()
            }
        } else if (sleeping) worker?.interrupt()
        return value
    }

    @Synchronized
    fun invalidate(side: LogicalSide? = null, id: ResourceLocation? = null) {
        generation++
        if (side != null && id != null) {
            entries.remove(Key(side, id))?.let { expiry.remove(it) }
            return
        }
        entries.values.removeIf { entry ->
            val remove = (side == null || side == entry.key.side) && (id == null || id == entry.key.id)
            if (remove) expiry.remove(entry)
            remove
        }
        worker?.interrupt()
    }

    private fun expire() {
        while (true) {
            val timeout = synchronized(this) {
                if (entries.isEmpty()) {
                    worker = null
                    return
                }
                nextTimeout()
            }
            val collected = try {
                references.remove(timeout) as? Entry ?: continue
            } catch (_: InterruptedException) {
                continue
            }
            synchronized(this) { entries.remove(collected.key, collected) }
        }
    }

    private fun nextTimeout(): Long {
        val now = System.nanoTime()
        val iterator = expiry.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val remaining = entry.deadline - now
            if (remaining > 0) return TimeUnit.NANOSECONDS.toMillis(remaining).coerceAtLeast(1)
            entry.retained = null
            iterator.remove()
        }
        return 0
    }
}
