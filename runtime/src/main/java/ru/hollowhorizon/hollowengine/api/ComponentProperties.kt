package ru.hollowhorizon.hollowengine.api

/** Include this field in the instance's world state, independently of replication. */
@Target(AnnotationTarget.PROPERTY)
annotation class Persistent

/** Leave this field outside the component schema. */
@Target(AnnotationTarget.PROPERTY)
annotation class Local
