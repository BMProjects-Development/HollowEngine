package ru.hollowhorizon.hollowengine.common.models

import ru.hollowhorizon.hollowengine.api.schema.GeneratedAccess
import ru.hollowhorizon.hollowengine.api.schema.GeneratedComponentConfig
import ru.hollowhorizon.hollowengine.api.schema.SchemaField
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.scene.Component
import ru.hollowhorizon.hollowengine.common.scene.ComponentEntry
import ru.hollowhorizon.hollowengine.common.scene.ComponentConfig
import ru.hollowhorizon.hollowengine.common.scene.componentClass
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.cloneConfig
import ru.hollowhorizon.hollowengine.common.scene.pose.poseEngineOrNull
import ru.hollowhorizon.hollowengine.common.utils.Color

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
    enum class Kind { NUMBER, TOGGLE, VECTOR, COLOR, DISCRETE }

    /** One field of a component an animation can drive, with what it holds now. */
    class Field(
        val name: String, val kind: Kind, val values: FloatArray,
        val discrete: DiscreteValue? = null, val schema: SchemaField? = null,
        val type: AnimationValueType<*>, val current: Any,
    )

    internal fun fieldName(spec: Any, stored: String): String =
        if (Decal::class.java.isAssignableFrom(spec.componentClass)) stored.removePrefix("decal.") else stored

    private class ColorChannel(val read: (Color) -> Float, val write: (Color, Float) -> Color)

    private val colorChannels = mapOf(
        "red" to ColorChannel(Color::r) { color, value -> color.copy(r = value) },
        "green" to ColorChannel(Color::g) { color, value -> color.copy(g = value) },
        "blue" to ColorChannel(Color::b) { color, value -> color.copy(b = value) },
        "alpha" to ColorChannel(Color::a) { color, value -> color.copy(a = value) },
    )

    /** Resolves a stored scalar path when only the parent field's type is available. */
    fun legacyChannelType(parentType: String, channel: String): String? {
        if (channel !in colorChannels || AnimationValueTypes.byId(parentType)?.type != Color::class) return null
        return AnimationValueTypes.byClass(Float::class)?.id
    }

    private fun numbers(value: Any?): FloatArray? {
        val type = AnimationValueTypes.of(value) as? NumericType<*> ?: return null
        return type.channels(requireNotNull(value))
    }

    fun animatable(spec: Any): List<Field> = buildList {
        if (!AnimatorComponent::class.java.isAssignableFrom(spec.componentClass)) collect(spec, "", this)
    }

    /** Only expose old scalar channels when an existing track still uses them. */
    fun animatable(spec: Any, stored: Set<String>): List<Field> {
        val fields = animatable(spec)
        if (stored.isEmpty()) return fields
        return buildList {
            for (field in fields) {
                add(field)
                legacyChannels(field).filterTo(this) { it.name in stored }
            }
        }
    }

    /** Scalar paths in the same RGBA order as the color animation type. */
    internal fun legacyChannels(field: Field): List<Field> {
        val color = field.current as? Color ?: return emptyList()
        return buildList {
            for ((key, channel) in colorChannels) collect(channel.read(color), join(field.name, key), this)
        }
    }

    private fun collect(value: Any?, path: String, result: MutableList<Field>, schema: SchemaField? = null) {
        if (value == null) return
        when (val type = AnimationValueTypes.of(value)) {
            is NumericType<*> -> result += Field(path, type.kind, type.channels(value), type = type, current = value)
            is DiscreteType<*> -> {
                val step = type.encode(value, schema) ?: return
                result += Field(path, Kind.DISCRETE, floatArrayOf(), step, schema, type, value)
            }
            else -> collectChildren(value, path, result)
        }
    }

    private fun collectChildren(value: Any?, path: String, result: MutableList<Field>) {
        when (value) {
            is ComponentConfig, is GeneratedAccess -> for (field in value.animationFields()) {
                if (!field.animatable) continue
                collect(value.animationValue(field), join(path, field.key), result, field)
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
            is Number, is Color -> escaped
            is List<*> if entry.all { it is Number } -> "$escaped#${entry.size}"
            else -> escaped.takeIf { AnimationValueTypes.of(entry) is DiscreteType<*> }
        }
    }

    private fun Map<*, *>.parameter(segment: String): String? {
        val key = segment.substringBefore('#').replace("%23", "#").replace("%2E", ".").replace("%25", "%")
        return key.takeIf { mapSegment(it, this[it]) == segment }
    }

    private fun join(path: String, key: String) = if (path.isEmpty()) key else "$path.$key"

    private fun at(root: Any, keys: List<String>, animated: Boolean = false): Any? {
        var node: Any? = root
        for (key in keys) {
            node = when (val current = node) {
                is ComponentConfig, is GeneratedAccess -> {
                    val field = current.animationSchema()?.get(key) ?: return null
                    if (animated && !field.animatable) return null
                    current.animationValue(field)
                }
                is Map<*, *> -> current[current.parameter(key) ?: return null]
                is List<*> -> current.getOrNull(key.toIntOrNull() ?: return null)
                is Color -> colorChannels[key]?.let { it.read(current) }
                else -> return null
            }
        }
        return node
    }

    fun read(spec: Any, property: String): FloatArray? = numbers(at(spec, fieldName(spec, property).split('.')))

    fun readDiscrete(spec: Any, property: String): DiscreteValue? {
        val keys = fieldName(spec, property).split('.')
        val owner = at(spec, keys.dropLast(1), animated = true) ?: return null
        val field = owner.animationSchema()?.get(keys.last())
        val value = at(owner, listOf(keys.last()), animated = true) ?: return null
        return AnimationValueTypes.discrete(value, field)
    }

    /** Changes of shape, such as an image fill becoming a gradient, belong to the component. */
    fun keyableChanges(before: Any, after: Any): Set<String> = animatable(before).mapNotNullTo(hashSetOf()) { field ->
        val step = field.discrete
        if (step == null || readDiscrete(after, field.name)?.let(step::accepts) == true) field.name else null
    }

    /** Immutable configuration rebuilds only the addressed branch. Live fields use the generated setter. */
    private fun replace(node: Any?, keys: List<String>, depth: Int, value: Any?): Any? {
        if (depth == keys.size) return value
        val key = keys[depth]
        return when (node) {
            is ComponentConfig, is GeneratedAccess -> {
                val field = node.animationSchema()?.get(key) ?: return node
                val old = node.animationValue(field)
                val next = replace(old, keys, depth + 1, value)
                if (old == next) node else node.writeAnimationValue(field, next)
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
            is Color if depth == keys.lastIndex && value is Float -> colorChannels[key]?.let { it.write(node, value) } ?: node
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

    /** A configuration copy can carry sampled channels alongside an authored edit. */
    internal fun rebase(
        initial: Any?, edited: List<String>, before: Any?, after: Any?, sampled: Collection<String>,
    ): Any? {
        var result = replace(initial, edited, 0, after)
        if (initial == null || before == null || after == null) return result
        for (path in sampled) {
            val keys = if (path.isEmpty()) emptyList() else path.split('.')
            if (keys.take(edited.size) != edited) continue
            val tail = keys.drop(edited.size)
            val original = at(initial, keys) ?: continue
            val old = at(before, tail) ?: continue
            val next = at(after, tail) ?: continue
            val authored = if (old == next) original else {
                val type = AnimationValueTypes.of(next) as? NumericType<*> ?: continue
                if (!type.type.isInstance(original) || !type.type.isInstance(old)) continue
                val previous = type.channels(old)
                val current = type.channels(next)
                if (previous.size != current.size || current.size < 2) continue
                var mask = 0
                for (i in current.indices) if (previous[i] != current[i]) mask = mask or (1 shl i)
                type.drivenBase(original, next, mask)
            }
            result = replace(result, keys, 0, authored)
        }
        return result
    }

    private fun preview(spec: Any): Any = when {
        spec !is Component -> spec
        spec is GeneratedComponentConfig -> spec.cloneConfig()
        else -> ComponentConfig.snapshot(spec)
    }

    fun drive(spec: Any, property: String, time: Float, track: PropertyAnimationTrack, weight: Float): Any? =
        applyTrack(preview(spec), property, time, track, weight)

    /** Resolved once when binding a driver. The source value may be replaced by animation every frame. */
    internal class Channel(name: String, private val index: Int, private val type: NumericType<*>) {
        private val keys = name.split('.')
        private val tail = keys.drop(1)

        private fun readAt(value: Any?) = value?.takeIf(type.type::isInstance)?.let(type::channels)?.getOrNull(index)

        fun read(spec: Any) = readAt(at(spec, keys))

        fun initial(field: Any) = readAt(at(field, tail))

        fun restore(spec: GeneratedAccess, field: Any, values: Map<Int, Float>) {
            var next = at(field, tail)?.takeIf(type.type::isInstance) ?: return
            for ((channel, value) in values) next = type.replaceChannel(next, channel, value) ?: return
            replace(spec, keys, 0, next)
        }

        fun write(spec: GeneratedAccess, value: Float, retain: () -> Unit): Boolean {
            val current = at(spec, keys)?.takeIf(type.type::isInstance) ?: return false
            val next = type.replaceChannel(current, index, value) ?: return false
            retain()
            if (next != current) replace(spec, keys, 0, next)
            return true
        }
    }

    internal fun transition(
        spec: Any, name: String, from: FloatArray, target: Any?, weight: Float, retain: (Int) -> Any?,
    ): Any {
        val keys = name.split('.')
        val current = at(spec, keys) ?: return spec
        val type = AnimationValueTypes.of(current) as? NumericType<*> ?: return spec
        if (type.kind == Kind.TOGGLE) return spec
        val index = spec.animationSchema()?.get(keys.first())?.index ?: return spec
        val initial = retain(index)
        val to = target ?: if (initial == null || keys.size == 1) initial else at(initial, keys.drop(1))
        if (to == null || !type.type.isInstance(to)) return spec
        return replace(spec, keys, 0, type.interpolate(from, to, weight)) ?: spec
    }

    internal fun applyTrack(
        spec: Any, property: String, time: Float, track: PropertyAnimationTrack, weight: Float,
        transition: TransitionFields? = null, entry: ComponentEntry? = null,
        initial: ((String) -> Any?)? = null,
    ): Any? {
        if (weight <= 0f) return spec
        val name = fieldName(spec, property)
        if (track.discrete.isNotEmpty()) {
            val step = track.discreteAt(time) ?: return spec
            return applyDiscrete(spec, name, step, initial = initial)
        }
        val keys = name.split('.')
        val current = at(spec, keys) ?: return null
        val type = AnimationValueTypes.of(current) as? NumericType<*> ?: return null
        if (track.valueType.isNotEmpty() && type.id != track.valueType) return null
        if (track.curves.none { it.visible && it.keys.isNotEmpty() }) return spec
        val base = initial?.invoke(name)
        val rest = when {
            base == null || weight >= 1f && track.curves.all { it.influence >= 1f } -> current
            keys.size == 1 -> base
            else -> at(base, keys.drop(1)) ?: current
        }
        if (!type.type.isInstance(rest)) return null
        val graph = if (base == null) null else entry?.owner?.scene?.poseEngineOrNull?.propertyDrivers
        val source = if (graph == null || entry == null) rest else {
            val index = spec.animationSchema()?.get(keys.first())?.index ?: return null
            val field = AnimationRestState.Field(entry, index, name.substringAfter('.', ""))
            type.drivenBase(rest, current, graph.channels(field))
        }
        if (transition != null && type.kind != Kind.TOGGLE) {
            transition.accumulate(checkNotNull(entry), name, current, type) { previous ->
                type.sample(if (base != null) source else previous, track, time, weight)
            }
            return spec
        }
        val next = type.sample(source, track, time, weight) ?: return spec
        return replace(spec, keys, 0, next)
    }

    internal fun applyDiscrete(
        spec: Any, name: String, value: DiscreteValue,
        sample: DiscreteSample? = null, scope: SceneObject? = null, initial: ((String) -> Any?)? = null,
    ): Any? {
        val keys = name.split('.')
        if (AnimatorComponent::class.java.isAssignableFrom(spec.componentClass)) return null
        val owner = at(spec, keys.dropLast(1), animated = true) ?: return null
        val field = owner.animationSchema()?.get(keys.last())
        val current = at(owner, listOf(keys.last()), animated = true) ?: return null
        val type = AnimationValueTypes.of(current) as? DiscreteType<*> ?: return null
        val bound = value.boundTo(type, field, current) ?: return null
        val codec = type.serializer(field, current) ?: return null
        val decoded = (if (sample == null) bound.decode(codec) else sample.read(bound, codec)) ?: return null
        if (!type.type.isInstance(decoded)) return null
        val node = (spec as? Component)?.ownerOrNull
        val next = if (node != null && scope != null) type.scoped(decoded, node, scope) else decoded
        if (node != null && next != current && !type.valid(node, next)) return null
        initial?.invoke(name)
        if (initial != null) AnimationFieldAdapters.of(spec)?.companions(name)?.forEach { initial(it) }
        return replace(spec, keys, 0, next)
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
        if (AnimationValueTypes.of(a) != null && AnimationValueTypes.of(b) != null) {
            changes += path
            return
        }
        when (a) {
            is ComponentConfig if b is ComponentConfig && a.type == b.type -> {
                for (field in a.animationFields(b)) {
                    val name = join(path, field.key)
                    val start = changes.size
                    if (field in b || field !in a) diff(a.animationValue(field), b.animationValue(field), name, changes)
                    if (changes.size == start && (field in a) != (field in b)) changes += name
                }
            }
            is GeneratedAccess if b is GeneratedAccess && a.javaClass == b.javaClass -> {
                for (field in a.animationFields(b)) {
                    diff(a.animationValue(field), b.animationValue(field), join(path, field.key), changes)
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
        if (from.componentClass != into.componentClass) return null
        if (names.isEmpty()) return into
        var result = preview(into)
        for (name in names) {
            if (name.isEmpty()) return from
            val keys = name.split('.')
            if (from is ComponentConfig && result is ComponentConfig && keys.size == 1) {
                val field = from.type.schema[name] ?: return null
                result = if (field in from) result.writeAnimationValue(field, from.animationValue(field)) else result.reset(field)
                continue
            }
            result = replace(result, keys, 0, at(from, keys)) ?: return null
        }
        return result
    }
}
