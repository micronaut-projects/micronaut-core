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
package io.micronaut.retry.intercept

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.micronaut.context.ApplicationContext
import io.micronaut.retry.annotation.Fallback
import io.micronaut.retry.annotation.Recoverable
import jakarta.inject.Singleton
import org.reactivestreams.Publisher
import org.slf4j.LoggerFactory
import reactor.core.publisher.Mono
import spock.lang.AutoCleanup
import spock.lang.Issue
import spock.lang.Shared
import spock.lang.Specification

import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.ExecutionException

@Issue("https://github.com/micronaut-projects/micronaut-core/issues/11255")
class FallbackIncludesExcludesSpec extends Specification {

    @Shared
    @AutoCleanup
    ApplicationContext context = ApplicationContext.run()

    @Shared
    FilteredApi service = context.getBean(FilteredService)

    void "a synchronous method falls back for #method with #exception.class.simpleName"() {
        expect:
        service."$method"(exception) == "fallback"

        where:
        method            | exception
        "classFilter"     | new IllegalStateException()
        "includes"        | new IllegalArgumentException()
        "includes"        | new NumberFormatException()
        "excludes"        | new IllegalArgumentException()
    }

    void "a synchronous method throws the original exception for #method with #exception.class.simpleName"() {
        when:
        service."$method"(exception)

        then:
        RuntimeException e = thrown()
        e.is(exception)

        where:
        method            | exception
        "classFilter"     | new UnsupportedOperationException()
        "includes"        | new IllegalStateException()
        "includes"        | new UnsupportedOperationException()
        "excludes"        | new IllegalStateException()
    }

    void "an exception that the fallback does not handle is logged at error"() {
        given:
        Logger logger = (Logger) LoggerFactory.getLogger(RecoveryInterceptor)
        ListAppender<ILoggingEvent> appender = new ListAppender<>()
        appender.start()
        logger.addAppender(appender)

        when:
        service.excludes(new IllegalStateException("excluded"))

        then:
        thrown(IllegalStateException)
        appender.list.count { it.level == Level.ERROR && it.formattedMessage.contains("executed with error: excluded") } == 1

        cleanup:
        logger.detachAppender(appender)
        appender.stop()
    }

    void "a future is checked by the cause of its CompletionException"() {
        expect:
        service.futureIncludes(new IllegalArgumentException()).get() == "fallback"
        service.futureExcludes(new IllegalArgumentException()).get() == "fallback"

        when:
        service.futureIncludes(new IllegalStateException("not included")).get()

        then:
        ExecutionException notIncluded = thrown()
        notIncluded.cause.message == "not included"

        when:
        service.futureExcludes(new IllegalStateException("excluded")).get()

        then:
        ExecutionException excluded = thrown()
        excluded.cause.message == "excluded"
    }

    void "a publisher is checked by its error"() {
        expect:
        Mono.from(service.publisherExcludes(new IllegalArgumentException())).block() == "fallback"

        when:
        Mono.from(service.publisherExcludes(new IllegalStateException("excluded"))).block()

        then:
        IllegalStateException e = thrown()
        e.message == "excluded"
    }

    static interface FilteredApi {

        String classFilter(RuntimeException exception)

        String includes(RuntimeException exception)

        String excludes(RuntimeException exception)

        CompletableFuture<String> futureIncludes(RuntimeException exception)

        CompletableFuture<String> futureExcludes(RuntimeException exception)

        Publisher<String> publisherExcludes(RuntimeException exception)
    }

    @Singleton
    @Recoverable(api = FilteredApi)
    static class FilteredService implements FilteredApi {

        @Override
        String classFilter(RuntimeException exception) {
            throw exception
        }

        @Override
        String includes(RuntimeException exception) {
            throw exception
        }

        @Override
        String excludes(RuntimeException exception) {
            throw exception
        }

        @Override
        CompletableFuture<String> futureIncludes(RuntimeException exception) {
            return failedStage(exception)
        }

        @Override
        CompletableFuture<String> futureExcludes(RuntimeException exception) {
            return failedStage(exception)
        }

        @Override
        Publisher<String> publisherExcludes(RuntimeException exception) {
            return Mono.error(exception)
        }

        // A dependent stage reports the exception to its callbacks in a CompletionException
        private static CompletableFuture<String> failedStage(RuntimeException exception) {
            CompletableFuture<String> stage = CompletableFuture.failedFuture(exception).thenApply { it.toString() }
            assert stage.handle { value, e -> e }.join() instanceof CompletionException
            return stage
        }
    }

    @Singleton
    @Fallback(excludes = UnsupportedOperationException)
    static class FilteredFallback implements FilteredApi {

        @Override
        String classFilter(RuntimeException exception) {
            return "fallback"
        }

        // Keeps the excludes of the class
        @Override
        @Fallback(includes = [IllegalArgumentException, UnsupportedOperationException])
        String includes(RuntimeException exception) {
            return "fallback"
        }

        @Override
        @Fallback(excludes = IllegalStateException)
        String excludes(RuntimeException exception) {
            return "fallback"
        }

        @Override
        @Fallback(includes = IllegalArgumentException)
        CompletableFuture<String> futureIncludes(RuntimeException exception) {
            return CompletableFuture.completedFuture("fallback")
        }

        @Override
        @Fallback(excludes = IllegalStateException)
        CompletableFuture<String> futureExcludes(RuntimeException exception) {
            return CompletableFuture.completedFuture("fallback")
        }

        @Override
        @Fallback(excludes = IllegalStateException)
        Publisher<String> publisherExcludes(RuntimeException exception) {
            return Mono.just("fallback")
        }
    }
}
