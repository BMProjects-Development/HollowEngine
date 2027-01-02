package ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx

import ru.hollowhorizon.hollowengine.client.utils.lang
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
import ru.hollowhorizon.hollowengine.generated.Lang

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
    Folding(state, "facing", Lang.Hollowengine.Gui.Vfx.SECTION_FACING.lang, VfxIcons.FACING) {
        Pills(VfxFacing.entries, plane[ParticleAppearance::facing], { vfxText("facing_${it.name.lowercase()}") }) {
            document.replace(plane.with(ParticleAppearance::facing, it))
        }
        if (plane[ParticleAppearance::facing] == VfxFacing.CAMERA_AXIS) {
            VfxFloat3Row(Lang.Hollowengine.Gui.Vfx.FACING_AXIS.lang, plane[ParticleAppearance::facingAxis], hint = Lang.Hollowengine.Gui.Vfx.FACING_AXIS_HINT.lang) {
                document.replace(plane.with(ParticleAppearance::facingAxis, it))
            }
        }
    }
    Folding(state, "effect-settings", Lang.Hollowengine.Gui.Vfx.EFFECT_SETTINGS.lang, VfxIcons.MATERIAL) {
        if (plane[ParticleAppearance::facing] == VfxFacing.NONE) {
            ToggleRow(Lang.Hollowengine.Gui.Vfx.ALIGN_TO_VELOCITY.lang, plane[ParticleAppearance::alignToVelocity]) {
                document.replace(plane.with(ParticleAppearance::alignToVelocity, it))
            }
        }
        UvRows(plane[ParticleAppearance::uv]) { document.replace(plane.with(ParticleAppearance::uv, it)) }
    }
}

@Composable
internal fun TrailFields(document: VfxNodeEditing, state: VfxInspectorState, trail: ComponentConfig) {
    Folding(state, "trail", Lang.Hollowengine.Gui.Vfx.SECTION_TRAIL.lang, VfxIcons.TRAIL) {
        VfxValueRow(Lang.Hollowengine.Gui.Vfx.WIDTH.lang, trail[VfxTrailSpec::width], "width", Lang.Hollowengine.Gui.Vfx.RIBBON_WIDTH_HINT.lang) {
            document.replace(trail.with(VfxTrailSpec::width, it))
        }
        VfxNumberRow(Lang.Hollowengine.Gui.Vfx.TRAIL_LIFETIME.lang, trail[VfxTrailSpec::lifetime], Lang.Hollowengine.Gui.Vfx.TRAIL_LIFETIME_HINT.lang, min = 0.01f, property = "lifetime") {
            document.replace(trail.with(VfxTrailSpec::lifetime, it))
        }
        VfxNumberRow(Lang.Hollowengine.Gui.Vfx.TRAIL_MIN_DISTANCE.lang, trail[VfxTrailSpec::minDistance], Lang.Hollowengine.Gui.Vfx.TRAIL_MIN_DISTANCE_HINT.lang, min = 0f, property = "minDistance") {
            document.replace(trail.with(VfxTrailSpec::minDistance, it))
        }
        VfxIntRow(Lang.Hollowengine.Gui.Vfx.TRAIL_MAX_POINTS.lang, trail[VfxTrailSpec::maxPoints], min = 2, max = 256, property = "maxPoints") {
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
    Folding(state, "beam", Lang.Hollowengine.Gui.Vfx.SECTION_BEAM.lang, VfxIcons.BEAM) {
        val targets = document.beamTargets()
        val labelsByAddress = targets.associate { it.first to it.second }
        val addressesByLabel = targets.associate { it.second to it.first }
        val displayValue = beam.refAddress("target")?.let { labelsByAddress[it] ?: formatBeamTarget(it) }.orEmpty()
        VfxAssetRow(
            label = Lang.Hollowengine.Gui.Vfx.BEAM_TARGET.lang,
            value = displayValue,
            hint = Lang.Hollowengine.Gui.Vfx.BEAM_TARGET_HINT.lang,
            id = "vfx-beam-target",
            candidates = { targets.map { it.second } },
            exists = { it in addressesByLabel },
            placeholder = Lang.Hollowengine.Gui.Vfx.BEAM_TARGET_NONE.lang,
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
            VfxFloat3Row(Lang.Hollowengine.Gui.Vfx.BEAM_END.lang, beam[VfxBeamSpec::end], "end", Lang.Hollowengine.Gui.Vfx.BEAM_END_HINT.lang) {
                document.replace(beam.with(VfxBeamSpec::end, it))
            }
        }
        VfxValueRow(Lang.Hollowengine.Gui.Vfx.WIDTH.lang, beam[VfxBeamSpec::width], "width", Lang.Hollowengine.Gui.Vfx.RIBBON_WIDTH_HINT.lang) {
            document.replace(beam.with(VfxBeamSpec::width, it))
        }
        VfxIntRow(Lang.Hollowengine.Gui.Vfx.SEGMENTS.lang, beam[VfxBeamSpec::segments], min = 1, max = 256, property = "segments") { document.replace(beam.with(VfxBeamSpec::segments, it)) }
        VfxValueRow(Lang.Hollowengine.Gui.Vfx.BEAM_NOISE.lang, beam[VfxBeamSpec::noise], "noise", Lang.Hollowengine.Gui.Vfx.BEAM_NOISE_HINT.lang) {
            document.replace(beam.with(VfxBeamSpec::noise, it))
        }
        VfxNumberRow(Lang.Hollowengine.Gui.Vfx.FREQUENCY.lang, beam[VfxBeamSpec::noiseFrequency], Lang.Hollowengine.Gui.Vfx.BEAM_FREQUENCY_HINT.lang, min = 0f, property = "noiseFrequency") {
            document.replace(beam.with(VfxBeamSpec::noiseFrequency, it))
        }
        VfxNumberRow(Lang.Hollowengine.Gui.Vfx.BEAM_NOISE_SPEED.lang, beam[VfxBeamSpec::noiseSpeed], min = 0f, property = "noiseSpeed") { document.replace(beam.with(VfxBeamSpec::noiseSpeed, it)) }
        VfxNumberRow(Lang.Hollowengine.Gui.Vfx.UV_SCROLL.lang, beam[VfxBeamSpec::uvScroll], Lang.Hollowengine.Gui.Vfx.UV_SCROLL_HINT.lang, property = "uvScroll") { document.replace(beam.with(VfxBeamSpec::uvScroll, it)) }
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
        VfxNumberRow(Lang.Hollowengine.Gui.Vfx.TILE_LENGTH.lang, tileLength, Lang.Hollowengine.Gui.Vfx.TILE_LENGTH_HINT.lang, min = 0.01f, onChange = onTile, property = "tileLength")
    }
}

@Composable
private fun MaterialFields(document: VfxNodeEditing, state: VfxInspectorState, surface: ComponentConfig) {
    val options = surface[VfxRibbonSpec::options]
    val material = surface[VfxRibbonSpec::material]
    fun update(next: VfxSurfaceOptions) = document.replace(surface.with(VfxRibbonSpec::options, next))

    Folding(state, "material", Lang.Hollowengine.Gui.Vfx.SECTION_MATERIAL.lang, VfxIcons.MATERIAL) {
        VfxMaterialPreview(state, surface)
        MaterialSpecEditor("vfx-material-${document.fieldKey}", material,
            particleMaterial(Mesh.WHITE_TEXTURE, material.state.blend ?: MaterialBlend.BLEND),
            prefix = "material", target = MaterialEditorTarget.RIBBON, shaderHint = Lang.Hollowengine.Gui.Vfx.SHADER_RIBBON_HINT.lang) {
            document.replace(surface.with(VfxRibbonSpec::material, it))
        }
    }
    Folding(state, "effect-settings", Lang.Hollowengine.Gui.Vfx.EFFECT_SETTINGS.lang, VfxIcons.MATERIAL) {
        VfxColorRow(Lang.Hollowengine.Gui.Vfx.LENGTH_COLOR.lang, surface[VfxRibbonSpec::lengthColor], "lengthColor", Lang.Hollowengine.Gui.Vfx.LENGTH_COLOR_HINT.lang) {
            document.replace(surface.with(VfxRibbonSpec::lengthColor, it))
        }
        if (ShaderMaterials.read(material.graph)?.hasSurface != false) {
            VfxNumberRow(Lang.Hollowengine.Gui.Vfx.SOFTNESS.lang, options.softness, Lang.Hollowengine.Gui.Vfx.SOFTNESS_HINT.lang, min = 0f, max = 16f, property = "options.softness") {
                update(options.copy(softness = it))
            }
        }
        UvRows(options.uv) { update(options.copy(uv = it)) }
    }
}

@Composable
private fun UvRows(uv: VfxUvRect, onChange: (VfxUvRect) -> Unit) {
    Row(modifier = Modifier.size(100.percent).gap(3.px).alignItems(vertical = UiAlign.CENTER)) {
        VfxFieldLabel(Lang.Hollowengine.Gui.Vfx.UV_REGION.lang, Lang.Hollowengine.Gui.Vfx.UV_HINT.lang)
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
