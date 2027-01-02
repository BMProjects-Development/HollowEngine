package ru.hollowhorizon.hollowengine.client.ui.ide.files.animator

import androidx.compose.runtime.Composable
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeAnimatorDocument
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang


private const val AnimatorIcon = Assets.Hollowengine.Textures.Gui.Icons.STATE_ID

internal fun animatorInspectorTarget(
    document: HollowIdeAnimatorDocument,
    selection: AnimatorSelection,
    onSelect: (AnimatorSelection) -> Unit,
): InspectorTarget? = when (selection) {
    is AnimatorSelection.None -> null

    is AnimatorSelection.Layer -> InspectorTarget(
        id = "animator-layer-${selection.layerId}",
        title = selection.layerId,
        icon = AnimatorIcon,
        history = document.history,
        subtitle = Lang.Hollowengine.Gui.AnimatorEditor.SECTION_LAYER.lang,
    ) { LayerSection(document, selection.layerId) { renamed -> onSelect(AnimatorSelection.Layer(renamed)) } }

    is AnimatorSelection.State -> InspectorTarget(
        id = "animator-state-${selection.layerId}-${selection.stateId}",
        title = selection.stateId,
        icon = AnimatorIcon,
        history = document.history,
        subtitle = Lang.Hollowengine.Gui.AnimatorEditor.SECTION_STATE.lang,
    ) { StateSection(document, selection, onSelect) }

    is AnimatorSelection.Transition -> InspectorTarget(
        id = "animator-link-${selection.layerId}-${selection.from}-${selection.to}",
        title = document.animator.controller(selection.layerId)
            ?.transition(selection.from, selection.to)
            ?.let { "${it.from} → ${it.to}" }
            ?: Lang.Hollowengine.Gui.AnimatorEditor.SECTION_LINK.lang,
        icon = AnimatorIcon,
        history = document.history,
        subtitle = Lang.Hollowengine.Gui.AnimatorEditor.SECTION_TRANSITION.lang,
    ) { TransitionSection(document, selection, onSelect) }
}

@Composable
private fun LayerSection(
    document: HollowIdeAnimatorDocument,
    layerId: String,
    onRenamed: (String) -> Unit,
) {
    val layer = document.animator.layer(layerId) ?: return Hint(Lang.Hollowengine.Gui.AnimatorEditor.LAYER_REMOVED.lang)

    Section(Lang.Hollowengine.Gui.AnimatorEditor.SECTION_LAYER.lang) {
        Readonly(Lang.Hollowengine.Gui.AnimatorEditor.KIND.lang, layer.kindName())
        NameRow(Lang.Hollowengine.Gui.AnimatorEditor.NAME.lang, layer.id) { value ->
            document.edit { it.withLayerRenamed(layerId, value) }
            onRenamed(value)
        }
        NumberRow(Lang.Hollowengine.Gui.AnimatorEditor.PRIORITY.lang, layer.priority) { value -> document.edit { it.withLayer(layer.withCommon(priority = value)) } }
        ExpressionField(Lang.Hollowengine.Gui.AnimatorEditor.WEIGHT.lang, layer.weight.source) { value ->
            document.edit { it.withLayer(layer.withCommon(weight = AnimationExpression(value))) }
        }
        NumberRow(Lang.Hollowengine.Gui.AnimatorEditor.FADE_IN.lang, layer.fadeIn) { value -> document.edit { it.withLayer(layer.withCommon(fadeIn = value)) } }
        NumberRow(Lang.Hollowengine.Gui.AnimatorEditor.FADE_OUT.lang, layer.fadeOut) { value -> document.edit { it.withLayer(layer.withCommon(fadeOut = value)) } }
        Label(Lang.Hollowengine.Gui.AnimatorEditor.BLEND.lang)
        Pills(LayerBlendMode.entries, layer.blendMode, { it.name.lowercase() }) { mode ->
            document.edit { it.withLayer(layer.withCommon(blendMode = mode)) }
        }
    }

    when (layer) {
        is AnimationControllerLayerSpec -> Section(Lang.Hollowengine.Gui.AnimatorEditor.SECTION_CONTROLLER.lang) {
            Readonly(Lang.Hollowengine.Gui.AnimatorEditor.STATES.lang, layer.states.size.toString())
            Readonly(Lang.Hollowengine.Gui.AnimatorEditor.TRANSITIONS.lang, layer.transitions.size.toString())
            Readonly(Lang.Hollowengine.Gui.AnimatorEditor.ENTRY.lang, layer.entryState ?: Lang.Hollowengine.Gui.AnimatorEditor.NONE.lang)
        }

        is ClipAnimationLayerSpec -> Section(Lang.Hollowengine.Gui.AnimatorEditor.SECTION_CLIP.lang) {
            TextRow(Lang.Hollowengine.Gui.AnimatorEditor.ANIMATION.lang, layer.animation) { value ->
                document.edit { it.withLayer(layer.copy(animation = value)) }
            }
            PlayModeRow(layer.playMode) { mode -> document.edit { it.withLayer(layer.copy(playMode = mode)) } }
            ExpressionField(Lang.Hollowengine.Gui.AnimatorEditor.SPEED.lang, layer.speed.source) { value ->
                document.edit { it.withLayer(layer.copy(speed = AnimationExpression(value))) }
            }
        }

        else -> Section(layer.kindName()) {
            if (layer is UnknownAnimatorLayerSpec) Hint(Lang.Hollowengine.Gui.AnimatorEditor.UNKNOWN_LAYER.lang)
            else Hint(Lang.Hollowengine.Gui.AnimatorEditor.NO_LAYER_EDITOR.lang)
        }
    }
}

@Composable
private fun StateSection(
    document: HollowIdeAnimatorDocument,
    selection: AnimatorSelection.State,
    onSelect: (AnimatorSelection) -> Unit,
) {
    val layerId = selection.layerId
    val controller = document.animator.controller(layerId) ?: return Hint(Lang.Hollowengine.Gui.AnimatorEditor.LAYER_REMOVED.lang)

    if (selection.stateId == ANY_STATE) {
        Section(Lang.Hollowengine.Gui.AnimatorEditor.SECTION_ANY_STATE.lang) {
            Hint(Lang.Hollowengine.Gui.AnimatorEditor.ANY_STATE_HINT.lang)
        }
        return
    }

    val state = controller.states.firstOrNull { it.id == selection.stateId } ?: return Hint(Lang.Hollowengine.Gui.AnimatorEditor.STATE_REMOVED.lang)

    Section(Lang.Hollowengine.Gui.AnimatorEditor.SECTION_STATE.lang) {
        Readonly(Lang.Hollowengine.Gui.AnimatorEditor.KIND.lang, state.kindName())
        NameRow(Lang.Hollowengine.Gui.AnimatorEditor.NAME.lang, state.id) { value ->
            if (controller.states.none { it.id == value }) {
                document.edit { it.withStateRenamed(layerId, state.id, value) }
                onSelect(AnimatorSelection.State(layerId, value))
            }
        }

        when (state) {
            is ClipStateSpec -> {
                TextRow(Lang.Hollowengine.Gui.AnimatorEditor.ANIMATION.lang, state.animation) { value ->
                    document.edit { it.withState(layerId, state.copy(animation = value)) }
                }
                PlayModeRow(state.playMode) { mode ->
                    document.edit { it.withState(layerId, state.copy(playMode = mode)) }
                }
                ExpressionField(Lang.Hollowengine.Gui.AnimatorEditor.SPEED.lang, state.speed.source) { value ->
                    document.edit { it.withState(layerId, state.copy(speed = AnimationExpression(value))) }
                }
            }

            is BlendStateSpec -> BlendStateFields(document, layerId, state)

            // A state this build has no editor for: an addon's own kind, or one whose addon is missing.
            is UnknownAnimatorStateSpec -> Hint(Lang.Hollowengine.Gui.AnimatorEditor.UNKNOWN_STATE.lang)

            else -> Hint(Lang.Hollowengine.Gui.AnimatorEditor.NO_STATE_EDITOR.lang)
        }
    }

    if (state is BlendStateSpec) BlendMotionsSection(document, layerId, state)

    val links = controller.transitions.filter { it.from == state.id || it.to == state.id }
    if (links.isNotEmpty()) {
        Section(Lang.Hollowengine.Gui.AnimatorEditor.STATE_TRANSITIONS.lang) {
            links.forEach { transition ->
                InspectorButton("${transition.from} → ${transition.to}") {
                    onSelect(AnimatorSelection.Transition(layerId, transition.from, transition.to))
                }
            }
        }
    }

    InspectorButton(Lang.Hollowengine.Gui.AnimatorEditor.MAKE_ENTRY.lang, tags = listOf("primary")) {
        document.edit { it.withEntryState(layerId, state.id) }
    }
    InspectorButton(Lang.Hollowengine.Gui.AnimatorEditor.DELETE_STATE.lang, tags = listOf("danger")) {
        document.edit { it.withoutState(layerId, state.id) }
        onSelect(AnimatorSelection.Layer(layerId))
    }
}

@Composable
private fun TransitionSection(
    document: HollowIdeAnimatorDocument,
    selection: AnimatorSelection.Transition,
    onSelect: (AnimatorSelection) -> Unit,
) {
    val layerId = selection.layerId
    val controller = document.animator.controller(layerId) ?: return Hint(Lang.Hollowengine.Gui.AnimatorEditor.LAYER_REMOVED.lang)
    val transition = controller.transition(selection.from, selection.to) ?: return Hint(Lang.Hollowengine.Gui.AnimatorEditor.TRANSITION_REMOVED.lang)

    fun update(change: (AnimationControllerTransitionSpec) -> AnimationControllerTransitionSpec) {
        document.edit { it.withTransitionChanged(layerId, selection.from, selection.to, change(transition)) }
    }

    Section(Lang.Hollowengine.Gui.AnimatorEditor.SECTION_LINK.lang) {
        Readonly(Lang.Hollowengine.Gui.AnimatorEditor.TRANSITION.lang, "${transition.from} → ${transition.to}")
    }

    Section(Lang.Hollowengine.Gui.AnimatorEditor.SECTION_TRANSITION.lang) {
        ExpressionField(Lang.Hollowengine.Gui.AnimatorEditor.CONDITION.lang, transition.condition.source) { value ->
            update { it.copy(condition = AnimationExpression(value)) }
        }
        ExpressionField(Lang.Hollowengine.Gui.AnimatorEditor.DURATION.lang, transition.duration.source) { value ->
            update { it.copy(duration = AnimationExpression(value)) }
        }
        NumberRow(Lang.Hollowengine.Gui.AnimatorEditor.PRIORITY.lang, transition.priority) { value -> update { it.copy(priority = value) } }
        NumberRow(Lang.Hollowengine.Gui.AnimatorEditor.EXIT_TIME.lang, transition.exitTime ?: 0f) { value ->
            update { it.copy(exitTime = value.takeIf { time -> time > 0f }) }
        }
    }

    InspectorButton(Lang.Hollowengine.Gui.AnimatorEditor.DELETE_TRANSITION.lang, tags = listOf("danger")) {
        document.edit { it.withoutTransition(layerId, selection.from, selection.to) }
        onSelect(AnimatorSelection.Layer(layerId))
    }
}

@Composable
internal fun PlayModeRow(current: AnimationPlayMode, onChange: (AnimationPlayMode) -> Unit) {
    Label(Lang.Hollowengine.Gui.AnimatorEditor.PLAY_MODE.lang)
    Pills(AnimationPlayMode.entries, current, { it.name.lowercase() }, onChange)
}
