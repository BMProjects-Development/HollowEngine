package ru.hollowhorizon.hollowengine.common.commands

import net.minecraft.commands.CommandSourceStack
import net.minecraft.network.chat.Component
import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.common.animation.ModelAnimations
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.models.ModelMetadata
import ru.hollowhorizon.hollowengine.common.models.ServerModelAnimationMetadata
import ru.hollowhorizon.hollowengine.common.npcs.NpcAnimationRuntime
import ru.hollowhorizon.hollowengine.common.utils.*
import java.util.*
import ru.hollowhorizon.hollowengine.generated.Lang

/**
 * Lists a model's animation clips and materials as command feedback. The server reads the model
 * itself, so the answer reaches whoever ran the command, a console or a tool included.
 */
internal fun showModelInfo(source: CommandSourceStack, model: String): Int {
    val loaded = ServerModelAnimationMetadata.model(model)
    if (loaded == null) {
        source.sendFailure(Lang.Hollowengine.Commands.MODEL_UNREADABLE.mcTranslate(model))
        return 0
    }
    source.sendSuccess({ Lang.Hollowengine.Commands.MODEL_ANIMATIONS.mcTranslate(model) }, false)
    val names = ModelAnimations.names(model, loaded.animationsByName.keys, client = false)
    names.sorted().forEach { name ->
        val duration = ServerModelAnimationMetadata.animationDuration(model, name) ?: return@forEach
        source.sendSuccess({ entry(name, " (%.2f s)".format(Locale.ROOT, duration)) }, false)
    }
    source.sendSuccess({ Lang.Hollowengine.Commands.MODEL_MATERIALS.mcTranslate(model) }, false)
    val metadata = ModelMetadata.read(model.rl, LogicalSide.SERVER)
    loaded.materialNames.zip(loaded.importedMaterials.values).sortedBy { it.first }.forEach { (name, material) ->
        val label = metadata.renameOf(name) ?: name
        source.sendSuccess({ entry(label, " -> ${material.texture}") }, false)
    }
    return names.size
}

/** [showModelInfo] for the model [entity] shows. */
internal fun showEntityModel(source: CommandSourceStack, entity: Entity): Int {
    val model = NpcAnimationRuntime.modelOf(entity)
    if (model == null) {
        source.sendFailure(Lang.Hollowengine.Commands.ENTITY_WITHOUT_MODEL.mcTranslate(entity.name))
        return 0
    }
    return showModelInfo(source, model)
}

/** Refuses a clip [entity]'s model does not have, naming the ones it does. Null when it may play. */
internal fun missingAnimation(entity: Entity, animation: String): Component? {
    if (NpcAnimationRuntime.animationDuration(entity, animation) != null) return null
    val clips = NpcAnimationRuntime.animationNames(entity).orEmpty()
    return Lang.Hollowengine.Commands.MODEL_NO_ANIMATION.mcTranslate(
        NpcAnimationRuntime.modelOf(entity).orEmpty(), animation, clips.sorted().joinToString(),
    )
}

private fun entry(name: String, detail: String) =
    ("- ".literal + name.literal + detail.literal)
        .onHoverText("hollowengine.tooltips.copy".mcTranslate)
        .onClickCopy(name)
