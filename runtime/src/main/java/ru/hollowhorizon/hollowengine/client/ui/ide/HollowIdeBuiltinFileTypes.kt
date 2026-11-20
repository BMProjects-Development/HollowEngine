package ru.hollowhorizon.hollowengine.client.ui.ide

import ru.hollowhorizon.hollowengine.client.ui.ide.files.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.sounds.AudioFileExtensions
import ru.hollowhorizon.hollowengine.client.ui.ide.files.prefab.PrefabEditorPanel
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefab
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefabs
import ru.hollowhorizon.hollowengine.common.utils.rl

internal fun registerBuiltinProjectActions() {
    ScenePrefabs.sandbox
    HollowIdeExtensionPoints.PROJECT_ACTIONS.register(
        "hollowengine:prefab".rl,
        HollowIdeProjectActionProvider { context ->
            if (!context.isDirectory || !ScenePrefabs.isPrefabDirectory(context.path)) {
                return@HollowIdeProjectActionProvider emptyList()
            }
            listOf(
                HollowIdeProjectAction(
                    id = "new_prefab",
                    label = "hollowengine.gui.ide.objects.new_prefab",
                    icon = PartIcons.BONE,
                ) { action ->
                    val title = "hollowengine.gui.ide.objects.new_prefab".lang
                    action.ide.createFile(action.path, title, "prefab", ScenePrefab.EXTENSION) {
                        ScenePrefab.empty().bytes()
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
    rigEditor: HollowIdeFileEditor,
    vfxEditor: HollowIdeFileEditor,
    montageEditor: HollowIdeFileEditor,
    shaderGraphEditor: HollowIdeFileEditor,
    textEditor: HollowIdeFileEditor,
) {
    register(
        HollowIdeFileType.extensions(
            id = "prefab",
            extensions = listOf(ScenePrefab.EXTENSION),
            priority = 278,
            loader = { _, bytes -> HollowIdePrefabDocument(bytes) },
            editor = { PrefabEditorPanel(it) },
        ),
    )
    register(
        HollowIdeFileType.extensions(
            id = "material",
            extensions = listOf(".material"),
            priority = 285,
            loader = { _, bytes -> HollowIdeShaderGraphDocument(bytes) },
            editor = shaderGraphEditor,
        ),
    )
    register(
        HollowIdeFileType.extensions(
            id = "vfx",
            extensions = listOf(".vfx"),
            priority = 280,
            loader = { _, bytes -> HollowIdeVfxDocument(bytes) },
            editor = vfxEditor,
        ),
    )
    register(
        HollowIdeFileType.extensions(
            id = "montage",
            extensions = listOf(".montage"),
            priority = 275,
            loader = { _, bytes -> HollowIdeMontageDocument(bytes) },
            editor = montageEditor,
        ),
    )
    register(
        HollowIdeFileType.extensions(
            id = "rig",
            extensions = listOf(".rig"),
            priority = 270,
            loader = { _, bytes -> HollowIdeRigDocument(bytes) },
            editor = rigEditor,
        ),
    )
    register(
        HollowIdeFileType.extensions(
            id = "animator",
            extensions = listOf(".animator"),
            priority = 260,
            loader = { _, bytes -> HollowIdeAnimatorDocument(bytes) },
            editor = animatorEditor,
        ),
    )
    register(
        HollowIdeFileType.extensions(
            id = "model",
            extensions = listOf(".gltf", ".glb", ".fbx", ".geo.json", ".bbmodel"),
            priority = 200,
            requiresContent = false,
            loader = { _, _ -> HollowIdeReadOnlyDocument },
            editor = modelEditor,
        ),
    )
    register(
        HollowIdeFileType.extensions(
            id = "video",
            extensions = listOf(".mp4"),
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
