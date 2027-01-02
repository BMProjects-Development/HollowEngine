package ru.hollowhorizon.hollowengine.common.colliders

import kotlinx.serialization.SerialName
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorCategory
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorIcon
import kotlinx.serialization.Serializable
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.HitResult
import ru.hollowhorizon.hollowengine.api.Persistent
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.SchemaType
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.common.attachments.api.componentOrNull
import ru.hollowhorizon.hollowengine.common.attachments.api.removeComponent
import ru.hollowhorizon.hollowengine.common.attachments.api.set
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorDescription
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorName
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorRange
import ru.hollowhorizon.hollowengine.common.scene.Component
import ru.hollowhorizon.hollowengine.common.scene.RequiresExtension
import ru.hollowhorizon.hollowengine.common.scene.RootOnly
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang

private const val LANG = Lang.Hollowengine.Component.Hollowengine.Entity.COLLIDERS


/**
 * What a script changed about the colliders of one entity, over what its rig says: kept with the entity
 * and sent to the clients, which aim at the colliders and bump into them themselves.
 */
@Registerable
@RootOnly
@RequiresExtension(Entity::class)
@Syncable
@SerialName("hollowengine:entity/colliders")
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.PHYSICS)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.Rig.COLLIDERS_ID)
class CollidersComponent(
    @EditorDescription(Lang.Hollowengine.Component.Hollowengine.Entity.Colliders.Overrides.HINT)
    @Persistent var overrides: Map<String, ColliderOverride> = emptyMap(),
) : Component()

/** One collider's changes; what is left null stays as the rig has it. */
@Serializable
@SchemaType
data class ColliderOverride(
    @EditorName(Lang.Hollowengine.Component.Hollowengine.Entity.Colliders.ENABLED)
    @EditorDescription(Lang.Hollowengine.Component.Hollowengine.Entity.Colliders.Enabled.HINT)
    val enabled: Boolean? = null,
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Collider.Modes.HIT)
    val hit: Boolean? = null,
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Collider.Modes.INTERACT)
    val interact: Boolean? = null,
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Collider.Modes.CONTACT)
    val contact: ColliderContact? = null,
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Collider.Modes.FORCE)
    @EditorRange(min = 0.0)
    val force: Float? = null,
) {
    val isEmpty: Boolean get() = this == ColliderOverride()

    fun applyTo(modes: ColliderModes): ColliderModes = ColliderModes(
        hit = hit ?: modes.hit,
        interact = interact ?: modes.interact,
        contact = contact ?: modes.contact,
        force = force ?: modes.force,
    )
}

val Entity.collidersComponent: CollidersComponent?
    get() = componentOrNull()

/** [placed], the colliders of [entity] as its rig places them, with what scripts changed about them. */
internal fun applyOverrides(entity: Entity, placed: List<EntityCollider>): List<EntityCollider> {
    val overrides = entity.collidersComponent?.overrides?.takeIf { it.isNotEmpty() } ?: return placed
    return placed.mapNotNull { collider ->
        val override = overrides[collider.name] ?: return@mapNotNull collider
        if (override.enabled == false) return@mapNotNull null
        EntityCollider(collider.name, collider.bone, collider.spec.withModes(override.applyTo(collider.spec.modes)), collider.volume)
    }
}

/** The colliders [specs] gives [entity], as they are with what scripts changed about them. */
internal fun effectiveSpecs(entity: Entity, specs: List<Pair<String?, Collider>>): List<Collider> {
    val overrides = entity.collidersComponent?.overrides.orEmpty()
    return specs.mapNotNull { (_, spec) ->
        val override = overrides[spec.id] ?: return@mapNotNull spec
        if (override.enabled == false) null else spec.withModes(override.applyTo(spec.modes))
    }
}

/** The collider [name] of this entity, to read and change from a script. */
fun Entity.collider(name: String): ColliderHandle = ColliderHandle(this, name)

/**
 * One collider of one entity, as scripts see it: what the rig says with what scripts changed on top.
 * Reading works on either side; changes are made on the server, which saves them with the entity and
 * sends them to the clients.
 */
class ColliderHandle internal constructor(val entity: Entity, val name: String) {
    /** The collider as the rig or scene has it, or null when the entity has no collider of that name. */
    val spec: Collider? get() = EntityColliders.specs(entity).firstOrNull { it.second.id == name }?.second

    val exists: Boolean get() = spec != null

    /** Where the collider is now, or null when it is turned off or the model has not placed it yet. */
    val placed: EntityCollider? get() = entity.colliders.firstOrNull { it.name == name }

    var enabled: Boolean
        get() = override.enabled ?: true
        set(value) = change { it.copy(enabled = value) }

    var hit: Boolean
        get() = modes.hit
        set(value) = change { it.copy(hit = value) }

    var interact: Boolean
        get() = modes.interact
        set(value) = change { it.copy(interact = value) }

    var contact: ColliderContact
        get() = modes.contact
        set(value) = change { it.copy(contact = value) }

    var force: Float
        get() = modes.force
        set(value) = change { it.copy(force = value) }

    /** Puts the collider back the way the rig has it. */
    fun reset() = change { ColliderOverride() }

    private val override: ColliderOverride get() = entity.collidersComponent?.overrides?.get(name) ?: ColliderOverride()

    private val modes: ColliderModes get() = override.applyTo(spec?.modes ?: ColliderModes())

    private fun change(edit: (ColliderOverride) -> ColliderOverride) {
        check(!entity.level().isClientSide) { "Colliders are changed on the server; the clients follow" }
        require(exists) { "${entity.name.string} has no collider named \"$name\"" }

        val overrides = entity.collidersComponent?.overrides.orEmpty().toMutableMap()
        val changed = edit(override)
        if (changed.isEmpty) overrides.remove(name) else overrides[name] = changed

        if (overrides.isNotEmpty()) {
            entity set CollidersComponent(overrides)
        } else {
            entity.removeComponent<CollidersComponent>()
        }
        EntityColliders.forget(entity)
    }
}

/**
 * Deals [amount] of [source] to this entity as a hit on its collider [name]: `onColliderHit` and
 * `DamageSource.colliderHit` see it like any other hit there, a scripted attack on a weak spot, say.
 */
fun Entity.hurtCollider(name: String, source: DamageSource, amount: Float): Boolean {
    val (bone, _) = EntityColliders.specs(this).firstOrNull { it.second.id == name }
        ?: throw IllegalArgumentException("${this.name.string} has no collider named \"$name\"")
    val location = colliders.firstOrNull { it.name == name }?.volume?.center ?: boundingBox.center
    return hurt(ColliderDamageSource(source, ColliderHit(this, name, bone, location)), amount)
}

/** The collider this hit landed on, the crosshair's included, or null when it landed on none. */
val HitResult?.collider: ColliderHit? get() = (this as? ColliderHitResult)?.hit
