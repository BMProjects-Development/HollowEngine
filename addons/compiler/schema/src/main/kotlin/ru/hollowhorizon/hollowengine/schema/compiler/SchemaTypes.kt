package ru.hollowhorizon.hollowengine.schema.compiler

internal val fieldCopies = mapOf(
    "ru.hollowhorizon.hollowengine.common.utils.math.Vec3f" to "copySchemaVec3f",
    "ru.hollowhorizon.hollowengine.common.utils.math.Vec3d" to "copySchemaVec3d",
    "ru.hollowhorizon.hollowengine.common.utils.math.QuatF" to "copySchemaQuatF",
    "ru.hollowhorizon.hollowengine.common.utils.Color" to "copySchemaColor",
    "net.minecraft.core.BlockPos" to "copySchemaBlockPos",
    "net.minecraft.nbt.Tag" to "copySchemaTag",
    "net.minecraft.nbt.CompoundTag" to "copySchemaTag",
    "net.minecraft.nbt.ListTag" to "copySchemaTag",
    "net.minecraft.network.chat.Component" to "copySchemaText",
    "net.minecraft.world.item.ItemStack" to "copySchemaStack",
    "org.joml.Matrix4f" to "copySchemaMatrix",
    "org.joml.Vector3d" to "copySchemaVector3d",
    "org.joml.Vector3f" to "copySchemaVector3f",
)

internal val immutableTypes = setOf(
    "net.minecraft.nbt.StringTag",
    "net.minecraft.resources.ResourceLocation",
    "net.minecraft.world.phys.Vec3",
    "net.minecraft.world.level.block.state.BlockState",
    "java.util.UUID",
)

internal val scalars = setOf(
    "Boolean", "Byte", "Short", "Int", "Long", "Float", "Double", "Char", "String",
).mapTo(hashSetOf()) { "kotlin.$it" }
internal val lists = setOf("kotlin.collections.List", "kotlin.collections.MutableList")
internal val sets = setOf("kotlin.collections.Set", "kotlin.collections.MutableSet")
internal val maps = setOf("kotlin.collections.Map", "kotlin.collections.MutableMap")

internal val collectionTypes = lists + sets + maps
