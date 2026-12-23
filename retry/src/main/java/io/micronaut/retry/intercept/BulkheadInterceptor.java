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
package io.micronaut.retry.intercept;

import io.micronaut.aop.InterceptPhase;
import io.micronaut.aop.InterceptedMethod;
import io.micronaut.aop.MethodInterceptor;
import io.micronaut.aop.MethodInvocationContext;
import io.micronaut.context.BeanContext;
import io.micronaut.context.WatchableBeanContext;
import io.micronaut.context.watch.BeanExecutableMethod;
import io.micronaut.context.watch.BeanWatch;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.inject.ExecutableMethod;
import io.micronaut.retry.annotation.Bulkhead;
import io.micronaut.retry.exception.BulkheadFullException;
import io.micronaut.scheduling.TaskExecutors;
import jakarta.annotation.PreDestroy;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

/**
 * A {@link MethodInterceptor} that limits how many calls of a method run at the same time, as its
 * {@link Bulkhead} annotation says.
 *
 * @author Graeme Rocher
 * @since 5.4.0
 */
@Internal
@Singleton
public final class BulkheadInterceptor implements MethodInterceptor<Object, Object> {

    /**
     * Inside the retries and the time limit, outside whatever hands the call to another thread.
     */
    public static final int POSITION = InterceptPhase.RETRY.getPosition() + 10;

    private final ConversionService conversionService;
    private final ScheduledExecutorService scheduler;
    private final Executor resumes;
    private final @Nullable BeanWatch watch;
    private final NamedBulkheads named;
    /**
     * The bulkheads of the methods without a name, by the class of the bean and the method: methods of
     * different beans can share an {@link ExecutableMethod} that is equal, e.g. an inherited one.
     */
    private final Map<Key, BulkheadPermits> unnamed = new ConcurrentHashMap<>();
    private final Function<ExecutableMethod<?, ?>, BulkheadPlan> planOf;

    /**
     * @param conversionService The conversion service
     * @param executorService The executor that ends the wait of a call that waits without a thread
     * @param blockingExecutor The executor a call that waited without a thread goes on with
     * @param named The bulkheads that have a name
     * @param beanContext The bean context
     */
    public BulkheadInterceptor(ConversionService conversionService,
                               @Named(TaskExecutors.SCHEDULED) ExecutorService executorService,
                               @Named(TaskExecutors.BLOCKING) ExecutorService blockingExecutor,
                               NamedBulkheads named,
                               @Nullable BeanContext beanContext) {
        this.conversionService = conversionService;
        this.scheduler = (ScheduledExecutorService) executorService;
        this.resumes = blockingExecutor;
        this.named = named;
        this.planOf = method -> BulkheadPlan.of(method, conversionService);
        this.watch = beanContext instanceof WatchableBeanContext watchable ? watchable.methods(Bulkhead.class).watch(change -> {
            // a bulkhead without a name belongs to its method, and goes with it
            for (BeanExecutableMethod<Bulkhead> gone : change.removed()) {
                unnamed.keySet().removeIf(key -> key.method().equals(gone.method()));
            }
        }) : null;
    }

    /**
     * Stops watching the methods of the application, when the interceptor goes with its context.
     */
    @PreDestroy
    void close() {
        if (watch != null) {
            watch.close();
        }
    }

    @Override
    public int getOrder() {
        return POSITION;
    }

    @Nullable
    @Override
    public Object intercept(MethodInvocationContext<Object, Object> context) {
        BulkheadPlan plan;
        try {
            // the plan of a method is never null: the function that makes it answers one for every method
            plan = Objects.requireNonNull(context.getCachedValue(BulkheadPlan.class, planOf), "plan");
        } catch (IllegalStateException e) {
            return InterceptedMethod.of(context, conversionService).handleException(e);
        }
        if (plan.maxConcurrent() == BulkheadPlan.NONE) {
            return context.proceed();
        }
        InterceptedMethod interceptedMethod = InterceptedMethod.of(context, conversionService);
        try {
            BulkheadPermits permits = permits(plan, context);
            switch (interceptedMethod.resultType()) {
                case PUBLISHER -> {
                    return interceptedMethod.handleResult(publisher(permits, plan, interceptedMethod));
                }
                case COMPLETION_STAGE -> {
                    return interceptedMethod.handleResult(completionStage(permits, plan, interceptedMethod));
                }
                case SYNCHRONOUS -> {
                    return synchronous(permits, plan, interceptedMethod);
                }
                default -> {
                    return interceptedMethod.unsupported();
                }
            }
        } catch (Exception e) {
            return interceptedMethod.handleException(e);
        }
    }

    private BulkheadPermits permits(BulkheadPlan plan, MethodInvocationContext<Object, Object> context) {
        if (plan.name().isEmpty()) {
            return unnamed.computeIfAbsent(
                new Key(context.getTarget().getClass(), context.getExecutableMethod()),
                key -> new BulkheadPermits(user(context), plan.maxConcurrent(), user(context))
            );
        }
        return named.join(plan.name(), plan.maxConcurrent(), "@Bulkhead of " + user(context));
    }

    private static String user(MethodInvocationContext<Object, Object> context) {
        return context.getDeclaringType().getName() + "#" + context.getMethodName();
    }

    @Nullable
    private Object synchronous(BulkheadPermits permits, BulkheadPlan plan, InterceptedMethod interceptedMethod) {
        CompletableFuture<Boolean> place = permits.enter();
        if (!place.isDone() && !waited(permits, place, plan.maxWaitNanos())) {
            throw full(permits);
        }
        try {
            return interceptedMethod.interceptResult(this);
        } finally {
            permits.leave();
        }
    }

    /**
     * Waits for a place on the thread of the call.
     *
     * @return Whether the call has a place
     * @throws CancellationException where the thread was interrupted while it waited
     */
    private static boolean waited(BulkheadPermits permits, CompletableFuture<Boolean> place, long maxWaitNanos) {
        if (maxWaitNanos > 0) {
            try {
                return place.get(maxWaitNanos, TimeUnit.NANOSECONDS);
            } catch (TimeoutException | ExecutionException e) {
                // gives up below
            } catch (InterruptedException e) {
                // an interrupted call does not go on, with a place or without, and is not one that found the bulkhead full
                Thread.currentThread().interrupt();
                if (!permits.giveUp(place)) {
                    permits.leave();
                }
                CancellationException cancelled = new CancellationException("The call was interrupted while it waited for a place in the bulkhead ["
                    + permits.name() + "]");
                cancelled.initCause(e);
                throw cancelled;
            }
        }
        return !permits.giveUp(place);
    }

    /**
     * Asks for a place without waiting on a thread.
     *
     * @return A future that says whether the call has a place, at the latest when its wait is over
     */
    private CompletableFuture<Boolean> place(BulkheadPermits permits, BulkheadPlan plan) {
        CompletableFuture<Boolean> place = permits.enter();
        if (!place.isDone()) {
            if (plan.maxWaitNanos() <= 0) {
                permits.giveUp(place);
            } else {
                ScheduledFuture<?> end = scheduler.schedule(() -> {
                    permits.giveUp(place);
                }, plan.maxWaitNanos(), TimeUnit.NANOSECONDS);
                place.whenComplete((admitted, error) -> end.cancel(false));
            }
        }
        return place;
    }

    private CompletionStage<Object> completionStage(BulkheadPermits permits, BulkheadPlan plan, InterceptedMethod interceptedMethod) {
        CompletableFuture<Boolean> place = place(permits, plan);
        CompletableFuture<Object> result = new CompletableFuture<>();
        AtomicReference<@Nullable CompletionStage<?>> returned = new AtomicReference<>();
        // a place that was handed to the call is used by its method or given back, by whichever of the two is first
        AtomicBoolean taken = new AtomicBoolean();
        // a caller that no longer waits for the result, e.g. one whose time limit ended, no longer waits for a place,
        // gives back one its method has not been called with yet, and what it cancels is cancelled for the method too
        result.whenComplete((value, failure) -> {
            if (!permits.giveUp(place) && taken.compareAndSet(false, true)) {
                permits.leave();
            }
            if (result.isCancelled()) {
                cancel(returned.get());
            }
        });
        if (place.isDone()) {
            // there was a place, or none and no time to wait for one: the method is called on the thread of the call
            if (Boolean.TRUE.equals(place.join())) {
                call(permits, interceptedMethod, result, returned, taken, null);
            } else {
                result.completeExceptionally(full(permits));
            }
            return result;
        }
        // a call that waited goes on when another leaves, with the context of its own and on a thread of the
        // executor: the thread of the call that left is not one for this call to run on
        PropagatedContext propagated = PropagatedContext.getOrEmpty();
        place.whenComplete((admitted, error) -> {
            if (!Boolean.TRUE.equals(admitted)) {
                result.completeExceptionally(full(permits));
                return;
            }
            try {
                resumes.execute(() -> call(permits, interceptedMethod, result, returned, taken, propagated));
            } catch (RejectedExecutionException e) {
                if (taken.compareAndSet(false, true)) {
                    permits.leave();
                }
                result.completeExceptionally(e);
            }
        });
        return result;
    }

    /**
     * Calls the method of a call that has a place, and gives the place back when the stage it returns is complete.
     */
    private void call(BulkheadPermits permits,
                      InterceptedMethod interceptedMethod,
                      CompletableFuture<Object> result,
                      AtomicReference<@Nullable CompletionStage<?>> returned,
                      AtomicBoolean taken,
                      @Nullable PropagatedContext propagated) {
        if (!taken.compareAndSet(false, true)) {
            // the caller gave the place back while the call was queued
            return;
        }
        if (result.isDone()) {
            permits.leave();
            return;
        }
        CompletionStage<?> stage;
        try {
            if (propagated == null) {
                stage = interceptedMethod.interceptResultAsCompletionStage(this);
            } else {
                stage = propagated.propagate(() -> interceptedMethod.interceptResultAsCompletionStage(this));
            }
        } catch (Throwable e) {
            permits.leave();
            result.completeExceptionally(e);
            return;
        }
        returned.set(stage);
        if (result.isCancelled()) {
            // the caller cancelled while the method was being called
            cancel(stage);
        }
        stage.whenComplete((value, failure) -> {
            permits.leave();
            if (failure == null) {
                result.complete(value);
            } else {
                result.completeExceptionally(failure);
            }
        });
    }

    /**
     * Cancels what a method returned, where that can be cancelled. A stage that cannot goes on, and holds its
     * place until it is complete.
     */
    private static void cancel(@Nullable CompletionStage<?> stage) {
        if (stage instanceof CompletableFuture<?> future) {
            future.cancel(false);
        }
    }

    private Publisher<Object> publisher(BulkheadPermits permits, BulkheadPlan plan, InterceptedMethod interceptedMethod) {
        return Flux.defer(() -> {
            CompletableFuture<Boolean> place = place(permits, plan);
            // a subscriber that waited goes on with the context of its own and on a thread of the executor, as a
            // call that returns a stage does
            PropagatedContext propagated = place.isDone() ? null : PropagatedContext.getOrEmpty();
            // a place handed to a subscriber that cancelled meanwhile is used by nobody: one of the two takes it
            AtomicBoolean taken = new AtomicBoolean();
            return Mono.<Boolean>create(sink -> {
                    sink.onCancel(() -> {
                        if (!permits.giveUp(place) && taken.compareAndSet(false, true)) {
                            permits.leave();
                        }
                    });
                    place.whenComplete((admitted, error) -> {
                        if (propagated == null || !Boolean.TRUE.equals(admitted)) {
                            sink.success(Boolean.TRUE.equals(admitted));
                            return;
                        }
                        try {
                            resumes.execute(() -> sink.success(Boolean.TRUE));
                        } catch (RejectedExecutionException e) {
                            if (taken.compareAndSet(false, true)) {
                                permits.leave();
                            }
                            sink.error(e);
                        }
                    });
                })
                // a subscriber that was not admitted is told that the bulkhead is full
                .filter(Boolean::booleanValue)
                .switchIfEmpty(Mono.error(() -> full(permits)))
                .flatMapMany(admitted -> {
                    if (!taken.compareAndSet(false, true)) {
                        return Flux.empty();
                    }
                    Publisher<?> publisher;
                    try {
                        if (propagated == null) {
                            publisher = interceptedMethod.interceptResultAsPublisher(this);
                        } else {
                            publisher = propagated.propagate(() -> interceptedMethod.interceptResultAsPublisher(this));
                        }
                    } catch (Throwable e) {
                        permits.leave();
                        return Flux.error(e);
                    }
                    return Flux.from(publisher).doFinally(signal -> permits.leave());
                });
        });
    }

    private static BulkheadFullException full(BulkheadPermits permits) {
        return new BulkheadFullException("The bulkhead [" + permits.name() + "] is full: "
            + permits.maxConcurrent() + " calls are running");
    }

    /**
     * @param targetType The class of the intercepted bean
     * @param method The method
     */
    private record Key(Class<?> targetType, ExecutableMethod<?, ?> method) {
    }
}
