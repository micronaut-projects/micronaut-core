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
package io.micronaut.kotlin.processing.visitor

import com.google.devtools.ksp.*
import com.google.devtools.ksp.symbol.*
import io.micronaut.context.annotation.Executable
import io.micronaut.inject.ast.*
import io.micronaut.inject.ast.annotation.ElementAnnotationMetadataFactory

internal abstract class AbstractKotlinPropertyAccessorMethodElement<T : KotlinNativeElement>(
    nativeType: T,
    private val accessor: KSPropertyAccessor,
    private val visibility: Visibility,
    owningType: KotlinClassElement,
    elementAnnotationMetadataFactory: ElementAnnotationMetadataFactory,
    visitorContext: KotlinVisitorContext,
) : AbstractKotlinMethodElement<T>(
    nativeType,
    visitorContext.getBinaryName(accessor),
    owningType,
    elementAnnotationMetadataFactory,
    visitorContext
), MethodElement {

    override val declaration: KSDeclaration? by lazy {
        accessor.receiver
    }

    override val internalDeclaringType: ClassElement by lazy {
        resolveDeclaringType(accessor.receiver, owningType)
    }

    override val internalDeclaredTypeArguments: Map<String, ClassElement> = emptyMap()

    override fun isSynthetic() = true

    /**
     * The annotations of the property are merged into its accessors. An annotation on the accessor itself that has
     * [Executable] as a stereotype is therefore declared as [Executable], to tell it from one of the property.
     */
    fun declareExecutable() {
        val isExecutable = accessor.annotations.any { annotation ->
            visitorContext.getClassElement(visitorContext.getAnnotationTypeName(annotation))
                .filter { it.hasStereotype(Executable::class.java) }
                .isPresent
        }
        if (isExecutable) {
            // The value of the accessor has the aliases resolved, unlike the one of the annotation type
            methodAnnotationMetadata.getAnnotation(Executable::class.java)?.let { annotate(it) }
        }
    }

    override fun isFinal() = !accessor.receiver.isOpen()

    override fun isAbstract(): Boolean = accessor.receiver.isAbstract()

    @OptIn(KspExperimental::class)
    override fun resolveThrownTypes() = visitorContext.resolver.getJvmCheckedException(accessor)

    override fun isPublic() = visibility == Visibility.PUBLIC

    override fun isProtected() = visibility == Visibility.PROTECTED

    override fun isPrivate() = visibility == Visibility.PRIVATE

    override fun hides(memberElement: MemberElement) =
        // not sure how to implement this correctly for Kotlin
        false

    override fun hides(hiddenMethod: MethodElement) =
        // not sure how to implement this correctly for Kotlin
        false

}
