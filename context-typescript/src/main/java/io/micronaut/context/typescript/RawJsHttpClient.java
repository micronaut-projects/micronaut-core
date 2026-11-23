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
import org.reactivestreams.Publisher;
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
            "cancel", (ProxyExecutable) arguments -> exchange.cancel()));
    }

    private RawHttpClient client() {
        RawHttpClient known = client;
        if (known == null) {
            synchronized (this) {
                known = client;
                if (known == null) {
                    // one for the application: the provider gives another each time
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
        private @Nullable Subscription response;
        private @Nullable HttpResponse<?> received;
        private @Nullable Publisher<ReadBuffer> body;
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
                body = ((ByteBodyHttpResponse<?>) answered).byteBody().toReadBufferPublisher();
            }
            listener.invokeMember("head", answered.code(), answered.reason(), ProxyArray.fromList(headers), hasBody);
        }

        @Nullable Object pull() {
            if (over || body == null) {
                return null;
            }
            asked++;
            if (!subscribed) {
                subscribed = true;
                body.subscribe(new Parts());
            } else if (parts != null) {
                asked--;
                parts.request(1);
            }
            return null;
        }

        @Nullable Object cancel() {
            over = true;
            synchronized (this) {
                if (received == null && response != null) {
                    response.cancel();
                }
            }
            if (parts != null) {
                parts.cancel();
            } else if (received != null) {
                close(received);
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
                        listener.invokeMember("chunk", (Object) bytes);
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
