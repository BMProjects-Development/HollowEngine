package ru.hollowhorizon.hollowengine.common.ui.scene

import kotlinx.serialization.SerialName
import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.client.ui.UiLength
import ru.hollowhorizon.hollowengine.client.ui.flattenModifiers
import ru.hollowhorizon.hollowengine.client.ui.scene.ModifierBindings
import ru.hollowhorizon.hollowengine.client.ui.style.UiProps
import ru.hollowhorizon.hollowengine.client.ui.toStylePatch
import ru.hollowhorizon.hollowengine.common.scene.ComponentRegistry
import ru.hollowhorizon.hollowengine.common.scene.SceneComponentData
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

/** Like an addon, this file consumes style declarations compiled in another source set. */
@Registerable
@Syncable
@SerialName("test:label_spacing")
private class LabelSpacing : UiStyleModifier()

private object TestStyles : ModifierBindings() {
    init {
        registerModifier<LabelSpacing>(UiProps.LineSpacing, UiProps.Margin)
    }
}

class ModifierRegistrationTest {
    @Test
    fun `a new group works with precompiled style declarations and the regular component codec`() {
        ComponentRegistry.registerAnnotated(LabelSpacing::class.java).use {
            val modifier = LabelSpacing()
            TestStyles.write(modifier, UiProps.LineSpacing, 3f)
            val margin = UiProps.Margin.defaultFor(null).copy(left = UiLength.Percent(0.25f))
            TestStyles.write(modifier, UiProps.Margin, margin)
            val encoded = requireNotNull(SceneComponentData.encode(modifier, true))
            val restored = assertIs<LabelSpacing>(SceneComponentData.readPrefab(encoded).data)
            TestStyles.write(restored, UiProps.LineSpacing, null)
            val patch = listOf(TestStyles.apply(restored)).flattenModifiers().toStylePatch()
            assertEquals(margin, patch[UiProps.Margin])
            assertNull(patch[UiProps.LineSpacing])
            assertEquals(3f, TestStyles.read(modifier, UiProps.LineSpacing))
        }
    }
}
