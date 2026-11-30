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
package io.micronaut.typescript.processing;

import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.FieldElement;
import io.micronaut.typescript.compiler.TypeScriptModel.Field;
import io.micronaut.typescript.compiler.TypeScriptModel.Type;
import io.micronaut.typescript.compiler.TypeScriptModel.TypeReference;

import javax.lang.model.element.Element;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * A field of a TypeScript class that the Java type of the class has too: a property of a class whose objects are
 * data, which Java reaches through the accessors of the property, or a field of a bean that Micronaut injects. An
 * injected field is public in Java whatever TypeScript declares it, so that the bean definition of a class sets a
 * field its superclass declares in another package without reflection.
 */
@Internal
final class TypeScriptFieldElement extends AbstractTypeScriptElement implements FieldElement {

    private final FieldMember member;
    private final TypeScriptClassElement declaringType;
    private final ClassElement owningType;

    TypeScriptFieldElement(TypeScriptProcessingEnvironment environment, FieldMember member, TypeScriptClassElement declaringType, ClassElement owningType) {
        super(environment);
        this.member = member;
        this.declaringType = declaringType;
        this.owningType = owningType;
    }

    FieldMember member() {
        return member;
    }

    /**
     * @return What the type variables in scope of the field stand for: those of the declaring type, as the owning
     *     type binds them
     */
    Map<String, ClassElement> variables() {
        Map<String, ClassElement> scope = new LinkedHashMap<>(declaringType.getTypeArguments());
        if (!owningType.getName().equals(declaringType.getName())) {
            scope.putAll(owningType.getTypeArguments(declaringType.getName()));
        } else {
            scope.putAll(owningType.getTypeArguments());
        }
        return scope;
    }

    // the name the field has in Java: a word of the language has another there
    @Override
    public String getName() {
        return TypeScriptStubs.javaFieldName(member.field());
    }

    @Override
    public Field getNativeType() {
        return member.field();
    }

    // What Java reads and writes: the type as it is declared, whatever the owning type binds a type variable to
    @Override
    public ClassElement getType() {
        return environment.typeOf(environment.resolveDeclared(member.field().type(), declaringType.declaredVariables(), redeclaresTypeVariable()), typeUseName());
    }

    @Override
    public ClassElement getGenericType() {
        return environment.typeOf(environment.resolveDeclared(member.field().type(), variables(), redeclaresTypeVariable()), typeUseName());
    }

    // What the type of the field is known by, among the types visitors annotate
    private String typeUseName() {
        return owningType.getName() + ' ' + declaringType.getName() + '#' + getName();
    }

    // Whether a class that the declaring class extends has the field with the type of a type variable: a primitive is
    // an object here then, as it is there
    private boolean redeclaresTypeVariable() {
        Type current = member.owner();
        for (int depth = 0; current != null && depth < 64; depth++) {
            TypeReference superclass = current.superclass();
            current = superclass == null ? null : environment.types().get(superclass.name());
            // by the name TypeScript gives it: the one of Java differs where it is a keyword of Java
            if (current != null && current.fields().stream().anyMatch(field -> field.name().equals(member.field().name()) && field.type().typeVariable())) {
                return true;
            }
        }
        return false;
    }

    @Override
    public ClassElement getDeclaringType() {
        return declaringType;
    }

    // A field a constructor parameter declares is documented where the parameter is
    @Override
    public Optional<String> getDocumentation(boolean parseContent) {
        String owner = member.owner().qualifiedName();
        String comment = environment.documentation(owner, member.field().name());
        if (comment == null && member.field().parameter()) {
            comment = environment.parameterDocumentation(owner, "constructor", member.field().name());
        }
        return documented(comment, parseContent);
    }

    @Override
    public ClassElement getOwningType() {
        return owningType;
    }

    // the Java field of a property is reached through the accessors alone
    @Override
    public boolean isPublic() {
        return !environment.isData(member.owner());
    }

    @Override
    public boolean isProtected() {
        return environment.isData(member.owner());
    }

    @Override
    public boolean isPrivate() {
        return false;
    }

    @Override
    public Element element() {
        return environment.stubs().field(member.owner(), member.field());
    }

    @Override
    protected TypeScriptFieldElement copyThis() {
        return new TypeScriptFieldElement(environment, member, declaringType, owningType);
    }

    @Override
    public FieldElement withAnnotationMetadata(AnnotationMetadata annotationMetadata) {
        return (FieldElement) copyWith(annotationMetadata);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof TypeScriptFieldElement field && field.member.equals(member) && field.owningType.getName().equals(owningType.getName());
    }

    @Override
    public int hashCode() {
        return member.hashCode();
    }

    /**
     * A field as a member of the type that declares it.
     *
     * @param owner The type that declares it
     * @param field The field
     */
    record FieldMember(Type owner, Field field) {
    }
}
