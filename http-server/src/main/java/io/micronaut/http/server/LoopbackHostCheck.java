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
package io.micronaut.http.server;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.io.socket.LoopbackHosts;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.ServerHttpRequest;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The host check of a listener bound to a loopback address, see
 * {@link HttpServerConfiguration#setLoopbackHostCheck(boolean)}. A server bound to a loopback address is reachable
 * only from this machine, and so only through a browser on it from a page of another site. That page can still
 * reach it under a name of its own that it makes resolve to {@code 127.0.0.1} (DNS rebinding), and then it is the
 * same origin as the server. The browser sends that name in the {@code Host} header, which this check refuses.
 *
 * <p>Whether the listener is bound to a loopback address is decided by the address the server reports with
 * {@link ServerHttpRequest#getListenerAddress()}, never by the {@code Host}, which the page chooses. A server that
 * does not report it is not checked.</p>
 *
 * @author Jonas Konrad
 * @since 5.3.0
 */
@Internal
public final class LoopbackHostCheck {

    private static final Logger LOG = LoggerFactory.getLogger(LoopbackHostCheck.class);
    private static final String REFUSED = "This server is bound to a loopback address and does not answer requests for "
        + "this host. Use localhost, or add the host to micronaut.server.allowed-hosts-on-loopback.\n";
    private static final AtomicBoolean REFUSAL_LOGGED = new AtomicBoolean();

    private LoopbackHostCheck() {
    }

    /**
     * The refusal of a request to a listener bound to a loopback address whose host is not allowed.
     *
     * @param request The request, as the server created it
     * @param configuration The server configuration
     * @return The {@code 421} response, or {@code null} to proceed
     */
    public static @Nullable HttpResponse<?> check(HttpRequest<?> request, HttpServerConfiguration configuration) {
        if (!configuration.isLoopbackHostCheck() || !isLoopbackListener(request)) {
            return null;
        }
        List<String> hosts = request.getHeaders().getAll(HttpHeaders.HOST);
        if (hosts.isEmpty()) {
            // an HTTP/1.0 request without a host: a browser always sends one, so this is no page of another site
            return null;
        }
        String host = hosts.size() == 1 ? hosts.get(0) : null;
        if (host != null && allows(host, configuration)) {
            return null;
        }
        if (REFUSAL_LOGGED.compareAndSet(false, true)) {
            // the first refusal is logged so that the 421 a legitimate client gets is easy to explain
            LOG.warn("Refused a request to {} for the host {}: the server is bound to a loopback address and answers only "
                    + "localhost, the loopback addresses and the hosts of micronaut.server.allowed-hosts-on-loopback. "
                    + "Add the host there, or set micronaut.server.loopback-host-check to false. Further refusals are "
                    + "logged at DEBUG level.", request.getPath(), hosts);
        } else {
            LOG.debug("Refused a request to {} for the host {}, which a server bound to a loopback address does not answer", request.getPath(), hosts);
        }
        return HttpResponse.status(HttpStatus.MISDIRECTED_REQUEST)
            .header(HttpHeaders.CACHE_CONTROL, "no-store")
            .contentType(MediaType.TEXT_PLAIN_TYPE)
            .body(REFUSED);
    }

    /**
     * Whether a listener bound to a loopback address answers a host.
     *
     * @param host The value of a {@code Host} header
     * @param configuration The server configuration
     * @return Whether it is {@code localhost}, a subdomain of it, a loopback address, the configured host, or one of
     * the allowed hosts
     */
    static boolean allows(String host, HttpServerConfiguration configuration) {
        String name = LoopbackHosts.hostName(host);
        if (name == null) {
            return false;
        }
        if (LoopbackHosts.isLoopbackName(name) || name.equals(configuration.getHost().map(LoopbackHosts::hostName).orElse(null))) {
            return true;
        }
        for (String allowed : configuration.getAllowedHostsOnLoopback()) {
            if (name.equals(LoopbackHosts.hostName(allowed))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether the listener that accepted the connection of the request is bound to a loopback address. A listener on
     * the wildcard address, or one the server does not report, is not.
     */
    private static boolean isLoopbackListener(HttpRequest<?> request) {
        if (request instanceof ServerHttpRequest<?> serverRequest
            && serverRequest.getListenerAddress() instanceof InetSocketAddress address) {
            InetAddress inetAddress = address.getAddress();
            return inetAddress != null && inetAddress.isLoopbackAddress();
        }
        return false;
    }
}
