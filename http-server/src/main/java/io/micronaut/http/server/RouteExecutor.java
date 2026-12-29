/*
 * Copyright 2017-2021 original authors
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
package io.micronaut.http.server;

import io.micronaut.context.BeanContext;
import io.micronaut.context.exceptions.BeanCreationException;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.async.publisher.Publishers;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.convert.exceptions.ConversionErrorException;
import io.micronaut.core.execution.ExecutionFlow;
import io.micronaut.core.io.buffer.ReferenceCounted;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.core.type.Argument;
import io.micronaut.core.type.ReturnType;
import io.micronaut.core.util.StringUtils;
import io.micronaut.core.util.SupplierUtil;
import io.micronaut.http.BasicHttpAttributes;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpMethod;
import io.micronaut.http.HttpParameters;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpRequestWrapper;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.MutableHttpHeaders;
import io.micronaut.http.PathVariables;
import io.micronaut.http.bind.RequestBinderRegistry;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.body.BodyElements;
import io.micronaut.http.body.MessageBodyHandlerRegistry;
import io.micronaut.http.body.MessageBodyWriter;
import io.micronaut.http.body.ReleasableRequestBody;
import io.micronaut.http.body.stream.BaseSharedBuffer;
import io.micronaut.http.body.stream.ReleasingBodyElements;
import io.micronaut.http.codec.CodecException;
import io.micronaut.http.context.ServerHttpRequestContext;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.http.server.binding.RequestArgumentSatisfier;
import io.micronaut.http.server.binding.UnconsumedArgumentRelease;
import io.micronaut.http.server.exceptions.response.ErrorContext;
import io.micronaut.http.server.exceptions.response.ErrorResponseProcessor;
import io.micronaut.http.server.multipart.FormFactory;
import io.micronaut.http.server.multipart.FormRouteCompleter;
import io.micronaut.http.server.stream.ResponseStreams;
import io.micronaut.http.server.util.HttpDateHeader;
import io.micronaut.inject.BeanType;
import io.micronaut.inject.MethodReference;
import io.micronaut.context.propagation.instrument.execution.ContextPropagatingExecutorService;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.executor.ExecutorSelector;
import io.micronaut.web.router.AcceptedMediaTypes;
import io.micronaut.web.router.DefaultRouteInfo;
import io.micronaut.web.router.DefaultUrlRouteInfo;
import io.micronaut.web.router.GroupErrorRoutes;
import io.micronaut.web.router.MethodBasedRouteInfo;
import io.micronaut.web.router.RouteAttributes;
import io.micronaut.web.router.RouteInfo;
import io.micronaut.web.router.RouteLocator;
import io.micronaut.web.router.RouteMatch;
import io.micronaut.web.router.Router;
import io.micronaut.web.router.UriRouteInfo;
import io.micronaut.web.router.UriRouteMatch;
import io.micronaut.web.router.builder.HandlerMethod;
import io.micronaut.web.router.resource.StaticResourceResolver;
import io.micronaut.web.router.exceptions.UnsatisfiedRouteException;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;
import reactor.util.context.ContextView;

import java.io.IOException;
import java.nio.channels.ClosedChannelException;
import java.util.Collection;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.regex.Pattern;


/**
 * A class responsible for executing routes.
 *
 * @author James Kleeh
 * @since 3.0.0
 */
@Singleton
public final class RouteExecutor {

    private static final Logger LOG = LoggerFactory.getLogger(RouteExecutor.class);
    private static final long CANCELLATION_FALLBACK_DELAY_MILLIS = 1000;
    /**
     * Also present in netty RoutingInBoundHandler.
     */
    private static final Pattern IGNORABLE_ERROR_MESSAGE = Pattern.compile(
        "^.*(?:connection (?:reset|closed|abort|broken)|broken pipe).*$", Pattern.CASE_INSENSITIVE);

    final Router router;
    final BeanContext beanContext;
    final RequestArgumentSatisfier requestArgumentSatisfier;
    final HttpServerConfiguration serverConfiguration;
    final boolean multipartEnabled;
    final ErrorResponseProcessor<?> errorResponseProcessor;
    /**
     * Whether the Reactor context of the subscriber has to reach suspended routes as a {@code ReactorContext}.
     */
    final boolean suspendedRoutesNeedReactorContext;
    final ConversionService conversionService;
    /**
     * Whether every route is executed by the compatibility execution instead of the execution
     * prepared for it: a switch for the tests that compare both, not a configuration.
     */
    boolean forceCompatibility;
    private final ExecutorSelector executorSelector;
    private final Optional<CoroutineHelper> coroutineHelper;
    /**
     * The executor that may block, which closes the elements of a response body that would be
     * closed on an event loop.
     */
    private final Supplier<@Nullable ExecutorService> blockingExecutor;
    /**
     * Chooses a route by the body of a request, {@code null} if no route has body conditions.
     */
    private final @Nullable BodyRouteSelector bodyRouteSelector;
    /**
     * Adapts the result of any route, reading the route every time, e.g. of an exception handler.
     */
    private final RouteResult dynamicResult;
    /**
     * The resolver of the configured static resources, if there is one, set before
     * {@link #staticResourceResolverFound}.
     */
    private volatile @Nullable StaticResourceResolver staticResourceResolver; // NOSONAR java:S3077 a thread-safe singleton bean, published once
    /**
     * Whether the resolver was looked up.
     */
    private volatile boolean staticResourceResolverFound;
    /**
     * Executes any route, reading the route on every request, e.g. a route of a custom router.
     */
    private final RouteExecution compatibility;

    /**
     * Default constructor.
     *
     * @param router                   The router
     * @param beanContext              The bean context
     * @param requestArgumentSatisfier The request argument satisfier
     * @param serverConfiguration      The server configuration
     * @param errorResponseProcessor   The error response processor
     * @param executorSelector         The executor selector
     */
    public RouteExecutor(Router router,
                         BeanContext beanContext,
                         RequestArgumentSatisfier requestArgumentSatisfier,
                         HttpServerConfiguration serverConfiguration,
                         ErrorResponseProcessor<?> errorResponseProcessor,
                         ExecutorSelector executorSelector) {
        this.router = router;
        this.beanContext = beanContext;
        this.requestArgumentSatisfier = requestArgumentSatisfier;
        this.serverConfiguration = serverConfiguration;
        Optional<Boolean> isMultiPartEnabled = serverConfiguration.getMultipart().getEnabled();
        this.multipartEnabled = isMultiPartEnabled.isEmpty() || isMultiPartEnabled.get();
        this.errorResponseProcessor = errorResponseProcessor;
        this.executorSelector = executorSelector;
        this.coroutineHelper = beanContext.findBean(CoroutineHelper.class);
        this.suspendedRoutesNeedReactorContext = coroutineHelper.isPresent() && coroutineHelper.get().isReactorContextPropagated();
        this.conversionService = beanContext.getConversionService();
        this.blockingExecutor = SupplierUtil.memoized(() -> executorSelector.select(TaskExecutors.BLOCKING).orElse(null));
        if (router.hasBodyConditions()) {
            // a body condition reads at most what the server may buffer
            BodyRouteSelector.checkMaxBytes(router, serverConfiguration.getMaxRequestBufferSize());
            this.bodyRouteSelector = new BodyRouteSelector(serverConfiguration, beanContext.getBean(MessageBodyHandlerRegistry.class),
                requestArgumentSatisfier.getBinderRegistry(), conversionService);
        } else {
            this.bodyRouteSelector = null;
        }
        this.dynamicResult = RouteResult.dynamic(this);
        this.compatibility = RouteExecution.compatibility(this);
    }

    /**
     * @return The router
     */
    public Router getRouter() {
        return router;
    }

    /**
     * @return The request argument satisfier
     */
    @Internal
    public RequestArgumentSatisfier getRequestArgumentSatisfier() {
        return requestArgumentSatisfier;
    }

    /**
     * @return The error response processor
     */
    public ErrorResponseProcessor<?> getErrorResponseProcessor() {
        return errorResponseProcessor;
    }

    /**
     * @return The executor selector
     */
    public ExecutorSelector getExecutorSelector() {
        return executorSelector;
    }

    /**
     * @return The kotlin coroutine helper
     */
    public Optional<CoroutineHelper> getCoroutineHelper() {
        return coroutineHelper;
    }

    @Nullable
    UriRouteMatch<Object, Object> findRouteMatch(HttpRequest<?> httpRequest) {
        return router.findClosest(httpRequest);
    }

    /**
     * @return The step that chooses a route by the body of a request
     */
    BodyRouteSelector bodyRouteSelector() {
        return Objects.requireNonNull(bodyRouteSelector, "No route has body conditions");
    }

    static void setRouteAttributes(HttpRequest<?> request, UriRouteMatch<Object, Object> route) {
        setRouteAttributes(request, (RouteMatch<?>) route);
        // a located route has the template under the prefixes of its locator routes
        BasicHttpAttributes.setUriTemplate(request, RouteLocator.uriTemplate(route));
    }

    static void setRouteAttributes(HttpRequest<?> request, RouteMatch<?> route) {
        RouteAttributes.setRouteMatch(request, route);
        RouteAttributes.setRouteInfo(request, route.getRouteInfo());
    }

    /**
     * Report the failure to the server request, also through the wrappers of the filters.
     */
    private static void recordResponseFailure(HttpRequest<?> httpRequest, Throwable cause) {
        HttpRequest<?> current = httpRequest;
        while (true) {
            if (current instanceof ResponseFailureRecorder recorder) {
                recorder.responseFailed(cause);
                return;
            }
            if (current instanceof HttpRequestWrapper<?> wrapper) {
                current = wrapper.getDelegate();
            } else {
                return;
            }
        }
    }

    /**
     * Creates a default error response. Should be used when a response could not be retrieved
     * from any other method.
     *
     * @param httpRequest The request that case the exception
     * @param cause       The exception that occurred
     * @return A response to represent the exception
     */
    public MutableHttpResponse<?> createDefaultErrorResponse(HttpRequest<?> httpRequest,
                                                             Throwable cause) {
        recordResponseFailure(httpRequest, cause);
        logException(cause);
        MutableHttpResponse<?> mutableHttpResponse = HttpResponse.serverError();
        RouteAttributes.setException(mutableHttpResponse, cause);
        RouteAttributes.setRouteInfo(mutableHttpResponse, new DefaultRouteInfo<>(
                ReturnType.of(MutableHttpResponse.class, Argument.OBJECT_ARGUMENT),
                Object.class,
                true,
                false));
        try {
            mutableHttpResponse = errorResponseProcessor.processResponse(
                ErrorContext.builder(httpRequest)
                    .cause(cause)
                    .exceptionMessage(cause.getMessage())
                    .errorMessage(shouldIncludeErrorResponseMessage(httpRequest)
                        ? "Internal Server Error: " + cause.getMessage()
                        : "Internal Server Error")
                    .build(), mutableHttpResponse);
        } catch (Exception e) {
            logException(e);
        }
        applyConfiguredHeaders(mutableHttpResponse.getHeaders());
        if (mutableHttpResponse.getContentType().isEmpty() && httpRequest.getMethod() != HttpMethod.HEAD) {
            return mutableHttpResponse.contentType(MediaType.APPLICATION_JSON_TYPE);
        }
        return mutableHttpResponse;
    }

    private boolean shouldIncludeErrorResponseMessage(HttpRequest<?> httpRequest) {
        return switch (serverConfiguration.getErrorResponseIncludeMessage()) {
            case NEVER -> false;
            case ALWAYS -> true;
            case ON_PARAM -> {
                HttpParameters parameters = httpRequest.getParameters();
                yield parameters.names().contains("message") && !StringUtils.FALSE.equalsIgnoreCase(parameters.get("message"));
            }
        };
    }

    /**
     * @param request    The request
     * @param finalRoute The route
     * @return The default content type declared on the route
     */
    public MediaType resolveDefaultResponseContentType(@Nullable HttpRequest<?> request, RouteInfo<?> finalRoute) {
        if (request != null && finalRoute instanceof DefaultUrlRouteInfo<?, ?> uriRoute && uriRoute.hasRouteMatchSelector()) {
            // the media type the route selector of the kind of the template of the route negotiated
            MediaType selected = selectedMediaType(request);
            if (selected != null) {
                return selected;
            }
        }
        final List<MediaType> producesList = finalRoute.getProduces();
        Collection<MediaType> accepted = request != null ? request.accept() : List.of();
        if (AcceptedMediaTypes.hasRejected(accepted)) {
            // an accepted type of the quality 0 is not acceptable, RFC 9110 12.4.2
            return acceptableResponseContentType(finalRoute, producesList, accepted);
        }
        if (request != null) {
            final Iterator<MediaType> i = accepted.iterator();
            if (i.hasNext()) {
                final MediaType mt = i.next();
                if (producesList.contains(mt)) {
                    return MediaType.ALL_TYPE.equals(mt) ? MediaType.APPLICATION_JSON_TYPE : mt;
                }
            }
        }

        MediaType defaultResponseMediaType;
        final Iterator<MediaType> produces = producesList.iterator();
        if (produces.hasNext()) {
            defaultResponseMediaType = produces.next();
        } else {
            defaultResponseMediaType = MediaType.APPLICATION_JSON_TYPE;
        }
        return MediaType.ALL_TYPE.equals(defaultResponseMediaType) ? MediaType.APPLICATION_JSON_TYPE : defaultResponseMediaType;
    }

    /**
     * @param finalRoute   The route
     * @param producesList The types the route produces
     * @param accepted     The accepted types, some of the quality 0
     * @return The negotiated type, else, when no type is acceptable, which routing excludes for the
     * routes of a request (an error route answers anyway), the first produced type
     */
    private static MediaType acceptableResponseContentType(RouteInfo<?> finalRoute, List<MediaType> producesList, Collection<MediaType> accepted) {
        List<MediaType> produces = producesList.isEmpty() ? List.of(MediaType.APPLICATION_JSON_TYPE) : producesList;
        MediaType negotiated = AcceptedMediaTypes.negotiate(produces, finalRoute.producesAll(), accepted);
        if (negotiated != null) {
            return negotiated;
        }
        MediaType first = produces.get(0);
        return MediaType.ALL_TYPE.equals(first) ? MediaType.APPLICATION_JSON_TYPE : first;
    }

    /**
     * The acceptable response types of a request with accepted types of the quality {@code 0}, in
     * the order of the negotiation: the first is {@link #resolveDefaultResponseContentType}, the
     * others are the alternatives when the body cannot be written in it.
     *
     * @param request    The request
     * @param finalRoute The route
     * @return The acceptable types, empty when none is acceptable, or {@code null} when the
     * request has no rejected type or a route selector negotiated the type
     */
    @Nullable List<MediaType> acceptableResponseContentTypes(HttpRequest<?> request, RouteInfo<?> finalRoute) {
        Collection<MediaType> accepted = request.accept();
        if (!AcceptedMediaTypes.hasRejected(accepted)
            || finalRoute instanceof DefaultUrlRouteInfo<?, ?> uriRoute && uriRoute.hasRouteMatchSelector() && selectedMediaType(request) != null) {
            return null;
        }
        List<MediaType> producesList = finalRoute.getProduces();
        List<MediaType> produces = producesList.isEmpty() ? List.of(MediaType.APPLICATION_JSON_TYPE) : producesList;
        return AcceptedMediaTypes.negotiateAll(produces, finalRoute.producesAll(), accepted);
    }

    private static @Nullable MediaType selectedMediaType(HttpRequest<?> request) {
        RouteMatch<?> match = RouteAttributes.getRouteMatch(request).orElse(null);
        return match instanceof UriRouteMatch<?, ?> uriMatch ? uriMatch.getSelectedMediaType().orElse(null) : null;
    }

    void logException(Throwable cause) {
        //handling connection reset by peer exceptions
        if (isIgnorable(cause)) {
            logIgnoredException(cause);
        } else {
            if (LOG.isErrorEnabled()) {
                LOG.error("Unexpected error occurred: {}", cause.getMessage(), cause);
            }
        }
    }

    static boolean isIgnorable(Throwable cause) {
        if (cause instanceof ClosedChannelException || cause instanceof BaseSharedBuffer.IncorrectContentLengthException
            || RouteLocator.isAbandonment(cause) || BodyRouteSelector.isAbandonment(cause)) {
            // the client went away, e.g. before a route locator located its target or the body conditions were decided
            return true;
        }
        String message = cause.getMessage();
        return cause instanceof IOException && message != null && IGNORABLE_ERROR_MESSAGE.matcher(message).matches();
    }

    static void logIgnoredException(Throwable cause) {
        if (LOG.isDebugEnabled()) {
            LOG.debug("Swallowed an IOException caused by client connectivity: {}", cause.getMessage(), cause);
        }
    }

    @Nullable
    RouteMatch<?> findErrorRoute(Throwable cause,
                                 @Nullable Class<?> declaringType,
                                 HttpRequest<?> httpRequest) {
        RouteMatch<?> errorRoute = null;
        if (cause instanceof BeanCreationException beanCreationException && declaringType != null) {
            // If the controller could not be instantiated, don't look for a local error route
            Optional<Class<?>> rootBeanType = beanCreationException.getRootBeanType().map(BeanType::getBeanType);
            if (rootBeanType.isPresent() && declaringType == rootBeanType.get()) {
                if (LOG.isDebugEnabled()) {
                    LOG.debug("Failed to instantiate [{}]. Skipping lookup of a local error route", declaringType.getName());
                }
                declaringType = null;
            }
        }

        // First try to find an error route by the exception
        if (declaringType != null) {
            // handle error with a method that is non-global with exception
            errorRoute = router.findErrorRoute(declaringType, cause, httpRequest).orElse(null);
        }
        RouteInfo<?> failedRoute = null;
        if (errorRoute == null) {
            // handle error with an error route of the groups of the handler route, innermost first
            failedRoute = RouteAttributes.getRouteInfo(httpRequest).orElse(null);
            errorRoute = GroupErrorRoutes.findErrorRoute(httpRequest, failedRoute, cause);
        }
        if (errorRoute == null) {
            // handle error with a method that is global with exception
            errorRoute = router.findErrorRoute(cause, httpRequest).orElse(null);
        }

        if (errorRoute == null) {
            // Second try is by status route if the status is known
            HttpStatus errorStatus = null;
            if (cause instanceof UnsatisfiedRouteException || cause instanceof CodecException) {
                // when arguments do not match, then there is UnsatisfiedRouteException, we can handle this with a routed bad request
                // or when incoming request body is not in the expected format
                errorStatus = HttpStatus.BAD_REQUEST;
            } else if (cause instanceof HttpStatusException statusException) {
                errorStatus = statusException.getStatus();
            }

            if (errorStatus != null) {
                if (declaringType != null) {
                    // handle error with a method that is non-global with bad request
                    errorRoute = router.findStatusRoute(declaringType, errorStatus, httpRequest).orElse(null);
                }
                if (errorRoute == null) {
                    // handle error with a status route of the groups of the handler route
                    errorRoute = GroupErrorRoutes.findStatusRoute(httpRequest, failedRoute, errorStatus.getCode(), cause);
                }
                if (errorRoute == null) {
                    // handle error with a method that is global with bad request
                    errorRoute = router.findStatusRoute(errorStatus, httpRequest).orElse(null);
                }
            }
        }

        if (errorRoute != null) {
            if (LOG.isDebugEnabled()) {
                LOG.debug("Found matching exception handler for exception [{}]: {}", cause.getMessage(), errorRoute);
            }
            setRouteAttributes(httpRequest, errorRoute);
            requestArgumentSatisfier.fulfillArgumentRequirementsBeforeFilters(errorRoute, httpRequest);
        }

        return errorRoute;
    }

    @Nullable
    RouteMatch<Object> findStatusRoute(HttpRequest<?> incomingRequest, int status, RouteInfo<?> finalRoute) {
        Class<?> declaringType = finalRoute.getDeclaringType();
        // handle re-mapping of errors
        RouteMatch<Object> statusRoute = null;
        // if declaringType is not null, this means it's a locally marked method handler
        if (declaringType != null) {
            statusRoute = router.<Object>findStatusRoute(declaringType, status, incomingRequest).orElse(null);
            if (statusRoute == null) {
                // a status route of the groups of the handler route, innermost first
                statusRoute = GroupErrorRoutes.findStatusRoute(incomingRequest, finalRoute, status);
            }
            if (statusRoute == null) {
                statusRoute = router.<Object>findStatusRoute(status, incomingRequest).orElse(null);
            }
        }
        return statusRoute;
    }

    @Nullable
    ExecutorService findExecutor(RouteInfo<?> routeInfo) {
        // Select the most appropriate Executor
        ExecutorService executor;
        if (routeInfo instanceof MethodReference<?, ?> methodReference) {
            executor = executorSelector.select(methodReference, serverConfiguration.getThreadSelection()).orElse(null);
        } else if (routeInfo instanceof MethodBasedRouteInfo<?, ?> methodBasedRouteInfo) {
            executor = executorSelector.select(methodBasedRouteInfo.getTargetMethod().getExecutableMethod(), serverConfiguration.getThreadSelection()).orElse(null);
        } else {
            executor = null;
        }
        return executor;
    }

    /**
     * The executor a streamed body of a route is subscribed to and observed on: the executor of
     * a URI route, which its invocation runs on, with the settings of the route and of its
     * groups, e.g. {@code executeOn(...)}, or, for another route, e.g. an error route, the
     * executor selected for its method.
     *
     * @param routeInfo The route
     * @return The executor, or {@code null}
     */
    @Nullable ExecutorService streamExecutor(RouteInfo<?> routeInfo) {
        if (routeInfo instanceof UriRouteInfo<?, ?>) {
            return routeInfo.getExecutor(serverConfiguration.getThreadSelection());
        }
        return findExecutor(routeInfo);
    }

    <T> Flux<T> applyExecutorToPublisher(Publisher<T> publisher, @Nullable ExecutorService executor, PropagatedContext propagatedContext) {
        if (executor == null) {
            return Flux.from(publisher).subscribeOn(Schedulers.fromExecutor(command -> propagatedContext.wrap(command).run()));
        }
        // the context is bound around each task: this avoids wrapping the executor service and
        // initializing a delegating scheduler for every request
        ExecutorService target = ContextPropagatingExecutorService.unwrap(executor).orElse(executor);
        final Scheduler scheduler = Schedulers.fromExecutor(command -> target.execute(propagatedContext.wrap(command)));
        return Flux.from(publisher)
            .subscribeOn(scheduler)
            // the server cancels on the event loop when the client disconnects, and the cancellation runs code of
            // the route, e.g. a doFinally, that may block
            .cancelOn(Schedulers.fromExecutor(command -> executeCancellation(target, Schedulers.boundedElastic(), propagatedContext.wrap(command))))
            .publishOn(scheduler);
    }

    /**
     * Run the cancellation of a publisher of a route once, on the executor of the route. If the executor rejects it,
     * or has no free thread for it in time, it runs on the fallback scheduler instead: the threads of a bounded
     * executor may all be held by publishers that only return once they are cancelled. If neither accepts it, it runs
     * on the calling thread, as a lost cancellation would leak what the publisher holds.
     *
     * @param executor     The executor of the route
     * @param fallback     The scheduler to fall back to
     * @param cancellation The cancellation
     */
    static void executeCancellation(Executor executor, Scheduler fallback, Runnable cancellation) {
        AtomicBoolean started = new AtomicBoolean();
        Runnable once = () -> {
            if (started.compareAndSet(false, true)) {
                cancellation.run();
            }
        };
        Disposable timer = null;
        try {
            timer = fallback.schedule(once, CANCELLATION_FALLBACK_DELAY_MILLIS, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException e) {
            LOG.debug("The fallback scheduler rejected the cancellation of a response", e);
        }
        Disposable acceptedTimer = timer;
        try {
            executor.execute(() -> {
                if (started.compareAndSet(false, true)) {
                    // only once the timer can't be running the cancellation: disposing it would interrupt that
                    if (acceptedTimer != null) {
                        acceptedTimer.dispose();
                    }
                    cancellation.run();
                }
            });
        } catch (RejectedExecutionException e) {
            // else the timer runs it
            if (acceptedTimer == null) {
                once.run();
            }
        }
    }

    ExecutionFlow<HttpResponse<?>> callRoute(PropagatedContext propagatedContext, RouteMatch<?> routeMatch, HttpRequest<?> request) {
        ExecutionFlow<HttpResponse<?>> flow;
        try {
            flow = execution(routeMatch.getRouteInfo()).execute(propagatedContext, routeMatch, request);
        } catch (RuntimeException e) {
            // e.g. the executor the route names is not configured, or it rejected the route: the
            // route never runs, so it can't consume a streaming body argument
            BasicHttpAttributes.discardUnconsumedBodies(request);
            throw e;
        }
        return flow.onErrorResume(e -> {
            if (e instanceof RejectedExecutionException) {
                // the route never runs, so it can't consume a streaming body argument
                BasicHttpAttributes.discardUnconsumedBodies(request);
            }
            return ExecutionFlow.error(e);
        });
    }

    /**
     * The execution of a route: prepared once for a route of the router, and kept by the route,
     * which lives as long as its router or its route table, so this executor holds no route. A
     * custom route, which cannot keep it, is executed by the compatibility execution.
     *
     * @param routeInfo The route, with its effective settings
     * @return The execution
     */
    RouteExecution execution(RouteInfo<?> routeInfo) {
        if (forceCompatibility || !(routeInfo instanceof DefaultRouteInfo<?> route)) {
            return compatibility;
        }
        Object prepared = route.findPreparedExecution(this);
        if (prepared != null) {
            return (RouteExecution) prepared;
        }
        RouteExecution execution;
        try {
            execution = RouteExecution.prepare(this, routeInfo);
            execution.fulfillsDirectly = fulfillsDirectly(routeInfo);
        } catch (RuntimeException e) {
            // the route is executed like before, which fails the way it did for this request, and
            // a failed preparation is not kept: the route is prepared again by the next request
            return compatibility;
        }
        route.prepareExecution(this, execution);
        return execution;
    }

    /**
     * Whether the arguments of a route are fulfilled without its binders: a route to a handler
     * function whose arguments are the request as is, see
     * {@link RequestBinderRegistry#bindsRequestAsIs}, and the path variables. A registry that
     * binds the request otherwise, e.g. a replaced one, binds it.
     *
     * @param routeInfo The route
     * @return Whether the route binds nothing
     */
    private boolean fulfillsDirectly(RouteInfo<?> routeInfo) {
        if (!(routeInfo instanceof MethodBasedRouteInfo<?, ?> route) || !(route.getTargetMethod() instanceof HandlerMethod<?> handler)) {
            return false;
        }
        RequestBinderRegistry registry = requestArgumentSatisfier.getBinderRegistry();
        for (Argument<?> argument : handler.getArguments()) {
            if (argument.getType() != PathVariables.class && !registry.bindsRequestAsIs(argument)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Execute a route on the current thread and adapt its result.
     *
     * @param propagatedContext The propagated context
     * @param routeMatch        The route match
     * @param httpRequest       The request
     * @param isKotlinCoroutine Whether the route is a suspend function
     * @param contextView       The Reactor context of a suspend function, or {@code null}
     * @param executorService   The executor that resumes a suspend function, or {@code null}
     * @param result            Adapts the result of the route
     * @param routeExecutor     The executor of the route, which runs the route after the arguments
     *                          waited for the body, or {@code null}
     * @return The response
     */
    ExecutionFlow<HttpResponse<?>> executeRouteAndConvertBody(PropagatedContext propagatedContext,
                                                              RouteMatch<?> routeMatch,
                                                              HttpRequest<?> httpRequest,
                                                              boolean isKotlinCoroutine,
                                                              @Nullable ContextView contextView,
                                                              @Nullable ExecutorService executorService,
                                                              RouteResult result,
                                                              @Nullable ExecutorService routeExecutor) {
        PropagatedContext routePropagatedContext = ServerHttpRequestContext.withRequest(propagatedContext, httpRequest);
        return routePropagatedContext.propagate(() -> {
            try {
                ExecutionFlow<?> waitsFor;
                try {
                    if (isKotlinCoroutine && contextView != null) {
                        coroutineHelper.ifPresent(helper -> helper.setupCoroutineContext(httpRequest, contextView, routePropagatedContext, executorService));
                    }
                    waitsFor = fulfillArgumentsAfterFilters(routeMatch, httpRequest);
                } catch (Throwable e) {
                    // the route is never invoked (e.g. an argument failed to bind), so a streaming
                    // body argument is not consumed any more
                    BasicHttpAttributes.discardUnconsumedBodies(httpRequest);
                    throw e;
                }
                if (waitsFor != null) {
                    // e.g. the form of a request bean, which is still arriving
                    ExecutionFlow<?> waited = waitsFor.onErrorResume(e -> {
                        // the route is never invoked, so a streaming body argument is not
                        // consumed any more
                        BasicHttpAttributes.discardUnconsumedBodies(httpRequest);
                        return ExecutionFlow.error(e);
                    });
                    return releaseRouteBodies(httpRequest, waited.then(() -> {
                        FormRouteCompleter completer = FormFactory.getCompleterOrNull(httpRequest);
                        if (completer != null) {
                            completer.stopDeadlockDetection();
                        }
                        // the wait completed on the thread that read the body: the route runs
                        // on its executor, as it would without the wait
                        Supplier<ExecutionFlow<HttpResponse<?>>> execution = () -> routePropagatedContext.propagate(() -> {
                            try {
                                return executeFulfilledRoute(propagatedContext, routeMatch, httpRequest, result);
                            } catch (Throwable e) {
                                return ExecutionFlow.error(e);
                            }
                        });
                        return routeExecutor == null ? execution.get() : ExecutionFlow.async(routeExecutor, execution);
                    }));
                }
                return releaseRouteBodies(httpRequest, executeFulfilledRoute(propagatedContext, routeMatch, httpRequest, result));
            } catch (Throwable e) {
                return releaseRouteBodies(httpRequest, ExecutionFlow.error(e));
            }
        });
    }

    private ExecutionFlow<HttpResponse<?>> executeFulfilledRoute(PropagatedContext propagatedContext, RouteMatch<?> routeMatch,
                                                                 HttpRequest<?> httpRequest, RouteResult result) {
        Object body;
        try {
            body = routeMatch.execute();
        } catch (UnsatisfiedRouteException | ConversionErrorException e) {
            // the arguments could not be bound, the route was not invoked, so a streaming body
            // argument is not consumed any more
            BasicHttpAttributes.discardUnconsumedBodies(httpRequest);
            throw e;
        } catch (Throwable e) {
            // the invocation threw (e.g. a @Valid violation): the route owns its argument values,
            // and the request has failed, so a streaming body argument is not consumed any more
            UnconsumedArgumentRelease.routeInvoked(httpRequest, routeMatch.getRouteInfo());
            BasicHttpAttributes.discardUnconsumedBodies(httpRequest);
            throw e;
        }
        // the route was invoked and owns its argument values
        UnconsumedArgumentRelease.routeInvoked(httpRequest, routeMatch.getRouteInfo());
        if (body instanceof Optional optional) {
            body = optional.orElse(null);
        }
        return result.respond(propagatedContext, httpRequest, body, routeMatch.getRouteInfo(), routeMatch);
    }

    /**
     * Bind the arguments of the route that are bound after the filters, e.g. a request bean, and
     * tell what they wait for: a member of a request bean that is taken from the body, e.g. a
     * form, waits for a body that is still arriving, like an argument of the route does. The
     * route waited for its other arguments before, see {@link RequestLifecycle#fulfillArguments}.
     *
     * @param routeMatch  The route
     * @param httpRequest The request
     * @return What the arguments wait for, or {@code null} if the route can be executed
     */
    private @Nullable ExecutionFlow<?> fulfillArgumentsAfterFilters(RouteMatch<?> routeMatch, HttpRequest<?> httpRequest) {
        if (routeMatch.isFulfilled()) {
            // nothing is bound after the filters
            return null;
        }
        // what the route waited for before: it is done, or, for an error route, not waited for
        BasicHttpAttributes.takeRouteWaitsFor(httpRequest);
        requestArgumentSatisfier.fulfillArgumentRequirementsAfterFilters(routeMatch, httpRequest);
        ExecutionFlow<?> waitsFor = BasicHttpAttributes.takeRouteWaitsFor(httpRequest);
        if (waitsFor == null) {
            return null;
        }
        FormRouteCompleter completer = FormFactory.getCompleterOrNull(httpRequest);
        if (completer != null && !completer.isStarted()) {
            // a field an argument reads by name, e.g. the CompletedFileUpload of a request bean
            completer.start();
        }
        return waitsFor;
    }

    /**
     * Release what the reads of the {@link io.micronaut.http.body.AsyncRequestBody} the route was
     * invoked with left open, e.g. a read the route started and did not wait for, once the route
     * completed: when the value or the stage it returned completed, or it failed, before the
     * response is written. A failure to release fails a successful route, and is added as
     * suppressed to the failure of the route; either is answered by the error handling.
     *
     * <p>The bodies are taken when the route completed: a streamed response took them before,
     * see {@link #releaseWhenStreamEnds}, and releases them when its stream ends.</p>
     *
     * @param request The request the route was invoked with
     * @param flow    The response of the route
     * @return The response, once the bodies were released
     */
    private static ExecutionFlow<HttpResponse<?>> releaseRouteBodies(HttpRequest<?> request, ExecutionFlow<HttpResponse<?>> flow) {
        if (!BasicHttpAttributes.hasRouteBodies(request)) {
            return flow;
        }
        return ReleasableRequestBody.releaseAfter(flow, () -> {
            ReleasableRequestBody bodies = BasicHttpAttributes.takeRouteBodies(request);
            return bodies == null ? CompletableFuture.completedStage(null) : bodies.releaseBody();
        });
    }

    /**
     * Release the bodies the route of the request was invoked with when the stream of its
     * response ends, instead of when the route completed: the stream may be made of the reads
     * of the body, e.g. of its elements. The stream releases them when it completes, before its
     * completion is delivered, when it fails, or when it is cancelled, e.g. the client
     * disconnected. The response is committed by then: a failure to release is logged. A stream
     * that is never subscribed to leaves the bodies to the release when the request ends.
     *
     * @param request The request of the route
     * @param stream  The stream of the response body
     * @return The stream, which releases the bodies when it ends
     */
    static Publisher<Object> releaseWhenStreamEnds(HttpRequest<?> request, Publisher<Object> stream) {
        ReleasableRequestBody bodies = BasicHttpAttributes.takeRouteBodies(request);
        if (bodies == null) {
            return stream;
        }
        return Flux.defer(() -> {
            AtomicBoolean released = new AtomicBoolean();
            Supplier<Mono<Void>> release = () -> released.compareAndSet(false, true)
                ? Mono.fromCompletionStage(() -> releaseLogged(request, bodies)) : Mono.empty();
            return Flux.from(stream)
                .onErrorResume(error -> release.get().then(Mono.error(error)))
                .concatWith(Mono.defer(release).then(Mono.empty()))
                .doOnCancel(() -> release.get().subscribe());
        });
    }

    /**
     * Release the bodies the route of the request was invoked with when the single-valued
     * publisher of its response ends, like {@link #releaseWhenStreamEnds} does for a stream: the
     * publisher may read the bodies when it is subscribed to, after the route completed. The
     * bodies are released before the value or the completion is delivered, when the publisher
     * fails, or when it is cancelled.
     *
     * @param request The request of the route
     * @param single  The single-valued publisher of the response body
     * @return The publisher, single-valued, which releases the bodies when it ends
     */
    static Publisher<Object> releaseWhenSingleEnds(HttpRequest<?> request, Publisher<Object> single) {
        ReleasableRequestBody bodies = BasicHttpAttributes.takeRouteBodies(request);
        if (bodies == null) {
            return single;
        }
        return Mono.usingWhen(
            Mono.just(bodies),
            owned -> Mono.from(single),
            owned -> Mono.fromCompletionStage(() -> releaseLogged(request, owned))
        );
    }

    /**
     * Release the bodies of a streamed response, and log a failure: the response is committed.
     *
     * @param request The request of the route
     * @param bodies  The bodies
     * @return Completes when released, normally even when releasing failed
     */
    private static CompletionStage<Void> releaseLogged(HttpRequest<?> request, ReleasableRequestBody bodies) {
        CompletionStage<Void> released;
        try {
            released = bodies.releaseBody();
        } catch (Throwable e) {
            released = CompletableFuture.failedStage(e);
        }
        return released.handle((ignored, error) -> {
            if (error != null && LOG.isWarnEnabled()) {
                LOG.warn("Failed to release what the reads of the body of {} left open when its streamed response ended", request, error);
            }
            return null;
        });
    }

    /**
     * The response of a route for a value, e.g. of an exception handler: the route is read on
     * every call.
     *
     * @param propagatedContext The propagated context
     * @param request           The request
     * @param body              The value
     * @param routeInfo         The route
     * @param routeMatch        The route match, or {@code null}
     * @return The response
     */
    ExecutionFlow<HttpResponse<?>> createResponseForBody(PropagatedContext propagatedContext,
                                                         HttpRequest<?> request,
                                                         @Nullable
                                                         Object body,
                                                         RouteInfo<?> routeInfo,
                                                         @Nullable
                                                         RouteMatch<?> routeMatch) {
        return dynamicResult.respond(propagatedContext, request, body, routeInfo, routeMatch);
    }

    /**
     * Keep the bodies the route was invoked with for the publisher of a response the route did not
     * return directly, see {@link #releaseWhenStreamEnds}: the publisher inside the stage, the
     * {@link ExecutionFlow}, or the result of the suspend function the route returned, with or
     * without a response around it. Such a publisher is subscribed to when the response is
     * written, after the route completed, and would find the bodies released: a stream, or a
     * single-valued publisher, e.g. a {@code CompletionStage<Mono<T>>}, which stays single-valued.
     * A publisher the route returned directly, or in the response it returned, took the bodies
     * already, or was resolved before the route completed.
     *
     * @param request  The request of the route
     * @param response The response of the route
     * @return The response, its publisher body releasing the bodies when it ends
     */
    MutableHttpResponse<?> keepRouteBodiesForStream(HttpRequest<?> request, MutableHttpResponse<?> response) {
        if (!BasicHttpAttributes.hasRouteBodies(request)) {
            return response;
        }
        Object body = response.body();
        if (body instanceof BodyElements<?> elements) {
            return response.body(releaseWhenClosed(request, elements));
        }
        if (body == null || body instanceof HttpResponse<?> || !Publishers.isConvertibleToPublisher(body)) {
            return response;
        }
        Publisher<Object> publisher = Publishers.convertToPublisher(conversionService, body);
        if (Publishers.isSingle(body.getClass())) {
            return response.body(releaseWhenSingleEnds(request, publisher));
        }
        return response.body(releaseWhenStreamEnds(request, publisher));
    }

    /**
     * Release the bodies the route of the request was invoked with when the
     * {@link BodyElements} body of its response is closed, like {@link #releaseWhenStreamEnds}
     * does for a stream: the elements may be made of the reads of the body. The server closes
     * them once: when the response ends, fails, or the client disconnects, or when a filter
     * replaces the response.
     *
     * @param request  The request of the route
     * @param elements The elements of the response body
     * @param <T>      The type of an element
     * @return The elements, which release the bodies when they are closed
     */
    private static <T> BodyElements<T> releaseWhenClosed(HttpRequest<?> request, BodyElements<T> elements) {
        ReleasableRequestBody bodies = BasicHttpAttributes.takeRouteBodies(request);
        if (bodies == null) {
            return elements;
        }
        // the elements keep their own operations, e.g. the elements of the request body
        return ReleasingBodyElements.onClose(elements, () -> releaseLogged(request, bodies));
    }

    /**
     * Close the {@link BodyElements} of a response body that is not written: on the blocking
     * executor when the current thread is an event loop, since closing them may block, e.g. a
     * database cursor.
     *
     * @param request  The request
     * @param elements The elements
     */
    void discardElements(HttpRequest<?> request, BodyElements<?> elements) {
        ResponseStreams.discard(elements, request, blockingExecutor.get());
    }

    MutableHttpResponse<?> finaliseResponse(@Nullable HttpRequest<?> request, RouteInfo<?> routeInfo, @Nullable RouteMatch<?> routeMatch, MutableHttpResponse<?> response) {
        // for head request we never emit the body
        if (request != null && request.getMethod().equals(HttpMethod.HEAD)) {
            final Object o = response.getBody().orElse(null);
            if (o instanceof ReferenceCounted referenceCounted) {
                referenceCounted.release();
            } else if (o instanceof BodyElements<?> elements) {
                // they are never pulled
                discardElements(request, elements);
            }
            response.body(null);
            if (o != null) {
                RouteAttributes.setHeadBody(response, o);
            }
        }
        applyConfiguredHeaders(response.getHeaders());
        if (routeMatch != null) {
            RouteAttributes.setRouteMatch(response, routeMatch);
        }
        RouteAttributes.setRouteInfo(response, routeInfo);
        MessageBodyWriter messageBodyWriter = routeInfo.getMessageBodyWriter();
        if (messageBodyWriter != null && response.getBodyWriter().isEmpty()) {
            response.bodyWriter(messageBodyWriter);
        }
        return response;
    }

    ExecutionFlow<MutableHttpResponse<?>> processPublisherBody(PropagatedContext propagatedContext,
                                                                       HttpRequest<?> request,
                                                                       MutableHttpResponse<?> response,
                                                                       boolean isSinglePublisher,
                                                                       Publisher<Object> bodyPublisher,
                                                                       RouteInfo<?> routeInfo) {
        return dynamicResult.processPublisherBody(propagatedContext, request, response, isSinglePublisher, bodyPublisher, routeInfo);
    }

    private void applyConfiguredHeaders(MutableHttpHeaders headers) {
        if (serverConfiguration.isDateHeader() && !headers.contains(HttpHeaders.DATE)) {
            headers.add(HttpHeaders.DATE, HttpDateHeader.now());
        }
        if (headers.get(HttpHeaders.SERVER) == null) {
            serverConfiguration.getServerHeader()
                .ifPresent(header -> headers.add(HttpHeaders.SERVER, header));
        }
    }

    MutableHttpResponse<Object> forStatus(RouteInfo<?> routeMatch, @Nullable HttpStatus defaultStatus) {
        HttpStatus status = routeMatch.findStatus(defaultStatus);
        MutableHttpResponse<Object> response = HttpResponse.status(status);
        String contentDisposition = routeMatch.findContentDispositionHeader();
        if (contentDisposition != null) {
            response.header(HttpHeaders.CONTENT_DISPOSITION, contentDisposition);
        }
        return response;
    }


    /**
     * @return The resolver of the configured static resources, or {@code null} if there is none
     */
    @Nullable StaticResourceResolver staticResourceResolver() {
        if (!staticResourceResolverFound) {
            // looked up once; a concurrent first request looks it up too, and finds the same bean
            staticResourceResolver = beanContext.findBean(StaticResourceResolver.class).orElse(null);
            staticResourceResolverFound = true;
        }
        return staticResourceResolver;
    }
}
