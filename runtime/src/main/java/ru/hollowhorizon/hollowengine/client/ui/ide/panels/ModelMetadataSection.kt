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
        "hollowengine.gui.model_editor.metadata".lang,
        expanded,
        id = "model-section-metadata",
        onToggle = onToggle,
    ) {
        ToggleRow("hollowengine.gui.model_editor.preload".lang, metadata.preload) {
            update(metadata.copy(preload = it))
        }
        ToggleRow(
            "hollowengine.gui.model_editor.frustum_culling".lang,
            metadata.frustumCulling,
            help = "hollowengine.gui.model_editor.frustum_culling_hint".lang,
        ) {
            update(metadata.copy(frustumCulling = it))
        }

        FieldLabel(
            "hollowengine.gui.model_editor.animation_controller".lang,
            "hollowengine.gui.model_editor.animation_controller_hint".lang,
        )
        CompositionLocalProvider(LocalInspectorAssetPath provides modelPath.takeIf(String::isNotBlank)) {
            AssetPathField(
                value = metadata.animationController?.toString().orEmpty(),
                label = "hollowengine.gui.model_editor.animation_controller".lang,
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
            "hollowengine.gui.model_editor.material_renames".lang,
            "hollowengine.gui.model_editor.material_renames_hint".lang,
        )
        val materialNames = remember(loaded, metadata.materials) {
            (loaded?.materialSlots?.slots?.map { it.name }.orEmpty() + metadata.materials.values).filter { it.isNotBlank() }
                .distinct().sorted()
        }
        if (materialNames.isEmpty()) {
            Text("hollowengine.gui.model_editor.no_materials".lang, tags = listOf("model-empty"))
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
                            placeholder = "hollowengine.gui.model_editor.material_alias_placeholder".lang,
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
