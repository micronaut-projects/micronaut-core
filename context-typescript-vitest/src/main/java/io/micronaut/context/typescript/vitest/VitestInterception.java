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
package io.micronaut.context.typescript.vitest;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.typescript.JsEventLoop;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.test.condition.TestActiveCondition;
import io.micronaut.test.context.TestContext;
import io.micronaut.test.context.TestMethodInterceptor;
import io.micronaut.test.context.TestMethodInvocationContext;
import jakarta.inject.Singleton;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Function;

/**
 * Wraps each test of a run by the {@link TestMethodInterceptor} beans of the application, as Micronaut Test wraps a
 * test method written for JUnit: the transactions of Micronaut Data that are rolled back after a test are one.
 *
 * <p>An interceptor is called on a thread that may block, and blocks there until the test has ended. The test runs on
 * the event loop of the run, with the propagated context that the interceptor calls it with, which carries the
 * transaction. The hooks {@code beforeEach} and {@code afterEach} of the test are inside.</p>
 *
 * <p>A bean, so that there is none where the application does not have Micronaut Test.</p>
 */
@Singleton
@Internal
@Requires(classes = TestMethodInterceptor.class)
final class VitestInterception {

    private final ApplicationContext context;
    private final List<TestMethodInterceptor<Object>> interceptors;
    private final @Nullable Class<?> testClass;

    /**
     * @param context The application the tests run in
     */
    @SuppressWarnings("unchecked")
    VitestInterception(ApplicationContext context) {
        this.context = context;
        List<TestMethodInterceptor<Object>> found = new ArrayList<>();
        for (TestMethodInterceptor<?> interceptor : context.getBeansOfType(TestMethodInterceptor.class)) {
            found.add((TestMethodInterceptor<Object>) interceptor);
        }
        this.interceptors = List.copyOf(found);
        this.testClass = context.getProperty(TestActiveCondition.ACTIVE_SPEC_CLAZZ, Class.class).orElse(null);
    }

    /**
     * @param loop The event loop the tests run on
     * @return What the driver of Vitest runs a test through, given its name and a function that runs it, or
     *     {@code null} where the application has no interceptor
     */
    @Nullable ProxyExecutable on(JsEventLoop loop) {
        return interceptors.isEmpty() ? null : arguments -> run(loop, arguments[0].asString(), arguments[1]);
    }

    // Gives a promise that is settled once the interceptors have returned. The test starts from no propagated context,
    // and what follows it goes on without one: a test that runs at the same time may have had this one started.
    private Value run(JsEventLoop loop, String name, Value test) {
        CompletableFuture<@Nullable Object> ended = new CompletableFuture<>();
        TestContext testContext = new TestContext(context, testClass, testClass, null, null, name, true);
        Value promise = PropagatedContext.empty().propagate(() -> loop.toPromise(ended));
        // a thread of its own, and not one of the executor of blocking calls, which the test may need itself
        Thread.ofVirtual().name("vitest " + name).start(() -> {
            try {
                intercept(loop, testContext, test, 0);
                ended.complete(null);
            } catch (Throwable e) {
                if (isFailureOfTest(e)) {
                    // Vitest has the failure, and reports it
                    ended.complete(null);
                } else {
                    ended.completeExceptionally(e);
                }
            }
        });
        return promise;
    }

    // Whether what the interceptors threw is what they were told, which they may have wrapped
    private static boolean isFailureOfTest(Throwable thrown) {
        for (Throwable cause = thrown; cause != null; cause = cause.getCause()) {
            if (cause instanceof FailedTest) {
                return true;
            }
        }
        return false;
    }

    private @Nullable Object intercept(JsEventLoop loop, TestContext testContext, Value test, int index) throws Throwable {
        if (index == interceptors.size()) {
            runOn(loop, test);
            return null;
        }
        return interceptors.get(index).interceptTest(new TestMethodInvocationContext<>() {
            @Override
            public TestContext getTestContext() {
                return testContext;
            }

            @Override
            public @Nullable Object proceed() throws Throwable {
                return intercept(loop, testContext, test, index + 1);
            }
        });
    }

    // Runs the test on the loop with the propagated context of the calling thread, and waits for it
    private static void runOn(JsEventLoop loop, Value test) {
        PropagatedContext propagated = PropagatedContext.getOrEmpty();
        // what the driver calls a function with the propagated context of the test through, after it has waited
        ProxyExecutable within = arguments -> propagated.propagate(() -> arguments[0].execute());
        Boolean failed;
        try {
            failed = loop.submit(() -> loop.toCompletableFuture(test.execute(within), Value::asBoolean)).thenCompose(Function.identity()).join();
        } catch (CompletionException e) {
            if (e.getCause() instanceof RuntimeException failure) {
                throw failure;
            }
            throw e;
        }
        if (Boolean.TRUE.equals(failed)) {
            throw new FailedTest();
        }
    }

    /**
     * Tells the interceptors that the test failed, so that what they began for it is not committed.
     */
    private static final class FailedTest extends RuntimeException {
        FailedTest() {
            super("The test failed", null, false, false);
        }
    }
}
