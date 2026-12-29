/*
 * Copyright 2017-2022 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.kotlin.processing

import com.google.devtools.ksp.symbol.*
import io.micronaut.core.annotation.Generated
import io.micronaut.core.annotation.Vetoed

internal fun KSPropertySetter.getVisibility(): Visibility {
    val modifierSet = try {
        this.modifiers
    } catch (e: IllegalStateException) {
        // KSP bug: IllegalStateException: unhandled visibility: invisible_fake
        setOf(Modifier.INTERNAL)
    }
    return when {
        modifierSet.contains(Modifier.PUBLIC) -> Visibility.PUBLIC
        modifierSet.contains(Modifier.PRIVATE) -> Visibility.PRIVATE
        modifierSet.contains(Modifier.PROTECTED) ||
                modifierSet.contains(Modifier.OVERRIDE) -> Visibility.PROTECTED
        modifierSet.contains(Modifier.INTERNAL) -> Visibility.INTERNAL
        else -> if (this.origin != Origin.JAVA && this.origin != Origin.JAVA_LIB)
            Visibility.PUBLIC else Visibility.JAVA_PACKAGE
    }
}

/**
 * Whether the declaration is a source of the compilation, rather than a class of the class path.
 */
internal fun KSDeclaration.isCompiledFromSource(): Boolean =
    origin == Origin.KOTLIN || origin == Origin.JAVA

/**
 * Whether the class is processed in its own right: not an annotation, generated or vetoed.
 */
internal fun KSClassDeclaration.isVisited(): Boolean =
    classKind != ClassKind.ANNOTATION_CLASS && annotations.none { annotation ->
        val annotationName = annotation.annotationType.resolve().declaration.qualifiedName?.asString()
        annotationName == Generated::class.java.name || annotationName == Vetoed::class.java.name
    }

/**
 * The class followed by the classes nested in it, at any depth.
 */
internal fun KSClassDeclaration.withNestedClasses(): Sequence<KSClassDeclaration> =
    sequenceOf(this) + declarations
        .filterIsInstance<KSClassDeclaration>()
        .filter { it.classKind != ClassKind.ENUM_ENTRY }
        .flatMap { it.withNestedClasses() }
