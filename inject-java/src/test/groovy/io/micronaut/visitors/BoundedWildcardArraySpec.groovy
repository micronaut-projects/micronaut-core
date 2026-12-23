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

class BoundedWildcardArraySpec extends AbstractTypeElementSpec {

    // https://github.com/micronaut-projects/micronaut-core/issues/14815
    void "resolve a generic array property through an upper-bounded wildcard"() {
        expect:
        buildClassElement('''
package wildcardarray;

interface Catalog {
    Batch<? extends Number> latestBatch();
}

record Batch<E>(E[] entries) {
}
''') { ClassElement catalog ->
            def method = catalog.getEnclosedElements(ElementQuery.ALL_METHODS.named { it == 'latestBatch' }).first()
            def property = method.genericReturnType.beanProperties.find { it.name == 'entries' }
            assert property != null
            assert property.genericType.name == 'java.lang.Number'
            assert property.genericType.arrayDimensions == 1
            true
        }
    }
}
