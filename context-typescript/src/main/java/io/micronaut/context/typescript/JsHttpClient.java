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

import io.micronaut.core.annotation.Internal;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyObject;
import org.jspecify.annotations.Nullable;

/**
 * Sends what JavaScript fetches.
 */
@Internal
interface JsHttpClient {

    /**
     * @return Whether there is a client to send a request with
     */
    boolean isAvailable();

    /**
     * Whether a request is to go where a response redirects it. JavaScript follows a redirect itself, as the Fetch
     * standard says, and {@link #send} does not.
     *
     * @return Whether the client is configured to follow redirects
     */
    default boolean followsRedirects() {
        return true;
    }

    /**
     * Sends a request. To be called on the thread of the loop, on which it calls back, in the order the response is
     * read, and with the propagated context of the call that sends, see {@link JsPropagation#current()}: not with
     * that of the thread that read the response.
     *
     * @param loop The loop that fetches
     * @param method The method
     * @param url The URL
     * @param headers The names and values of the headers, one after the other
     * @param body The body, or null for none
     * @param listener An object of JavaScript that is told of the response: {@code head}, {@code chunk}, {@code end} and
     *     {@code error}
     * @return An object with {@code pull}, which asks for a part of the body, and {@code cancel}. It may have
     *     {@code unread}, a function that holds nothing of the request but its response, and gives that response up
     *     if no part of its body was asked for: it is called when nothing holds the body any more.
     */
    ProxyObject send(JsEventLoop loop, String method, String url, String[] headers, byte @Nullable [] body, Value listener);
}
