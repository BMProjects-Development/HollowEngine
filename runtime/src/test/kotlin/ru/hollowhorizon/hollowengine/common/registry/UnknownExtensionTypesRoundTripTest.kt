package ru.hollowhorizon.hollowengine.common.registry

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import net.minecraft.nbt.Tag
import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.api.schema.ComponentCodec
import ru.hollowhorizon.hollowengine.common.scene.edited
import ru.hollowhorizon.hollowengine.common.sounds.LowPassFilter
import ru.hollowhorizon.hollowengine.common.sounds.SoundFilter
import ru.hollowhorizon.hollowengine.common.sounds.SoundFilterType
import ru.hollowhorizon.hollowengine.common.sounds.SoundFilterTypes
import ru.hollowhorizon.hollowengine.common.sounds.SoundPlayback
import ru.hollowhorizon.hollowengine.common.sounds.UnknownSoundFilter
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat
import ru.hollowhorizon.hollowengine.common.utils.serialization.deserialize
import ru.hollowhorizon.hollowengine.common.utils.serialization.serialize
import ru.hollowhorizon.hollowengine.common.vfx.VfxEmitterSpec
import ru.hollowhorizon.hollowengine.common.vfx.VfxFormat
import ru.hollowhorizon.hollowengine.common.vfx.VfxModuleType
import ru.hollowhorizon.hollowengine.common.vfx.VfxModuleTypes
import ru.hollowhorizon.hollowengine.common.vfx.modules.UnknownVfxModuleSpec
import ru.hollowhorizon.hollowengine.common.vfx.modules.VfxModuleSpec
import ru.hollowhorizon.hollowengine.common.vfx.modules.VfxNoiseSpec
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class UnknownExtensionTypesRoundTripTest {

    @Serializable
    @SerialName(TEST_VFX_MODULE_ID)
    private data class AddonVfxModuleSpec(
        override val id: String = "addon_swirl",
        override val enabled: Boolean = true,
        val intensity: Float = 2.5f,
        val label: String = "vortex",
    ) : VfxModuleSpec() {
        override fun withEnabled(enabled: Boolean): VfxModuleSpec = copy(enabled = enabled)
    }

    @Serializable
    @SerialName(TEST_SOUND_FILTER_ID)
    private data class AddonSoundFilterSpec(
        val resonance: Float = 0.75f,
        val preset: String = "cave",
    ) : SoundFilter()

    @Test
    fun `missing VFX module type survives NBT and JSON round-trip and recovers when addon returns`() {
        val moduleType = VfxModuleType(
            id = TEST_VFX_MODULE_ID,
            specClass = AddonVfxModuleSpec::class,
            serializer = AddonVfxModuleSpec.serializer(),
            titleKey = "test.vfx.swirl",
        )
        val original = VfxEmitterSpec(
            modules = listOf(
                VfxNoiseSpec(id = "noise"),
                AddonVfxModuleSpec(id = "custom_swirl", enabled = true, intensity = 3.25f, label = "spiral"),
            ),
        )

        val codec = ComponentCodec(VfxEmitterSpec::class.java)
        val encodedNbt: Tag
        val encodedJson: String
        VfxModuleTypes.register(moduleType).use {
            encodedNbt = NBTFormat.serialize(codec, original)
            encodedJson = VfxFormat.json.encodeToString(codec, original)
        }

        // Without addon: NBT preserves unknown module instead of failing the emitter.
        val withoutAddonNbt = NBTFormat.deserialize(codec, encodedNbt)
        assertEquals(2, withoutAddonNbt.modules.size)
        val unknownFromNbt = assertIs<UnknownVfxModuleSpec>(withoutAddonNbt.modules[1])
        assertEquals(TEST_VFX_MODULE_ID, unknownFromNbt.typeId)
        assertEquals("custom_swirl", unknownFromNbt.id)
        assertTrue(unknownFromNbt.enabled)

        // Toggling enabled on the placeholder updates only the enabled field while preserving addon payload.
        val toggled = assertIs<UnknownVfxModuleSpec>(unknownFromNbt.withEnabled(false))
        assertFalse(toggled.enabled)
        val resavedNbt = NBTFormat.serialize(codec, withoutAddonNbt.edited { modules = listOf(modules[0], toggled) })

        // Without addon: JSON round-trip also preserves the unknown module intact.
        val withoutAddonJson = VfxFormat.json.decodeFromString(codec, encodedJson)
        assertEquals(2, withoutAddonJson.modules.size)
        val unknownFromJson = assertIs<UnknownVfxModuleSpec>(withoutAddonJson.modules[1])
        assertEquals(TEST_VFX_MODULE_ID, unknownFromJson.typeId)
        assertEquals("custom_swirl", unknownFromJson.id)
        val resavedJson = VfxFormat.json.encodeToString(codec, withoutAddonJson)

        // When addon returns: both NBT and JSON deserialize back into the original addon type.
        VfxModuleTypes.register(moduleType).use {
            val restoredNbt = NBTFormat.deserialize(codec, resavedNbt)
            val restoredModuleNbt = assertIs<AddonVfxModuleSpec>(restoredNbt.modules[1])
            assertEquals(AddonVfxModuleSpec(id = "custom_swirl", enabled = false, intensity = 3.25f, label = "spiral"), restoredModuleNbt)

            val restoredJson = VfxFormat.json.decodeFromString(codec, resavedJson)
            val restoredModuleJson = assertIs<AddonVfxModuleSpec>(restoredJson.modules[1])
            assertEquals(AddonVfxModuleSpec(id = "custom_swirl", enabled = true, intensity = 3.25f, label = "spiral"), restoredModuleJson)
        }
    }

    @Test
    fun `missing sound filter type survives NBT and JSON round-trip and recovers when addon returns`() {
        val filterType = SoundFilterType(
            id = TEST_SOUND_FILTER_ID,
            specClass = AddonSoundFilterSpec::class,
            serializer = AddonSoundFilterSpec.serializer(),
        )
        val original = SoundPlayback(
            filters = listOf(
                LowPassFilter(cutoff = 900f, gain = 0.8f),
                AddonSoundFilterSpec(resonance = 0.65f, preset = "cathedral"),
            ),
        )

        val encodedNbt: Tag
        val encodedJson: String
        SoundFilterTypes.register(filterType).use {
            encodedNbt = NBTFormat.serialize(original)
            encodedJson = VfxFormat.json.encodeToString(SoundPlayback.serializer(), original)
        }

        // Without addon: NBT preserves unknown filter instead of dropping the parent SoundPlayback.
        val withoutAddonNbt = NBTFormat.deserialize<SoundPlayback, Tag>(encodedNbt)
        assertEquals(2, withoutAddonNbt.filters.size)
        val unknownFromNbt = assertIs<UnknownSoundFilter>(withoutAddonNbt.filters[1])
        assertEquals(TEST_SOUND_FILTER_ID, unknownFromNbt.typeId)
        val resavedNbt = NBTFormat.serialize(withoutAddonNbt)

        // Without addon: JSON preserves unknown filter too.
        val withoutAddonJson = VfxFormat.json.decodeFromString(SoundPlayback.serializer(), encodedJson)
        assertEquals(2, withoutAddonJson.filters.size)
        val unknownFromJson = assertIs<UnknownSoundFilter>(withoutAddonJson.filters[1])
        assertEquals(TEST_SOUND_FILTER_ID, unknownFromJson.typeId)
        val resavedJson = VfxFormat.json.encodeToString(SoundPlayback.serializer(), withoutAddonJson)

        // When addon returns: both NBT and JSON recover the exact original filter.
        SoundFilterTypes.register(filterType).use {
            val restoredNbt = NBTFormat.deserialize<SoundPlayback, Tag>(resavedNbt)
            assertEquals(original, restoredNbt)

            val restoredJson = VfxFormat.json.decodeFromString(SoundPlayback.serializer(), resavedJson)
            assertEquals(original, restoredJson)
        }
    }

    private companion object {
        const val TEST_VFX_MODULE_ID = "test_addon:vfx/swirl"
        const val TEST_SOUND_FILTER_ID = "test_addon:sound/cathedral"
    }
}
