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
package io.micronaut.http.annotation;

import io.micronaut.http.HttpMethod;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Declares the HTTP methods a server filter answers itself, without a route, for the paths it matches. An example is a
 * filter that proxies the requests under a path to another server.
 *
 * <p>The server answers a CORS preflight request only for a method that the requested path supports. It knows the
 * methods of routes and static resources, but not what a filter does, so the preflight of a path that only a filter
 * serves is refused unless the filter declares the requested method with this annotation.</p>
 *
 * <p>The declaration does not grant access: the CORS configuration still decides which origins, methods and headers
 * are allowed. It also does not change which requests the filter runs for, unlike {@link ServerFilter#methods()}. A
 * method that the filter does not run for is not taken to be handled.</p>
 *
 * <p>Use it on the class of a {@link ServerFilter} or {@link Filter}, or on a single {@link RequestFilter} method, which
 * adds to the methods the class declares. It has no effect on filters bound to routes with a
 * {@link FilterMatcher}.</p>
 *
 * @since 5.4.0
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD})
public @interface HandlesMethods {

    /**
     * @return The methods the filter answers
     */
    HttpMethod[] value();
}
