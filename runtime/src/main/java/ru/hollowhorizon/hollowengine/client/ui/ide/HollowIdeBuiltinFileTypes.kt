package ru.hollowhorizon.hollowengine.client.ui.ide

import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderGraph
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderGraphFormat
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeLibrary
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderTarget
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animation.animationId
import ru.hollowhorizon.hollowengine.client.ui.ide.files.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.scene.SceneEditorPanel
import ru.hollowhorizon.hollowengine.client.ui.ide.files.sounds.AudioFileExtensions
import ru.hollowhorizon.hollowengine.client.ui.inspector.EditorAssetRegistry
import ru.hollowhorizon.hollowengine.client.utils.IconHelper
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.animation.AnimationAsset
import ru.hollowhorizon.hollowengine.common.animation.AnimationAssets
import ru.hollowhorizon.hollowengine.common.animation.AnimationFormat
import ru.hollowhorizon.hollowengine.common.files.CompanionMeta
import ru.hollowhorizon.hollowengine.common.files.EngineAssets
import ru.hollowhorizon.hollowengine.common.models.Animator
import ru.hollowhorizon.hollowengine.common.models.AnimatorNbt
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefab
import ru.hollowhorizon.hollowengine.common.utils.rl
import ru.hollowhorizon.hollowengine.generated.Lang

internal fun isInsideAssetNamespace(path: String): Boolean {
    val clean = path.replace('\\', '/').trim('/')
    return clean.startsWith("assets/") && clean.length > "assets/".length
}

internal fun registerBuiltinProjectActions() {
    HollowIdeExtensionPoints.PROJECT_ACTIONS.register(
        "hollowengine:shader_graph".rl,
        HollowIdeProjectActionProvider { context ->
            if (!context.isDirectory || !isInsideAssetNamespace(context.path)) emptyList()
            else shaderGraphActions()
        },
    )
    HollowIdeExtensionPoints.PROJECT_ACTIONS.register(
        "hollowengine:prefab".rl,
        HollowIdeProjectActionProvider { context ->
            if (!context.isDirectory || !isInsideAssetNamespace(context.path)) {
                return@HollowIdeProjectActionProvider emptyList()
            }
            val prefabIcon = IconHelper.forFile("prefab.prefab").toString()
            listOf(
                HollowIdeProjectAction(
                    id = "prefab",
                    label = Lang.Hollowengine.Gui.Ide.Project.Menu.PREFAB,
                    icon = prefabIcon,
                    section = HollowIdeProjectActionSection.CREATE,
                    children = PrefabTemplate.entries.map { template ->
                        val key = if (template == PrefabTemplate.OBJECT) Lang.Hollowengine.Gui.Ide.Objects.NEW_PREFAB
                        else "hollowengine.gui.prefab.new_${template.name.lowercase()}"
                        HollowIdeProjectAction(
                            id = "new_${template.fileName}",
                            label = key,
                            icon = prefabIcon,
                        ) { action ->
                            action.ide.createFile(action.path, key.lang, template.fileName, ScenePrefab.EXTENSION) {
                                template.create().bytes()
                            }
                        }
                    },
                ),
            )
        },
    )
    HollowIdeExtensionPoints.PROJECT_ACTIONS.register(
        "hollowengine:companion_assets".rl,
        HollowIdeProjectActionProvider { context ->
            if (context.isDirectory || !isInsideAssetNamespace(context.path) || !EditorAssetRegistry.supportsCompanionDir(context.path)) {
                return@HollowIdeProjectActionProvider emptyList()
            }
            val companionDir = CompanionMeta.companionFolderPath(context.path)
            val ownerRef = EngineAssets.locationOfProjectPath(context.path)?.toString().orEmpty()
            listOf(
                HollowIdeProjectAction(
                    id = "new_companion_animation",
                    label = Lang.Hollowengine.Gui.Ide.Project.NEW_COMPANION_ANIMATION,
                    icon = IconHelper.forFile("animation.anim").toString(),
                    section = HollowIdeProjectActionSection.CREATE,
                ) { action ->
                    action.ide.createFile(
                        directory = companionDir,
                        title = Lang.Hollowengine.Gui.Ide.Project.NEW_COMPANION_ANIMATION.lang,
                        suggestedName = "animation",
                        extension = AnimationAssets.SUFFIX,
                    ) {
                        AnimationFormat.write(
                            AnimationAsset(previewTarget = ownerRef, companionOwner = ownerRef, duration = 5f)
                        )
                    }
                },
                HollowIdeProjectAction(
                    id = "new_companion_animator",
                    label = Lang.Hollowengine.Gui.Ide.Project.NEW_COMPANION_ANIMATOR,
                    icon = IconHelper.forFile("animator.animator").toString(),
                    section = HollowIdeProjectActionSection.CREATE,
                ) { action ->
                    action.ide.createFile(
                        directory = companionDir,
                        title = Lang.Hollowengine.Gui.Ide.Project.NEW_COMPANION_ANIMATOR.lang,
                        suggestedName = "animator",
                        extension = ".animator",
                    ) {
                        AnimatorNbt.write(Animator())
                    }
                },
                HollowIdeProjectAction(
                    id = "new_companion_file",
                    label = Lang.Hollowengine.Gui.Ide.Project.NEW_COMPANION_FILE,
                    icon = ProjectMenuIcons.NEW_FILE,
                    section = HollowIdeProjectActionSection.CREATE,
                ) { action ->
                    action.ide.createFile(
                        directory = companionDir,
                        title = Lang.Hollowengine.Gui.Ide.Project.NEW_COMPANION_FILE.lang,
                        suggestedName = "file.txt",
                        extension = "",
                    ) {
                        ByteArray(0)
                    }
                },
            )
        },
    )
}

private fun shaderGraphActions(): List<HollowIdeProjectAction> {
    val icon = IconHelper.forFile("shader${ShaderTarget.SURFACE.extension}").toString()
    fun template(name: String, target: ShaderTarget, create: () -> ShaderGraph): HollowIdeProjectAction {
        val label = "hollowengine.gui.ide.project.menu.$name"
        return HollowIdeProjectAction("new_$name", label, icon, HollowIdeProjectActionSection.CREATE) { action ->
            action.ide.createFile(action.path, label.lang, name, target.extension) {
                ShaderGraphFormat.write(create()).toByteArray()
            }
        }
    }
    return listOf(
        HollowIdeProjectAction(
            id = "material",
            label = Lang.Hollowengine.Gui.Ide.Project.Menu.MATERIAL,
            icon = icon,
            section = HollowIdeProjectActionSection.CREATE,
            children = listOf(
                template("pbr", ShaderTarget.SURFACE, ShaderNodeLibrary::defaultPbr),
                template("unlit", ShaderTarget.SURFACE, ShaderNodeLibrary::defaultSurface),
                HollowIdeProjectAction(
                    id = "volume",
                    label = Lang.Hollowengine.Gui.Ide.Project.Menu.VOLUME,
                    icon = icon,
                    section = HollowIdeProjectActionSection.CREATE,
                    children = ShaderNodeLibrary.volumeTemplates.map { name ->
                        template(name, ShaderTarget.SURFACE) { ShaderNodeLibrary.defaultVolume(name) }
                    },
                ),
            ),
        ),
        template("post", ShaderTarget.POST, ShaderNodeLibrary::defaultPost),
        template("shader_function", ShaderTarget.FUNCTION) { ShaderNodeLibrary.default(ShaderTarget.FUNCTION) },
    )
}

internal fun HollowIdeFileTypeRegistry.registerBuiltinFileTypes(
    modelEditor: HollowIdeFileEditor,
    imageEditor: HollowIdeFileEditor,
    videoEditor: HollowIdeFileEditor,
    audioEditor: HollowIdeFileEditor,
    animatorEditor: HollowIdeFileEditor,
    animationEditor: HollowIdeFileEditor,
    shaderGraphEditor: HollowIdeFileEditor,
    textEditor: HollowIdeFileEditor,
) {
    register(
        HollowIdeFileType.extensions(
            id = "prefab",
            extensions = listOf(ScenePrefab.EXTENSION),
            priority = 278,
            loader = { _, bytes -> HollowIdePrefabDocument(bytes) },
            editor = { SceneEditorPanel(it) },
        ),
    )
    for (target in ShaderTarget.entries) {
        register(
            HollowIdeFileType.extensions(
                id = target.extension.removePrefix("."),
                extensions = listOf(target.extension),
                priority = 285,
                loader = { path, bytes -> HollowIdeShaderGraphDocument(path, bytes, locked = path.startsWith("resource://")) },
                editor = shaderGraphEditor,
            ),
        )
    }
    register(
        HollowIdeFileType.extensions(
            id = "vfx",
            extensions = listOf(".vfx"),
            priority = 280,
            loader = { _, bytes -> HollowIdeVfxDocument(bytes) },
            editor = { SceneEditorPanel(it) },
        ),
    )
    register(
        HollowIdeFileType.extensions(
            id = "anim",
            extensions = EditorAssetRegistry.dotExtensionsOf("anim"),
            priority = 275,
            loader = { path, bytes -> HollowIdeAnimationDocument(bytes, locked = path.startsWith("resource://"), sourceId = animationId(path)) },
            editor = animationEditor,
        ),
    )
    register(
        HollowIdeFileType.extensions(
            id = "animator",
            extensions = EditorAssetRegistry.dotExtensionsOf("animator"),
            priority = 260,
            loader = { path, bytes -> HollowIdeAnimatorDocument(bytes, locked = path.startsWith("resource://")) },
            editor = animatorEditor,
        ),
    )
    register(
        HollowIdeFileType.extensions(
            id = "model",
            extensions = EditorAssetRegistry.dotExtensionsOf("model"),
            priority = 200,
            requiresContent = false,
            loader = { _, _ -> HollowIdeReadOnlyDocument },
            editor = modelEditor,
        ),
    )
    register(
        HollowIdeFileType.extensions(
            id = "video",
            extensions = EditorAssetRegistry.dotExtensionsOf("video"),
            priority = 150,
            requiresContent = false,
            loader = { _, _ -> HollowIdeReadOnlyDocument },
            editor = videoEditor,
        ),
    )
    register(
        HollowIdeFileType.extensions(
            id = "audio",
            extensions = AudioFileExtensions,
            priority = 140,
            requiresContent = false,
            loader = { _, _ -> HollowIdeReadOnlyDocument },
            editor = audioEditor,
        ),
    )
    register(
        HollowIdeFileType.extensions(
            id = "image",
            extensions = listOf(".png", ".jpg", ".jpeg"),
            priority = 100,
            loader = ::HollowIdeImageDocument,
            editor = imageEditor,
        ),
    )
    register(
        HollowIdeFileType.fallback(
            id = BuiltinTextFileTypeId,
            matcher = { _, bytes -> bytes.isProbablyText() },
            loader = HollowIdeTextDocument::open,
            editor = textEditor,
        ),
    )
}
