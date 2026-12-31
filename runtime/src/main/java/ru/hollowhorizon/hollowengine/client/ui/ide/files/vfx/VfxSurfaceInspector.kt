package ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx

import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.models.MaterialBlend
import ru.hollowhorizon.hollowengine.common.models.Mesh
import androidx.compose.runtime.Composable
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderMaterials
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.ui.widgets.NumberField
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.vfx.*

internal val VfxModelExtensions: List<String> get() = EditorAssetRegistry.dotExtensionsOf("model")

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
    exists = if (extensions == EditorAssetRegistry.textureExtensions) textureValidator(value, presets = true) else ::resourceExists,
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
internal fun AppearanceFields(document: VfxNodeEditing, state: VfxInspectorState, plane: ComponentConfig) {
    Folding(state, "facing", vfxText("section_facing"), VfxIcons.FACING) {
        Pills(VfxFacing.entries, plane[ParticleAppearance::facing], { vfxText("facing_${it.name.lowercase()}") }) {
            document.replace(plane.with(ParticleAppearance::facing, it))
        }
        if (plane[ParticleAppearance::facing] == VfxFacing.CAMERA_AXIS) {
            VfxFloat3Row(vfxText("facing_axis"), plane[ParticleAppearance::facingAxis], hint = vfxText("facing_axis_hint")) {
                document.replace(plane.with(ParticleAppearance::facingAxis, it))
            }
        }
    }
    Folding(state, "effect-settings", vfxText("effect_settings"), VfxIcons.MATERIAL) {
        if (plane[ParticleAppearance::facing] == VfxFacing.NONE) {
            ToggleRow(vfxText("align_to_velocity"), plane[ParticleAppearance::alignToVelocity]) {
                document.replace(plane.with(ParticleAppearance::alignToVelocity, it))
            }
        }
        UvRows(plane[ParticleAppearance::uv]) { document.replace(plane.with(ParticleAppearance::uv, it)) }
    }
}

@Composable
internal fun TrailFields(document: VfxNodeEditing, state: VfxInspectorState, trail: ComponentConfig) {
    Folding(state, "trail", vfxText("section_trail"), VfxIcons.TRAIL) {
        VfxValueRow(vfxText("width"), trail[VfxTrailSpec::width], "width", vfxText("ribbon_width_hint")) {
            document.replace(trail.with(VfxTrailSpec::width, it))
        }
        VfxNumberRow(vfxText("trail_lifetime"), trail[VfxTrailSpec::lifetime], vfxText("trail_lifetime_hint"), min = 0.01f, property = "lifetime") {
            document.replace(trail.with(VfxTrailSpec::lifetime, it))
        }
        VfxNumberRow(vfxText("trail_min_distance"), trail[VfxTrailSpec::minDistance], vfxText("trail_min_distance_hint"), min = 0f, property = "minDistance") {
            document.replace(trail.with(VfxTrailSpec::minDistance, it))
        }
        VfxIntRow(vfxText("trail_max_points"), trail[VfxTrailSpec::maxPoints], min = 2, max = 256, property = "maxPoints") {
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
        VfxIntRow(vfxText("segments"), beam[VfxBeamSpec::segments], min = 1, max = 256, property = "segments") { document.replace(beam.with(VfxBeamSpec::segments, it)) }
        VfxValueRow(vfxText("beam_noise"), beam[VfxBeamSpec::noise], "noise", vfxText("beam_noise_hint")) {
            document.replace(beam.with(VfxBeamSpec::noise, it))
        }
        VfxNumberRow(vfxText("frequency"), beam[VfxBeamSpec::noiseFrequency], vfxText("beam_frequency_hint"), min = 0f, property = "noiseFrequency") {
            document.replace(beam.with(VfxBeamSpec::noiseFrequency, it))
        }
        VfxNumberRow(vfxText("beam_noise_speed"), beam[VfxBeamSpec::noiseSpeed], min = 0f, property = "noiseSpeed") { document.replace(beam.with(VfxBeamSpec::noiseSpeed, it)) }
        VfxNumberRow(vfxText("uv_scroll"), beam[VfxBeamSpec::uvScroll], vfxText("uv_scroll_hint"), property = "uvScroll") { document.replace(beam.with(VfxBeamSpec::uvScroll, it)) }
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
        VfxNumberRow(vfxText("tile_length"), tileLength, vfxText("tile_length_hint"), min = 0.01f, onChange = onTile, property = "tileLength")
    }
}

@Composable
private fun MaterialFields(document: VfxNodeEditing, state: VfxInspectorState, surface: ComponentConfig) {
    val options = surface[VfxRibbonSpec::options]
    val material = surface[VfxRibbonSpec::material]
    fun update(next: VfxSurfaceOptions) = document.replace(surface.with(VfxRibbonSpec::options, next))

    Folding(state, "material", vfxText("section_material"), VfxIcons.MATERIAL) {
        VfxMaterialPreview(state, surface)
        MaterialSpecEditor("vfx-material-${document.fieldKey}", material,
            particleMaterial(Mesh.WHITE_TEXTURE, material.state.blend ?: MaterialBlend.BLEND),
            prefix = "material", target = MaterialEditorTarget.RIBBON, shaderHint = vfxText("shader_ribbon_hint")) {
            document.replace(surface.with(VfxRibbonSpec::material, it))
        }
    }
    Folding(state, "effect-settings", vfxText("effect_settings"), VfxIcons.MATERIAL) {
        VfxColorRow(vfxText("length_color"), surface[VfxRibbonSpec::lengthColor], "lengthColor", vfxText("length_color_hint")) {
            document.replace(surface.with(VfxRibbonSpec::lengthColor, it))
        }
        if (ShaderMaterials.read(material.graph)?.hasSurface != false) {
            VfxNumberRow(vfxText("softness"), options.softness, vfxText("softness_hint"), min = 0f, max = 16f, property = "options.softness") {
                update(options.copy(softness = it))
            }
        }
        UvRows(options.uv) { update(options.copy(uv = it)) }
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

private val MutedText = Color(0.55f, 0.58f, 0.65f, 1f)
