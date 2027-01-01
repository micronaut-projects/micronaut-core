/*
 * Copyright 2017-2024 original authors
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
package io.micronaut.http.cookie;

import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;
import java.io.Serial;
import java.io.Serializable;
import java.net.HttpCookie;
import java.util.Optional;

/**
 * Adapt from {@link HttpCookie} to {@link Cookie}.
 * @author Sergio del Amo
 * @since 4.3.0
 */
@Internal
class CookieHttpCookieAdapter implements Cookie {
    private static final CookieComparator COMPARATOR = new CookieComparator();

    private final HttpCookie httpCookie;
    private @Nullable SameSite sameSite;

    public CookieHttpCookieAdapter(HttpCookie httpCookie) {
        this.httpCookie = httpCookie;
        if (httpCookie.getMaxAge() == -1) { // HttpCookie.UNDEFINED_MAX_AGE = -1
            this.httpCookie.setMaxAge(Cookie.UNDEFINED_MAX_AGE);
        }
    }

    @Override
    public String getName() {
        return httpCookie.getName();
    }

    @Override
    public String getValue() {
        return httpCookie.getValue();
    }

    @Override
    public @Nullable String getDomain() {
        return httpCookie.getDomain();
    }

    @Override
    public @Nullable String getPath() {
        return httpCookie.getPath();
    }

    @Override
    public boolean isHttpOnly() {
        return httpCookie.isHttpOnly();
    }

    @Override
    public boolean isSecure() {
        return httpCookie.getSecure();
    }

    @Override
    public long getMaxAge() {
        return httpCookie.getMaxAge();
    }

    @Override
    public Cookie maxAge(long maxAge) {
        httpCookie.setMaxAge(maxAge);
        return this;
    }

    @Override
    public Cookie value(String value) {
        httpCookie.setValue(value);
        return this;
    }

    @Override
    public Cookie domain(@Nullable String domain) {
        httpCookie.setDomain(domain);
        return this;
    }

    @Override
    public Cookie path(@Nullable String path) {
        httpCookie.setPath(path);
        return this;
    }

    @Override
    public Cookie secure(boolean secure) {
        httpCookie.setSecure(secure);
        return this;
    }

    @Override
    public Cookie httpOnly(boolean httpOnly) {
        httpCookie.setHttpOnly(httpOnly);
        return this;
    }

    @Override
    public Optional<SameSite> getSameSite() {
        return Optional.ofNullable(sameSite);
    }

    @Override
    public Cookie sameSite(@Nullable SameSite sameSite) {
        this.sameSite = sameSite;
        return this;
    }

    @Override
    public int compareTo(Cookie o) {
        return COMPARATOR.compare(this, o);
    }

    /**
     * {@link HttpCookie} is not serializable, so the attributes of the cookie are written instead.
     *
     * @return The attributes to write in place of this cookie
     */
    @Serial
    private Object writeReplace() {
        return new SerializedCookie(
            getName(),
            getValue(),
            getDomain(),
            getPath(),
            getMaxAge(),
            isSecure(),
            isHttpOnly(),
            sameSite
        );
    }

    /**
     * The serialized form of a {@link CookieHttpCookieAdapter}, which is read back as a {@link CookieHttpCookieAdapter}.
     *
     * @param name The name
     * @param value The value
     * @param domain The domain
     * @param path The path
     * @param maxAge The max age in seconds
     * @param secure Whether the cookie is secure
     * @param httpOnly Whether the cookie is HTTP only
     * @param sameSite The same site value
     */
    private record SerializedCookie(
        String name,
        String value,
        @Nullable String domain,
        @Nullable String path,
        long maxAge,
        boolean secure,
        boolean httpOnly,
        @Nullable SameSite sameSite
    ) implements Serializable {

        @Serial
        private Object readResolve() {
            HttpCookie httpCookie = new HttpCookie(name, value);
            httpCookie.setSecure(secure);
            httpCookie.setHttpOnly(httpOnly);
            return new CookieHttpCookieAdapter(httpCookie)
                .domain(domain)
                .path(path)
                .maxAge(maxAge)
                .sameSite(sameSite);
        }
    }
}
