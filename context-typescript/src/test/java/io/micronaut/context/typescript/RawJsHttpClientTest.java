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
package io.micronaut.context.typescript;

import io.micronaut.core.io.buffer.ByteArrayBufferFactory;
import io.micronaut.core.io.buffer.ReadBuffer;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.core.propagation.PropagatedContextElement;
import io.micronaut.http.ByteBodyHttpResponseWrapper;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpResponseWrapper;
import io.micronaut.http.body.ByteBodyFactory;
import io.micronaut.http.body.CloseableByteBody;
import io.micronaut.http.body.stream.BodySizeLimits;
import io.micronaut.http.client.DefaultHttpClientConfiguration;
import io.micronaut.http.client.RawHttpClient;
import io.micronaut.http.client.RawRequestOptions;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.graalvm.polyglot.proxy.ProxyObject;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.reactivestreams.Publisher;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What sends a fetch with the HTTP client of Micronaut gives up a request and a response that JavaScript gives up:
 * a request that is cancelled is not sent, and a body that is not read is discarded.
 */
class RawJsHttpClientTest extends AbstractJsApiTest {

    private final ByteBodyFactory bodies = ByteBodyFactory.createDefault(ByteArrayBufferFactory.INSTANCE);
    private final HeldClient held = new HeldClient();
    private final DefaultHttpClientConfiguration configuration = new DefaultHttpClientConfiguration();
    private final RawJsHttpClient client = new RawJsHttpClient(() -> held, () -> configuration);
    private final Body body = new Body();
    private @Nullable Value listener;

    // JavaScript follows a redirect itself, where the client is configured to, so that the response knows its URL
    @Test
    void aRequestIsSentWithoutTheClientFollowingRedirects() throws Exception {
        send();
        held.subscriber.get(10, TimeUnit.SECONDS);

        assertFalse(held.options.get(10, TimeUnit.SECONDS).isFollowRedirects());
    }

    @Test
    void whetherRedirectsAreFollowedIsConfiguredForTheClient() {
        assertTrue(client.followsRedirects());
        configuration.setFollowRedirects(false);
        assertFalse(client.followsRedirects());
    }

    @Test
    void aRequestThatIsCancelledBeforeTheClientIsReadyForItIsNotSent() throws Exception {
        ProxyObject control = send();
        call(control, "cancel");

        // the client hands over the subscription on a thread of its own, after the request was given up
        Requested subscription = new Requested();
        held.subscriber.get(10, TimeUnit.SECONDS).onSubscribe(subscription);

        assertEquals("requested 0, cancelled", subscription.toString());
    }

    @Test
    void aRequestThatIsCancelledWhileItIsSentIsCancelled() throws Exception {
        ProxyObject control = send();
        Requested subscription = new Requested();
        held.subscriber.get(10, TimeUnit.SECONDS).onSubscribe(subscription);
        assertEquals("requested 1", subscription.toString());

        call(control, "cancel");

        assertEquals("requested 1, cancelled", subscription.toString());
    }

    @Test
    void aBodyThatIsCancelledBeforeAPartOfItWasAskedForIsDiscarded() throws Exception {
        ProxyObject control = send();
        answer();
        assertEquals("head 200 true", events());

        call(control, "cancel");

        assertTrue(body.discarded.get(), "The body is neither read nor discarded: its connection waits for a reader");
        assertEquals("head 200 true", events());
    }

    @Test
    void aBodyThatNothingHoldsAnyMoreIsDiscardedByWhatTheRequestHandsOutForIt() throws Exception {
        ProxyObject control = send();
        answer();
        assertEquals("head 200 true", events());
        assertFalse(body.discarded.get());

        // what JavaScript keeps for the day nothing holds the body of the response
        call(control, "unread");

        assertTrue(body.discarded.get());
    }

    @Test
    void aBodyThatIsReadIsNotDiscardedAsOneThatNothingReads() throws Exception {
        ProxyObject control = send();
        answer();
        call(control, "pull");
        call(control, "unread");
        assertFalse(body.discarded.get());

        Subscriber<? super ReadBuffer> reader = body.reader.get(10, TimeUnit.SECONDS);
        reader.onNext(bodies.readBufferFactory().adapt("part".getBytes(StandardCharsets.UTF_8)));
        reader.onComplete();

        assertEquals("head 200 true, chunk 4, end", events());
        assertFalse(body.discarded.get());
    }

    @Test
    void aBodyThatIsCancelledWhileItIsReadIsCancelledWhereItComesFrom() throws Exception {
        ProxyObject control = send();
        answer();
        call(control, "pull");
        body.reader.get(10, TimeUnit.SECONDS);
        assertTrue(body.requested.get() > 0);

        call(control, "cancel");

        assertTrue(body.cancelled.get());
    }

    // A graceful shutdown waits for what JavaScript awaits of a request: its head, and each part of the body it pulled
    @Test
    void whatJavaScriptAwaitsOfARequestIsUnfinishedUntilItArrives() throws Exception {
        ProxyObject control = send();
        assertEquals(1, unfinished());
        answer();
        assertEquals("head 200 true", events());
        assertEquals(0, unfinished());

        call(control, "pull");
        assertEquals(1, unfinished());
        Subscriber<? super ReadBuffer> reader = body.reader.get(10, TimeUnit.SECONDS);
        reader.onNext(bodies.readBufferFactory().adapt("part".getBytes(StandardCharsets.UTF_8)));
        assertEquals("head 200 true, chunk 4", events());
        assertEquals(0, unfinished());

        call(control, "pull");
        assertEquals(1, unfinished());
        reader.onComplete();
        assertEquals("head 200 true, chunk 4, end", events());
        assertEquals(0, unfinished());
    }

    @Test
    void aRequestThatFailsOrIsCancelledIsNotAwaitedAnyMore() throws Exception {
        send();
        held.subscriber.get(10, TimeUnit.SECONDS).onError(new IllegalStateException("refused"));
        assertEquals("error refused", events());
        assertEquals(0, unfinished());

        ProxyObject control = send();
        call(control, "cancel");
        assertEquals(0, unfinished());
    }

    @Test
    void aResponseWithoutABodyIsClosedOnceItsHeadIsRead() throws Exception {
        send();
        Subscriber<? super HttpResponse<?>> subscriber = held.subscriber.get(10, TimeUnit.SECONDS);
        subscriber.onSubscribe(new Requested());
        AtomicBoolean closed = new AtomicBoolean();
        subscriber.onNext(new Closing(HttpResponse.noContent(), closed));
        subscriber.onComplete();

        assertEquals("head 204 false", events());
        assertTrue(closed.get(), "A response without a body is never read, and nothing else closes it");
        assertEquals(0, unfinished());
    }

    // The client tells of the response on a thread of its own, whose propagated context is not that of the call
    @Test
    void whatTheClientTellsRunsWithTheContextOfTheCallThatFetched() throws Exception {
        JsEventLoop loop = group.loops().get(0);
        CompletableFuture<String> told = new CompletableFuture<>();
        PropagatedContext.empty().plus(new Named("the call that fetched")).propagate(() -> loop.submit(() -> {
            Value heard = loop.context().asValue(ProxyObject.fromMap(Map.of("head", (ProxyExecutable) arguments -> {
                told.complete(PropagatedContext.getOrEmpty().find(Named.class).map(Named::name).orElse("none"));
                return null;
            })));
            return client.send(loop, "GET", "http://localhost/", new String[0], null, heard);
        })).get(10, TimeUnit.SECONDS);

        PropagatedContext.empty().plus(new Named("the thread of the client")).propagate(() -> {
            try {
                answer();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });

        assertEquals("the call that fetched", told.get(10, TimeUnit.SECONDS));
    }

    private record Named(String name) implements PropagatedContextElement {
    }

    private int unfinished() throws Exception {
        JsEventLoop loop = group.loops().get(0);
        return loop.submit(loop::unfinished).get(10, TimeUnit.SECONDS);
    }

    // A response that is closed, and has no bytes of its own
    private static final class Closing extends HttpResponseWrapper<Object> implements AutoCloseable {
        private final AtomicBoolean closed;

        Closing(HttpResponse<Object> response, AtomicBoolean closed) {
            super(response);
            this.closed = closed;
        }

        @Override
        public void close() {
            closed.set(true);
        }
    }

    // Sends a request on the loop, with a listener that notes what it is told
    private ProxyObject send() throws Exception {
        JsEventLoop loop = group.loops().get(0);
        return loop.submit(() -> {
            listener = loop.newContext(builder -> { }).eval("js", """
                ({
                    events: [],
                    head(status, reason, headers, hasBody) { this.events.push("head " + status + " " + hasBody); },
                    chunk(bytes) { this.events.push("chunk " + new Uint8Array(new ArrayBuffer(bytes)).length); },
                    end() { this.events.push("end"); },
                    error(message) { this.events.push("error " + message); }
                })
                """);
            return client.send(loop, "GET", "http://localhost/", new String[0], null, listener);
        }).get(10, TimeUnit.SECONDS);
    }

    // The client answers with a response whose body is a stream
    private void answer() throws Exception {
        Subscriber<? super HttpResponse<?>> subscriber = held.subscriber.get(10, TimeUnit.SECONDS);
        subscriber.onSubscribe(new Requested());
        CloseableByteBody bytes = bodies.adapt(body, BodySizeLimits.UNLIMITED, null, () -> body.discarded.set(true));
        subscriber.onNext(ByteBodyHttpResponseWrapper.wrap(HttpResponse.ok(), bytes));
        subscriber.onComplete();
    }

    private void call(ProxyObject control, String member) throws Exception {
        group.loops().get(0).submit(() -> ((ProxyExecutable) control.getMember(member)).execute()).get(10, TimeUnit.SECONDS);
    }

    // What the listener was told, once the loop has done what it was handed before
    private String events() throws Exception {
        return group.loops().get(0).submit(() -> {
            Value told = java.util.Objects.requireNonNull(listener);
            return told.getMember("events").invokeMember("join", ", ").asString();
        }).get(10, TimeUnit.SECONDS);
    }

    // A client that hands over the subscriber of the request and sends nothing
    private static final class HeldClient implements RawHttpClient {
        final CompletableFuture<Subscriber<? super HttpResponse<?>>> subscriber = new CompletableFuture<>();
        final CompletableFuture<RawRequestOptions> options = new CompletableFuture<>();

        @Override
        public Publisher<? extends HttpResponse<?>> exchange(HttpRequest<?> request, @Nullable CloseableByteBody requestBody, @Nullable Thread blockedThread, RawRequestOptions options) {
            this.options.complete(options);
            return exchange(request, requestBody, blockedThread);
        }

        @Override
        public Publisher<? extends HttpResponse<?>> exchange(HttpRequest<?> request, @Nullable CloseableByteBody requestBody, @Nullable Thread blockedThread) {
            Publisher<HttpResponse<?>> response = subscriber::complete;
            return response;
        }

        @Override
        public void close() {
        }
    }

    // The bytes of a response, which notes what whoever reads them asks for
    private static final class Body implements Publisher<ReadBuffer> {
        final CompletableFuture<Subscriber<? super ReadBuffer>> reader = new CompletableFuture<>();
        final AtomicBoolean discarded = new AtomicBoolean();
        final AtomicBoolean cancelled = new AtomicBoolean();
        final AtomicLong requested = new AtomicLong();

        @Override
        public void subscribe(Subscriber<? super ReadBuffer> subscriber) {
            subscriber.onSubscribe(new Subscription() {
                @Override
                public void request(long n) {
                    requested.addAndGet(n);
                    reader.complete(subscriber);
                }

                @Override
                public void cancel() {
                    cancelled.set(true);
                }
            });
        }
    }

    private static final class Requested implements Subscription {
        private final AtomicLong requested = new AtomicLong();
        private final AtomicBoolean cancelled = new AtomicBoolean();

        @Override
        public void request(long n) {
            requested.addAndGet(n);
        }

        @Override
        public void cancel() {
            cancelled.set(true);
        }

        @Override
        public String toString() {
            return "requested " + requested.get() + (cancelled.get() ? ", cancelled" : "");
        }
    }
}
