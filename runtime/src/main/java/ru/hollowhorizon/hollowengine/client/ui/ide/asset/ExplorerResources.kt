package ru.hollowhorizon.hollowengine.client.ui.ide.asset

import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.minecraft.client.Minecraft
import net.minecraft.server.packs.resources.ResourceManager
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.client.ui.ide.resourceRoot

internal data class ExplorerResources(
    val index: AssetIndex,
    val remote: Boolean,
    val loading: Boolean,
    val error: String?,
)

@Composable
internal fun explorerResources(
    state: AssetManagerState,
    scope: AssetResourceScope,
    recursive: Boolean,
    projectRevision: Long,
): ExplorerResources {
    val minecraft = Minecraft.getInstance()
    val lifecycleRevision = when (scope) {
        AssetResourceScope.CLIENT -> AssetManagerLifecycle.clientRevision
        AssetResourceScope.SERVER -> AssetManagerLifecycle.serverRevision
    }
    val resourceManager = assetResourceManager(scope)
    val connection = minecraft.connection
    val remoteServer = scope == AssetResourceScope.SERVER && resourceManager == null && connection != null

    val deep = remoteServer && recursive
    val localRevision = if (remoteServer) 0L else projectRevision
    LaunchedEffect(scope, resourceManager, connection, state.refreshRevision, lifecycleRevision, deep, localRevision) {
        val requestedScope = scope
        val requestedManager = resourceManager
        if (remoteServer) {
            state.localLoadTokens.remove(requestedScope)
            state.localLoadKeys.remove(requestedScope)
            state.localLoading.remove(requestedScope)
            state.indexes.remove(requestedScope)
            if (
                state.remoteConnection !== connection ||
                state.remoteRefreshRevision != state.refreshRevision ||
                state.remoteLifecycleRevision != lifecycleRevision
            ) {
                RemoteServerAssetState.reset()
                state.remoteConnection = connection
                state.remoteRefreshRevision = state.refreshRevision
                state.remoteLifecycleRevision = lifecycleRevision
            }
            state.localErrors.remove(requestedScope)
            if (deep) RemoteServerAssetState.requestAll() else {
                RemoteServerAssetState.requestRoot()
                val prefix = "${resourceRoot(scope)}:folder:"
                state.expanded.keys.filter { it.startsWith(prefix) }.forEach {
                    val key = it.removePrefix(prefix)
                    RemoteServerAssetState.requestDirectory(AssetDirectory(key.substringBefore(':'), key.substringAfter(':')))
                }
            }
            return@LaunchedEffect
        }
        if (requestedManager == null) {
            state.localLoadTokens.remove(requestedScope)
            state.localLoadKeys.remove(requestedScope)
            state.indexes.remove(requestedScope)
            state.localErrors[requestedScope] = AssetManagerLang.CONNECT_TO_SERVER.lang
            state.localLoading.remove(requestedScope)
            return@LaunchedEffect
        }
        val loadKey = AssetLoadKey(requestedManager, state.refreshRevision, lifecycleRevision, localRevision)
        if (state.localLoadKeys[requestedScope] == loadKey &&
            (requestedScope in state.indexes || requestedScope in state.localErrors)
        ) return@LaunchedEffect
        state.localLoadKeys[requestedScope] = loadKey
        val loadToken = Any()
        state.localLoadTokens[requestedScope] = loadToken
        state.localLoading[requestedScope] = true
        state.localErrors.remove(requestedScope)
        try {
            val loaded = withContext(Dispatchers.IO) {
                AssetIndex.load(requestedManager, requestedScope)
            }
            if (state.localLoadTokens[requestedScope] === loadToken) state.indexes[requestedScope] = loaded
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            if (state.localLoadTokens[requestedScope] === loadToken) {
                state.indexes.remove(requestedScope)
                val detail = failure.message ?: failure::class.simpleName.orEmpty()
                state.localErrors[requestedScope] = AssetManagerLang.INDEX_FAILED.lang(detail)
            }
        } finally {
            if (state.localLoadTokens[requestedScope] === loadToken) {
                state.localLoadTokens.remove(requestedScope)
                state.localLoading.remove(requestedScope)
            }
        }
    }

    val remoteRevision = RemoteServerAssetState.revision
    val index = if (remoteServer) {
        remember(remoteRevision) { RemoteServerAssetState.snapshot() }
    } else {
        state.indexes[scope] ?: AssetIndex.Empty
    }

    return ExplorerResources(
        index, remoteServer,
        if (remoteServer) RemoteServerAssetState.loading else state.localLoading[scope] == true,
        if (remoteServer) RemoteServerAssetState.error ?: state.localErrors[scope] else state.localErrors[scope],
    )
}

internal fun assetResourceManager(scope: AssetResourceScope): ResourceManager? {
    val minecraft = Minecraft.getInstance()
    return when (scope) {
        AssetResourceScope.CLIENT -> minecraft.resourceManager
        AssetResourceScope.SERVER -> minecraft.singleplayerServer?.resourceManager
    }
}
