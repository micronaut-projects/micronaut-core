/*
 * Copyright 2017-2019 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.visitors

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.ElementQuery

class NestedGenericMemberSpec extends AbstractTypeElementSpec {

    // https://github.com/micronaut-projects/micronaut-core/issues/14814
    void "javac resolves member types of a parameterized nested class"() {
        given:
        ClassElement container = buildClassElement('''
package example;

class Container {
    public Holder<String> holder() {
        return new Holder<>();
    }

    static class Holder<V> {
        public V getValue() {
            return null;
        }

        public V replace(V replacement) {
            return replacement;
        }
    }
}
''')
        ClassElement holder = container.getEnclosedElement(ElementQuery.ALL_METHODS.named { it == 'holder' })
                .get().genericReturnType
        def valueProperty = holder.beanProperties.find { it.name == 'value' }
        def replaceMethod = holder.getEnclosedElement(ElementQuery.ALL_METHODS.named { it == 'replace' }).get()

        expect:
        holder.typeArguments['V'].name == String.name
        valueProperty.genericType.name == String.name
        replaceMethod.genericReturnType.name == String.name
        replaceMethod.parameters[0].genericType.name == String.name
    }
}
