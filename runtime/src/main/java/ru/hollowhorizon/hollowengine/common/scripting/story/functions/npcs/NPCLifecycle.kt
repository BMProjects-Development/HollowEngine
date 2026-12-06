package ru.hollowhorizon.hollowengine.common.scripting.story.functions.npcs

import net.minecraft.server.level.ServerLevel
import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.Vec2
import net.minecraft.world.phys.Vec3
import ru.hollowhorizon.hollowengine.common.attachments.components.Model
import ru.hollowhorizon.hollowengine.common.attachments.components.NameplateMode
import ru.hollowhorizon.hollowengine.common.attachments.api.modelNode
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorModel
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorNpcId
import ru.hollowhorizon.hollowengine.common.entities.NpcEntity
import ru.hollowhorizon.hollowengine.common.entities.setNameplate
import ru.hollowhorizon.hollowengine.common.npcs.inventory.NpcInventory
import ru.hollowhorizon.hollowengine.common.npcs.registry.ServerNpcs
import ru.hollowhorizon.hollowengine.common.npcs.registry.npcs
import ru.hollowhorizon.hollowengine.common.scene.setModel
import ru.hollowhorizon.hollowengine.common.utils.currentServer
import ru.hollowhorizon.hollowengine.common.utils.isValidRL
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF

/**
 * Создаёт и возвращает нового NPC (`NpcEntity`) в указанной позиции и с заданными параметрами внешнего вида, поведения и анимации.
 *
 * Эта функция используется для быстрой генерации NPC с полной кастомизацией: модель, текстуры, анимации, масштаб, имя, и прочее.
 * Она подходит как для статических, так и для интерактивных персонажей, включая анимированных мобов, актёров сцен и сюжетных героев.
 *
 * ### Пример использования:
 * ```
 * npc(
 *     pos = Vec3(10.0, 64.0, 10.0),
 *     name = "Guide",
 *     model = "my_mod:models/entity/guide.gltf"
 * )
 * ```
 *
 * @param pos Позиция размещения NPC в мире (в мировых координатах).
 * @param name Отображаемое имя NPC. Показывается над головой, если [nameplateMode] = NameplateMode.SHOW.
 * @param model Путь к 3D-модели в формате `.gltf`. Используется для рендеринга внешности NPC.
 * @param rotation Начальная ориентация NPC: `x` - yaw, `y` - pitch, в градусах.
 * @param world Идентификатор мира, в котором должен появиться NPC. Например: `"minecraft:overworld"`.
 * @param attributes Дополнительные числовые параметры NPC (например, `"health"` → `20f`, `"speed"` → `0.3f`), определяют поведение.
 * @param transform Локальные трансформации модели: смещение, поворот и масштаб по всем осям.
 * @param nameplateMode Initial nameplate visibility mode.
 * @param inverseHeadRotation Если `true`, голова NPC будет поворачиваться в противоположную сторону (например, для камеры от 3-го лица).
 * @param id Id автора, например `"village:blacksmith"`. Если живой NPC с таким id уже есть, возвращается он, а остальные
 * параметры не применяются: перезапуск сцены не плодит двойников. Если его чанк не загружен, возвращается сущность вне
 * мира, которая станет телом при загрузке чанка. Без id каждый вызов создаёт нового NPC.
 *
 * @return Созданный экземпляр [NpcEntity], добавленный в мир.
 */
@Deprecated("Use ServerLevel.npc(pos, id) { ... } to configure the NPC before spawning.")
fun npc(
    pos: Vec3,
    name: String = "NPC",
    @EditorModel(Model.DEFAULT) model: String = Model.DEFAULT,
    rotation: Vec2 = rotation(0, 0),
    world: String = "minecraft:overworld",
    attributes: Map<String, Float> = emptyMap(),
    transform: TrsTransformF = TrsTransformF(),
    nameplateMode: NameplateMode = NameplateMode.SHOW,
    inverseHeadRotation: Boolean = false,
    inventorySize: Int = NpcInventory.DEFAULT_SIZE,
    @EditorNpcId id: String? = null,
): NpcEntity {
    assert(model.isValidRL()) {
        "Non [a-z0-9/._-] character in path of location: $model"
    }

    val npcs = currentServer.npcs
    if (id != null) npcs.alive(id)?.let { return it }

    val level = currentServer.getLevel(currentServer.levelKeys().find { it.location().toString() == world }
        ?: throw IllegalStateException("Dimension $world not found!"))
        ?: throw IllegalStateException("Dimension $world is not loaded!")

    return level.npc(pos, id) {
        inventory.resize(inventorySize)
        moveTo(pos.x, pos.y, pos.z, rotation.x, rotation.y)
        yHeadRot = rotation.x
        yBodyRot = rotation.x

        setModel(model)
        modelNode.persistedTransform.set(transform)

        if (attributes.isNotEmpty()) {
            setAttributes(attributes)
        }

        setNameplate(name, nameplateMode)
    }
}

/**
 * Spawns an NPC at [pos] in this level, after [builder] set it up: model, name, attributes and the rest.
 *
 * @param id the author's id, such as `"village:blacksmith"`. When a live NPC has it, that NPC is returned and
 * [builder] does not run, so a scene that starts again makes no twins.
 */
fun ServerLevel.npc(
    pos: Vec3,
    @EditorNpcId id: String? = null,
    @EditorModel(Model.DEFAULT) builder: NpcEntity.() -> Unit = {},
): NpcEntity {
    val npcs = server.npcs
    if (id != null) npcs.alive(id)?.let { return it }
    return buildNpc(pos, builder).also { npcs.spawn(it, id) }
}

/** An NPC at [pos] set up by [builder], not yet in the world: [ServerNpcs.spawn] adds it. */
fun ServerLevel.buildNpc(pos: Vec3, builder: NpcEntity.() -> Unit = {}): NpcEntity = NpcEntity(this).apply {
    moveTo(pos.x, pos.y, pos.z, 0f, 0f)
    setModel(Model.DEFAULT)
    modelNode.resetPersistedTransform()
    setNameplate("NPC")

    builder()
    refreshDimensions()
}

/**
 * Keeps the chunks around the NPC loaded while [block] runs, for walks and other actions that must finish even
 * where no player is. [NpcEntity.isForceLoaded] does the same for good.
 */
suspend fun <R> NpcEntity.forceLoad(block: suspend NpcEntity.() -> R): R {
    forceLoadCalls++
    try {
        return block()
    } finally {
        forceLoadCalls--
    }
}

fun NpcEntity.despawn() {
    this.remove(Entity.RemovalReason.DISCARDED)
}

/** The position [x], [y], [z], whatever numbers they are. */
fun pos(x: Number, y: Number, z: Number) = Vec3(x.toDouble(), y.toDouble(), z.toDouble())
fun rotation(x: Int, y: Int) = Vec2(x.toFloat(), y.toFloat())
fun rotation(x: Float, y: Float) = Vec2(x, y)
