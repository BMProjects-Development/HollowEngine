package ru.hollowhorizon.hollowengine.common.models

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PolymorphicKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.elementDescriptors
import kotlinx.serialization.descriptors.getPolymorphicDescriptors
import kotlinx.serialization.json.*
import ru.hollowhorizon.hollowengine.api.schema.GeneratedAccess
import ru.hollowhorizon.hollowengine.api.schema.SchemaPath
import ru.hollowhorizon.hollowengine.common.animation.AnimCurve
import ru.hollowhorizon.hollowengine.common.animation.AnimationFormat
import ru.hollowhorizon.hollowengine.common.animation.PropertyAnimationTrack
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorHidden
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorNotAnimated
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.utils.nbt.TagModuleRevision
import java.util.WeakHashMap

/**
 * The fields of a scene component as numbers, found by name in the component as it is stored, so any registered
 * component (including addon components) can be animated without extra declarations: a number, a flag, a vector,
 * a color, a VFX value/color, or an expression holding a constant number.
 */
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

    private class CachedTree(val revision: Int, val tree: JsonObject)

    private val treeCache = WeakHashMap<Any, CachedTree>()

    /** The numbers [property] of [spec] holds, or null when it is no such field or holds no plain numbers. */
    fun read(spec: Any, property: String): FloatArray? {
        val name = fieldName(spec, property)
        if (spec is GeneratedAccess) {
            scalar(SchemaPath.resolve(spec, name.split('.'))?.read(spec))?.let { return floatArrayOf(it) }
        }
        return tree(spec)?.at(name)?.numbers()
    }

    private fun scalar(value: Any?): Float? = when (value) {
        is Float -> value
        is Boolean -> if (value) 1f else 0f
        else -> null
    }

    private fun driveScalar(
        spec: Any, property: String, track: PropertyAnimationTrack, time: Float, weight: Float,
    ): Any? {
        if (spec !is GeneratedAccess) return null
        val name = fieldName(spec, property)
        val cached = track.resolvedProperty
        val path = if (cached != null && cached.first == name && cached.second.matches(spec)) cached.second
        else SchemaPath.resolve(spec, name.split('.'))?.also { track.resolvedProperty = name to it } ?: return null
        val source = path.read(spec)
        val start = scalar(source) ?: return null
        val keys = track.curves.firstOrNull { it.channel == 0 && it.visible }?.keys
        if (keys.isNullOrEmpty() || weight <= 0f) return spec
        val target = AnimCurve(keys).valueAt(time)
        val mixed = if (weight >= 1f) target else start + (target - start) * weight
        val next = if (source is Boolean) mixed >= 0.5f else mixed
        if (source == next) return spec
        return try {
            path.replace(spec, next)
        } catch (_: IllegalArgumentException) {
            // A constructor may validate several properties together. Retry as a single batch.
            null
        }
    }

    internal fun fieldName(spec: Any, stored: String): String =
        if (spec is Decal) stored.removePrefix("decal.") else stored

    /**
     * Every field of [spec] an animation can drive, as it is stored; its id and kind are never among them. Fields of
     * nested objects and lists are named by their path, as `playback.volume` or `playback.filters.0.cutoff`.
     */
    fun animatable(spec: Any): List<Field> {
        if (spec is AnimatorComponent) return emptyList()
        val tree = tree(spec) ?: return emptyList()
        val descriptor = serializerOf(spec)?.descriptor
        return buildList { collect(tree, descriptor, "", this) }
    }

    /** The animatable fields of [value], what [descriptor] says of it, into [into], each named after [prefix]. */
    @OptIn(ExperimentalSerializationApi::class)
    private fun collect(value: JsonObject, descriptor: SerialDescriptor?, prefix: String, into: MutableList<Field>) {
        value.forEach { (name, element) ->
            if (name == TYPE || (name == ID && prefix.isEmpty())) return@forEach
            val index = descriptor?.getElementIndex(name)?.takeIf { it >= 0 }
            if (descriptor != null && index == null) return@forEach
            if (index != null && descriptor.getElementAnnotations(index).any { it is EditorNotAnimated || it is EditorHidden }) {
                return@forEach
            }
            val path = prefix + name
            field(path, element)?.let { into += it; return@forEach }
            descend(element, index?.let { descriptor.getElementDescriptor(it) }, "$path.", into)
        }
    }

    @OptIn(ExperimentalSerializationApi::class)
    private fun descend(element: JsonElement, descriptor: SerialDescriptor?, prefix: String, into: MutableList<Field>) {
        when (element) {
            is JsonObject -> collect(element, descriptor?.let { concrete(it, element) }, prefix, into)
            is JsonArray -> element.forEachIndexed { index, item ->
                descend(item, descriptor?.takeIf { it.elementsCount > 0 }?.getElementDescriptor(0), "$prefix$index.", into)
            }
            else -> Unit
        }
    }

    /** What [descriptor] is for [value]: the class it names by its type, when it is one of several. */
    @OptIn(ExperimentalSerializationApi::class)
    private fun concrete(descriptor: SerialDescriptor, value: JsonObject): SerialDescriptor? {
        if (descriptor.kind !is PolymorphicKind) return descriptor
        val type = (value[TYPE] as? JsonPrimitive)?.contentOrNull ?: return null
        val candidates = if (descriptor.kind == PolymorphicKind.OPEN) {
            AnimationFormat.fields.serializersModule.getPolymorphicDescriptors(descriptor)
        } else if (descriptor.elementsCount > 1) {
            descriptor.getElementDescriptor(1).elementDescriptors.toList()
        } else emptyList()
        return candidates.firstOrNull { it.serialName == type }
    }

    private fun field(name: String, value: JsonElement): Field? {
        val numbers = value.numbers() ?: floatArrayOf(0f).takeIf { value is JsonObject && value.keys == setOf(SOURCE) }
        ?: return null
        val kind = when {
            value is JsonPrimitive && value.booleanOrNull != null && !value.isString -> Kind.TOGGLE
            numbers.size == 4 && value.isColorLike() -> Kind.COLOR
            numbers.size == 3 -> Kind.VECTOR
            numbers.size == 1 -> Kind.NUMBER
            else -> return null
        }
        return Field(name, kind, numbers)
    }

    /**
     * [spec] with [property] set to what [track] reads at [time], mixed by [weight] from what is authored.
     * Null when it has no such field or the result does not read back as that kind of component.
     */
    fun drive(
        spec: Any,
        property: String,
        time: Float,
        track: PropertyAnimationTrack,
        weight: Float,
    ): Any? {
        driveScalar(spec, property, track, time, weight)?.let { return it }
        val serializer = serializerOf(spec) ?: return null
        val tree = tree(spec, serializer) ?: return null
        val replaced = applyTrack(tree, spec, property, track, time, weight) ?: return null
        return runCatching { AnimationFormat.fields.decodeFromJsonElement(serializer, replaced) }.getOrNull()
    }

    /**
     * Generated scalar paths bypass serialization. For mixed or custom formats the whole batch
     * uses one tree, starting from the original input so a weighted track never runs twice.
     * Returns [spec] unchanged if no tracks match or [tracks] is empty.
     */
    fun driveAll(
        spec: Any,
        tracks: List<PropertyAnimationTrack>,
        time: Float,
        weight: Float,
    ): Any {
        if (tracks.isEmpty()) return spec
        if (spec is GeneratedAccess) {
            var result: Any? = spec
            for (track in tracks) {
                result = driveScalar(result ?: break, track.property, track, time, weight)
            }
            if (result != null) return result
        }
        val serializer = serializerOf(spec) ?: return spec
        val baseTree = tree(spec, serializer) ?: return spec
        var current: JsonObject = baseTree
        var modified = false
        for (track in tracks) {
            val next = applyTrack(current, spec, track.property, track, time, weight) ?: continue
            current = next
            modified = true
        }
        if (!modified) return spec
        return runCatching { AnimationFormat.fields.decodeFromJsonElement(serializer, current) }.getOrNull() ?: spec
    }

    private fun applyTrack(
        tree: JsonObject,
        spec: Any,
        property: String,
        track: PropertyAnimationTrack,
        time: Float,
        weight: Float,
    ): JsonObject? {
        val name = fieldName(spec, property)
        val authored = tree.at(name) ?: return null
        val from = authored.numbers()
        val channels = from?.size ?: ((track.curves.maxOfOrNull { it.channel } ?: 0) + 1)
        val drivenMask = BooleanArray(channels)
        val clampedWeight = weight.coerceIn(0f, 1f)
        val values = FloatArray(channels) { channel ->
            val start = from?.getOrNull(channel)
            val curve =
                track.curves.firstOrNull { it.channel == channel && it.visible }?.keys?.takeIf { it.isNotEmpty() }
            if (curve != null) drivenMask[channel] = true
            val value = curve?.let { AnimCurve(it).valueAt(time) } ?: start ?: 0f
            when {
                start == null || clampedWeight >= 1f -> value
                clampedWeight <= 0f -> start
                else -> start + (value - start) * clampedWeight
            }
        }
        return tree.with(name.split('.'), authored.withNumbers(values, drivenMask)) as? JsonObject
    }

    /**
     * The fields [after] holds otherwise than [before], by their paths: as deep as both hold the same shape, so an
     * edit of one number in a nested object names that number.
     */
    fun changed(before: Any, after: Any): List<String> {
        SchemaEdits.changed(before, after)?.let { return it }
        val from = tree(before) ?: return emptyList()
        val to = tree(after) ?: return emptyList()
        if (before::class != after::class) return listOf("")
        return buildList { diff(from, to, "", this) }
    }

    private fun diff(from: JsonElement?, to: JsonElement?, path: String, into: MutableList<String>) {
        if (from == to) return
        when {
            from is JsonObject && to is JsonObject && from[TYPE] == to[TYPE] && from.numbers() == null ->
                (from.keys + to.keys).forEach { diff(from[it], to[it], join(path, it), into) }

            from is JsonArray && to is JsonArray && from.size == to.size && from.numbers() == null ->
                from.indices.forEach { diff(from[it], to[it], join(path, it.toString()), into) }

            else -> into += path
        }
    }

    private fun join(path: String, name: String) = if (path.isEmpty()) name else "$path.$name"

    /** [into] with the fields at [names] taken from [from]; null when that does not read back. */
    fun copy(from: Any, into: Any, names: Collection<String>): Any? {
        if (names.isEmpty()) return into
        SchemaEdits.copy(from, into, names)?.let { return it }
        val source = tree(from) ?: return null
        val serializer = serializerOf(into) ?: return null
        val target = tree(into, serializer) ?: return null
        val merged = names.fold(target as JsonElement) { tree, name ->
            val value = source.at(name) ?: return@fold tree
            if (tree.at(name) == null) tree.withNew(name, value) else tree.with(name.split('.'), value)
        }
        return runCatching { AnimationFormat.fields.decodeFromJsonElement(serializer, merged) }.getOrNull()
    }

    @Suppress("UNCHECKED_CAST")
    private fun serializerOf(spec: Any): KSerializer<Any>? =
        ComponentDescriptorRegistry.descriptorOrNull(spec::class)?.serializer as? KSerializer<Any>

    private fun tree(spec: Any): JsonObject? = serializerOf(spec)?.let { tree(spec, it) }

    private fun tree(spec: Any, serializer: KSerializer<Any>): JsonObject? {
        val revision = TagModuleRevision.current
        synchronized(treeCache) {
            treeCache[spec]?.takeIf { it.revision == revision }?.let { return it.tree }
        }
        val encoded = runCatching { AnimationFormat.fields.encodeToJsonElement(serializer, spec) as? JsonObject }.getOrNull()
            ?: return null
        synchronized(treeCache) {
            treeCache[spec] = CachedTree(revision, encoded)
        }
        return encoded
    }

    /** What lies at [path], its steps names of fields or indices of lists. */
    private fun JsonElement.at(path: String): JsonElement? = path.split('.').fold(this as JsonElement?) { element, name ->
        when (element) {
            is JsonObject -> element[name]
            is JsonArray -> name.toIntOrNull()?.let(element::getOrNull)
            else -> null
        }
    }

    /** This with [value] at [path], when there is something there to replace. */
    private fun JsonElement.with(path: List<String>, value: JsonElement): JsonElement {
        if (path.isEmpty()) return value
        val name = path.first()
        return when (this) {
            is JsonObject -> {
                val child = this[name] ?: return this
                JsonObject(this + (name to child.with(path.drop(1), value)))
            }

            is JsonArray -> {
                val index = name.toIntOrNull()?.takeIf { it in indices } ?: return this
                JsonArray(mapIndexed { at, item -> if (at == index) item.with(path.drop(1), value) else item })
            }

            else -> this
        }
    }

    /** This with a field at [path] that it did not hold, put into the object that holds its last step. */
    private fun JsonElement.withNew(path: String, value: JsonElement): JsonElement {
        val steps = path.split('.')
        val parent = steps.dropLast(1)
        val holder = (if (parent.isEmpty()) this else at(parent.joinToString("."))) as? JsonObject ?: return this
        val updated = JsonObject(holder + (steps.last() to value))
        return if (parent.isEmpty()) updated else with(parent, updated)
    }

    private fun JsonElement.numbers(): FloatArray? = when (this) {
        is JsonPrimitive -> if (isString) null
        else floatOrNull?.let { floatArrayOf(it) } ?: booleanOrNull?.let { floatArrayOf(if (it) 1f else 0f) }

        is JsonArray -> map { (it as? JsonPrimitive)?.floatOrNull ?: return null }.toFloatArray()
        is JsonObject -> objectNumbers()
    }

    private fun JsonObject.objectNumbers(): FloatArray? = when {
        keys == setOf(SOURCE) -> (get(SOURCE) as? JsonPrimitive)?.content?.toFloatOrNull()?.let { floatArrayOf(it) }
        isVfxValue() -> vfxValueScalar()?.let { floatArrayOf(it) }
        isVfxUniformValue() -> get(VALUE)?.numbers()
        isVfxColorValue() -> vfxColorNumbers()
        isRgbaObject() -> rgbaNumbers()
        isPlainVec3Object() -> XYZ.map { (get(it) as? JsonPrimitive)?.floatOrNull ?: return null }.toFloatArray()
        isVfxVec3Object() -> XYZ.map { (get(it) as? JsonObject)?.vfxValueScalar() ?: return null }.toFloatArray()
        else -> null
    }

    private fun JsonElement.isColorLike(): Boolean {
        if (this !is JsonObject) return false
        return isRgbaObject() || isVfxColorValue() || (isVfxUniformValue() && typeDiscriminator() == UNIFORM_COLOR)
    }

    private fun JsonObject.typeDiscriminator(): String? = (get(TYPE) as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.isVfxValue(): Boolean = when (typeDiscriminator()) {
        VFX_CONST -> VALUE in keys
        VFX_RANGE -> FROM in keys && TO in keys
        VFX_CURVE -> CURVE in keys
        VFX_EXPR -> SOURCE in keys
        else -> false
    }

    private fun JsonObject.isVfxUniformValue(): Boolean =
        typeDiscriminator() in UNIFORM_TYPES && VALUE in keys

    private fun JsonObject.isVfxColorValue(): Boolean = when (typeDiscriminator()) {
        COLOR_SOLID -> COLOR in keys
        COLOR_GRADIENT -> GRADIENT in keys
        COLOR_CHANNELS -> keys.containsAll(RGBA) && RGBA.all { (get(it) as? JsonObject)?.isVfxValue() == true }
        else -> false
    }

    private fun JsonObject.isRgbaObject(): Boolean =
        keys.containsAll(RGBA) && RGBA.all { (get(it) as? JsonPrimitive)?.floatOrNull != null }

    private fun JsonObject.isPlainVec3Object(): Boolean =
        keys.containsAll(XYZ) && XYZ.all { (get(it) as? JsonPrimitive)?.floatOrNull != null }

    private fun JsonObject.isVfxVec3Object(): Boolean =
        keys.containsAll(XYZ) && XYZ.all { (get(it) as? JsonObject)?.isVfxValue() == true }

    private fun JsonObject.vfxValueScalar(): Float? = when (typeDiscriminator()) {
        VFX_CONST -> (get(VALUE) as? JsonPrimitive)?.floatOrNull
        VFX_RANGE -> {
            val from = (get(FROM) as? JsonPrimitive)?.floatOrNull ?: return null
            val to = (get(TO) as? JsonPrimitive)?.floatOrNull ?: return null
            (from + to) * 0.5f
        }

        VFX_CURVE -> {
            val scale = (get(SCALE) as? JsonPrimitive)?.floatOrNull ?: 1f
            val firstKey = ((get(CURVE) as? JsonObject)?.get(KEYS) as? JsonArray)?.firstOrNull() as? JsonObject
            val base = (firstKey?.get(VALUE) as? JsonPrimitive)?.floatOrNull ?: 0f
            base * scale
        }

        VFX_EXPR -> (get(SOURCE) as? JsonPrimitive)?.contentOrNull?.trim()?.toFloatOrNull() ?: 0f
        else -> null
    }

    private fun JsonObject.rgbaNumbers(): FloatArray? =
        RGBA.map { (get(it) as? JsonPrimitive)?.floatOrNull ?: return null }.toFloatArray()

    private fun JsonObject.vfxColorNumbers(): FloatArray? = when (typeDiscriminator()) {
        COLOR_SOLID -> (get(COLOR) as? JsonObject)?.rgbaNumbers()
        COLOR_GRADIENT -> {
            val stops = ((get(GRADIENT) as? JsonObject)?.get("stops") as? JsonArray)
            val firstColor = (stops?.firstOrNull() as? JsonObject)?.get(COLOR) as? JsonObject
            firstColor?.rgbaNumbers() ?: floatArrayOf(1f, 1f, 1f, 1f)
        }

        COLOR_CHANNELS -> RGBA.map { (get(it) as? JsonObject)?.vfxValueScalar() ?: return null }.toFloatArray()
        else -> null
    }

    private fun JsonElement.withNumbers(values: FloatArray, drivenMask: BooleanArray? = null): JsonElement = when (this) {
        is JsonPrimitive -> when {
            booleanOrNull != null -> JsonPrimitive(values[0] >= 0.5f)
            else -> JsonPrimitive(values[0])
        }

        is JsonArray -> JsonArray(values.map(::JsonPrimitive))
        is JsonObject -> withObjectNumbers(values, drivenMask)
    }

    private fun JsonObject.withObjectNumbers(values: FloatArray, drivenMask: BooleanArray?): JsonElement = when {
        keys == setOf(SOURCE) -> JsonObject(this + (SOURCE to JsonPrimitive(values[0].toString())))
        isVfxValue() -> vfxConstJson(values[0])
        isVfxUniformValue() -> {
            val inner = get(VALUE) ?: return this
            JsonObject(this + (VALUE to inner.withNumbers(values, drivenMask)))
        }

        isVfxColorValue() -> {
            if (typeDiscriminator() == COLOR_CHANNELS && drivenMask != null && !drivenMask.all { it }) {
                JsonObject(this + RGBA.mapIndexed { i, channel ->
                    channel to if (drivenMask.getOrElse(i) { false }) vfxConstJson(values.getOrElse(i) { 1f }) else getValue(channel)
                })
            } else {
                JsonObject(
                    mapOf(
                        TYPE to JsonPrimitive(COLOR_SOLID),
                        COLOR to rgbaJson(values),
                    )
                )
            }
        }

        isRgbaObject() -> JsonObject(this + RGBA.mapIndexed { i, name -> name to JsonPrimitive(values.getOrElse(i) { 1f }) })
        isVfxVec3Object() -> JsonObject(this + XYZ.mapIndexed { i, axis ->
            axis to if (drivenMask == null || drivenMask.getOrElse(i) { true }) {
                vfxConstJson(values.getOrElse(i) { 0f })
            } else {
                getValue(axis)
            }
        })

        else -> JsonObject(this + XYZ.mapIndexed { i, name -> name to JsonPrimitive(values.getOrElse(i) { 0f }) })
    }

    private fun vfxConstJson(value: Float): JsonObject =
        JsonObject(mapOf(TYPE to JsonPrimitive(VFX_CONST), VALUE to JsonPrimitive(value)))

    private fun rgbaJson(values: FloatArray): JsonObject = JsonObject(
        RGBA.mapIndexed { i, channel -> channel to JsonPrimitive(values.getOrElse(i) { 1f }) }.toMap()
    )

    /** What an [AnimationExpression] is stored as. */
    private const val SOURCE = "source"
    private const val ID = "id"
    private const val TYPE = "type"
    private const val VALUE = "value"
    private const val FROM = "from"
    private const val TO = "to"
    private const val CURVE = "curve"
    private const val KEYS = "keys"
    private const val SCALE = "scale"
    private const val COLOR = "color"
    private const val GRADIENT = "gradient"

    private const val VFX_CONST = "const"
    private const val VFX_RANGE = "range"
    private const val VFX_CURVE = "curve"
    private const val VFX_EXPR = "expr"

    private const val COLOR_SOLID = "solid"
    private const val COLOR_GRADIENT = "gradient"
    private const val COLOR_CHANNELS = "channels"

    private const val UNIFORM_FLOAT = "float"
    private const val UNIFORM_VECTOR = "vector"
    private const val UNIFORM_COLOR = "color"
    private val UNIFORM_TYPES = setOf(UNIFORM_FLOAT, UNIFORM_VECTOR, UNIFORM_COLOR)

    private val XYZ = listOf("x", "y", "z")
    private val RGBA = listOf("r", "g", "b", "a")
}
