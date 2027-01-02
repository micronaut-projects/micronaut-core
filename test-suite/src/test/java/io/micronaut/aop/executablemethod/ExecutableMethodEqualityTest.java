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
package io.micronaut.aop.executablemethod;

import io.micronaut.aop.Around;
import io.micronaut.aop.InterceptorBean;
import io.micronaut.aop.MethodInterceptor;
import io.micronaut.aop.MethodInvocationContext;
import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Prototype;
import io.micronaut.context.annotation.Requires;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.ExecutableMethod;
import io.micronaut.inject.ProxyBeanDefinition;
import io.micronaut.inject.qualifiers.Qualifiers;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;

/**
 * The executable methods of different beans are not equal, even when the beans inherit the same method: each carries
 * the annotation metadata of its own bean, so a value cached by method must not be shared between them.
 */
class ExecutableMethodEqualityTest {

    private ApplicationContext context;

    @BeforeEach
    void start() {
        context = ApplicationContext.run(Map.of("spec.name", "ExecutableMethodEqualityTest"));
    }

    @AfterEach
    void stop() {
        context.close();
    }

    @Test
    void beansInheritingAMethodHaveTheirOwnMethod() {
        ExecutableMethod<?, ?> first = context.getBeanDefinition(First.class).getRequiredMethod("hello");
        ExecutableMethod<?, ?> second = context.getBeanDefinition(Second.class).getRequiredMethod("hello");

        assertEquals("first", first.stringValue(Tagged.class).orElseThrow());
        assertEquals("second", second.stringValue(Tagged.class).orElseThrow());
        assertNotEquals(first, second);
    }

    @Test
    void anInterceptorCachingByMethodSeesTheMetadataOfEachBean() {
        assertEquals("first", context.getBean(First.class).hello());
        assertEquals("second", context.getBean(Second.class).hello());
        assertEquals("first", context.getBean(First.class).hello());
    }

    @Test
    void anInterceptorCachingByMethodSeesTheMetadataOfEachProxiedTarget() {
        assertEquals("first target", context.getBean(FirstTarget.class).hello());
        assertEquals("second target", context.getBean(SecondTarget.class).hello());
    }

    @Test
    void anInterceptorCachingByMethodSeesTheMetadataOfEachFactoryMethod() {
        assertEquals("one", context.getBean(Produced.class, Qualifiers.byName("one")).hello());
        assertEquals("two", context.getBean(Produced.class, Qualifiers.byName("two")).hello());
    }

    @Test
    void theInstancesOfABeanShareTheMethod() {
        TaggedInterceptor interceptor = context.getBean(TaggedInterceptor.class);
        PrototypeBean one = context.getBean(PrototypeBean.class);
        PrototypeBean two = context.getBean(PrototypeBean.class);

        assertNotSame(one, two);
        assertEquals("prototype", one.hello());
        assertEquals("prototype", two.hello());
        assertEquals(1, interceptor.tags.size());
    }

    @Test
    void theInterceptedMethodEqualsTheMethodOfTheDefinition() {
        context.getBean(First.class).hello();
        assertIntercepted(context.getBeanDefinition(First.class));
    }

    @Test
    void theInterceptedMethodOfAProxiedTargetEqualsTheMethodOfBothDefinitions() {
        context.getBean(FirstTarget.class).hello();
        BeanDefinition<FirstTarget> proxy = context.getBeanDefinition(FirstTarget.class);
        assertInstanceOf(ProxyBeanDefinition.class, proxy);
        assertIntercepted(proxy);
        assertIntercepted(context.getProxyTargetBeanDefinition(FirstTarget.class, null));
    }

    @Test
    void theMethodsOfTwoContextsAreEqual() {
        try (ApplicationContext other = ApplicationContext.run(Map.of("spec.name", "ExecutableMethodEqualityTest"))) {
            ExecutableMethod<?, ?> method = context.getBeanDefinition(First.class).getRequiredMethod("hello");
            ExecutableMethod<?, ?> same = other.getBeanDefinition(First.class).getRequiredMethod("hello");

            assertNotSame(method, same);
            assertEquals(method, same);
            assertEquals(method.hashCode(), same.hashCode());
        }
    }

    private void assertIntercepted(BeanDefinition<?> definition) {
        ExecutableMethod<?, ?> intercepted = context.getBean(TaggedInterceptor.class).tags.keySet().iterator().next();
        ExecutableMethod<?, ?> method = definition.getRequiredMethod("hello");
        assertEquals(intercepted, method);
        assertEquals(intercepted.hashCode(), method.hashCode());
    }

    @Around
    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.TYPE, ElementType.METHOD})
    @interface Tagged {
        String value();
    }

    abstract static class Base {
        String hello() {
            return "hello";
        }
    }

    @Singleton
    @Tagged("first")
    @Requires(property = "spec.name", value = "ExecutableMethodEqualityTest")
    static class First extends Base {
    }

    @Singleton
    @Tagged("second")
    @Requires(property = "spec.name", value = "ExecutableMethodEqualityTest")
    static class Second extends Base {
    }

    @Singleton
    @Around(proxyTarget = true)
    @Tagged("first target")
    @Requires(property = "spec.name", value = "ExecutableMethodEqualityTest")
    static class FirstTarget extends Base {
    }

    @Singleton
    @Around(proxyTarget = true)
    @Tagged("second target")
    @Requires(property = "spec.name", value = "ExecutableMethodEqualityTest")
    static class SecondTarget extends Base {
    }

    @Prototype
    @Tagged("prototype")
    @Requires(property = "spec.name", value = "ExecutableMethodEqualityTest")
    static class PrototypeBean extends Base {
    }

    static class Produced {
        public String hello() {
            return "hello";
        }
    }

    @Factory
    @Requires(property = "spec.name", value = "ExecutableMethodEqualityTest")
    static class ProducedFactory {

        @Singleton
        @Named("one")
        @Tagged("one")
        Produced one() {
            return new Produced();
        }

        @Singleton
        @Named("two")
        @Tagged("two")
        Produced two() {
            return new Produced();
        }
    }

    /**
     * Keeps a value by method, as the transactional interceptor of Micronaut Data does.
     */
    @Singleton
    @InterceptorBean(Tagged.class)
    @Requires(property = "spec.name", value = "ExecutableMethodEqualityTest")
    static class TaggedInterceptor implements MethodInterceptor<Object, Object> {

        final Map<ExecutableMethod<?, ?>, String> tags = new ConcurrentHashMap<>();

        @Override
        public Object intercept(MethodInvocationContext<Object, Object> context) {
            context.proceed();
            return tags.computeIfAbsent(context.getExecutableMethod(), method -> method.stringValue(Tagged.class).orElseThrow());
        }
    }
}
