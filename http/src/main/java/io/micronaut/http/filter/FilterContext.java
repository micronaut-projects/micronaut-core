/*
 * Copyright 2017-2023 original authors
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
package io.micronaut.http.filter;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.ServerHttpRequest;
import org.jspecify.annotations.Nullable;

import java.util.Objects;

/**
 * The filter context.
 *
 * @param request           The request
 * @param response          The response
 * @param propagatedContext The propagated context
 * @param reactive          Whether a reactive filter waits on the downstream of this context. The
 *                          downstream has to stay reactive for the Reactor context to reach it,
 *                          otherwise it can run without touching any reactive code
 * @param replacedServerRequest The server request a filter replaced with a request that is not one
 *                          and does not wrap one, see {@link #serverRequest()}
 * @author Denis Stepanov
 * @since 4.2.0
 */
@Internal
record FilterContext(HttpRequest<?> request,
                     @Nullable HttpResponse<?> response,
                     PropagatedContext propagatedContext,
                     boolean reactive,
                     @Nullable ServerHttpRequest<?> replacedServerRequest) {

    FilterContext(HttpRequest<?> request, PropagatedContext propagatedContext) {
        this(request, null, propagatedContext, false);
    }

    FilterContext(HttpRequest<?> request, @Nullable HttpResponse<?> response, PropagatedContext propagatedContext, boolean reactive) {
        this(request, response, propagatedContext, reactive, null);
    }

    FilterContext withRequest(HttpRequest<?> request) {
        if (this.request == request) {
            return this;
        }
        if (response != null) {
            throw new IllegalStateException("Cannot modify the request after response is set!");
        }
        Objects.requireNonNull(request);
        return new FilterContext(request, response, propagatedContext, reactive, serverRequest());
    }

    FilterContext withResponse(HttpResponse<?> response) {
        if (this.response == response) {
            return this;
        }
        Objects.requireNonNull(response);
        return new FilterContext(request, response, propagatedContext, reactive, replacedServerRequest);
    }

    FilterContext withPropagatedContext(PropagatedContext propagatedContext) {
        if (this.propagatedContext == propagatedContext) {
            return this;
        }
        Objects.requireNonNull(propagatedContext);
        return new FilterContext(request, response, propagatedContext, reactive, replacedServerRequest);
    }

    /**
     * @return The context marked as having a reactive filter waiting on its downstream
     * @since 5.3.0
     */
    FilterContext asReactive() {
        if (reactive) {
            return this;
        }
        return new FilterContext(request, response, propagatedContext, true, replacedServerRequest);
    }

    /**
     * The server request: the {@link #request()}, the one it wraps or, if a filter replaced it with
     * a request without one, the last one before that.
     *
     * @return The server request, or {@code null} if there was none, e.g. on a client
     */
    @Nullable
    ServerHttpRequest<?> serverRequest() {
        ServerHttpRequest<?> server = BaseFilterProcessor.serverRequest(request);
        return server != null ? server : replacedServerRequest;
    }

}
