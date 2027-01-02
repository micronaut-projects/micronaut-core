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
package io.micronaut.inject.annotation

import io.micronaut.inject.writer.BeanDefinitionWriter
import spock.lang.Specification

class EvaluatedExpressionReferenceCounterSpec extends Specification {

    void "every compilation numbers the expression classes of a class from 0"() {
        given:
        def first = new Object()
        def second = new Object()

        expect:
        (1..3).collect { EvaluatedExpressionReferenceCounter.nextIndex(first, 'test.Foo') } == [0, 1, 2]
        EvaluatedExpressionReferenceCounter.nextIndex(first, 'test.Bar') == 0
        EvaluatedExpressionReferenceCounter.nextIndex(second, 'test.Foo') == 0
    }

    void "a compilation continues its numbers after a nested one finishes on the same thread"() {
        given:
        def outer = new Object()
        def inner = new Object()

        expect:
        EvaluatedExpressionReferenceCounter.nextIndex(outer, 'test.Foo') == 0

        when:
        EvaluatedExpressionReferenceCounter.nextIndex(inner, 'test.Foo')
        BeanDefinitionWriter.finish()

        then:
        EvaluatedExpressionReferenceCounter.nextIndex(outer, 'test.Foo') == 1
    }
}
