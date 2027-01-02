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

import com.google.devtools.ksp.symbol.KSDeclaration
import com.google.devtools.ksp.symbol.KSModifierListOwner
import com.google.devtools.ksp.symbol.KSType
import com.google.devtools.ksp.symbol.Modifier
import com.google.devtools.ksp.symbol.Origin
import io.micronaut.core.annotation.AnnotationMetadata
import io.micronaut.core.util.ArrayUtils
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.GenericPlaceholderElement
import io.micronaut.inject.ast.MemberElement
import io.micronaut.inject.ast.MethodElement
import io.micronaut.inject.ast.ParameterElement
import io.micronaut.inject.ast.annotation.ElementAnnotationMetadata
import io.micronaut.inject.ast.annotation.ElementAnnotationMetadataFactory
import io.micronaut.inject.ast.annotation.MethodElementAnnotationsHelper
import io.micronaut.inject.ast.annotation.MutableAnnotationMetadataDelegate
import io.micronaut.inject.processing.ImplicitlyFinalMethod
import io.micronaut.inject.processing.ProcessingException

internal abstract class AbstractKotlinMethodElement<T : KotlinNativeElement>(
    private val nativeType: T,
    private val name: String,
    private val owningType: KotlinClassElement,
    annotationMetadataFactory: ElementAnnotationMetadataFactory,
    visitorContext: KotlinVisitorContext
) : AbstractKotlinElement<T>(nativeType, annotationMetadataFactory, visitorContext),
    io.micronaut.inject.ast.KotlinMethodElement,
    ImplicitlyFinalMethod {

    abstract val declaration: KSDeclaration?
    abstract val internalDeclaringType: ClassElement
    abstract val internalDeclaredTypeArguments: Map<String, ClassElement>
    abstract val internalReturnType: ClassElement
    abstract val internalGenericReturnType: ClassElement
    abstract val resolvedParameters: List<ParameterElement>

    private val methodHelper by lazy {
        MethodElementAnnotationsHelper(this, annotationMetadataFactory)
    }

    override fun getMethodAnnotationMetadata(): ElementAnnotationMetadata =
        methodHelper.getMethodAnnotationMetadata(presetAnnotationMetadata)

    override fun getAnnotationMetadataToWrite(): MutableAnnotationMetadataDelegate<*> =
        methodHelper.getMethodAnnotationMetadata(presetAnnotationMetadata)

    override fun getAnnotationMetadata(): AnnotationMetadata =
        methodHelper.getAnnotationMetadata(presetAnnotationMetadata)

    override fun getModifiers() = super<AbstractKotlinElement>.getModifiers()

    override fun getNonFinalHint(): String? {
        val source = declaration
        // KSP also processes Java sources, where only a final modifier makes a method final
        if (source == null || source.origin != Origin.KOTLIN || source.modifiers.contains(Modifier.FINAL) || isPrivate) {
            return null
        }
        return "Kotlin classes and methods are final by default, and the all-open compiler plugin ignores annotations on methods." +
            " Declare both the class and the method open. If the all-open plugin already opens the class through another annotation," +
            " pass the name of that annotation to KSP in the kotlin.allopen.annotations argument."
    }

    override fun getDeclaredTypeArguments() = internalDeclaredTypeArguments

    override fun getDeclaredTypeVariables() =
        declaredTypeArguments.values.map { it as GenericPlaceholderElement }.toMutableList()

    override fun isDefault(): Boolean {
        return !isAbstract && declaringType.isAbstract
    }

    override fun getKotlinDefaultsTypeName(): String {
        val declaringType = declaringType
        // A class emits the synthetic $default method itself, an interface emits it on the
        // interface, on its DefaultImpls class, or on both, depending on the -jvm-default mode
        if (declaringType.isInterface && visitorContext.hasDefaultImpls) {
            return declaringType.name + "\$DefaultImpls"
        }
        return declaringType.name
    }

    override fun isSuspend(): Boolean {
        val nativeType = nativeType
        return if (nativeType is KSModifierListOwner) {
            nativeType.modifiers.contains(Modifier.SUSPEND)
        } else {
            false
        }
    }

    private val hasContextParameters: Boolean by lazy {
        declaration?.let { visitorContext.hasContextParameters(it) } ?: false
    }

    override fun getSuspendParameters(): Array<ParameterElement> {
        // The JVM method takes the context parameters first, but KSP does not report them, so the
        // parameters are wrong for any code generated to invoke, override or inject the method
        if (hasContextParameters) {
            throw ProcessingException(
                this,
                "Kotlin context parameters are not supported by Micronaut yet: ${declaringType.name}.${declaration!!.simpleName.asString()}. " +
                    "Micronaut cannot generate code that invokes, overrides or injects a function or property with context parameters " +
                    "until KSP exposes them. Remove the context parameters, or the annotations that make Micronaut process the member."
            )
        }
        return if (isSuspend) {
            val continuationParameter =
                visitorContext.getClassElement("kotlin.coroutines.Continuation")
                    .map {
                        var rt = internalGenericReturnType
                        if (rt.isPrimitive && rt.isVoid) {
                            rt = ClassElement.of(Unit::class.java)
                        }
                        val resolvedType = it.withTypeArguments(mapOf("T" to rt))
                        ParameterElement.of(
                            resolvedType,
                            "continuation"
                        )
                    }.orElse(null)
            if (continuationParameter != null) {
                ArrayUtils.concat(parameters, continuationParameter)
            } else {
                parameters
            }
        } else {
            parameters
        }
    }

    override fun overrides(overridden: MethodElement): Boolean {
        if (this == overridden || overridden !is AbstractKotlinMethodElement<*>) {
            return false
        }
        if (name != overridden.getName() || parameters.size != overridden.parameters.size) {
            return false // Fast escape
        }
        if (declaration != null && overridden.declaration != null) {
            return visitorContext.resolver.overrides(declaration!!, overridden.declaration!!)
        }
        return false
    }

    override fun hides(memberElement: MemberElement) =
        // not sure how to implement this correctly for Kotlin
        false

    override fun hides(hiddenMethod: MethodElement) =
        // not sure how to implement this correctly for Kotlin
        false

    override fun getName() = name

    override fun getOwningType() = owningType

    override fun getDeclaringType() = internalDeclaringType

    override fun getReturnType() = internalReturnType

    override fun getGenericReturnType() = internalGenericReturnType

    override fun getParameters() = resolvedParameters.toTypedArray()

    override fun withAnnotationMetadata(annotationMetadata: AnnotationMetadata) =
        super<AbstractKotlinElement>.withAnnotationMetadata(annotationMetadata) as MethodElement

    override fun toString(): String {
        return "$simpleName(" + parameters.joinToString(",") {
            if (it.type.isGenericPlaceholder) {
                (it.type as GenericPlaceholderElement).variableName
            } else {
                it.genericType.name
            }
        } + ")"
    }

    /**
     * The checked exceptions of the JVM method: the Kotlin `@Throws` classes, or the `throws`
     * clause of a Java method, in source or compiled.
     */
    protected abstract fun resolveThrownTypes(): Sequence<KSType>

    override fun getThrownTypes(): Array<ClassElement> =
        resolveThrownTypes()
            .map { newClassElement(nativeType, it, declaringType.typeArguments) }
            .toList()
            .toTypedArray()

}
