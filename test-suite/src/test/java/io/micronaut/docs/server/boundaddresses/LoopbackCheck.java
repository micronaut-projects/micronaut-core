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

// tag::imports[]
import io.micronaut.runtime.server.EmbeddedServer;
import jakarta.inject.Singleton;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.Set;
// end::imports[]

// tag::class[]
@Singleton
public class LoopbackCheck {

    public boolean isLoopbackOnly(EmbeddedServer server) {
        Set<SocketAddress> addresses = server.getBoundAddresses();
        return !addresses.isEmpty() // <1>
            && addresses.stream().allMatch(LoopbackCheck::isLoopback);
    }

    private static boolean isLoopback(SocketAddress address) {
        return address instanceof InetSocketAddress inet // <2>
            && inet.getAddress() != null
            && inet.getAddress().isLoopbackAddress(); // <3>
    }
}
// end::class[]
