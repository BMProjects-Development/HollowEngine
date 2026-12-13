package ru.hollowhorizon.hollowengine.common.utils.nbt

import kotlinx.serialization.*
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.SerialKind
import kotlinx.serialization.modules.*
import net.minecraft.nbt.*
import org.apache.logging.log4j.LogManager
import org.apache.logging.log4j.Logger
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.common.scene.ComponentRegistry
import ru.hollowhorizon.hollowengine.common.attachments.editor.VirtualComponentRegistry
import ru.hollowhorizon.hollowengine.common.colliders.ColliderShapeTypes
import ru.hollowhorizon.hollowengine.common.models.AnimatorLayerTypes
import ru.hollowhorizon.hollowengine.common.models.AnimatorStateTypes
import ru.hollowhorizon.hollowengine.common.sounds.SoundFilterTypes
import ru.hollowhorizon.hollowengine.common.utils.JavaHacks
import ru.hollowhorizon.hollowengine.common.utils.serialization.Format
import ru.hollowhorizon.hollowengine.common.utils.serialization.deserialize
import ru.hollowhorizon.hollowengine.common.utils.serialization.serialize
import ru.hollowhorizon.hollowengine.common.vfx.VfxModuleTypes
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.reflect.KClass

val NBT_TAGS = HashMap<KClass<*>, MutableList<KClass<*>>>()

@PublishedApi
internal val ContextualTagModule: SerializersModule = SerializersModule {
    contextual(Tag::class, PolymorphicSerializer(Tag::class))
    contextual(CompoundTag::class, ForCompoundNBT)
    contextual(ListTag::class, ForNbtList)
    contextual(StringTag::class, ForStringNBT)
    contextual(Number::class, PolymorphicSerializer(Number::class))
    contextual(String.serializer())
    contextual(ForBlockPos)
    contextual(ForResourceLocation)
    contextual(ForVec3)
    contextual(ForTextComponent)
    contextual(ForItemStack)
    contextual(ForBlockState)
    contextual(ForEntity)
    contextual(ForMatrix4f)
    contextual(ForVector3d)
    contextual(ForVector3f)
    contextual(ForUuid)
}

@OptIn(InternalSerializationApi::class)
@Suppress("UNCHECKED_CAST")
internal val TagModule
    get() = SerializersModule {
        include(ContextualTagModule)

        polymorphic(Any::class) {
            ComponentRegistry.map { it.value }.forEach {
                subclass(it.type, JavaHacks.forceCast(it.codec))
            }
        }
        VirtualComponentRegistry.registerSerializers(this)
        AnimatorLayerTypes.registerInto(this)
        AnimatorStateTypes.registerInto(this)
        ColliderShapeTypes.registerInto(this)
        ComponentRegistry.registerVfxNodesInto(this)
        VfxModuleTypes.registerInto(this)
        SoundFilterTypes.registerInto(this)

        polymorphic(Tag::class) {
            subclass(ByteTag::class, ForByteNBT)
            subclass(ShortTag::class, ForShortNBT)
            subclass(IntTag::class, ForIntNBT)
            subclass(LongTag::class, ForLongNBT)
            subclass(FloatTag::class, ForFloatNBT)
            subclass(DoubleTag::class, ForDoubleNBT)
            subclass(StringTag::class, ForStringNBT)
            subclass(EndTag::class, ForNbtNull)
            subclass(ByteArrayTag::class, ForByteArrayNBT)
            subclass(IntArrayTag::class, ForIntArrayNBT)
            subclass(LongArrayTag::class, ForLongArrayNBT)
            subclass(ListTag::class, ForNbtList)
            subclass(CompoundTag::class, ForCompoundNBT)
        }
        polymorphic(Number::class) {
            subclass(Double::class)
            subclass(Float::class)
            subclass(Int::class)
            subclass(Long::class)
            subclass(Short::class)
            subclass(Byte::class)
        }
        NBT_TAGS.forEach { entry ->
            entry.value.forEach { kClass ->
                polymorphic(entry.key as KClass<Object>, kClass as KClass<Object>, kClass.serializer())
            }
        }
    }

/**
 * Says when [TagModule] has to be built again.
 */
object TagModuleRevision {

    private val _current = AtomicInteger(0)
    val current: Int get() = _current.get()

    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    fun invalidate() {
        _current.incrementAndGet()
        listeners.forEach { it() }
    }

    /**
     * Calls [listener] whenever the kinds things are stored as change, as when an addon loads, unloads or reloads.
     * It is called on whatever thread changed them.
     */
    fun observe(listener: () -> Unit): AutoCloseable {
        listeners.add(listener)
        return AutoCloseable {
            listeners.remove(listener)
        }
    }
}

open class NBTFormat private constructor(
    private val context: SerializersModule,
    internal val encodeDefaults: Boolean,
) : SerialFormat, Format<Tag> {
    constructor(context: SerializersModule = EmptySerializersModule()) : this(context, encodeDefaults = true)

    @Volatile
    private var cachedModule: SerializersModule? = null

    @Volatile
    private var cachedRevision = -1

    override val serializersModule: SerializersModule
        get() {
            val revision = TagModuleRevision.current
            cachedModule?.takeIf { cachedRevision == revision }?.let { return it }

            return TagModule.overwriteWith(context).also {
                cachedModule = it
                cachedRevision = revision
            }
        }

    companion object Default : NBTFormat() {
        internal val omittingDefaults: NBTFormat = NBTFormat(EmptySerializersModule(), encodeDefaults = false)

        @JvmField
        val LOGGER: Logger = LogManager.getLogger(NBTFormat::class.java)

        init {
            LOGGER.info("Default Serializer loaded!")
        }
    }

    @Serializable
    data class Initializator(val value: String)

    fun init() {
        val tag = serialize(Initializator(""))
        NBTFormat.deserialize<Initializator, Tag>(tag)
    }

    override fun <T> serialize(serializer: SerializationStrategy<T>, value: T): Tag {
        return writeNbt(value, serializer)
    }

    override fun <T> deserialize(deserializer: DeserializationStrategy<T>, data: Tag): T {
        return readNbt(data, deserializer)
    }
}

internal const val NbtFormatNull = 1.toByte()

@OptIn(ExperimentalSerializationApi::class)
internal inline fun <T, R1 : T, R2 : T> selectMapMode(
    mapDescriptor: SerialDescriptor,
    ifMap: () -> R1,
    ifList: () -> R2,
): T {
    val keyDescriptor = mapDescriptor.getElementDescriptor(0)
    val keyKind = keyDescriptor.kind
    return if (keyKind is PrimitiveKind || keyKind == SerialKind.ENUM) {
        ifMap()
    } else {
        ifList()
    }
}

fun Tag.save(stream: DataOutputStream) {
    NbtIo.writeUnnamedTag(this, stream)
}

fun Tag.save(stream: OutputStream) = this.save(DataOutputStream(stream))

fun DataInputStream.loadAsNBT(): Tag {
    try {
        return NbtIo.read(this)
    } catch (e: Exception) {
        HollowEngine.LOGGER.error("Error while reading nbt!", e)
        return CompoundTag()
    } finally {
        close()
    }
}

fun InputStream.loadAsNBT() = DataInputStream(this).loadAsNBT()

@OptIn(ExperimentalSerializationApi::class)
internal fun compoundTagInvalidKeyKind(keyDescriptor: SerialDescriptor) = IllegalStateException(
    "Value of type ${keyDescriptor.serialName} can't be used in a compound tag as map key. " +
            "It should have either primitive or enum kind, but its kind is ${keyDescriptor.kind}."
)
