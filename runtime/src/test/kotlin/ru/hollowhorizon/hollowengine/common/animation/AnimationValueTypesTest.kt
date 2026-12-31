package ru.hollowhorizon.hollowengine.common.animation

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag
import net.minecraft.nbt.Tag
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.api.SchemaType
import ru.hollowhorizon.hollowengine.common.models.ComponentFields
import ru.hollowhorizon.hollowengine.common.models.ComponentFields.Kind
import ru.hollowhorizon.hollowengine.common.scene.Component
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat
import kotlin.test.*

class AnimationValueTypesTest {
    @Serializable
    private enum class OldMode {
        OFF,
        @SerialName("active") ON,
    }

    @Serializable
    private enum class NewMode {
        @SerialName("active") SHOW,
        OFF,
    }

    @SchemaType
    private class Original(var mode: OldMode = OldMode.ON) : Component()

    @SchemaType
    private class Updated(var mode: NewMode = NewMode.OFF) : Component()

    @SchemaType
    private class Asset(var location: ResourceLocation = ResourceLocation.parse("test:icon")) : Component()

    @Serializable
    @SchemaType
    private data class Badge(val name: String = "")

    @SchemaType
    private class Panel(var badge: Badge = Badge()) : Component()

    private fun track(owner: Any, property: String): PropertyAnimationTrack {
        val step = assertNotNull(ComponentFields.readDiscrete(owner, property))
        return PropertyAnimationTrack(property = property, discrete = listOf(DiscreteKey(0f, step), DiscreteKey(1f, step)))
    }

    private fun roundTrip(track: PropertyAnimationTrack): PropertyAnimationTrack {
        val bytes = AnimationFormat.write(AnimationAsset(properties = listOf(track)))
        return AnimationFormat.read(bytes).properties.single()
    }

    @Test
    fun `enum schema name survives source rename and ordinal change`() {
        val stored = roundTrip(track(Original(), "mode"))
        assertEquals("active", stored.discrete.first().value.payload.asString)
        val result = ComponentFields.drive(Updated(), "mode", 1f, stored, 1f) as Updated
        assertEquals(NewMode.SHOW, result.mode)
    }

    @Test
    fun `resource identifiers keep their codec and type is written only on the track`() {
        val track = track(Asset(), "location")
        val tag = NBTFormat.omittingDefaults.serialize(PropertyAnimationTrack.serializer(), track) as CompoundTag
        assertEquals("hollowengine:resource", tag.getString("valueType"))
        val keys = tag.getList("discrete", Tag.TAG_COMPOUND.toInt())
        assertEquals(2, keys.size)
        assertEquals(setOf("time", "value"), keys.getCompound(0).allKeys)
        assertEquals("test:icon", keys.getCompound(0).getString("value"))
        val result = ComponentFields.drive(Asset(ResourceLocation.parse("test:other")), "location", 0f, roundTrip(track), 1f)
        assertEquals("test:icon", (result as Asset).location.toString())
    }

    @Test
    fun `addon keys round trip while absent and bind again on registration`() {
        val type = DiscreteType("test:badge", Badge::class, Badge.serializer())
        val original = AnimationValueTypes.register(type).use { track(Panel(Badge("A")), "badge") }
        val unknown = roundTrip(original)
        assertEquals(original, unknown)
        assertNull(AnimationValueTypes.byId(unknown.valueType))
        assertEquals(Badge("B"), (ComponentFields.driveAll(Panel(Badge("B")), listOf(unknown), 0f, 1f) as Panel).badge)
        AnimationValueTypes.register(type).use {
            assertEquals(Badge("A"), (ComponentFields.drive(Panel(), "badge", 1f, unknown, 1f) as Panel).badge)
        }
    }

    @Test
    fun `custom numeric registration owns decomposition composition and blending`() {
        val numeric = NumericType("test:level", Badge::class, Kind.NUMBER,
            { floatArrayOf(it.name.toFloat()) }, { _, v, _ -> Badge(v[0].toInt().toString()) },
            blend = { from, to, w -> from + (to - from) * w * w })
        AnimationValueTypes.register(numeric).use {
            val panel = Panel(Badge("2"))
            val track = PropertyAnimationTrack(property = "badge",
                curves = listOf(TrackCurve(0, true, listOf(CurveKey(0f, 10f, CurveInterpolation.CONSTANT)))),
                valueType = numeric.id)
            assertEquals(2f, ComponentFields.read(panel, "badge")!!.single())
            assertEquals(Badge("4"), (ComponentFields.drive(panel, "badge", 0f, roundTrip(track), 0.5f) as Panel).badge)
            val unavailable = track.copy(valueType = "test:missing")
            assertEquals(Badge("2"), (ComponentFields.driveAll(panel, listOf(unavailable), 0f, 1f) as Panel).badge)
        }
    }

    @Serializable
    private sealed interface LegacyValue {
        @Serializable @SerialName("text")
        data class Line(val text: String) : LegacyValue

        @Serializable @SerialName("resource")
        data class AssetPath(val location: String) : LegacyValue

        @Serializable @SerialName("enum")
        data class Choice(val type: String, val name: String) : LegacyValue
    }

    private fun legacyKey(value: LegacyValue): PropertyAnimationTrack {
        val legacy = NBTFormat.serialize(LegacyValue.serializer(), value)
        val track = CompoundTag().apply {
            putString("property", "text")
            put("discrete", ListTag().apply {
                add(CompoundTag().apply {
                    putFloat("time", 1f)
                    put("value", legacy)
                })
            })
        }
        return roundTrip(NBTFormat.deserialize(PropertyAnimationTrack.serializer(), track))
    }

    @Test
    fun `early polymorphic keys can still be opened and saved`() {
        val loaded = legacyKey(LegacyValue.Line("hello"))
        assertEquals(AnimationValueTypes.discrete("hello"), loaded.discreteAt(1f))
        val asset = legacyKey(LegacyValue.AssetPath("test:old"))
        val result = ComponentFields.drive(Asset(), "location", 1f, asset, 1f) as Asset
        assertEquals("test:old", result.location.toString())
        val enum = legacyKey(LegacyValue.Choice("old.package.Mode", "ON"))
        val original = ComponentFields.drive(Original(OldMode.OFF), "mode", 1f, enum, 1f) as Original
        assertEquals(OldMode.ON, original.mode)
    }
}
