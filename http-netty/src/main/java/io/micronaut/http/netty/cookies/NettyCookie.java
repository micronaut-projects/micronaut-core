/*
 * Copyright 2017-2020 original authors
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
package io.micronaut.http.netty.cookies;

import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;
import io.micronaut.http.cookie.Cookie;
import io.micronaut.http.cookie.CookieComparator;
import io.micronaut.http.cookie.SameSite;
import io.netty.handler.codec.http.cookie.DefaultCookie;

import java.io.Serial;
import java.io.Serializable;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * A wrapper around a Netty cookie.
 *
 * @author Graeme Rocher
 * @since 1.0
 */
@Internal
public class NettyCookie implements Cookie {

    private static final CookieComparator COMPARATOR = new CookieComparator();

    private final io.netty.handler.codec.http.cookie.Cookie nettyCookie;

    /**
     * @param nettyCookie The Netty cookie
     */
    public NettyCookie(io.netty.handler.codec.http.cookie.Cookie nettyCookie) {
        this.nettyCookie = nettyCookie;
    }

    /**
     * @param name  The name
     * @param value The value
     */
    public NettyCookie(String name, String value) {
        Objects.requireNonNull(name, "Argument name cannot be null");
        Objects.requireNonNull(value, "Argument value cannot be null");

        this.nettyCookie = new DefaultCookie(name, value);
    }

    /**
     *
     * @param cookie Micronaut Cookie
     */
    public NettyCookie(Cookie cookie) {
        this(cookie.getName(), cookie.getValue());
        domain(cookie.getDomain());
        path(cookie.getPath());
        maxAge(cookie.getMaxAge());
        httpOnly(cookie.isHttpOnly());
        secure(cookie.isSecure());
        cookie.getSameSite().ifPresent(this::sameSite);
    }

    /**
     * @return The Netty cookie
     */
    public io.netty.handler.codec.http.cookie.Cookie getNettyCookie() {
        return nettyCookie;
    }

    @Override
    public String getName() {
        return nettyCookie.name();
    }

    @Override
    public String getValue() {
        return nettyCookie.value();
    }

    @Override
    public String getDomain() {
        return nettyCookie.domain();
    }

    @Override
    public String getPath() {
        return nettyCookie.path();
    }

    @Override
    public boolean isHttpOnly() {
        return nettyCookie.isHttpOnly();
    }

    @Override
    public boolean isSecure() {
        return nettyCookie.isSecure();
    }

    @Override
    public long getMaxAge() {
        return nettyCookie.maxAge();
    }

    @Override
    public Cookie maxAge(long maxAge) {
        nettyCookie.setMaxAge(maxAge);
        return this;
    }

    @Override
    public Optional<SameSite> getSameSite() {
        if (nettyCookie instanceof io.netty.handler.codec.http.cookie.DefaultCookie cookie) {
            io.netty.handler.codec.http.cookie.CookieHeaderNames.SameSite sameSite = cookie.sameSite();
            if (sameSite != null) {
                return Optional.of(switch (sameSite) {
                    case Lax -> SameSite.Lax;
                    case Strict -> SameSite.Strict;
                    case None -> SameSite.None;
                });
            }
        }
        return Optional.empty();
    }

    @Override
    public Cookie sameSite(@Nullable SameSite sameSite) {
        if (nettyCookie instanceof io.netty.handler.codec.http.cookie.DefaultCookie cookie) {
            cookie.setSameSite(sameSite == null ? null : switch (sameSite) {
                case Lax -> io.netty.handler.codec.http.cookie.CookieHeaderNames.SameSite.Lax;
                case Strict -> io.netty.handler.codec.http.cookie.CookieHeaderNames.SameSite.Strict;
                case None -> io.netty.handler.codec.http.cookie.CookieHeaderNames.SameSite.None;
            });
        }
        return this;
    }

    @Override
    public Cookie value(String value) {
        nettyCookie.setValue(value);
        return this;
    }

    @Override
    public Cookie domain(@Nullable String domain) {
        nettyCookie.setDomain(domain);
        return this;
    }

    @Override
    public Cookie path(@Nullable String path) {
        nettyCookie.setPath(path);
        return this;
    }

    @Override
    public Cookie secure(boolean secure) {
        nettyCookie.setSecure(secure);
        return this;
    }

    @Override
    public Cookie httpOnly(boolean httpOnly) {
        nettyCookie.setHttpOnly(httpOnly);
        return this;
    }

    @Override
    public int compareTo(Cookie o) {
        return COMPARATOR.compare(this, o);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof NettyCookie that)) {
            return false;
        }
        return COMPARATOR.compare(this, that) == 0;
    }

    @Override
    public int hashCode() {
        String domain = getDomain();
        return Objects.hash(getName(), getPath(), domain == null ? null : domain.toLowerCase(Locale.ROOT));
    }

    /**
     * The Netty cookie is not serializable, so its attributes are written instead.
     *
     * @return The attributes to write in place of this cookie
     */
    @Serial
    private Object writeReplace() {
        DefaultCookie defaultCookie = nettyCookie instanceof DefaultCookie cookie ? cookie : null;
        return new SerializedCookie(
            getName(),
            getValue(),
            nettyCookie.wrap(),
            getDomain(),
            getPath(),
            getMaxAge(),
            isSecure(),
            isHttpOnly(),
            getSameSite().orElse(null),
            defaultCookie != null && defaultCookie.isPartitioned()
        );
    }

    /**
     * The serialized form of a {@link NettyCookie}, which is read back as a {@link NettyCookie}.
     *
     * @param name The name
     * @param value The value
     * @param wrap Whether the value is in quotes
     * @param domain The domain
     * @param path The path
     * @param maxAge The max age in seconds
     * @param secure Whether the cookie is secure
     * @param httpOnly Whether the cookie is HTTP only
     * @param sameSite The same site value
     * @param partitioned Whether the cookie is partitioned
     */
    private record SerializedCookie(
        String name,
        String value,
        boolean wrap,
        @Nullable String domain,
        @Nullable String path,
        long maxAge,
        boolean secure,
        boolean httpOnly,
        @Nullable SameSite sameSite,
        boolean partitioned
    ) implements Serializable {

        @Serial
        private Object readResolve() {
            DefaultCookie nettyCookie = new DefaultCookie(name, value);
            nettyCookie.setWrap(wrap);
            nettyCookie.setPartitioned(partitioned);
            return new NettyCookie(nettyCookie)
                .domain(domain)
                .path(path)
                .maxAge(maxAge)
                .secure(secure)
                .httpOnly(httpOnly)
                .sameSite(sameSite);
        }
    }
}
