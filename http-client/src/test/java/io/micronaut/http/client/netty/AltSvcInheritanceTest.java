/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.http.client.netty;

import io.micronaut.context.ApplicationContext;
import io.micronaut.http.client.HttpClientConfiguration;
import io.micronaut.http.client.ServiceHttpClientConfiguration;
import io.micronaut.inject.qualifiers.Qualifiers;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A named client without overrides inherits the Alt-Svc flags set on the global client configuration.
 */
class AltSvcInheritanceTest {

    @Test
    void aNamedClientWithoutOverridesInheritsBothAltSvcFlags() {
        try (ApplicationContext ctx = ApplicationContext.run(Map.of(
            "micronaut.http.client.follow-alt-svc", true,
            "micronaut.http.client.follow-alt-svc-other-hosts", true,
            "micronaut.http.services.named.urls", List.of("http://127.0.0.1:1")
        ))) {
            assertTrue(ctx.getBean(HttpClientConfiguration.class).isFollowAltSvc());
            assertTrue(ctx.getBean(HttpClientConfiguration.class).isFollowAltSvcOtherHosts());
            ServiceHttpClientConfiguration named = ctx.getBean(ServiceHttpClientConfiguration.class, Qualifiers.byName("named"));
            assertTrue(named.isFollowAltSvc(), "inherits follow-alt-svc");
            assertTrue(named.isFollowAltSvcOtherHosts(), "inherits follow-alt-svc-other-hosts");
        }
    }
}
