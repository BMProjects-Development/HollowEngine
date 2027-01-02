package ru.hollowhorizon.hollowengine.client.ui.ide.files.animator

import androidx.compose.runtime.Composable
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.ui.widgets.ExpressionEditing
import ru.hollowhorizon.hollowengine.client.ui.inspector.TextRow
import ru.hollowhorizon.hollowengine.generated.Assets

internal const val AnimatorStylesheet = Assets.Hollowengine.Ui.Styles.ANIMATOR_EDITOR_ID

@Composable
internal fun ExpressionField(
    label: String,
    value: String,
    id: String? = null,
    help: String? = null,
    editing: ExpressionEditing<AnimatorEvaluationContext> = AnimationExpressionEditing,
    onChange: (String) -> Unit,
) = TextRow(
    label = label,
    help = help,
    value = value,
    id = id,
    completions = editing.completions,
    highlighter = editing.highlighter,
    diagnostics = editing.diagnostics(value),
    highlightRevision = editing.hashCode().toLong(),
    onChange = onChange,
)
