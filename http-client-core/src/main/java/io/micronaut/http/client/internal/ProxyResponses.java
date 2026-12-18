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
import io.micronaut.core.io.buffer.ReferenceCounted;
import io.micronaut.http.ByteBodyHttpResponse;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpResponseWrapper;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.client.ProxyHttpClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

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

    private ProxyResponses() {
    }

    /**
     * Unwrap the {@link HttpResponseWrapper}s around the given response, stopping at the first
     * response that {@link ByteBodyHttpResponse carries bytes}.
     *
     * @param response The response
     * @return The response that carries bytes, or the innermost response
     */
    private static HttpResponse<?> unwrap(HttpResponse<?> response) {
        HttpResponse<?> current = response;
        while (!(current instanceof ByteBodyHttpResponse<?>) && current instanceof HttpResponseWrapper<?> wrapper) {
            current = wrapper.getDelegate();
        }
        return current;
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
        discard(response, log, (body, forget) -> false);
    }

    /**
     * Release what the given response holds, logging a failure at debug level with the given
     * logger, e.g. the logger of the client. The object body is forgotten by a mutable response
     * before it is released, so that discarding the response again, e.g. from a Reactor discard
     * hook as well, does not release it twice. Never throws.
     *
     * @param response     The response that will not be relayed
     * @param log          The logger of failures
     * @param bodyReleaser Releases an object body of a type of the runtime, e.g. a Netty buffer
     */
    public static void discard(HttpResponse<?> response, Logger log, BodyReleaser bodyReleaser) {
        HttpResponse<?> current;
        try {
            current = unwrap(response);
        } catch (RuntimeException e) {
            logFailure(log, response, e);
            return;
        }
        // the object body first, so that it is not read from a response that is already closed
        try {
            Object body = current.getBody().orElse(null);
            if (body != null) {
                release(current, body, bodyReleaser, response, log);
            }
        } catch (RuntimeException e) {
            // a body that cannot be read does not keep the bytes from being closed
            logFailure(log, response, e);
        }
        if (current instanceof ByteBodyHttpResponse<?> byteBodyResponse) {
            close(byteBodyResponse, response, log);
        }
    }

    private static void release(HttpResponse<?> current, Object body, BodyReleaser bodyReleaser, HttpResponse<?> response, Logger log) {
        // a mutable response forgets its body, so that discarding it again releases nothing
        Runnable forget = () -> {
            if (current instanceof MutableHttpResponse<?> mutable) {
                mutable.body(null);
            }
        };
        try {
            if (bodyReleaser.release(body, forget)) {
                return;
            }
            forget.run();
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
         * Release the given body if it is of a type this releaser knows, after making the
         * response forget it. A response may release its old body itself when it forgets it, as
         * the Netty response does with a buffer: the releaser must then not release it again.
         *
         * @param body   The object body of a discarded response
         * @param forget Makes the response forget its body
         * @return Whether the body was of a type this releaser knows, and was released
         */
        boolean release(Object body, Runnable forget);
    }
}
