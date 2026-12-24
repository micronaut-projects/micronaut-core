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

import io.micronaut.aop.Around
import io.micronaut.aop.MethodInterceptor
import io.micronaut.aop.MethodInvocationContext
import io.micronaut.context.annotation.Type
import jakarta.inject.Singleton
import org.jspecify.annotations.Nullable

import java.lang.annotation.Retention
import java.lang.annotation.RetentionPolicy
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Advice inside a bulkhead that holds the first call before it proceeds.
 */
@Around
@Type(HeldInterceptor)
@Retention(RetentionPolicy.RUNTIME)
@interface Held {
}

/**
 * Advice that answers with a future and proceeds when it is told to, on the thread that tells it.
 */
@Around
@Type(DeferredInterceptor)
@Retention(RetentionPolicy.RUNTIME)
@interface Deferred {
}

/**
 * Advice inside that of {@link Held} and {@link Deferred}, which counts the calls that reach it.
 */
@Around
@Type(CountedInterceptor)
@Retention(RetentionPolicy.RUNTIME)
@interface Counted {
}

@Singleton
class HeldInterceptor implements MethodInterceptor<Object, Object> {
    final AtomicInteger calls = new AtomicInteger()
    final CountDownLatch entered = new CountDownLatch(1)
    final CountDownLatch release = new CountDownLatch(1)

    @Override
    int getOrder() {
        BulkheadInterceptor.POSITION + 1
    }

    @Nullable
    @Override
    Object intercept(MethodInvocationContext<Object, Object> context) {
        if (calls.incrementAndGet() == 1) {
            entered.countDown()
            release.await(10, TimeUnit.SECONDS)
        }
        context.proceed()
    }
}

@Singleton
class DeferredInterceptor implements MethodInterceptor<Object, Object> {
    final List<Runnable> deferred = new CopyOnWriteArrayList<>()

    @Override
    int getOrder() {
        BulkheadInterceptor.POSITION + 1
    }

    @Nullable
    @Override
    Object intercept(MethodInvocationContext<Object, Object> context) {
        CompletableFuture<Object> answer = new CompletableFuture<>()
        deferred.add({
            ((CompletionStage<Object>) context.proceed()).whenComplete { value, failure -> answer.complete(value) }
        } as Runnable)
        answer
    }
}

@Singleton
class CountedInterceptor implements MethodInterceptor<Object, Object> {
    final AtomicInteger calls = new AtomicInteger()

    @Override
    int getOrder() {
        BulkheadInterceptor.POSITION + 2
    }

    @Nullable
    @Override
    Object intercept(MethodInvocationContext<Object, Object> context) {
        calls.incrementAndGet()
        context.proceed()
    }
}
