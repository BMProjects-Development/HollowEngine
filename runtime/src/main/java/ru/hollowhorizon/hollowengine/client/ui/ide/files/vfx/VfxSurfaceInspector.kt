package ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx

import ru.hollowhorizon.hollowengine.common.scene.*
import androidx.compose.runtime.Composable
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderTarget
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.style.UiPaint
import ru.hollowhorizon.hollowengine.client.ui.widgets.NumberField
import ru.hollowhorizon.hollowengine.client.ui.widgets.tooltipOnHover
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.models.MaterialBlend
import ru.hollowhorizon.hollowengine.common.vfx.*

internal val VfxModelExtensions: List<String> get() = EditorAssetRegistry.dotExtensionsOf("model")
internal val VfxTextureExtensions: List<String> get() = EditorAssetRegistry.dotExtensionsOf("texture")

/** A path to a file of one of [extensions], offered from the loaded packs. */
@Composable
internal fun VfxAssetRow(
    label: String,
    value: String,
    extensions: List<String>,
    hint: String? = null,
    id: String = "vfx-asset-$label",
    onChange: (String) -> Unit,
) = VfxAssetRow(label, value, hint, id, candidates = { host -> host.assets(extensions) },
    exists = if (extensions == VfxTextureExtensions) textureValidator(value, presets = true) else ::resourceExists,
    onChange = onChange)

/**
 * Something named by a path: typed with completions, underlined when the packs have nothing by that
 * name, and picked from a tree with the button beside it.
 */
@Composable
internal fun VfxAssetRow(
    label: String,
    value: String,
    hint: String? = null,
    id: String = "vfx-asset-$label",
    candidates: (InspectorHost) -> List<String>,
    exists: (String) -> Boolean = ::resourceExists,
    placeholder: String = "",
    onChange: (String) -> Unit,
) {
    Row(modifier = Modifier.size(100.percent).gap(3.px).alignItems(vertical = UiAlign.CENTER)) {
        VfxFieldLabel(label, hint)
        Box(modifier = Modifier.size(0.px, UiLength.Fit).grow(1f)) {
            AssetPathField(
                value = value,
                label = label,
                id = id,
                candidates = candidates,
                exists = exists,
                placeholder = placeholder,
                onChange = onChange,
            )
        }
    }
}

@Composable
internal fun PlaneFields(document: VfxNodeEditing, state: VfxInspectorState, plane: ComponentConfig) {
    Folding(state, "facing", vfxText("section_facing"), VfxIcons.FACING) {
        Pills(VfxFacing.entries, plane[VfxPlaneSpec::facing], { vfxText("facing_${it.name.lowercase()}") }) {
            document.replace(plane.with(VfxPlaneSpec::facing, it))
        }
        if (plane[VfxPlaneSpec::facing] == VfxFacing.CAMERA_AXIS) {
            VfxFloat3Row(vfxText("facing_axis"), plane[VfxPlaneSpec::facingAxis], hint = vfxText("facing_axis_hint")) {
                document.replace(plane.with(VfxPlaneSpec::facingAxis, it))
            }
        }
    }
    MaterialFields(document, state, plane)
}

@Composable
internal fun MeshFields(document: VfxNodeEditing, state: VfxInspectorState, mesh: ComponentConfig) {
    Folding(state, "mesh", vfxText("section_mesh"), VfxIcons.MESH) {
        ToggleRow(vfxText("align_to_velocity"), mesh[VfxMeshSpec::alignToVelocity]) {
            document.replace(mesh.with(VfxMeshSpec::alignToVelocity, it))
        }
        when (mesh.type.type) {
            VfxSphereSpec::class -> VfxIntRow(vfxText("segments"), mesh[VfxSphereSpec::segments], min = 4, max = 128) {
                document.replace(mesh.with(VfxSphereSpec::segments, it))
            }

            VfxCylinderSpec::class -> {
                VfxIntRow(vfxText("segments"), mesh[VfxCylinderSpec::segments], min = 3, max = 128) {
                    document.replace(mesh.with(VfxCylinderSpec::segments, it))
                }
                ToggleRow(vfxText("caps"), mesh[VfxCylinderSpec::caps]) { document.replace(mesh.with(VfxCylinderSpec::caps, it)) }
            }

            else -> Unit
        }
    }
    MaterialFields(document, state, mesh)
}

@Composable
internal fun ModelFields(document: VfxNodeEditing, state: VfxInspectorState, model: ComponentConfig) {
    Folding(state, "model", vfxText("section_model"), VfxIcons.MODEL) {
        VfxAssetRow(vfxText("model"), model[VfxModelSpec::model], VfxModelExtensions, id = "vfx-model-path") {
            document.replace(model.with(VfxModelSpec::model, it))
        }
        ToggleRow(vfxText("align_to_velocity"), model[VfxModelSpec::alignToVelocity]) {
            document.replace(model.with(VfxModelSpec::alignToVelocity, it))
        }
        ToggleRow(vfxText("emissive"), model[VfxModelSpec::emissive]) { document.replace(model.with(VfxModelSpec::emissive, it)) }
    }
}

@Composable
internal fun TrailFields(document: VfxNodeEditing, state: VfxInspectorState, trail: ComponentConfig) {
    Folding(state, "trail", vfxText("section_trail"), VfxIcons.TRAIL) {
        VfxValueRow(vfxText("width"), trail[VfxTrailSpec::width], "width", vfxText("ribbon_width_hint")) {
            document.replace(trail.with(VfxTrailSpec::width, it))
        }
        VfxNumberRow(vfxText("trail_lifetime"), trail[VfxTrailSpec::lifetime], vfxText("trail_lifetime_hint"), min = 0.01f) {
            document.replace(trail.with(VfxTrailSpec::lifetime, it))
        }
        VfxNumberRow(vfxText("trail_min_distance"), trail[VfxTrailSpec::minDistance], vfxText("trail_min_distance_hint"), min = 0f) {
            document.replace(trail.with(VfxTrailSpec::minDistance, it))
        }
        VfxIntRow(vfxText("trail_max_points"), trail[VfxTrailSpec::maxPoints], min = 2, max = 256) {
            document.replace(trail.with(VfxTrailSpec::maxPoints, it))
        }
        RibbonUvRows(trail[VfxTrailSpec::uvMode], trail[VfxTrailSpec::tileLength], { document.replace(trail.with(VfxTrailSpec::uvMode, it)) }) {
            document.replace(trail.with(VfxTrailSpec::tileLength, it))
        }
    }
    MaterialFields(document, state, trail)
}

@Composable
internal fun BeamFields(document: VfxNodeEditing, state: VfxInspectorState, beam: ComponentConfig) {
    Folding(state, "beam", vfxText("section_beam"), VfxIcons.BEAM) {
        val targets = document.beamTargets()
        val labelsByAddress = targets.associate { it.first to it.second }
        val addressesByLabel = targets.associate { it.second to it.first }
        val displayValue = beam.refAddress("target")?.let { labelsByAddress[it] ?: formatBeamTarget(it) }.orEmpty()
        VfxAssetRow(
            label = vfxText("beam_target"),
            value = displayValue,
            hint = vfxText("beam_target_hint"),
            id = "vfx-beam-target",
            candidates = { targets.map { it.second } },
            exists = { it in addressesByLabel },
            placeholder = vfxText("beam_target_none"),
        ) { typed ->
            val trimmed = typed.trim()
            if (trimmed.isEmpty()) {
                document.replace(beam.with("target", null))
            } else {
                addressesByLabel[trimmed]?.let { matched ->
                    document.replace(beam.with("target", matched))
                }
            }
        }
        if (beam.refAddress("target") == null) {
            VfxFloat3Row(vfxText("beam_end"), beam[VfxBeamSpec::end], "end", vfxText("beam_end_hint")) {
                document.replace(beam.with(VfxBeamSpec::end, it))
            }
        }
        VfxValueRow(vfxText("width"), beam[VfxBeamSpec::width], "width", vfxText("ribbon_width_hint")) {
            document.replace(beam.with(VfxBeamSpec::width, it))
        }
        VfxIntRow(vfxText("segments"), beam[VfxBeamSpec::segments], min = 1, max = 256) { document.replace(beam.with(VfxBeamSpec::segments, it)) }
        VfxValueRow(vfxText("beam_noise"), beam[VfxBeamSpec::noise], "noise", vfxText("beam_noise_hint")) {
            document.replace(beam.with(VfxBeamSpec::noise, it))
        }
        VfxNumberRow(vfxText("frequency"), beam[VfxBeamSpec::noiseFrequency], vfxText("beam_frequency_hint"), min = 0f) {
            document.replace(beam.with(VfxBeamSpec::noiseFrequency, it))
        }
        VfxNumberRow(vfxText("beam_noise_speed"), beam[VfxBeamSpec::noiseSpeed], min = 0f) { document.replace(beam.with(VfxBeamSpec::noiseSpeed, it)) }
        VfxNumberRow(vfxText("uv_scroll"), beam[VfxBeamSpec::uvScroll], vfxText("uv_scroll_hint")) { document.replace(beam.with(VfxBeamSpec::uvScroll, it)) }
        RibbonUvRows(beam[VfxBeamSpec::uvMode], beam[VfxBeamSpec::tileLength], { document.replace(beam.with(VfxBeamSpec::uvMode, it)) }) {
            document.replace(beam.with(VfxBeamSpec::tileLength, it))
        }
    }
    MaterialFields(document, state, beam)
}

private fun formatBeamTarget(address: SceneAddress): String =
    address.path.joinToString("/").ifEmpty { "<root>" }

@Composable
private fun RibbonUvRows(mode: VfxRibbonUv, tileLength: Float, onMode: (VfxRibbonUv) -> Unit, onTile: (Float) -> Unit) {
    Pills(VfxRibbonUv.entries, mode, { vfxText("ribbon_uv_${it.name.lowercase()}") }, onMode)
    if (mode == VfxRibbonUv.TILE) {
        VfxNumberRow(vfxText("tile_length"), tileLength, vfxText("tile_length_hint"), min = 0.01f, onChange = onTile)
    }
}

/**
 * Everything a surface is drawn with: the look of it first, then how it blends and meets the depth
 * buffer, then the shader of the author's with what that shader declares.
 */
@Composable
private fun MaterialFields(document: VfxNodeEditing, state: VfxInspectorState, surface: ComponentConfig) {
    val material = surface[VfxSurfaceSpec::material]
    fun update(next: VfxMaterialSpec) = document.replace(surface.with(VfxSurfaceSpec::material, next))

    Folding(state, "material", vfxText("section_material"), VfxIcons.MATERIAL) {
        VfxMaterialPreview(state, surface)

        VfxAssetRow(vfxText("texture"), material.texture, VfxTextureExtensions, id = "vfx-material-texture") {
            update(material.copy(texture = it))
        }
        VfxColorRow(vfxText("tint"), surface[VfxSurfaceSpec::tint], "tint", vfxText("tint_hint")) {
            document.replace(surface.with(VfxSurfaceSpec::tint, it))
        }
        BlendPicker(material.blend) { update(material.copy(blend = it)) }
        VfxNumberRow(vfxText("glow"), material.glow, vfxText("glow_hint"), min = 0f, max = 64f) {
            update(material.copy(glow = it))
        }
        VfxNumberRow(vfxText("softness"), material.softness, vfxText("softness_hint"), min = 0f, max = 16f) {
            update(material.copy(softness = it))
        }
        UvRows(material.uv) { update(material.copy(uv = it)) }

        PillFlow(id = "vfx-material-switches") {
            Pill(vfxText("lit_by_world"), material.lighting == VfxLighting.WORLD, id = "vfx-material-lit") {
                val lit = material.lighting != VfxLighting.WORLD
                update(material.copy(lighting = if (lit) VfxLighting.WORLD else VfxLighting.UNLIT))
            }
            Pill(vfxText("depth_test"), material.depthTest, id = "vfx-material-depth-test") {
                update(material.copy(depthTest = !material.depthTest))
            }
            Pill(vfxText("depth_write"), material.depthWrite, id = "vfx-material-depth-write") {
                update(material.copy(depthWrite = !material.depthWrite))
            }
            Pill(vfxText("cull"), material.cull, id = "vfx-material-cull") {
                update(material.copy(cull = !material.cull))
            }
        }

        val attributes = when {
            surface.isType<VfxMeshSpec>() -> "shader_mesh_hint"
            surface.isType<VfxPlaneSpec>() -> "shader_plane_hint"
            else -> "shader_ribbon_hint"
        }
        VfxShaderRow(material.shader, vfxText(attributes), "vfx-material-shader", graphs = ShaderTarget.SURFACE) { shader ->
            update(material.copy(shader = shader, uniforms = alignUniforms(shader, material.uniforms)))
        }
        VfxShaderFields(
            material.shader,
            material.uniforms,
            material.samplers,
            uniformFieldPrefix = "material.uniforms",
            onUniforms = { update(material.copy(uniforms = it)) },
            onSamplers = { update(material.copy(samplers = it)) },
        )
    }
}

@Composable
private fun UvRows(uv: VfxUvRect, onChange: (VfxUvRect) -> Unit) {
    Row(modifier = Modifier.size(100.percent).gap(3.px).alignItems(vertical = UiAlign.CENTER)) {
        VfxFieldLabel(vfxText("uv_region"), vfxText("uv_hint"))
        UvNumber("U", uv.u0) { onChange(uv.copy(u0 = it)) }
        UvNumber("V", uv.v0) { onChange(uv.copy(v0 = it)) }
        UvNumber("U", uv.u1) { onChange(uv.copy(u1 = it)) }
        UvNumber("V", uv.v1) { onChange(uv.copy(v1 = it)) }
    }
}

@Composable
private fun UvNumber(axis: String, value: Float, onChange: (Float) -> Unit) {
    Row(modifier = Modifier.size(0.px, UiLength.Fit).grow(1f).gap(2.px).alignItems(vertical = UiAlign.CENTER)) {
        Text(axis, modifier = Modifier.fontSize(8f).foreground(MutedText))
        NumberField(
            value = value.toDouble(),
            modifier = Modifier.size(0.px, UiLength.Fit).grow(1f),
        ) { onChange(it.toFloat().coerceIn(0f, 1f)) }
    }
}

@Composable
private fun BlendPicker(current: MaterialBlend, onChange: (MaterialBlend) -> Unit) {
    Row(modifier = Modifier.size(100.percent).gap(3.px).alignItems(vertical = UiAlign.CENTER)) {
        VfxFieldLabel(vfxText("blend"))
        MaterialBlend.entries.forEach { blend ->
            val selected = blend == current
            Box(
                id = "vfx-blend-${blend.name.lowercase()}",
                modifier = Modifier.size(0.px, 16.px).grow(1f).input(hoverable = true, clickable = true)
                    .cursor(UiCursorShape.HAND)
                    .tooltipOnHover(vfxText("blend_${blend.name.lowercase()}") + ": " + vfxText("blend_${blend.name.lowercase()}_hint"))
                    .onClick { event ->
                        onChange(blend)
                        event.consume()
                    }.drawBehind(key = blend to selected) {
                        drawBlendPreview(blend, size.width, size.height, selected)
                    },
            )
        }
    }
}

private fun UiCanvasDrawScope.drawBlendPreview(blend: MaterialBlend, width: Float, height: Float, selected: Boolean) {
    val half = width / 2f
    drawRect(UiRect(0f, 0f, width, height), UiPaint.Color(DarkGround), radius = 3f)
    drawRect(UiRect(half, 0f, width - half, height), UiPaint.Color(LightGround))

    val inset = height * 0.22f
    val left = UiRect(width * 0.2f, inset, half - width * 0.2f, height - inset * 2f)
    val right = UiRect(half, inset, half - width * 0.2f, height - inset * 2f)
    drawRect(left, UiPaint.Color(blended(blend, DarkGround)))
    drawRect(right, UiPaint.Color(blended(blend, LightGround)))

    val border = if (selected) SelectedBorder else IdleBorder
    val thickness = if (selected) 1.5f else 1f
    drawRect(UiRect(0f, 0f, width, thickness), UiPaint.Color(border))
    drawRect(UiRect(0f, height - thickness, width, thickness), UiPaint.Color(border))
    drawRect(UiRect(0f, 0f, thickness, height), UiPaint.Color(border))
    drawRect(UiRect(width - thickness, 0f, thickness, height), UiPaint.Color(border))
}

/** What the sample particle leaves on [ground], worked out the way the blend state would. */
private fun blended(blend: MaterialBlend, ground: Color): Color {
    val alpha = SampleParticle.a
    fun channel(source: Float, destination: Float): Float = when (blend) {
        MaterialBlend.OPAQUE -> source
        MaterialBlend.BLEND -> source * alpha + destination * (1f - alpha)
        MaterialBlend.ADDITIVE -> (destination + source * alpha).coerceAtMost(1f)
        MaterialBlend.MULTIPLY -> source * destination + destination * (1f - alpha)
    }
    return Color(
        channel(SampleParticle.r, ground.r),
        channel(SampleParticle.g, ground.g),
        channel(SampleParticle.b, ground.b),
        1f,
    )
}

private val SampleParticle = Color(1f, 0.55f, 0.15f, 0.75f)
private val DarkGround = Color(0.12f, 0.13f, 0.15f, 1f)
private val LightGround = Color(0.78f, 0.8f, 0.84f, 1f)
private val SelectedBorder = Color(0.43f, 0.61f, 0.86f, 1f)
private val IdleBorder = Color(0.17f, 0.18f, 0.21f, 1f)
private val MutedText = Color(0.55f, 0.58f, 0.65f, 1f)
