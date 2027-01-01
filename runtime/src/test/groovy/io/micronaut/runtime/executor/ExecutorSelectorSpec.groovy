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
package io.micronaut.runtime.executor

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Executable
import io.micronaut.core.annotation.Blocking
import io.micronaut.core.annotation.NonBlocking
import io.micronaut.inject.ExecutableMethod
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import io.micronaut.scheduling.executor.ExecutorSelector
import io.micronaut.scheduling.executor.ThreadSelection
import jakarta.inject.Singleton
import reactor.core.publisher.Mono
import spock.lang.Specification
import spock.lang.Unroll

import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.ExecutorService

/**
 * @author Graeme Rocher
 * @since 1.0
 */
class ExecutorSelectorSpec extends Specification {

    @Unroll
    void "test executor selector for method #methodName"() {
        given:
        ApplicationContext applicationContext = ApplicationContext.run("test")
        ExecutorSelector selector = applicationContext.getBean(ExecutorSelector)
        Optional<ExecutableMethod> method = applicationContext.findExecutableMethod(MyService, methodName)

        Optional<ExecutorService> executorService = selector.select(method.get(), ThreadSelection.AUTO)

        expect:
        executorService.isPresent() == present

        cleanup:
        applicationContext.stop()

        where:
        methodName                   | present
        "someMethod"                 | true
        "someBlockingReactiveMethod" | true
        "someNonBlockingMethod"      | false
        "someReactiveMethod"         | false
        "someFutureMethod"           | false
        "someStageMethod"            | false
    }

    @Unroll
    void "test manual executor selection for method #methodName"() {
        given:
        ApplicationContext applicationContext = ApplicationContext.run("test")
        ExecutorSelector selector = applicationContext.getBean(ExecutorSelector)
        ExecutableMethod method = applicationContext.findExecutableMethod(type, methodName).get()

        expect:
        selector.select(method, ThreadSelection.MANUAL) == Optional.ofNullable(executor).flatMap(selector::select)
        selector.select(null, ThreadSelection.MANUAL).empty

        cleanup:
        applicationContext.stop()

        where:
        type              | methodName                   | executor
        MyService         | "someMethod"                 | null
        MyService         | "someBlockingReactiveMethod" | TaskExecutors.BLOCKING
        MyService         | "someNonBlockingMethod"      | null
        MyService         | "someReactiveMethod"         | null
        MyBlockingService | "inherited"                  | TaskExecutors.BLOCKING
        MyBlockingService | "nonBlocking"                | null
        MyBlockingService | "executeOn"                  | TaskExecutors.IO
    }

}

@Singleton
@Executable
class MyService {

    void someMethod() {

    }

    @NonBlocking
    void someNonBlockingMethod() {

    }

    Mono someReactiveMethod() {}

    @Blocking
    Mono someBlockingReactiveMethod() {}

    CompletableFuture someFutureMethod() {}

    CompletionStage someStageMethod() {}
}

@Singleton
@Executable
@Blocking
class MyBlockingService {

    void inherited() {}

    @NonBlocking
    void nonBlocking() {}

    @ExecuteOn(TaskExecutors.IO)
    void executeOn() {}
}
