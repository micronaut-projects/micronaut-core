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
import io.micronaut.http.ByteBodyHttpResponse;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpResponseWrapper;
import io.micronaut.http.client.ProxyHttpClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The runtime-neutral {@link ProxyHttpClient#discard discard} of a proxied response that is not
 * relayed: a closeable body is closed, and the response is closed if it carries bytes.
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
    public static HttpResponse<?> unwrap(HttpResponse<?> response) {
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
        HttpResponse<?> current;
        try {
            current = unwrap(response);
        } catch (RuntimeException e) {
            logFailure(log, response, e);
            return;
        }
        // the object body first, so that it is not read from a response that is already closed
        try {
            if (current.getBody().orElse(null) instanceof AutoCloseable body) {
                close(body, response, log);
            }
        } catch (RuntimeException e) {
            // a body that cannot be read does not keep the bytes from being closed
            logFailure(log, response, e);
        }
        if (current instanceof ByteBodyHttpResponse<?> byteBodyResponse) {
            close(byteBodyResponse, response, log);
        }
    }

    /**
     * Log at debug level that releasing what the given response holds failed.
     *
     * @param log      The logger
     * @param response The response that was discarded
     * @param e        The failure
     */
    public static void logFailure(Logger log, HttpResponse<?> response, Exception e) {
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
}
