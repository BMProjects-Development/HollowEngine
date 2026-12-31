package ru.hollowhorizon.hollowengine.api

/** On a class, retain a runtime attachment. Only annotated properties contribute field values. */
@Target(AnnotationTarget.CLASS, AnnotationTarget.PROPERTY)
annotation class Persistent

/** Leave this field outside the component schema. */
@Target(AnnotationTarget.PROPERTY)
annotation class Local
