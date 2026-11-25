package ru.hollowhorizon.hollowengine.common.models

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.PolymorphicKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.elementDescriptors
import kotlinx.serialization.descriptors.getPolymorphicDescriptors
import kotlinx.serialization.json.*
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorHidden
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorNotAnimated
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.vfx.VfxCurve

/**
 * The fields of a scene component as numbers, found by name in the component as it is stored, so any registered
 * component (including addon components) can be animated without extra declarations: a number, a flag, a vector,
 * or an expression holding a constant number.
 */
object ComponentFields {
    /** What kind of value a field holds, as a timeline keys it. */
    enum class Kind { NUMBER, TOGGLE, VECTOR }

    /** One field of a component a montage can animate, with what it holds now. */
    class Field(val name: String, val kind: Kind, val values: FloatArray)

    /** The numbers [property] of [spec] holds, or null when it is no such field or holds no plain numbers. */
    fun read(spec: Any, property: String): FloatArray? = tree(spec)?.at(fieldName(spec, property))?.numbers()

    internal fun fieldName(spec: Any, stored: String): String =
        if (spec is Decal) stored.removePrefix("decal.") else stored

    /**
     * Every field of [spec] a montage can animate, as it is stored; its id and kind are never among them. Fields of
     * nested objects and lists are named by their path, as `playback.volume` or `playback.filters.0.cutoff`.
     */
    fun animatable(spec: Any): List<Field> {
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
            MontageFormat.fields.serializersModule.getPolymorphicDescriptors(descriptor)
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
        track: MontageTrack,
        weight: Float,
    ): Any? {
        val serializer = serializerOf(spec) ?: return null
        val tree = tree(spec, serializer) ?: return null
        val name = fieldName(spec, property)
        val authored = tree.at(name) ?: return null
        val from = authored.numbers()
        val channels = from?.size ?: ((track.curves.maxOfOrNull { it.channel } ?: 0) + 1)
        val values = FloatArray(channels) { channel ->
            val start = from?.getOrNull(channel)
            val curve =
                track.curves.firstOrNull { it.channel == channel && it.visible }?.keys?.takeIf { it.isNotEmpty() }
            val value = curve?.let { VfxCurve(it).valueAt(time) } ?: start ?: 0f
            if (start == null) value else start + (value - start) * weight.coerceIn(0f, 1f)
        }
        val replaced = tree.with(name.split('.'), authored.withNumbers(values)) as? JsonObject ?: return null
        return runCatching { MontageFormat.fields.decodeFromJsonElement(serializer, replaced) }.getOrNull()
    }

    /**
     * The fields [after] holds otherwise than [before], by their paths: as deep as both hold the same shape, so an
     * edit of one number in a nested object names that number.
     */
    fun changed(before: Any, after: Any): List<String> {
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
        val source = tree(from) ?: return null
        val serializer = serializerOf(into) ?: return null
        val target = tree(into, serializer) ?: return null
        val merged = names.fold(target as JsonElement) { tree, name ->
            val value = source.at(name) ?: return@fold tree
            if (tree.at(name) == null) tree.withNew(name, value) else tree.with(name.split('.'), value)
        }
        return runCatching { MontageFormat.fields.decodeFromJsonElement(serializer, merged) }.getOrNull()
    }

    @Suppress("UNCHECKED_CAST")
    private fun serializerOf(spec: Any): KSerializer<Any>? =
        ComponentDescriptorRegistry.descriptorOrNull(spec::class)?.serializer as? KSerializer<Any>

    private fun tree(spec: Any): JsonObject? = serializerOf(spec)?.let { tree(spec, it) }

    private fun tree(spec: Any, serializer: KSerializer<Any>): JsonObject? =
        runCatching { MontageFormat.fields.encodeToJsonElement(serializer, spec) as? JsonObject }.getOrNull()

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
        is JsonObject -> when {
            keys == setOf(SOURCE) -> (get(SOURCE) as? JsonPrimitive)?.content?.toFloatOrNull()?.let { floatArrayOf(it) }
            keys.containsAll(XYZ) -> XYZ.map { (get(it) as? JsonPrimitive)?.floatOrNull ?: return null }.toFloatArray()
            else -> null
        }
    }

    private fun JsonElement.withNumbers(values: FloatArray): JsonElement = when (this) {
        is JsonPrimitive -> when {
            booleanOrNull != null -> JsonPrimitive(values[0] >= 0.5f)
            else -> JsonPrimitive(values[0])
        }

        is JsonArray -> JsonArray(values.map(::JsonPrimitive))
        is JsonObject -> when {
            SOURCE in keys -> JsonObject(this + (SOURCE to JsonPrimitive(values[0].toString())))
            else -> JsonObject(this + XYZ.mapIndexed { i, name -> name to JsonPrimitive(values.getOrElse(i) { 0f }) })
        }
    }

    /** What an [AnimationExpression] is stored as. */
    private const val SOURCE = "source"
    private const val ID = "id"
    private const val TYPE = "type"
    private val XYZ = listOf("x", "y", "z")
}
