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
package io.micronaut.http.client.netty;

import io.micronaut.http.client.DefaultHttpClientConfiguration;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * How long an address policy lookup may wait for a worker.
 */
class LookupQueueWaitTest {

    private final DefaultHttpClientConfiguration configuration = new DefaultHttpClientConfiguration();

    @Test
    void withoutTimeoutsTheConnectTimeoutOfNettyApplies() {
        assertEquals(Duration.ofSeconds(30), ConnectionManager.maxLookupQueueWait(configuration));
    }

    @Test
    void theAcquireTimeoutOfThePoolWins() {
        configuration.setConnectTimeout(Duration.ofSeconds(5));
        configuration.getConnectionPoolConfiguration().setAcquireTimeout(Duration.ofSeconds(2));

        assertEquals(Duration.ofSeconds(2), ConnectionManager.maxLookupQueueWait(configuration));
    }

    @Test
    void anAcquireTimeoutOfZeroOrLessFallsBackToTheConnectTimeout() {
        configuration.setConnectTimeout(Duration.ofSeconds(5));
        configuration.getConnectionPoolConfiguration().setAcquireTimeout(Duration.ZERO);
        assertEquals(Duration.ofSeconds(5), ConnectionManager.maxLookupQueueWait(configuration));

        configuration.getConnectionPoolConfiguration().setAcquireTimeout(Duration.ofSeconds(-1));
        assertEquals(Duration.ofSeconds(5), ConnectionManager.maxLookupQueueWait(configuration));
    }

    @Test
    void aConnectTimeoutOfZeroOrLessWaitsWithoutLimit() {
        configuration.setConnectTimeout(Duration.ZERO);
        assertNull(ConnectionManager.maxLookupQueueWait(configuration));

        configuration.setConnectTimeout(Duration.ofSeconds(-1));
        assertNull(ConnectionManager.maxLookupQueueWait(configuration));
    }
}
