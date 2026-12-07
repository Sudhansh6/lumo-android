package com.sudhansh6.lumo

/** Marks raw content with a generic type (e.g. String) for the JVM logging privacy source test. */
@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY, AnnotationTarget.LOCAL_VARIABLE)
@Retention(AnnotationRetention.SOURCE)
internal annotation class LogContent
