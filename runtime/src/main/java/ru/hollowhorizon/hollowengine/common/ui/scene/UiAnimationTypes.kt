package ru.hollowhorizon.hollowengine.common.ui.scene

import ru.hollowhorizon.hollowengine.common.textures.TextureSource
import ru.hollowhorizon.hollowengine.api.schema.SchemaField
import ru.hollowhorizon.hollowengine.client.ui.style.UiFilterEffect.Shader
import ru.hollowhorizon.hollowengine.client.ui.style.UiPaint
import ru.hollowhorizon.hollowengine.common.animation.AnimationValueTypes
import ru.hollowhorizon.hollowengine.common.animation.DiscreteType
import ru.hollowhorizon.hollowengine.common.models.AnimationFieldAdapter
import ru.hollowhorizon.hollowengine.common.models.ComponentAnimationFields
import ru.hollowhorizon.hollowengine.common.models.AnimationFieldAdapters
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.utils.rl

internal fun AnimationValueTypes.registerUiAnimationTypes() {
    register(DiscreteType("hollowengine:texture", TextureSource::class, TextureSource.serializer(),
        validate = { owner, value -> value !is TextureSource.Output || owner is SceneObject && SurfaceImages.problem(owner, value) == null },
        relocate = { source, move ->
            if (source is TextureSource.Output) source.copy(target = source.target.copy(node = move(source.target.node)))
            else source
        },
    ))
}

internal fun AnimationFieldAdapters.registerUiFieldAdapters() {
    with(point) {
        register("hollowengine:ui/image".rl, ImageFields)
        register("hollowengine:ui/background".rl, BackgroundFields)
        register("hollowengine:ui/shader".rl, ShaderFields)
    }
}

private object ImageFields : ComponentAnimationFields(UiImage::class) {
    override fun include(owner: Any, field: SchemaField, after: Any?): Boolean {
        if (field.key == "provider") return false
        return field.key != "surface" || after == null || owner.slot("surface") == null ||
            after.slot("surface") != null || (owner.slot("provider") == after.slot("provider") &&
            owner.slot("texture") == after.slot("texture"))
    }

    override fun companions(name: String) = if (name == "texture") listOf("provider", "surface") else emptyList()

    override fun read(owner: Any, field: SchemaField, stored: Any?): Any? =
        if (field.key == "texture") owner.slot("provider") ?: (stored as? String)?.let { TextureSource.Asset(it) } else stored

    override fun write(owner: Any, field: SchemaField, value: Any?): Any {
        if (field.key != "texture" || value !is TextureSource) return super.write(owner, field, value)
        val image = if (owner.slot("surface") != null) owner.writeSlot("surface", null) else owner
        return image.writeSlot("provider", value as? TextureSource.Output)
            .writeSlot("texture", (value as? TextureSource.Asset)?.location.orEmpty())
    }
}

private object BackgroundFields : ComponentAnimationFields(UiBackground::class) {
    override fun read(owner: Any, field: SchemaField, stored: Any?): Any? =
        if (stored is UiPaint.Image) stored.provider ?: TextureSource.Asset(stored.source) else stored

    override fun write(owner: Any, field: SchemaField, value: Any?): Any {
        val paint = if (value is TextureSource) UiPaint.Image(
            (value as? TextureSource.Asset)?.location.orEmpty(), value as? TextureSource.Output,
        ) else value
        return super.write(owner, field, paint)
    }
}

private object ShaderFields : AnimationFieldAdapter<Shader>(Shader::class) {
    override fun include(owner: Shader, field: SchemaField, after: Shader?) = field.key != "providers"

    override fun read(owner: Shader, field: SchemaField, stored: Any?): Any? =
        if (field.key == "textures") owner.textures.mapValues { TextureSource.Asset(it.value) } + owner.providers else stored

    override fun write(owner: Shader, field: SchemaField, value: Any?): Any {
        if (field.key != "textures" || value !is Map<*, *>) return super.write(owner, field, value)
        val assets = mutableMapOf<String, String>()
        val links = mutableMapOf<String, TextureSource.Output>()
        for ((key, source) in value) when (source) {
            is TextureSource.Asset -> assets[key as String] = source.location
            is TextureSource.Output -> links[key as String] = source
        }
        return owner.copy(textures = assets, providers = links)
    }
}
