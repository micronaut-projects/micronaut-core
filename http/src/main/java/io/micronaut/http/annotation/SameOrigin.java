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

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks routes whose requests the server accepts only from their own origin: a request that carries an {@code Origin}
 * header is answered with 403 unless the origin names the host and port of the request, or a CORS configuration that
 * applies to the route allows the origin by name. A browser sends the header with cross-origin requests, including the
 * "simple" requests it sends without a preflight, such as a form post, so that a page of another site cannot act on
 * the route on behalf of its visitor. Clients that are no browser usually do not send it and are not affected.
 *
 * <p>Browsers send no {@code Origin} header with cross-site {@code GET} and {@code HEAD} navigations and with resources
 * a page embeds, such as images, so these requests are not checked: a {@code GET} or {@code HEAD} route must not change
 * state. A same-origin request with the opaque origin {@code null}, as a page with {@code Referrer-Policy: no-referrer}
 * sends, is accepted when the browser marks it with {@code Sec-Fetch-Site: same-origin}.</p>
 *
 * <p>The HTTP server checks the routes this annotation marks unless {@code micronaut.server.cors.origin-check} is
 * {@code none}. It is a stereotype: an annotation it annotates, such as the {@code @Endpoint} of the management
 * endpoints, marks the routes of the classes it annotates.</p>
 *
 * @author Jonas Konrad
 * @since 5.3.0
 */
@Documented
@Inherited
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD, ElementType.ANNOTATION_TYPE})
public @interface SameOrigin {
}
