package ru.hollowhorizon.hollowengine.common.scene

import ru.hollowhorizon.hollowengine.api.schema.SchemaBinding
import ru.hollowhorizon.hollowengine.api.schema.detached

/** Backing storage generated for a schema property. Its presentation and owner share the same exact value. */
class ComponentValue<T> @PublishedApi internal constructor(
    initial: T,
    internal val index: Int,
    private val mutable: Boolean,
) : SceneValue<T> {
    @PublishedApi internal var binding: SchemaBinding? = null
    @PublishedApi internal var exact: T = initial
        private set
    private var start: Number? = null
    private var startTick: Int? = null

    /** Generated Kotlin getter. */
    fun read(): T {
        val owner = binding ?: return exact
        @Suppress("UNCHECKED_CAST")
        return owner.read(this) as T
    }

    /** Generated Kotlin setter. */
    fun write(value: T) = mutate(value, immediate = false, persist = false)

    private fun mutate(value: T, immediate: Boolean, persist: Boolean) {
        val owner = binding
        if (owner == null) {
            check(!persist) { "A detached component property has no persisted state" }
            check(mutable) { "Replace an immutable property through its owner" }
            exact = value
        } else {
            owner.write(index, value, immediate, persist)
        }
    }

    override val definition get() = source(persisted = false)
    override val persisted get() = source(persisted = true)

    @Suppress("UNCHECKED_CAST")
    private fun source(persisted: Boolean): SourceValue<T> =
        (binding?.source(index, persisted) ?: SourceValue.Absent) as SourceValue<T>

    override var current: T
        get() {
            binding?.checkAccess()
            @Suppress("UNCHECKED_CAST")
            return detached(exact) as T
        }
        set(value) = write(value)

    override val previous: T
        get() {
            val owner = binding ?: return current
            @Suppress("UNCHECKED_CAST")
            return detached(owner.previous(this)) as T
        }

    override fun set(value: T) = mutate(value, immediate = true, persist = false)
    override fun setPersisted(value: T) = mutate(value, immediate = false, persist = true)

    internal fun startAt(tick: Int?): Number? = if (tick != null && startTick == tick) start else null

    internal fun assignExact(value: T) {
        exact = value
    }

    internal fun replaceExact(value: T) {
        check(mutable) { "Replace an immutable property through its owner" }
        exact = value
    }

    internal fun updateStart(tick: Int?, before: Any?, after: Any?, snap: Boolean): Boolean {
        if (tick == null) return false
        if (startTick != tick || snap) {
            startTick = tick
            start = null
        }
        if (before is Float && after is Float || before is Double && after is Double) {
            if (before != after && start == null) start = before as Number
        } else start = null
        return start != null
    }

    internal fun sample(tick: Int?, alpha: Float): Any? {
        val target = exact
        if (alpha >= 1f) return target
        val initial = startAt(tick) ?: return target
        if (alpha <= 0f) return initial
        return when (target) {
            is Float -> initial.toFloat() * (1f - alpha) + target * alpha
            is Double -> initial.toDouble() * (1.0 - alpha) + target * alpha
            else -> target
        }
    }
}
