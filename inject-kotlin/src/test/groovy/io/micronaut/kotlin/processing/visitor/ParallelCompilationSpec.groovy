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
package io.micronaut.kotlin.processing.visitor

import io.micronaut.annotation.processing.test.KotlinCompiler
import io.micronaut.inject.BeanDefinition
import io.micronaut.inject.ast.ClassElement
import spock.lang.Specification

import java.util.concurrent.CompletableFuture

/**
 * KSP shares the class loader of the processors between the modules of a build, which can be compiled in parallel.
 */
class ParallelCompilationSpec extends Specification {

    void "a compilation that finishes keeps the annotations of a compilation on another thread"() {
        when:
        def compilation = KotlinCompiler.compile('test.First', '''
package test

@jakarta.inject.Singleton
class First
''', { ClassElement element ->
            element.annotate('test.Added')
            // a whole compilation, from its first round to its end, while this one is in a round
            compileOnAnotherThread()
        })
        def output = compilation.first.second.outputDirectory
        def classes = compilation.first.first.classpaths.collect { it.toURI().toURL() } + output.toURI().toURL()
        def classLoader = new URLClassLoader(classes as URL[], getClass().classLoader)
        def definition = (BeanDefinition<?>) classLoader.loadClass('test.$First$Definition').getDeclaredConstructor().newInstance()

        then:
        definition.hasAnnotation('test.Added')

        cleanup:
        classLoader?.close()
    }

    private static void compileOnAnotherThread() {
        def result = new CompletableFuture<Void>()
        Thread.start {
            try {
                KotlinCompiler.compile('other.Second', '''
package other

@jakarta.inject.Singleton
class Second
''', { })
                result.complete(null)
            } catch (Throwable e) {
                result.completeExceptionally(e)
            }
        }
        result.get()
    }
}
