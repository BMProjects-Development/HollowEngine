package ru.hollowhorizon.hollowengine.common.ui.scene

import ru.hollowhorizon.hollowengine.common.ui.panels.UiPanel
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import ru.hollowhorizon.hollowengine.api.extensions.ExtensionHandle
import ru.hollowhorizon.hollowengine.common.scene.ComponentRegistry

abstract class UiSceneFixture {
    companion object {
        private val registrations = mutableListOf<ExtensionHandle>()

        @BeforeAll
        @JvmStatic
        fun register() {
            val types = listOf(
                UiSurface::class, UiPanel::class, ScreenProjection::class, UiMarker::class,
                UiBox::class, UiRow::class, UiColumn::class, UiSceneView::class, UiInlineFlow::class, UiImage::class,
                UiText::class, UiButton::class, UiScriptPanel::class, UiAction::class, UiAnchor::class,
                UiTextStyle::class, UiSize::class, UiLayer::class, UiMargin::class, UiPadding::class,
                UiBackground::class, UiBorder::class, UiOpacity::class, UiStyle::class, UiAlign::class,
                UiScroll::class, UiFocus::class, UiInput::class, UiInputTransparent::class,
                UiPivot::class, UiClip::class, UiFilter::class, UiGap::class,
            )
            for (type in types) if (ComponentRegistry.ofOrNull(type) == null) {
                registrations += ComponentRegistry.registerAnnotated(type.java)
            }
        }

        @AfterAll
        @JvmStatic
        fun unregister() {
            registrations.asReversed().forEach { it.close() }
            registrations.clear()
        }
    }
}
