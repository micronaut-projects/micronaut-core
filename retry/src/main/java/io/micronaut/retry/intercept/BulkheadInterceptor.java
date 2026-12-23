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
import io.micronaut.aop.chain.MethodInterceptorChain;
import io.micronaut.context.BeanContext;
import io.micronaut.context.WatchableBeanContext;
import io.micronaut.context.watch.BeanExecutableMethod;
import io.micronaut.context.watch.BeanWatch;
import io.micronaut.context.watch.ExecutableMethodChange;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.ExecutableMethod;
import io.micronaut.inject.ProxyBeanDefinition;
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

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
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
     * The bulkhead each method has, with the plan it was chosen for: a call whose plan is still that one takes it
     * without a lock, and any other chooses anew, whatever changed. Changed under the lock of {@link #named} only.
     */
    private final Map<Key, Chosen> chosen = new ConcurrentHashMap<>();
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
        this.watch = beanContext instanceof WatchableBeanContext watchable ? watchable.methods(Bulkhead.class).watch(this::drop) : null;
    }

    /**
     * A bulkhead without a name belongs to the method of a bean and goes with it, and not with another bean that
     * inherits the same method.
     */
    private void drop(ExecutableMethodChange<Bulkhead> change) {
        if (change.removed().isEmpty() || chosen.isEmpty()) {
            return;
        }
        // the methods of the beans that stay: one that came back changed is current too, and has its bulkhead made anew
        List<BeanExecutableMethod<Bulkhead>> left = new ArrayList<>(change.current());
        left.removeAll(change.added());
        left.removeAll(change.removed());
        named.lock().lock();
        try {
            chosen.keySet().removeIf(key -> key.isOf(change.removed()) && !key.isOf(left)
                // the class of what a factory made is known from the bean only, and can be any the type of the factory has
                || key.fits(change.removed()) && !key.fits(left));
        } finally {
            named.lock().unlock();
        }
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
            plan = plan(context);
        } catch (RuntimeException e) {
            return InterceptedMethod.of(context, conversionService).handleException(e);
        }
        if (plan.maxConcurrent() == BulkheadPlan.NONE) {
            return context.proceed();
        }
        InterceptedMethod interceptedMethod = InterceptedMethod.of(context, conversionService);
        try {
            switch (interceptedMethod.resultType()) {
                case PUBLISHER -> {
                    return interceptedMethod.handleResult(publisher(context));
                }
                case COMPLETION_STAGE -> {
                    return interceptedMethod.handleResult(completionStage(chosen(plan, context), context, interceptedMethod));
                }
                case SYNCHRONOUS -> {
                    return synchronous(chosen(plan, context), interceptedMethod);
                }
                default -> {
                    return interceptedMethod.unsupported();
                }
            }
        } catch (Exception e) {
            return interceptedMethod.handleException(e);
        }
    }

    /**
     * What the annotation says now, read by way of the call: an expression can depend on it.
     */
    private BulkheadPlan plan(MethodInvocationContext<Object, Object> context) {
        // never null: the function that makes the plan answers one for every method
        return Objects.requireNonNull(context.getCachedValue(BulkheadPlan.class, planOf), "plan");
    }

    /**
     * @param plan The plan the call read
     * @param context The call
     * @return The bulkhead of the call, and the plan to use it by
     * @throws IllegalStateException where the methods of the name declare different numbers
     */
    private Chosen chosen(BulkheadPlan plan, MethodInvocationContext<Object, Object> context) {
        Chosen choice = chosen.get(Key.of(context, plan));
        return choice != null && choice.plan().equals(plan) && !choice.permits().isReplaced() ? choice : choose(plan, context);
    }

    /**
     * Chooses the bulkhead of a method by its whole plan as it is now, and not by the one the call read before, so that
     * a call that was on its way when the configuration changed does not bring back what was. A plan of the call stays
     * the one it read: an expression can create a bean, which is not for a thread that holds the lock.
     */
    private Chosen choose(BulkheadPlan read, MethodInvocationContext<Object, Object> context) {
        named.lock().lock();
        try {
            BulkheadPlan plan = read.ofCall() ? read : plan(context);
            named.readAgain();
            // the plans of the methods are of one configuration where this one is the same before and after the others
            // were read
            BulkheadPlan after = read.ofCall() ? read : plan(context);
            while (!after.equals(plan)) {
                plan = after;
                named.readAgain();
                after = plan(context);
            }
            Key key = Key.of(context, plan);
            Chosen before = chosen.remove(key);
            Chosen choice = new Chosen(plan, plan.name().isEmpty()
                ? unnamed(key, before, plan, context)
                : named.join(plan.name(), plan.maxConcurrent(), "@Bulkhead of " + user(context)));
            chosen.put(key, choice);
            return choice;
        } finally {
            named.lock().unlock();
        }
    }

    /**
     * @return The bulkhead of a method without a name: the one it has where the number is the same, or else the one that
     * an equal method of the same class has with that number, or a new one. The calls that hold a place of the one it
     * had leave that one.
     */
    private BulkheadPermits unnamed(Key key, @Nullable Chosen before, BulkheadPlan plan, MethodInvocationContext<Object, Object> context) {
        if (before != null && before.plan().isSameBulkhead(plan)) {
            return before.permits();
        }
        // an equal method that was not called since its plan changed does not bring back what it had either
        chosen.entrySet().removeIf(entry -> entry.getKey().isLike(key) && !isCurrent(entry.getKey(), entry.getValue().plan()));
        return chosen.entrySet().stream()
            .filter(entry -> entry.getKey().isLike(key) && entry.getValue().plan().isSameBulkhead(plan))
            .map(entry -> entry.getValue().permits())
            .findFirst()
            .orElseGet(() -> new BulkheadPermits(user(context), plan.maxConcurrent(), user(context)));
    }

    private boolean isCurrent(Key key, BulkheadPlan plan) {
        if (key.ofCall() != null) {
            // only a call of the method can read it
            return true;
        }
        try {
            BulkheadPlan now = key.method().getCachedValue(BulkheadPlan.class, planOf);
            return now != null && now.isSameBulkhead(plan);
        } catch (RuntimeException e) {
            // it cannot be read now, and chooses anew when it can be
            return false;
        }
    }

    private static String user(MethodInvocationContext<Object, Object> context) {
        return context.getDeclaringType().getName() + "#" + context.getMethodName();
    }

    /**
     * The method as a call goes on with it that can still be under way when another attempt of a retry, or another
     * subscriber, proceeds with the same invocation, which has one place in the chain: this one keeps its own.
     *
     * @param context The invocation
     * @param conversionService The conversion service
     * @return The method, to proceed with and not to answer for
     */
    static InterceptedMethod detached(MethodInvocationContext<Object, Object> context, ConversionService conversionService) {
        return InterceptedMethod.of(
            context instanceof MethodInterceptorChain<Object, Object> chain ? chain.fork() : context,
            conversionService
        );
    }

    @Nullable
    private Object synchronous(Chosen choice, InterceptedMethod interceptedMethod) {
        BulkheadPermits permits = choice.permits();
        CompletableFuture<Boolean> place = permits.enter();
        if (!place.isDone() && !waited(permits, place, choice.plan().maxWaitNanos())) {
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
                ScheduledFuture<?> end;
                try {
                    end = scheduler.schedule(() -> {
                        permits.giveUp(place);
                    }, plan.maxWaitNanos(), TimeUnit.NANOSECONDS);
                } catch (Throwable e) {
                    // the call fails, so it leaves the line, or the place it was handed meanwhile
                    if (!permits.giveUp(place)) {
                        permits.leave();
                    }
                    throw e;
                }
                place.whenComplete((admitted, error) -> end.cancel(false));
            }
        }
        return place;
    }

    private CompletionStage<Object> completionStage(Chosen choice,
                                                    MethodInvocationContext<Object, Object> context,
                                                    InterceptedMethod interceptedMethod) {
        BulkheadPermits permits = choice.permits();
        // the stage of a function that suspends stands for its caller: cancelling it does not reach the function, which
        // holds its place until it ends
        boolean cancellable = !context.isSuspend();
        CompletableFuture<Boolean> place = place(permits, choice.plan());
        CancellableResult result = new CancellableResult();
        AtomicReference<@Nullable CompletionStage<?>> returned = new AtomicReference<>();
        // a place that was handed to the call is used by its method or given back, by whichever of the two is first
        AtomicBoolean taken = new AtomicBoolean();
        // a caller that no longer waits for the result, e.g. one whose time limit ended, no longer waits for a place,
        // gives back one its method has not been called with yet, and what it cancels is cancelled for the method too
        Runnable withdraw = () -> {
            if (!permits.giveUp(place) && taken.compareAndSet(false, true)) {
                permits.leave();
            }
        };
        result.endWith(() -> {
            withdraw.run();
            if (cancellable) {
                CancellableResult.cancel(returned.get());
            }
        });
        // a caller can also complete the result itself
        result.whenComplete((value, failure) -> withdraw.run());
        if (place.isDone()) {
            // there was a place, or none and no time to wait for one: the method is called on the thread of the call
            if (place.join()) {
                call(permits, interceptedMethod, result, returned, taken, cancellable);
            } else {
                result.completeExceptionally(full(permits));
            }
            return result;
        }
        // a call that waited goes on when another leaves, with the context of its own and on a thread of the
        // executor: the thread of the call that left is not one for this call to run on
        PropagatedContext propagated = PropagatedContext.getOrEmpty();
        InterceptedMethod detached = detached(context, conversionService);
        place.whenComplete((admitted, error) -> {
            if (!Boolean.TRUE.equals(admitted)) {
                if (!result.isCancelling()) {
                    result.completeExceptionally(full(permits));
                }
                return;
            }
            try {
                resumes.execute(propagated.wrap(() -> call(permits, detached, result, returned, taken, cancellable)));
            } catch (Throwable e) {
                // e.g. an executor that was shut down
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
                      CancellableResult result,
                      AtomicReference<@Nullable CompletionStage<?>> returned,
                      AtomicBoolean taken,
                      boolean cancellable) {
        if (!taken.compareAndSet(false, true)) {
            // the caller gave the place back while the call was queued
            return;
        }
        if (result.isDone() || result.isCancelling()) {
            permits.leave();
            return;
        }
        CompletionStage<?> stage;
        try {
            stage = interceptedMethod.interceptResultAsCompletionStage(this);
        } catch (Throwable e) {
            permits.leave();
            result.completeExceptionally(e);
            return;
        }
        returned.set(stage);
        if (cancellable && result.isCancelling()) {
            // the caller cancelled while the method was being called
            CancellableResult.cancel(stage);
        }
        stage.whenComplete((value, failure) -> {
            permits.leave();
            if (result.isCancelling()) {
                return;
            }
            if (failure == null) {
                result.complete(value);
            } else {
                result.completeExceptionally(failure);
            }
        });
    }

    private Publisher<Object> publisher(MethodInvocationContext<Object, Object> context) {
        return Flux.defer(() -> {
            // the bulkhead there is when it is subscribed, which can be long after the call
            Chosen choice = chosen(plan(context), context);
            BulkheadPermits permits = choice.permits();
            CompletableFuture<Boolean> place = place(permits, choice.plan());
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
                            resumes.execute(propagated.wrap(() -> sink.success(Boolean.TRUE)));
                        } catch (Throwable e) {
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
                        publisher = detached(context, conversionService).interceptResultAsPublisher(this);
                    } catch (Throwable e) {
                        permits.leave();
                        return Flux.error(e);
                    }
                    // before the end is relayed, so that a call the subscriber makes then finds the place free, and
                    // after a cancellation
                    AtomicBoolean left = new AtomicBoolean();
                    Runnable leave = () -> {
                        if (left.compareAndSet(false, true)) {
                            permits.leave();
                        }
                    };
                    return Flux.from(publisher).doOnTerminate(leave).doFinally(signal -> leave.run());
                });
        });
    }

    private static BulkheadFullException full(BulkheadPermits permits) {
        return new BulkheadFullException("The bulkhead [" + permits.name() + "] is full: "
            + permits.maxConcurrent() + " calls are running");
    }

    /**
     * @param plan The plan of the method when its bulkhead was chosen
     * @param permits The bulkhead
     */
    private record Chosen(BulkheadPlan plan, BulkheadPermits permits) {
    }

    /**
     * A method of the beans of a class, which is the very method: an equal one can be declared otherwise.
     *
     * @param targetType The class of the intercepted bean
     * @param method The method
     * @param ofCall The plan where it is one of the call, each of which has a bulkhead, or {@code null}
     */
    private record Key(Class<?> targetType, ExecutableMethod<?, ?> method, @Nullable BulkheadPlan ofCall) {

        static Key of(MethodInvocationContext<Object, Object> context, BulkheadPlan plan) {
            return new Key(context.getTarget().getClass(), context.getExecutableMethod(), plan.ofCall() ? plan : null);
        }

        @Override
        public boolean equals(@Nullable Object other) {
            return other instanceof Key key && key.targetType == targetType && key.method == method && Objects.equals(key.ofCall, ofCall);
        }

        @Override
        public int hashCode() {
            return 31 * (31 * targetType.hashCode() + System.identityHashCode(method)) + Objects.hashCode(ofCall);
        }

        /**
         * @param other Another method
         * @return Whether it is an equal one of the same class, which shares a bulkhead where it declares the same number
         */
        boolean isLike(Key other) {
            return other.targetType == targetType && other.method.equals(method);
        }

        /**
         * @param methods Methods of beans
         * @return Whether one of them is the method, of a bean of the very class
         */
        boolean isOf(Collection<BeanExecutableMethod<Bulkhead>> methods) {
            return methods.stream().anyMatch(candidate -> {
                BeanDefinition<?> definition = candidate.definition();
                return method.equals(candidate.method()) && (definition.getBeanType() == targetType
                    || definition instanceof ProxyBeanDefinition<?> proxy && proxy.getTargetType() == targetType);
            });
        }

        /**
         * @param methods Methods of beans
         * @return Whether one of them is the method, of a bean whose type the class has
         */
        boolean fits(Collection<BeanExecutableMethod<Bulkhead>> methods) {
            return methods.stream().anyMatch(candidate -> {
                BeanDefinition<?> definition = candidate.definition();
                Class<?> type = definition instanceof ProxyBeanDefinition<?> proxy ? proxy.getTargetType() : definition.getBeanType();
                return method.equals(candidate.method()) && type.isAssignableFrom(targetType);
            });
        }
    }
}
