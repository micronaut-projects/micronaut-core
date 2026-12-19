package io.micronaut.inject.lifecycle.noreactivestreams

import io.micronaut.context.ApplicationContext
import io.micronaut.core.convert.ConversionService
import jakarta.annotation.PostConstruct
import jakarta.inject.Singleton
import org.jspecify.annotations.Nullable
import org.slf4j.LoggerFactory
import spock.lang.Specification

import java.lang.reflect.InvocationTargetException

/**
 * Reactive Streams is optional at runtime: a bean whose @PostConstruct methods return a CompletionStage is created,
 * and waited for, without it. The test classpath has it, so the scenario runs in an isolated class loader that holds
 * only micronaut-inject, micronaut-core, their runtime dependencies and the test classes.
 */
class NoReactiveStreamsSpec extends Specification {

    void 'without Reactive Streams a lookup still waits for @PostConstruct methods that return a CompletionStage'() {
        given:
        URLClassLoader loader = isolatedClassLoader()
        ClassLoader contextClassLoader = Thread.currentThread().contextClassLoader
        Thread.currentThread().contextClassLoader = loader

        when:
        List<String> report = invokeStatic(loader, NoReactiveStreamsScenario.name, 'run') as List<String>

        then:
        report == [
            'reactive streams absent',
            'first started', 'first completed',
            'second started', 'second completed'
        ]

        cleanup:
        Thread.currentThread().contextClassLoader = contextClassLoader
        loader.close()
    }

    private static URLClassLoader isolatedClassLoader() {
        List<URL> locations = [
            location(NoReactiveStreamsScenario),
            location(ApplicationContext),
            location(ConversionService),
            location(Singleton),
            location(PostConstruct),
            location(Nullable),
            location(LoggerFactory)
        ]
        return new URLClassLoader(locations as URL[], ClassLoader.platformClassLoader)
    }

    private static URL location(Class<?> type) {
        return type.protectionDomain.codeSource.location
    }

    private static Object invokeStatic(ClassLoader loader, String className, String method) {
        try {
            return loader.loadClass(className).getMethod(method).invoke(null)
        } catch (InvocationTargetException e) {
            throw e.cause
        }
    }
}
