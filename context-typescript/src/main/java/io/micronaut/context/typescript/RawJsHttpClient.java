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

import io.micronaut.context.BeanProvider;
import io.micronaut.context.annotation.BootstrapContextCompatible;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.io.buffer.ByteArrayBufferFactory;
import io.micronaut.core.io.buffer.ReadBuffer;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.http.ByteBodyHttpResponse;
import io.micronaut.http.HttpMethod;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.body.ByteBodyFactory;
import io.micronaut.http.client.HttpClientConfiguration;
import io.micronaut.http.client.RawHttpClient;
import io.micronaut.http.client.RawRequestOptions;
import jakarta.inject.Singleton;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyArray;
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.graalvm.polyglot.proxy.ProxyObject;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Sends what JavaScript fetches with the HTTP client of Micronaut. The response is read as the stream of JavaScript
 * asks for it, a part at a time.
 */
@Singleton
@BootstrapContextCompatible
@Requires(classes = RawHttpClient.class)
@Internal
final class RawJsHttpClient implements JsHttpClient {

    // JavaScript follows a redirect itself, so that the response knows where it came from
    private static final RawRequestOptions NOT_FOLLOWING = RawRequestOptions.builder().followRedirects(false).build();

    private final BeanProvider<RawHttpClient> clients;
    private final BeanProvider<HttpClientConfiguration> configurations;
    private final ByteBodyFactory bodies = ByteBodyFactory.createDefault(ByteArrayBufferFactory.INSTANCE);
    private final AtomicReference<@Nullable RawHttpClient> client = new AtomicReference<>();

    RawJsHttpClient(BeanProvider<RawHttpClient> clients, BeanProvider<HttpClientConfiguration> configurations) {
        this.clients = clients;
        this.configurations = configurations;
    }

    @Override
    public boolean isAvailable() {
        return clients.isPresent();
    }

    @Override
    public boolean followsRedirects() {
        return configurations.find(null).map(HttpClientConfiguration::isFollowRedirects).orElse(true);
    }

    @Override
    @SuppressWarnings("resource") // the client is the registry's, which closes it with the application
    public ProxyObject send(JsEventLoop loop, String method, String url, String[] headers, byte @Nullable [] body, Value listener) {
        Exchange exchange = new Exchange(loop, listener);
        try {
            MutableHttpRequest<Object> request = HttpRequest.create(HttpMethod.parse(method), url, method);
            for (int i = 0; i < headers.length; i += 2) {
                request.header(headers[i], headers[i + 1]);
            }
            RawHttpClient sending = client();
            Publisher<? extends HttpResponse<?>> response;
            try {
                response = sending.exchange(request, body == null ? null : bodies.adapt(body), null, NOT_FOLLOWING);
            } catch (UnsupportedOperationException e) {
                // a client that takes no options follows redirects as it is configured to, and JavaScript is given
                // what the last one answered
                response = sending.exchange(request, body == null ? null : bodies.adapt(body), null);
            }
            response.subscribe(exchange);
        } catch (RuntimeException e) {
            exchange.onError(e);
        }
        return ProxyObject.fromMap(Map.of(
            "pull", (ProxyExecutable) arguments -> {
                exchange.pull();
                return null;
            },
            "cancel", (ProxyExecutable) arguments -> exchange.cancel(),
            "unread", exchange.unread));
    }

    private RawHttpClient client() {
        RawHttpClient known = client.get();
        if (known == null) {
            synchronized (this) {
                known = client.get();
                if (known == null) {
                    // Asked for once. It is the client the application has for no service in particular, which
                    // the registry of clients keeps and closes with the application: it is not closed here.
                    known = clients.get();
                    client.set(known);
                }
            }
        }
        return known;
    }

    /**
     * One request. Its state is read and written on the thread of the loop, but for the subscription of the response,
     * which arrives on a thread of the client. What the client tells of the response runs on the loop in the order
     * the client told it, and with the propagated context of the call that fetched, not that of the thread of the
     * client. What JavaScript awaits of the request, its head and each part of its body it pulled, the loop has
     * begun and not finished.
     */
    private static final class Exchange implements Subscriber<HttpResponse<?>> {
        private final JsEventLoop loop;
        private final Value listener;
        private final @Nullable PropagatedContext context;
        private final JsOrderedTasks told;
        // the response while no part of its body was asked for, which JavaScript is handed
        private final Unread unread = new Unread();
        // the subscription of the response, which the client hands over on a thread of its own, and whether the
        // request was given up are read and written with the lock of this object
        private @Nullable Subscription response;
        private boolean cancelled;
        private @Nullable HttpResponse<?> received;
        private @Nullable Subscription parts;
        private int asked;
        private boolean subscribed;
        private boolean over;
        // what JavaScript awaits of the request: the head, and each part it pulled
        private int awaited;

        // To be created on the loop's thread, by the call that fetches
        Exchange(JsEventLoop loop, Value listener) {
            this.loop = loop;
            this.listener = listener;
            this.context = JsPropagation.current();
            this.told = new JsOrderedTasks(loop);
            awaits();
        }

        @Override
        public synchronized void onSubscribe(Subscription subscription) {
            if (cancelled) {
                // the request was given up before the client was ready to send it
                subscription.cancel();
                return;
            }
            response = subscription;
            subscription.request(1);
        }

        @Override
        public void onNext(HttpResponse<?> answered) {
            if (!onLoop(ignored -> head(answered))) {
                close(answered);
            }
        }

        @Override
        public void onError(Throwable failure) {
            onLoop(ignored -> failed(failure));
        }

        private void failed(Throwable failure) {
            try {
                if (!over) {
                    over = true;
                    String message = failure.getMessage();
                    listener.invokeMember("error", message == null ? failure.toString() : message, failure);
                }
            } finally {
                answeredAll();
            }
        }

        @Override
        public void onComplete() {
            onLoop(ignored -> {
                if (received != null) {
                    return;
                }
                try {
                    if (!over) {
                        over = true;
                        listener.invokeMember("error", "there was no response", null);
                    }
                } finally {
                    answeredAll();
                }
            });
        }

        private void head(HttpResponse<?> answered) {
            received = answered;
            if (over) {
                close(answered);
                answeredAll();
                return;
            }
            List<Object> headers = new ArrayList<>();
            answered.getHeaders().forEach((name, values) -> values.forEach(value -> {
                headers.add(name);
                headers.add(value);
            }));
            boolean hasBody = answered instanceof ByteBodyHttpResponse<?> bytes && bytes.hasByteBody();
            if (hasBody) {
                // The body is not taken for reading before a part of it is asked for. Once it is, closing the
                // response discards nothing, and a body cancelled before its first part would wait for a reader.
                unread.response = (ByteBodyHttpResponse<?>) answered;
            } else {
                // a response without a body is done with once its head is read
                close(answered);
            }
            try {
                listener.invokeMember("head", answered.code(), answered.reason(), ProxyArray.fromList(headers), hasBody);
            } finally {
                answered();
            }
        }

        void pull() {
            if (over) {
                return;
            }
            if (!subscribed) {
                ByteBodyHttpResponse<?> answered = unread.take();
                if (answered != null) {
                    subscribed = true;
                    asked++;
                    awaits();
                    try {
                        answered.byteBody().toReadBufferPublisher().subscribe(new Parts());
                    } catch (RuntimeException e) {
                        // the body cannot be read, and is given up
                        close(answered);
                        failed(e);
                    }
                }
            } else if (parts != null) {
                awaits();
                parts.request(1);
            } else {
                awaits();
                asked++;
            }
        }

        // JavaScript awaits something of the request
        private void awaits() {
            awaited++;
            loop.began();
        }

        // What it awaited has come: once what was told of it ran, so that what JavaScript does next is begun first
        private void answered() {
            if (awaited > 0) {
                awaited--;
                loop.finished();
            }
        }

        private void answeredAll() {
            while (awaited > 0) {
                answered();
            }
        }

        @Nullable Object cancel() {
            over = true;
            synchronized (this) {
                cancelled = true;
                if (received == null && response != null) {
                    response.cancel();
                }
            }
            if (parts != null) {
                parts.cancel();
            } else {
                // A body that was asked for nothing is discarded. One whose first part is on its way is cancelled
                // by what reads it, once that is told where the parts come from.
                unread.discard();
            }
            // nothing more is awaited of a request that is given up
            answeredAll();
            return null;
        }

        private boolean onLoop(Consumer<@Nullable Void> task) {
            try {
                told.execute(context, () -> task.accept(null));
                return true;
            } catch (RejectedExecutionException e) {
                // the loop has ended, and whoever fetched with it
                return false;
            }
        }

        private static void close(HttpResponse<?> answered) {
            if (answered instanceof AutoCloseable closeable) {
                try {
                    closeable.close();
                } catch (Exception e) {
                    // nothing more is read of it
                }
            }
        }

        /**
         * The response of a request for as long as no part of its body was asked for. It holds nothing else of the
         * request, so JavaScript can keep it until nothing holds the body any more, and call it then: a body that is
         * neither read nor cancelled would keep its connection. Read and written on the thread of the loop.
         */
        private static final class Unread implements ProxyExecutable {
            private @Nullable ByteBodyHttpResponse<?> response;

            // The response, which is the caller's to read or to close from here on
            @Nullable ByteBodyHttpResponse<?> take() {
                ByteBodyHttpResponse<?> answered = response;
                response = null;
                return answered;
            }

            void discard() {
                ByteBodyHttpResponse<?> answered = take();
                if (answered != null) {
                    close(answered);
                }
            }

            @Override
            public @Nullable Object execute(Value... arguments) {
                discard();
                return null;
            }
        }

        private final class Parts implements Subscriber<ReadBuffer> {

            // What a part of the body brings, its bytes, its end or a failure, answers a pull of JavaScript
            private boolean onLoop(Consumer<@Nullable Void> task) {
                return Exchange.this.onLoop(ignored -> {
                    try {
                        task.accept(null);
                    } finally {
                        if (over) {
                            answeredAll();
                        } else {
                            answered();
                        }
                    }
                });
            }

            @Override
            public void onSubscribe(Subscription subscription) {
                boolean handed = Exchange.this.onLoop(ignored -> {
                    parts = subscription;
                    if (over) {
                        subscription.cancel();
                    } else {
                        int requested = asked;
                        asked = 0;
                        if (requested > 0) {
                            subscription.request(requested);
                        }
                    }
                });
                if (!handed) {
                    // the loop has ended, and nobody reads the body
                    subscription.cancel();
                }
            }

            @Override
            public void onNext(ReadBuffer part) {
                byte[] bytes;
                try (part) {
                    bytes = part.toArray();
                }
                onLoop(ignored -> {
                    if (!over) {
                        listener.invokeMember("chunk", JsEventLoop.toJsBytes(bytes));
                    }
                });
            }

            @Override
            public void onError(Throwable failure) {
                Exchange.this.onError(failure);
            }

            @Override
            public void onComplete() {
                onLoop(ignored -> {
                    if (!over) {
                        over = true;
                        listener.invokeMember("end");
                    }
                });
            }
        }
    }
}
