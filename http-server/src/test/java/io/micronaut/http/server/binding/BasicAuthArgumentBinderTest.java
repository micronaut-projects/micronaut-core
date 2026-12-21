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
import io.micronaut.http.BasicAuth;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpRequest;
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
    }

    @Test
    void bindsNothingWhenTheSchemeIsNotFollowedByASpace() {
        assertUnbound("Basic");
        assertUnbound("BasicX" + CREDENTIALS);
        assertUnbound("Basic=" + CREDENTIALS);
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
        assertFalse(bind(authorization).getValue().isPresent(), authorization);
    }

    private static BindingResult<BasicAuth> bind(String authorization) {
        HttpRequest<?> request = HttpRequest.GET("/").header(HttpHeaders.AUTHORIZATION, authorization);
        return new BasicAuthArgumentBinder().bind(ConversionContext.of(BasicAuth.class), request);
    }
}
