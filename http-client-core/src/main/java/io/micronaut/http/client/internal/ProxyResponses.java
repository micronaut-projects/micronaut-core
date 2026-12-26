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
package io.micronaut.http.client.internal;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.convert.value.MutableConvertibleValues;
import io.micronaut.core.io.buffer.ReferenceCounted;
import io.micronaut.http.ByteBodyHttpResponse;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpResponseWrapper;
import io.micronaut.http.client.ProxyHttpClient;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * The runtime-neutral {@link ProxyHttpClient#discard discard} of a proxied response that is not
 * relayed: a reference-counted body is released, another closeable body is closed, and the
 * response is closed if it carries bytes.
 *
 * @author Sergio del Amo
 * @since 5.3.3
 */
@Internal
public final class ProxyResponses {
    private static final Logger LOG = LoggerFactory.getLogger(ProxyResponses.class);
    /**
     * The attribute that holds the {@link #claimed} objects.
     */
    private static final String DISCARDED_ATTRIBUTE = ProxyResponses.class.getName() + ".discarded";
    /**
     * Guards the creation of the attribute, so that overlapping discards share one set.
     */
    private static final Object ATTRIBUTE_LOCK = new Object();

    private ProxyResponses() {
    }

    /**
     * The given response and the {@link HttpResponseWrapper}s it wraps, outermost first, stopping
     * at the first response that {@link ByteBodyHttpResponse carries bytes}.
     *
     * @param response The response
     * @return The layers of the response; the last one carries the bytes, or is the innermost
     */
    private static List<HttpResponse<?>> layers(HttpResponse<?> response) {
        List<HttpResponse<?>> layers = new ArrayList<>(2);
        HttpResponse<?> current = response;
        layers.add(current);
        while (!(current instanceof ByteBodyHttpResponse<?>) && current instanceof HttpResponseWrapper<?> wrapper) {
            current = wrapper.getDelegate();
            layers.add(current);
        }
        return layers;
    }

    /**
     * Release what the given response holds. Never throws.
     *
     * @param response The response that will not be relayed
     */
    public static void discard(HttpResponse<?> response) {
        discard(response, LOG);
    }

    /**
     * Release what the given response holds, logging a failure at debug level with the given
     * logger, e.g. the logger of the client. Never throws.
     *
     * @param response The response that will not be relayed
     * @param log      The logger of failures
     */
    public static void discard(HttpResponse<?> response, Logger log) {
        discard(response, log, body -> false);
    }

    /**
     * Release what the given response holds, logging a failure at debug level with the given
     * logger, e.g. the logger of the client. Each response and each object body is claimed before
     * it is released, so that discarding the response again, e.g. from a Reactor discard hook as
     * well, releases nothing twice, even if the calls overlap. Never throws.
     *
     * @param response     The response that will not be relayed. Null is left alone
     * @param log          The logger of failures
     * @param bodyReleaser Releases an object body of a type of the runtime, e.g. a Netty buffer
     */
    public static void discard(@Nullable HttpResponse<?> response, Logger log, BodyReleaser bodyReleaser) {
        if (response == null) {
            return;
        }
        List<HttpResponse<?>> layers;
        try {
            layers = layers(response);
        } catch (RuntimeException e) {
            logFailure(log, response, e);
            return;
        }
        HttpResponse<?> current = layers.get(layers.size() - 1);
        Set<Object> claimed = claimed(current, response, log);
        // the object bodies first, so that they are not read from a response that is already
        // closed. A wrapper, e.g. of a filter, may expose a body of its own instead of the body of
        // its delegate: the body of every layer is released, each object once
        boolean closeBytes = false;
        for (HttpResponse<?> layer : layers) {
            if (!claimed.add(layer)) {
                continue;
            }
            closeBytes = layer == current;
            try {
                Object body = layer.getBody().orElse(null);
                if (body != null && claimed.add(body)) {
                    release(body, bodyReleaser, response, log);
                }
            } catch (RuntimeException e) {
                // a body that cannot be read does not keep the other bodies or the bytes from
                // being released
                logFailure(log, response, e);
            }
        }
        if (closeBytes && current instanceof ByteBodyHttpResponse<?> byteBodyResponse) {
            close(byteBodyResponse, response, log);
        }
    }

    /**
     * The responses and object bodies that were already discarded, by identity. Adding an object
     * claims it: only the caller that added it releases it.
     *
     * <p>The set is an attribute of the response, so it lives as long as the response does.
     * Responses that carry different bytes can share their attributes, which is why it holds the
     * discarded objects and is not a mere flag. The body is not detached from the response
     * instead, since a response may release its old body itself when it forgets it, as the Netty
     * response does with a buffer.</p>
     *
     * @param current  The response that holds the attributes
     * @param response The response that was discarded, for logging
     * @param log      The logger of failures
     * @return The thread-safe set of claimed objects
     */
    @SuppressWarnings("unchecked")
    private static Set<Object> claimed(HttpResponse<?> current, HttpResponse<?> response, Logger log) {
        Set<Object> created = Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>(4)));
        try {
            synchronized (ATTRIBUTE_LOCK) {
                MutableConvertibleValues<Object> attributes = current.getAttributes();
                if (attributes.getValue(DISCARDED_ATTRIBUTE) instanceof Set<?> existing) {
                    return (Set<Object>) existing;
                }
                attributes.put(DISCARDED_ATTRIBUTE, created);
            }
        } catch (RuntimeException e) {
            // a response without attributes is released all the same, at the cost of idempotency
            logFailure(log, response, e);
        }
        return created;
    }

    private static void release(Object body, BodyReleaser bodyReleaser, HttpResponse<?> response, Logger log) {
        try {
            if (bodyReleaser.release(body)) {
                return;
            }
            // a reference-counted body is released and not also closed
            if (body instanceof ReferenceCounted referenceCounted) {
                referenceCounted.release();
            } else if (body instanceof AutoCloseable closeable) {
                closeable.close();
            }
        } catch (Exception e) {
            logFailure(log, response, e);
        }
    }

    /**
     * Log at debug level that releasing what the given response holds failed.
     *
     * @param log      The logger
     * @param response The response that was discarded
     * @param e        The failure
     */
    private static void logFailure(Logger log, HttpResponse<?> response, Exception e) {
        if (log.isDebugEnabled()) {
            log.debug("Failed to discard the proxied response (status {}): {}", code(response), response, e);
        }
    }

    private static void close(AutoCloseable closeable, HttpResponse<?> response, Logger log) {
        try {
            closeable.close();
        } catch (Exception e) {
            logFailure(log, response, e);
        }
    }

    private static Object code(HttpResponse<?> response) {
        try {
            return response.code();
        } catch (RuntimeException e) {
            return "unknown";
        }
    }

    /**
     * Releases an object body of a type that only a runtime knows.
     */
    @FunctionalInterface
    public interface BodyReleaser {
        /**
         * Release the reference of the response to the given body if the body is of a type this
         * releaser knows. It is called at most once for each distinct body: a wrapper and the
         * response it wraps can expose different bodies, and one discard then calls it for each.
         *
         * @param body The object body of a discarded response
         * @return Whether the body was of a type this releaser knows, and was released
         */
        boolean release(Object body);
    }
}
