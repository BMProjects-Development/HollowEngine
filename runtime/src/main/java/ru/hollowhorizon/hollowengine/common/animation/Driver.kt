package ru.hollowhorizon.hollowengine.common.animation

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.api.*
import ru.hollowhorizon.hollowengine.api.schema.SchemaPath
import ru.hollowhorizon.hollowengine.common.attachments.editor.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scene.pose.poseEngine
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForUuid
import java.util.UUID
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang

/** A missing component id selects the object's local transform. */
@Serializable
@SchemaType
data class DriverTarget(val node: SceneAddress = SceneAddress.self(), val id: @Serializable(ForUuid::class) UUID? = null)

@Serializable
enum class DriverTransform { POSITION, ROTATION, SCALE }

/** Transform channels are local XYZ positions, Euler degrees and scale factors. */
@Serializable
@SchemaType
data class DriverProperty(
    val target: DriverTarget = DriverTarget(),
    val property: String = "",
    val channel: Int = 0,
) {
    constructor(target: ComponentAddress, property: String, channel: Int = 0) :
            this(DriverTarget(target.node, target.id), property, channel)

    constructor(node: SceneAddress, property: DriverTransform, channel: Int) :
            this(DriverTarget(node), property.name, channel)
}

@Serializable
@SchemaType
data class DriverInput(val name: String = "", val source: DriverProperty = DriverProperty())

internal fun List<DriverInput>.validInputName(name: String) = name.isNotEmpty() &&
        name != "true" && name != "false" && !name.first().isDigit() &&
        name.all { it.isLetterOrDigit() || it == '_' } && count { it.name == name } == 1

/** A persistent channel binding with a clock independent of clip looping and transitions. */
@Registerable
@AllowMultiple
@Syncable
@SerialName("hollowengine:driver")
@EditorName(Lang.Hollowengine.Gui.Drivers.TITLE)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.DRIVER_ID)
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.ANIMATION)
class Driver(
    @EditorWidget(EditorWidgets.DRIVER) @EditorNotAnimated var output: DriverProperty = DriverProperty(),
    @EditorNotAnimated var expression: String = "",
    @EditorNotAnimated var inputs: List<DriverInput> = emptyList(),
) : Component(), SharedTemplateComponent {
    @Local private var graph: DriverGraph? = null

    override fun onEnable() {
        if (sceneObject == null) return
        graph = scene.poseEngine.propertyDrivers(scene).also { it.add(this) }
    }

    override fun onChanged(paths: Set<SchemaPath>) {
        graph?.invalidate()
    }

    override fun onDisable() {
        graph?.remove(this)
        graph = null
    }
}
