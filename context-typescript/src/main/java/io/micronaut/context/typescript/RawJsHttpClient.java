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
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.io.buffer.ByteArrayBufferFactory;
import io.micronaut.core.io.buffer.ReadBuffer;
import io.micronaut.http.ByteBodyHttpResponse;
import io.micronaut.http.HttpMethod;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.body.ByteBodyFactory;
import io.micronaut.http.client.RawHttpClient;
import jakarta.inject.Singleton;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyArray;
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.graalvm.polyglot.proxy.ProxyObject;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;

/**
 * Sends what JavaScript fetches with the HTTP client of Micronaut. The response is read as the stream of JavaScript
 * asks for it, a part at a time.
 */
@Singleton
@Requires(classes = RawHttpClient.class)
@Internal
final class RawJsHttpClient implements JsHttpClient {

    private final BeanProvider<RawHttpClient> clients;
    private final ByteBodyFactory bodies = ByteBodyFactory.createDefault(ByteArrayBufferFactory.INSTANCE);
    private volatile @Nullable RawHttpClient client;

    RawJsHttpClient(BeanProvider<RawHttpClient> clients) {
        this.clients = clients;
    }

    @Override
    public boolean isAvailable() {
        return clients.isPresent();
    }

    @Override
    public ProxyObject send(JsEventLoop loop, String method, String url, String[] headers, byte @Nullable [] body, Value listener) {
        Exchange exchange = new Exchange(loop, listener);
        try {
            MutableHttpRequest<Object> request = HttpRequest.create(HttpMethod.parse(method), url, method);
            for (int i = 0; i < headers.length; i += 2) {
                request.header(headers[i], headers[i + 1]);
            }
            client().exchange(request, body == null ? null : bodies.adapt(body), null).subscribe(exchange);
        } catch (RuntimeException e) {
            exchange.onError(e);
        }
        return ProxyObject.fromMap(Map.of(
            "pull", (ProxyExecutable) arguments -> exchange.pull(),
            "cancel", (ProxyExecutable) arguments -> exchange.cancel(),
            "unread", exchange.unread));
    }

    private RawHttpClient client() {
        RawHttpClient known = client;
        if (known == null) {
            synchronized (this) {
                known = client;
                if (known == null) {
                    // Asked for once. It is the client the application has for no service in particular, which
                    // the registry of clients keeps and closes with the application: it is not closed here.
                    known = clients.get();
                    client = known;
                }
            }
        }
        return known;
    }

    /**
     * One request. Its state is read and written on the thread of the loop, but for the subscription of the response,
     * which arrives on a thread of the client.
     */
    private static final class Exchange implements Subscriber<HttpResponse<?>> {
        private final JsEventLoop loop;
        private final Value listener;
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

        Exchange(JsEventLoop loop, Value listener) {
            this.loop = loop;
            this.listener = listener;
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
            onLoop(ignored -> {
                if (!over) {
                    over = true;
                    String message = failure.getMessage();
                    listener.invokeMember("error", message == null ? failure.toString() : message, failure);
                }
            });
        }

        @Override
        public void onComplete() {
            onLoop(ignored -> {
                if (received == null && !over) {
                    over = true;
                    listener.invokeMember("error", "there was no response", null);
                }
            });
        }

        private void head(HttpResponse<?> answered) {
            received = answered;
            if (over) {
                close(answered);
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
            }
            listener.invokeMember("head", answered.code(), answered.reason(), ProxyArray.fromList(headers), hasBody);
        }

        @Nullable Object pull() {
            if (over) {
                return null;
            }
            if (!subscribed) {
                ByteBodyHttpResponse<?> answered = unread.take();
                if (answered != null) {
                    subscribed = true;
                    asked++;
                    answered.byteBody().toReadBufferPublisher().subscribe(new Parts());
                }
            } else if (parts != null) {
                parts.request(1);
            } else {
                asked++;
            }
            return null;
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
            return null;
        }

        private boolean onLoop(Consumer<Void> task) {
            try {
                loop.execute(() -> task.accept(null));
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
            @Override
            public void onSubscribe(Subscription subscription) {
                onLoop(ignored -> {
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
