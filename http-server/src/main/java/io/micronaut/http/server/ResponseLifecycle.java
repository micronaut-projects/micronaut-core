/*
 * Copyright 2017-2024 original authors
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

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.async.publisher.Publishers;
import io.micronaut.core.io.buffer.ReferenceCounted;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.execution.ExecutionFlow;
import io.micronaut.core.execution.ImperativeExecutionFlow;
import io.micronaut.core.io.buffer.ByteBuffer;
import io.micronaut.core.io.buffer.ReadBuffer;
import io.micronaut.core.io.buffer.ReadBufferFactory;
import io.micronaut.core.io.buffer.LeakTracker;
import io.micronaut.core.type.Argument;
import io.micronaut.core.convert.exceptions.ConversionErrorException;
import io.micronaut.http.ByteBodyHttpResponse;
import io.micronaut.http.ByteBodyHttpResponseWrapper;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpMethod;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpResponseWrapper;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.MutableHttpHeaders;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.body.BodyElements;
import io.micronaut.http.body.ByteBody;
import io.micronaut.http.body.ByteBodyFactory;
import io.micronaut.http.body.CloseableByteBody;
import io.micronaut.http.body.ConcatenatingSubscriber;
import io.micronaut.http.body.MediaTypeProvider;
import io.micronaut.http.body.MessageBodyHandlerRegistry;
import io.micronaut.http.body.MessageBodyWriter;
import io.micronaut.http.body.PieceWriter;
import io.micronaut.http.body.ResponseBodyWriter;
import io.micronaut.http.body.stream.InputStreamByteBody;
import io.micronaut.http.exceptions.ContentLengthExceededException;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.http.server.exceptions.NotAcceptableException;
import io.micronaut.http.server.exceptions.response.Error;
import io.micronaut.http.server.exceptions.response.ErrorContext;
import io.micronaut.http.server.stream.ResponseStreams;
import io.micronaut.http.server.types.files.FileCustomizableResponseType;
import io.micronaut.json.JsonSyntaxException;
import io.micronaut.web.router.DefaultUrlRouteInfo;
import io.micronaut.web.router.RouteAttributes;
import io.micronaut.web.router.RouteInfo;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/**
 * This class handles encoding of the HTTP response in a server-agnostic way. Note that while this
 * class is internal, it is used from servlet and must not be broken.
 *
 * @since 4.8.0
 * @author Jonas Konrad
 */
@Internal
public abstract class ResponseLifecycle {
    /**
     * The arguments of the runtime classes of the bodies: created once, not for every response.
     */
    private static final ClassValue<Argument<?>> BODY_ARGUMENTS = new ClassValue<>() {
        @Override
        protected Argument<?> computeValue(Class<?> type) {
            return Argument.of(type);
        }
    };
    private static final ConcatenatingSubscriber.Separators JSON_STREAM_SEPARATORS = LeakTracker.Factory.staticInitializer(() ->
        new ConcatenatingSubscriber.Separators(null, null, ReadBufferFactory.getJdkFactory().copyOf("\n", java.nio.charset.StandardCharsets.UTF_8), null));
    private final RouteExecutor routeExecutor;
    private final MessageBodyHandlerRegistry messageBodyHandlerRegistry;
    private final ConversionService conversionService;
    private final ByteBodyFactory byteBodyFactory;

    public ResponseLifecycle(RouteExecutor routeExecutor,
                             MessageBodyHandlerRegistry messageBodyHandlerRegistry,
                             ConversionService conversionService,
                             ByteBodyFactory byteBodyFactory) {
        this.routeExecutor = routeExecutor;
        this.messageBodyHandlerRegistry = messageBodyHandlerRegistry;
        this.conversionService = conversionService;
        this.byteBodyFactory = byteBodyFactory;
    }

    /**
     * The IO executor for blocking writers.
     *
     * @return The blocking executor
     */
    protected abstract Executor ioExecutor();

    /**
     * Transform the given writer into a {@link ResponseBodyWriter}.
     *
     * @param messageBodyWriter The writer
     * @return The response writer
     * @param <T> The writer type
     */
    protected <T> ResponseBodyWriter<T> wrap(MessageBodyWriter<T> messageBodyWriter) {
        return ResponseBodyWriter.wrap(messageBodyWriter);
    }

    /**
     * Encode the response.
     *
     * @param httpRequest The request that triggered this response
     * @param response The unencoded response
     * @return The encoded response
     */
    @SuppressWarnings("unchecked")
    public final ExecutionFlow<? extends ByteBodyHttpResponse<?>> encodeHttpResponseSafe(HttpRequest<?> httpRequest, HttpResponse<?> response) {
        ExecutionFlow<ByteBodyHttpResponse<?>> flow;
        try {
            flow = (ExecutionFlow<ByteBodyHttpResponse<?>>) encodeHttpResponse(httpRequest, response, true);
        } catch (Throwable e) {
            return encodeDefaultErrorResponse(httpRequest, e);
        }
        // a blocking writer fails the flow instead of throwing. A failure after the first byte
        // was sent does not complete this flow, it fails the body
        return flow.onErrorResume(e -> encodeDefaultErrorResponse(httpRequest, e));
    }

    /**
     * Encode the default error response for the given failure to encode a response.
     *
     * @param httpRequest The request
     * @param e           The failure
     * @return The encoded default error response
     */
    @SuppressWarnings("unchecked")
    private ExecutionFlow<ByteBodyHttpResponse<?>> encodeDefaultErrorResponse(HttpRequest<?> httpRequest, Throwable e) {
        try {
            return (ExecutionFlow<ByteBodyHttpResponse<?>>) encodeHttpResponse(
                httpRequest,
                routeExecutor.createDefaultErrorResponse(httpRequest, e),
                true
            );
        } catch (Throwable f) {
            f.addSuppressed(e);
            return ExecutionFlow.error(f);
        }
    }

    /**
     * Encode the response. If writing the body fails before anything was sent, or a streamed body
     * fails before its first item, the given handler
     * gives the error response for the failure, e.g. from the exception handlers and the error and
     * status routes, and that response is encoded instead. The handler runs at most once: if the
     * error response fails to encode too, this falls back like
     * {@link #encodeHttpResponseSafe(HttpRequest, HttpResponse)}.
     *
     * @param httpRequest       The request that triggered this response
     * @param response          The unencoded response
     * @param writeErrorHandler Gives the error response for a failure to write the body
     * @return The encoded response
     * @since 5.3.0
     */
    @SuppressWarnings("unchecked")
    public final ExecutionFlow<? extends ByteBodyHttpResponse<?>> encodeHttpResponseSafe(HttpRequest<?> httpRequest,
                                                                                        HttpResponse<?> response,
                                                                                        Function<Throwable, ExecutionFlow<HttpResponse<?>>> writeErrorHandler) {
        ExecutionFlow<ByteBodyHttpResponse<?>> flow;
        try {
            flow = (ExecutionFlow<ByteBodyHttpResponse<?>>) encodeHttpResponse(httpRequest, response, false);
        } catch (Throwable e) {
            flow = ExecutionFlow.error(e);
        }
        // a failure after the first byte was sent does not complete this flow, it fails the body
        return flow.onErrorResume(e -> {
            ExecutionFlow<HttpResponse<?>> errorResponse;
            try {
                errorResponse = writeErrorHandler.apply(e);
            } catch (Throwable f) {
                f.addSuppressed(e);
                return ExecutionFlow.error(f);
            }
            return errorResponse.flatMap(r -> encodeHttpResponseSafe(httpRequest, r));
        });
    }

    /**
     * Encode the response.
     *
     * @param nettyRequest        The request
     * @param httpResponse        The unencoded response
     * @param recoverStreamErrors Whether a streamed body that fails before its first item is
     *                            answered by {@link #handleStreamingError}. If not, the failure is
     *                            left to the caller, which has the error handling of the route
     * @return The encoded response
     */
    @SuppressWarnings("unchecked")
    private ExecutionFlow<? extends ByteBodyHttpResponse<?>> encodeHttpResponse(
        HttpRequest<?> nettyRequest,
        HttpResponse<?> httpResponse,
        boolean recoverStreamErrors) {
        ExecutionFlow<? extends ByteBodyHttpResponse<?>> byteBodyResponse = encodeByteBodyResponse(nettyRequest, httpResponse);
        if (byteBodyResponse != null) {
            return byteBodyResponse;
        }
        Object body = httpResponse.body();
        MutableHttpResponse<?> response = httpResponse.toMutableResponse();
        if (nettyRequest.getMethod() == HttpMethod.HEAD) {
            // the route executor moves the body of a HEAD response aside
            Object headBody = body != null ? body : RouteAttributes.getHeadBody(response).orElse(null);
            response.body(null);
            if (headBody != null && (headBody instanceof FileCustomizableResponseType || headBody instanceof InputStream || isFullHeadBody(headBody))) {
                // the writer of a file sets the headers of a GET response and opens the file,
                // and the writer of an object sets its type and length (RFC 9110 9.3.2), so write
                // it and discard the content
                ((MutableHttpResponse<Object>) response).body(headBody);
                return encodeBody(nettyRequest, response, headBody, recoverStreamErrors).map(this::discardContent);
            }
            if (body instanceof BodyElements<?> elements) {
                // the response of a HEAD request: the elements are not written; the route
                // executor discarded the body it moved aside already
                ResponseStreams.discard(elements, byteBodyFactory, ioExecutor());
            } else if (headBody instanceof CloseableByteBody byteBody) {
                // the body is not written, release it as the writer of a GET response does
                byteBody.close();
            } else if (body instanceof ReferenceCounted referenceCounted) {
                // the route executor releases the bodies it moves aside, but not one set later
                referenceCounted.release();
            }
            if (headBody instanceof BodyElements<?>) {
                // the headers of a GET request: the media type the elements are written with
                bodyElementsMediaType(nettyRequest, response, routeInfo(response));
            }
            return encodeNoBody(nettyRequest, response, recoverStreamErrors);
        } else if (body != null) {
            return encodeBody(nettyRequest, response, body, recoverStreamErrors);
        } else {
            response.body(null);

            return encodeNoBody(nettyRequest, response, recoverStreamErrors);
        }
    }

    private void closeOnIoExecutor(ByteBodyHttpResponse<?> response) {
        try {
            ioExecutor().execute(response::close);
        } catch (RejectedExecutionException e) {
            response.close();
        }
    }

    /**
     * Discard the content of the given response to a HEAD request, keeping the headers and the
     * length of the content that a GET request would get.
     *
     * @param response The response written for the body
     * @return The response without content
     */
    private ByteBodyHttpResponse<?> discardContent(ByteBodyHttpResponse<?> response) {
        HttpResponse<?> delegate = response instanceof HttpResponseWrapper<?> wrapper ? wrapper.getDelegate() : response;
        OptionalLong length = response.byteBody().expectedLength();
        // closes the file or stream of the body. Closing a stream may block, and this can run on
        // the event loop for an async route, so a stream body is closed on the io executor
        if (response.byteBody() instanceof InputStreamByteBody) {
            closeOnIoExecutor(response);
        } else {
            response.close();
        }
        if (delegate instanceof MutableHttpResponse<?> mutable) {
            mutable.body(null);
            if (length.isPresent() && !mutable.getHeaders().contains(HttpHeaders.CONTENT_LENGTH)) {
                mutable.contentLength(length.getAsLong());
            }
        }
        return ByteBodyHttpResponseWrapper.wrap(delegate, byteBodyFactory.createEmpty());
    }

    @SuppressWarnings("unchecked")
    private ExecutionFlow<? extends ByteBodyHttpResponse<?>> encodeBody(HttpRequest<?> nettyRequest,
                                                                       MutableHttpResponse<?> response,
                                                                       Object body,
                                                                       boolean recoverStreamErrors) {
        final RouteInfo<Object> routeInfo = routeInfo(response);

        if (isImplicitlyEmptyBody(body)) {
            response.body(null);
            return encodeNoBody(nettyRequest, response, recoverStreamErrors);
        }

        if (body instanceof BodyElements<?> elements) {
            response.body(null);
            return encodeBodyElements(nettyRequest, response, elements, routeInfo);
        }

        if (Publishers.isConvertibleToPublisher(body)) {
            response.body(null);
            ExecutionFlow<ByteBodyHttpResponse<?>> streamed = mapToHttpContent(nettyRequest, response, body, routeInfo);
            // the one recovery of a stream, whenever its first piece arrived: a failure of the
            // error response itself reaches the caller
            return recoverStreamErrors ? recoverStreamError(nettyRequest, streamed) : streamed;
        }

        // avoid checkcast for MessageBodyWriter interface here
        Object o = response.getBodyWriter().orElse(null);
        MessageBodyWriter<Object> messageBodyWriter = o instanceof ResponseBodyWriter rbw ? rbw : (MessageBodyWriter<Object>) o;
        MediaType responseMediaType = response.getContentType().orElse(null);
        Argument<Object> responseBodyType;
        if (routeInfo != null) {
            responseBodyType = (Argument<Object>) routeInfo.getResponseBodyType();
        } else {
            responseBodyType = Argument.of((Class<Object>) body.getClass());
        }
        if (responseMediaType == null) {
            // perf: check for common body types
            //noinspection ConditionCoveredByFurtherCondition
            if (!(body instanceof String) && !(body instanceof byte[]) && body instanceof MediaTypeProvider mediaTypeProvider) {
                responseMediaType = mediaTypeProvider.getMediaType();
            } else if (routeInfo != null) {
                responseMediaType = routeExecutor.resolveDefaultResponseContentType(nettyRequest, routeInfo);
                responseMediaType = writableResponseMediaType(nettyRequest, routeInfo, messageBodyWriter, responseBodyType, body, responseMediaType);
            } else {
                responseMediaType = MediaType.APPLICATION_JSON_TYPE;
            }
        }
        List<MediaType> responseMediaTypes = null;
        if (messageBodyWriter == null) {
            // lookup write to use, any logic that hits this path should consider setting
            // a body writer on the response before writing
            responseMediaTypes = Collections.singletonList(responseMediaType);
            messageBodyWriter = messageBodyHandlerRegistry
                .findWriter(responseBodyType, responseMediaTypes)
                .orElse(null);
        }
        if (messageBodyWriter == null || !responseBodyType.isInstance(body) || !messageBodyWriter.isWriteable(responseBodyType, responseMediaType)) {
            // the route declares no type for the body, e.g. a handler route: the runtime class of the body
            responseBodyType = fallbackBodyType(responseBodyType, body);
            if (responseMediaTypes == null) {
                responseMediaTypes = Collections.singletonList(responseMediaType);
            }
            messageBodyWriter = messageBodyHandlerRegistry.getWriter(responseBodyType, responseMediaTypes);
        }
        return buildFinalResponse(nettyRequest, (MutableHttpResponse<Object>) response, responseBodyType, responseMediaType, body, messageBodyWriter, false);
    }

    /**
     * When the request rejects some types (the quality {@code 0}), the negotiated type might have
     * no writer for the body, e.g. {@code text/plain} for a POJO of a route that produces all
     * types: the next acceptable type with a writer is chosen instead, and when there is none the
     * response is not acceptable. Requests without rejected types keep the negotiated type.
     *
     * @param request          The request
     * @param routeInfo        The route
     * @param writer           The writer of the route, if any
     * @param responseBodyType The declared type of the body
     * @param body             The body
     * @param negotiated       The negotiated type
     * @return The type to write the body in
     */
    private MediaType writableResponseMediaType(HttpRequest<?> request,
                                                RouteInfo<Object> routeInfo,
                                                @Nullable MessageBodyWriter<Object> writer,
                                                Argument<Object> responseBodyType,
                                                Object body,
                                                MediaType negotiated) {
        List<MediaType> acceptable = routeExecutor.acceptableResponseContentTypes(request, routeInfo);
        if (acceptable == null || canWrite(writer, responseBodyType, body, negotiated)) {
            return negotiated;
        }
        for (MediaType type : acceptable) {
            if (!type.equals(negotiated) && canWrite(writer, responseBodyType, body, type)) {
                return type;
            }
        }
        List<String> accepted = new ArrayList<>();
        for (MediaType type : request.accept()) {
            accepted.add(type.toString());
        }
        List<String> produced = new ArrayList<>();
        for (MediaType type : routeInfo.getProduces()) {
            produced.add(type.toString());
        }
        throw new NotAcceptableException(accepted, produced);
    }

    @SuppressWarnings("unchecked")
    private boolean canWrite(@Nullable MessageBodyWriter<Object> routeWriter, Argument<Object> responseBodyType, Object body, MediaType mediaType) {
        // the same lookups as the encoding of the body, the registry caches them
        List<MediaType> mediaTypes = List.of(mediaType);
        if (responseBodyType.isInstance(body)) {
            MessageBodyWriter<Object> writer = routeWriter != null ? routeWriter : messageBodyHandlerRegistry.findWriter(responseBodyType, mediaTypes).orElse(null);
            if (writer != null && writer.isWriteable(responseBodyType, mediaType)) {
                return true;
            }
        }
        Argument<Object> bodyType = (Argument<Object>) BODY_ARGUMENTS.get(body.getClass());
        MessageBodyWriter<Object> writer = messageBodyHandlerRegistry.findWriter(bodyType, mediaTypes).orElse(null);
        return writer != null && writer.isWriteable(bodyType, mediaType);
    }

    /**
     * The media type the elements of a {@link BodyElements} body are written with: the content
     * type of the response, else the default of the route, else JSON. The response gets it as its
     * content type, also the response to a HEAD request, which has the headers of a GET request.
     *
     * @param request   The request
     * @param response  The response
     * @param routeInfo The route, if any
     * @return The media type
     */
    private MediaType bodyElementsMediaType(HttpRequest<?> request, MutableHttpResponse<?> response, @Nullable RouteInfo<Object> routeInfo) {
        MediaType mediaType = response.getContentType().orElse(null);
        if (mediaType == null) {
            mediaType = routeInfo != null ? routeExecutor.resolveDefaultResponseContentType(request, routeInfo) : MediaType.APPLICATION_JSON_TYPE;
            response.contentType(mediaType);
        }
        return mediaType;
    }

    /**
     * @param response The response
     * @return The route that produced it, if any
     */
    @SuppressWarnings("unchecked")
    private static @Nullable RouteInfo<Object> routeInfo(HttpResponse<?> response) {
        Object routeInfoO = RouteAttributes.getRouteInfo(response).orElse(null);
        // usually this is a UriRouteInfo, avoid scalability issues here
        return (RouteInfo<Object>) (routeInfoO instanceof DefaultUrlRouteInfo<?, ?> uri ? uri : (RouteInfo<?>) routeInfoO);
    }

    /**
     * Stream the elements of a {@link BodyElements} body without Reactive Streams: like the
     * elements of a publisher body ({@link #mapToHttpContent}), each written with the writer of
     * its type for the media type of the response, and framed as a JSON array for a JSON media
     * type, through the piece writers of the publisher body: a blocking writer runs on the I/O
     * executor, and a {@code ByteBody} element is written as it is. The elements are pulled one at
     * a time while the connection keeps up. The response is sent once the first element (or the
     * end) is available: a failure of the first element fails the flow, so the error handling of
     * the route answers it, like a failure of a writer.
     *
     * @param request   The request
     * @param response  The response
     * @param elements  The elements
     * @param routeInfo The route, if any
     * @return The encoded response
     */
    private ExecutionFlow<? extends ByteBodyHttpResponse<?>> encodeBodyElements(HttpRequest<?> request,
                                                                                   MutableHttpResponse<?> response,
                                                                                   BodyElements<?> elements,
                                                                                   @Nullable RouteInfo<Object> routeInfo) {
        try {
            ResponseStreams.ElementEncoder encoder = elementEncoder(request, response, routeInfo);
            int highWaterMark = routeExecutor.serverConfiguration.getResponseStream().getHighWaterMark();
            // closing the elements may block, e.g. a database cursor: not on the event loop
            return ResponseStreams.stream(byteBodyFactory, elements, encoder, highWaterMark, ioExecutor())
                .map(body -> ByteBodyHttpResponseWrapper.wrap(response, body));
        } catch (RuntimeException e) {
            // nothing streams the elements. The encoder holds nothing before its first element
            ResponseStreams.discard(elements, byteBodyFactory, ioExecutor());
            return ExecutionFlow.error(e);
        }
    }

    /**
     * The encoder of the elements of a {@link BodyElements} body, see {@link #encodeBodyElements}.
     *
     * @param request   The request
     * @param response  The response
     * @param routeInfo The route, if any
     * @return The encoder
     */
    private ResponseStreams.ElementEncoder elementEncoder(HttpRequest<?> request,
                                                          MutableHttpResponse<?> response,
                                                          @Nullable RouteInfo<Object> routeInfo) {
        MediaType mediaType = bodyElementsMediaType(request, response, routeInfo);
        MediaType finalMediaType = mediaType;
        boolean jsonMediaType = MediaType.EXTENSION_JSON.equals(mediaType.getExtension());
        if (MediaType.TEXT_EVENT_STREAM_TYPE.matches(mediaType)) {
            // the events must reach the client as they are sent
            response.setAttribute(ServerResponseAttributes.SKIP_COMPRESSION, Boolean.TRUE);
        }
        List<MediaType> mediaTypes = List.of(mediaType);
        // like a publisher body: with a route, a JSON array if the declared type of the elements
        // can be one, and the writer of the route; else decided on the first element
        boolean routeJson = routeInfo != null && jsonMediaType && routeInfo.isResponseBodyJsonFormattable();
        AtomicBoolean jsonFormattable = new AtomicBoolean(true);
        BooleanSupplier isJson = routeInfo != null ? () -> routeJson : () -> jsonMediaType && jsonFormattable.get();
        PieceStream pieces = new PieceStream(request, response, isJson);
        return new ResponseStreams.ElementEncoder() {
            /**
             * Only touched by the encoding of one element at a time.
             */
            private boolean first = true;
            /**
             * The class of the last element, with the type and the writer chosen for it: the
             * elements of a body are mostly of one class, and the choice only depends on the
             * class. Only touched by the encoding of one element at a time.
             */
            private @Nullable Class<?> lastClass;
            private @Nullable Argument<Object> lastType;
            private @Nullable MessageBodyWriter<Object> lastWriter;

            @Override
            @SuppressWarnings("unchecked")
            public ExecutionFlow<CloseableByteBody> encode(Object element) {
                MessageBodyWriter<Object> writer = lastWriter;
                Argument<Object> type = lastType;
                if (writer != null && type != null && element.getClass() == lastClass) {
                    return pieces.write(writer, type, finalMediaType, element);
                }
                if (routeInfo != null) {
                    // like mapToHttpContent: the writer of the route, for the declared type
                    writer = routeInfo.getMessageBodyWriter();
                    type = (Argument<Object>) routeInfo.getResponseBodyType();
                    if (writer == null || !type.isInstance(element) || !writer.isWriteable(type, finalMediaType)) {
                        type = fallbackBodyType(type, element);
                        writer = wrap(messageBodyHandlerRegistry.getWriter(type, mediaTypes));
                    }
                } else {
                    type = Argument.ofInstance(element);
                    if (first) {
                        first = false;
                        if (jsonMediaType && !isJsonFormattable(type)) {
                            jsonFormattable.set(false);
                        }
                    }
                    writer = messageBodyHandlerRegistry.getWriter(type, mediaTypes);
                }
                lastClass = element.getClass();
                lastType = type;
                lastWriter = writer;
                return pieces.write(writer, type, finalMediaType, element);
            }

            @Override
            public @Nullable ReadBuffer end(boolean none) {
                if (!isJson.getAsBoolean()) {
                    return null;
                }
                ConcatenatingSubscriber.Separators separators = jsonSeparators();
                ReadBuffer end = none ? separators.empty() : separators.afterLast();
                return end == null ? null : end.duplicate();
            }

            @Override
            public void close() {
                pieces.close();
            }
        };
    }

    /**
     * Pass through a response that already carries its body bytes, e.g. a response of the raw HTTP
     * client returned by a route. The response may be wrapped in {@link HttpResponseWrapper}s, in
     * which case the outermost wrapper provides the status and headers.
     *
     * @param request  The request
     * @param response The response
     * @return The encoded response, or {@code null} if the response does not carry body bytes
     */
    private @Nullable ExecutionFlow<? extends ByteBodyHttpResponse<?>> encodeByteBodyResponse(HttpRequest<?> request, HttpResponse<?> response) {
        ByteBodyHttpResponse<?> byteBodyResponse;
        if (response instanceof ByteBodyHttpResponse<?> direct) {
            byteBodyResponse = direct;
        } else if (response instanceof HttpResponseWrapper<?> wrapper) {
            byteBodyResponse = HttpResponseWrapper.wrappedByteBodyResponse(wrapper);
            if (byteBodyResponse == null) {
                return null;
            }
            if (!objectBodyOfWrappers(response).isEmpty()) {
                // the object body of a wrapper replaces the bytes of the wrapped response
                byteBodyResponse.close();
                return null;
            }
        } else {
            return null;
        }
        if (!byteBodyResponse.hasByteBody()) {
            // an object body replaced the bytes, see MutableByteBodyHttpResponse
            return null;
        }
        if (response.getHeaders() instanceof MutableHttpHeaders headers) {
            // the transfer coding of the connection the bytes were received on (e.g. from an
            // upstream server) does not apply to this one, whose framing the server decides
            headers.remove(HttpHeaders.TRANSFER_ENCODING);
        }
        if (request.getMethod() == HttpMethod.HEAD) {
            // closing a stream may block, and this can run on the event loop
            if (byteBodyResponse.byteBody() instanceof InputStreamByteBody) {
                closeOnIoExecutor(byteBodyResponse);
            } else {
                byteBodyResponse.close();
            }
            return ExecutionFlow.just(ByteBodyHttpResponseWrapper.wrap(response, byteBodyFactory.createEmpty()));
        }
        if (byteBodyResponse == response) {
            return ExecutionFlow.just(byteBodyResponse);
        }
        return ExecutionFlow.just(ByteBodyHttpResponseWrapper.wrap(response, byteBodyResponse.byteBody().move()));
    }

    /**
     * The object body of the outermost wrapper that has one, above the wrapped
     * {@link ByteBodyHttpResponse}.
     *
     * @param response The response
     * @return The body, or empty
     */
    private static Optional<?> objectBodyOfWrappers(HttpResponse<?> response) {
        HttpResponse<?> current = response;
        while (current instanceof HttpResponseWrapper<?> wrapper) {
            Optional<?> body = wrapper.getBody();
            if (body.isPresent()) {
                return body;
            }
            current = wrapper.getDelegate();
        }
        return Optional.empty();
    }

    private ExecutionFlow<? extends ByteBodyHttpResponse<?>> encodeNoBody(HttpRequest<?> request, HttpResponse<?> response, boolean recoverStreamErrors) {
        ExecutionFlow<? extends ByteBodyHttpResponse<?>> flow = encodeNoBody(response);
        return recoverStreamErrors ? recoverStreamError(request, flow) : flow;
    }

    @SuppressWarnings("unchecked")
    private ExecutionFlow<? extends ByteBodyHttpResponse<?>> recoverStreamError(HttpRequest<?> request, ExecutionFlow<? extends ByteBodyHttpResponse<?>> flow) {
        return ((ExecutionFlow<ByteBodyHttpResponse<?>>) flow).onErrorResume(t -> handleStreamingError(request, t));
    }

    /**
     * Encode the given response without body, either because it has none or because this is a HEAD
     * response. The response may still carry a stream that is not visible as its body, e.g. a
     * proxied one: if it fails before its first item, the flow fails, and the caller answers it.
     *
     * @param response The response
     * @return The encoded response
     */
    protected ExecutionFlow<? extends ByteBodyHttpResponse<?>> encodeNoBody(HttpResponse<?> response) {
        if (response instanceof HttpResponseWrapper<?> wrapper) {
            return encodeNoBody(wrapper.getDelegate());
        }

        return ExecutionFlow.just(ByteBodyHttpResponseWrapper.wrap(response, byteBodyFactory.createEmpty()));
    }

    /**
     * Stream the items of a publisher body. The flow completes once the first item is written, or
     * the body ended without items, and fails with a failure before that. The caller answers it.
     *
     * @param request   The request
     * @param response  The response
     * @param body      The publisher
     * @param routeInfo The route, if any
     * @return The encoded response
     */
    private ExecutionFlow<ByteBodyHttpResponse<?>> mapToHttpContent(HttpRequest<?> request,
                                                                    MutableHttpResponse<?> response,
                                                                    Object body,
                                                                    @Nullable RouteInfo<Object> routeInfo) {
        MediaType mediaType = response.getContentType().orElse(null);
        Publisher<Object> bodyPublisher = Publishers.convertToPublisher(conversionService, body);
        ResponsePieces.PieceEncoder<Object> writePiece;
        BooleanSupplier isJson;
        PieceStream pieces;
        if (routeInfo != null) {
            if (mediaType == null) {
                mediaType = routeExecutor.resolveDefaultResponseContentType(request, routeInfo);
                // the pieces are written in this type, so the response announces it, as it does when the
                // route declares a Publisher body (RouteExecutor.processPublisherBody)
                response.contentType(mediaType);
            }
            boolean isJsonRoute = mediaType.getExtension().equals(MediaType.EXTENSION_JSON) && routeInfo.isResponseBodyJsonFormattable();
            isJson = () -> isJsonRoute;
            MediaType finalMediaType = mediaType;
            pieces = new PieceStream(request, response, isJson);
            MessageBodyWriter<Object> routeWriter = routeInfo.getMessageBodyWriter();
            @SuppressWarnings("unchecked")
            Argument<Object> declaredType = (Argument<Object>) routeInfo.getResponseBodyType();
            boolean routeWriterValid = routeWriter != null && routeWriter.isWriteable(declaredType, finalMediaType);
            List<MediaType> mediaTypeList = List.of(finalMediaType);
            writePiece = message -> {
                MessageBodyWriter<Object> messageBodyWriter;
                Argument<Object> responseBodyType;
                if (routeWriter != null && routeWriterValid && declaredType.isInstance(message)) {
                    messageBodyWriter = routeWriter;
                    responseBodyType = declaredType;
                } else {
                    responseBodyType = fallbackBodyType(declaredType, message);
                    messageBodyWriter = wrap(messageBodyHandlerRegistry.getWriter(responseBodyType, mediaTypeList));
                }
                return pieces.writeDirect(messageBodyWriter, responseBodyType, finalMediaType, message);
            };
        } else {
            MediaType finalMediaType = mediaType;
            // A single-value publisher (Mono, Single, Maybe, ...) is one document, not a stream of
            // elements, so it is never framed as an array. This is what the route path does too:
            // RouteExecutor unwraps single publishers before they get here.
            boolean single = Publishers.isSingle(body.getClass());
            boolean isJsonMediaType = !single && finalMediaType != null && MediaType.EXTENSION_JSON.equals(finalMediaType.getExtension());
            // There is no declared response body type here, so whether the items can be formatted
            // as a JSON array is derived from the type of the first item that is actually written,
            // and only the first: the flow below completes once that item has gone through the
            // writer, and the framing has to be settled by then. Later items of another type do not
            // change it, so a mixed stream comes out the same way regardless of timing.
            AtomicBoolean jsonFormattable = new AtomicBoolean(true);
            AtomicBoolean first = new AtomicBoolean(true);
            isJson = () -> isJsonMediaType && jsonFormattable.get();
            pieces = new PieceStream(request, response, isJson);
            writePiece = message -> {
                Argument<Object> type = Argument.ofInstance(message);
                if (isJsonMediaType && first.compareAndSet(true, false) && !isJsonFormattable(type)) {
                    jsonFormattable.set(false);
                }
                MessageBodyWriter<Object> messageBodyWriter = messageBodyHandlerRegistry.getWriter(type, finalMediaType == null ? List.of() : List.of(finalMediaType));
                return pieces.writeDirect(messageBodyWriter, type, finalMediaType == null ? MediaType.ALL_TYPE : finalMediaType, message);
            };
        }

        // items dropped after a cancel are released: the items of the body publisher that were not
        // written yet; the pieces that were written already are closed by the pieces
        ExecutionFlow<Publisher<ByteBody>> piecesFlow = ResponsePieces.writeDirect(bodyPublisher, writePiece, pieces::close, this::discardItem);
        ImperativeExecutionFlow<Publisher<ByteBody>> immediate = piecesFlow.tryComplete();
        if (immediate != null) {
            Throwable error = immediate.getError();
            return error != null
                ? ExecutionFlow.error(error)
                : concatenatePieces(response, isJson, Objects.requireNonNull(immediate.getValue()));
        }
        return piecesFlow.flatMap(items -> concatenatePieces(response, isJson, items));
    }

    /**
     * Concatenate the pieces of a streamed body into the body of the response. The same on both
     * timing paths of {@link #mapToHttpContent}: a failure of the concatenation, whatever its type,
     * is a failed flow, answered by the caller like a failure of the body, and the pieces that the
     * concatenation did not take are abandoned.
     *
     * @param response The response
     * @param isJson   Whether the pieces are the elements of a JSON array
     * @param items    The pieces
     * @return The response
     */
    @SuppressWarnings("java:S1181") // as the mapping of a flow, an Error of a concatenator is answered whenever the first piece arrives
    private ExecutionFlow<ByteBodyHttpResponse<?>> concatenatePieces(MutableHttpResponse<?> response,
                                                                     BooleanSupplier isJson,
                                                                     Publisher<ByteBody> items) {
        CloseableByteBody byteBody;
        try {
            byteBody = isJson.getAsBoolean() ? concatenateJson(items) : concatenate(items);
        } catch (Throwable t) {
            if (items instanceof ResponsePieces<?> pieces) {
                // a concatenation that failed before it subscribed leaves the piece written
                // already, and the body, to the pieces: they close it and cancel the body
                pieces.abandon();
            }
            return ExecutionFlow.error(t);
        }
        return ExecutionFlow.just(ByteBodyHttpResponseWrapper.wrap(response, byteBody));
    }

    /**
     * Release an item of a streamed response body that is dropped without being written.
     *
     * @param item The item, either an item of the body publisher or a written piece
     */
    protected void discardItem(Object item) {
        if (item instanceof CloseableByteBody byteBody) {
            byteBody.close();
        } else if (item instanceof ReferenceCounted referenceCounted) {
            referenceCounted.release();
        }
    }

    /**
     * The type to look up a fallback writer with, when the writer of the route does not write the body
     * in the selected media type. The annotations of the route (for example a JSON view) still apply
     * to a body of the declared type.
     *
     * @param declaredType The declared response body type
     * @param body The body
     * @return The type of the body
     */
    @SuppressWarnings("unchecked")
    private static Argument<Object> fallbackBodyType(Argument<Object> declaredType, Object body) {
        Argument<Object> type = (Argument<Object>) BODY_ARGUMENTS.get(body.getClass());
        if (declaredType.isInstance(body) && !declaredType.getAnnotationMetadata().isEmpty()) {
            return type.withAnnotationMetadata(declaredType.getAnnotationMetadata());
        }
        return type;
    }

    /**
     * Whether items of the given type can be formatted as the elements of a JSON array. Mirrors
     * {@link RouteInfo#isResponseBodyJsonFormattable()} for responses that have no route.
     *
     * @param type The item type
     * @return {@code true} if the items may be joined into a JSON array
     * @since 5.3.0
     */
    protected boolean isJsonFormattable(Argument<?> type) {
        // it would be nice to support netty ByteBuf here, but it's not clear how.
        // A ByteBody is raw bytes too: the writer passes it through unchanged, so framing it
        // would splice brackets and commas into a byte stream.
        return !(type.getType() == byte[].class
            || ByteBuffer.class.isAssignableFrom(type.getType())
            || ByteBody.class.isAssignableFrom(type.getType()));
    }

    /**
     * @see ConcatenatingSubscriber#concatenate
     * @param items The items
     * @return The concatenated body
     */
    protected CloseableByteBody concatenate(Publisher<ByteBody> items) {
        return ConcatenatingSubscriber.concatenate(byteBodyFactory, items, ConcatenatingSubscriber.Separators.NONE);
    }

    /**
     * The separators that frame the pieces of a JSON array response. Those in front of the pieces
     * are written by the {@link PieceWriter}s, those that go with the completion by
     * {@link #concatenateJson}.
     *
     * @return The separators
     * @since 5.3.0
     */
    protected ConcatenatingSubscriber.Separators jsonSeparators() {
        return ConcatenatingSubscriber.Separators.JDK_JSON;
    }

    /**
     * Concatenate the pieces of a JSON array response. The pieces already carry the separators in
     * front of them, see {@link #jsonSeparators()}, so only the trailing ones are added here.
     *
     * @see ConcatenatingSubscriber#concatenate
     * @param items The items
     * @return The concatenated body
     */
    protected CloseableByteBody concatenateJson(Publisher<ByteBody> items) {
        return ConcatenatingSubscriber.concatenate(byteBodyFactory, items, jsonSeparators().trailingOnly());
    }

    /**
     * Handle an error that happened before the first item of a streaming response, when there is
     * no error handling of the route to answer it, e.g. for a streamed error response.
     *
     * @param request The request
     * @param t The error
     * @return The encoded error response
     */
    protected final ExecutionFlow<? extends ByteBodyHttpResponse<?>> handleStreamingError(HttpRequest<?> request, Throwable t) {
        // limited error handling
        MutableHttpResponse<?> errorResponse;
        if (t instanceof ConversionErrorException cee && cee.getCause() instanceof JsonSyntaxException jse) {
            // with delayed parsing, json syntax errors show up as conversion errors
            t = jse;
        }
        if (t instanceof JsonSyntaxException) {
            // a syntax error in a streamed request body is the client's fault, not the server's.
            // Answer it the way JsonExceptionHandler does for a fully buffered body, so the error
            // body has the same shape whether or not the body was streamed
            errorResponse = createJsonSyntaxErrorResponse(request, t);
        } else if (t instanceof HttpStatusException hse) {
            errorResponse = HttpResponse.status(hse.getStatus());
            if (hse.getBody().isPresent()) {
                errorResponse.body(hse.getBody().get());
            } else if (hse.getMessage() != null) {
                errorResponse.body(hse.getMessage());
            }
        } else if (t instanceof ContentLengthExceededException) {
            // a streamed request body over the size limit, answered like ContentLengthExceededHandler
            // does for a body that is read before the route returns
            errorResponse = createContentLengthExceededResponse(request, t);
        } else {
            errorResponse = routeExecutor.createDefaultErrorResponse(request, t);
        }
        // the writer of the error response may fail too, e.g. with a CodecException: answer the
        // default error response for that failure then, like encodeHttpResponseSafe
        Throwable cause = t;
        ExecutionFlow<? extends ByteBodyHttpResponse<?>> flow;
        try {
            flow = encodeHttpResponse(request, errorResponse, true);
        } catch (Throwable e) {
            return encodeDefaultErrorResponse(request, suppress(e, cause));
        }
        return flow.onErrorResume(e -> (ExecutionFlow) encodeDefaultErrorResponse(request, suppress(e, cause)));
    }

    private static Throwable suppress(Throwable e, Throwable cause) {
        if (e != cause) {
            e.addSuppressed(cause);
        }
        return e;
    }

    private MutableHttpResponse<?> createContentLengthExceededResponse(HttpRequest<?> request, Throwable t) {
        return processErrorResponse(request, HttpResponse.status(HttpStatus.REQUEST_ENTITY_TOO_LARGE), ErrorContext.builder(request)
            .cause(t)
            .errorMessage(Objects.requireNonNullElse(t.getMessage(), "Unknown error"))
            .build());
    }

    private MutableHttpResponse<?> createJsonSyntaxErrorResponse(HttpRequest<?> request, Throwable t) {
        return processErrorResponse(request, HttpResponse.status(HttpStatus.BAD_REQUEST, "Invalid JSON"), ErrorContext.builder(request)
            .cause(t)
            .error(new Error() {
                @Override
                public String getMessage() {
                    return "Invalid JSON: " + t.getMessage();
                }

                @Override
                public Optional<String> getTitle() {
                    return Optional.of("Invalid JSON");
                }
            })
            .build());
    }

    private MutableHttpResponse<?> processErrorResponse(HttpRequest<?> request, MutableHttpResponse<?> response, ErrorContext errorContext) {
        try {
            response = routeExecutor.getErrorResponseProcessor().processResponse(errorContext, response);
        } catch (Exception e) {
            routeExecutor.logException(e);
        }
        if (response.getContentType().isEmpty() && request.getMethod() != HttpMethod.HEAD) {
            response.contentType(MediaType.APPLICATION_JSON_TYPE);
        }
        return response;
    }

    private <T> ExecutionFlow<ByteBodyHttpResponse<?>> buildFinalResponse(HttpRequest<?> nettyRequest,
                                                                           MutableHttpResponse<T> response,
                                                                           Argument<T> responseBodyType,
                                                                          MediaType mediaType,
                                                                          T body,
                                                                          MessageBodyWriter<T> messageBodyWriter,
                                                                          boolean onIoExecutor) {
        if (!onIoExecutor && messageBodyWriter.isBlocking()) {
            return ExecutionFlow.async(ioExecutor(), () -> buildFinalResponse(nettyRequest, response, responseBodyType, mediaType, body, messageBodyWriter, true));
        }

        // a failure of the writer, a CodecException like a serialization failure as well as any
        // other exception, is left to the caller: encodeHttpResponseSafe hands it to the write
        // error handler, i.e. the exception handlers and the error routes, or answers the
        // default error response
        return ExecutionFlow.just(wrap(messageBodyWriter)
            .write(byteBodyFactory, nettyRequest, response, responseBodyType, mediaType, body));
    }

    /**
     * Whether the body that a route returned for a HEAD request is a single object, written
     * whole: the writer gives the headers and the length a GET request would get. A stream is
     * not written, and a reference counted body is released already.
     *
     * @param body The body moved aside by the route executor
     * @return Whether to write the body to know the headers of the response
     */
    private static boolean isFullHeadBody(Object body) {
        return !(body instanceof BodyElements<?>)
            && !(body instanceof ReferenceCounted)
            && !(body instanceof io.micronaut.http.body.ByteBody)
            && !Publishers.isConvertibleToPublisher(body);
    }

    private static boolean isImplicitlyEmptyBody(Object body) {
        return body instanceof byte[] bytes && bytes.length == 0;
    }

    /**
     * The pieces of one streamed response. Opens a {@link PieceWriter} for the writer and type of
     * the pieces and keeps it for as long as the pieces are written with the same writer and type,
     * so that the writer can keep its state, e.g. the generator of the JSON mapper, across the
     * pieces. Also puts the separators of the JSON array framing in front of the pieces.
     */
    private final class PieceStream {
        private final HttpRequest<?> request;
        private final HttpResponse<?> response;
        private final BooleanSupplier isJson;

        private boolean first = true;
        private ConcatenatingSubscriber.@Nullable Separators separators;
        private @Nullable MessageBodyWriter<Object> writer;
        private @Nullable Argument<Object> type;
        private @Nullable PieceWriter<Object> pieceWriter;
        private boolean closed;
        /**
         * Whether a piece is being written. The piece writer is then only touched by that write.
         */
        private boolean writing;

        PieceStream(HttpRequest<?> request, HttpResponse<?> response, BooleanSupplier isJson) {
            this.request = request;
            this.response = response;
            this.isJson = isJson;
        }

        ExecutionFlow<CloseableByteBody> write(MessageBodyWriter<Object> writer, Argument<Object> type, MediaType mediaType, Object object) {
            if (writer.isBlocking()) {
                return ExecutionFlow.async(ioExecutor(), () -> ExecutionFlow.just(writeSync(writer, type, mediaType, object)));
            } else {
                return ExecutionFlow.just(writeSync(writer, type, mediaType, object));
            }
        }

        Object writeDirect(MessageBodyWriter<Object> writer, Argument<Object> type, MediaType mediaType, Object object) {
            if (writer.isBlocking()) {
                return ExecutionFlow.async(ioExecutor(), () -> ExecutionFlow.just(writeSync(writer, type, mediaType, object)));
            }
            return writeSync(writer, type, mediaType, object);
        }

        /**
         * The pieces are written one after the other, but a response can be discarded while a
         * piece is being written, on another thread if the writer is blocking. The state is
         * guarded by this monitor, but the piece writer is opened, written and closed outside of
         * it, so that {@link #close()} never waits for a write: a piece writer that is in use when
         * the stream is closed is closed by the write once it is done.
         */
        private CloseableByteBody writeSync(MessageBodyWriter<Object> writer, Argument<Object> type, MediaType mediaType, Object object) {
            PieceWriter<Object> replaced = null;
            ReadBuffer separator = null;
            CloseableByteBody piece;
            boolean discard;
            synchronized (this) {
                if (closed) {
                    // the response was discarded while this piece was on its way. The piece is
                    // dropped, so there is no point in writing it
                    return byteBodyFactory.createEmpty();
                }
                writing = true;
                Argument<Object> currentType = this.type;
                if (pieceWriter == null || this.writer != writer || currentType == null || !(currentType == type || currentType.equalsType(type))) {
                    replaced = pieceWriter;
                    pieceWriter = null;
                }
                if (first) {
                    first = false;
                    // whether the pieces are framed as a JSON array is settled by the time the first
                    // piece is written, see mapToHttpContent
                    separators = isJson.getAsBoolean() ? jsonSeparators() :
                        MediaType.APPLICATION_JSON_STREAM_TYPE.matches(mediaType) && isJsonFormattable(type) && !(object instanceof CharSequence) ? JSON_STREAM_SEPARATORS : null;
                    if (separators != null) {
                        separator = separators.beforeFirst();
                    }
                } else if (separators != null) {
                    separator = separators.between();
                }
            }
            try {
                if (replaced != null) {
                    replaced.close();
                }
                // only this write touches the piece writer until writing is reset
                PieceWriter<Object> current = pieceWriter;
                if (current == null) {
                    current = wrap(writer).openPieceWriter(byteBodyFactory, request, response, type, mediaType);
                    pieceWriter = current;
                    this.writer = writer;
                    this.type = type;
                }
                piece = current.writePiece(separator, object);
            } finally {
                PieceWriter<Object> discarded = null;
                synchronized (this) {
                    writing = false;
                    discard = closed;
                    if (closed) {
                        discarded = pieceWriter;
                        pieceWriter = null;
                    }
                }
                if (discarded != null) {
                    discarded.close();
                }
            }
            if (discard) {
                // the response was discarded while this piece was written, nobody reads it
                piece.close();
                return byteBodyFactory.createEmpty();
            }
            return piece;
        }

        void close() {
            PieceWriter<Object> discarded = null;
            synchronized (this) {
                if (closed) {
                    return;
                }
                closed = true;
                if (!writing) {
                    discarded = pieceWriter;
                    pieceWriter = null;
                }
            }
            if (discarded != null) {
                discarded.close();
            }
        }
    }

}
