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
package io.micronaut.http.server.binding;

import io.micronaut.core.bind.ArgumentBinder.BindingResult;
import io.micronaut.core.convert.ConversionContext;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.http.BasicAuth;
import io.micronaut.http.CaseInsensitiveMutableHttpHeaders;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpRequestWrapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A {@link BasicAuth} argument is bound to the credentials of an {@code Authorization} header of the Basic
 * scheme, whose name is case-insensitive. An authorization of another scheme, or one whose credentials are
 * not base64, binds nothing instead of failing the request.
 */
class BasicAuthArgumentBinderTest {

    // user:pass
    private static final String CREDENTIALS = "dXNlcjpwYXNz";

    @Test
    void bindsTheCredentialsOfTheBasicScheme() {
        assertCredentials("Basic " + CREDENTIALS);
    }

    @Test
    void bindsTheCredentialsWhateverTheCaseOfTheScheme() {
        assertCredentials("basic " + CREDENTIALS);
        assertCredentials("BASIC " + CREDENTIALS);
        assertCredentials("bAsIc " + CREDENTIALS);
    }

    @Test
    void bindsTheCredentialsAfterMoreThanOneSpace() {
        assertCredentials("Basic  " + CREDENTIALS);
        assertCredentials("Basic   " + CREDENTIALS);
    }

    @Test
    void bindsNothingWhenTheSchemeIsNotAscii() {
        // both fold to the i of the scheme name in String.regionMatches, and reach the binder only with the
        // validation of MutableHttpHeaders off, which rejects a header value that is not ASCII
        assertUnbound(unvalidatedRequest("Bas\u0131c " + CREDENTIALS));
        assertUnbound(unvalidatedRequest("Bas\u0130c " + CREDENTIALS));
    }

    @Test
    void bindsNothingWhenTheSchemeIsNotFollowedByASpace() {
        assertUnbound("Basic");
        assertUnbound("BasicX" + CREDENTIALS);
        assertUnbound("Basic=" + CREDENTIALS);
        assertUnbound("Basic\t" + CREDENTIALS);
    }

    @Test
    void bindsNothingWhenASpaceIsFollowedByATab() {
        // only 1*SP separates the scheme from its credentials
        assertUnbound("Basic \t" + CREDENTIALS);
        assertUnbound("Basic  \t" + CREDENTIALS);
    }

    @Test
    void bindsNothingWhenTheCredentialsAreNotBase64() {
        assertUnbound("Basic ");
        assertUnbound("Basic " + CREDENTIALS + "%%");
        assertUnbound("Basic not base64");
    }

    @Test
    void bindsNothingForAnotherScheme() {
        assertUnbound("Bearer " + CREDENTIALS);
        assertUnbound("Digest " + CREDENTIALS);
    }

    @Test
    void bindsNothingWhenTheCredentialsHaveNoColon() {
        // nocolon
        assertUnbound("Basic bm9jb2xvbg==");
    }

    private static void assertCredentials(String authorization) {
        BindingResult<BasicAuth> result = bind(authorization);

        assertTrue(result.isPresentAndSatisfied(), authorization);
        BasicAuth basicAuth = result.getValue().orElseThrow();
        assertEquals("user", basicAuth.getUsername(), authorization);
        assertEquals("pass", basicAuth.getPassword(), authorization);
    }

    private static void assertUnbound(String authorization) {
        assertUnbound(HttpRequest.GET("/").header(HttpHeaders.AUTHORIZATION, authorization));
    }

    private static void assertUnbound(HttpRequest<?> request) {
        assertFalse(bind(request).getValue().isPresent(), request.getHeaders().get(HttpHeaders.AUTHORIZATION));
    }

    private static BindingResult<BasicAuth> bind(String authorization) {
        return bind(HttpRequest.GET("/").header(HttpHeaders.AUTHORIZATION, authorization));
    }

    private static BindingResult<BasicAuth> bind(HttpRequest<?> request) {
        return new BasicAuthArgumentBinder().bind(ConversionContext.of(BasicAuth.class), request);
    }

    /**
     * A request whose {@code Authorization} header holds the value as it is, including the characters that
     * {@link CaseInsensitiveMutableHttpHeaders} rejects.
     */
    private static HttpRequest<?> unvalidatedRequest(String authorization) {
        CaseInsensitiveMutableHttpHeaders headers =
            new CaseInsensitiveMutableHttpHeaders(false, ConversionService.SHARED);
        headers.add(HttpHeaders.AUTHORIZATION, authorization);
        HttpRequest<Object> request = HttpRequest.GET("/");
        return new HttpRequestWrapper<>(request) {
            @Override
            public HttpHeaders getHeaders() {
                return headers;
            }
        };
    }
}
