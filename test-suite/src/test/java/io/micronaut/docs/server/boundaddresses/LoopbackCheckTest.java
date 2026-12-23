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
package io.micronaut.docs.server.boundaddresses;

import io.micronaut.context.ApplicationContext;
import io.micronaut.runtime.server.EmbeddedServer;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LoopbackCheckTest {

    @Test
    void serverBoundToLoopback() {
        try (ApplicationContext context = contextWithHost("127.0.0.1")) {
            EmbeddedServer server = context.getBean(EmbeddedServer.class).start();

            assertTrue(context.getBean(LoopbackCheck.class).isLoopbackOnly(server));
        }
    }

    @Test
    void serverBoundToWildcardAddress() {
        try (ApplicationContext context = contextWithHost("0.0.0.0")) {
            EmbeddedServer server = context.getBean(EmbeddedServer.class).start();

            assertFalse(server.getBoundAddresses().isEmpty());
            assertFalse(context.getBean(LoopbackCheck.class).isLoopbackOnly(server));
        }
    }

    @Test
    void serverWithUnknownAddresses() {
        try (ApplicationContext context = contextWithHost("127.0.0.1")) {
            EmbeddedServer server = context.getBean(EmbeddedServer.class); // not started

            assertTrue(server.getBoundAddresses().isEmpty());
            assertFalse(context.getBean(LoopbackCheck.class).isLoopbackOnly(server));
        }
    }

    private static ApplicationContext contextWithHost(String host) {
        return ApplicationContext.run(Map.of(
            "micronaut.server.host", host,
            "micronaut.server.port", -1
        ));
    }
}
