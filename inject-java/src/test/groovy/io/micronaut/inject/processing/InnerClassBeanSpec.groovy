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
package io.micronaut.inject.processing

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec

class InnerClassBeanSpec extends AbstractTypeElementSpec {

    void "an inner class cannot be #description"() {
        when:
        buildClassLoader('test.Outer', """
package test;

class Outer {
    $code
}
""")

        then:
        RuntimeException e = thrown()
        e.message.contains('Class [test.Outer$Inner] cannot be a bean because it is a non-static inner class')

        where:
        description                                          | code
        'a singleton'                                        | '@jakarta.inject.Singleton class Inner {}'
        'an injected singleton'                              | '@jakarta.inject.Singleton class Inner { @jakarta.inject.Inject Inner(Runnable r) {} }'
        'a bean by its injected constructor'                 | 'class Inner { @jakarta.inject.Inject Inner(Runnable r) {} }'
        'an advised bean with a static creator'              | '@io.micronaut.aop.Logged class Inner { public void run() {} @io.micronaut.core.annotation.Creator static Inner create() { return new Outer().new Inner(); } }'
        'a bean with an advised method and a static creator' | '@jakarta.inject.Singleton class Inner { @io.micronaut.aop.Logged public void run() {} @io.micronaut.core.annotation.Creator static Inner create() { return new Outer().new Inner(); } }'
        'a qualified bean'                                   | '@jakarta.inject.Named("inner") class Inner {}'
        'an executable bean'                                 | '@io.micronaut.context.annotation.Executable class Inner { public void run() {} }'
        'a factory'                                          | '@io.micronaut.context.annotation.Factory class Inner { @jakarta.inject.Singleton StringBuilder builder() { return new StringBuilder(); } }'
        'configuration properties'                           | '@io.micronaut.context.annotation.ConfigurationProperties("inner") class Inner { private String name; public String getName() { return name; } public void setName(String name) { this.name = name; } }'
        'an advised bean'                                    | '@io.micronaut.aop.Logged class Inner { public void run() {} }'
        'an introduced bean'                                 | '@io.micronaut.aop.introduction.Stub @jakarta.inject.Singleton abstract class Inner { public abstract String run(); }'
    }

    void "an inner class with only injected members can be injected"() {
        given:
        def context = buildContext('''
package test;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

@Singleton
class Dependency {
}

class Outer {
    class Inner {
        @Inject Dependency dependency;
    }

    Inner inner() {
        return new Inner();
    }
}
''')
        def inner = newInstance(context, 'test.Outer').inner()

        when:
        context.inject(inner)

        then:
        inner.dependency != null

        cleanup:
        context.close()
    }

    void "an inner class with only injected members and an advised method compiles"() {
        when:
        buildClassLoader('test.Outer', '''
package test;

class Outer {
    class Inner {
        @jakarta.inject.Inject Runnable runnable;

        @io.micronaut.aop.Logged
        public void run() {
        }
    }
}
''')

        then:
        noExceptionThrown()
    }

    void "an inner test class annotated with #annotation compiles"() {
        when:
        def definition = buildBeanDefinition('test.Outer$Inner', """
package test;

import io.micronaut.context.annotation.Executable;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Nested;

class Outer {
    $annotation
    class Inner {
        @Inject Runnable runnable;
    }
}
""")

        then:
        definition != null

        where:
        annotation << ['@MicronautTest', '@Nested @MicronautTest', '@Nested @Executable']
    }

    void "a vetoed inner class compiles"() {
        when:
        def definition = buildBeanDefinition('test.Outer$Inner', '''
package test;

class Outer {
    @io.micronaut.core.annotation.Vetoed
    @jakarta.inject.Singleton
    class Inner {
    }
}
''')

        then:
        definition == null
    }

    void "a nested class that does not need an enclosing instance can be a bean: #type"() {
        given:
        def context = buildContext("""
package test;

$type Outer {
    @jakarta.inject.Singleton
    $modifiers Inner$body
}
""")

        expect:
        context.getBean(context.classLoader.loadClass('test.Outer$Inner')) != null

        cleanup:
        context.close()

        where:
        type        | modifiers      | body
        'class'     | 'static class' | ' {}'
        'interface' | 'class'        | ' {}'
        'class'     | 'record'       | '() {}'
        'class'     | 'class'        | ' { @io.micronaut.core.annotation.Creator static Inner create() { return new Outer().new Inner(); } }'
    }

    private static Object newInstance(context, String name) {
        def constructor = context.classLoader.loadClass(name).getDeclaredConstructor()
        constructor.accessible = true
        return constructor.newInstance()
    }
}
