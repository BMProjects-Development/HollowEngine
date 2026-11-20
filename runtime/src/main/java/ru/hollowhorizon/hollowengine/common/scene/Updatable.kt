package ru.hollowhorizon.hollowengine.common.scene

/**
 * A live component or runtime object that absorbs updated data in place without being recreated.
 *
 * Returning `true` from [update] signals that the state changed and triggers scene revision/change
 * notifications in [SceneComponentStore]; returning `false` leaves revisions untouched.
 */
interface Updatable<T : Any> {
    fun canUpdate(new: T): Boolean = true

    fun update(new: T): Boolean

    /** Returns an independent copy when storing baseline defaults to avoid aliasing in-place mutations. */
    @Suppress("UNCHECKED_CAST")
    fun snapshot(): T = this as T
}

@Suppress("UNCHECKED_CAST")
internal fun <T : Any> Updatable<T>.tryCanUpdate(new: Any): Boolean =
    this::class == new::class && canUpdate(new as T)

@Suppress("UNCHECKED_CAST")
internal fun <T : Any> Updatable<T>.tryUpdate(new: Any): Boolean =
    update(new as T)

internal fun Updatable<*>.trySnapshot(): Any = snapshot()
