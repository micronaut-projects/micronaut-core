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

import io.micronaut.ast.transform.test.AbstractBeanDefinitionSpec
import io.micronaut.context.annotation.Executable
import io.micronaut.core.beans.BeanIntrospection
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.MethodElement
import io.micronaut.inject.ast.PropertyElement

/**
 * The synthetic accessors of a Groovy property a visitor is handed are the accessors of the class's bean property,
 * so a visitor can tell them from the methods the user declared, as it can in Java.
 */
class GroovyPropertyAccessorVisitSpec extends AbstractBeanDefinitionSpec {

    void setup() {
        AccessorMarkingVisitor.reset()
    }

    void "the visited accessors of a Groovy property equal the accessors of its bean property"() {
        when:
        BeanIntrospection introspection = buildBeanIntrospection('accessorvisit.Doc', '''
package accessorvisit

import io.micronaut.core.annotation.Introspected
import java.lang.annotation.Retention
import java.lang.annotation.RetentionPolicy

@Retention(RetentionPolicy.RUNTIME)
@interface Renamed {
    String value()
}

@Introspected
class Doc {
    String id
    @Renamed("rev") Integer version

    @Renamed("label")
    String describe() { "d" }
}
''')

        then: 'every accessor of a property was visited once'
        AccessorMarkingVisitor.VISITED.sort() == ['describe/0', 'getId/0', 'getVersion/0', 'setId/1', 'setVersion/1']

        and: 'only the method the user declared was taken for a method of its own'
        AccessorMarkingVisitor.MARKED == ['describe/0']
        introspection.beanMethods*.name == ['describe']

        and: 'the property keeps its annotations'
        introspection.getRequiredProperty('version', Integer).stringValue('accessorvisit.Renamed').get() == 'rev'
        !introspection.getRequiredProperty('version', Integer).hasAnnotation(Executable)
    }

    /**
     * Like Micronaut Serialization, marks a method annotated with {@code Renamed} executable unless it is an
     * accessor of a bean property of the visited class.
     */
    static class AccessorMarkingVisitor implements TypeElementVisitor<Object, Object> {

        static final List<String> VISITED = Collections.synchronizedList([])
        static final List<String> MARKED = Collections.synchronizedList([])
        private final Set<MethodElement> accessors = new HashSet<>()

        static void reset() {
            VISITED.clear()
            MARKED.clear()
        }

        @Override
        void visitClass(ClassElement element, VisitorContext context) {
            accessors.clear()
            if (element.name != 'accessorvisit.Doc') {
                return
            }
            for (PropertyElement property : element.getBeanProperties()) {
                property.readMethod.ifPresent(accessors::add)
                property.writeMethod.ifPresent(accessors::add)
            }
        }

        @Override
        void visitMethod(MethodElement element, VisitorContext context) {
            if (element.owningType.name != 'accessorvisit.Doc') {
                return
            }
            String signature = "${element.name}/${element.parameters.length}".toString()
            VISITED << signature
            if (element.methodAnnotationMetadata.hasAnnotation('accessorvisit.Renamed') && !accessors.contains(element)) {
                MARKED << signature
                element.annotate(Executable)
            }
        }

        @Override
        int getOrder() {
            // ahead of the introspections
            return 100
        }

        @Override
        TypeElementQuery query() {
            TypeElementQuery.onlyMethods()
        }
    }
}
