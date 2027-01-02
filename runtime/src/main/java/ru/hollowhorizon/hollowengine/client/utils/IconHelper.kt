package ru.hollowhorizon.hollowengine.client.utils

import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.common.sounds.SoundSource
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Assets.Hollowengine.Textures.Gui.Icons.Files as FileIcon

object IconHelper {
    val Icons = Assets.Hollowengine.Textures.Gui.Icons

    fun forPath(path: String, isFolder: Boolean = false, isOpened: Boolean = false): ResourceLocation {
        return when {
            isFolder -> {
                if(isOpened) {
                    when (path) {
                        "assets" -> Icons.FOLDER_ASSETS_OPEN
                        "data" -> Icons.FOLDER_DATA_OPEN
                        "scripts" -> Icons.FOLDER_SCRIPTS_OPEN
                        "npcs" -> Icons.FOLDER_NPCS_OPEN
                        "camera" -> Icons.FOLDER_CAMERA_OPEN
                        else -> Icons.FOLDER_OPEN
                    }
                } else {
                    when (path) {
                        "assets" -> Icons.FOLDER_ASSETS
                        "data" -> Icons.FOLDER_DATA
                        "scripts" -> Icons.FOLDER_SCRIPTS
                        "npcs" -> Icons.FOLDER_NPCS
                        "camera" -> Icons.FOLDER_CAMERA
                        else -> Icons.FOLDER
                    }
                }
            }

            else -> forFile(path)
        }
    }

    /**
     * The icon of a file, by what it is: the engine's own formats first, since several of them end in a
     * suffix another format also uses (`.node.kts` is a `.kts`, `.geo.json` is a `.json`).
     */
    fun forFile(path: String): ResourceLocation {
        val name = path.substringAfterLast('/').lowercase()
        return FileIcons.firstOrNull { (suffixes, _) -> suffixes.any(name::endsWith) }?.second
            ?: if (name.substringAfterLast('.') in SoundSource.fileExtensions) FileIcon.SOUND
            else FileIcon.FILE
    }

    private val FileIcons: List<Pair<List<String>, ResourceLocation>> = listOf(
        listOf(".node.kts") to FileIcon.SCRIPT_NODE,
        listOf(".ui.kts") to FileIcon.SCRIPT_UI,
        listOf(".startup.kts") to FileIcon.SCRIPT_STARTUP,
        listOf(".reload.kts") to FileIcon.SCRIPT_RELOAD,
        listOf(".mixin.kts") to FileIcon.SCRIPT_MIXIN,
        listOf(".kts", ".kt") to FileIcon.SCRIPT,
        listOf(".vfx") to FileIcon.EFFECT,
        listOf(".prefab") to FileIcon.PREFAB,
        listOf(".cut") to FileIcon.CUTSCENE,
        listOf(".anim") to FileIcon.ANIM,
        listOf(".material", ".post", ".shaderfunc") to FileIcon.SHADER,
        listOf(".animator") to FileIcon.ANIMATOR,
        listOf(".story") to FileIcon.STORY,
        listOf(".hss") to FileIcon.STYLE,
        listOf(".bc") to FileIcon.BLOCKS,
        listOf(".gltf", ".glb", ".fbx", ".geo.json", ".obj", ".bbmodel") to FileIcon.MODEL,
        listOf(".json", ".json5", ".mcmeta") to FileIcon.DATA,
        listOf(".png", ".jpg", ".jpeg", ".gif") to FileIcon.IMAGE,
        listOf(".ogg", ".mp3", ".wav") to FileIcon.SOUND,
        listOf(".mp4", ".avi", ".mov") to FileIcon.VIDEO,
        listOf(".zip", ".rar", ".jar") to FileIcon.ARCHIVE,
        listOf(".txt", ".md", ".yml", ".yaml", ".toml", ".properties", ".lang", ".cfg") to FileIcon.TEXT,
    )
}
