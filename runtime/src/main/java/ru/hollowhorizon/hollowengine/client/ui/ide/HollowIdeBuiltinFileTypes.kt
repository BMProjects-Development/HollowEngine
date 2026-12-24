package ru.hollowhorizon.hollowengine.client.ui.ide

import ru.hollowhorizon.hollowengine.client.ui.ide.files.shadergraph.shaderAssetChanged
import ru.hollowhorizon.hollowengine.client.shadergraph.FUNCTION_EXTENSION
import ru.hollowhorizon.hollowengine.client.shadergraph.SLANG_ICON
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderGraphFormat
import ru.hollowhorizon.hollowengine.client.shadergraph.defaultFunctionGraph
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animation.animationId
import ru.hollowhorizon.hollowengine.client.ui.ide.files.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.scene.SceneEditorPanel
import ru.hollowhorizon.hollowengine.client.ui.ide.files.sounds.AudioFileExtensions
import ru.hollowhorizon.hollowengine.client.ui.inspector.EditorAssetRegistry
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefab
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefabs
import ru.hollowhorizon.hollowengine.common.utils.rl

internal fun registerBuiltinProjectActions() {
    ScenePrefabs.sandbox
    HollowIdeExtensionPoints.PROJECT_ACTIONS.register(
        "hollowengine:shader_function".rl,
        HollowIdeProjectActionProvider { context ->
            if (!context.isDirectory || !context.path.matches(Regex("assets/[^/]+/shaders(?:/.*)?"))) {
                return@HollowIdeProjectActionProvider emptyList()
            }
            val graphKey = "hollowengine.gui.shadergraph.new_function"
            val slangKey = "hollowengine.gui.shadergraph.new_slang"
            listOf(
                HollowIdeProjectAction("new_shader_function", graphKey, "hollowengine:textures/gui/icons/files/shader.svg") { action ->
                    action.ide.createFile(action.path, graphKey.lang, "function", FUNCTION_EXTENSION) {
                        ShaderGraphFormat.write(defaultFunctionGraph()).encodeToByteArray()
                    }
                },
                HollowIdeProjectAction("new_slang", slangKey, SLANG_ICON) { action ->
                    action.ide.createFile(action.path, slangKey.lang, "effect", ".slang") {
                        "float effect(float value)\n{\n    return value;\n}\n".encodeToByteArray()
                    }
                }
            )
        },
    )
    HollowIdeExtensionPoints.PROJECT_ACTIONS.register(
        "hollowengine:prefab".rl,
        HollowIdeProjectActionProvider { context ->
            if (!context.isDirectory || !ScenePrefabs.isPrefabDirectory(context.path)) {
                return@HollowIdeProjectActionProvider emptyList()
            }
            PrefabTemplate.entries.map { template ->
                val key = if (template == PrefabTemplate.OBJECT) "hollowengine.gui.ide.objects.new_prefab"
                    else "hollowengine.gui.prefab.new_${template.name.lowercase()}"
                HollowIdeProjectAction(
                    id = "new_${template.fileName}",
                    label = key,
                    icon = PartIcons.BONE,
                ) { action ->
                    action.ide.createFile(action.path, key.lang, template.fileName, ScenePrefab.EXTENSION) {
                        template.create().bytes()
                    }
                }
            }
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
            id = "shadergraph",
            extensions = listOf(FUNCTION_EXTENSION),
            priority = 285,
            loader = { path, bytes ->
                HollowIdeShaderGraphDocument(bytes, locked = path.startsWith("resource://"), function = true)
            },
            editor = shaderGraphEditor,
            onLocalChange = ::shaderAssetChanged,
        ),
    )
    register(
        HollowIdeFileType.extensions(
            id = "material",
            extensions = listOf(".material"),
            priority = 285,
            loader = { path, bytes -> HollowIdeShaderGraphDocument(bytes, locked = path.startsWith("resource://")) },
            editor = shaderGraphEditor,
            onLocalChange = ::shaderAssetChanged,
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
        HollowIdeFileType.extensions(
            id = "slang",
            extensions = listOf(".slang"),
            loader = HollowIdeTextDocument::open,
            editor = textEditor,
            onLocalChange = ::shaderAssetChanged,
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
