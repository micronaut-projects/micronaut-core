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

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.retry.annotation.CircuitBreaker
import io.micronaut.retry.annotation.Retryable
import jakarta.inject.Singleton
import spock.lang.Issue
import spock.lang.Specification
import spock.lang.Unroll

@Issue("https://github.com/micronaut-projects/micronaut-core/issues/3837")
class UnresolvedIncludesSpec extends Specification {

    @Unroll
    void "#method is called #calls time(s) when OptionalException is not on the classpath"() {
        given:
        ApplicationContext context = ApplicationContext.builder(new HidingClassLoader(getClass().classLoader))
            .properties([
                'spec.name'                            : 'UnresolvedIncludesSpec',
                'micronaut.retry.policies.two.attempts': 2,
                'micronaut.retry.policies.two.delay'   : '1ms'
            ])
            .start()
        def service = context.getBean(context.classLoader.loadClass(RetryService.name))

        when:
        service."$method"()

        then:
        thrown(IllegalStateException)
        service.calls == calls

        cleanup:
        context.close()

        where:
        method                   | calls
        'missingInclude'         | 1
        'missingValue'           | 1
        'missingIncludeNamed'    | 1
        'missingIncludeCircuit'  | 1
        'partlyMissingNoMatch'   | 1
        'partlyMissingMatch'     | 3
        'missingExclude'         | 3
        'noIncludes'             | 3
    }

    static class OptionalException extends RuntimeException {
    }

    @Singleton
    @Requires(property = 'spec.name', value = 'UnresolvedIncludesSpec')
    static class RetryService {
        int calls = 0

        @Retryable(attempts = '2', delay = '1ms', includes = OptionalException)
        void missingInclude() {
            fail()
        }

        @Retryable(attempts = '2', delay = '1ms', value = OptionalException)
        void missingValue() {
            fail()
        }

        @Retryable(name = 'two', includes = OptionalException)
        void missingIncludeNamed() {
            fail()
        }

        @CircuitBreaker(attempts = '2', delay = '1ms', includes = OptionalException)
        void missingIncludeCircuit() {
            fail()
        }

        @Retryable(attempts = '2', delay = '1ms', includes = [OptionalException, IOException])
        void partlyMissingNoMatch() {
            fail()
        }

        @Retryable(attempts = '2', delay = '1ms', includes = [OptionalException, IllegalStateException])
        void partlyMissingMatch() {
            fail()
        }

        @Retryable(attempts = '2', delay = '1ms', excludes = OptionalException)
        void missingExclude() {
            fail()
        }

        @Retryable(attempts = '2', delay = '1ms')
        void noIncludes() {
            fail()
        }

        private void fail() {
            calls++
            throw new IllegalStateException("call $calls")
        }
    }

    /**
     * Defines the service and its generated classes itself, so that their references to OptionalException do not resolve.
     */
    static class HidingClassLoader extends ClassLoader {

        HidingClassLoader(ClassLoader parent) {
            super(parent)
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (name == OptionalException.name) {
                throw new ClassNotFoundException(name)
            }
            if (!name.contains('UnresolvedIncludesSpec$RetryService')) {
                return super.loadClass(name, resolve)
            }
            synchronized (getClassLoadingLock(name)) {
                Class<?> type = findLoadedClass(name)
                if (type == null) {
                    InputStream stream = parent.getResourceAsStream(name.replace('.', '/') + '.class')
                    if (stream == null) {
                        throw new ClassNotFoundException(name)
                    }
                    byte[] bytes = stream.withCloseable { it.readAllBytes() }
                    type = defineClass(name, bytes, 0, bytes.length)
                }
                return type
            }
        }
    }
}
