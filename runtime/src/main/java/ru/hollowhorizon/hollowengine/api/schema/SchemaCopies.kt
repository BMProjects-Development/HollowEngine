package ru.hollowhorizon.hollowengine.api.schema

import net.minecraft.core.BlockPos
import net.minecraft.nbt.Tag
import net.minecraft.network.chat.Component
import net.minecraft.world.item.ItemStack
import org.joml.Matrix4f
import org.joml.Vector3d
import org.joml.Vector3f
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.utils.math.QuatF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3d
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f

/** Return an independent value of the same type. Only immutable implementations may return themselves. */
interface SchemaCopyable {
    fun copyForSchema(): Any
}

// The compiler selects a typed function for each field, including nested collection elements.
fun copySchemaObject(value: SchemaCopyable?) = value?.copyForSchema()
fun copySchemaVec3f(value: Vec3f?) = value?.let(::Vec3f)
fun copySchemaVec3d(value: Vec3d?) = value?.let(::Vec3d)
fun copySchemaQuatF(value: QuatF?) = value?.let(::QuatF)
fun copySchemaColor(value: Color?) = value?.copy()
fun copySchemaBlockPos(value: BlockPos?) = value?.immutable()
fun copySchemaTag(value: Tag?) = value?.copy()
fun copySchemaText(value: Component?) = value?.copy()
fun copySchemaStack(value: ItemStack?) = value?.copy()
fun copySchemaMatrix(value: Matrix4f?) = value?.let(::Matrix4f)
fun copySchemaVector3d(value: Vector3d?) = value?.let(::Vector3d)
fun copySchemaVector3f(value: Vector3f?) = value?.let(::Vector3f)

fun copySchemaList(value: List<*>?, copy: (Any?) -> Any?) = value?.mapTo(ArrayList(), copy)
fun copySchemaSet(value: Set<*>?) = value?.let(::LinkedHashSet)
fun copySchemaMap(value: Map<*, *>?, copy: (Any?) -> Any?) = value?.mapValues { copy(it.value) }
