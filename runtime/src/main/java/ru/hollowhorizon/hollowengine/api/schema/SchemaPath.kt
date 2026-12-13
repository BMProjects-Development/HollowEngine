package ru.hollowhorizon.hollowengine.api.schema

/** A change address within a single component schema. */
@ConsistentCopyVisibility
data class SchemaPath internal constructor(val fields: List<SchemaField> = emptyList()) {
    internal fun child(field: SchemaField) = SchemaPath(fields + field)
    internal val rootField get() = fields.firstOrNull()
    val keys get() = fields.map(SchemaField::key)
}
