package ru.hollowhorizon.hollowengine.common.vfx

import kotlinx.serialization.json.Json
import kotlinx.serialization.modules.SerializersModule
import ru.hollowhorizon.hollowengine.common.sounds.SoundFilterTypes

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
            val revision = VfxModuleRevision.current
            cached?.takeIf { cachedRevision == revision }?.let { return it }

            return build().also {
                cached = it
                cachedRevision = revision
            }
        }

    private fun build(): Json {
        val module = SerializersModule {
            VfxNodeTypes.registerInto(this)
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
