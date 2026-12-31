package ru.hollowhorizon.hollowengine.common.animation

import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.serializerOrNull
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.api.extensions.ExtensionHandle
import ru.hollowhorizon.hollowengine.api.extensions.ExtensionPoints
import ru.hollowhorizon.hollowengine.api.schema.SchemaField
import ru.hollowhorizon.hollowengine.common.models.AnimationExpression
import ru.hollowhorizon.hollowengine.common.models.ComponentFields.Kind
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.scene.ComponentOwner
import ru.hollowhorizon.hollowengine.common.scene.addressOf
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.ui.scene.registerUiAnimationTypes
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.nbt.ContextualTagModule
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForResourceLocation
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat
import ru.hollowhorizon.hollowengine.common.utils.rl
import ru.hollowhorizon.hollowengine.common.vfx.registerVfxAnimationTypes
import kotlin.reflect.KClass
import kotlin.reflect.full.createType

/** A stable track id and the values this registration handles, including subclasses. */
abstract class AnimationValueType<T : Any> internal constructor(id: String, val type: KClass<T>) {
    val key = ResourceLocation.parse(id)
    val id = key.toString()

    @Suppress("UNCHECKED_CAST")
    protected fun cast(value: Any): T {
        require(type.isInstance(value))
        return value as T
    }
}

/** [compose] receives the original value and a bit mask of sampled channels. */
class NumericType<T : Any>(
    id: String, type: KClass<T>, val kind: Kind,
    private val decompose: (T) -> FloatArray,
    private val compose: (T, FloatArray, Int) -> T,
    internal val blend: (Float, Float, Float) -> Float = { from, to, weight -> from + (to - from) * weight },
) : AnimationValueType<T>(id, type) {
    init { require(kind != Kind.DISCRETE) }

    internal fun channels(value: Any) = decompose(cast(value))

    internal fun drivenBase(rest: Any, current: Any, mask: Int): T {
        val original = cast(rest)
        if (mask == 0) return original
        val values = decompose(original)
        if (values.size == 1) return cast(current)
        val driven = channels(current)
        for (i in values.indices) if (mask and (1 shl i) != 0) values[i] = driven[i]
        return compose(original, values, mask)
    }

    internal fun replaceChannel(source: Any, index: Int, value: Float): T? {
        val original = cast(source)
        val channels = decompose(original)
        if (index !in channels.indices) return null
        if (channels[index] == value) return original
        channels[index] = value
        return compose(original, channels, 1 shl index)
    }

    internal fun interpolate(from: FloatArray, target: Any, weight: Float): T {
        val value = cast(target)
        val channels = decompose(value)
        if (kind == Kind.TOGGLE || from.size != channels.size) return value
        for (i in channels.indices) channels[i] = blend(from[i], channels[i], weight)
        return compose(value, channels, (1 shl channels.size) - 1)
    }

    internal fun sample(source: Any, track: PropertyAnimationTrack, time: Float, weight: Float): T? {
        val original = cast(source)
        val values = decompose(original)
        var mask = 0
        for (curve in track.curves) {
            val i = curve.channel
            if (i !in values.indices || !curve.visible || curve.keys.isEmpty()) continue
            val target = AnimCurve(curve.keys).valueAt(time, values[i], stepped = kind == Kind.TOGGLE)
            val amount = weight * curve.influence
            values[i] = if (amount >= 1f) target else blend(values[i], target, amount)
            mask = mask or (1 shl i)
        }
        return if (mask == 0) null else compose(original, values, mask)
    }

    fun <U : Any> wrapped(id: String, type: KClass<U>, get: (U) -> T, wrap: (T) -> U) =
        NumericType(id, type, kind, { decompose(get(it)) }, { old, v, mask -> wrap(compose(get(old), v, mask)) }, blend)
}

/** A codec can depend on the bound field, notably when the concrete enum is known only at binding time. */
class DiscreteType<T : Any> private constructor(
    id: String, type: KClass<T>,
    private val fixed: KSerializer<T>?,
    private val resolve: (SchemaField?, T) -> KSerializer<*>?,
    private val validate: (ComponentOwner, T) -> Boolean,
    private val relocate: ((T, (SceneAddress) -> SceneAddress) -> T)?,
) : AnimationValueType<T>(id, type) {
    constructor(
        id: String, type: KClass<T>, serializer: KSerializer<T>,
        validate: (ComponentOwner, T) -> Boolean = { _, _ -> true },
        relocate: ((T, (SceneAddress) -> SceneAddress) -> T)? = null,
    ) : this(id, type, serializer, { _, _ -> serializer }, validate, relocate)

    constructor(
        id: String, type: KClass<T>, codec: (SchemaField?, T) -> KSerializer<*>?,
    ) : this(id, type, null, codec, { _, _ -> true }, null)

    @Suppress("UNCHECKED_CAST")
    internal fun serializer(field: SchemaField?, current: Any): KSerializer<Any>? =
        resolve(field, cast(current)) as? KSerializer<Any>

    internal fun encode(value: Any, field: SchemaField?): DiscreteValue? =
        serializer(field, value)?.let { DiscreteValue(id, NBTFormat.serialize(it, value)) }

    internal fun valid(owner: ComponentOwner, value: Any) = validate(owner, cast(value))

    internal fun scoped(value: Any, owner: ComponentOwner, root: SceneObject): Any {
        val transform = relocate ?: return value
        return transform(cast(value)) { address ->
            if (address.isScene || !address.relative || address.isExternal) address
            else owner.addressOf(root).let { scope -> scope.copy(path = scope.path + address.path) }
        }
    }

    internal fun remap(key: DiscreteValue, move: (SceneAddress) -> SceneAddress): DiscreteValue {
        val transform = relocate ?: return key
        val serializer = fixed ?: return key
        val source = key.decode(serializer) ?: return key
        val result = transform(source, move)
        return if (source == result) key else DiscreteValue(id, NBTFormat.serialize(serializer, result))
    }
}

object AnimationValueTypes {
    val point = ExtensionPoints.create<AnimationValueType<*>>("hollowengine:animation/value_types".rl)

    /** Published by addon registration callbacks and read by scene evaluators on both logical sides. */
    @Volatile
    private var index = Index(point.extensions)

    private class Index(val entries: List<AnimationValueType<*>>) {
        val byId = entries.associateBy { it.id }
        val byClass = object : ClassValue<AnimationValueType<*>?>() {
            override fun computeValue(type: Class<*>) = entries.firstOrNull { it.type.javaObjectType.isAssignableFrom(type) }
        }
    }

    init {
        point.onChange { index = Index(point.extensions) }
        scalar("float", Float::class, { it }, { it })
        scalar("double", Double::class, Double::toFloat, Float::toDouble)
        scalar("int", Int::class, Int::toFloat, Float::toInt)
        scalar("long", Long::class, Long::toFloat, Float::toLong)
        scalar("byte", Byte::class, Byte::toFloat, { it.toInt().toByte() })
        scalar("short", Short::class, Short::toFloat, { it.toInt().toShort() })
        scalar("expression", AnimationExpression::class, { it.source.toFloatOrNull() ?: 0f }, { AnimationExpression(it.toString()) })
        register(NumericType("hollowengine:boolean", Boolean::class, Kind.TOGGLE,
            { floatArrayOf(if (it) 1f else 0f) }, { _, v, _ -> v[0] >= 0.5f }))
        register(NumericType("hollowengine:vec3", Vec3f::class, Kind.VECTOR,
            { floatArrayOf(it.x, it.y, it.z) }, { _, v, _ -> Vec3f(v[0], v[1], v[2]) }))
        register(NumericType("hollowengine:color", Color::class, Kind.COLOR,
            { floatArrayOf(it.r, it.g, it.b, it.a) }, { _, v, _ -> Color(v[0], v[1], v[2], v[3]) }))
        register(DiscreteType("hollowengine:string", String::class, String.serializer()))
        register(DiscreteType("hollowengine:resource", ResourceLocation::class, ForResourceLocation))
        register(DiscreteType("hollowengine:enum", Enum::class, codec = { field, value ->
            field?.codec ?: ContextualTagModule.serializerOrNull(field?.declaredType ?: value.declaringJavaClass.kotlin.createType())
        }))
        registerVfxAnimationTypes()
        registerUiAnimationTypes()
    }

    private fun <T : Any> scalar(name: String, type: KClass<T>, read: (T) -> Float, write: (Float) -> T) {
        register(NumericType("hollowengine:$name", type, Kind.NUMBER, { floatArrayOf(read(it)) }, { _, v, _ -> write(v[0]) }))
    }

    fun register(type: AnimationValueType<*>): ExtensionHandle = point.register(type.key, type)

    fun of(value: Any?): AnimationValueType<*>? =
        if (value == null) null else index.byClass.get(value.javaClass)

    internal fun byClass(type: KClass<*>) = index.byClass.get(type.javaObjectType)

    fun byId(id: String) = index.byId[id]

    fun discrete(value: Any, field: SchemaField? = null) =
        (of(value) as? DiscreteType<*>)?.encode(value, field)
}
