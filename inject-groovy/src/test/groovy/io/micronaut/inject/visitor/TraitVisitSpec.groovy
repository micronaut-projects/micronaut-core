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
package io.micronaut.inject.visitor

import io.micronaut.aop.introduction.StubIntroducer
import io.micronaut.ast.groovy.TypeElementVisitorStart
import io.micronaut.ast.transform.test.AbstractBeanDefinitionSpec
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Executable
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.MethodElement
import spock.lang.Issue
import spock.util.environment.RestoreSystemProperties

@Issue('https://github.com/micronaut-projects/micronaut-core/issues/6197')
class TraitVisitSpec extends AbstractBeanDefinitionSpec {

    void setup() {
        RecordingVisitor.CLASSES.clear()
        RecordingVisitor.METHODS.clear()
        RecordingVisitor.EXECUTABLE.clear()
    }

    @RestoreSystemProperties
    void "a trait and the methods it adds to a class are visited, its generated helpers are not"() {
        given:
        System.setProperty(TypeElementVisitorStart.ELEMENT_VISITORS_PROPERTY, RecordingVisitor.name)

        when:
        buildClassLoader('''
package traitvisit

import io.micronaut.context.annotation.Executable

trait Greeter {
    static int count
    String greeting = "hi"

    abstract String name()

    @Executable
    String greet(String who) { "$greeting $who" }
}

class Impl implements Greeter {
    String name() { "impl" }
}

abstract class AbstractImpl implements Greeter {
}
''')

        then: 'neither Greeter$Trait$Helper nor the field helpers are visited'
        RecordingVisitor.CLASSES.sort() == ['traitvisit.AbstractImpl', 'traitvisit.Greeter', 'traitvisit.Impl']

        and: 'the trait shows its own methods'
        RecordingVisitor.METHODS['traitvisit.Greeter'].containsAll(['name', 'greet'])

        and: 'a class shows the methods of the trait it implements, with their annotations'
        RecordingVisitor.METHODS['traitvisit.Impl'].count('greet') == 1
        RecordingVisitor.METHODS['traitvisit.Impl'].containsAll(['name', 'greet'])
        RecordingVisitor.METHODS['traitvisit.AbstractImpl'].containsAll(['name', 'greet'])
        RecordingVisitor.EXECUTABLE.containsAll(['traitvisit.Greeter', 'traitvisit.Impl', 'traitvisit.AbstractImpl'])
    }

    void "the generated helper of a trait annotated with a scope is not a bean"() {
        given:
        ApplicationContext context = buildContext('''
package traitscope

import jakarta.inject.Singleton

@Singleton
trait Greeter {
    String greet(String who) { "hi $who" }
}

@Singleton
class Impl implements Greeter {
}
''')

        expect:
        beanNames(context, 'traitscope') == ['traitscope.Impl']
        getBean(context, 'traitscope.Greeter').greet('Fred') == 'hi Fred'

        cleanup:
        context.close()
    }

    void "introduction advice on a trait makes a single bean"() {
        given:
        ApplicationContext context = buildContext('''
package traitintro

import io.micronaut.aop.introduction.Stub

@Stub
trait Repo {
    abstract String find(String id)

    String describe(String id) { "described $id" }
}
''')

        expect:
        beanNames(context, 'traitintro') == ['traitintro.Repo$Intercepted']

        cleanup:
        context.close()
    }

    void "introduction advice on an abstract class keeps the methods implemented by its trait"() {
        given:
        ApplicationContext context = buildContext('''
package traitabstract

import io.micronaut.aop.introduction.Stub

trait Finder {
    abstract String find(String id)

    String describe(String id) { "described ${find(id)}" }
}

@Stub
abstract class Repo implements Finder {
}
''')
        context.registerSingleton(new StubIntroducer())

        when:
        def repo = getBean(context, 'traitabstract.Repo')

        then: 'the abstract method is introduced and the implemented one runs'
        repo.find('1') == '1'
        repo.describe('1') == 'described 1'

        cleanup:
        context.close()
    }

    private static List<String> beanNames(ApplicationContext context, String packageName) {
        context.allBeanDefinitions*.beanType*.name.findAll { it.startsWith(packageName + '.') }.sort()
    }

    static class RecordingVisitor implements TypeElementVisitor<Object, Object> {

        static final List<String> CLASSES = []
        static final Map<String, List<String>> METHODS = [:].withDefault { [] }
        static final Set<String> EXECUTABLE = []

        @Override
        void visitClass(ClassElement element, VisitorContext context) {
            CLASSES << element.name
        }

        @Override
        void visitMethod(MethodElement element, VisitorContext context) {
            METHODS[element.owningType.name] << element.name
            if (element.name == 'greet' && element.hasAnnotation(Executable)) {
                EXECUTABLE << element.owningType.name
            }
        }
    }
}
