package ru.hollowhorizon.hollowengine.common.ui.scene

import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import ru.hollowhorizon.hollowengine.api.extensions.ExtensionHandle
import ru.hollowhorizon.hollowengine.client.ui.px
import ru.hollowhorizon.hollowengine.client.ui.scene.SceneUiHost
import ru.hollowhorizon.hollowengine.client.ui.style.UiProps
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.panels.UiPanel

abstract class UiSceneFixture {
    protected var time = 0L
    protected fun SceneUiHost.draw() = frame(320f, 180f, 10f, 10f, time.also { time += 16_000_000L })

    protected fun SceneObject.control(name: String): SceneObject = create(name).also { control ->
        control.attach(UiButton(name))
        control.addComponent<UiSize>().apply {
            SceneStyleModifiers.write(this, UiProps.Width, 100.px)
            SceneStyleModifiers.write(this, UiProps.Height, 32.px)
        }
        SceneStyleModifiers.write(control.addComponent<UiFocus>(), UiProps.Focusable, true)
        control.attach(UiAction(SurfaceAction.EVENT, name))
    }

    companion object {
        private val registrations = mutableListOf<ExtensionHandle>()

        @BeforeAll
        @JvmStatic
        fun register() {
            val types = listOf(
                SceneCamera::class, SceneEnvironment::class, SceneCameraVisibility::class,
                UiSurface::class, UiPanel::class, ScreenProjection::class, UiMarker::class,
                UiBox::class, UiRow::class, UiColumn::class, UiSceneView::class, UiInlineFlow::class, UiImage::class,
                UiText::class, UiButton::class, UiScriptPanel::class, UiAction::class, UiAnchor::class,
                UiTextStyle::class, UiSize::class, UiLayer::class, UiMargin::class, UiPadding::class,
                UiBoxShadow::class, UiCorners::class, UiTextEffects::class,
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
