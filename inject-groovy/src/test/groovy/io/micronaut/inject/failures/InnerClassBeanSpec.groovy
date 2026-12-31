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
package io.micronaut.inject.failures

import io.micronaut.ast.transform.test.AbstractBeanDefinitionSpec
import org.codehaus.groovy.control.MultipleCompilationErrorsException

class InnerClassBeanSpec extends AbstractBeanDefinitionSpec {

    void "an inner class cannot be #description"() {
        when:
        buildBeanDefinition('test.Outer$Inner', """
package test

class Outer {
    $code
}
""")

        then:
        MultipleCompilationErrorsException e = thrown()
        e.message.contains('Class [test.Outer$Inner] cannot be a bean because it is a non-static inner class')

        where:
        description                | code
        'a singleton'              | '@jakarta.inject.Singleton class Inner {}'
        'a factory'                | '@io.micronaut.context.annotation.Factory class Inner {}'
        'configuration properties' | '@io.micronaut.context.annotation.ConfigurationProperties("inner") class Inner { String name }'
    }

    void "#description compiles without becoming a bean"() {
        expect:
        buildBeanDefinition('test.Outer$Inner', """
package test

class Outer {
    $code
}
""") == null

        where:
        description                                  | code
        'an inner class with only injected members'  | 'class Inner { @jakarta.inject.Inject Runnable runnable }'
        'a vetoed inner class'                       | '@io.micronaut.core.annotation.Vetoed @jakarta.inject.Singleton class Inner {}'
    }

    void "a static nested class is a bean and an anonymous subclass of it compiles"() {
        expect:
        buildBeanDefinition('test.Outer$Inner', '''
package test

class Outer {
    @io.micronaut.context.annotation.Factory
    static class Inner {
    }

    Object anonymous() {
        return new Inner() {}
    }
}
''') != null
    }
}
