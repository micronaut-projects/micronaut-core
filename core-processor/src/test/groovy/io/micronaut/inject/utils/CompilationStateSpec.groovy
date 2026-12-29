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
package io.micronaut.inject.utils

import io.micronaut.inject.annotation.EvaluatedExpressionReferenceCounter
import io.micronaut.inject.writer.EvaluatedExpressionProcessor
import spock.lang.Specification

import java.util.concurrent.CompletableFuture

class CompilationStateSpec extends Specification {

    void "a compilation on another thread neither sees nor resets the state"() {
        given:
        def state = new CompilationState<List<String>>(ArrayList::new)
        state.get().add("first")

        when:
        def other = onAnotherThread {
            def initial = List.copyOf(state.get())
            state.get().add("second")
            state.reset()
            initial
        }

        then:
        other == []
        state.get() == ["first"]
    }

    void "the next compilation of a thread starts with new state"() {
        given:
        def state = new CompilationState<List<String>>(ArrayList::new)
        state.get().add("first")

        when:
        state.reset()

        then:
        state.get() == []
    }

    void "every compilation numbers the expression classes from the start"() {
        given:
        EvaluatedExpressionProcessor.reset()

        expect:
        (1..3).collect { EvaluatedExpressionReferenceCounter.nextIndex('test.Foo') } == [0, 1, 2]

        and: "a compilation on another thread"
        onAnotherThread { EvaluatedExpressionReferenceCounter.nextIndex('test.Foo') } == 0

        when: "the compilation is over"
        EvaluatedExpressionProcessor.reset()

        then:
        EvaluatedExpressionReferenceCounter.nextIndex('test.Foo') == 0

        cleanup:
        EvaluatedExpressionProcessor.reset()
    }

    private static <T> T onAnotherThread(Closure<T> action) {
        def result = new CompletableFuture<T>()
        Thread.start {
            try {
                result.complete(action())
            } catch (Throwable e) {
                result.completeExceptionally(e)
            }
        }
        result.get()
    }
}
