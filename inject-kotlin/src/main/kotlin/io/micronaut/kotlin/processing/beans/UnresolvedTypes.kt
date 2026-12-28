/*
 * Copyright 2017-2026 original authors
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
package io.micronaut.kotlin.processing.beans

import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSDeclaration
import com.google.devtools.ksp.symbol.KSFunctionDeclaration
import com.google.devtools.ksp.symbol.KSPropertyDeclaration
import com.google.devtools.ksp.symbol.KSType
import com.google.devtools.ksp.symbol.KSTypeAlias
import com.google.devtools.ksp.symbol.KSTypeReference

/**
 * Checks whether a class refers to a type that does not exist, or that another processor has yet to generate.
 */
internal class UnresolvedTypes {
    private val visited = HashSet<KSClassDeclaration>()

    /**
     * Checks the types that the class, its nested classes and the super types declared in the same sources refer to:
     * super types, constructor and method parameters, extension receivers, return types and properties. Method
     * bodies are not checked.
     *
     * @param declaration The class
     * @return `true` if one of the types cannot be resolved
     */
    fun isReferredToBy(declaration: KSClassDeclaration): Boolean =
        // a nested class can extend the class that declares it, which is then already being checked
        visited.add(declaration) && (
            declaration.typeParameters.any { it.bounds.any(::isUnresolved) }
                || declaration.superTypes.any(::isUnresolvedSuperType)
                || declaration.primaryConstructor?.let(::isReferredToBy) == true
                || declaration.declarations.any(::isMemberUnresolved)
            )

    private fun isMemberUnresolved(member: KSDeclaration): Boolean =
        when (member) {
            is KSClassDeclaration -> isReferredToBy(member)
            is KSFunctionDeclaration -> isReferredToBy(member)
            is KSPropertyDeclaration -> isUnresolved(member.type)
                || member.extensionReceiver?.let(::isUnresolved) == true
            else -> false
        }

    private fun isReferredToBy(function: KSFunctionDeclaration): Boolean =
        function.extensionReceiver?.let(::isUnresolved) == true
            || function.parameters.any { isUnresolved(it.type) }
            || function.returnType?.let(::isUnresolved) == true
            || function.typeParameters.any { it.bounds.any(::isUnresolved) }

    private fun isUnresolvedSuperType(reference: KSTypeReference): Boolean {
        val type = reference.resolve()
        if (isUnresolved(type)) {
            return true
        }
        var declaration = type.declaration
        while (declaration is KSTypeAlias) {
            declaration = declaration.type.resolve().declaration
        }
        // the members of a super type are inherited, and only those of a source can refer to a generated type
        return declaration is KSClassDeclaration
            && declaration.containingFile != null
            && isReferredToBy(declaration)
    }

    private fun isUnresolved(reference: KSTypeReference): Boolean = isUnresolved(reference.resolve())

    private fun isUnresolved(type: KSType): Boolean =
        type.isError
            || (type.declaration as? KSTypeAlias)?.let { isUnresolved(it.type) } == true
            || type.arguments.any { argument -> argument.type?.let(::isUnresolved) == true }
}
