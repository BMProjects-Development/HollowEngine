package ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx

import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.models.MeshSource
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
internal fun VfxMaterialPreview(state: VfxInspectorState, surface: ComponentConfig, source: MeshSource.Procedural?) {
    val preview = state.materialPreview
    val previewScene = remember { Scene(ClientSceneContext(runsScripts = false)) }
    val previewRoot = remember(previewScene) {
        previewScene.create("material_preview").apply {
            create("surface")
        }
    }
    DisposableEffect(previewScene) {
        onDispose { previewScene.close() }
    }

    val spec = remember(surface) { previewSpec(surface) }
    LaunchedEffect(spec, source) {
        val target = previewRoot.children.firstOrNull() ?: return@LaunchedEffect
        val existingSpec = VfxBranch.settings(target)
        if (existingSpec != null && !spec.type.type.isInstance(existingSpec)) target.detach(VfxBranch.settingsId)
        if (!SceneComponentData.set(target, VfxBranch.settingsId, spec.encode(true), false)) return@LaunchedEffect
        val mesh = VfxBranch.mesh(VfxBranch.settings(target))
        if (mesh != null && source != null) mesh.source = source
        val existingMesh = VfxBranch.meshBinding(target)
        when {
            mesh != null && existingMesh != null -> target.setComponent(existingMesh, mesh)
            mesh != null -> target.attach(mesh, id = VfxBranch.meshId)
            existingMesh != null -> target.detach(existingMesh)
        }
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
        modifier = Modifier.drawBehind(key = listOf(preview.revision, preview.viewport.viewRevision, spec)) {
            preview.draw(this)
        },
    )
}

/** The node the preview draws: [surface] alone, facing the camera where needed. */
private fun previewSpec(surface: ComponentConfig) = when {
    surface.isType<VfxMeshSpec>() -> surface
    surface.isType<VfxPlaneSpec>() -> surface.with(VfxPlaneSpec::facing, VfxFacing.CAMERA)
    else -> ComponentConfig.of<VfxPlaneSpec>()
        .with(VfxPlaneSpec::material, surface[VfxSurfaceSpec::material])
        .with(VfxPlaneSpec::tint, surface[VfxSurfaceSpec::tint])
}

/** A preview camera that frames a one block surface at the origin. */
internal fun materialPreviewState(): VfxPreviewState = VfxPreviewState(initialDistance = 1.9f).apply {
    targetY = 0f
    pitch = 18f
    showFloor = false
}

private const val PreviewAsset = "hollowengine:vfx/material_preview"
private const val TurnDegreesPerSecond = 24f
