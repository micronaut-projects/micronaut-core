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
package io.micronaut.http;

import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.io.buffer.ByteArrayBufferFactory;
import io.micronaut.http.body.ByteBody;
import io.micronaut.http.body.ByteBodyFactory;
import org.jspecify.annotations.Nullable;

import java.net.SocketAddress;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;

/**
 * This interface extends {@link HttpRequest} with methods that are specific to a request received
 * by an HTTP server.
 *
 * @param <B> The body type
 */
@Experimental
public interface ServerHttpRequest<B> extends HttpRequest<B> {
    /**
     * Get the bytes of the body. The body is owned by the request, so the caller should generally
     * not close it or do any primary operations. The body is usually consumed by the argument
     * binder of the controller, e.g. if it has a {@code @Body} argument. If you want to use the
     * body, {@link ByteBody#split(ByteBody.SplitBackpressureMode)} it first.
     *
     * @return The body bytes of this request
     */
    ByteBody byteBody();

    /**
     * Get the trailers of the body of this request: the header fields that follow the body of a
     * chunked HTTP/1 request or of an HTTP/2 stream, e.g. {@code grpc-status}. This is
     * {@code byteBody().trailers()}, see {@link ByteBody#trailers()}.
     * <p>The returned stage completes once the body has been read to its end, with empty headers
     * if the request carried no trailers. Read the body first, e.g. with a {@code @Body} argument
     * of the route, or a {@link ByteBody#split() split} of {@link #byteBody()}; the stage of a
     * body that is never read may never complete.
     *
     * @return The trailers of the body of this request
     * @since 5.3.3
     */
    default CompletionStage<HttpHeaders> trailers() {
        return byteBody().trailers();
    }

    /**
     * Get a {@link ByteBodyFactory} that can be used to construct an efficient response to this
     * request.
     *
     * @return The body factory
     */
    default ByteBodyFactory byteBodyFactory() {
        return ByteBodyFactory.createDefault(ByteArrayBufferFactory.INSTANCE);
    }

    /**
     * Run a callback once the response to this request is done: the final write of the response
     * to the connection completed or failed, or the client went away before the response was
     * written, also while the route has not answered yet. The failure is {@code null} if the
     * response was written, else it is the error that the route failed with and that was answered
     * with the default error response, the failure of writing the response, or a
     * {@link io.micronaut.http.exceptions.ConnectionClosedException} if the client went away.
     * The callback does not cancel or wait for the work of the route.
     * <p>The callback runs once. Unlike a listener of {@code HttpRequestTerminatedEvent}, it costs
     * nothing for the requests that do not register one.
     *
     * <p><b>Threading.</b> The callback runs on the Netty event loop of the connection, directly
     * after the final write completes, the client went away, or the request was cleaned up. If the
     * response is done while the callback is being registered, it can run on the registering
     * thread instead. The event loop also serves the other requests and connections assigned to
     * it, so the callback must not block: no blocking IO (e.g. JDBC, blocking HTTP calls, file
     * IO) and no long CPU-intensive work, which would delay every other connection of that event
     * loop. Non-blocking work, e.g. completing a future, counting a metric or logging, is fine;
     * hand anything else to an executor, e.g. the {@code TaskExecutors.BLOCKING} executor.
     *
     * <p>Register before the response is handed to the connection, e.g. in the route, a filter
     * before it continues, or a response filter: once the final write of the response was issued
     * without a registration, its outcome cannot be told, and the registration is refused, even
     * while that write is still in progress. For a WebSocket upgrade request that is upgraded, the
     * response is done when the upgrade request is released, at the end of the session.
     *
     * @param callback The callback, given the failure of the response, if any
     * @return {@code false} if the server does not support this, or the final write of the
     * response was already issued, so the callback will not run
     * @since 5.3.0
     */
    @Experimental
    default boolean whenResponseCompleted(Consumer<@Nullable Throwable> callback) {
        return false;
    }

    /**
     * Run a callback when the client abandons this request before its response is written: the
     * client closed the HTTP/1.1 connection, or reset the HTTP/2 stream of the request. This lets
     * a route that answers asynchronously stop its work, e.g. cancel a pending
     * {@link java.util.concurrent.CompletableFuture}. The callback runs at most once. It is
     * removed when the response is done.
     *
     * <p><b>Threading.</b> The callback runs on the Netty event loop of the connection, when the
     * close of the connection or the reset of the stream is seen, or on the registering thread if
     * the request was abandoned already. As for {@link #whenResponseCompleted}, it must not block
     * the event loop: cancelling a future or setting a flag is fine; blocking IO or long
     * CPU-intensive work belongs on an executor.
     *
     * <p>Like {@link #whenResponseCompleted}, register before the response is handed to the
     * connection: a callback registered after the final write was issued without a registration
     * is refused, since it could not be kept while that write is in progress.
     *
     * @param callback The callback
     * @return Removes the callback, or {@code null} if the server cannot tell when the client goes
     * away, or the final write of the response was already issued
     * @since 5.3.0
     */
    @Experimental
    default @Nullable Runnable whenAbandoned(Runnable callback) {
        return null;
    }

    /**
     * The address the listener that accepted the connection of this request is bound to, such as
     * {@code 127.0.0.1:8080} for a listener on the loopback interface, or the wildcard address
     * {@code 0.0.0.0:8080} for one on every interface. Unlike {@link #getServerAddress()}, which is
     * the address the connection arrived at, it tells whether the server can be reached from other
     * machines through this listener.
     *
     * @return The address, or {@code null} if the server does not tell
     * @since 5.3.0
     */
    @Experimental
    default @Nullable SocketAddress getListenerAddress() {
        return null;
    }
}
