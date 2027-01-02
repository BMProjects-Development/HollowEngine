package ru.hollowhorizon.hollowengine.client.ui.ide.panels

import androidx.compose.runtime.*
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.models.internal.Model
import ru.hollowhorizon.hollowengine.client.models.internal.manager.AnimatorAssets
import ru.hollowhorizon.hollowengine.client.models.internal.manager.HollowModelManager
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeOverlay
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.ui.widgets.ModelViewerState
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.colliders.ServerColliderAssets
import ru.hollowhorizon.hollowengine.common.files.CompanionMeta
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager
import ru.hollowhorizon.hollowengine.common.files.writeProjectFile
import ru.hollowhorizon.hollowengine.common.models.ModelMetadata
import java.nio.file.Files
import java.nio.file.Path
import ru.hollowhorizon.hollowengine.generated.Lang

/**
 * Reads and persists `<model>.hemeta/index.toml` alongside a model file and keeps
 * [HollowModelManager] / [ServerColliderAssets] caches synchronized.
 */
internal object ModelMetadataStorage {
    fun read(
        modelPath: String,
        modelId: ResourceLocation,
        rootDir: Path = DirectoryManager.HOLLOW_ENGINE,
    ): ModelMetadata {
        val indexFile = rootDir.resolve(CompanionMeta.indexPath(modelPath))
        if (Files.isRegularFile(indexFile)) {
            return ModelMetadata.parse(Files.readString(indexFile), modelId.toString())
        }
        return HollowModelManager.metadata(modelId)
    }

    fun save(
        modelPath: String,
        modelId: ResourceLocation,
        metadata: ModelMetadata,
        rootDir: Path = DirectoryManager.HOLLOW_ENGINE,
        onSaved: () -> Unit = {},
    ) {
        val indexFile = rootDir.resolve(CompanionMeta.indexPath(modelPath))
        indexFile.parent?.let { Files.createDirectories(it) }
        writeProjectFile(indexFile, ModelMetadata.format(metadata).toByteArray(Charsets.UTF_8))
        HollowModelManager.updateMetadata(modelId, metadata)
        ServerColliderAssets.invalidate(modelId.toString())
        onSaved()
    }
}

/**
 * Sidebar inspector section editing the model's `<model>.hemeta/index.toml` metadata directly
 * inside [ModelEditorPanel].
 */
@Composable
internal fun ModelMetadataSection(
    modelPath: String,
    viewer: ModelViewerState,
    loaded: Model?,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val modelId = ResourceLocation.tryParse(viewer.model) ?: return
    var metadata by remember(modelPath) { mutableStateOf(ModelMetadataStorage.read(modelPath, modelId)) }

    fun update(next: ModelMetadata) {
        if (next == metadata) return
        metadata = next
        ModelMetadataStorage.save(modelPath, modelId, next) { HollowIdeOverlay.refreshProject() }
    }

    CollapsibleSection(
        Lang.Hollowengine.Gui.ModelEditor.METADATA.lang,
        expanded,
        id = "model-section-metadata",
        onToggle = onToggle,
    ) {
        ToggleRow(Lang.Hollowengine.Gui.ModelEditor.PRELOAD.lang, metadata.preload) {
            update(metadata.copy(preload = it))
        }
        ToggleRow(
            Lang.Hollowengine.Gui.ModelEditor.FRUSTUM_CULLING.lang,
            metadata.frustumCulling,
            help = Lang.Hollowengine.Gui.ModelEditor.FRUSTUM_CULLING_HINT.lang,
        ) {
            update(metadata.copy(frustumCulling = it))
        }

        FieldLabel(
            Lang.Hollowengine.Gui.ModelEditor.ANIMATION_CONTROLLER.lang,
            Lang.Hollowengine.Gui.ModelEditor.ANIMATION_CONTROLLER_HINT.lang,
        )
        CompositionLocalProvider(LocalInspectorAssetPath provides modelPath.takeIf(String::isNotBlank)) {
            AssetPathField(
                value = metadata.animationController?.toString().orEmpty(),
                label = Lang.Hollowengine.Gui.ModelEditor.ANIMATION_CONTROLLER.lang,
                id = "model-meta-controller",
                candidates = { host -> host.assets(EditorAssetRegistry.extensionsOf("animator")) },
                exists = { path ->
                    ResourceLocation.tryParse(path)?.let { AnimatorAssets.get(it) != null } == true || resourceExists(path)
                },
                canOpen = true,
                createExtensions = EditorAssetRegistry.extensionsOf("animator"),
            ) { typed ->
                val trimmed = typed.trim()
                val controller = if (trimmed.isEmpty()) null else ResourceLocation.tryParse(trimmed)
                if (trimmed.isEmpty() || controller != null) {
                    update(metadata.copy(animationController = controller))
                }
            }
        }

        FieldLabel(
            Lang.Hollowengine.Gui.ModelEditor.MATERIAL_RENAMES.lang,
            Lang.Hollowengine.Gui.ModelEditor.MATERIAL_RENAMES_HINT.lang,
        )
        val materialNames = remember(loaded, metadata.materials) {
            (loaded?.materialNames.orEmpty() + metadata.materials.values).filter { it.isNotBlank() }
                .distinct().sorted()
        }
        if (materialNames.isEmpty()) {
            Text(Lang.Hollowengine.Gui.ModelEditor.NO_MATERIALS.lang, tags = listOf("model-empty"))
        } else {
            materialNames.forEach { loadedName ->
                key(loadedName) {
                    var draft by remember(modelPath, loadedName) {
                        mutableStateOf(metadata.renameOf(loadedName).orEmpty())
                    }
                    Row(modifier = Modifier.size(100.percent).gap(3.px).alignItems(vertical = UiAlign.CENTER)) {
                        Text(
                            loadedName,
                            tags = listOf("insp-inline-label"),
                            modifier = Modifier.size(84.px, UiLength.Fit),
                        )
                        TextField(
                            value = draft,
                            id = "model-meta-mat-$loadedName",
                            fontSize = 9f,
                            placeholder = Lang.Hollowengine.Gui.ModelEditor.MATERIAL_ALIAS_PLACEHOLDER.lang,
                            tags = listOf("insp-input", "insp-inline-input"),
                            modifier = Modifier.size(0.px, 22.px).grow(1f),
                            onChange = { typed ->
                                draft = typed
                                val alias = typed.trim()
                                val nextMaterials = LinkedHashMap<String, String>()
                                metadata.materials.forEach { (k, v) ->
                                    if (v != loadedName) nextMaterials[k] = v
                                }
                                if (alias.isNotEmpty()) nextMaterials[alias] = loadedName
                                update(metadata.copy(materials = nextMaterials))
                            },
                        )
                    }
                }
            }
        }
    }
}
