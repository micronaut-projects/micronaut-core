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
package io.micronaut.http.client.limit;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.env.PropertySource;
import io.micronaut.http.client.DefaultHttpClientConfiguration;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.HttpClientRegistry;
import io.micronaut.http.client.HttpVersionSelection;
import io.micronaut.http.client.ServiceHttpClientConfiguration;
import io.micronaut.inject.qualifiers.Qualifiers;
import io.micronaut.runtime.context.scope.refresh.RefreshEvent;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

/**
 * A refresh that changes a limit already in use by clients.
 */
class ConcurrencyLimitRefreshTest {

    @Test
    void aRefreshOfTheDefaultLimitInUseStillRefreshesTheOtherConfiguration() {
        Map<String, Object> properties = new HashMap<>(Map.of(
            "micronaut.http.client.max-concurrent-requests", 10,
            "micronaut.http.services.other.url", "http://localhost:1",
            "micronaut.http.services.other.read-timeout", "5s"
        ));
        try (ApplicationContext context = ApplicationContext.builder().propertySources(PropertySource.of("test", properties)).start()) {
            context.getBean(HttpClient.class); // the default configuration is in use
            DefaultHttpClientConfiguration defaults = context.getBean(DefaultHttpClientConfiguration.class);
            ServiceHttpClientConfiguration other = context.getBean(ServiceHttpClientConfiguration.class, Qualifiers.byName("other"));

            properties.put("micronaut.http.client.max-concurrent-requests", 20);
            properties.put("micronaut.http.services.other.read-timeout", "7s");
            context.publishEvent(new RefreshEvent(context.getEnvironment().refreshAndDiff()));

            Assertions.assertEquals(Duration.ofSeconds(7), other.getReadTimeout().orElseThrow());
            Assertions.assertEquals(10, defaults.getMaxConcurrentRequests());
        }
    }

    @Test
    void aRefreshOfAServiceLimitInUseStillRefreshesTheOtherConfiguration() {
        Map<String, Object> properties = new HashMap<>(Map.of(
            "micronaut.http.services.capped.url", "http://localhost:1",
            "micronaut.http.services.capped.max-concurrent-requests", 1,
            "micronaut.http.services.other.url", "http://localhost:1",
            "micronaut.http.services.other.read-timeout", "5s"
        ));
        try (ApplicationContext context = ApplicationContext.builder().propertySources(PropertySource.of("test", properties)).start()) {
            ServiceHttpClientConfiguration capped = context.getBean(ServiceHttpClientConfiguration.class, Qualifiers.byName("capped"));
            context.getBean(HttpClientRegistry.class).getClient(HttpVersionSelection.forClientConfiguration(capped), "capped", null);
            ServiceHttpClientConfiguration other = context.getBean(ServiceHttpClientConfiguration.class, Qualifiers.byName("other"));

            properties.put("micronaut.http.services.capped.max-concurrent-requests", 2);
            properties.put("micronaut.http.services.other.read-timeout", "7s");
            context.publishEvent(new RefreshEvent(context.getEnvironment().refreshAndDiff()));

            Assertions.assertEquals(Duration.ofSeconds(7), other.getReadTimeout().orElseThrow());
            Assertions.assertEquals(1, capped.getMaxConcurrentRequests());
        }
    }
}
