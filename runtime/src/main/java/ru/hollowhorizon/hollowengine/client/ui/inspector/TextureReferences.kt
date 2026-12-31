package ru.hollowhorizon.hollowengine.client.ui.inspector

import androidx.compose.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.texture.MissingTextureAtlasSprite
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.ui.ide.asset.AssetManagerLifecycle
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.files.EngineAssets
import ru.hollowhorizon.hollowengine.common.models.TexturePresets
import kotlin.coroutines.resume

/** A model may register an embedded texture without publishing a file with the same name. */
internal suspend fun textureReferenceExists(
    path: String, presets: Boolean,
    file: suspend (ResourceLocation) -> Boolean,
    registered: suspend (ResourceLocation) -> Boolean,
): Boolean {
    val value = path.trim()
    if (value.isEmpty() || presets && TexturePresets.isPreset(value)) return true
    val location = ResourceLocation.tryParse(value) ?: return false
    return file(location) || registered(location)
}

/** Leave the field unmarked while the render thread checks its own texture registry. */
@Composable
internal fun textureValidator(value: String, presets: Boolean = false): (String) -> Boolean {
    val path = value.trim()
    val revision = AssetManagerLifecycle.clientRevision
    var valid by remember(path, presets, revision) { mutableStateOf(true) }
    LaunchedEffect(path, presets, revision) {
        val client = Minecraft.getInstance() ?: return@LaunchedEffect
        valid = textureReferenceExists(path, presets, file = { id ->
            withContext(Dispatchers.IO) { EngineAssets.exists(id, LogicalSide.CLIENT) }
        }, registered = { id ->
            suspendCancellableCoroutine { result ->
                client.execute {
                    if (!result.isActive) return@execute
                    val missing = MissingTextureAtlasSprite.getTexture()
                    result.resume(id == MissingTextureAtlasSprite.getLocation() ||
                        client.textureManager.getTexture(id, missing) !== missing)
                }
            }
        })
    }
    val available = valid
    return remember(path, available) { { candidate -> candidate == path && available } }
}
