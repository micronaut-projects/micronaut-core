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
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.inject.ExecutableMethod;
import io.micronaut.retry.annotation.TimeLimit;
import io.micronaut.retry.exception.TimeLimitExceededException;
import io.micronaut.scheduling.TaskExecutors;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A {@link MethodInterceptor} that fails a call whose result is not there within the time its
 * {@link TimeLimit} annotation gives it.
 *
 * @author Graeme Rocher
 * @since 5.4.0
 */
@Internal
@Singleton
public final class TimeLimitInterceptor implements MethodInterceptor<Object, Object> {

    /**
     * Inside the retries, outside the bulkhead.
     */
    public static final int POSITION = InterceptPhase.RETRY.getPosition() + 5;

    private final ConversionService conversionService;
    private final ScheduledExecutorService scheduler;
    private final Scheduler reactiveScheduler;

    /**
     * @param conversionService The conversion service
     * @param executorService The executor that ends a call at its limit
     */
    public TimeLimitInterceptor(ConversionService conversionService,
                                @Named(TaskExecutors.SCHEDULED) ExecutorService executorService) {
        this.conversionService = conversionService;
        this.scheduler = (ScheduledExecutorService) executorService;
        this.reactiveScheduler = Schedulers.fromExecutorService(executorService);
    }

    @Override
    public int getOrder() {
        return POSITION;
    }

    @Nullable
    @Override
    public Object intercept(MethodInvocationContext<Object, Object> context) {
        Plan plan;
        try {
            // the plan of a method is never null: the function that makes it answers one for every method
            plan = Objects.requireNonNull(context.getCachedValue(Plan.class, Plan::of), "plan");
        } catch (RuntimeException e) {
            return InterceptedMethod.of(context, conversionService).handleException(e);
        }
        if (plan.nanos() == Plan.NONE) {
            return context.proceed();
        }
        InterceptedMethod interceptedMethod = InterceptedMethod.of(context, conversionService);
        // an attempt that ran out of time can go on, e.g. in a queue of an executor, while the next one is made
        InterceptedMethod attempt = BulkheadInterceptor.detached(context, conversionService);
        try {
            switch (interceptedMethod.resultType()) {
                case PUBLISHER -> {
                    // the time the method takes to return counts; the rest runs from the subscription
                    long start = System.nanoTime();
                    Publisher<?> publisher;
                    try {
                        publisher = attempt.interceptResultAsPublisher(this);
                    } catch (Exception e) {
                        throw failure(e, plan, start);
                    }
                    long left = plan.nanos() - (System.nanoTime() - start);
                    return interceptedMethod.handleResult(left <= 0 ? Flux.error(exceeded(plan)) : limited(publisher, plan, left));
                }
                case COMPLETION_STAGE -> {
                    long start = System.nanoTime();
                    CompletionStage<?> stage;
                    try {
                        stage = attempt.interceptResultAsCompletionStage(this);
                    } catch (Exception e) {
                        throw failure(e, plan, start);
                    }
                    return interceptedMethod.handleResult(limited(stage, plan, plan.nanos() - (System.nanoTime() - start)));
                }
                case SYNCHRONOUS -> throw new IllegalStateException("@TimeLimit of " + plan.user()
                    + ": the method answers on the thread it is called on, which a time limit does not interrupt."
                    + " Return a CompletionStage or a Publisher, or make it a function that suspends");
                default -> {
                    return interceptedMethod.unsupported();
                }
            }
        } catch (Exception e) {
            return interceptedMethod.handleException(e);
        }
    }

    private Publisher<Object> limited(Publisher<?> publisher, Plan plan, long left) {
        return Flux.defer(() -> {
            // the limit cancels the publisher and ends what it relayed, and the failure follows that end: the one of the
            // two that is first says how the call ends, also where the other comes while that is relayed
            AtomicReference<Outcome> outcome = new AtomicReference<>(Outcome.RUNNING);
            // a limit that is not the first says nothing: the end of the publisher is on its way
            Mono<Long> limit = Mono.delay(Duration.ofNanos(left), reactiveScheduler)
                .flatMap(tick -> outcome.compareAndSet(Outcome.RUNNING, Outcome.EXCEEDED) ? Mono.just(tick) : Mono.never());
            return Flux.<Object>from(publisher)
                .onErrorMap(failure -> {
                    if (outcome.compareAndSet(Outcome.RUNNING, Outcome.ENDED)) {
                        return failure;
                    }
                    TimeLimitExceededException exceeded = exceeded(plan);
                    exceeded.addSuppressed(failure);
                    return exceeded;
                })
                .doOnComplete(() -> outcome.compareAndSet(Outcome.RUNNING, Outcome.ENDED))
                .takeUntilOther(limit)
                .concatWith(Mono.defer(() -> outcome.get() == Outcome.EXCEEDED ? Mono.error(exceeded(plan)) : Mono.empty()));
        });
    }

    private CompletionStage<Object> limited(CompletionStage<?> stage, Plan plan, long left) {
        if (left <= 0) {
            // the method took the whole time to return: its result is late, whether it is there by now or not
            CancellableResult.cancel(stage);
            return CompletableFuture.failedFuture(exceeded(plan));
        }
        CancellableResult result = new CancellableResult();
        // the call ends with its result, at its limit or with its caller, by whichever of the three is first
        AtomicBoolean ended = new AtomicBoolean();
        ScheduledFuture<?> end;
        try {
            end = scheduler.schedule(() -> {
                if (ended.compareAndSet(false, true)) {
                    // before the caller is told: what the caller does then, e.g. to leave a bulkhead this call waits
                    // for, does not start a call that ran out of time
                    CancellableResult.cancel(stage);
                    result.completeExceptionally(exceeded(plan));
                }
            }, left, TimeUnit.NANOSECONDS);
        } catch (Throwable e) {
            // a call that cannot be limited fails, and its work is not left behind
            CancellableResult.cancel(stage);
            throw e;
        }
        result.endWith(() -> {
            // also where the limit is ending the call: the stage is cancelled before either tells the caller
            ended.set(true);
            end.cancel(false);
            CancellableResult.cancel(stage);
        });
        // a caller can also complete the result itself
        result.whenComplete((value, failure) -> {
            if (ended.compareAndSet(false, true)) {
                end.cancel(false);
                CancellableResult.cancel(stage);
            }
        });
        stage.whenComplete((value, failure) -> {
            if (ended.compareAndSet(false, true)) {
                end.cancel(false);
                if (failure == null) {
                    result.complete(value);
                } else {
                    result.completeExceptionally(failure);
                }
            }
        });
        return result;
    }

    // How a call ends whose method threw in place of returning a result: out of time where that took the whole time, as it
    // does where the method returns too late, and with what the method threw otherwise.
    private static Exception failure(Exception thrown, Plan plan, long start) {
        if (System.nanoTime() - start < plan.nanos()) {
            return thrown;
        }
        TimeLimitExceededException exceeded = exceeded(plan);
        exceeded.addSuppressed(thrown);
        return exceeded;
    }

    private static TimeLimitExceededException exceeded(Plan plan) {
        return new TimeLimitExceededException("The call of " + plan.user() + " took longer than " + plan.limit());
    }

    /**
     * How a publisher ends.
     */
    private enum Outcome {
        RUNNING, ENDED, EXCEEDED
    }

    /**
     * What the annotation of a method says, kept by the method.
     *
     * @param user The method
     * @param limit The limit as it was written
     * @param nanos The limit, or {@link #NONE} without the annotation
     */
    private record Plan(String user, String limit, long nanos) {
        static final long NONE = -1;

        static Plan of(ExecutableMethod<?, ?> method) {
            AnnotationValue<TimeLimit> timeLimit = method.getAnnotation(TimeLimit.class);
            if (timeLimit == null) {
                return new Plan("", "", NONE);
            }
            String user = method.getDeclaringType().getName() + "#" + method.getMethodName();
            String limit = timeLimit.stringValue().orElse("");
            Duration duration = timeLimit.get(AnnotationMetadata.VALUE_MEMBER, Duration.class).orElse(null);
            if (duration == null || duration.isZero() || duration.isNegative()) {
                throw new IllegalStateException("@TimeLimit of " + user + ": [" + limit
                    + "] is not a time, which is written as 2s or 500ms");
            }
            return new Plan(user, limit, duration.toNanos());
        }
    }
}
