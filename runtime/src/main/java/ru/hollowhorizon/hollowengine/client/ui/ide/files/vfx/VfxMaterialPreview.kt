package ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx

import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.models.*
import androidx.compose.runtime.*
import kotlinx.coroutines.isActive
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.ui.Box
import ru.hollowhorizon.hollowengine.client.ui.Modifier
import ru.hollowhorizon.hollowengine.client.ui.drawBehind
import ru.hollowhorizon.hollowengine.common.vfx.*

/**
 * The material being edited on its own, turning slowly in an empty view.
 */
@Composable
internal fun VfxMaterialPreview(state: VfxInspectorState, surface: ComponentConfig) {
    val preview = state.materialPreview
    val previewScene = remember { Scene(ClientSceneContext(runsScripts = false)) }
    val previewRoot = remember(previewScene) {
        previewScene.create("material_preview").apply {
            create("surface").attach(Mesh(BuiltInMeshIds.PLANE), VfxBranch.meshId)
        }
    }
    DisposableEffect(previewScene) {
        onDispose { previewScene.close() }
    }

    val material = surface[VfxRibbonSpec::material]
    LaunchedEffect(material) {
        val target = previewRoot.children.single()
        checkNotNull(target.componentOfType<Mesh>()).material = MaterialRef.Inline(material)
    }

    LaunchedEffect(preview) {
        while (isActive) {
            withFrameNanos { frameNanos ->
                if (!previewRoot.scene.isClosed) preview.sync(previewRoot, PreviewAsset)
                val dt = preview.deltaSinceLastFrame(frameNanos)
                if (dt > 0f) {
                    preview.advanceBy(dt)
                    preview.yaw = (preview.yaw + dt * TurnDegreesPerSecond) % 360f
                }
            }
        }
    }

    Box(
        id = "vfx-material-preview",
        tags = listOf("vfx-material-preview"),
        modifier = Modifier.drawBehind(key = listOf(preview.revision, preview.viewport.viewRevision, material)) {
            preview.draw(this)
        },
    )
}

/** A preview camera that frames a one block surface at the origin. */
internal fun materialPreviewState(): VfxPreviewState = VfxPreviewState(initialDistance = 1.9f).apply {
    targetY = 0f
    pitch = 18f
    showFloor = false
}

private const val PreviewAsset = "hollowengine:vfx/material_preview"
private const val TurnDegreesPerSecond = 24f
