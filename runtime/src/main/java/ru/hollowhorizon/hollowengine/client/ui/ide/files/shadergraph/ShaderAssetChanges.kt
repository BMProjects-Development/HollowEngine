package ru.hollowhorizon.hollowengine.client.ui.ide.files.shadergraph

import com.mojang.blaze3d.systems.RenderSystem
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.client.shadergraph.FUNCTION_EXTENSION
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderGraph
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderGraphFormat
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderMaterials
import ru.hollowhorizon.hollowengine.client.ui.ide.normalizeInsideRoot
import ru.hollowhorizon.hollowengine.client.ui.ide.toReadablePathInsideRoot
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxShaders
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

internal fun shaderAssetChanged(path: String, content: (() -> ByteArray)?) {
    if (!path.startsWith("assets/")) return
    val changes = ShaderAssetChanges()
    changes.record(path) { content?.invoke()?.inputStream() }
    changes.publish()
}

internal class ShaderAssetChanges {
    private val sources = mutableMapOf<String, String?>()
    private val materials = mutableMapOf<String, ShaderGraph?>()

    fun record(path: String, open: () -> InputStream?) {
        val location = ShaderMaterials.locationOf(path)
        try {
            if (ShaderMaterials.isGraph(location)) {
                materials[location] = open()?.bufferedReader()?.use { ShaderGraphFormat.readMaterial(it.readText()) }
            } else {
                sources[location] = open()?.use(ShaderMaterials::readShaderSource)
            }
        } catch (e: Exception) {
            HollowEngine.LOGGER.warn("Could not read {}: {}", location, e.message)
            if (ShaderMaterials.isGraph(location)) materials[location] = null else sources[location] = null
        }
    }

    /** Remember old paths before a move or deletion, then read the surviving files before queuing the render call. */
    private val paths = linkedSetOf<Path>()

    private fun Path.inAssets(): Boolean {
        val relative = normalizeInsideRoot()?.toReadablePathInsideRoot() ?: return false
        return relative == "assets" || relative.startsWith("assets/")
    }

    fun collectDirectory(source: Path, destination: Path? = null) {
        if (Files.isDirectory(source, NOFOLLOW_LINKS)) collect(source, destination)
    }

    fun collect(root: Path, destination: Path? = null) {
        val trackOld = root.inAssets()
        val target = destination?.takeIf { it.inAssets() }
        if (!trackOld && target == null) return
        runCatching {
            Files.walk(root).use { files ->
                files.filter { file ->
                    val name = file.fileName.toString()
                    (name.endsWith(".slang") || name.endsWith(FUNCTION_EXTENSION) || ShaderMaterials.isGraph(name)) &&
                        Files.isRegularFile(file, NOFOLLOW_LINKS)
                }.forEach { file ->
                    if (trackOld) paths.add(file)
                    if (target != null) paths.add(target.resolve(root.relativize(file)))
                }
            }
        }.onFailure { HollowEngine.LOGGER.warn("Could not list shader assets in {}", root, it) }
    }

    fun publish() {
        for (file in paths) record(file.toReadablePathInsideRoot()) {
            if (Files.isRegularFile(file, NOFOLLOW_LINKS)) Files.newInputStream(file) else null
        }
        if (sources.isEmpty() && materials.isEmpty()) return
        RenderSystem.recordRenderCall {
            ShaderMaterials.assetsChanged(sources, materials).forEach(VfxShaders::invalidate)
        }
    }
}
