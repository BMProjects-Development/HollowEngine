package ru.hollowhorizon.hollowengine.client.ui.ide.panels

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import net.minecraft.client.Minecraft
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.widgets.Button
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.config.HollowEngineConfig
import ru.hollowhorizon.hollowengine.generated.Lang


@Composable
internal fun HollowIdeUiProfilerPanel(profiler: UiProfiler, onDisabled: () -> Unit) {
    if (!HollowEngineConfig.debugMode) {
        LaunchedEffect(Unit) { onDisabled() }
        return
    }
    DisposableEffect(profiler) {
        profiler.enabled = true
        onDispose { profiler.enabled = false }
    }
    val snapshot = profiler.snapshot
    Column(
        tags = listOf("ide-panel", "ui-profiler-panel"),
        modifier = Modifier.size(100.percent, 100.percent),
    ) {
        Row(tags = listOf("ui-profiler-toolbar")) {
            ProfilerButton(if (profiler.enabled) Lang.Hollowengine.Gui.Ide.Tools.Profiler.PAUSE.lang else Lang.Hollowengine.Gui.Ide.Tools.Profiler.RESUME.lang) {
                profiler.enabled = !profiler.enabled
            }
            ProfilerButton(Lang.Hollowengine.Gui.Ide.Tools.Profiler.CLEAR.lang) { profiler.clear() }
            ProfilerButton(Lang.Hollowengine.Gui.Ide.Tools.Profiler.COPY.lang) {
                Minecraft.getInstance().keyboardHandler.clipboard = snapshot.report
            }
        }
        Column(
            tags = listOf("ui-profiler-scroll"),
            modifier = Modifier.size(100.percent, 0.percent).grow(1f)
                .scrollable(),
        ) {
            Text(snapshot.report, tags = listOf("ui-profiler-report"))
        }
    }
}

@Composable
private fun ProfilerButton(label: String, action: () -> Unit) = Button(label, onClick = action)
