package ru.hollowhorizon.hollowengine.client.ui.inspector

import com.mojang.blaze3d.systems.RenderSystem
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderGraphFormat
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderMaterials
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeLibrary
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderTarget

internal class ShaderGraphAssetType(private val target: ShaderTarget) : EditorAssetType {
    override val id = target.extension.removePrefix(".")
    override val extensions = listOf(id)
    override val supportsVirtualResourceOpen = true
    override val defaultFileName = when (target) {
        ShaderTarget.SURFACE -> "material"
        ShaderTarget.POST -> "effect"
        ShaderTarget.FUNCTION -> "function"
    }
    override val creationLocation = AssetCreationLocation.ProjectAssets("materials")

    override fun listCandidates() = ShaderMaterials.graphs.filterValues { it.target == target }.keys

    override fun createBytes(context: AssetCreateContext) =
        ShaderGraphFormat.write(ShaderNodeLibrary.default(target)).toByteArray()

    override fun onCreated(context: AssetCreateContext, bytes: ByteArray) = refresh(context.reference)

    override fun onLocalSaved(projectPath: String, reference: String?) = refresh(reference)

    override fun onLocalRemoved(projectPath: String, reference: String?) = refresh(reference)

    private fun refresh(reference: String?) {
        val id = reference?.let(ResourceLocation::tryParse) ?: return
        RenderSystem.recordRenderCall { ShaderMaterials.refresh(listOf(id)) }
    }
}
