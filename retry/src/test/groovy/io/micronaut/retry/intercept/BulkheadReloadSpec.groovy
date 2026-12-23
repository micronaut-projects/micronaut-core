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

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.context.watch.BeanExecutableMethod
import io.micronaut.context.watch.ExecutableMethodChange
import io.micronaut.core.convert.ConversionService
import io.micronaut.inject.BeanDefinition
import io.micronaut.retry.annotation.Bulkhead

/**
 * The named bulkheads when a reload in development brings another generation of a class.
 */
class BulkheadReloadSpec extends AbstractTypeElementSpec {

    NamedBulkheads named = new NamedBulkheads(ConversionService.SHARED, null)

    void "a method that its calls told of gives way to the edited one"() {
        given: "a method the watch did not tell of"
        BeanExecutableMethod<Bulkhead> old = generation(1)
        BeanExecutableMethod<Bulkhead> edited = generation(2)
        join(old)

        when:
        named.onChange(new ExecutableMethodChange<Bulkhead>([edited], [], [edited], false))

        then:
        join(edited).maxConcurrent() == 2
        named.@declared.size() == 1
    }

    void "a call of a bean from before a reload does not declare what was"() {
        given:
        BeanExecutableMethod<Bulkhead> first = generation(1)
        BeanExecutableMethod<Bulkhead> second = generation(2)
        BeanExecutableMethod<Bulkhead> third = generation(3)
        named.onChange(new ExecutableMethodChange<Bulkhead>([first], [], [first], true))
        named.onChange(new ExecutableMethodChange<Bulkhead>([second], [first], [second], false))

        when:
        join(first)

        then:
        thrown(IllegalStateException)

        when:
        named.onChange(new ExecutableMethodChange<Bulkhead>([third], [second], [third], false))

        then:
        join(third).maxConcurrent() == 3
        named.@declared.size() == 1
    }

    private BulkheadPermits join(BeanExecutableMethod<Bulkhead> method) {
        named.join(method.method(), BulkheadPlan.of(method.method(), ConversionService.SHARED))
    }

    private BeanExecutableMethod<Bulkhead> generation(int number) {
        BeanDefinition<?> definition = buildBeanDefinition('test.Edited', """
package test;

import io.micronaut.retry.annotation.Bulkhead;
import jakarta.inject.Singleton;

@Singleton
class Edited {
    @Bulkhead(name = "edited", maxConcurrent = "$number")
    String call(Argument argument) {
        return "called";
    }
}

class Argument {
}
""")
        new BeanExecutableMethod<>(definition, definition.executableMethods.find { it.methodName == "call" })
    }
}
