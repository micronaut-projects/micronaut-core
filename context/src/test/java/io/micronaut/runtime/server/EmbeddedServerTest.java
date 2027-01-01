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
package io.micronaut.runtime.server;

import io.micronaut.context.ApplicationContext;
import io.micronaut.runtime.ApplicationConfiguration;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.URI;
import java.net.URL;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EmbeddedServerTest {

    @Test
    void boundAddressesAreUnknownUnlessTheServerReportsThem() {
        Set<SocketAddress> addresses = new MinimalServer().getBoundAddresses();

        assertTrue(addresses.isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> addresses.add(new InetSocketAddress(0)));
    }

    /**
     * A server that implements only the abstract methods.
     */
    private static final class MinimalServer implements EmbeddedServer {
        @Override
        public int getPort() {
            return 8080;
        }

        @Override
        public String getHost() {
            return "localhost";
        }

        @Override
        public String getScheme() {
            return "http";
        }

        @Override
        public URL getURL() {
            throw new UnsupportedOperationException();
        }

        @Override
        public URI getURI() {
            return URI.create("http://localhost:8080");
        }

        @Override
        public ApplicationContext getApplicationContext() {
            throw new UnsupportedOperationException();
        }

        @Override
        public ApplicationConfiguration getApplicationConfiguration() {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean isRunning() {
            return false;
        }
    }
}
