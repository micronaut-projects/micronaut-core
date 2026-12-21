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
package io.micronaut.http.server.binding;

import io.micronaut.core.convert.ArgumentConversionContext;
import io.micronaut.core.type.Argument;
import io.micronaut.http.BasicAuth;
import io.micronaut.http.HttpHeaderValues;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.bind.binders.TypedRequestArgumentBinder;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Optional;

/**
 * Responsible for binding to a {@link BasicAuth} argument from the authorization
 * header in the request.
 *
 * @author James Kleeh
 * @since 1.3.0
 */
@Singleton
public class BasicAuthArgumentBinder implements TypedRequestArgumentBinder<BasicAuth> {

    @Override
    public Argument<BasicAuth> argumentType() {
        return Argument.of(BasicAuth.class);
    }

    @Override
    public BindingResult<BasicAuth> bind(ArgumentConversionContext<BasicAuth> context, HttpRequest<?> source) {
        final String base64Credentials = basicCredentials(source.getHeaders().get(HttpHeaders.AUTHORIZATION));
        if (base64Credentials != null) {
            final byte[] credDecoded;
            try {
                credDecoded = Base64.getDecoder().decode(base64Credentials);
            } catch (IllegalArgumentException e) {
                // the credentials of the scheme are base64: a value that is not binds nothing, like another scheme
                return BindingResult.EMPTY;
            }
            String credentials = new String(credDecoded, StandardCharsets.UTF_8);
            // credentials = username:password
            final String[] values = credentials.split(":", 2);
            if (values.length == 2) {
                return () -> Optional.of(new BasicAuth(values[0], values[1]));
            }
        }
        return BindingResult.EMPTY;
    }

    /**
     * The credentials of an {@code Authorization} header of the Basic scheme, or {@code null} when the header is
     * absent or carries another scheme. The name of the scheme is case-insensitive and a space separates it from
     * its credentials (RFC 9110, Section 11.1), so a value such as {@code BasicZm9vOmJhcg==} is not of this scheme.
     *
     * @param authorization The header, null when it is absent
     * @return The base64 credentials, or null
     */
    @Nullable
    private static String basicCredentials(@Nullable String authorization) {
        final String scheme = HttpHeaderValues.AUTHORIZATION_PREFIX_BASIC;
        if (authorization == null
            || authorization.length() <= scheme.length()
            || !authorization.regionMatches(true, 0, scheme, 0, scheme.length())
            || authorization.charAt(scheme.length()) != ' ') {
            return null;
        }
        return authorization.substring(scheme.length() + 1).trim();
    }
}
