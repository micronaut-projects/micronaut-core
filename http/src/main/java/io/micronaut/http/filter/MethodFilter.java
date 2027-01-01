/*
 * Copyright 2017-2023 original authors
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
package io.micronaut.http.filter;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.async.propagation.ReactivePropagation;
import io.micronaut.core.async.propagation.ReactorPropagation;
import io.micronaut.core.async.publisher.Publishers;
import io.micronaut.core.bind.ArgumentBinder;
import io.micronaut.core.convert.ArgumentConversionContext;
import io.micronaut.core.convert.ConversionContext;
import io.micronaut.core.convert.ConversionError;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.convert.exceptions.ConversionErrorException;
import io.micronaut.core.execution.CompletableFutureExecutionFlow;
import io.micronaut.core.execution.DelayedExecutionFlow;
import io.micronaut.core.execution.ExecutionFlow;
import io.micronaut.core.execution.ImperativeExecutionFlow;
import io.micronaut.core.propagation.MutablePropagatedContext;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.core.type.Argument;
import io.micronaut.core.type.Executable;
import io.micronaut.core.type.UnsafeExecutable;
import io.micronaut.http.BasicHttpAttributes;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.ServerHttpRequest;
import io.micronaut.http.bind.RequestBinderRegistry;
import io.micronaut.http.body.AsyncRequestBody;
import io.micronaut.http.body.ReleasableRequestBody;
import io.micronaut.http.context.ServerRequestContext;
import io.micronaut.http.form.FormPart;
import io.micronaut.http.form.FormParts;
import io.micronaut.http.reactive.execution.ReactiveExecutionFlow;
import io.micronaut.http.reactive.execution.SubscriberAwareExecutionFlow;
import io.micronaut.inject.ExecutableMethod;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.NonBlocking;
import reactor.util.context.Context;
import reactor.util.context.ContextView;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Internal implementation of {@link io.micronaut.http.annotation.ServerFilter}.
 *
 * @param <T>                 The bean type
 * @param order               The order
 * @param bean                The bean instance
 * @param method              The method
 * @param unsafeExecutable    The optional unsafe method executor
 * @param isResponseFilter    If it's a response filter
 * @param argBinders          The argument binders
 * @param asyncArgBinders     The asynchronous argument binders, or {@code null} if all args are sync
 * @param filterCondition     The filter condition
 * @param continuationCreator The continuation creator
 * @param filtersException    The filter exception
 * @param returnHandler       The return handler
 * @param isConditional       Is conditional filter
 * @param executor            The executor to run this filter on
 * @param isReactive          Is the filter method reactive, either by its return type or its continuation
 * @param mutableRequestIndex The index of the {@link MutableHttpRequest} argument of a request
 *                            filter without a continuation, or {@code -1}
 * @param bodyIndexes         The indexes of the {@link AsyncRequestBody}, {@link FormParts},
 *                            {@link FormPart} and {@code Optional<FormPart>} arguments, released
 *                            when the filter method completed, or {@code null}
 * @author Jonas Konrad
 * @author Denis Stepanov
 * @since 4.2.0
 */
@SuppressWarnings("java:S6218") // equals/hashCode not used
@Internal
record MethodFilter<T>(FilterOrder order,
                       T bean,
                       Executable<T, ?> method,
                       @Nullable
                       UnsafeExecutable<T, ?> unsafeExecutable,
                       boolean isResponseFilter,
                       @Nullable FilterArgBinder[] argBinders,
                       @Nullable AsyncFilterArgBinder @Nullable [] asyncArgBinders,
                       @Nullable
                       Predicate<FilterMethodContext> filterCondition,
                       @Nullable
                       ContinuationCreator continuationCreator,
                       boolean filtersException,
                       FilterReturnHandler returnHandler,
                       boolean isConditional,
                       @Nullable Executor executor,
                       boolean isReactive,
                       int mutableRequestIndex,
                       int @Nullable [] bodyIndexes) implements InternalHttpFilter {

    private static final Predicate<FilterMethodContext> FILTER_CONDITION_ALWAYS_TRUE = runner -> true;
    private static final String RESPONSE_MISSING_MESSAGE = "Http response is missing";
    /**
     * Marks an empty reactive, asynchronous or flow result.
     */
    private static final Object EMPTY_RESULT = new Object();

    /**
     * Map an empty value to {@link #EMPTY_RESULT}, as the flow operators skip an empty value.
     *
     * @param flow The flow
     * @return The flow with the empty value mapped
     */
    private static ExecutionFlow<Object> withEmptyResult(ExecutionFlow<?> flow) {
        if (flow instanceof ReactiveExecutionFlow<?> reactiveFlow) {
            return ReactiveExecutionFlow.fromPublisher(
                Mono.<Object>from(reactiveFlow.toPublisher()).defaultIfEmpty(EMPTY_RESULT)
            );
        }
        // the imperative map is applied to an empty value as well
        return flow.map(v -> v == null ? EMPTY_RESULT : v);
    }

    static <T> MethodFilter<T> prepareFilterMethod(ConversionService conversionService,
                                                   T bean,
                                                   ExecutableMethod<T, ?> method,
                                                   boolean isResponseFilter,
                                                   FilterOrder order,
                                                   RequestBinderRegistry argumentBinderRegistry,
                                                   @Nullable Executor executor) throws IllegalArgumentException {
        return prepareFilterMethod(conversionService, bean, method, method.getArguments(), method.getReturnType().asArgument(), isResponseFilter, order, argumentBinderRegistry, executor);
    }

    static <T> MethodFilter<T> prepareFilterMethod(ConversionService conversionService,
                                                   T bean,
                                                   ExecutableMethod<T, ?> method,
                                                   Argument<?>[] arguments,
                                                   Argument<?> returnType,
                                                   boolean isResponseFilter,
                                                   FilterOrder order,
                                                   RequestBinderRegistry argumentBinderRegistry,
                                                   @Nullable Executor executor) throws IllegalArgumentException {

        FilterArgBinder[] fulfilled = new FilterArgBinder[arguments.length];
        AsyncFilterArgBinder[] asyncArgBinders = null;
        Predicate<FilterMethodContext> filterCondition = FILTER_CONDITION_ALWAYS_TRUE;
        boolean skipOnError = isResponseFilter;
        boolean filtersException = false;
        ContinuationCreator continuationCreator = null;
        boolean reactiveContinuation = false;
        String resultContinuationType = null;
        int mutableRequestIndex = -1;
        int[] bodyIndexes = null;
        for (int i = 0; i < arguments.length; i++) {
            Argument<?> argument = arguments[i];
            Class<?> argumentType = argument.getType();
            if (argumentType.isAssignableFrom(HttpRequest.class)) {
                fulfilled[i] = ctx -> ctx.request;
            } else if (argumentType.isAssignableFrom(ServerHttpRequest.class)) {
                // todo: only permit for server
                fulfilled[i] = ctx -> {
                    // another filter can continue with a request that is not a server request
                    ServerHttpRequest<?> server = ctx.filterContext.serverRequest();
                    return server != null ? server : (ServerHttpRequest<?>) ctx.request;
                };
            } else if (argumentType.isAssignableFrom(MutableHttpRequest.class)) {
                mutableRequestIndex = i;
                fulfilled[i] = ctx -> {
                    HttpRequest<?> request = ctx.request;
                    if (!(ctx.request instanceof MutableHttpRequest<?>)) {
                        // a mutable wrapper of a request that cannot be mutated, e.g. a wrapper
                        // another filter continued with
                        request = MutableServerRequest.mutable(ctx.request);
                    }
                    return request;
                };
            } else if (argumentType.isAssignableFrom(MutableHttpResponse.class)) {
                if (!isResponseFilter) {
                    throw new IllegalArgumentException("Filter is called before the response is known, can't have a response argument");
                }
                fulfilled[i] = ctx -> ctx.response;
            } else if (Throwable.class.isAssignableFrom(argumentType)) {
                if (!isResponseFilter) {
                    throw new IllegalArgumentException("Request filters cannot handle exceptions");
                }
                if (!argument.isNullable()) {
                    filterCondition = filterCondition.and(ctx -> ctx.failure != null && argument.isInstance(ctx.failure));
                    fulfilled[i] = ctx -> ctx.failure;
                } else {
                    fulfilled[i] = ctx -> {
                        if (ctx.failure != null && argument.isInstance(ctx.failure)) {
                            return ctx.failure;
                        }
                        return null;
                    };
                }
                filtersException = true;
                skipOnError = false;
            } else if (argumentType == FilterContinuation.class) {
                if (isResponseFilter) {
                    throw new IllegalArgumentException("Response filters cannot use filter continuations");
                }
                if (continuationCreator != null) {
                    throw new IllegalArgumentException("Only one continuation per filter is allowed");
                }
                Argument<?> continuationReturnType = argument.getFirstTypeVariable().orElseThrow(() -> new IllegalArgumentException("Continuations must specify generic type"));
                if (isExecutionFlow(continuationReturnType) && continuationReturnType.getWrappedType().isAssignableFrom(MutableHttpResponse.class)) {
                    if (isExecutionFlow(returnType)) {
                        continuationCreator = ResultAwareExecutionFlowContinuationImpl::new;
                    } else {
                        continuationCreator = ExecutionFlowContinuationImpl::new;
                    }
                    resultContinuationType = "ExecutionFlow";
                    fulfilled[i] = ctx -> ctx.continuation;
                } else if (isStage(continuationReturnType) && continuationReturnType.getWrappedType().isAssignableFrom(MutableHttpResponse.class)) {
                    // CompletionStage or CompletableFuture: a returned stage is completed with the
                    // context of the continuation
                    if (returnType.isAsync() && isResponse(returnType.getWrappedType())) {
                        continuationCreator = (StageContinuationCreator) ResultAwareCompletionStageContinuationImpl::new;
                    } else {
                        continuationCreator = (StageContinuationCreator) CompletionStageContinuationImpl::new;
                    }
                    resultContinuationType = continuationReturnType.getType() == CompletableFuture.class ? "CompletableFuture" : "CompletionStage";
                    fulfilled[i] = ctx -> ctx.continuation;
                } else if (isReactive(continuationReturnType) && continuationReturnType.getWrappedType().isAssignableFrom(MutableHttpResponse.class)) {
                    if (isReactive(returnType)) {
                        continuationCreator = ResultAwareReactiveContinuationImpl::new;
                    } else {
                        continuationCreator = ReactiveContinuationImpl::new;
                    }
                    reactiveContinuation = true;
                    fulfilled[i] = ctx -> ctx.continuation;
                } else if (continuationReturnType.getType().isAssignableFrom(MutableHttpResponse.class)) {
                    continuationCreator = BlockingContinuationImpl::new;
                    fulfilled[i] = ctx -> ctx.continuation;
                } else {
                    throw new IllegalArgumentException("Unsupported continuation type: " + continuationReturnType);
                }
            } else if (argumentType == MutablePropagatedContext.class) {
                fulfilled[i] = ctx -> ctx.propagation.mutableContext;
            } else {
                ArgumentBinder<Object, HttpRequest<?>> argumentBinder = (ArgumentBinder<Object, HttpRequest<?>>) argumentBinderRegistry.findArgumentBinder(argument).orElse(null);
                if (argumentBinder != null) {
                    if (argumentBinder instanceof BaseFilterProcessor.AsyncBodyBinder<Object> async) {
                        if (isResponseFilter) {
                            throw new IllegalArgumentException("Cannot bind @Body in response filter method [" + method.getDescription(true) + "]");
                        }
                        if (asyncArgBinders == null) {
                            asyncArgBinders = new AsyncFilterArgBinder[arguments.length];
                        }
                        asyncArgBinders[i] = ctx -> {
                            HttpRequest<?> request = ctx.request;
                            ArgumentConversionContext<Object> conversionContext = (ArgumentConversionContext<Object>) ConversionContext.of(argument);
                            return async.bindAsync(conversionContext, request).map(result -> convertResult(method, argument, result));
                        };
                    } else {
                        if (isReleasedBody(argument)) {
                            // what the reads of the body left open is released when the filter completed
                            bodyIndexes = bodyIndexes == null ? new int[] {i} : append(bodyIndexes, i);
                        }
                        fulfilled[i] = ctx -> {
                            HttpRequest<?> request = ctx.request;
                            ArgumentConversionContext<Object> conversionContext = (ArgumentConversionContext<Object>) ConversionContext.of(argument);
                            // what the binding waits for is the filter's, not the route's; nothing
                            // is allocated for a request without such conditions
                            BasicHttpAttributes.DetachedRouteState detached = BasicHttpAttributes.detachRouteState(request);
                            ArgumentBinder.BindingResult<Object> result;
                            ExecutionFlow<?> waitsFor = null;
                            try {
                                result = argumentBinder.bind(conversionContext, request);
                                if (result.isPending()) {
                                    waitsFor = BasicHttpAttributes.getRouteWaitsFor(request);
                                }
                            } finally {
                                BasicHttpAttributes.restoreRouteState(request, detached);
                            }
                            if (waitsFor != null) {
                                // e.g. a form that is still read: the filter waits for it, like a
                                // controller method does
                                ArgumentBinder.BindingResult<Object> pendingResult = result;
                                return new PendingArgument(waitsFor, () -> convertResult(method, argument, pendingResult));
                            }
                            return convertResult(method, argument, result);
                        };
                        if (argumentBinder instanceof FilterArgumentBinderPredicate pred) {
                            filterCondition = filterCondition.and(ctx -> pred.test(argument, ctx.propagation.mutableContext, ctx.request, ctx.response, ctx.failure));
                        }
                    }
                } else {
                    throw new IllegalArgumentException("Unsupported filter argument type: " + argument);
                }
            }
        }
        if (resultContinuationType != null && returnType.isVoid()) {
            // the filter result is the response: a void method would complete the filter before
            // the downstream produced it
            throw new IllegalArgumentException(voidResultContinuationMessage(resultContinuationType));
        }
        if (skipOnError) {
            filterCondition = filterCondition.and(ctx -> ctx.failure == null);
        } else if (filterCondition == FILTER_CONDITION_ALWAYS_TRUE) {
            filterCondition = null;
        }
        FilterReturnHandler returnHandler = prepareReturnHandler(conversionService, returnType, isResponseFilter, continuationCreator != null, false);
        Executable<T, ?> executable = method;
        return new MethodFilter<>(
            order,
            bean,
            method,
            executable instanceof UnsafeExecutable<T, ?> unsafeExecutable ? unsafeExecutable : null,
            isResponseFilter,
            fulfilled,
            asyncArgBinders,
            filterCondition,
            continuationCreator,
            filtersException,
            returnHandler,
            bean instanceof ConditionalFilter,
            executor,
            isReactive(returnType) || reactiveContinuation,
            isResponseFilter || continuationCreator != null ? -1 : mutableRequestIndex,
            bodyIndexes
        );
    }

    /**
     * The message for a {@code void} filter method with a continuation that produces the response
     * later, the same as the compile-time check of the filter.
     *
     * @param continuationType The simple name of the type the continuation produces
     * @return The message
     */
    private static String voidResultContinuationMessage(String continuationType) {
        return "A filter method with a FilterContinuation<" + continuationType + "<HttpResponse<?>>> must return the response, e.g. as "
            + continuationType + "<HttpResponse<?>>: a void method completes before the downstream produced the response";
    }

    private static int[] append(int[] indexes, int index) {
        int[] result = Arrays.copyOf(indexes, indexes.length + 1);
        result[indexes.length] = index;
        return result;
    }

    @Nullable
    private static <T> Object convertResult(ExecutableMethod<T, ?> method, Argument<?> argument, ArgumentBinder.BindingResult<Object> result) {
        if (argument.getType() == Optional.class && result.getConversionErrors().isEmpty()) {
            // like the argument of a route: a binder may produce the Optional or its value, and
            // a missing or unsatisfied value is an empty Optional
            Object value = result.isSatisfied() ? result.getValue().orElse(null) : null;
            return value instanceof Optional<?> optional ? optional : Optional.ofNullable(value);
        }
        boolean satisfied = result.isSatisfied();
        Optional<Object> value = satisfied ? result.getValue() : Optional.empty();
        if (satisfied && (value.isPresent() || argument.isNullable())) {
            return value.orElse(null);
        } else {
            List<ConversionError> conversionErrors = result.getConversionErrors();
            if (!conversionErrors.isEmpty()) {
                throw new ConversionErrorException(argument, conversionErrors.getFirst());
            } else {
                throw new IllegalArgumentException("Unbindable argument [" + argument + "] to method [" + method.getDescription(true) + "]");
            }
        }
    }

    private static boolean isReactive(Argument<?> continuationReturnType) {
        // Argument.isReactive doesn't work in http-validation, this is a workaround
        return continuationReturnType.isReactive() || continuationReturnType.getType() == Publisher.class;
    }

    private static boolean isExecutionFlow(Argument<?> type) {
        return ExecutionFlow.class.isAssignableFrom(type.getType());
    }

    /**
     * @param type A type
     * @return Whether it is exactly {@link CompletionStage} or {@link CompletableFuture}: a stage
     * continuation yields a {@link CompletableFuture}, which is no other subtype
     */
    private static boolean isStage(Argument<?> type) {
        return type.getType() == CompletionStage.class || type.getType() == CompletableFuture.class;
    }

    private static boolean isResponse(Argument<?> type) {
        return type.getType() == HttpResponse.class || type.getType() == MutableHttpResponse.class;
    }

    @Override
    public boolean isEnabled(HttpRequest<?> request) {
        if (isConditional) {
            return ((ConditionalFilter) bean).isEnabled(request);
        }
        return true;
    }

    @Override
    public boolean isFiltersRequest() {
        return !isResponseFilter;
    }

    @Override
    public boolean isFiltersResponse() {
        return isResponseFilter;
    }

    @Override
    public boolean hasContinuation() {
        return continuationCreator != null;
    }

    @Override
    public ExecutionFlow<FilterContext> processRequestFilter(FilterContext context) {
        if (continuationCreator != null) {
            throw new IllegalStateException("Downstream callback is required for filters with a continuation");
        }
        FilterMethodContext filterMethodContext = new FilterMethodContext(
            context,
            new FilterPropagation(context.propagatedContext()),
            context.request(),
            context.response(),
            null,
            null);
        return filter(context, filterMethodContext, null, false);
    }

    @Override
    public ExecutionFlow<FilterContext> processRequestFilter(FilterContext context,
                                                             Function<FilterContext, ExecutionFlow<FilterContext>> downstream) {
        if (continuationCreator == null) {
            throw new IllegalStateException("Downstream method shouldn't be called when continuation is missing!");
        }
        if (context.reactive() && continuationCreator instanceof StageContinuationCreator) {
            // proceed() of a stage continuation subscribes to the downstream: the method runs when
            // the upstream reactive filter subscribes, so that the downstream filters and the route
            // see the Reactor context of that subscription. Every subscription runs the method
            // with a new continuation
            return ReactiveExecutionFlow.fromPublisher(Mono.deferContextual(contextView ->
                Mono.from(ReactiveExecutionFlow.toPublisher(() -> processRequestFilter(context, downstream, contextView)))
            ));
        }
        return processRequestFilter(context, downstream, null);
    }

    private ExecutionFlow<FilterContext> processRequestFilter(FilterContext context,
                                                              Function<FilterContext, ExecutionFlow<FilterContext>> downstream,
                                                              @Nullable ContextView contextView) {
        FilterPropagation propagation = new FilterPropagation(context.propagatedContext());
        InternalFilterContinuation<?> continuation = createContinuation(downstream, context, propagation);
        if (contextView != null && continuation instanceof CompletionStageContinuationImpl stageContinuation) {
            stageContinuation.upstreamContextView = contextView;
        }
        FilterMethodContext filterMethodContext = new FilterMethodContext(
            context,
            propagation,
            context.request(),
            context.response(),
            null,
            continuation);
        return filter(context, filterMethodContext, null, false);
    }

    @Override
    public ExecutionFlow<FilterContext> processResponseFilter(FilterContext context, @Nullable Throwable exceptionToFilter) {
        if (exceptionToFilter != null && !filtersException) {
            return ExecutionFlow.just(context);
        }
        if (continuationCreator != null) {
            return ExecutionFlow.error(new IllegalStateException("Response filter cannot have a continuation!"));
        }
        FilterMethodContext filterMethodContext = new FilterMethodContext(
            context,
            new FilterPropagation(context.propagatedContext()),
            context.request(),
            context.response(),
            exceptionToFilter,
            null);
        return filter(context, filterMethodContext, null, false);
    }

    @Override
    public int getOrder() {
        return order.getOrder(bean);
    }

    private InternalFilterContinuation<?> createContinuation(Function<FilterContext, ExecutionFlow<FilterContext>> downstream,
                                                             FilterContext filterContext,
                                                             FilterPropagation propagation) {
        return Objects.requireNonNull(continuationCreator, "Continuation creator is required").create(downstream, filterContext, propagation);
    }

    private ExecutionFlow<FilterContext> filter(
        FilterContext filterContext,
        FilterMethodContext methodContext,
        Object @Nullable [] args,
        boolean onExecutor
    ) {
        // this is intentionally one method instead of three nested ones to reduce stacktrace depth
        // and avoid unnecessary propagate calls

        PropagatedContext propagatedContext = filterContext.propagatedContext();
        try {
            if (propagatedContext.isBound()) {
                return doFilter(filterContext, methodContext, args, onExecutor);
            }
            return propagatedContext.propagate(() -> doFilter(filterContext, methodContext, args, onExecutor));
        } catch (Throwable e) {
            return ExecutionFlow.error(e);
        }
    }

    private ExecutionFlow<FilterContext> doFilter(FilterContext filterContext, FilterMethodContext methodContext, Object @Nullable [] args, boolean onExecutor) {
        if (args == null) {
            if (filterCondition != null && !filterCondition.test(methodContext)) {
                return ExecutionFlow.just(filterContext);
            }
            if (asyncArgBinders != null) {
                ExecutionFlow<Object[]> argsFlow = bindArgsAsync(methodContext);
                if (filterContext.reactive()) {
                    // subscribe the downstream in the reactive chain to keep its Reactor context
                    argsFlow = ReactiveExecutionFlow.fromFlow(argsFlow);
                }
                return argsFlow.flatMap(a -> filter(filterContext, methodContext, a, onExecutor));
            } else {
                try {
                    args = bindArgsSync(methodContext);
                } catch (Throwable e) {
                    return ExecutionFlow.error(e);
                }
                ExecutionFlow<Object[]> pending = PendingArgument.await(args);
                if (pending != null) {
                    return pending.flatMap(a -> filter(filterContext, methodContext, a, onExecutor));
                }
            }
        }
        if (!onExecutor && executor != null) {
            Object[] finalArgs = args;
            if (isReactive || filterContext.reactive()) {
                // a reactive flow keeps the Reactor context of the subscriber for the downstream filters and the route
                return ReactiveExecutionFlow.async(executor, () -> filter(filterContext, methodContext, finalArgs, true));
            }
            return ExecutionFlow.async(executor, () -> filter(filterContext, methodContext, finalArgs, true));
        }
        try {
            Object returnValue;
            if (unsafeExecutable != null) {
                returnValue = unsafeExecutable.invokeUnsafe(bean, args);
            } else {
                returnValue = Objects.requireNonNull(method).invoke(bean, args);
            }
            ExecutionFlow<FilterContext> executionFlow = returnHandler.handle(filterContext, returnValue, methodContext.continuation);
            if (bodyIndexes != null) {
                executionFlow = releaseBodies(args, executionFlow);
            }
            if (mutableRequestIndex >= 0) {
                executionFlow = keepChangedUri(filterContext, args[mutableRequestIndex], executionFlow);
            }
            FilterPropagation propagation = methodContext.propagation;
            if (!(executionFlow instanceof ImperativeExecutionFlow<FilterContext>) || propagation.isChanged()) {
                // an asynchronous filter can change the context until its result completes
                return executionFlow.map(propagation::withChanges);
            }
            return executionFlow;
        } catch (Throwable e) {
            if (bodyIndexes != null) {
                return releaseBodies(args, ExecutionFlow.error(e));
            }
            return ExecutionFlow.error(e);
        }
    }

    /**
     * @param argument An argument of a filter method
     * @return Whether it is released when the filter method completed, like the argument of a
     * controller method: an {@link AsyncRequestBody}, {@link FormParts}, a {@link FormPart} or an
     * {@code Optional<FormPart>}
     */
    private static boolean isReleasedBody(Argument<?> argument) {
        Class<?> type = argument.getType();
        if (type == Optional.class) {
            type = argument.getFirstTypeVariable().map(Argument::getType).orElse(null);
            return type == FormPart.class;
        }
        return type == AsyncRequestBody.class || type == FormParts.class || type == FormPart.class;
    }

    /**
     * Release what the reads of the {@link AsyncRequestBody}, {@link FormParts} and
     * {@link FormPart} arguments of the filter method left open, e.g. a read the filter started
     * and did not wait for, when the filter completed: before the filter chain continues, or the
     * response of the filter is written. The reads of a copy of the body are released too. A
     * failure to release fails the filter, see {@link ReleasableRequestBody#releaseAfter}.
     *
     * @param args The arguments of the filter method
     * @param flow The result of the filter
     * @return The result, once the bodies were released
     */
    private ExecutionFlow<FilterContext> releaseBodies(Object[] args, ExecutionFlow<FilterContext> flow) {
        ReleasableRequestBody bodies = null;
        for (int index : Objects.requireNonNull(bodyIndexes)) {
            Object arg = args[index] instanceof Optional<?> optional ? optional.orElse(null) : args[index];
            if (arg instanceof ReleasableRequestBody body) {
                bodies = bodies == null ? body : ReleasableRequestBody.both(bodies, body);
            }
        }
        return bodies == null ? flow : ReleasableRequestBody.releaseAfter(flow, bodies);
    }

    /**
     * A request filter that is given a {@link MutableHttpRequest} while the request is not
     * mutable receives a mutable copy of it, see {@link HttpRequest#mutate()}. The headers of the
     * copy are those of the request, but a new URI is the copy's own: when the filter changes
     * the URI in place and does not return a request, the copy replaces the request, so that
     * the new URI is used, e.g. to match the route after a pre-matching filter. The copy of a
     * server request replaces it as a server request, see {@link MutableServerRequest}, so that the
     * route still reads the bytes of the body. The URI of an asynchronous filter is compared when
     * its result completes. Changes to the parameters or the body of the copy are not kept unless
     * the filter returns the copy.
     *
     * @param filterContext The context the filter ran with
     * @param argument      The mutable request the filter was given
     * @param flow          The result of the filter
     * @return The result, with the changed request if the filter changed the URI in place
     */
    private static ExecutionFlow<FilterContext> keepChangedUri(FilterContext filterContext, @Nullable Object argument, ExecutionFlow<FilterContext> flow) {
        HttpRequest<?> request = filterContext.request();
        if (!(argument instanceof MutableHttpRequest<?> copy) || argument == request) {
            return flow;
        }
        if (flow.tryCompleteValue() != null && !isUriChanged(request, copy)) {
            // a synchronous filter that did not change the URI
            return flow;
        }
        // an asynchronous filter changes the URI until its result completes
        return flow.map(result -> result.request() == request && result.response() == null && isUriChanged(request, copy)
            ? result.withRequest(MutableServerRequest.of(request, copy))
            : result);
    }

    /**
     * Whether the filter changed the URI of the mutable copy of the request.
     *
     * @param request The request
     * @param copy    Its mutable copy
     * @return Whether the URI was changed
     */
    private static boolean isUriChanged(HttpRequest<?> request, MutableHttpRequest<?> copy) {
        return !copy.getUri().equals(request.getUri());
    }

    private Object[] bindArgsSync(FilterMethodContext context) {
        Object[] args = new Object[argBinders.length];
        for (int i = 0; i < args.length; i++) {
            FilterArgBinder binder = argBinders[i];
            if (binder != null) {
                args[i] = binder.bind(context);
            }
        }
        return args;
    }

    private ExecutionFlow<Object[]> bindArgsAsync(FilterMethodContext context) {
        Objects.requireNonNull(asyncArgBinders);
        Object[] args;
        try {
            args = bindArgsSync(context);
        } catch (Throwable e) {
            return ExecutionFlow.error(e);
        }
        ExecutionFlow<Object[]> pending = PendingArgument.await(args);
        ExecutionFlow<Object[]> result = pending == null ? ExecutionFlow.just(args) : pending;
        for (int i = 0; i < asyncArgBinders.length; i++) {
            AsyncFilterArgBinder binder = asyncArgBinders[i];
            if (binder != null) {
                int position = i;
                result = result.flatMap(a -> binder.bind(context).map(arg -> {
                    args[position] = arg;
                    return args;
                }));
            }
        }
        return result.map(o -> args);
    }

    @SuppressWarnings({"java:S3776", "java:S3740"}) // performance
    private static FilterReturnHandler prepareReturnHandler(ConversionService conversionService,
                                                            Argument<?> type,
                                                            boolean isResponseFilter,
                                                            boolean hasContinuation,
                                                            boolean fromOptional) throws IllegalArgumentException {
        if (type.isOptional()) {
            FilterReturnHandler next = prepareReturnHandler(conversionService, type.getWrappedType(), isResponseFilter, hasContinuation, true);
            return (r, o, c) -> next.handle(r, o == null ? null : ((Optional<?>) o).orElse(null), c);
        }
        boolean deferred = isExecutionFlow(type) || isReactive(type) || type.isAsync();
        if (!deferred && type.isVoid()) {
            return voidReturnHandler(hasContinuation);
        }
        boolean nullable = type.isNullable() || fromOptional;
        if (!isResponseFilter) {
            if (type.getType() == HttpRequest.class || type.getType() == MutableHttpRequest.class) {
                if (hasContinuation) {
                    throw new IllegalArgumentException("Filter method that accepts a continuation cannot return an HttpRequest");
                }
                if (nullable) {
                    return FilterReturnHandler.REQUEST_NULLABLE;
                } else {
                    return FilterReturnHandler.REQUEST;
                }
            } else if (type.getType() == HttpResponse.class || type.getType() == MutableHttpResponse.class) {
                if (nullable) {
                    return FilterReturnHandler.FROM_REQUEST_RESPONSE_NULLABLE;
                } else {
                    return FilterReturnHandler.FROM_REQUEST_RESPONSE;
                }
            }
        } else {
            if (hasContinuation) {
                throw new AssertionError();
            }
            if (type.getType() == HttpResponse.class || type.getType() == MutableHttpResponse.class) {
                if (nullable) {
                    return FilterReturnHandler.FROM_RESPONSE_RESPONSE_NULLABLE;
                } else {
                    return FilterReturnHandler.FROM_RESPONSE_RESPONSE;
                }
            }
        }
        if (isExecutionFlow(type)) {
            var next = prepareDeferredReturnHandler(conversionService, type, isResponseFilter, hasContinuation);
            return (context, returnValue, continuation) -> {
                if (returnValue == null) {
                    if (!nullable) {
                        return ExecutionFlow.error(new NullPointerException("Returned flow must not be null, or mark the method as @Nullable"));
                    }
                    return ExecutionFlow.just(afterMethodContext(context, continuation));
                }
                ExecutionFlow<?> flow = (ExecutionFlow<?>) returnValue;
                if (flow instanceof ReactiveExecutionFlow<?> reactiveFlow) {
                    // the same propagation as a returned publisher
                    flow = ReactiveExecutionFlow.fromPublisher(
                        ReactivePropagation.propagate(context.propagatedContext(), reactiveFlow.toPublisher())
                    );
                }
                if (continuation instanceof ResultAwareContinuation<?> resultAwareContinuation) {
                    return ResultAwareContinuation.processResult(resultAwareContinuation, flow);
                }
                // flatMap skips an empty value, an empty flow proceeds with the current context
                return withEmptyResult(flow)
                    .flatMap(v -> v == EMPTY_RESULT ? ExecutionFlow.just(afterMethodContext(context, continuation)) : next.handle(context, v, continuation));
            };
        } else if (isReactive(type)) {
            var next = prepareDeferredReturnHandler(conversionService, type, isResponseFilter, hasContinuation);
            return (context, returnValue, continuation) -> {
                if (returnValue == null && !nullable) {
                    return ExecutionFlow.error(new NullPointerException("Returned publisher must not be null, or mark the method as @Nullable"));
                }
                Publisher<Object> converted = Publishers.convertToPublisher(conversionService, returnValue == null ? Mono.empty() : returnValue);
                if (continuation instanceof ResultAwareContinuation<?> resultAwareContinuation) {
                    return ResultAwareContinuation.processResult(resultAwareContinuation, converted);
                }
                ExecutionFlow<Object> flow;
                if (context.reactive()) {
                    // an upstream filter subscribes to this result in its Reactor chain and may add to the
                    // Reactor context with contextWrite: only a publisher that already holds its result is
                    // unwrapped, anything else stays lazy
                    flow = ReactiveExecutionFlow.fromPublisherImmediate(converted);
                    if (flow == null) {
                        flow = ReactiveExecutionFlow.fromPublisher(ReactivePropagation.propagate(context.propagatedContext(), converted));
                    }
                } else {
                    flow = ReactiveExecutionFlow.fromPublisherEager(converted, context.propagatedContext());
                }
                // flatMap skips an empty value, an empty publisher proceeds with the current context. The flow of
                // a lazy publisher is reactive, where map skips an empty value too
                return withEmptyResult(flow)
                    .flatMap(v -> v == EMPTY_RESULT ? ExecutionFlow.just(afterMethodContext(context, continuation)) : next.handle(context, v, continuation));
            };
        } else if (type.isAsync()) {
            var next = prepareDeferredReturnHandler(conversionService, type, isResponseFilter, hasContinuation);
            return new DelayedFilterReturnHandler(next, nullable) {
                @Override
                @SuppressWarnings("unchecked")
                public ExecutionFlow<FilterContext> handle(FilterContext context, @Nullable Object returnValue, @Nullable InternalFilterContinuation<?> continuation) {
                    if (returnValue != null && continuation instanceof ResultAwareCompletionStageContinuationImpl resultAware) {
                        return resultAware.processResult((CompletionStage<HttpResponse<?>>) returnValue);
                    }
                    return super.handle(context, returnValue, continuation);
                }

                @Override
                protected ExecutionFlow<?> toFlow(FilterContext context, Object returnValue, @Nullable InternalFilterContinuation<?> continuation) {
                    //noinspection unchecked
                    return CompletableFutureExecutionFlow.just(((CompletionStage<Object>) returnValue).toCompletableFuture());
                }
            };
        } else {
            throw new IllegalArgumentException("Unsupported filter return type " + type.getType().getName());
        }
    }

    /**
     * The handler of what a returned flow, publisher or completion stage completes with. Of a
     * {@code CompletionStage<Void>}, a {@code Publisher<Void>}, an {@code ExecutionFlow<Void>} or a
     * {@code Completable} the filter proceeds once it completes, and fails if it fails.
     *
     * @param conversionService The conversion service
     * @param type              The returned type
     * @param isResponseFilter  Whether the filter is a response filter
     * @param hasContinuation   Whether the method accepts a continuation
     * @return The handler
     */
    private static FilterReturnHandler prepareDeferredReturnHandler(ConversionService conversionService,
                                                                    Argument<?> type,
                                                                    boolean isResponseFilter,
                                                                    boolean hasContinuation) {
        if (type.isVoid() || type.getWrappedType().getType() == Void.class) {
            return voidReturnHandler(hasContinuation);
        }
        return prepareReturnHandler(conversionService, type.getWrappedType(), isResponseFilter, hasContinuation, false);
    }

    /**
     * The context a filter method completes, whatever it returns and its continuation yields: with
     * a continuation, the one the continuation has by then. That has the request the filter
     * proceeded with, and the response and the propagated context of the downstream.
     *
     * @param context      The context the filter ran with
     * @param continuation The continuation of the filter method, if it has one
     * @return The context after the filter method
     */
    private static FilterContext afterMethodContext(FilterContext context, @Nullable InternalFilterContinuation<?> continuation) {
        return continuation == null ? context : continuation.afterMethodContext();
    }

    private static FilterReturnHandler voidReturnHandler(boolean hasContinuation) {
        return hasContinuation ? FilterReturnHandler.VOID_WITH_CONTINUATION : FilterReturnHandler.VOID;
    }

    /**
     * The propagated context of a filter method: the one the method can change, and what the
     * downstream was given of it. The changes made since then complete the filter. Without any,
     * the context of the downstream does, which has the earlier ones.
     */
    private static final class FilterPropagation {
        private final PropagatedContext initial;
        private final MutablePropagatedContext mutableContext;
        /**
         * The state of the {@link #mutableContext} that the filter ran, or last proceeded, with.
         */
        @SuppressWarnings("java:S3077") // an immutable context, replaced whole
        private volatile PropagatedContext applied;

        @SuppressWarnings("java:S2637") // applied is initialized below
        private FilterPropagation(PropagatedContext propagatedContext) {
            this.initial = propagatedContext;
            this.mutableContext = MutablePropagatedContext.of(propagatedContext);
            this.applied = propagatedContext;
        }

        /**
         * The context to proceed with: the one the method changed, also before it proceeded an
         * earlier time or, if it never did, the one that is bound where it proceeds.
         *
         * @param context The context of the continuation
         * @return The context for the downstream
         */
        private FilterContext proceed(FilterContext context) {
            applied = current();
            return context.withPropagatedContext(next());
        }

        /**
         * @return The context that {@link #proceed} would give the downstream now
         */
        private PropagatedContext next() {
            PropagatedContext mutated = current();
            return mutated != initial ? mutated : PropagatedContext.find().orElse(initial);
        }

        /**
         * @return Whether the method changed the context since it last proceeded
         */
        private boolean isChanged() {
            return current() != applied;
        }

        /**
         * @param context A context
         * @return The context with the changes the method made since it last proceeded, if any
         */
        private FilterContext withChanges(FilterContext context) {
            PropagatedContext mutated = current();
            return mutated == applied ? context : context.withPropagatedContext(mutated);
        }

        private PropagatedContext current() {
            PropagatedContext current = mutableContext.getContext();
            return current == null ? applied : current;
        }
    }

    private record FilterMethodContext(
        FilterContext filterContext,
        FilterPropagation propagation,
        HttpRequest<?> request,
        @Nullable HttpResponse<?> response,
        @Nullable Throwable failure,
        @Nullable InternalFilterContinuation<?> continuation) {
    }

    private interface FilterArgBinder {
        @Nullable
        Object bind(FilterMethodContext context);
    }

    private interface AsyncFilterArgBinder {
        ExecutionFlow<Object> bind(FilterMethodContext context);
    }

    /**
     * An argument whose binding is pending, e.g. a form that is still read: bound once what the
     * binding waits for completed.
     *
     * @param waitsFor What the binding waits for
     * @param value    The value of the argument, once the binding completed
     */
    private record PendingArgument(ExecutionFlow<?> waitsFor, Supplier<@Nullable Object> value) {

        /**
         * Wait for the pending arguments.
         *
         * @param args The bound arguments
         * @return Completes with the arguments once none is pending, or {@code null} if none is
         */
        static @Nullable ExecutionFlow<Object[]> await(Object[] args) {
            ExecutionFlow<Object[]> result = null;
            for (int i = 0; i < args.length; i++) {
                if (args[i] instanceof PendingArgument pending) {
                    int position = i;
                    ExecutionFlow<Object[]> previous = result == null ? ExecutionFlow.just(args) : result;
                    result = previous.flatMap(a -> pending.waitsFor.then(() -> {
                        a[position] = pending.value.get();
                        return ExecutionFlow.just(a);
                    }));
                }
            }
            return result;
        }
    }

    /**
     * The continuation creator.
     */
    private interface ContinuationCreator {

        InternalFilterContinuation<?> create(Function<FilterContext, ExecutionFlow<FilterContext>> downstream,
                                             FilterContext filterContext,
                                             FilterPropagation propagation);

    }

    /**
     * The creator of a {@link CompletionStageContinuationImpl}, which subscribes to the downstream
     * itself.
     */
    private interface StageContinuationCreator extends ContinuationCreator {
    }

    private interface FilterReturnHandler {
        /**
         * Void method that accepts a continuation.
         */
        FilterReturnHandler VOID_WITH_CONTINUATION = (filterContext, returnValue, continuation) -> ExecutionFlow.just(Objects.requireNonNull(continuation, "Continuation is required").afterMethodContext());
        /**
         * Void method.
         */
        FilterReturnHandler VOID = (filterContext, returnValue, continuation) -> ExecutionFlow.just(filterContext);
        /**
         * Request handler that returns a new request.
         */
        FilterReturnHandler REQUEST = (filterContext, returnValue, continuation) -> ExecutionFlow.just(
            filterContext.withRequest(
                (HttpRequest<?>) Objects.requireNonNull(returnValue, "Returned request must not be null, or mark the method as @Nullable")
            )
        );
        /**
         * Request handler that returns a new request (nullable).
         */
        FilterReturnHandler REQUEST_NULLABLE = (filterContext, returnValue, continuation) -> {
            if (returnValue == null) {
                return ExecutionFlow.just(filterContext);
            }
            return ExecutionFlow.just(
                filterContext.withRequest((HttpRequest<?>) returnValue)
            );
        };
        /**
         * Request handler that returns a response.
         */
        FilterReturnHandler FROM_REQUEST_RESPONSE = (filterContext, returnValue, continuation) -> {
            // cancel request pipeline, move immediately to response handling
            return ExecutionFlow.just(
                afterMethodContext(filterContext, continuation)
                    .withResponse(
                        (HttpResponse<?>) Objects.requireNonNull(returnValue, "Returned response must not be null, or mark the method as @Nullable")
                    )
            );
        };
        /**
         * Request handler that returns a response (nullable).
         */
        FilterReturnHandler FROM_REQUEST_RESPONSE_NULLABLE = (filterContext, returnValue, continuation) -> {
            if (returnValue == null) {
                return ExecutionFlow.just(afterMethodContext(filterContext, continuation));
            }
            // cancel request pipeline, move immediately to response handling
            return ExecutionFlow.just(
                afterMethodContext(filterContext, continuation).withResponse((HttpResponse<?>) returnValue)
            );
        };
        /**
         * Response handler that returns a new response.
         */
        FilterReturnHandler FROM_RESPONSE_RESPONSE = (filterContext, returnValue, continuation) -> {
            // cancel request pipeline, move immediately to response handling
            return ExecutionFlow.just(
                filterContext
                    .withResponse(
                        (HttpResponse<?>) Objects.requireNonNull(returnValue, "Returned response must not be null, or mark the method as @Nullable")
                    )
            );
        };
        /**
         * Response handler that returns a new response (nullable).
         */
        FilterReturnHandler FROM_RESPONSE_RESPONSE_NULLABLE = (filterContext, returnValue, continuation) -> {
            if (returnValue == null) {
                return ExecutionFlow.just(filterContext);
            }
            // cancel request pipeline, move immediately to response handling
            return ExecutionFlow.just(
                filterContext.withResponse((HttpResponse<?>) returnValue)
            );
        };

        @SuppressWarnings("java:S112")
        // internal interface
        ExecutionFlow<FilterContext> handle(FilterContext context,
                                            @Nullable Object returnValue,
                                            @Nullable InternalFilterContinuation<?> passedOnContinuation);
    }

    private abstract static class DelayedFilterReturnHandler implements FilterReturnHandler {
        final FilterReturnHandler next;
        final boolean nullable;

        private DelayedFilterReturnHandler(FilterReturnHandler next, boolean nullable) {
            this.next = next;
            this.nullable = nullable;
        }

        @SuppressWarnings("java:S1452")
        protected abstract ExecutionFlow<?> toFlow(FilterContext context,
                                                   Object returnValue,
                                                   @Nullable InternalFilterContinuation<?> continuation);

        @Override
        public ExecutionFlow<FilterContext> handle(FilterContext context,
                                                   @Nullable Object returnValue,
                                                   @Nullable InternalFilterContinuation<?> continuation) {
            try {
                if (returnValue == null && nullable) {
                    return next.handle(context, null, continuation);
                }

                ExecutionFlow<?> delayedFlow = toFlow(context,
                    Objects.requireNonNull(returnValue, "Returned value must not be null, or mark the method as @Nullable"),
                    continuation
                );
                ImperativeExecutionFlow<?> doneFlow = delayedFlow.tryComplete();
                if (doneFlow != null) {
                    if (doneFlow.getError() != null) {
                        return ExecutionFlow.error(doneFlow.getError());
                    }
                    return next.handle(context, doneFlow.getValue(), continuation);
                } else {
                    // flatMap skips an empty value, a stage completed with null is handled like a returned null
                    return withEmptyResult(delayedFlow).flatMap(v -> {
                        try {
                            return next.handle(context, v == EMPTY_RESULT ? null : v, continuation);
                        } catch (Throwable e) {
                            return ExecutionFlow.error(e);
                        }
                    });
                }
            } catch (Throwable e) {
                return ExecutionFlow.error(e);
            }
        }
    }

    /**
     * The internal filter continuation implementation.
     *
     * @param <R> The response type
     */
    private sealed interface InternalFilterContinuation<R> extends FilterContinuation<R> {

        /**
         * @return The context after the last call of the filter method: with the request it
         * proceeded with and, once the downstream completed, its response and propagated context
         */
        FilterContext afterMethodContext();
    }

    /**
     * The reactive continuation that processes the method return value.
     */
    private static final class ResultAwareReactiveContinuationImpl extends ReactiveContinuationImpl
        implements ResultAwareContinuation<Publisher<HttpResponse<?>>> {

        private ResultAwareReactiveContinuationImpl(Function<FilterContext, ExecutionFlow<FilterContext>> next,
                                                    FilterContext filterContext,
                                                    FilterPropagation propagation) {
            super(next, filterContext, propagation);
        }

        @Override
        public ExecutionFlow<FilterContext> processResult(Publisher<HttpResponse<?>> publisher) {
            // an empty publisher proceeds with the context after the continuation, the downstream response if it was called
            ExecutionFlow<HttpResponse<?>> immediate = ReactiveExecutionFlow.fromPublisherImmediate(publisher);
            if (immediate != null) {
                // Mono.just, Mono.error or the continuation publisher itself: no Reactor chain is needed
                return immediate.map(httpResponse -> httpResponse == null ? filterContext : filterContext.withResponse(httpResponse));
            }
            // a lazy publisher keeps the chain reactive: the Reactor context of an upstream filter has to reach it
            Mono<HttpResponse<?>> mono = Mono.from(ReactivePropagation.propagate(filterContext.propagatedContext(), publisher));
            return ReactiveExecutionFlow.fromPublisher(
                mono
                    .map(httpResponse -> filterContext.withResponse(httpResponse))
                    .switchIfEmpty(Mono.fromSupplier(() -> filterContext))
            );
        }
    }

    /**
     * The execution flow continuation that processes the method return value.
     */
    private static final class ResultAwareExecutionFlowContinuationImpl extends ExecutionFlowContinuationImpl
        implements ResultAwareContinuation<ExecutionFlow<HttpResponse<?>>> {

        private ResultAwareExecutionFlowContinuationImpl(Function<FilterContext, ExecutionFlow<FilterContext>> downstream,
                                                         FilterContext filterContext,
                                                         FilterPropagation propagation) {
            super(downstream, filterContext, propagation);
        }

        @Override
        public ExecutionFlow<FilterContext> processResult(ExecutionFlow<HttpResponse<?>> flow) {
            // an empty flow proceeds with the context after the continuation, the downstream response if it was called
            return withEmptyResult(flow)
                .map(httpResponse -> httpResponse == EMPTY_RESULT ? filterContext : filterContext.withResponse((HttpResponse<?>) httpResponse));
        }
    }

    /**
     * Continuation implementation that yields an {@link ExecutionFlow}. The downstream flow is
     * returned as is, so a reactive downstream stays reactive and keeps the Reactor context.
     */
    private static sealed class ExecutionFlowContinuationImpl implements FilterContinuation<ExecutionFlow<HttpResponse<?>>>,
        InternalFilterContinuation<ExecutionFlow<HttpResponse<?>>> {

        protected FilterContext filterContext;
        private final Function<FilterContext, ExecutionFlow<FilterContext>> downstream;
        private final FilterPropagation propagation;

        private ExecutionFlowContinuationImpl(Function<FilterContext, ExecutionFlow<FilterContext>> downstream,
                                              FilterContext filterContext,
                                              FilterPropagation propagation) {
            this.downstream = downstream;
            this.filterContext = filterContext;
            this.propagation = propagation;
        }

        @Override
        public FilterContinuation<ExecutionFlow<HttpResponse<?>>> request(HttpRequest<?> request) {
            filterContext = filterContext.withRequest(request);
            return this;
        }

        @Override
        public ExecutionFlow<HttpResponse<?>> proceed() {
            filterContext = propagation.proceed(filterContext);
            // the downstream is called on the first use of the flow, reactively if it's converted to a publisher
            return new SubscriberAwareExecutionFlow<>() {
                @Override
                protected ExecutionFlow<HttpResponse<?>> create(boolean reactive) {
                    if (reactive) {
                        filterContext = filterContext.asReactive();
                    }
                    ExecutionFlow<FilterContext> downstreamFlow;
                    try {
                        downstreamFlow = downstream.apply(filterContext);
                    } catch (Exception e) {
                        return ExecutionFlow.error(e);
                    }
                    return downstreamFlow.map(newFilterContext -> {
                        filterContext = newFilterContext;
                        return Objects.requireNonNull(newFilterContext.response(), RESPONSE_MISSING_MESSAGE);
                    });
                }
            };
        }

        @Override
        public FilterContext afterMethodContext() {
            return filterContext;
        }
    }

    /**
     * Continuation implementation that yields a {@link CompletableFuture}, also for a continuation
     * declared with a {@link CompletionStage}. Unlike a flow, a future runs the downstream when
     * {@link #proceed()} is called, which may be called once. The future and the stages derived
     * from it complete with the propagated context of the downstream, and cancelling any of them
     * cancels the downstream.
     */
    private static sealed class CompletionStageContinuationImpl implements FilterContinuation<CompletableFuture<HttpResponse<?>>>,
        InternalFilterContinuation<CompletableFuture<HttpResponse<?>>> {

        protected final AtomicReference<FilterContext> filterContext;
        private final Function<FilterContext, ExecutionFlow<FilterContext>> downstream;
        private final FilterPropagation propagation;
        private final AtomicBoolean proceeded = new AtomicBoolean();
        /**
         * The downstream, once {@link #proceed()} was called.
         */
        private final AtomicReference<@Nullable ExecutionFlow<?>> downstreamFlow = new AtomicReference<>();
        /**
         * The Reactor context of the upstream reactive filter that subscribed to the method, if any.
         */
        @Nullable
        private ContextView upstreamContextView;

        private CompletionStageContinuationImpl(Function<FilterContext, ExecutionFlow<FilterContext>> downstream,
                                                FilterContext filterContext,
                                                FilterPropagation propagation) {
            this.downstream = downstream;
            this.filterContext = new AtomicReference<>(filterContext);
            this.propagation = propagation;
        }

        @Override
        public FilterContinuation<CompletableFuture<HttpResponse<?>>> request(HttpRequest<?> request) {
            filterContext.updateAndGet(context -> context.withRequest(request));
            return this;
        }

        @Override
        public CompletableFuture<HttpResponse<?>> proceed() {
            if (!proceeded.compareAndSet(false, true)) {
                // the downstream filters and the route ran already: running them again would
                // skip the filters, and return the first response
                throw new IllegalStateException("A FilterContinuation<CompletionStage<HttpResponse<?>>> can only proceed once");
            }
            FilterContext context = propagation.proceed(afterMethodContext());
            filterContext.set(context);
            ExecutionFlow<FilterContext> flow;
            try {
                flow = downstream.apply(context);
            } catch (Exception e) {
                return CompletableFuture.failedFuture(e);
            }
            if (upstreamContextView != null && !upstreamContextView.isEmpty() && flow instanceof ReactiveExecutionFlow<FilterContext> reactiveFlow) {
                // the downstream is subscribed to here, not by the upstream reactive filter: it
                // gets the Reactor context of that filter's subscription
                flow = ReactiveExecutionFlow.fromPublisher(Mono.from(reactiveFlow.toPublisher()).contextWrite(downstreamReactorContext(upstreamContextView, context)));
            }
            ExecutionFlow<HttpResponse<?>> responseFlow = flow.map(newFilterContext -> {
                filterContext.set(newFilterContext);
                return Objects.requireNonNull(newFilterContext.response(), RESPONSE_MISSING_MESSAGE);
            });
            downstreamFlow.set(responseFlow);
            DownstreamFuture<HttpResponse<?>> future = new DownstreamFuture<>(responseFlow);
            responseFlow.onComplete((response, error) -> {
                PropagatedContext downstreamContext = afterMethodContext().propagatedContext();
                // the callbacks of the stages run with the context of the downstream
                Runnable complete = () -> {
                    if (error != null) {
                        future.completeExceptionally(error);
                    } else {
                        future.complete(response);
                    }
                };
                if (downstreamContext.isBound()) {
                    complete.run();
                } else {
                    downstreamContext.propagate(complete);
                }
            });
            return future;
        }

        /**
         * The Reactor context of the upstream subscription, with the propagated context and the
         * request this continuation proceeds with: the upstream values are stale once the filter
         * changed them.
         *
         * @param contextView The Reactor context of the upstream subscription
         * @param context     The context the downstream runs with
         * @return The Reactor context of the downstream
         */
        // the deprecated request key is still written by the route executor and read by
        // ServerRequestContext.currentRequest(ContextView): a stale copy has to be replaced
        @SuppressWarnings({"deprecation", "java:S1874"})
        private static Context downstreamReactorContext(ContextView contextView, FilterContext context) {
            Context reactorContext = Context.of(contextView);
            if (contextView.hasKey(ReactorPropagation.PROPAGATED_CONTEXT_REACTOR_CONTEXT_VIEW_KEY)) {
                reactorContext = ReactorPropagation.addPropagatedContext(reactorContext, context.propagatedContext());
            }
            if (contextView.hasKey(ServerRequestContext.KEY)) {
                reactorContext = reactorContext.put(ServerRequestContext.KEY, context.request());
            }
            return reactorContext;
        }

        /**
         * Cancel the downstream, if it runs.
         */
        void cancelDownstream() {
            ExecutionFlow<?> flow = downstreamFlow.get();
            if (flow != null) {
                flow.cancel();
            }
        }

        @Override
        public FilterContext afterMethodContext() {
            return Objects.requireNonNull(filterContext.get());
        }
    }

    /**
     * The stage continuation that processes the stage the method returns: the response
     * completes the context of the continuation, with the request it proceeded with and the
     * context of the downstream, and cancelling the filter cancels the downstream.
     */
    private static final class ResultAwareCompletionStageContinuationImpl extends CompletionStageContinuationImpl {

        private ResultAwareCompletionStageContinuationImpl(Function<FilterContext, ExecutionFlow<FilterContext>> downstream,
                                                           FilterContext filterContext,
                                                           FilterPropagation propagation) {
            super(downstream, filterContext, propagation);
        }

        /**
         * @param stage The stage the filter method returned
         * @return The context after the filter
         */
        public ExecutionFlow<FilterContext> processResult(CompletionStage<HttpResponse<?>> stage) {
            CompletableFuture<HttpResponse<?>> future = stage.toCompletableFuture();
            if (future.isDone()) {
                ImperativeExecutionFlow<HttpResponse<?>> done = Objects.requireNonNull(CompletableFutureExecutionFlow.just(future).tryComplete());
                Throwable error = done.getError();
                if (error != null) {
                    return ExecutionFlow.error(error);
                }
                HttpResponse<?> response = done.getValue();
                FilterContext context = super.afterMethodContext();
                return ExecutionFlow.just(response == null ? context : context.withResponse(response));
            }
            DelayedExecutionFlow<FilterContext> result = DelayedExecutionFlow.create();
            result.onCancel(() -> {
                future.cancel(false);
                cancelDownstream();
            });
            future.whenComplete((response, error) -> {
                if (error != null) {
                    result.completeExceptionally(error instanceof CompletionException && error.getCause() != null ? error.getCause() : error);
                } else {
                    // a stage completed with null proceeds with the context after the continuation
                    FilterContext context = super.afterMethodContext();
                    result.complete(response == null ? context : context.withResponse(response));
                }
            });
            return result;
        }
    }

    /**
     * The future of a stage continuation: cancelling it, or a stage derived from it, cancels the
     * downstream.
     *
     * @param <T> The type of the value
     */
    private static final class DownstreamFuture<T> extends CompletableFuture<T> {
        private final ExecutionFlow<?> downstream;

        DownstreamFuture(ExecutionFlow<?> downstream) {
            this.downstream = downstream;
        }

        @Override
        public <U> CompletableFuture<U> newIncompleteFuture() {
            return new DownstreamFuture<>(downstream);
        }

        @Override
        public boolean completeExceptionally(Throwable error) {
            boolean completed = super.completeExceptionally(error);
            if (completed) {
                downstream.cancel();
            }
            return completed;
        }

        @Override
        public boolean cancel(boolean mayInterruptIfRunning) {
            boolean cancelled = super.cancel(mayInterruptIfRunning);
            if (cancelled) {
                downstream.cancel();
            }
            return cancelled;
        }
    }

    /**
     * Continuation implementation that yields a reactive type.<br>
     * This class implements a bunch of interfaces that it would otherwise have to create lambdas
     * for.
     */
    private static sealed class ReactiveContinuationImpl implements FilterContinuation<Publisher<HttpResponse<?>>>,
        InternalFilterContinuation<Publisher<HttpResponse<?>>> {

        protected FilterContext filterContext;
        private final Function<FilterContext, ExecutionFlow<FilterContext>> downstream;
        private final FilterPropagation propagation;

        private ReactiveContinuationImpl(Function<FilterContext, ExecutionFlow<FilterContext>> downstream,
                                         FilterContext filterContext,
                                         FilterPropagation propagation) {
            this.downstream = downstream;
            this.filterContext = filterContext;
            this.propagation = propagation;
        }

        @Override
        public FilterContinuation<Publisher<HttpResponse<?>>> request(HttpRequest<?> request) {
            // keep this continuation, the method result is processed with its context
            filterContext = filterContext.withRequest(request);
            return this;
        }

        @Override
        public Publisher<HttpResponse<?>> proceed() {
            filterContext = propagation.proceed(filterContext).asReactive();
            return ReactiveExecutionFlow.toPublisher(
                downstream.apply(filterContext).<HttpResponse<?>>map(newFilterContext -> {
                    filterContext = newFilterContext;
                    return Objects.requireNonNull(newFilterContext.response(), RESPONSE_MISSING_MESSAGE);
                })
            );
        }

        @Override
        public FilterContext afterMethodContext() {
            return filterContext;
        }
    }

    /**
     * The internal continuation that processes the method result.
     *
     * @param <T> The continuation result.
     */
    private sealed interface ResultAwareContinuation<T> extends InternalFilterContinuation<T> {

        ExecutionFlow<FilterContext> processResult(T result);

        /**
         * Process the result of a filter method whose declared return type matches the
         * continuation: a returned flow for a flow continuation, a publisher for a reactive one.
         *
         * @param continuation The continuation
         * @param result       The result of the filter method
         * @return The filter context once the result completes
         */
        @SuppressWarnings("unchecked")
        static ExecutionFlow<FilterContext> processResult(ResultAwareContinuation<?> continuation, Object result) {
            return ((ResultAwareContinuation<Object>) continuation).processResult(result);
        }

    }

    /**
     * Implementation of {@link FilterContinuation} for blocking calls.
     */
    @SuppressWarnings("java:S112") // framework code
    private static final class BlockingContinuationImpl implements FilterContinuation<HttpResponse<?>>, InternalFilterContinuation<HttpResponse<?>> {

        private final Function<FilterContext, ExecutionFlow<FilterContext>> downstream;
        private FilterContext filterContext;
        private final FilterPropagation propagation;
        /**
         * The context after the last call, shared with the continuations {@link #request} returns:
         * the filter method proceeds with one of those, and its result is processed with this one.
         */
        private final AtomicReference<FilterContext> lastContext;
        /**
         * The propagated context this continuation last took for the downstream, from the filter
         * method or the scope it proceeded in.
         */
        private PropagatedContext given;

        private BlockingContinuationImpl(Function<FilterContext, ExecutionFlow<FilterContext>> downstream,
                                         FilterContext filterContext,
                                         FilterPropagation propagation) {
            this(downstream, filterContext, propagation, new AtomicReference<>(filterContext), propagation.initial);
        }

        private BlockingContinuationImpl(Function<FilterContext, ExecutionFlow<FilterContext>> downstream,
                                         FilterContext filterContext,
                                         FilterPropagation propagation,
                                         AtomicReference<FilterContext> lastContext,
                                         PropagatedContext given) {
            this.downstream = downstream;
            this.filterContext = filterContext;
            this.propagation = propagation;
            this.lastContext = lastContext;
            this.given = given;
        }

        @Override
        public FilterContinuation<HttpResponse<?>> request(HttpRequest<?> request) {
            filterContext = filterContext.withRequest(request);
            updatePropagatedContext();
            lastContext.set(filterContext);
            return new BlockingContinuationImpl(downstream, filterContext, propagation, lastContext, given);
        }

        private void updatePropagatedContext() {
            filterContext = propagation.proceed(filterContext);
            given = filterContext.propagatedContext();
        }

        @Override
        public HttpResponse<?> proceed() {
            if (Thread.currentThread() instanceof NonBlocking) {
                throw new IllegalStateException("Cannot use blocking continuation on non-blocking thread. Please mark the filter to run on another thread with @ExecuteOn, or use a reactive continuation.");
            }

            PropagatedContext next = propagation.next();
            if (next != given && next != propagation.initial) {
                // changed, or bound by the filter method, since request() or without a call of it.
                // Otherwise, the context has what request(), or an earlier downstream, gave it
                updatePropagatedContext();
            }
            lastContext.set(filterContext);
            boolean interrupted = false;
            while (true) {
                try {
                    filterContext = downstream.apply(filterContext).toCompletableFuture().get();
                    lastContext.set(filterContext);
                    if (interrupted) {
                        Thread.currentThread().interrupt();
                    }
                    return Objects.requireNonNull(filterContext.response(), RESPONSE_MISSING_MESSAGE);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    interrupted = true;
                } catch (ExecutionException e) {
                    Throwable cause = e.getCause();
                    if (cause instanceof RuntimeException re) {
                        throw re;
                    } else {
                        throw new RuntimeException(cause);
                    }
                }
            }
        }

        @Override
        public FilterContext afterMethodContext() {
            return Objects.requireNonNull(lastContext.get());
        }
    }

}
