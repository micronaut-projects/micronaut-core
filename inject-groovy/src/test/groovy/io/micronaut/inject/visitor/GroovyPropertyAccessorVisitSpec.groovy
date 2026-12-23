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
import io.micronaut.core.annotation.AnnotationMetadata
import io.micronaut.core.annotation.AnnotationValue
import io.micronaut.core.beans.BeanIntrospection
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.MethodElement
import io.micronaut.inject.ast.ParameterElement
import io.micronaut.inject.ast.PropertyElement
import io.micronaut.inject.ast.PropertyElementQuery
import jakarta.inject.Scope
import jakarta.inject.Singleton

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

    void "the synthetic accessors of a Groovy property are equal across queries and keep their own mutations"() {
        given: 'checks run on the class while it is visited, before Groovy generates the accessors'
        AccessorMarkingVisitor.CHECKS['accessorequality.Doc'] = { ClassElement doc ->
            PropertyElement version = doc.beanProperties.find { it.name == 'version' }
            PropertyElement versionAgain = doc.getBeanProperties(PropertyElementQuery.of(doc)).find { it.name == 'version' }
            PropertyElement nativeVersion = doc.syntheticBeanProperties.find { it.name == 'version' }
            PropertyElement id = doc.beanProperties.find { it.name == 'id' }
            MethodElement getter = version.readMethod.get()
            MethodElement setter = version.writeMethod.get()

            // the accessors of one property are equal however the property was queried
            assert !version.is(versionAgain)
            assert getter == versionAgain.readMethod.get()
            assert getter.hashCode() == versionAgain.readMethod.get().hashCode()
            assert getter == nativeVersion.readMethod.get()
            assert setter == versionAgain.writeMethod.get()
            assert setter == nativeVersion.writeMethod.get()
            assert getter.equals(getter)

            // they differ from the other accessor and from the accessors of another property
            assert getter != setter
            assert getter != id.readMethod.get()
            assert setter != id.writeMethod.get()
            assert !getter.equals('getVersion')

            // they describe the generated method
            assert getter.synthetic
            assert getter.public
            assert !getter.protected
            assert !getter.packagePrivate
            assert !getter.static
            assert !getter.final
            assert getter.name == 'getVersion'
            assert getter.returnType.name == Integer.name
            assert getter.genericReturnType.name == Integer.name
            assert getter.owningType.name == 'accessorequality.Doc'
            assert getter.declaringType.name == 'accessorequality.Doc'
            assert setter.parameters.length == 1
            assert setter.parameters[0].type.name == Integer.name
            assert getter.toString() == 'accessorequality.Doc.getVersion(..)'

            // the mutations return the accessor and reach its property
            assert getter.annotate('accessorequality.Marked').is(getter)
            assert getter.annotate('accessorequality.Valued') { it.value('v') }.is(getter)
            assert getter.annotate(AnnotationValue.builder('accessorequality.Built').build()).is(getter)
            assert getter.annotate(Singleton).is(getter)
            assert getter.hasAnnotation('accessorequality.Marked')
            assert getter.stringValue('accessorequality.Valued').get() == 'v'
            assert getter.hasAnnotation('accessorequality.Built')
            assert getter.hasStereotype(Scope)
            assert version.hasAnnotation('accessorequality.Marked')

            assert getter.removeAnnotation('accessorequality.Marked').is(getter)
            assert getter.removeAnnotationIf { it.annotationName == 'accessorequality.Valued' }.is(getter)
            assert getter.removeStereotype(Scope.name).is(getter)
            assert !getter.hasAnnotation('accessorequality.Marked')
            assert !getter.hasAnnotation('accessorequality.Valued')
            assert !getter.hasStereotype(Scope)
            assert !version.hasStereotype(Scope)
            // removing a stereotype keeps the annotation
            assert getter.hasAnnotation(Singleton)
            assert getter.hasAnnotation('accessorequality.Built')

            // a copy is still the accessor
            MethodElement withMetadata = getter.withAnnotationMetadata(AnnotationMetadata.EMPTY_METADATA)
            MethodElement withParameters = setter.withParameters(ParameterElement.of(Integer, 'revision'))
            assert withMetadata == getter
            assert withMetadata.annotationMetadata.isEmpty()
            assert withParameters == setter
            assert withParameters.parameters*.name == ['revision']
            assert setter.parameters*.name == ['version']

            // it has no method node
            try {
                getter.nativeType
                assert false: 'a synthetic accessor has no native type'
            } catch (UnsupportedOperationException ignored) {
            }
        }

        when:
        buildClassLoader('''
package accessorequality

class Doc {
    String id
    Integer version
}
''')

        then:
        AccessorMarkingVisitor.CHECKED == ['accessorequality.Doc']
        AccessorMarkingVisitor.FAILURE == null
    }

    /**
     * Like Micronaut Serialization, marks a method annotated with {@code Renamed} executable unless it is an
     * accessor of a bean property of the visited class.
     */
    static class AccessorMarkingVisitor implements TypeElementVisitor<Object, Object> {

        static final List<String> VISITED = Collections.synchronizedList([])
        static final List<String> MARKED = Collections.synchronizedList([])
        static final Map<String, Closure<?>> CHECKS = [:]
        static final List<String> CHECKED = Collections.synchronizedList([])
        static Throwable FAILURE
        private final Set<MethodElement> accessors = new HashSet<>()

        static void reset() {
            VISITED.clear()
            MARKED.clear()
            CHECKS.clear()
            CHECKED.clear()
            FAILURE = null
        }

        @Override
        void visitClass(ClassElement element, VisitorContext context) {
            accessors.clear()
            Closure<?> check = CHECKS.remove(element.name)
            if (check != null) {
                try {
                    check.call(element)
                } catch (Throwable e) {
                    FAILURE = e
                }
                CHECKED << element.name
            }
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
