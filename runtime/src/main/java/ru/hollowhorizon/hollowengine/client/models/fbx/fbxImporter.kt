package ru.hollowhorizon.hollowengine.client.models.fbx

import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.models.internal.Model
import ru.hollowhorizon.hollowengine.client.models.internal.manager.ModelLoader
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.files.EngineAssets
import java.nio.ByteBuffer
import java.nio.ByteOrder

object FbxModelLoader: ModelLoader {
    override val supportedFormats = setOf("fbx")

    override suspend fun load(location: ResourceLocation, side: LogicalSide): Model {
        return import(location, side).convert(location, side)
    }

    fun import(location: ResourceLocation, side: LogicalSide = LogicalSide.CLIENT): Document {
        return parse(EngineAssets.readBytesOrThrow(location, side))
    }

    fun parse(data: ByteArray): Document {
        val bytes = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        val tokens = ArrayList<Token>()
        val isBinary = data.size >= 18 && String(data, 0, 18, Charsets.US_ASCII) == "Kaydara FBX Binary"
        if (isBinary) {
            tokenizeBinary(tokens, bytes)
        } else tokenize(tokens, bytes)

        val parser = Parser(tokens, isBinary)

        return Document(parser)
    }
}
