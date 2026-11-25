package ru.hollowhorizon.hollowengine.common.vfx

import kotlinx.serialization.json.Json
import kotlinx.serialization.modules.SerializersModule
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.sounds.SoundFilterTypes
import ru.hollowhorizon.hollowengine.common.utils.nbt.TagModuleRevision

/**
 * Shared JSON settings for legacy `.vfx` import and inspector/shader helpers.
 */
object VfxFormat {
    const val EXTENSION = ".vfx"

    /** Where a resource pack keeps its effects. */
    const val RESOURCE_FOLDER = "vfx"

    @Volatile
    private var cached: Json? = null

    @Volatile
    private var cachedRevision = -1

    val json: Json
        get() {
            val revision = TagModuleRevision.current
            cached?.takeIf { cachedRevision == revision }?.let { return it }

            return build().also {
                cached = it
                cachedRevision = revision
            }
        }

    private fun build(): Json {
        val module = SerializersModule {
            ComponentDescriptorRegistry.registerVfxNodesInto(this)
            VfxModuleTypes.registerInto(this)
            SoundFilterTypes.registerInto(this)
        }
        return Json {
            serializersModule = module
            prettyPrint = true
            prettyPrintIndent = "  "
            ignoreUnknownKeys = true
            encodeDefaults = false
            allowComments = true
            allowTrailingComma = true
            allowSpecialFloatingPointValues = true
            classDiscriminator = "type"
        }
    }
}
