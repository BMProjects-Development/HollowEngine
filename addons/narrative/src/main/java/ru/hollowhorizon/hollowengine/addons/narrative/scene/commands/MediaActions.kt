package ru.hollowhorizon.hollowengine.addons.narrative.scene.commands

import ru.hollowhorizon.hollowengine.addons.narrative.story.StoryCategory
import kotlinx.coroutines.delay
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.Vec3
import ru.hollowhorizon.hollowengine.addons.narrative.story.SimpleAction
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorAsset
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorCategory
import ru.hollowhorizon.hollowengine.common.models.MaterialRef
import ru.hollowhorizon.hollowengine.common.models.MaterialSpec
import ru.hollowhorizon.hollowengine.common.scripting.story.functions.effects.playSound
import ru.hollowhorizon.hollowengine.common.scripting.story.functions.effects.playVfx
import ru.hollowhorizon.hollowengine.common.scripting.story.functions.effects.stopSound
import ru.hollowhorizon.hollowengine.common.scripting.story.functions.effects.updateSound
import ru.hollowhorizon.hollowengine.common.scripting.story.functions.entities.*
import ru.hollowhorizon.hollowengine.common.time.TICK
import ru.hollowhorizon.hollowengine.common.vfx.VfxFormat
import ru.hollowhorizon.hollowengine.common.vfx.VfxHandle


/** The effects a story started by name, for a node to stop them later: a handle cannot be saved with the story. */
private val namedVfx = HashMap<String, VfxHandle>()

@EditorCategory(StoryCategory.SOUND)
@SimpleAction("play-sound-named")
fun ServerLevel.playNamedSound(id: String, @EditorAsset("ogg", "wav", "mp3") sound: String, pos: Vec3? = null, volume: Float = 1f, pitch: Float = 1f) {
    playSound(sound) {
        this.id = id
        this.volume = volume
        this.pitch = pitch
        this.position = pos
    }
}

@EditorCategory(StoryCategory.SOUND)
@SimpleAction("stop-sound")
fun ServerLevel.stopNamedSound(id: String, fadeOut: Float = 0f) = stopSound(id, fadeOut)

@EditorCategory(StoryCategory.SOUND)
@SimpleAction("change-sound")
fun ServerLevel.changeNamedSound(id: String, volume: Float = 1f, pitch: Float = 1f) {
    updateSound(id, volume, pitch)
}

@EditorCategory(StoryCategory.VFX)
@SimpleAction("play-vfx")
fun ServerLevel.playNamedVfx(id: String, @EditorAsset(VfxFormat.EXTENSION) effect: String, pos: Vec3) {
    namedVfx.put(id, playVfx(pos, effect))?.stop()
}

@EditorCategory(StoryCategory.VFX)
@SimpleAction("play-vfx-on")
fun Entity.playNamedVfx(id: String, @EditorAsset(VfxFormat.EXTENSION) effect: String) {
    namedVfx.put(id, playVfx(effect))?.stop()
}

@EditorCategory(StoryCategory.VFX)
@SimpleAction("move-vfx")
fun moveNamedVfx(id: String, pos: Vec3) {
    namedVfx[id]?.moveTo(pos)
}

@EditorCategory(StoryCategory.VFX)
@SimpleAction("stop-vfx")
fun stopNamedVfx(id: String, immediate: Boolean = false) {
    namedVfx.remove(id)?.stop(immediate)
}

@EditorCategory(StoryCategory.SCREEN)
@SimpleAction("play-video")
fun ServerPlayer.playVideo(@EditorAsset(".mp4", ".webm", ".mkv", ".mov", ".avi") source: String) = PlayVideoPacket(source).send(this)

@EditorCategory(StoryCategory.MATERIALS)
@SimpleAction("set-material")
fun Entity.setMaterial(material: String, @EditorAsset("png") texture: String) {
    setMaterial(MaterialRef.Inline(MaterialSpec(textures = mapOf("Albedo" to texture))), slot = material.takeIf(String::isNotBlank))
}

@EditorCategory(StoryCategory.MATERIALS)
@SimpleAction("reset-material")
fun Entity.resetMaterial(material: String) = resetMaterials(slot = material.takeIf(String::isNotBlank))

@EditorCategory(StoryCategory.MATERIALS)
@SimpleAction("reset-materials")
fun Entity.resetMaterials() = resetMaterials(slot = null)

@EditorCategory(StoryCategory.ANIMATION)
@SimpleAction("play-animation")
suspend fun Entity.playAnimationToEnd(animation: String, fadeIn: Double = 0.2, fadeOut: Double = 0.2, speed: Double = 1.0) {
    playAndWait(animation, fadeIn, fadeOut, speed)
}

@EditorCategory(StoryCategory.ANIMATION)
@SimpleAction("start-animation")
fun Entity.beginAnimation(animation: String, fadeIn: Double = 0.2, fadeOut: Double = 0.2, speed: Double = 1.0) {
    startAnimation(animation, fadeIn, fadeOut, speed)
}

fun Entity.endAnimation(animation: String, fadeOut: Double = 0.2) = stopAnimation(animation, fadeOut)

@EditorCategory(StoryCategory.ANIMATION)
@SimpleAction("stop-all-animations")
fun Entity.endAllAnimations() = stopAllAnimations()

@EditorCategory(StoryCategory.WAIT)
@SimpleAction("next-tick")
suspend fun nextTick() = delay(TICK)
