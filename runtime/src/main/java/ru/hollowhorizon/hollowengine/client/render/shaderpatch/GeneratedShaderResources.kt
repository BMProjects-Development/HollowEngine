package ru.hollowhorizon.hollowengine.client.render.shaderpatch

import net.minecraft.resources.ResourceLocation
import net.minecraft.server.packs.PackResources
import net.minecraft.server.packs.resources.Resource
import net.minecraft.server.packs.resources.ResourceProvider
import java.io.ByteArrayInputStream
import java.util.Optional

/** Serve a generated core program and resolve its external imports through the current resource packs. */
internal class GeneratedShaderResources(
    private val resources: ResourceProvider,
    private val pack: PackResources,
    name: String,
    json: String,
    stages: Map<String, String>,
) : ResourceProvider {
    private val files = buildMap {
        put("shaders/core/$name.json", json)
        stages.forEach { (extension, source) -> put("shaders/core/$name.$extension", source) }
    }

    override fun getResource(location: ResourceLocation): Optional<Resource> {
        val text = files[location.path].takeIf { location.namespace == ResourceLocation.DEFAULT_NAMESPACE }
            ?: return resources.getResource(location)
        return Optional.of(Resource(pack) { ByteArrayInputStream(text.toByteArray()) })
    }
}
