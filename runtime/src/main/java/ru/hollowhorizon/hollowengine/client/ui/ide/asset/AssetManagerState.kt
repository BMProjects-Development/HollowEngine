package ru.hollowhorizon.hollowengine.client.ui.ide.asset

import androidx.compose.runtime.*
import net.minecraft.server.packs.resources.ResourceManager
import ru.hollowhorizon.hollowengine.generated.Lang

@Stable
internal class AssetManagerState {
    var refreshRevision by mutableIntStateOf(0)
    var remoteConnection by mutableStateOf<Any?>(null)
    var remoteRefreshRevision by mutableIntStateOf(-1)
    var remoteLifecycleRevision by mutableIntStateOf(-1)
    val indexes = mutableStateMapOf<AssetResourceScope, AssetIndex>()
    val localLoading = mutableStateMapOf<AssetResourceScope, Boolean>()
    val localErrors = mutableStateMapOf<AssetResourceScope, String>()
    val localLoadTokens = mutableMapOf<AssetResourceScope, Any>()
    val localLoadKeys = mutableMapOf<AssetResourceScope, AssetLoadKey>()
    val expanded = mutableStateMapOf<String, Boolean>()

    fun refresh() {
        refreshRevision++
    }
}

internal data class AssetLoadKey(
    val manager: ResourceManager,
    val refreshRevision: Int,
    val lifecycleRevision: Int,
    val projectRevision: Long,
)

internal enum class AssetResourceFilter(val labelKey: String) {
    ALL(AssetManagerLang.FILTER_ALL),
    PROJECT(Lang.Hollowengine.Gui.Ide.Explorer.PROJECT_ONLY),
    OVERRIDDEN(AssetManagerLang.FILTER_OVERRIDDEN),
    UNTOUCHED(AssetManagerLang.FILTER_UNTOUCHED),
    HIDDEN(AssetManagerLang.FILTER_HIDDEN),
    ;

    fun accepts(entry: AssetEntry): Boolean {
        val file = (entry as? AssetEntry.File)?.file ?: return true
        return when (this) {
            ALL -> true
            PROJECT -> file.state == AssetResourceState.PROJECT
            OVERRIDDEN -> file.state == AssetResourceState.OVERRIDDEN
            UNTOUCHED -> file.state == AssetResourceState.UNTOUCHED
            HIDDEN -> file.state == AssetResourceState.HIDDEN
        }
    }
}
