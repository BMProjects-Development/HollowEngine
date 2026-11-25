package ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx

import androidx.compose.runtime.*
import kotlinx.coroutines.isActive
import ru.hollowhorizon.hollowengine.client.ui.Box
import ru.hollowhorizon.hollowengine.client.ui.Modifier
import ru.hollowhorizon.hollowengine.client.ui.drawBehind
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneContext
import ru.hollowhorizon.hollowengine.common.vfx.*

/**
 * The material being edited on its own, turning slowly in an empty view.
 */
@Composable
internal fun VfxMaterialPreview(state: VfxInspectorState, surface: VfxSurfaceSpec) {
    val preview = state.materialPreview
    val previewScene = remember { Scene(SceneContext.CLIENT_DATA) }
    val previewRoot = remember(previewScene) {
        previewScene.create("material_preview").apply {
            attach(VfxComponent(), id = VfxBranch.clockId)
            create("surface")
        }
    }
    DisposableEffect(previewScene) {
        onDispose { previewScene.close() }
    }

    val spec = remember(surface) { previewSpec(surface) }
    LaunchedEffect(spec) {
        val target = previewRoot.children.firstOrNull { VfxBranch.clock(it) == null } ?: return@LaunchedEffect
        val existingSpec = VfxBranch.settings(target)
        if (existingSpec == null) {
            target.attach(spec, id = VfxBranch.settingsId)
        } else if (existingSpec::class != spec::class) {
            target.detach(VfxBranch.settingsId)
            target.attach(spec, id = VfxBranch.settingsId)
        } else {
            target.setComponent(VfxBranch.settingsId, spec)
        }

        val mesh = VfxBranch.mesh(spec)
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
        modifier = Modifier.drawBehind(key = preview) {
            preview.draw(this)
        },
    )
}

/** The node the preview draws: [surface] alone, facing the camera where needed. */
private fun previewSpec(surface: VfxSurfaceSpec): VfxNodeSpec = when (surface) {
    is VfxMeshSpec -> surface
    is VfxPlaneSpec -> surface.copy(facing = VfxFacing.CAMERA)
    else -> VfxPlaneSpec(material = surface.material, tint = surface.tint)
}

/** A preview camera that frames a one block surface at the origin. */
internal fun materialPreviewState(): VfxPreviewState = VfxPreviewState(initialDistance = 1.9f).apply {
    targetY = 0f
    pitch = 18f
    showFloor = false
}

private const val PreviewAsset = "hollowengine:vfx/material_preview"
private const val TurnDegreesPerSecond = 24f
