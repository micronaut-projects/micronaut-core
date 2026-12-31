/*
 * Copyright 2017-2022 original authors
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
import org.jspecify.annotations.NullUnmarked;
import org.jspecify.annotations.Nullable;
import io.micronaut.core.execution.ExecutionFlow;
import io.micronaut.core.order.OrderUtil;
import io.micronaut.core.order.Ordered;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.ByteBodyHttpResponse;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpResponseWrapper;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.body.BodyElements;
import io.micronaut.http.body.ByteBody;
import io.micronaut.http.body.CloseableByteBody;
import io.micronaut.http.body.stream.ReleasingBodyElements;
import io.micronaut.http.reactive.execution.ReactiveExecutionFlow;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.ListIterator;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiFunction;

/**
 * The filter runner will start processing the filters in the forward order.
 * All the request filters are executed till one of them returns a response (bypasses the route execution for controllers or the client invocation),
 * or the terminal filter will produce the response from the route/client call.
 * After that, the filters are processed in the opposite order so response filters can be processed,
 * which can sometimes override the existing response.
 * There is a special case of response filters that needs to process the response; for those cases,
 * the filter needs to be suspended, and the next filter in the order needs to be executed.
 * When the response is committed, the filter will be resumed when it's processed again.
 * There is a special case for the client filters; those will process the exception,
 * which needs to be tracked during the response filtering phase.
 *
 * @author Jonas Konrad
 * @author Denis Stepanov
 * @since 4.0.0
 */
@Internal
public class FilterRunner {

    private static final Logger LOG = LoggerFactory.getLogger(FilterRunner.class);

    @Nullable
    private final List<InternalHttpFilter> preMatchingFilters;
    /**
     * All filters to run. Request filters are executed in order from first to last, response
     * filters in the reverse order.
     */
    @Nullable
    private final List<InternalHttpFilter> filters;
    private final BiFunction<HttpRequest<?>, PropagatedContext, ExecutionFlow<HttpResponse<?>>> responseProvider;

    /**
     * Create a new filter runner, to be used only once.
     *
     * @param filters          The filters to run
     * @param responseProvider The response provider
     */
    public FilterRunner(List<GenericHttpFilter> filters, BiFunction<HttpRequest<?>, PropagatedContext, ExecutionFlow<HttpResponse<?>>> responseProvider) {
        this(null, filters, responseProvider);
    }

    /**
     * Create a new filter runner, to be used only once.
     *
     * @param filters          The filters to run
     * @since 4.6
     */
    public FilterRunner(List<GenericHttpFilter> filters) {
        this(null, filters, (httpRequest, propagatedContext) -> {
            throw new IllegalStateException("No response provider defined!");
        });
    }

    /**
     * Create a new filter runner, to be used only once.
     *
     * @param preMatchingFilters          The pre matching filters
     * @param filters          The filters to run
     * @param responseProvider The response provider
     * @since 4.6
     */
    public FilterRunner(@Nullable List<GenericHttpFilter> preMatchingFilters,
                        @Nullable List<GenericHttpFilter> filters,
                        BiFunction<HttpRequest<?>, PropagatedContext, ExecutionFlow<HttpResponse<?>>> responseProvider) {
        // GenericHttpFilter is sealed and all implementations implement InternalHttpFilter
        this.preMatchingFilters = (List) preMatchingFilters;
        this.filters = (List) filters;
        this.responseProvider = responseProvider;
    }

    private static void checkOrdered(List<? extends GenericHttpFilter> filters) {
        // a loop by index, not a stream: this runs for every request that has filters to sort
        for (int i = 0, size = filters.size(); i < size; i++) {
            if (!(filters.get(i) instanceof Ordered)) {
                throw new IllegalStateException("Some filters cannot be ordered: " + filters);
            }
        }
    }

    /**
     * Close a value that Reactor discarded after a cancel, if it holds a response: nobody takes
     * the response then, and it may hold a connection. For use as a discard hook, e.g. with
     * {@link reactor.core.publisher.Mono#doOnDiscard}. The response and every response it wraps
     * are closed if they hold resources: a response that is {@link AutoCloseable closeable}, e.g.
     * a {@link ByteBodyHttpResponse}, and the body of a mutable response if it is
     * {@link BodyElements} or a {@link CloseableByteBody}, e.g. one that replaced the bytes of a
     * mutable byte body response. Each is closed once.
     *
     * @param value The discarded value
     * @since 5.3.0
     */
    @Internal
    public static void closeDiscarded(@Nullable Object value) {
        HttpResponse<?> response = value instanceof FilterContext context ? context.response() : null;
        if (response == null && value instanceof HttpResponse<?> r) {
            response = r;
        }
        // the closed resources, by identity: a wrapper may hand out the body of its delegate
        List<AutoCloseable> closed = null;
        while (response != null) {
            if (response instanceof AutoCloseable closeable) {
                closed = closeOnce(closeable, closed);
            }
            // the body as it is held: reading the body of another response may convert it, and
            // the body of a byte body response that still has its bytes is those bytes
            if (response instanceof MutableHttpResponse<?> mutable
                && !(response instanceof ByteBodyHttpResponse<?> byteBodyResponse && byteBodyResponse.hasByteBody())) {
                Object body = mutable.body();
                if (body instanceof BodyElements<?> || body instanceof CloseableByteBody) {
                    closed = closeOnce((AutoCloseable) body, closed);
                }
            }
            response = response instanceof HttpResponseWrapper<?> wrapper ? wrapper.getDelegate() : null;
        }
    }

    private static List<AutoCloseable> closeOnce(AutoCloseable closeable, @Nullable List<AutoCloseable> closed) {
        List<AutoCloseable> result = closed == null ? new ArrayList<>(2) : closed;
        for (AutoCloseable c : result) {
            if (c == closeable) {
                return result;
            }
        }
        result.add(closeable);
        closeQuietly(closeable);
        return result;
    }

    private static void closeQuietly(AutoCloseable closeable) {
        try {
            closeable.close();
        } catch (Exception e) {
            LOG.debug("Failed to close a discarded response", e);
        }
    }

    /**
     * Sort filters according to their declared order (e.g. annotation,
     * {@link Ordered#getOrder()}...). List must not contain terminal filters.
     *
     * @param filters The list of filters to sort in place
     */
    public static void sort(List<GenericHttpFilter> filters) {
        if (filters.isEmpty()) {
            return;
        }
        checkOrdered(filters);
        OrderUtil.sortOrdered((List) filters); // All filters are implementing ordered
    }

    /**
     * Sort filters according to their declared order (e.g. annotation,
     * {@link Ordered#getOrder()}...). List must not contain terminal filters. Reverse order.
     *
     * @param filters The list of filters to sort in place
     */
    public static void sortReverse(List<GenericHttpFilter> filters) {
        if (filters.isEmpty()) {
            return;
        }
        checkOrdered(filters);
        OrderUtil.reverseSortOrdered((List) filters); // All filters are implementing ordered
    }

    /**
     * Do the route match and set it into the request.
     *
     * @param request The request
     * @since 4.6
     */
    protected void doRouteMatch(HttpRequest<?> request) {
        throw new IllegalStateException("Route match not supported");
    }

    /**
     * Do the route match, which may complete later, e.g. when a route locator locates its
     * target asynchronously, and set it into the request. The filters after the route match are
     * found, and run, when the returned flow completes.
     *
     * @param request The request
     * @return {@code null} if the route match is done, or a flow that completes with a non-null
     * value when it is done, or fails with the error of the route match
     * @since 5.3.0
     */
    protected @Nullable ExecutionFlow<?> doRouteMatchAsync(HttpRequest<?> request) {
        doRouteMatch(request);
        return null;
    }

    /**
     * Transform a response, e.g. by replacing an error response with an exception. Called before
     * every filter.
     *
     * @param request           The current request
     * @param response          The current response
     * @param propagatedContext The propagated context
     * @return A flow that will be passed on to the next filter
     */
    @SuppressWarnings("java:S1452")
    protected ExecutionFlow<HttpResponse<?>> processResponse(HttpRequest<?> request, HttpResponse<?> response, PropagatedContext propagatedContext) {
        return ExecutionFlow.just(response);
    }

    /**
     * Transform a failure, e.g. by replacing an exception with an error response. Called before
     * every filter.
     *
     * @param request           The current request
     * @param failure           The failure
     * @param propagatedContext The propagated context
     * @return A flow that will be passed on to the next filter, or null if exception is not remapped
     */
    @SuppressWarnings("java:S1452")
    @NullUnmarked // Fix
    protected ExecutionFlow<HttpResponse<?>> processFailure(HttpRequest<?> request, Throwable failure, PropagatedContext propagatedContext) {
        return null;
    }

    /**
     * Provide response.
     *
     * @param request           The request
     * @param propagatedContext The propagatedContext
     * @return The flow
     */
    protected ExecutionFlow<HttpResponse<?>> provideResponse(HttpRequest<?> request, PropagatedContext propagatedContext) {
        return responseProvider.apply(request, propagatedContext);
    }

    /**
     * Whether a filter continuation can only proceed once. A server filter must not run the
     * downstream filters and the route more than once, a client filter can proceed again to
     * retry the request.
     *
     * @return true if a continuation can only proceed once
     * @since 5.2.21
     */
    protected boolean isProceedOnce() {
        return false;
    }

    /**
     * Find filters after route is found.
     * @param request The request
     * @return The filters
     * @since 4.6
     */
    protected List<GenericHttpFilter> findFiltersAfterRouteMatch(HttpRequest<?> request) {
        throw new IllegalStateException("Find filters not supported");
    }

    private List<InternalHttpFilter> findInternalFiltersAfterRouteMatch(HttpRequest<?> request) {
        return filters == null ? (List) findFiltersAfterRouteMatch(request) : filters;
    }

    /**
     * Execute the filters for the given request. May only be called once
     *
     * @param request The request
     * @return The flow that completes after all filters and the terminal operation, with the final
     * response
     */
    public final ExecutionFlow<HttpResponse<?>> run(HttpRequest<?> request) {
        return run(request, PropagatedContext.getOrEmpty());
    }

    /**
     * Execute the filters for the given request. May only be called once
     *
     * @param request The request
     * @param propagatedContext The propagated context
     * @return The flow that completes after all filters and the terminal operation, with the final
     * response
     */
    public final ExecutionFlow<HttpResponse<?>> run(HttpRequest<?> request,
                                                    PropagatedContext propagatedContext) {
        ListIterator<InternalHttpFilter> iterator;
        if (preMatchingFilters != null) {
            List<InternalHttpFilter> filtersToRun = reduceFilters(preMatchingFilters, request, true);
            if (filtersToRun.isEmpty()) {
                // No pre-matching filters
                ExecutionFlow<?> matching;
                try {
                    matching = doRouteMatchAsync(request);
                } catch (Throwable t) {
                    return processFailure(request, t, propagatedContext);
                }
                if (matching != null) {
                    Throwable error = matching.tryCompleteError();
                    if (error != null) {
                        return processFailure(request, error, propagatedContext);
                    }
                    if (matching.tryCompleteValue() == null) {
                        // the route match completes later: then the filters after it run, and
                        // only a failure of the route match itself is processed here
                        // in the propagated context: the route match may complete on another thread, and the
                        // filters after it are found and enabled with the context of the request
                        return failureOf(matching).flatMap(failure -> propagatedContext.propagate(() -> {
                            if (failure.isPresent()) {
                                Throwable t = failure.get();
                                ExecutionFlow<HttpResponse<?>> processed = processFailure(request, t, propagatedContext);
                                return processed == null ? ExecutionFlow.error(t) : processed;
                            }
                            return runAfterRouteMatch(request, propagatedContext);
                        }));
                    }
                }
                return runAfterRouteMatch(request, propagatedContext);
            } else {
                // Pre-matching filters plus route match resolver
                var f = new RouteMatchResolverHttpFilter();
                filtersToRun.add(f);
                iterator = filtersToRun.listIterator();
                f.filterIterator = iterator;
            }
        } else {
            iterator = filters == null ? List.<InternalHttpFilter>of().listIterator() : reduceFilters(filters, request, false).listIterator();
        }
        return runFilters(request, propagatedContext, iterator);
    }

    /**
     * The failure of a route match that completes later, or nothing when it succeeds, so that a
     * failure of what runs after the route match is not taken for one of the route match.
     *
     * @param matching The route match
     * @return The failure, if any
     */
    private static ExecutionFlow<Optional<Throwable>> failureOf(ExecutionFlow<?> matching) {
        return matching.<Optional<Throwable>>map(done -> Optional.empty())
            .onErrorResume(t -> ExecutionFlow.just(Optional.of(t)));
    }

    private ExecutionFlow<HttpResponse<?>> runAfterRouteMatch(HttpRequest<?> request, PropagatedContext propagatedContext) {
        return runFilters(request, propagatedContext, reduceFilters(findInternalFiltersAfterRouteMatch(request), request, false).listIterator());
    }

    private ExecutionFlow<HttpResponse<?>> runFilters(HttpRequest<?> request,
                                                      PropagatedContext propagatedContext,
                                                      ListIterator<InternalHttpFilter> iterator) {
        if (!iterator.hasNext()) {
            return provideResponse(request, propagatedContext);
        }
        ExecutionFlow<FilterContext> flow = filterRequest(new FilterContext(request, propagatedContext), iterator);
        FilterContext flowContext = flow.tryCompleteValue();
        if (flowContext != null) {
            return filterResponse(flowContext, iterator, null);
        }
        return flow.flatMap(context -> filterResponse(context, iterator, null));
    }

    /**
     * Run only the response filters, the pre-matching ones and then the others, in reverse order,
     * on the given response, e.g. a response that replaces one the filters already ran for.
     * Request filters and filters that wrap the downstream, like a filter method with a
     * continuation or a legacy filter, do not run. May only be called once.
     *
     * @param request           The request
     * @param response          The response to filter
     * @param propagatedContext The propagated context
     * @return The flow that completes after the response filters, with the final response
     * @since 5.3.0
     */
    public final ExecutionFlow<HttpResponse<?>> runResponseFilters(HttpRequest<?> request,
                                                                   HttpResponse<?> response,
                                                                   PropagatedContext propagatedContext) {
        List<InternalHttpFilter> filtersToRun = new ArrayList<>();
        if (preMatchingFilters != null) {
            filtersToRun.addAll(reduceFilters(preMatchingFilters, request, false));
        }
        if (filters != null) {
            filtersToRun.addAll(reduceFilters(filters, request, false));
        }
        if (filtersToRun.isEmpty()) {
            return ExecutionFlow.just(response);
        }
        return filterResponse(
            new FilterContext(request, propagatedContext).withResponse(response),
            filtersToRun.listIterator(filtersToRun.size()),
            null
        );
    }

    /**
     * The filters that are enabled for the request.
     *
     * @param filters The filters, which are not modified
     * @param request The request
     * @param mutable Whether the caller adds to a non-empty result, then that is a new list with a
     *                spare slot for the {@code RouteMatchResolverHttpFilter}. Otherwise, the given
     *                list itself is returned if all its filters are enabled, which is the common case
     * @return The enabled filters
     */
    private List<InternalHttpFilter> reduceFilters(List<InternalHttpFilter> filters, HttpRequest<?> request, boolean mutable) {
        int size = filters.size();
        if (mutable) {
            int firstEnabled = 0;
            while (firstEnabled < size && !filters.get(firstEnabled).isEnabled(request)) {
                firstEnabled++;
            }
            if (firstEnabled == size) {
                // nothing to run: the caller does not add to an empty result
                return List.of();
            }
            // 1 free spot for the RouteMatchResolverHttpFilter
            List<InternalHttpFilter> filtersToRun = new ArrayList<>(size - firstEnabled + 1);
            filtersToRun.add(filters.get(firstEnabled));
            for (int i = firstEnabled + 1; i < size; i++) {
                InternalHttpFilter filter = filters.get(i);
                if (filter.isEnabled(request)) {
                    filtersToRun.add(filter);
                }
            }
            return filtersToRun;
        }
        int firstDisabled = 0;
        while (firstDisabled < size && filters.get(firstDisabled).isEnabled(request)) {
            firstDisabled++;
        }
        if (firstDisabled == size) {
            return filters;
        }
        List<InternalHttpFilter> filtersToRun = new ArrayList<>(size - 1);
        for (int i = 0; i < firstDisabled; i++) {
            filtersToRun.add(filters.get(i));
        }
        for (int i = firstDisabled + 1; i < size; i++) {
            InternalHttpFilter filter = filters.get(i);
            if (filter.isEnabled(request)) {
                filtersToRun.add(filter);
            }
        }
        return filtersToRun;
    }

    private ExecutionFlow<FilterContext> filterRequest(FilterContext context,
                                                       ListIterator<InternalHttpFilter> iterator) {
        while (iterator.hasNext()) {
            InternalHttpFilter filter = iterator.next();
            if (!filter.isFiltersRequest()) {
                continue;
            }
            // At-least one request filter
            ExecutionFlow<FilterContext> flow;
            if (filter.hasContinuation()) {
                // The downstream shares the iterator, a server filter can only enter it once
                AtomicBoolean proceeded = isProceedOnce() ? new AtomicBoolean() : null;
                flow = filter.processRequestFilter(context, newContext -> {
                    if (proceeded != null && !proceeded.compareAndSet(false, true)) {
                        return ExecutionFlow.error(new IllegalStateException("The filter continuation can only proceed once"));
                    }
                    if (newContext.response() != null) {
                        return ExecutionFlow.just(newContext);
                    }
                    return filterRequest(newContext, iterator);
                });
            } else {
                flow = filter.processRequestFilter(context);
                FilterContext flowContext = flow.tryCompleteValue();
                if (flowContext != null) {
                    // Imperative flow: Unwrap the context and continue the loop
                    if (context != flowContext) {
                        if (flowContext.response() != null) {
                            return ExecutionFlow.just(flowContext);
                        }
                        context = flowContext;
                    }
                    continue;
                } else {
                    // Reactive/Async request filter
                    if (context.reactive()) {
                        // subscribe the downstream in the reactive chain to keep its Reactor context
                        flow = ReactiveExecutionFlow.fromFlow(flow);
                    }
                    flow = flow.flatMap(newContext -> {
                        if (newContext.response() != null) {
                            return ExecutionFlow.just(newContext);
                        }
                        return filterRequest(newContext, iterator);
                    });
                }
            }
            FilterContext finalContext = context;
            return flow.onErrorResume(throwable -> processFailureFilterException(finalContext, iterator, throwable));
        }
        return provideResponseAndHandleErrors(context, iterator);
    }

    private ExecutionFlow<HttpResponse<?>> filterResponse(FilterContext context,
                                                          ListIterator<InternalHttpFilter> iterator,
                                                          @Nullable
                                                          Throwable exception) {
        // Walk backwards and execute response filters
        while (iterator.hasPrevious()) {
            InternalHttpFilter filter = iterator.previous();
            if (!filter.isFiltersResponse()) {
                continue;
            }
            // the elements of the body before the filter: a filter can replace them in place
            BodyElements<?> elements = elementsOf(context.response());
            ExecutionFlow<FilterContext> flow = filter.processResponseFilter(context, exception);
            FilterContext flowContext = flow.tryCompleteValue();
            if (flowContext != null) {
                // Imperative flow: Unwrap the context and continue the loop
                if (context != flowContext) {
                    // Response modified by the filter
                    closeReplacedResponse(context.request(), context.response(), elements, flowContext.response());
                    flow = processResponse(flowContext.request(), Objects.requireNonNull(flowContext.response()), flowContext.propagatedContext()).map(flowContext::withResponse);
                    exception = null;
                    flowContext = flow.tryCompleteValue();
                    if (flowContext != null) {
                        context = flowContext;
                        continue;
                    }
                } else {
                    closeDroppedElements(context.request(), elements, flowContext.response());
                    continue;
                }
            }
            // Reactive/Async response filter or unwrap not allowed
            FilterContext finalContext = context;
            Throwable finalException = exception;
            return flow
                .flatMap(newContext -> {
                    if (finalContext != newContext) {
                        // Response modified by the filter
                        closeReplacedResponse(finalContext.request(), finalContext.response(), elements, newContext.response());
                        return processResponse(newContext.request(), Objects.requireNonNull(newContext.response()), newContext.propagatedContext()).map(newContext::withResponse);
                    }
                    closeDroppedElements(finalContext.request(), elements, newContext.response());
                    return ExecutionFlow.just(newContext);
                })
                .onErrorResume(throwable -> {
                    closeReplacedResponse(finalContext.request(), finalContext.response(), elements, null);
                    return processFailurePropagateException(throwable, finalContext);
                })
                .flatMap(newContext -> filterResponse(newContext, iterator, newContext.response() == null ? finalException : null));
        }
        if (context.response() != null) {
            return ExecutionFlow.just(context.response());
        }
        if (exception != null) {
            // This scenario only applies for client filters
            // Filters didn't remap the exception to any response
            return ExecutionFlow.error(exception);
        }
        return ExecutionFlow.error(new IllegalStateException("No response after response filters completed!"));
    }

    /**
     * Close what a filter dropped: a response that carries body bytes, when the response replacing
     * it does not carry the same bytes, and the {@link BodyElements} of the body.
     *
     * @param request          The request
     * @param previous         The previous response
     * @param previousElements The elements of the body before the filter, see {@link #elementsOf}
     * @param next             The response replacing it, or {@code null} if it was replaced by a failure
     */
    private void closeReplacedResponse(HttpRequest<?> request, @Nullable HttpResponse<?> previous, @Nullable BodyElements<?> previousElements, @Nullable HttpResponse<?> next) {
        if (previous instanceof ByteBodyHttpResponse<?> byteBodyResponse && previous != next && !carriesBytes(next, byteBodyResponse.byteBody())) {
            byteBodyResponse.close();
        }
        closeDroppedElements(request, previousElements, next);
    }

    /**
     * Close the elements of the body before a filter when the response after it no longer has
     * them, e.g. the filter replaced the response, or its body in place. Elements replaced with
     * other elements are handed over: the new ones may wrap them and close them, so they are closed
     * once the new ones were closed, which releases them also when the new ones do not wrap them.
     *
     * @param request  The request
     * @param elements The elements before the filter, or {@code null}
     * @param next     The response after the filter, or {@code null} if it was replaced by a failure
     */
    private void closeDroppedElements(HttpRequest<?> request, @Nullable BodyElements<?> elements, @Nullable HttpResponse<?> next) {
        if (elements == null) {
            return;
        }
        MutableHttpResponse<?> holder = holderOf(next);
        BodyElements<?> replacement = elementsHeldBy(holder);
        if (replacement == elements) {
            return;
        }
        if (replacement == null) {
            closeElements(request, elements);
            return;
        }
        Objects.requireNonNull(holder).body(ReleasingBodyElements.onClose(replacement, () -> closeElements(request, elements)));
    }

    /**
     * Close the {@link BodyElements} of a response body that a filter dropped, on this thread by
     * default. A server closes them where closing may block.
     *
     * @param request  The request
     * @param elements The elements
     * @since 5.3.0
     */
    protected void closeElements(HttpRequest<?> request, BodyElements<?> elements) {
        try {
            elements.close();
        } catch (Throwable e) {
            LOG.warn("Failed to close the elements of a response body dropped by a filter", e);
        }
    }

    /**
     * The {@link BodyElements} body of a response, through its wrappers. Only a mutable
     * response holds its body as it is: reading the body of another, e.g. of a client response,
     * may convert it.
     *
     * @param response The response
     * @return The elements, or {@code null}
     */
    private static @Nullable BodyElements<?> elementsOf(@Nullable HttpResponse<?> response) {
        return elementsHeldBy(holderOf(response));
    }

    private static @Nullable BodyElements<?> elementsHeldBy(@Nullable MutableHttpResponse<?> holder) {
        if (holder == null || holder instanceof ByteBodyHttpResponse<?> byteBodyResponse && byteBodyResponse.hasByteBody()) {
            // the body is still its bytes: reading it may decode it, before all filters ran
            return null;
        }
        return holder.body() instanceof BodyElements<?> elements ? elements : null;
    }

    /**
     * @param response The response
     * @return The mutable response that holds its body, through its wrappers, or {@code null}
     */
    private static @Nullable MutableHttpResponse<?> holderOf(@Nullable HttpResponse<?> response) {
        while (response != null) {
            if (response instanceof MutableHttpResponse<?> mutable) {
                return mutable;
            }
            response = response instanceof HttpResponseWrapper<?> wrapper ? wrapper.getDelegate() : null;
        }
        return null;
    }

    private static boolean carriesBytes(@Nullable HttpResponse<?> response, ByteBody bytes) {
        while (response != null) {
            if (response instanceof ByteBodyHttpResponse<?> byteBodyResponse && byteBodyResponse.byteBody() == bytes) {
                return true;
            }
            response = response instanceof HttpResponseWrapper<?> wrapper ? wrapper.getDelegate() : null;
        }
        return false;
    }

    private ExecutionFlow<FilterContext> processFailurePropagateException(Throwable throwable, FilterContext context) {
        ExecutionFlow<HttpResponse<?>> flow = processFailure(context.request(), throwable, context.propagatedContext());
        if (flow == null) {
            return ExecutionFlow.error(throwable);
        }
        return flow.map(context::withResponse);
    }

    private ExecutionFlow<FilterContext> provideResponseAndHandleErrors(FilterContext context,
                                                                        ListIterator<InternalHttpFilter> iterator) {
        // a filter that subscribes to the response publisher itself may write to its Reactor
        // context, the provider is told to keep the result lazy in that case
        PropagatedContext propagatedContext = context.reactive() ? ReactiveFilterChainElement.mark(context.propagatedContext()) : context.propagatedContext();
        ExecutionFlow<HttpResponse<?>> flow = provideResponse(context.request(), propagatedContext);
        if (flow.tryCompleteValue() != null) {
            return flow.map(context::withResponse);
        }
        return flow.map(context::withResponse)
            .onErrorResume(throwable -> processFailureFilterException(context, iterator, throwable));
    }

    private ExecutionFlow<FilterContext> processFailureFilterException(FilterContext context,
                                                                       ListIterator<InternalHttpFilter> iterator,
                                                                       Throwable throwable) {
        ExecutionFlow<HttpResponse<?>> flow = processFailure(context.request(), throwable, context.propagatedContext());
        if (flow == null) {
            // Exception filtering scenario of the http client
            return filterResponse(context, iterator, throwable).map(context::withResponse);
        }
        return flow.map(context::withResponse);
    }

    /**
     * The route matching filter will resolve the route and replace the iterator with post-matching filters.
     *
     * @since 4.6
     */
    final class RouteMatchResolverHttpFilter implements InternalHttpFilter {

        private ListIterator<InternalHttpFilter> filterIterator = List.<InternalHttpFilter>of().listIterator();

        @Override
        public boolean isFiltersRequest() {
            return true;
        }

        @Override
        public ExecutionFlow<FilterContext> processRequestFilter(FilterContext context) {
            // The route match and the resolution of the post-matching filters need to run with the
            // context propagated by the pre-matching filters, otherwise elements added there
            // (e.g. the MDC) are not in scope for the route matching
            PropagatedContext propagatedContext = context.propagatedContext();
            if (propagatedContext.isBound()) {
                return resolveRouteMatch(context);
            }
            return propagatedContext.propagate(() -> resolveRouteMatch(context));
        }

        private ExecutionFlow<FilterContext> resolveRouteMatch(FilterContext context) {
            HttpRequest<?> request = context.request();
            ExecutionFlow<?> matching;
            try {
                matching = doRouteMatchAsync(request);
            } catch (Throwable throwable) {
                // the failure first, then the filters after the route match, as the filters see it
                ExecutionFlow<FilterContext> failure = processFailurePropagateException(throwable, context);
                replaceFilters(request);
                return failure;
            }
            if (matching == null || matching.tryCompleteValue() != null) {
                replaceFilters(request);
                return ExecutionFlow.just(context);
            }
            Throwable error = matching.tryCompleteError();
            if (error != null) {
                ExecutionFlow<FilterContext> failure = processFailurePropagateException(error, context);
                replaceFilters(request);
                return failure;
            }
            // the route match completes later: then the filters after it are found, once, and a
            // failure to find them is processed by the filter chain, not as one of the route match
            // in the propagated context: the route match may complete on another thread
            return failureOf(matching).flatMap(failure -> context.propagatedContext().propagate(() -> {
                if (failure.isPresent()) {
                    ExecutionFlow<FilterContext> processed = processFailurePropagateException(failure.get(), context);
                    replaceFilters(request);
                    return processed;
                }
                replaceFilters(request);
                return ExecutionFlow.just(context);
            }));
        }

        /**
         * Replace the route match resolver with the filters after the route match.
         */
        private void replaceFilters(HttpRequest<?> request) {
            filterIterator.remove();
            while (filterIterator.hasPrevious()) {
                filterIterator.previous();
                filterIterator.remove();
            }
            List<InternalHttpFilter> postFilters = findInternalFiltersAfterRouteMatch(request);
            for (InternalHttpFilter postFilter : postFilters) {
                if (postFilter.isEnabled(request)) {
                    filterIterator.add(postFilter);
                }
            }
            while (filterIterator.hasPrevious()) {
                filterIterator.previous();
            }
        }
    }
}
