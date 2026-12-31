import io.netty.buffer.Unpooled
import kotlinx.serialization.KSerializer
import kotlinx.serialization.modules.EmptySerializersModule
import net.minecraft.network.FriendlyByteBuf
import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.api.schema.ComponentCodec
import ru.hollowhorizon.hollowengine.common.attachments.editor.ObjectPlacement
import ru.hollowhorizon.hollowengine.common.utils.bytebuf.FriendlyByteBufDecoder
import ru.hollowhorizon.hollowengine.common.utils.bytebuf.FriendlyByteBufEncoder
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3d
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.vfx.VfxBeamSpec
import ru.hollowhorizon.hollowengine.common.vfx.VfxEmission
import ru.hollowhorizon.hollowengine.common.vfx.VfxEmitterSpec
import ru.hollowhorizon.hollowengine.common.vfx.VfxValue
import kotlin.test.assertEquals

/**
 * Vectors are written as collections. The packet buffer reads them sequentially and needs their size read
 * back, or every field after the first vector comes out of the wrong bytes and the packet fails to decode.
 */
class VectorSerializationTests {
    @Test
    fun `vectors survive the packet buffer together with the fields after them`() {
        val placement = ObjectPlacement(Vec3d(1.5, -64.0, 1.0e6), Vec3f(10f, 20f, 30f), Vec3f(0.5f, 2f, 1f))
        assertEquals(placement, throughBuffer(ObjectPlacement.serializer(), placement))

        val emitter = VfxEmitterSpec(emission = VfxEmission(rate = VfxValue.Const(15f), duration = 3f, loop = false))
        val decodedEmitter = throughBuffer(ComponentCodec(VfxEmitterSpec::class.java), emitter)
        assertEquals(emitter.emission, decodedEmitter.emission)

        val beam = VfxBeamSpec(
            end = Vec3f(1f, 2f, 3f),
            width = VfxValue.Const(2f),
            noise = VfxValue.Const(0.5f),
            segments = 12,
        )
        val decodedBeam = throughBuffer(ComponentCodec(VfxBeamSpec::class.java), beam)
        assertEquals(beam.end, decodedBeam.end)
        assertEquals(beam.width, decodedBeam.width)
        assertEquals(beam.noise, decodedBeam.noise)
        assertEquals(beam.segments, decodedBeam.segments)
    }

    private fun <T> throughBuffer(serializer: KSerializer<T>, value: T): T {
        val buffer = FriendlyByteBuf(Unpooled.buffer())
        FriendlyByteBufEncoder(EmptySerializersModule(), buffer).encodeSerializableValue(serializer, value)
        val decoded = FriendlyByteBufDecoder(EmptySerializersModule(), buffer).decodeSerializableValue(serializer)
        assertEquals(0, buffer.readableBytes())
        return decoded
    }
}
