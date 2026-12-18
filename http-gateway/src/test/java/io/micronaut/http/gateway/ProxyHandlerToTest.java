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
package io.micronaut.http.gateway;

import io.micronaut.context.annotation.Requires;
import io.micronaut.core.io.socket.SocketUtils;
import io.micronaut.web.router.builder.HttpRouteBuilder;
import io.micronaut.web.router.builder.HttpRoutes;
import jakarta.inject.Singleton;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The handler of {@link ProxyHandlerFactory#to(String)}: its route id is the URI without the user
 * info.
 */
class ProxyHandlerToTest extends GatewayTestBase {

    static final String SPEC = "ProxyHandlerToTest";
    static final int DEAD_PORT = SocketUtils.findAvailableTcpPort();

    @Override
    String specName() {
        return SPEC;
    }

    @Test
    void theIdIsTheUriWithoutItsUserInfo() {
        ProxyHandlerFactory factory = gateway.getApplicationContext().getBean(ProxyHandlerFactory.class);
        GatewayRoute route = factory.to("http://user:secret@upstream.example:8080/base").getRoute();
        assertEquals("http://upstream.example:8080/base", route.getId());
        assertEquals(URI.create("http://user:secret@upstream.example:8080/base"), route.getUri(), "the upstream keeps its credentials");
        assertEquals("http://upstream.example:8080", factory.to("http://upstream.example:8080").getRoute().getId());
    }

    @Test
    void aServiceUriHasNoUserInfo() {
        ProxyHandlerFactory factory = gateway.getApplicationContext().getBean(ProxyHandlerFactory.class);
        // a service id with an underscore is an authority, not a host: URI does not split its user info
        for (String uri : new String[] {"lb://user:secret@my_orders", "lb://user:secret@orders"}) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> factory.to(uri));
            assertFalse(e.getMessage().contains("secret"), e.getMessage());
            e = assertThrows(IllegalArgumentException.class, () -> GatewayRoute.builder("r").uri(uri).build());
            assertFalse(e.getMessage().contains("secret"), e.getMessage());
        }
        assertEquals("lb://my_orders", factory.to("lb://my_orders").getRoute().getId());
        assertEquals("my_orders", factory.to("lb://my_orders").getRoute().getServiceId());
        assertEquals("lb://my_orders/base", RelayHeaders.withoutUserInfo(URI.create("lb://user:secret@my_orders/base")));
        assertEquals("lb://***@my_orders/base", RelayHeaders.redact(URI.create("lb://user:secret@my_orders/base")));
    }

    @Test
    void anInvalidUriIsShownWithoutItsCredentials() {
        String[] uris = {"http://user:secret@upstream.example/x?y=1", "ftp://user:secret@upstream.example", "http://user:secret@upstream.example/x#f"};
        for (String uri : uris) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> GatewayRoute.builder("r").uri(uri).build());
            assertFalse(e.getMessage().contains("secret"), e.getMessage());
            assertTrue(e.getMessage().contains("upstream.example"), e.getMessage());
        }
    }

    @Test
    void theErrorOfTheUpstreamDoesNotCarryItsCredentials() throws IOException {
        RawHttp.Response response = get("/creds/x");
        assertEquals(502, response.status(), response.toString());
        assertFalse(response.text().contains("secret"), response.toString());
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class Routes implements HttpRoutes {
        private final ProxyHandlerFactory proxies;

        Routes(ProxyHandlerFactory proxies) {
            this.proxies = proxies;
        }

        @Override
        public void routes(HttpRouteBuilder routes) {
            routes.any("/creds/{+path}").consumesAll().handleAsync(proxies.to("http://user:secret@127.0.0.1:" + DEAD_PORT));
        }
    }
}
