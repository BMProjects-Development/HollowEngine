package ru.hollowhorizon.hollowengine.client.ui.ide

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

internal fun isInsideAssetNamespace(path: String): Boolean {
    val clean = path.replace('\\', '/').trim('/')
    return clean.startsWith("assets/") && clean.length > "assets/".length
}

internal fun registerBuiltinProjectActions() {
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
                    label = "hollowengine.gui.ide.project.menu.prefab",
                    icon = prefabIcon,
                    section = HollowIdeProjectActionSection.CREATE,
                    children = PrefabTemplate.entries.map { template ->
                        val key = if (template == PrefabTemplate.OBJECT) "hollowengine.gui.ide.objects.new_prefab"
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
                    label = "hollowengine.gui.ide.project.new_companion_animation",
                    icon = IconHelper.forFile("animation.anim").toString(),
                    section = HollowIdeProjectActionSection.CREATE,
                ) { action ->
                    action.ide.createFile(
                        directory = companionDir,
                        title = "hollowengine.gui.ide.project.new_companion_animation".lang,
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
                    label = "hollowengine.gui.ide.project.new_companion_animator",
                    icon = IconHelper.forFile("animator.animator").toString(),
                    section = HollowIdeProjectActionSection.CREATE,
                ) { action ->
                    action.ide.createFile(
                        directory = companionDir,
                        title = "hollowengine.gui.ide.project.new_companion_animator".lang,
                        suggestedName = "animator",
                        extension = ".animator",
                    ) {
                        AnimatorNbt.write(Animator())
                    }
                },
                HollowIdeProjectAction(
                    id = "new_companion_file",
                    label = "hollowengine.gui.ide.project.new_companion_file",
                    icon = ProjectMenuIcons.NEW_FILE,
                    section = HollowIdeProjectActionSection.CREATE,
                ) { action ->
                    action.ide.createFile(
                        directory = companionDir,
                        title = "hollowengine.gui.ide.project.new_companion_file".lang,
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
    register(
        HollowIdeFileType.extensions(
            id = "material",
            extensions = listOf(".material"),
            priority = 285,
            loader = { path, bytes -> HollowIdeShaderGraphDocument(bytes, locked = path.startsWith("resource://")) },
            editor = shaderGraphEditor,
        ),
    )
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
