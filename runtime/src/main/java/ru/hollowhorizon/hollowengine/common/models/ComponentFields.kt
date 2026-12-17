package ru.hollowhorizon.hollowengine.common.models

import ru.hollowhorizon.hollowengine.api.schema.ComponentSchema
import ru.hollowhorizon.hollowengine.api.schema.GeneratedAccess
import ru.hollowhorizon.hollowengine.api.schema.GeneratedData
import ru.hollowhorizon.hollowengine.api.schema.setLocal
import ru.hollowhorizon.hollowengine.common.scene.Component
import ru.hollowhorizon.hollowengine.common.scene.cloneConfig
import ru.hollowhorizon.hollowengine.common.animation.AnimCurve
import ru.hollowhorizon.hollowengine.common.animation.PropertyAnimationTrack
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.vfx.*

object ComponentFields {
    /** Synthetic property name used by [PropertyAnimationTrack] to animate any component's enabled flag. */
    const val ENABLED_PROPERTY = "\$enabled"

    /** Evaluates a component's [ENABLED_PROPERTY] track at [time] using stepped sampling (`>= 0.5f` is enabled). */
    fun evaluateEnabled(track: PropertyAnimationTrack, time: Float, fallback: Boolean): Boolean {
        val curve = track.curves.firstOrNull { it.channel == 0 && it.visible }?.keys?.takeIf { it.isNotEmpty() }
            ?: return fallback
        return AnimCurve(curve).valueAt(time, if (fallback) 1f else 0f, stepped = true) >= 0.5f
    }

    /** What kind of value a field holds, as a timeline keys it. */
    enum class Kind { NUMBER, TOGGLE, VECTOR, COLOR }

    /** One field of a component an animation can drive, with what it holds now. */
    class Field(val name: String, val kind: Kind, val values: FloatArray)

    internal fun fieldName(spec: Any, stored: String): String =
        if (spec is Decal) stored.removePrefix("decal.") else stored

    private fun numbers(value: Any?): FloatArray? = when (value) {
        is Number -> floatArrayOf(value.toFloat())
        is Boolean -> floatArrayOf(if (value) 1f else 0f)
        is Vec3f -> floatArrayOf(value.x, value.y, value.z)
        is Color -> floatArrayOf(value.r, value.g, value.b, value.a)
        is AnimationExpression -> floatArrayOf(value.source.toFloatOrNull() ?: 0f)
        is VfxValue -> floatArrayOf(value.constantOr(0f))
        is VfxVec3Value -> value.constants()
        is VfxColorValue -> value.constants()
        is VfxUniformValue.Scalar -> numbers(value.value)
        is VfxUniformValue.Vector -> numbers(value.value)
        is VfxUniformValue.Color -> numbers(value.value)
        else -> null
    }

    private fun sampled(old: Any?, v: FloatArray, mask: Int): Any? {
        fun channel(i: Int, original: VfxValue) =
            if (mask and (1 shl i) == 0) original else VfxValue.of(v[i])

        return when (old) {
            is Float -> v[0]
            is Double -> v[0].toDouble()
            is Int -> v[0].toInt()
            is Long -> v[0].toLong()
            is Short -> v[0].toInt().toShort()
            is Byte -> v[0].toInt().toByte()
            is Boolean -> v[0] >= 0.5f
            is Vec3f -> Vec3f(v[0], v[1], v[2])
            is Color -> Color(v[0], v[1], v[2], v[3])
            is AnimationExpression -> AnimationExpression(v[0].toString())
            is VfxValue -> VfxValue.of(v[0])
            is VfxVec3Value -> VfxVec3Value(channel(0, old.x), channel(1, old.y), channel(2, old.z))
            is VfxColorValue.Channels -> VfxColorValue.Channels(
                channel(0, old.r), channel(1, old.g), channel(2, old.b), channel(3, old.a),
            )
            is VfxColorValue -> VfxColorValue.Solid(Color(v[0], v[1], v[2], v[3]))
            is VfxUniformValue.Scalar -> VfxUniformValue.Scalar(VfxValue.of(v[0]))
            is VfxUniformValue.Vector -> VfxUniformValue.Vector(sampled(old.value, v, mask) as VfxVec3Value)
            is VfxUniformValue.Color -> VfxUniformValue.Color(sampled(old.value, v, mask) as VfxColorValue)
            else -> old
        }
    }

    fun animatable(spec: Any): List<Field> = buildList {
        if (spec !is AnimatorComponent) collect(spec, "", this)
    }

    private fun collect(value: Any?, path: String, result: MutableList<Field>) {
        val values = numbers(value)
        if (values != null) {
            val kind = when {
                value is Boolean -> Kind.TOGGLE
                values.size == 4 -> Kind.COLOR
                values.size == 3 -> Kind.VECTOR
                else -> Kind.NUMBER
            }
            result += Field(path, kind, values)
        } else when (value) {
            is GeneratedAccess -> for (field in checkNotNull(ComponentSchema.of(value)).configuration) {
                if (field.animatable) collect(value.heRead(field.index), join(path, field.key), result)
            }
            is Map<*, *> -> for ((key, entry) in value) {
                val segment = mapSegment(key, entry) ?: continue
                collect(entry, join(path, segment), result)
            }
            is List<*> -> value.forEachIndexed { index, item -> collect(item, join(path, index.toString()), result) }
        }
    }

    /** Names survive reordering. Include vector arity so a changed declaration cannot reuse old channels. */
    internal fun mapSegment(key: Any?, entry: Any?): String? {
        if (key !is String || key.isEmpty()) return null
        val escaped = key.replace("%", "%25").replace(".", "%2E").replace("#", "%23")
        return when (entry) {
            is Number -> escaped
            is List<*> if entry.all { it is Number } -> "$escaped#${entry.size}"
            else -> null
        }
    }

    private fun Map<*, *>.parameter(segment: String): String? {
        val key = segment.substringBefore('#').replace("%23", "#").replace("%2E", ".").replace("%25", "%")
        return key.takeIf { mapSegment(it, this[it]) == segment }
    }

    private fun join(path: String, key: String) = if (path.isEmpty()) key else "$path.$key"

    private fun at(root: Any, keys: List<String>): Any? {
        var node: Any? = root
        for (key in keys) {
            node = when (val current = node) {
                is GeneratedAccess -> current.heRead(ComponentSchema.of(current)?.get(key)?.index ?: return null)
                is Map<*, *> -> current[current.parameter(key) ?: return null]
                is List<*> -> current.getOrNull(key.toIntOrNull() ?: return null)
                else -> return null
            }
        }
        return node
    }

    fun read(spec: Any, property: String): FloatArray? = numbers(at(spec, fieldName(spec, property).split('.')))

    /** Immutable configuration rebuilds only the addressed branch. Live fields use the generated setter. */
    private fun replace(node: Any?, keys: List<String>, depth: Int, value: Any?): Any? {
        if (depth == keys.size) return value
        val key = keys[depth]
        return when (node) {
            is GeneratedAccess -> {
                val index = ComponentSchema.of(node)?.get(key)?.index ?: return node
                val old = node.heRead(index)
                val next = replace(old, keys, depth + 1, value)
                if (old == next) node
                else if (node is GeneratedData) node.heCopy { if (it == index) next else node.heRead(it) }
                else node.also { it.setLocal(index, next) }
            }
            is Map<*, *> -> {
                val name = node.parameter(key) ?: return node
                val next = replace(node[name], keys, depth + 1, value)
                if (node[name] == next) node else node.toMutableMap().also { it[name] = next }
            }
            is List<*> -> {
                val index = key.toIntOrNull()?.takeIf { it in node.indices } ?: return node
                val next = replace(node[index], keys, depth + 1, value)
                if (node[index] == next) node else node.toMutableList().also { it[index] = next }
            }
            else -> node
        }
    }

    internal fun restoreNested(initial: Any, current: Any, paths: Collection<String>): Any {
        var result = current
        for (path in paths) {
            val keys = path.split('.')
            val original = at(initial, keys) ?: continue
            result = replace(result, keys, 0, original) ?: continue
        }
        return result
    }

    private fun preview(spec: Any): Any = if (spec is Component) spec.cloneConfig() else spec

    fun drive(spec: Any, property: String, time: Float, track: PropertyAnimationTrack, weight: Float): Any? =
        applyTrack(preview(spec), property, time, track, weight)

    internal fun applyTrack(
        spec: Any, property: String, time: Float, track: PropertyAnimationTrack, weight: Float,
        initial: ((String) -> Any?)? = null,
    ): Any? {
        if (weight <= 0f) return spec
        val name = fieldName(spec, property)
        val keys = name.split('.')
        val current = at(spec, keys) ?: return null
        if (track.curves.none { it.visible && it.keys.isNotEmpty() }) return spec
        val base = initial?.invoke(name)
        val source = when {
            base == null || weight >= 1f -> current
            keys.size == 1 -> base
            else -> at(base, keys.drop(1)) ?: current
        }
        val v = numbers(source) ?: return null
        var mask = 0
        for (curve in track.curves) {
            val i = curve.channel
            if (i !in v.indices || !curve.visible || curve.keys.isEmpty()) continue
            val target = AnimCurve(curve.keys).valueAt(time, v[i], stepped = source is Boolean)
            v[i] = if (weight >= 1f) target else v[i] + (target - v[i]) * weight
            mask = mask or (1 shl i)
        }
        return if (mask == 0) spec else replace(spec, keys, 0, sampled(source, v, mask))
    }

    fun driveAll(spec: Any, tracks: List<PropertyAnimationTrack>, time: Float, weight: Float): Any =
        if (tracks.isEmpty()) spec else applyTracks(preview(spec), tracks, time, weight)

    private fun applyTracks(
        spec: Any, tracks: List<PropertyAnimationTrack>, time: Float, weight: Float,
    ): Any = tracks.fold(spec) { current, track ->
        applyTrack(current, track.property, time, track, weight) ?: current
    }

    fun changed(before: Any, after: Any): List<String> = buildList { diff(before, after, "", this) }

    private fun diff(a: Any?, b: Any?, path: String, changes: MutableList<String>) {
        if (a == b) return
        when (a) {
            is GeneratedAccess if b is GeneratedAccess && a.javaClass == b.javaClass -> {
                for (field in checkNotNull(ComponentSchema.of(a)).configuration) {
                    diff(a.heRead(field.index), b.heRead(field.index), join(path, field.key), changes)
                }
            }

            is Map<*, *> if b is Map<*, *> && a.keys == b.keys && a.all { (key, entry) ->
                mapSegment(key, entry)?.let { it == mapSegment(key, b[key]) } == true
            } -> for ((key, entry) in a) diff(entry, b[key], join(path, checkNotNull(mapSegment(key, entry))), changes)

            is List<*> if b is List<*> && a.size == b.size ->
                for (i in a.indices) diff(a[i], b[i], join(path, i.toString()), changes)

            else -> changes += path
        }
    }

    fun copy(from: Any, into: Any, names: Collection<String>): Any? {
        if (from.javaClass != into.javaClass) return null
        if (names.isEmpty()) return into
        var result = preview(into)
        for (name in names) {
            if (name.isEmpty()) return from
            val keys = name.split('.')
            result = replace(result, keys, 0, at(from, keys)) ?: return null
        }
        return result
    }
}
