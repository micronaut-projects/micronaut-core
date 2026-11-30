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
package io.micronaut.typescript.annotation.processing.test

import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.ElementQuery
import io.micronaut.inject.ast.MethodElement
import io.micronaut.inject.visitor.VisitorContext
import io.micronaut.polyglot.processing.JavaSignatures
import io.micronaut.sourcegen.model.ClassTypeDef
import io.micronaut.sourcegen.model.TypeDef

/**
 * How the signatures the guest languages share render the types of Java methods: what the generated types of
 * TypeScript and Python implement and override.
 */
class JavaSignaturesSpec extends AbstractTypeScriptTypeElementSpec {

    void "an array of a type variable erases to the array of its erasure"() {
        when:
        List<TypeDef> erased = buildClassElement('''
package test;

class Box<T extends CharSequence> {
    void put(T[] items, T[][] rows) {
    }
}
''') { ClassElement box ->
            method(box, "put").parameters.collect { JavaSignatures.erasedType(it.genericType) }
        }

        then:
        erased.collect { (it as TypeDef.Array).dimensions() } == [1, 2]
        erased.every { (it as TypeDef.Array).componentType().toString().contains(CharSequence.name) }
    }

    void "a type variable of a method is not replaced by the argument of a type variable of a type that has its name"() {
        when:
        List<TypeDef> rendered = buildClassElement('''
package test;

class Box<T> {
    <U> U same(U value) {
        return value;
    }
}
''') { ClassElement box ->
            MethodElement same = method(box, "same")
            [JavaSignatures.sourceSignatureType(same.genericReturnType, false, [U: ClassElement.of(String)]),
             JavaSignatures.bridgeSignatureType(same.genericReturnType, null, [U: ClassElement.of(String)])]
        }

        then:
        rendered == [TypeDef.variable("U"), TypeDef.variable("U")]
    }

    void "an argument that names a type variable of another type by the same name is rendered once"() {
        when:
        List<String> rendered = buildClassElement('''
package test;

abstract class Lists<T> implements Source<java.util.List<T>> {
}

interface Source<T> {
    T get();
}
''') { ClassElement lists, VisitorContext context ->
            MethodElement get = method(context.getClassElement("test.Source").get(), "get")
            Map<String, ClassElement> arguments = JavaSignatures.resolvedInterfaceMethodTypeArguments(lists, get)
            [JavaSignatures.sourceSignatureType(get.genericReturnType, false, arguments),
             JavaSignatures.bridgeSignatureType(get.genericReturnType, null, arguments)].collect { it.toString() }
        }

        then: "the T of the list is the variable of Lists, which the T of Source was given"
        rendered.size() == 2
        rendered.every { it.contains("java.util.List") && it.contains("name=T") }
    }

    void "the arguments of an interface are found through the superclass that implements it"() {
        when:
        Map<String, String> arguments = buildClassElement('''
package test;

abstract class Names extends Base<String> {
}

abstract class Base<Y> implements Source<Y> {
}

interface Source<X> {
    X get();
}
''') { ClassElement names, VisitorContext context ->
            MethodElement get = method(context.getClassElement("test.Source").get(), "get")
            JavaSignatures.resolvedInterfaceMethodTypeArguments(names, get).collectEntries { name, type -> [name, type.name] }
        }

        then:
        arguments == [X: String.name]
    }

    void "a class of a type variable is the class of its argument, whatever the variable is named"() {
        when:
        TypeDef rendered = buildClassElement('''
package test;

interface Factory<E> {
    E make(Class<E> type);
}
''') { ClassElement factory ->
            JavaSignatures.bridgeSignatureType(method(factory, "make").parameters[0].genericType, null, [E: ClassElement.of(String)])
        }

        then:
        rendered == TypeDef.parameterized(ClassTypeDef.of(Class), ClassTypeDef.of(String))
    }

    private static MethodElement method(ClassElement type, String name) {
        return type.getEnclosedElements(ElementQuery.ALL_METHODS.named(name)).first()
    }
}
