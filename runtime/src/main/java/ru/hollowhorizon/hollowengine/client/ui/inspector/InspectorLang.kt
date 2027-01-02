package ru.hollowhorizon.hollowengine.client.ui.inspector

import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.generated.Assets

/** Wording shared by every inspector, whichever editor opened it. */
object InspectorLang {
    private const val ROOT = "hollowengine.gui.inspector."

    val nothingSelected: String get() = (ROOT + "nothing_selected").lang
    val notSet: String get() = (ROOT + "not_set").lang
    val emptyList: String get() = (ROOT + "empty_list").lang
    val add: String get() = (ROOT + "add").lang
    val remove: String get() = (ROOT + "remove").lang
    val pick: String get() = (ROOT + "pick").lang
    val search: String get() = (ROOT + "search").lang
    val nothingFound: String get() = (ROOT + "nothing_found").lang
    val openAsset: String get() = (ROOT + "open_asset").lang
    val createAsset: String get() = (ROOT + "create_asset").lang
    val close: String get() = (ROOT + "close").lang
    val animate: String get() = (ROOT + "animate").lang
    val stopAnimating: String get() = (ROOT + "stop_animating").lang

    fun assetMissing(path: String): String = (ROOT + "asset_missing").lang.format(path)
    fun useAsset(path: String): String = (ROOT + "asset_use").lang.format(path)

    fun unsupported(type: String): String = (ROOT + "unsupported").lang.format(type)
}

internal object InspectorIcons {
    const val DRIVER = Assets.Hollowengine.Textures.Gui.Icons.DRIVER_ID
    const val CURVE = Assets.Hollowengine.Textures.Gui.Icons.CURVE_ID
    const val ADD = Assets.Hollowengine.Textures.Gui.Icons.ADD_ID
    const val REMOVE = Assets.Hollowengine.Textures.Gui.Icons.REMOVE_ID
    const val FOLDER = Assets.Hollowengine.Textures.Gui.Icons.FOLDER_ID
    const val OPEN = Assets.Hollowengine.Textures.Gui.Icons.LINK_ID
    const val NEW_FILE = Assets.Hollowengine.Textures.Gui.Icons.Actions.NEW_FILE_ID
    const val SEARCH = Assets.Hollowengine.Textures.Gui.Icons.SEARCH_ID
    const val CLOSE = Assets.Hollowengine.Textures.Gui.Icons.CROSS_ID
}
