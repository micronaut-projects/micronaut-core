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
package io.micronaut.kotlin.processing.beans

import io.micronaut.annotation.processing.test.AbstractKotlinCompilerSpec

class InnerClassBeanSpec extends AbstractKotlinCompilerSpec {

    void "an inner class cannot be #description"() {
        when:
        buildBeanDefinition('test.Outer$Inner', """
package test

class Outer {
    $code
}
""")

        then:
        RuntimeException e = thrown()
        e.message.contains('Class [test.Outer$Inner] cannot be a bean because it is a non-static inner class')

        where:
        description                | code
        'a singleton'              | '@jakarta.inject.Singleton inner class Inner'
        'an injected singleton'    | '@jakarta.inject.Singleton inner class Inner(val runnable: Runnable)'
        'a factory'                | '@io.micronaut.context.annotation.Factory inner class Inner'
        'configuration properties' | '@io.micronaut.context.annotation.ConfigurationProperties("inner") inner class Inner { var name: String? = null }'
    }

    void "a bean nested in an ignored inner class is reported"() {
        when:
        buildBeanDefinition('test.Outer$Middle$Inner', '''
package test

class Outer {
    inner class Middle {
        @jakarta.inject.Singleton
        inner class Inner
    }
}
''')

        then:
        RuntimeException e = thrown()
        e.message.contains('Class [test.Outer$Middle$Inner] cannot be a bean')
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
        description                                 | code
        'an inner class with only injected members' | 'inner class Inner { @jakarta.inject.Inject lateinit var runnable: Runnable }'
        'a vetoed inner class'                      | '@io.micronaut.core.annotation.Vetoed @jakarta.inject.Singleton inner class Inner'
    }

    void "an inner test class annotated with #annotations compiles"() {
        when:
        buildBeanDefinition('test.Outer$Inner', """
package test

import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import org.junit.jupiter.api.Nested

class Outer {
    $annotations
    inner class Inner {
        @jakarta.inject.Inject lateinit var runnable: Runnable
    }
}
""")

        then:
        noExceptionThrown()

        where:
        annotations << ['@Nested', '@MicronautTest', '@Nested @MicronautTest']
    }

    void "a nested class is a bean"() {
        expect:
        buildBeanDefinition('test.Outer$Inner', '''
package test

class Outer {
    @jakarta.inject.Singleton
    class Inner
}
''') != null
    }
}
