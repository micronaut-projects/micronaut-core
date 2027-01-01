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

import io.micronaut.context.ApplicationContext
import io.micronaut.context.event.BeanDestroyedEventListener
import io.micronaut.context.exceptions.NoSuchBeanException
import io.micronaut.core.annotation.AnnotationClassValue
import io.micronaut.core.annotation.Indexed
import io.micronaut.core.type.Argument
import io.micronaut.inject.BeanDefinitionReference
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.qualifiers.Qualifiers
import io.micronaut.inject.visitor.TypeElementVisitor
import io.micronaut.inject.visitor.VisitorContext

/**
 * The beans of TypeScript that are found by an index: a type or an annotation that names it.
 */
class IndexedSpec extends AbstractTypeScriptTypeElementSpec {

    private static final String MARKER = '''
package beside;

public interface Marker {

    default String name() {
        return "marker";
    }
}
'''

    // two annotations that are their own index, of which one is inherited, and one that is no index
    private static final String[] ANNOTATIONS = ['''
package beside;

import io.micronaut.core.annotation.Indexed;
import jakarta.inject.Singleton;
import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
@Singleton
@Indexed(Marked.class)
public @interface Marked {
}
''', '''
package beside;

import io.micronaut.core.annotation.Indexed;
import jakarta.inject.Singleton;
import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
@Inherited
@Singleton
@Indexed(InheritedMarked.class)
public @interface InheritedMarked {
}
''', '''
package beside;

import jakarta.inject.Singleton;
import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
@Singleton
public @interface Plain {
}
''']

    private Collection<TypeElementVisitor> visitors = []

    @Override
    protected Collection<TypeElementVisitor> getLocalTypeElementVisitors() {
        return visitors
    }

    void "a factory that is an event listener does not make its product one"() {
        given:
        ApplicationContext context = buildContext('''
import { Bean, Factory } from "java:io.micronaut.context.annotation";
import type { BeanDestroyedEvent, BeanDestroyedEventListener } from "java:io.micronaut.context.event";
import { Singleton } from "java:jakarta.inject";
import { StringBuilder } from "java:java.lang";

export class Product {
    name(): string {
        return "product";
    }
}

@Factory
export class ProductFactory implements BeanDestroyedEventListener<Product> {
    constructor(private readonly destroyed: StringBuilder) {
    }

    @Singleton
    @Bean({ preDestroy: "name" })
    product(): Product {
        return new Product();
    }

    onDestroyed(event: BeanDestroyedEvent<Product>): void {
        this.destroyed.append("destroyed " + event.getBean().name());
    }
}

@Factory
export class Builders {
    @Singleton
    builder(): StringBuilder {
        return new StringBuilder();
    }
}
''')
        Class<?> product = context.classLoader.loadClass("app.Product")
        StringBuilder destroyed = context.getBean(StringBuilder)

        expect: "the product is indexed by the listener type of its factory, but is no candidate for it"
        context.getBeanDefinitions(BeanDestroyedEventListener)*.beanType.contains(product)
        !context.getBeanDefinitions(BeanDestroyedEventListener).find { it.beanType == product }.isCandidateBean(Argument.of(BeanDestroyedEventListener))

        when: "the product is created and the context is shut down, which resolves the listeners"
        def bean = context.getBean(product)
        context.close()

        then:
        bean != null
        noExceptionThrown()
        destroyed.toString() == "destroyed product"
    }

    void "a bean is enumerable by a type it does not implement that a visitor indexes it by, and is never one"() {
        given:
        java(MARKER)
        visitors = [new IndexingVisitor()]
        ApplicationContext context = buildContext('''
import { Marker } from "java:beside";
import { Requires } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Test {
}

@Singleton
@Requires({ missingBeans: [Marker] })
export class MissingMarkerCondition {
}

@Singleton
@Requires({ beans: [Marker] })
export class PresentMarkerCondition {
}
''')
        Class<?> test = context.classLoader.loadClass("app.Test")
        Class<?> marker = context.classLoader.loadClass("beside.Marker")
        def definitions = context.getBeanDefinitions(marker)

        expect:
        !marker.isAssignableFrom(test)
        definitions*.beanType == [test]
        ((BeanDefinitionReference<?>) definitions[0]).indexes.toList() == [marker]
        !definitions[0].isCandidateBean(Argument.of(marker))
        definitions[0].isCandidateBean(Argument.of(test))

        and: "the bean is indexed once by its own type"
        context.getBeanDefinitions(test)*.beanType == [test]
        context.getBean(test).is(context.getBean(test))

        and: "and is not provided as the type it is indexed by"
        !context.containsBean(marker)
        context.getBeansOfType(marker).isEmpty()
        context.findBeanDefinition(marker).isEmpty()
        context.containsBean(context.classLoader.loadClass("app.MissingMarkerCondition"))
        !context.containsBean(context.classLoader.loadClass("app.PresentMarkerCondition"))

        when:
        context.getBean(marker)

        then:
        NoSuchBeanException e = thrown()
        e.message.contains("beside.Marker")

        cleanup:
        context.close()
    }

    void "a bean that is indexed by its annotations is enumerable beside those that implement the type"() {
        given:
        java(MARKER, '''
package beside;

import io.micronaut.core.annotation.Indexed;
import java.lang.annotation.*;

@Retention(RetentionPolicy.RUNTIME)
@Indexed(Marker.class)
public @interface MarkerStereotype {
}
''')
        ApplicationContext context = buildContext('''
import { Marker, MarkerStereotype } from "java:beside";
import type { BeanProvider } from "java:io.micronaut.context";
import { Indexed } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";

export const Declared = annotation(Indexed(Marker));

@Singleton
@MarkerStereotype
export class Test {
}

@Singleton
@Indexed(Marker)
export class DirectlyIndexed {
}

@Singleton
@Declared
export class IndexedByDeclared {
}

@Singleton
export class Impl implements Marker {
    name(): string {
        return "impl";
    }
}

@Singleton
export class Consumer {
    constructor(readonly markers: Marker[], readonly provider: BeanProvider<Marker>) {
    }

    read(): string {
        return `${this.markers.length} ${this.markers[0].name()} ${this.provider.isPresent()} ${this.provider.isUnique()} ${this.provider.isResolvable()} ${this.provider.get().name()}`;
    }
}
''')
        Class<?> marker = context.classLoader.loadClass("beside.Marker")
        Class<?> impl = context.classLoader.loadClass("app.Impl")
        def definitions = context.getBeanDefinitions(marker)

        expect: "that all are enumerable"
        definitions*.beanType*.simpleName.toSorted() == ["DirectlyIndexed", "Impl", "IndexedByDeclared", "Test"]

        and: "but that only the one that implements the type is provided as it"
        context.getBean(marker).class == impl
        context.getBeansOfType(marker)*.class == [impl]
        context.findBeanDefinition(marker).get().beanType == impl
        context.containsBean(marker)
        getBean(context, "app.Consumer").read() == "1 impl true true true impl"

        and: "and that the others are beans of their own types"
        getBean(context, "app.Test") != null
        getBean(context, "app.DirectlyIndexed") != null
        getBean(context, "app.IndexedByDeclared") != null

        cleanup:
        context.close()
    }

    void "a stereotype that is no index is found by looking at every definition"() {
        given:
        java(ANNOTATIONS)
        ApplicationContext context = buildContext('''
import { Marked, Plain } from "java:beside";
import { Singleton } from "java:jakarta.inject";

@Plain
export class PlainOne {
}

@Plain
export class PlainTwo {
}

@Marked
export class MarkedOne {
}

@Marked
export class MarkedTwo {
}

@Singleton
export class Neither {
}
''')
        Class<?> plain = context.classLoader.loadClass("beside.Plain")
        Class<?> marked = context.classLoader.loadClass("beside.Marked")
        def scanned = context.getBeanDefinitions(Qualifiers.byStereotype(plain))
        def byName = context.getBeanDefinitions(Qualifiers.byStereotype(marked.name))

        expect:
        Qualifiers.byStereotype(plain).getIndexedArgument() == null
        Qualifiers.byStereotype(marked).getIndexedArgument().type == marked
        scanned*.beanType*.simpleName.toSorted() == ["PlainOne", "PlainTwo"]
        scanned*.beanType*.name == context.getAllBeanDefinitions().findAll { it.hasStereotype(plain) }*.beanType*.name
        context.getBeanDefinitions(plain).isEmpty()

        and: "as one that is an index is, where it is asked for by its name"
        Qualifiers.byStereotype(marked.name).getIndexedArgument() == null
        byName*.beanType*.simpleName.toSorted() == ["MarkedOne", "MarkedTwo"]
        byName*.beanType*.name == context.getBeanDefinitions(Qualifiers.byStereotype(marked))*.beanType*.name

        cleanup:
        context.close()
    }

    void "the beans of an annotation that is its own index are enumerable by it, inherited or not"() {
        given:
        java(ANNOTATIONS)
        ApplicationContext context = buildContext('''
import { InheritedMarked, Marked } from "java:beside";
import { Singleton } from "java:jakarta.inject";

@Marked
export class One {
}

@Singleton
export class NotMarked {
}

@Marked
export class Base {
}

export class Sub extends Base {
}

@InheritedMarked
export class InheritedBase {
}

export class InheritedSub extends InheritedBase {
}
''')
        Class<?> marked = context.classLoader.loadClass("beside.Marked")
        Class<?> inheritedMarked = context.classLoader.loadClass("beside.InheritedMarked")
        def scanned = { Class<?> stereotype -> context.getAllBeanDefinitions().findAll { it.hasStereotype(stereotype) }*.beanType*.name }

        expect:
        context.getBeanDefinitions(marked)*.beanType*.simpleName.toSorted() == ["Base", "One"]
        context.getBeanDefinitions(inheritedMarked)*.beanType*.simpleName.toSorted() == ["InheritedBase", "InheritedSub"]

        and: "in the order in which every definition is looked at"
        context.getBeanDefinitions(marked)*.beanType*.name == scanned(marked)
        context.getBeanDefinitions(inheritedMarked)*.beanType*.name == scanned(inheritedMarked)
        context.getBeanDefinitions(Qualifiers.byStereotype(marked))*.beanType*.name == scanned(marked)

        cleanup:
        context.close()
    }

    void "a bean that is exposed as a type alone is not enumerable by an indexed type it implements"() {
        given:
        java('''
package beside;

import io.micronaut.core.annotation.Indexed;

@Indexed(Handler.class)
public interface Handler {
}
''')
        ApplicationContext context = buildContext('''
import type { Handler } from "java:beside";
import { Bean } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";

@Singleton
export class Default implements Handler {
}

@Singleton
@Bean({ typed: [Restricted] })
export class Restricted implements Handler {
}
''')
        Class<?> handler = context.classLoader.loadClass("beside.Handler")

        expect:
        context.getBeanDefinitions(handler)*.beanType*.name == ["app.Default"]
        context.getBeansOfType(handler)*.class*.name == ["app.Default"]
        context.containsBean(context.classLoader.loadClass("app.Restricted"))

        cleanup:
        context.close()
    }

    static class IndexingVisitor implements TypeElementVisitor<Object, Object> {

        @Override
        void visitClass(ClassElement element, VisitorContext context) {
            if (element.name == "app.Test") {
                element.annotate(Indexed) { builder ->
                    builder.member("value", new AnnotationClassValue<>("beside.Marker"))
                }
            }
        }

        @Override
        VisitorKind getVisitorKind() {
            return VisitorKind.ISOLATING
        }
    }
}
