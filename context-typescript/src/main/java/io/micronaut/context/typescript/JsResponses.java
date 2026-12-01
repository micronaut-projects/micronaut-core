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

import io.micronaut.context.polyglot.PolyglotValueConverter;
import io.micronaut.core.annotation.Internal;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MutableHttpResponse;
import org.graalvm.polyglot.Value;
import org.jspecify.annotations.Nullable;

/**
 * Makes the response of the HTTP server from a {@code Response} of the Fetch standard, which a route written in
 * TypeScript may answer with as it would on another run time: its status, its headers and its body. A body that
 * the response holds whole is written whole. A body that is a stream is written as it is read, and no faster than
 * the connection takes it.
 */
@Internal
final class JsResponses {

    // what the web APIs define for this class: it takes a Response apart, and answers null for anything else
    private static final String ANSWER_FUNCTION = "__micronautAnswer";
    private static final PolyglotValueConverter<byte[]> CHUNK = JsEventLoop::toBytes;

    private JsResponses() {
    }

    /**
     * @param value What a method returned, on the thread of its loop
     * @return The response of the server, or {@code null} where the value is no {@code Response}
     */
    @SuppressWarnings("resource") // the loop is the run time's, which closes it
    static @Nullable HttpResponse<?> of(Value value) {
        JsEventLoop loop = JsEventLoop.current();
        if (loop == null || value.isHostObject() || !value.hasMembers()) {
            return null;
        }
        Value answer = loop.context().getBindings("js").getMember(ANSWER_FUNCTION);
        Value parts = answer == null || !answer.canExecute() ? null : answer.execute(value);
        if (parts == null || parts.isNull()) {
            return null;
        }
        int status = parts.getArrayElement(0).asInt();
        String reason = parts.getArrayElement(1).asString();
        MutableHttpResponse<Object> response;
        if (reason.isEmpty()) {
            // the reason the status has by its number, where the response names none
            HttpStatus known;
            try {
                known = HttpStatus.valueOf(status);
            } catch (IllegalArgumentException e) {
                known = null;
            }
            response = known != null ? HttpResponse.status(known) : HttpResponse.status(status, "");
        } else {
            response = HttpResponse.status(status, reason);
        }
        Value headers = parts.getArrayElement(2);
        for (long i = 0; i + 1 < headers.getArraySize(); i += 2) {
            response.getHeaders().add(headers.getArrayElement(i).asString(), headers.getArrayElement(i + 1).asString());
        }
        Value bytes = parts.getArrayElement(3);
        Value stream = parts.getArrayElement(4);
        if (!bytes.isNull()) {
            response.body(JsEventLoop.toBytes(bytes));
        } else if (!stream.isNull()) {
            response.body(loop.toPublisher(stream, CHUNK));
        }
        return response;
    }
}
