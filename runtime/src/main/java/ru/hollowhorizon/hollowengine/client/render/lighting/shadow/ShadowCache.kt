package ru.hollowhorizon.hollowengine.client.render.lighting.shadow

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.world.phys.Vec3
import org.joml.Vector3dc
import org.joml.Vector3f
import ru.hollowhorizon.hollowengine.client.render.lighting.SceneLight
import ru.hollowhorizon.hollowengine.common.scene.LightShadows
import ru.hollowhorizon.hollowengine.common.scene.LightSource
import kotlin.math.max

/** Dense particle indices and visible light indices both change during compaction. */
internal data class ShadowKey(val source: LightSource, val particlePath: Any?, val spawn: Long)

internal class ShadowRequest(val key: ShadowKey, val settings: LightShadows, val origin: Vec3, val range: Float) {
    var map: ShadowMap? = null
    var priority = 0f
    var resolution = 0
    var interval = 1
    var lightIndex = 0
    var pendingSince = 0L
}

internal class ShadowMap(request: ShadowRequest, light: SceneLight, val resolution: Int) {
    val origin = request.origin
    val range = request.range
    private val direction = Vector3f(light.direction)
    private val angle = light.outerCos
    val faces = ShadowGeometry.project(origin, range, direction, angle, resolution)
    var coverage = ShadowWindow.EMPTY
    var lastUpdate = -1L
    var selected = false

    /** A cadence may defer small motion. Large displacements and a new cone need a fresh projection. */
    fun canSample(request: ShadowRequest, light: SceneLight): Boolean {
        val tolerance = 0.05 * range
        if (range != request.range || origin.distanceToSqr(request.origin) > tolerance * tolerance) return false
        if (faces.size == 6) return ShadowGeometry.cube(light.outerCos)
        if (angle != light.outerCos) return false
        return direction.distanceSquared(light.direction) <= 0.0025f * (1f - angle * angle)
    }

    fun matches(request: ShadowRequest, light: SceneLight): Boolean =
        request.resolution == resolution && request.range == range && request.origin.distanceToSqr(origin) < 1e-10 &&
            (if (faces.size == 6) ShadowGeometry.cube(light.outerCos)
            else angle == light.outerCos && direction.equals(light.direction, 1e-6f))
}

/** A terrain upload only dirties maps that actually draw that section, even when it used to be empty. */
internal class ShadowCache(private val atlas: ShadowAtlas) {
    val pixelBudget get() = atlas.baseBudget
    private val dependencies = Long2ObjectOpenHashMap<MutableList<ShadowFace>>()
    private val entries = HashMap<ShadowKey, ShadowMap>()
    private var world: ClientLevel? = null
    private var window = ShadowWindow.EMPTY

    fun updateWindow(level: ClientLevel, eye: Vector3dc) {
        if (world !== level) {
            clear()
            world = level
        }
        val next = ShadowWindow.forView(level, eye)
        if (window == next) return
        window = next
        entries.values.forEach(::updateSections)
    }

    fun invalidate(section: Long) {
        dependencies[section]?.forEach { it.dirty = true }
    }

    fun find(key: ShadowKey) = entries[key]

    fun removeUnused() {
        val iterator = entries.values.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.selected) {
                entry.selected = false
            } else {
                iterator.remove()
                release(entry)
            }
        }
    }

    fun replace(request: ShadowRequest, light: SceneLight): ShadowMap? {
        entries.remove(request.key)?.let(::release)
        val entry = ShadowMap(request, light, request.resolution)
        for (face in entry.faces) {
            face.base = atlas.allocate(entry.resolution) ?: run {
                release(entry)
                return null
            }
        }
        updateSections(entry)
        entries[request.key] = entry
        return entry
    }

    private fun updateSections(entry: ShadowMap) {
        val previous = entry.coverage
        val next = window.clip(entry.origin, entry.range)
        if (previous == next) return
        entry.coverage = next
        if (previous !== ShadowWindow.EMPTY) {
            for (face in entry.faces) face.retain(next) { removeDependency(it, face) }
        }
        ShadowGeometry.sections(entry.origin, entry.range, next, previous) { key, x, y, z ->
            for (face in entry.faces) {
                if (face.include(key, x, y, z)) {
                    dependencies.computeIfAbsent(key) { ArrayList<ShadowFace>(1) }.add(face)
                }
            }
        }
    }

    private fun removeDependency(key: Long, face: ShadowFace) {
        val group = dependencies[key] ?: return
        group.remove(face)
        if (group.isEmpty()) dependencies.remove(key)
    }

    private fun release(entry: ShadowMap) {
        for (face in entry.faces) {
            face.live?.release()
            face.base?.release()
            for (i in 0 until face.sections.size) removeDependency(face.sections.getLong(i), face)
        }
    }

    fun clear() {
        entries.values.forEach(::release)
        entries.clear()
        dependencies.clear()
        window = ShadowWindow.EMPTY
        world = null
    }
}

/** Select resident maps separately from deciding which of them to refresh. */
internal class ShadowScheduler {
    private val queue = ArrayList<ShadowRequest>()
    private val pending = HashMap<ShadowKey, Long>()
    private val importance = compareByDescending<ShadowRequest> { it.priority }

    fun schedule(
        lights: List<SceneLight>, cache: ShadowCache, pixelsPerRadian: Float, now: Long, maxResolution: Int,
    ): List<ShadowRequest> {
        pending.clear()
        for (request in queue) if (request.map == null) pending[request.key] = request.pendingSince
        queue.clear()
        for (i in lights.indices) {
            val light = lights[i]
            val request = light.shadow ?: continue
            request.map = null
            request.lightIndex = i
            request.pendingSince = pending[request.key] ?: now
            val distance = light.position.length().coerceAtLeast(1f)
            val extent = request.range * pixelsPerRadian / distance
            val color = light.color
            val luminance = 0.2126f * color.x() + 0.7152f * color.y() + 0.0722f * color.z()
            val old = cache.find(request.key)
            request.priority = extent * extent * luminance * light.intensity * if (old != null) 1.25f else 1f
            request.resolution = resolution(extent, old?.resolution, maxResolution)
            request.interval = request.settings.updateInterval?.coerceAtLeast(1) ?: when {
                extent >= 128f -> 1
                extent >= 48f -> 2
                else -> 4
            }
            queue.add(request)
        }
        queue.sortWith(importance)
        var available = cache.pixelBudget
        var selected = 0
        for (i in queue.indices) {
            val request = queue[i]
            val light = lights[request.lightIndex]
            val faces = if (ShadowGeometry.cube(light.outerCos)) 6 else 1
            var size = request.resolution
            val fairShare = max(available / (queue.size - i), faces * ShadowAtlas.MIN_SIZE * ShadowAtlas.MIN_SIZE)
            while (size > ShadowAtlas.MIN_SIZE && size * size * faces > fairShare * 2) size /= 2
            val cost = size * size * faces
            if (cost > available) continue
            available -= cost
            request.resolution = size
            cache.find(request.key)?.selected = true
            queue[selected++] = request
        }
        queue.subList(selected, queue.size).clear()
        cache.removeUnused()
        return queue
    }

    private fun resolution(extent: Float, old: Int?, maximum: Int): Int {
        var size = maximum
        while (size > ShadowAtlas.MIN_SIZE) {
            val threshold = if (old != null && old >= size) size * 0.8f else size.toFloat()
            if (extent > threshold) break
            size /= 2
        }
        return size
    }

    fun clear() {
        queue.clear()
        pending.clear()
    }
}
